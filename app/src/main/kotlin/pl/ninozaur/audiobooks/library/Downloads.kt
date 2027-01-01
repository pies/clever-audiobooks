package pl.ninozaur.audiobooks.library

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.metadata.LookupWorker
import pl.ninozaur.audiobooks.remote.WebDav
import pl.ninozaur.audiobooks.remote.streamUrl
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Books copied to the phone: downloads from shares, unpacked zips, and taking a copy off again. */
class Downloads(private val context: Context, private val db: AppDatabase, private val settings: Settings) {
  /** Where downloaded and unpacked books live. */
  val booksDir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "books").apply { mkdirs() }

  /** Copies a URI (share or phone folder) to [out], continuing a ".part" file left by an earlier try. */
  suspend fun fetch(address: String, out: File, progress: suspend (Long) -> Unit) = withContext(Dispatchers.IO) {
    val uri = streamUrl(address)
    val part = File(out.path + ".part")
    part.parentFile?.mkdirs()
    val u = Uri.parse(uri)
    if (u.scheme == "http" || u.scheme == "https") {
      val have = if (part.exists()) part.length() else 0L
      val req = Request.Builder().url(uri)
        .apply { settings.authFor(uri)?.let { header("Authorization", it) } }
        .apply { if (have > 0) header("Range", "bytes=$have-") }
        .build()
      WebDav.client.newCall(req).execute().use { resp ->
        // Nothing past the end: the ".part" is the whole file already (the app was closed before
        // it was renamed), if the server says the file is that long.
        val whole = resp.code == 416 && have > 0 && resp.header("Content-Range") == "bytes */$have"
        if (!whole) {
          if (!resp.isSuccessful) throw IOException("Server answered ${resp.code} for ${out.name}")
          val append = resp.code == 206
          copy(resp.body.byteStream(), part, append, if (append) have else 0, progress)
        }
      }
    } else {
      val input = context.contentResolver.openInputStream(u) ?: throw IOException("Can't open $uri")
      copy(input, part, false, 0, progress)
    }
    if (!part.renameTo(out)) throw IOException("Can't save ${out.name}")
  }

  private suspend fun copy(input: InputStream, part: File, append: Boolean, start: Long, progress: suspend (Long) -> Unit) {
    val buf = ByteArray(256 * 1024)
    var written = start
    var lastReport = 0L
    input.use { i ->
      FileOutputStream(part, append).use { o ->
        while (true) {
          val n = i.read(buf)
          if (n < 0) break
          o.write(buf, 0, n)
          written += n
          if (written - lastReport > 2_000_000) {
            lastReport = written
            progress(written)
          }
        }
      }
    }
  }

  /** Deletes a book's downloaded copy; it streams from the share again. */
  suspend fun removeDownload(book: Book) = withContext(Dispatchers.IO) {
    book.localDir?.let { File(it).deleteRecursively() }
    db.books().replaceTracks(book.copy(localDir = null), db.books().tracks(book.id).map { it.copy(localUri = null) })
  }

  /**
   * Deletes the copy of a book on this phone: a download is removed; files in a phone folder are
   * deleted. A book also on the computer stays in the library with its place, star and speed (the
   * share's copy, hidden behind the phone's till now, takes over); one only on the phone leaves it.
   */
  suspend fun deleteLocalCopy(book: Book) = withContext(Dispatchers.IO) {
    if (book.isRemote) return@withContext removeDownload(book)
    val dao = db.books()
    val twin = dao.allCopies().filter { it.hiddenBy == book.id && it.isRemote }.minByOrNull { it.addedAt }
    if (!DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(book.sourceKey))) error("Can't delete the files")
    if (twin == null) {
      Trail.i("Downloads", "Deleted \"${book.title}\" (only on the phone) from the phone and the library")
      // Other copies it hid (another phone folder's) show again.
      dao.allCopies().filter { it.hiddenBy == book.id }.forEach { dao.setHiddenBy(it.id, null) }
      dao.deleteBook(book.id)
      return@withContext
    }
    val (idx, pos) = positionAt(dao.tracks(twin.id), absoluteMs(book, dao.tracks(book.id)))
    dao.upsertBook(
      twin.copy(
        trackIndex = idx, positionMs = pos, lastPlayedAt = book.lastPlayedAt, finished = book.finished,
        speed = book.speed, starred = book.starred || twin.starred, hiddenBy = null,
        coverUri = twin.coverUri ?: book.coverUri?.takeIf { "/covers/" in it },
      ).withDetailsOf(book)
    )
    dao.allCopies().filter { it.hiddenBy == book.id && it.id != twin.id }.forEach { dao.setHiddenBy(it.id, twin.id) }
    dao.deleteBook(book.id)
    Trail.i("Downloads", "Deleted \"${book.title}\" from the phone; the computer's copy (book ${twin.id}) takes over")
    // The lookup skips hidden copies: the twin may not have been looked up yet.
    if (!twin.lookedUp) LookupWorker.start(context)
  }

  fun uniqueDir(name: String): File {
    val safe = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { "book" }
    var dir = File(booksDir, safe)
    var n = 2
    while (dir.exists()) dir = File(booksDir, "$safe ($n)").also { n++ }
    return dir.apply { mkdirs() }
  }

  companion object {
    /**
     * Calls [write] with each file's path (wrapper folder and macOS junk removed) and contents.
     * Polish zips made on Windows often store names in CP852 instead of UTF-8, so that is tried
     * when UTF-8 fails.
     */
    fun unzipEntries(zip: File, write: (String, InputStream) -> Unit) {
      val zf = listOf(Charsets.UTF_8, Charset.forName("CP852")).firstNotNullOfOrNull { cs ->
        // A wrong charset fails either when opening (JVM) or when reading names (some Androids).
        val z = try {
          ZipFile(zip, cs)
        } catch (e: ZipException) {
          return@firstNotNullOfOrNull null
        }
        try {
          z.entries().toList()
          z
        } catch (e: IllegalArgumentException) {
          z.close()
          null
        }
      } ?: ZipFile(zip, Charset.forName("CP437"))
      zf.use { z ->
        val entries = z.entries().toList().filter { !it.isDirectory && !it.name.startsWith("__MACOSX/") && !it.name.substringAfterLast('/').startsWith("._") }
        val tops = entries.map { it.name.substringBefore('/', "") }.toSet()
        val strip = if (tops.size == 1 && tops.first().isNotEmpty()) tops.first().length + 1 else 0
        for (e in entries) {
          val path = e.name.substring(strip)
          require(path.split('/').none { it == ".." }) { "Bad zip entry ${e.name}" }
          z.getInputStream(e).use { write(path, it) }
        }
      }
    }
  }
}


