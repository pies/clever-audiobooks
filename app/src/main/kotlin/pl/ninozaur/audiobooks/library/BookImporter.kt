package pl.ninozaur.audiobooks.library

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.Source
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.audio.AudioFiles
import pl.ninozaur.audiobooks.audio.mp3HeaderDurationMs
import pl.ninozaur.audiobooks.chapters.ChapterReader
import pl.ninozaur.audiobooks.chapters.bookChapters
import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookDao
import pl.ninozaur.audiobooks.data.Chapter
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.metadata.canonicalAuthor
import pl.ninozaur.audiobooks.metadata.canonicalTitle
import pl.ninozaur.audiobooks.metadata.cleanAuthor
import pl.ninozaur.audiobooks.metadata.isCustomCover
import pl.ninozaur.audiobooks.metadata.parseSeries
import pl.ninozaur.audiobooks.metadata.titleAndAuthor
import pl.ninozaur.audiobooks.remote.RemoteEntry
import pl.ninozaur.audiobooks.remote.WebDav
import pl.ninozaur.audiobooks.remote.isShareUri
import pl.ninozaur.audiobooks.remote.remoteFolders
import pl.ninozaur.audiobooks.remote.streamUrl
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "BookImporter"

/** A book found by a scan, before tags are read. Tracks are (uri, path inside the book, size). */
data class FoundBook(
  val key: String,
  val title: String,
  val tracks: List<Triple<String, String, Long>> = emptyList(),
  val coverUri: String? = null,
  /** The folder holding the book's folder, when that isn't the library folder itself (often the author). */
  val parent: String? = null,
)

/** Turns folders, files and zips into books, and keeps the library in step with its sources. */
class BookImporter(private val context: Context, private val db: AppDatabase, private val settings: Settings, private val files: AudioFiles) {

  private val coversDir: File = File(context.filesDir, "covers").apply { mkdirs() }
  /** Covers the user chose: kept apart, as the only covers in the backup (the rest come back by themselves). */
  private val customCoversDir: File = File(context.filesDir, "custom-covers").apply { mkdirs() }

  fun rootNode(source: Source, listings: SafListings? = null): Node =
    if (source.isRemote) {
      val server = settings.serverFor(source.uri) ?: throw IOException("No share for ${source.uri}")
      RemoteNode(remoteFolders(server), RemoteEntry(source.name, source.uri, true, 0))
    } else {
      SafNode.root(context, Uri.parse(source.uri), listings)
    }

  /**
   * Finds the books under a folder:
   * - a folder with audio files in it is one book, including audio in its sub-folders ("CD1", "CD2");
   * - an audio file next to other books' folders, or at the top, is a book of its own.
   * Zips are ignored here; they are imported on purpose with [ZipImport].
   */
  suspend fun findBooks(root: Node, onFound: (Int) -> Unit = {}): List<FoundBook> = coroutineScope {
    // Sub-folders are listed several at a time: each listing waits on the system or the share.
    val gate = Semaphore(6)
    val found = AtomicInteger()
    suspend fun list(n: Node) = gate.withPermit { n.children() }.filter { !it.name.startsWith(".") }
    suspend fun visit(dir: Node, children: List<Node>, depth: Int, parent: String?): List<FoundBook> {
      val audio = children.filter { !it.isDir && isAudio(it.name) }
      if (depth > 0 && audio.isNotEmpty() && !isShelf(audio.map { it.name })) {
        return listOf(bookFromFolder(dir, children).copy(parent = parent)).also { onFound(found.incrementAndGet()) }
      }
      val here = audio.map { singleFileBook(it) }.also { if (it.isNotEmpty()) onFound(found.addAndGet(it.size)) }
      val below = children.filter { it.isDir && depth < 5 }
        .map { d -> async { visit(d, list(d), depth + 1, if (depth > 0) dir.name else null) } }
        .awaitAll().flatten()
      return here + below
    }
    visit(root, list(root), 0, null)
  }
  /**
   * Reads the chapter lists in a book's files and saves them. MP3 tags are only read for books of
   * a few files: each tag holds a cover too, which over WiFi adds up.
   */
  suspend fun readChapters(book: Book) = withContext(Dispatchers.IO) {
    val tracks = db.books().tracks(book.id)
    val perTrack = tracks.map { t ->
      val ext = t.uri.substringBefore('?').extension()
      if (ext == "mp3" && tracks.size > 3) emptyList()
      else files.openBytes(t.playUri).use { ChapterReader.read(it, ext) }
    }
    val chapters = bookChapters(perTrack).mapIndexed { i, (track, start, title) ->
      Chapter(book.id, i, track, start, title.ifBlank { context.getString(R.string.chapter_n, i + 1) }, "file")
    }
    db.books().replaceChapters(book.id, chapters)
    db.books().setChaptersChecked(book.id)
    chapters.size
  }
  fun singleFileBook(n: Node) = FoundBook(n.uri, n.name.substringBeforeLast('.'), listOf(Triple(n.uri, n.name, n.size)))

