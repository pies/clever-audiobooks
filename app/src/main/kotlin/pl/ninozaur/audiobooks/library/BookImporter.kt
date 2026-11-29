package pl.ninozaur.audiobooks.library

import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import pl.ninozaur.audiobooks.R
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.Source
import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Chapter
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.remote.RemoteEntry
import pl.ninozaur.audiobooks.remote.RemoteFolders
import pl.ninozaur.audiobooks.remote.WebDav
import pl.ninozaur.audiobooks.remote.isShareUri
import pl.ninozaur.audiobooks.remote.remoteFolders
import pl.ninozaur.audiobooks.remote.streamUrl

private const val TAG = "BookImporter"

val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "m4b", "aac", "ogg", "opus", "flac", "wav", "mka", "wma")
val IMAGE_NAMES = listOf("cover", "folder", "front", "albumart")

fun String.extension(): String = substringAfterLast('.', "").lowercase()

fun isAudio(name: String) = name.extension() in AUDIO_EXTENSIONS

/**
 * Whether a folder's files are separate books ("A A Milne - Chatka Puchatka.mp3",
 * "Astrid Lindgren - Pippi.mp3") rather than one book's chapters ("01 - Intro.mp3",
 * "Book 1.mp3", "Book 2.mp3", "Book - Chapter One.mp3"). Several .m4b files are several books
 * ("The Expanse, Book 1 - Leviathan Wakes.m4b", "The Expanse, Book 2 - Caliban's War.m4b").
 */
fun isShelf(names: List<String>): Boolean {
  if (names.size < 2) return false
  val stems = names.map { it.substringBeforeLast('.').trim() }
  // An .m4b is a whole book; the same name in two formats is still one.
  if (names.all { it.extension() == "m4b" } && stems.toSet().size > 1) return true
  // Chapters are usually numbered first.
  if (stems.any { it.first().isDigit() }) return false
  // Or named alike but for a number.
  val bare = stems.map { it.lowercase().replace(Regex("[^\\p{L}]+"), " ").trim() }
  if (bare.toSet().size < stems.size) return false
  // Or share a long beginning, the book's name.
  val common = stems.reduce { a, b -> a.commonPrefixWith(b, ignoreCase = true) }
  return common.trim().length < 4
}

fun isZip(name: String) = name.extension() == "zip"

fun isImage(name: String) = name.extension() in setOf("jpg", "jpeg", "png", "webp")

private fun coverRank(name: String) =
  IMAGE_NAMES.indexOfFirst { name.lowercase().startsWith(it) }.let { if (it < 0) 99 else it }

/**
 * Compares text the Polish way: Ś after S (before T), Ł after L, and so on, with accents and case
 * otherwise mattering only to break ties. One collator per thread: they aren't thread-safe.
 */
private val polishCollator = ThreadLocal.withInitial {
  java.text.Collator.getInstance(java.util.Locale.forLanguageTag("pl")).apply { strength = java.text.Collator.SECONDARY }
}

/**
 * [alphabetical]'s sort key, worked out once: comparing two keys is far quicker than comparing the
 * texts again (which the collator does slowly), for sorting long lists.
 */
fun alphabeticalKey(s: String): java.text.CollationKey = polishCollator.get()!!.getCollationKey(s)

/** Polish alphabetical order, then the exact text, so different texts never count as equal. */
val alphabetical: Comparator<String> = Comparator { a, b -> polishCollator.get()!!.compare(a, b).takeIf { it != 0 } ?: a.compareTo(b) }

private val RUNS = Regex("\\d+|\\D+")

/** A text split into runs of digits and of other characters, lower case: [naturalOrder]'s sort key. */
fun naturalKey(s: String): List<String> = RUNS.findAll(s.lowercase()).map { it.value }.toList()

/** Sorts "2.mp3" before "10.mp3": runs of digits compare as numbers, words alphabetically (Polish order). */
val naturalOrder: Comparator<String> = Comparator { a, b -> compareNatural(naturalKey(a), naturalKey(b)) }

/** Sorted by [naturalOrder] of [key], each key split once (for long lists, such as the library). */
fun <T> Iterable<T>.sortedNaturally(key: (T) -> String): List<T> =
  map { it to naturalKey(key(it)) }.sortedWith { x, y -> compareNatural(x.second, y.second) }.map { it.first }