/**
 * Unpacks a zip of a book (as sold by web stores) into a new folder inside the library folder on
 * the phone, then rescans that folder so the book appears. The zip is copied into the app's cache
 * first, by [enqueue]'s caller.
 */
class ZipImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    val zip = File(inputData.getString(KEY_ZIP)!!)
    val name = inputData.getString(KEY_NAME)!!
    val library = app.settings.libraryFolder ?: return Result.failure()
    val nid = id.hashCode()
    setForeground(applicationContext.progressNotification(nid, applicationContext.getString(R.string.adding_named, name), applicationContext.getString(R.string.unpacking)))
    return try {
      val root = DocumentFile.fromTreeUri(applicationContext, Uri.parse(library)) ?: throw IOException("Can't open the library folder")
      val bookDir = root.createDirectory(uniqueName(root, name)) ?: throw IOException("Can't create a folder in the library folder")
      var count = 0
      Downloads.unzipEntries(zip) { path, input ->
        var dir = bookDir
        val parts = path.split('/')
        parts.dropLast(1).forEach { p -> dir = dir.findFile(p) ?: dir.createDirectory(p) ?: throw IOException("Can't create $p") }
        val file = parts.last()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension()) ?: "application/octet-stream"
        val doc = dir.createFile(mime, file) ?: throw IOException("Can't create $file")
        applicationContext.contentResolver.openOutputStream(doc.uri)!!.use { input.copyTo(it) }
        count++
      }
      zip.delete()
      LibraryScanWorker.start(applicationContext, library)
      applicationContext.notifyDone(nid, applicationContext.getString(R.string.added_files, name, count))
      Result.success()
    } catch (e: Exception) {
      Trail.w("ZipImport", "Can't import $name", e)
      zip.delete()
      applicationContext.notifyDone(nid, applicationContext.getString(R.string.could_not_add, name, e.message ?: ""))
      Result.failure()
    }
  }

  private fun uniqueName(root: DocumentFile, name: String): String {
    var candidate = name
    var n = 2
    while (root.findFile(candidate) != null) candidate = "$name ($n)".also { n++ }
    return candidate
  }

  companion object {
    private const val KEY_ZIP = "zip"
    private const val KEY_NAME = "name"

    fun enqueue(context: Context, cachedZip: File, bookName: String) {
      WorkManager.getInstance(context).enqueue(
        OneTimeWorkRequestBuilder<ZipImportWorker>().setInputData(workDataOf(KEY_ZIP to cachedZip.path, KEY_NAME to bookName)).build()
      )
    }
  }
}