  /** One folder as one book, whatever is inside it. */
  suspend fun bookFromFolder(dir: Node, children: List<Node>? = null): FoundBook {
    val kids = children ?: dir.children().filter { !it.name.startsWith(".") }
    val tracks = mutableListOf<Triple<String, String, Long>>()
    suspend fun collect(nodes: List<Node>, prefix: String) {
      nodes.forEach { n ->
        if (n.isDir) collect(n.children(), "$prefix${n.name}/") else if (isAudio(n.name)) tracks += Triple(n.uri, "$prefix${n.name}", n.size)
      }
    }
    collect(kids, "")
    // Some tools save a book in two formats side by side ("Book.m4b" and "Book.mp3"); keep one.
    val preferred = listOf("m4b", "m4a", "mp3")
    val deduped = tracks.groupBy { it.second.substringBeforeLast('.') }.values.map { copies ->
      copies.minBy { c -> preferred.indexOf(c.second.extension()).let { if (it < 0) 99 else it } }
    }
    tracks.clear()
    tracks += deduped.sortedNaturally { it.second }
    val cover = kids.filter { !it.isDir && isImage(it.name) }.minByOrNull { coverRank(it.name) }
    return FoundBook(dir.uri, dir.name, tracks, cover?.uri)
  }

  /**
   * Rescans one source: adds new books, refreshes changed ones, and drops books that are gone
   * from it (unless they were downloaded). [reread] refreshes names of unchanged books too, after
   * the naming rules change. Returns how many books the source has.
   */
  suspend fun scanSource(source: Source, reread: Boolean = false, fresh: Boolean = false, progress: suspend (done: Int, total: Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
    // Phone folders unchanged since the last scan aren't listed again, unless asked to look afresh
    // (a file changed in place leaves its folder's time as it was).
    val listings = if (source.isRemote) null else SafListings(File(context.filesDir, "listings-" + Integer.toHexString(source.uri.hashCode()) + ".json"), reuse = !fresh)
    val found = findBooks(rootNode(source, listings))
    listings?.save()
    val known = db.books().booksInSource(source.uri).associateBy { it.sourceKey }
    // Books found when a folder is first added aren't "new"; the folder is.
    val firstScan = known.isEmpty()
    for ((i, f) in found.withIndex()) {
      progress(i + 1, found.size)
      val old = known[f.key]
      // Reading tags means opening every file (over WiFi for shares); skip books that haven't changed.
      // (A book whose cover was lost, e.g. after a restore, is read again for it.)
      if (old != null && sameFiles(old, f) && old.durationMs > 0 && (old.coverUri != null || old.lookedUp) && !reread) continue
      runCatching { save(f, source.uri, addedAt = if (firstScan) 0 else System.currentTimeMillis()) }.onFailure { Trail.w(TAG, "Can't add ${f.key}", it) }
    }
    val keys = found.map { it.key }.toSet()
    known.values.filter { it.sourceKey !in keys && !it.isDownloaded }.forEach { db.books().deleteBook(it.id) }
    found.size
  }

  /** True if the book's files haven't changed since the last scan: the same files, the same sizes. */
  private suspend fun sameFiles(book: Book, f: FoundBook): Boolean {
    val tracks = db.books().tracks(book.id)
    return tracks.size == f.tracks.size && tracks.zip(f.tracks).all { (t, n) -> t.uri == n.first && t.size == n.third }
  }

  /** Adds or refreshes a book, reading durations, tags and cover from its files. */
  suspend fun save(found: FoundBook, sourceId: String?, addedAt: Long = System.currentTimeMillis()): Long = withContext(Dispatchers.IO) {
    // Files that haven't changed keep their duration and title; only the first file is always
    // read, for the book's tags and cover.
    val known = db.books().bookBySource(found.key)?.let { b -> db.books().tracks(b.id).associateBy { it.uri } }.orEmpty()
    val retriever = MediaMetadataRetriever()
    var album: String? = null
    var author: String? = null
    var embeddedCover: ByteArray? = null
    var language: String? = null
    val tracks = found.tracks.mapIndexed { i, (uri, path, size) ->
      val name = path.substringAfterLast('/').substringBeforeLast('.')
      var duration = 0L
      var title = name
      val old = known[uri]?.takeIf { it.size == size && it.durationMs > 0 }
      if (old != null && i > 0) return@mapIndexed old.copy(idx = i)
      try {
        files.setSource(retriever, uri)
        duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        if (found.tracks.size > 1) retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }?.let { title = it }
        if (i == 0) {
          album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
          if (found.tracks.size == 1) album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: album
          author = pickAuthor(
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
            albumArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
            composer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
          )
          if (found.coverUri == null) embeddedCover = retriever.embeddedPicture
          language = files.tagLanguage(uri)
        }
      } catch (e: Exception) {
        Trail.w(TAG, "Can't read $uri", e)
      }
      // Some big .m4b files have no length in their tags ("Leviathan Falls", 1.1 GB); the audio track has it.
      // An MP3's own header has its exact length; Android guesses it for files on a share.
      if (uri.extension() == "mp3") runCatching { files.openStream(uri)?.use { mp3HeaderDurationMs(it.buffered()) } }.getOrNull()?.let { duration = it }
      if (duration <= 0) duration = files.extractorDuration(uri)
      // Or the player learned it ([BookDao.setUnknownDuration]).
      if (duration <= 0) duration = old?.durationMs ?: 0
      Track(bookId = 0, idx = i, uri = uri, title = title, durationMs = duration, size = size)
    }
    retriever.release()

    val (fullTitle, nameAuthor) = titleAndAuthor(album, found.title)
    // The series can be in the tag ("DW38-I Shall Wear Midnight") or the folder name
    // ("Discworld 38 - I Shall Wear Midnight"); folder names spell it out more often.
    val fromTag = parseSeries(fullTitle)
    val fromName = parseSeries(titleAndAuthor(null, found.title).first)
    val series = fromName.series?.takeIf { it.length > (fromTag.series?.length ?: 0) } ?: fromTag.series
    val seriesIndex = fromTag.index ?: fromName.index
    // Spelled as the book services spell them, once looked up ("Iain M. Banks", "Straż! Straż!").
    val names = db.names().all().associate { it.key to it.value }
    author = canonicalAuthor(cleanAuthor(author?.takeIf { it.isNotBlank() } ?: nameAuthor ?: found.parent), names)
    val title = canonicalTitle(author, fromTag.title, names)

    val cover = when {
      found.coverUri?.let(::isShareUri) == true -> fetchCover(found.key, streamUrl(found.coverUri))
      found.coverUri != null -> found.coverUri
      else -> embeddedCover?.let { saveCover(found.key, it) }
    }
    db.books().saveScanned(
      Book(
        sourceKey = found.key,
        sourceId = sourceId,
        title = title,
        author = author,
        series = series,
        seriesIndex = seriesIndex,
        coverUri = cover,
        durationMs = tracks.sumOf { it.durationMs },
        addedAt = addedAt,
        language = language,
      ),
      tracks,
    )
  }
  private fun saveCover(key: String, bytes: ByteArray): String {
    val f = File(coversDir, "${key.hashCode().toUInt()}.jpg")
    f.writeBytes(bytes)
    return Uri.fromFile(f).toString()
  }