fun compareNatural(pa: List<String>, pb: List<String>): Int {
  for (i in 0 until minOf(pa.size, pb.size)) {
    val x = pa[i]
    val y = pb[i]
    // Most parts are the same ("Chapter " and "Chapter "): no need to ask the collator.
    if (x == y) continue
    val c =
      if (x[0].isDigit() && y[0].isDigit()) {
        x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 } ?: x.compareTo(y)
      } else polishCollator.get()!!.compare(x, y).takeIf { it != 0 } ?: x.compareTo(y)
    if (c != 0) return c
  }
  return pa.size.compareTo(pb.size)
}

/**
 * The author from audiobook tags. Taggers disagree on where the narrator goes: some use the album
 * artist (artist = author, album artist = narrator), others the composer. The artist is the author
 * in every convention seen so far, so it wins unless it's missing or is the narrator itself.
 */
fun pickAuthor(artist: String?, albumArtist: String?, composer: String?): String? {
  val a = artist?.trim()?.takeIf { it.isNotEmpty() }
  val aa = albumArtist?.trim()?.takeIf { it.isNotEmpty() }
  val narrator = composer?.trim()?.removePrefix("Read by ")?.trim()
  return when {
    a == null -> aa
    narrator != null && a.equals(narrator, ignoreCase = true) && aa != null -> aa
    else -> a
  }
}

/** A file or folder in a phone folder, a share, or app storage. */
interface Node {
  val name: String
  val uri: String
  val isDir: Boolean
  val size: Long
  suspend fun children(): List<Node>
}

/**
 * A file in a phone folder. Children are listed with one query per folder: DocumentFile asks the
 * system separately for every file's name, type and size, which takes minutes for a few thousand
 * files. The URIs are the same ones DocumentFile makes.
 *
 * Even so, Android takes 50–500 ms per folder; with [listings], a folder whose modified time is the
 * same as at the last scan (nothing added, removed or renamed in it) isn't asked again.
 */
class SafNode(
  private val context: Context,
  private val tree: Uri,
  private val docId: String,
  override val name: String,
  override val isDir: Boolean,
  override val size: Long,
  private val modified: Long = 0,
  private val listings: SafListings? = null,
) : Node {
  override val uri: String = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString()

  override suspend fun children(): List<Node> = withContext(Dispatchers.IO) {
    val rows = listings?.get(docId, modified) ?: query().also { listings?.put(docId, modified, it) }
    rows.map { r -> SafNode(context, tree, r.docId, r.name, r.isDir, r.size, r.modified, listings) }
  }

  private fun query(): List<SafListings.Row> {
    val out = mutableListOf<SafListings.Row>()
    val projection = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
      DocumentsContract.Document.COLUMN_SIZE,
      DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )
    context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), projection, null, null, null)?.use { c ->
      while (c.moveToNext()) {
        out += SafListings.Row(
          c.getString(0), c.getString(1) ?: "?",
          c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
          if (c.isNull(3)) 0 else c.getLong(3),
          if (c.isNull(4)) 0 else c.getLong(4),
        )
      }
    }
    return out
  }

  companion object {
    fun root(context: Context, tree: Uri, listings: SafListings? = null): SafNode {
      val id = DocumentsContract.getTreeDocumentId(tree)
      val name = DocumentFile.fromTreeUri(context, tree)?.name ?: "?"
      // The top folder's own time isn't known without asking: it's always listed.
      return SafNode(context, tree, id, name, true, 0, 0, listings)
    }
  }
}

/**
 * Phone folders' listings from the last scan, by folder and its modified time. Only folders seen in
 * the latest scan are kept.
 */
class SafListings(private val file: File, private val reuse: Boolean = true) {
  data class Row(val docId: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long)

  private val old = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Row>>>()
  private val seen = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Row>>>()

  init {
    runCatching {
      val o = org.json.JSONObject(file.readText())
      for (k in o.keys()) {
        val e = o.getJSONObject(k)
        val a = e.getJSONArray("rows")
        old[k] = e.getLong("t") to (0 until a.length()).map { i ->
          a.getJSONArray(i).let { r -> Row(r.getString(0), r.getString(1), r.getBoolean(2), r.getLong(3), r.getLong(4)) }
        }
      }
    }
  }

