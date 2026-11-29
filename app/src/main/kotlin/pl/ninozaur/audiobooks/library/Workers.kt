package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.R
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import java.util.concurrent.TimeUnit
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import pl.ninozaur.audiobooks.App
import pl.ninozaur.audiobooks.app

private fun Context.progressNotification(id: Int, title: String, text: String, done: Long = 0, total: Long = 0) =
  ForegroundInfo(
    id,
    NotificationCompat.Builder(this, App.DOWNLOAD_CHANNEL)
      .setSmallIcon(android.R.drawable.stat_sys_download)
      .setContentTitle(title)
      .setContentText(text)
      .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total == 0L)
      .setOngoing(true)
      .setSilent(true)
      .build(),
    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
  )

private fun Context.notifyDone(id: Int, text: String) {
  val n = NotificationCompat.Builder(this, App.DOWNLOAD_CHANNEL)
    .setSmallIcon(android.R.drawable.stat_sys_download_done)
    .setContentTitle(text)
    .build()
  getSystemService(NotificationManager::class.java).notify(id, n)
}

/**
 * Rescans library sources in the background, so closing the app doesn't cut a scan short.
 * With no source given it scans them all. Progress is a "status" string.
 */
class LibraryScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = scanLock.withLock { scan() }

  private suspend fun scan(): Result {
    val app = applicationContext.app
    val only = inputData.getString(KEY_SOURCE)
    val fresh = inputData.getBoolean(KEY_FRESH, false)
    val sources = app.settings.sources.filter { only == null || it.uri == only }
    // Android may refuse a foreground notification for a scan started in the background (the
    // periodic one); it then runs as ordinary background work.
    // Not for the first second: a quick scan doesn't flash a notification.
    val startedAt = android.os.SystemClock.elapsedRealtime()
    suspend fun show(status: String) {
      if (android.os.SystemClock.elapsedRealtime() - startedAt < 1_000) return
      runCatching { setForeground(applicationContext.progressNotification(NOTIFICATION, applicationContext.getString(R.string.notif_updating), status)) }
    }
    show(applicationContext.getString(R.string.looking_for_books))
    var failed = false
    // When the rules for titles and authors change, every book's name is read again once.
    val reread = app.settings.namingVersion < NAMING_VERSION
    // Series found online under older rules may be wrong: clear them; names and the lookup refill them.
    if (reread) app.db.books().resetSeries()
    // All sources at once: the phone folder and the shares wait on different things. Progress is
    // the books of all of them together ("book 40 of 211").
    val counts = java.util.concurrent.ConcurrentHashMap<Int, Pair<Int, Int>>()
    val statusLock = Mutex()
    var shownAt = 0L
    kotlinx.coroutines.coroutineScope {
      sources.mapIndexed { k, s ->
        launch {
          try {
            app.importer.scanSource(s, reread, fresh) { done, total ->
              counts[k] = done to total
              // Four times a second at most: each update is a notification, and slow.
              val now = android.os.SystemClock.elapsedRealtime()
              if (now - shownAt < 250 && done < total) return@scanSource
              shownAt = now
              statusLock.withLock {
                val status = applicationContext.getString(R.string.scanning_all, counts.values.sumOf { it.first }, counts.values.sumOf { it.second })
                setProgress(workDataOf(KEY_STATUS to status))
                show(status)
              }
            }
          } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // A share that's off, or a folder that was removed: keep its books and try next time.
            Log.w("LibraryScan", "Can't scan ${s.uri}", e)
            failed = true
          }
        }
      }
    }
    if (reread && !failed && only == null) app.settings.namingVersion = NAMING_VERSION
    if (!failed && only == null) app.settings.scannedAt = System.currentTimeMillis()
    if (!failed && only == null) app.settings.mp3LengthsFixed = true
    mergeCopies(app.db)
    // An imported backup's books that weren't in the library yet: placed now if they've appeared.
    runCatching { Backup.applyPending(applicationContext) }.onFailure { Log.w("LibraryScan", "Backup entries", it) }
    LookupWorker.start(applicationContext)
    // Books already looked up without a language found can be listened to meanwhile.
    LanguageWorker.start(applicationContext)
    ChapterWorker.start(applicationContext)
    AutoDownloadWorker.start(applicationContext)
    return if (failed && runAttemptCount < 2) Result.retry() else Result.success()
  }

  companion object {
    const val TAG = "scan"
    const val KEY_STATUS = "status"

    /** Bump when title/author rules change. */
    private const val NAMING_VERSION = 12

    /** One scan at a time: the one after it then finds little to do. */
    private val scanLock = Mutex()
    private const val KEY_SOURCE = "source"
    private const val KEY_FRESH = "fresh"
    private const val NOTIFICATION = 1001

    /** Rescans everything every few hours, so new books on the phone or the shares show up. */
    fun schedule(context: Context) {
      val req = PeriodicWorkRequestBuilder<LibraryScanWorker>(4, TimeUnit.HOURS)
        .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
        .addTag(TAG)
        .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("scan-periodic", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** A full scan, unless one finished less than 3 hours ago (and the naming rules are the same). */
    fun startIfStale(context: Context) {
      val s = context.app.settings
      val age = System.currentTimeMillis() - s.scannedAt
      if (s.namingVersion >= NAMING_VERSION && s.mp3LengthsFixed && age in 0 until TimeUnit.HOURS.toMillis(3)) return
      start(context)
    }

    /** [fresh]: every phone folder listed again, not only the changed ones (the refresh button). */
    fun start(context: Context, sourceUri: String? = null, fresh: Boolean = false) {
      val req = OneTimeWorkRequestBuilder<LibraryScanWorker>()
        .setInputData(workDataOf(KEY_SOURCE to sourceUri, KEY_FRESH to fresh))
        .addTag(TAG)
        .build()
      // A full scan already queued covers everything; a single folder queues behind it.
      if (sourceUri == null) WorkManager.getInstance(context).enqueueUniqueWork("scan-all", ExistingWorkPolicy.KEEP, req)
      else WorkManager.getInstance(context).enqueueUniqueWork("scan:$sourceUri", ExistingWorkPolicy.REPLACE, req)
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
      BookImporter.unzipEntries(zip) { path, input ->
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
      Log.w("ZipImport", "Can't import $name", e)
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
    val dir = book.localDir?.let(::File) ?: app.importer.uniqueDir(book.title)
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
        app.importer.fetch(t.uri, out) { bytes ->
          setProgress(workDataOf(KEY_DONE to done + bytes, KEY_TOTAL to total))
          setForeground(applicationContext.progressNotification(nid, book.title, "%.0f of %.0f MB".format((done + bytes) / 1e6, total / 1e6), done + bytes, total))
        }
        done += t.size
        // Saved per file, so playback switches to the local copy as soon as each one is there.
        db.upsertTracks(listOf(t.copy(localUri = Uri.fromFile(out).toString())))
      }
      applicationContext.notifyDone(nid, applicationContext.getString(if (until == Int.MAX_VALUE) R.string.downloaded_named else R.string.downloaded_next_part, book.title))
      Result.success()
    } catch (e: IOException) {
      Log.w("Download", "Download of ${book.title} failed", e)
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
 * Reads the chapter lists in books' files (once per book, again when its files change). Books on
 * a computer that can't be reached are tried again later. Then Whisper may look for spoken chapters.
 */
class ChapterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    val dao = app.db.books()
    var done = 0
    while (true) {
      val book = dao.nextForChapters() ?: break
      done++
      setProgress(workDataOf(KEY_STATUS to applicationContext.getString(R.string.reading_chapters, done)))
      try {
        val n = app.importer.readChapters(book)
        if (n > 0) Log.i("Chapters", "${book.title}: $n chapters")
      } catch (e: IOException) {
        if (book.isRemote) {
          Log.w("Chapters", "${book.title}: ${e.message}")
          return Result.retry()
        }
        dao.setChaptersChecked(book.id)
      } catch (e: Exception) {
        Log.w("Chapters", "Can't read chapters of ${book.title}", e)
        dao.setChaptersChecked(book.id)
      }
    }
    if (app.settings.whisperChapters) WhisperChapterWorker.start(applicationContext)
    return Result.success()
  }

  companion object {
    const val NAME = "chapters"
    const val KEY_STATUS = "status"

    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ChapterWorker>().build())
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
        .forEach { runCatching { app.importer.removeDownload(it) } }
    }
    if (s.autoDownload) {
      val keep = 2L * 1024 * 1024 * 1024
      var free = runCatching { android.os.StatFs(app.importer.booksDir.path).availableBytes }.getOrDefault(0L)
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