/**
 * Downloads a book from a share into app storage, so it plays without the computer. Files already
 * downloaded are skipped and unfinished ones continue, so a retry picks up where it stopped.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    val db = app.db.books()
    val bookId = inputData.getLong(KEY_BOOK, -1)
    var book = db.book(bookId) ?: return Result.failure()
    val nid = id.hashCode()
    val dir = book.localDir?.let(::File) ?: app.downloads.uniqueDir(book.title)
    if (book.localDir == null) {
      book = book.copy(localDir = dir.path)
      db.upsertBook(book)
    }
    // From the file playing now on (then the ones before it), up to [KEY_UNTIL] when only the next
    // part of the book is wanted.
    val from = inputData.getInt(KEY_FROM, 0)
    val until = inputData.getInt(KEY_UNTIL, Int.MAX_VALUE)
    return try {
      val tracks = db.tracks(bookId).filter { it.idx <= until }.sortedWith(compareBy({ it.idx < from }, { it.idx }))
      val total = tracks.sumOf { it.size }
      var done = tracks.filter { it.localUri != null }.sumOf { it.size }
      setForeground(applicationContext.progressNotification(nid, book.title, applicationContext.getString(R.string.starting)))
      for (t in tracks) {
        if (t.localUri != null) continue
        val fileName = "%03d %s".format(t.idx + 1, Uri.parse(t.uri).lastPathSegment ?: "track.mp3")
        val out = File(dir, fileName)
        app.downloads.fetch(t.uri, out) { bytes ->
          setProgress(workDataOf(KEY_DONE to done + bytes, KEY_TOTAL to total))
          setForeground(applicationContext.progressNotification(nid, book.title, applicationContext.getString(R.string.megabytes_of, "%.0f".format((done + bytes) / 1e6), "%.0f".format(total / 1e6)), done + bytes, total))
        }
        done += t.size
        // Saved per file, so playback switches to the local copy as soon as each one is there.
        db.upsertTracks(listOf(t.copy(localUri = Uri.fromFile(out).toString())))
      }
      applicationContext.notifyDone(nid, applicationContext.getString(if (until == Int.MAX_VALUE) R.string.downloaded_named else R.string.downloaded_next_part, book.title))
      Result.success()
    } catch (e: IOException) {
      Trail.w("Download", "Download of ${book.title} failed", e)
      if (runAttemptCount < 5) Result.retry()
      else Result.failure().also { applicationContext.notifyDone(nid, applicationContext.getString(R.string.could_not_download, book.title, e.message ?: "")) }
    }
  }

  companion object {
    const val TAG = "download"
    const val KEY_BOOK = "book"
    const val KEY_DONE = "done"
    const val KEY_TOTAL = "total"
    const val KEY_FROM = "from"
    const val KEY_UNTIL = "until"

    /**
     * Downloads a book, starting with file [from]; only up to file [until] when given. [unmetered]
     * waits for WiFi (a whole book shouldn't go over mobile data unasked).
     */
    fun enqueue(context: Context, bookId: Long, from: Int = 0, until: Int = Int.MAX_VALUE, unmetered: Boolean = false) {
      val req = OneTimeWorkRequestBuilder<DownloadWorker>()
        .setInputData(workDataOf(KEY_BOOK to bookId, KEY_FROM to from, KEY_UNTIL to until))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(if (unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
        .addTag(TAG)
        .addTag("book:$bookId")
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork("download:$bookId", ExistingWorkPolicy.KEEP, req)
    }

    fun cancel(context: Context, bookId: Long) {
      WorkManager.getInstance(context).cancelUniqueWork("download:$bookId")
    }
  }
}
/**
 * Keeps the bedside table ready to play without the computer: downloads its books from the
 * computer (keeping 2 GB free), and removes downloads of books finished a week ago or more.
 * Runs on WiFi while charging.
 */
class AutoDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    val s = app.settings
    val dao = app.db.books()
    val now = System.currentTimeMillis()
    if (s.removeFinishedDownloads) {
      dao.allCopies().filter { it.isRemote && it.isDownloaded && it.finished && !it.starred && it.finishedAt in 1 until now - WEEK }
        .forEach { runCatching { app.downloads.removeDownload(it) } }
    }
    if (s.autoDownload) {
      val keep = 2L * 1024 * 1024 * 1024
      var free = runCatching { StatFs(app.downloads.booksDir.path).availableBytes }.getOrDefault(0L)
      for (b in dao.books().filter { it.starred && it.isRemote && !it.isDownloaded && !it.finished }) {
        val size = dao.tracks(b.id).sumOf { it.size }
        if (free - size < keep) continue
        DownloadWorker.enqueue(applicationContext, b.id)
        free -= size
      }
    }
    return Result.success()
  }

  companion object {
    private const val WEEK = 7 * 24 * 60 * 60_000L
    private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build()

    fun schedule(context: Context) {
      WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "autodownload-periodic", ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<AutoDownloadWorker>(6, TimeUnit.HOURS).setConstraints(constraints()).build(),
      )
    }

    /** Soon (when on WiFi and charging): after a book goes on the bedside table. */
    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        "autodownload", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<AutoDownloadWorker>().setConstraints(constraints()).build(),
      )
    }
  }
}