  fun get(docId: String, modified: Long): List<Row>? =
    if (modified == 0L || !reuse) null else old[docId]?.takeIf { it.first == modified }?.second?.also { seen[docId] = modified to it }

  fun put(docId: String, modified: Long, rows: List<Row>) {
    if (modified != 0L) seen[docId] = modified to rows
  }

  fun save() {
    val o = org.json.JSONObject()
    seen.forEach { (k, v) ->
      o.put(k, org.json.JSONObject().put("t", v.first).put("rows", org.json.JSONArray().apply {
        v.second.forEach { r -> put(org.json.JSONArray().put(r.docId).put(r.name).put(r.isDir).put(r.size).put(r.modified)) }
      }))
    }
    file.writeText(o.toString())
  }
}

/** A file or folder on a share (WebDAV or SMB). */
class RemoteNode(private val folders: RemoteFolders, private val entry: RemoteEntry) : Node {
  override val name get() = entry.name
  override val uri get() = entry.uri
  override val isDir get() = entry.isDir
  override val size get() = entry.size
  override suspend fun children() = folders.list(entry.uri).map { RemoteNode(folders, it) }
}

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
class BookImporter(private val context: Context, private val db: AppDatabase, private val settings: Settings) {

  /** Where downloaded and unpacked books live. */
  val booksDir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "books").apply { mkdirs() }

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
    val found = java.util.concurrent.atomic.AtomicInteger()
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

  /** The language a file's tags give: the audio track's (.m4b), or ID3 TLAN / TXXX LANGUAGE (.mp3). */
  private fun tagLanguage(uri: String): String? {
    if (uri.extension() == "mp3") {
      return runCatching { openStream(uri)?.use { id3Language(it.buffered()) } }
        .onFailure { Log.w(TAG, "Can't read tags of $uri", it) }.getOrNull()
    }
    val ex = MediaExtractor()
    return try {
      val src = streamUrl(uri)
      ex.setDataSource(context, Uri.parse(src), settings.authFor(src)?.let { mapOf("Authorization" to it) })
      (0 until ex.trackCount).map { ex.getTrackFormat(it) }
        .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        ?.getString(MediaFormat.KEY_LANGUAGE).let(::normalizeLanguage)
    } catch (e: Exception) {
      null
    } finally {
      ex.release()
    }
  }

  /** Random access to a file on the phone, downloaded, or on the computer (by HTTP ranges). */
  fun openBytes(address: String): Bytes {
    val uri = streamUrl(address)
    val u = Uri.parse(uri)
    return when (u.scheme) {
      "http", "https" -> HttpBytes(uri, settings.authFor(uri))
      "file" -> FileChannelBytes(java.io.FileInputStream(File(u.path!!)).channel, null)
      else -> {
        val fd = context.contentResolver.openFileDescriptor(u, "r") ?: throw IOException("Can't open $uri")
        FileChannelBytes(java.io.FileInputStream(fd.fileDescriptor).channel, fd)
      }
    }
  }

  private class FileChannelBytes(private val ch: java.nio.channels.FileChannel, private val fd: android.os.ParcelFileDescriptor?) : Bytes {
    override val size = ch.size()
    override fun read(offset: Long, length: Int): ByteArray {
      val n = length.coerceAtMost((size - offset).coerceAtLeast(0).toInt())
      val buf = java.nio.ByteBuffer.allocate(n)
      while (buf.hasRemaining()) if (ch.read(buf, offset + buf.position()) < 0) break
      return buf.array()
    }
    override fun close() { ch.close(); fd?.close() }
  }

  private class HttpBytes(private val url: String, private val auth: String?) : Bytes {
    private fun request(range: String) = Request.Builder().url(url).header("Range", range).apply { auth?.let { header("Authorization", it) } }.build()
    override val size: Long = WebDav.client.newCall(request("bytes=0-0")).execute().use { r ->
      r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: throw IOException("No ranges from ${r.request.url.host}")
    }
    override fun read(offset: Long, length: Int): ByteArray {
      if (length <= 0 || offset >= size) return ByteArray(0)
      val end = (offset + length - 1).coerceAtMost(size - 1)
      return WebDav.client.newCall(request("bytes=$offset-$end")).execute().use { r ->
        if (r.code != 206) throw IOException("${r.code} reading $url")
        r.body.bytes()
      }
    }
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
      else openBytes(t.playUri).use { ChapterReader.read(it, ext) }
    }
    val chapters = bookChapters(perTrack).mapIndexed { i, (track, start, title) ->
      Chapter(book.id, i, track, start, title.ifBlank { "Chapter ${i + 1}" }, "file")
    }
    db.books().replaceChapters(book.id, chapters)
    db.books().setChaptersChecked(book.id)
    chapters.size
  }

  /** Reads a file on the phone or the computer; the caller closes it. */
  private fun openStream(address: String): java.io.InputStream? {
    val uri = streamUrl(address)
    val u = Uri.parse(uri)
    return when (u.scheme) {
      "http", "https" -> {
        val req = Request.Builder().url(uri).apply { settings.authFor(uri)?.let { header("Authorization", it) } }.build()
        val resp = WebDav.client.newCall(req).execute()
        if (!resp.isSuccessful) { resp.close(); null } else resp.body.byteStream()
      }
      "file" -> File(u.path!!).inputStream()
      else -> context.contentResolver.openInputStream(u)
    }
  }

  /** A file's length from its audio track, or 0. */
  private fun extractorDuration(address: String): Long {
    val uri = streamUrl(address)
    val ex = MediaExtractor()
    return try {
      ex.setDataSource(context, Uri.parse(uri), settings.authFor(uri)?.let { mapOf("Authorization" to it) })
      (0 until ex.trackCount).maxOfOrNull { ex.getTrackFormat(it).let { f -> if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L } } ?: 0L
    } catch (e: Exception) {
      Log.w(TAG, "Can't get the length of $uri", e)
      0L
    } finally {
      ex.release()
    }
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
      if (old != null && sameFiles(old, f) && old.durationMs > 0 && (old.coverUri != null || old.lookedUp) && !reread && !needsMp3Lengths(f)) continue
      runCatching { save(f, source.uri, addedAt = if (firstScan) 0 else System.currentTimeMillis()) }.onFailure { Log.w(TAG, "Can't add ${f.key}", it) }
    }
    val keys = found.map { it.key }.toSet()
    known.values.filter { it.sourceKey !in keys && !it.isDownloaded }.forEach { db.books().deleteBook(it.id) }
    found.size
  }

  /**
   * True if the book's files haven't changed since the last scan. Books from the first version
   * have no file sizes yet; they count as unchanged and get their sizes filled in.
   */
  private suspend fun sameFiles(book: Book, f: FoundBook): Boolean {
    val tracks = db.books().tracks(book.id)
    if (tracks.size != f.tracks.size || tracks.zip(f.tracks).any { (t, n) -> t.uri != n.first }) return false
    if (tracks.zip(f.tracks).all { (t, n) -> t.size == n.third }) return true
    if (tracks.any { it.size != 0L }) return false
    db.books().upsertTracks(tracks.zip(f.tracks).map { (t, n) -> t.copy(size = n.third) })
    return true
  }

  /** MP3s on shares, read before their lengths came from their headers: read again, once. */
  private fun needsMp3Length(uri: String) = !settings.mp3LengthsFixed && uri.extension() == "mp3" && isShareUri(uri)
  private fun needsMp3Lengths(f: FoundBook) = f.tracks.any { needsMp3Length(it.first) }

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
      val old = known[uri]?.takeIf { it.size == size && it.durationMs > 0 && !needsMp3Length(uri) }
      if (old != null && i > 0) return@mapIndexed old.copy(idx = i)
      try {
        setSource(retriever, uri)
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
          language = tagLanguage(uri)
        }
      } catch (e: Exception) {
        Log.w(TAG, "Can't read $uri", e)
      }
      // Some big .m4b files have no length in their tags ("Leviathan Falls", 1.1 GB); the audio track has it.
      // An MP3's own header has its exact length; Android guesses it for files on a share.
      if (uri.extension() == "mp3") runCatching { openStream(uri)?.use { mp3HeaderDurationMs(it.buffered()) } }.getOrNull()?.let { duration = it }
      if (duration <= 0) duration = extractorDuration(uri)
      // Or the player learned it ([pl.ninozaur.audiobooks.data.BookDao.setUnknownDuration]).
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

  private fun setSource(retriever: MediaMetadataRetriever, address: String) {
    val uri = streamUrl(address)
    val u = Uri.parse(uri)
    when (u.scheme) {
      "file" -> retriever.setDataSource(u.path)
      "http", "https" -> retriever.setDataSource(uri, settings.authFor(uri)?.let { mapOf("Authorization" to it) } ?: emptyMap())
      else -> retriever.setDataSource(context, u)
    }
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
        if (!resp.isSuccessful) throw IOException("Server answered ${resp.code} for ${out.name}")
        val append = resp.code == 206
        copy(resp.body.byteStream(), part, append, if (append) have else 0, progress)
      }
    } else {
      val input = context.contentResolver.openInputStream(u) ?: throw IOException("Can't open $uri")
      copy(input, part, false, 0, progress)
    }
    if (!part.renameTo(out)) throw IOException("Can't save ${out.name}")
  }

  private suspend fun copy(input: java.io.InputStream, part: File, append: Boolean, start: Long, progress: suspend (Long) -> Unit) {
    val buf = ByteArray(256 * 1024)
    var written = start
    var lastReport = 0L
    input.use { i ->
      java.io.FileOutputStream(part, append).use { o ->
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

  /** Deletes a book's downloaded copy; it streams from the share again. */
  suspend fun removeDownload(book: Book) = withContext(Dispatchers.IO) {
    book.localDir?.let { File(it).deleteRecursively() }
    db.books().replaceTracks(book.copy(localDir = null), db.books().tracks(book.id).map { it.copy(localUri = null) })
  }

  /**
   * Deletes the copy of a book on this phone, keeping it in the library on the computer with its
   * place, star and speed: a download is removed; files in a phone folder are deleted, and the
   * share's copy, hidden behind them till now, takes over.
   */
  suspend fun deleteLocalCopy(book: Book) = withContext(Dispatchers.IO) {
    if (book.isRemote) return@withContext removeDownload(book)
    val dao = db.books()
    val twin = dao.allCopies().filter { it.hiddenBy == book.id && it.isRemote }.minByOrNull { it.addedAt }
      ?: error("This book isn't on the computer too")
    val (idx, pos) = positionAt(dao.tracks(twin.id), absoluteMs(book, dao.tracks(book.id)))
    if (!DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(book.sourceKey))) error("Can't delete the files")
    dao.upsertBook(
      twin.copy(
        trackIndex = idx, positionMs = pos, lastPlayedAt = book.lastPlayedAt, finished = book.finished,
        speed = book.speed, starred = book.starred || twin.starred, hiddenBy = null,
        coverUri = twin.coverUri ?: book.coverUri?.takeIf { "/covers/" in it },
      )
    )
    dao.allCopies().filter { it.hiddenBy == book.id && it.id != twin.id }.forEach { dao.setHiddenBy(it.id, twin.id) }
    dao.deleteBook(book.id)
  }

  /** Removes a book from the library and deletes its downloaded copy. */
  suspend fun delete(book: Book) = withContext(Dispatchers.IO) {
    db.books().deleteBook(book.id)
    book.localDir?.let { File(it).deleteRecursively() }
    book.coverUri?.let { Uri.parse(it) }?.takeIf { it.scheme == "file" && it.path!!.startsWith(coversDir.path) }?.let { File(it.path!!).delete() }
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
     * Unpacks a zip, dropping a single wrapping folder and macOS junk. Polish zips made on Windows
     * often store names in CP852 instead of UTF-8, so that is tried when UTF-8 fails.
     */
    fun unzip(zip: File, dest: File) {
      val root = dest.canonicalPath
      unzipEntries(zip) { path, input ->
        val out = File(dest, path)
        require(out.canonicalPath.startsWith(root + File.separator)) { "Bad zip entry $path" }
        out.parentFile?.mkdirs()
        out.outputStream().use { input.copyTo(it) }
      }
    }

    /** Calls [write] with each file's path (wrapper folder removed) and contents. */
    fun unzipEntries(zip: File, write: (String, java.io.InputStream) -> Unit) {
      val zf = listOf(Charsets.UTF_8, Charset.forName("CP852")).firstNotNullOfOrNull { cs ->
        // A wrong charset fails either when opening (JVM) or when reading names (some Androids).
        val z = try {
          ZipFile(zip, cs)
        } catch (e: java.util.zip.ZipException) {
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