  /** Saves a cover from a book service (no login sent). */
  suspend fun downloadCover(key: String, url: String): String? = withContext(Dispatchers.IO) {
    runCatching {
      WebDav.client.newCall(Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) saveCover(key, it.body.bytes()) else null }
    }.getOrNull()
  }

  private fun fetchCover(key: String, url: String): String? = runCatching {
    val req = Request.Builder().url(url).apply { settings.authFor(url)?.let { header("Authorization", it) } }.build()
    WebDav.client.newCall(req).execute().use { if (it.isSuccessful) saveCover(key, it.body.bytes()) else null }
  }.getOrNull()

  /**
   * Sets a cover the user picked, from the phone's photos (content://) or a book service (https://).
   * It's kept as "custom-<id>.jpg" so rescans don't replace it.
   */
  suspend fun setCustomCover(bookId: Long, image: Uri) = withContext(Dispatchers.IO) {
    val book = db.books().book(bookId) ?: return@withContext
    val f = File(customCoversDir, "custom-$bookId-${System.currentTimeMillis()}.jpg")
    if (image.scheme == "https" || image.scheme == "http") {
      WebDav.client.newCall(Request.Builder().url(image.toString()).build()).execute().use { r ->
        if (!r.isSuccessful) throw IOException("${r.code}")
        f.writeBytes(r.body.bytes())
      }
    } else {
      context.contentResolver.openInputStream(image)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
    }
    book.coverUri?.let(Uri::parse)?.takeIf { isCustomCover(it.toString()) }?.let { File(it.path!!).delete() }
    db.books().upsertBook(book.copy(coverUri = Uri.fromFile(f).toString()))
  }

  /** Removes a book from the library and deletes its downloaded copy. */
  suspend fun delete(book: Book) = withContext(Dispatchers.IO) {
    db.books().deleteBook(book.id)
    book.localDir?.let { File(it).deleteRecursively() }
    book.coverUri?.let { Uri.parse(it) }?.takeIf { it.scheme == "file" && it.path!!.startsWith(coversDir.path) }?.let { File(it.path!!).delete() }
  }

}
