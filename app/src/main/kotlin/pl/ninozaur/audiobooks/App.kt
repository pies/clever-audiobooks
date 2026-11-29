package pl.ninozaur.audiobooks

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.launch
import okhttp3.Credentials
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.library.BookImporter
import pl.ninozaur.audiobooks.library.LibraryScanWorker
import pl.ninozaur.audiobooks.remote.Server

class App : Application() {
  lateinit var db: AppDatabase
  lateinit var importer: BookImporter
  lateinit var settings: Settings

  /**
   * The library, read once for the whole app from its start and kept up to date: screens show it
   * straight away instead of an empty bedside table ("0 books") until their own read finishes.
   * Null until the first read.
   */
  lateinit var library: kotlinx.coroutines.flow.StateFlow<List<pl.ninozaur.audiobooks.data.BookProgress>?>
  /** For work that must finish even when the screen that started it goes away. */
  val scope = kotlinx.coroutines.MainScope()

  /** Books all of whose files are on the phone (they play without the network). */
  val fullyLocal: kotlinx.coroutines.flow.StateFlow<Set<Long>> by lazy {
    db.books().observeFullyLocal().map { it.toSet() }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptySet())
  }

  /** Whether a book can play right now: on the phone, or its share answers (a book on a share that's out of reach can't). */
  fun playableNow(book: pl.ninozaur.audiobooks.data.Book): Boolean =
    !book.isRemote || book.id in fullyLocal.value || pl.ninozaur.audiobooks.remote.Shares.isReachable(book.sourceKey)

  override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLanguage.wrap(base))

  override fun onCreate() {
    super.onCreate()
    CrashReports.install(this)
    AppLanguage.apply(this)
    db = AppDatabase.create(this)
    library = db.books().observeLibrary().stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    settings = Settings(getSharedPreferences("settings", MODE_PRIVATE))
    // SMB files are played and read through a local proxy, which needs each share's login.
    pl.ninozaur.audiobooks.remote.SmbProxy.serverFor = { settings.serverFor(it) }
    // Which shares answer now, and by which address; checked again whenever the network changes.
    pl.ninozaur.audiobooks.remote.Shares.servers = { settings.servers }
    pl.ninozaur.audiobooks.remote.Shares.start(this, scope)
    // Chapters heard before titles were tidied ("Chapter 1. The plague The snow came down…") are
    // tidied once.
    if (!settings.chapterTitlesTidied) scope.launch {
      val dao = db.books()
      for (c in dao.heardChapters()) {
        val tidy = pl.ninozaur.audiobooks.library.parseAnnouncement(c.title)?.title ?: continue
        if (tidy != c.title) dao.setChapterTitle(c.bookId, c.idx, tidy)
      }
      settings.chapterTitlesTidied = true
    }
    // Publishers' collections saved as series before they were told apart: cleared, once.
    if (!settings.collectionsCleared) scope.launch {
      val dao = db.books()
      dao.allCopies().filter { b -> b.series?.let { pl.ninozaur.audiobooks.library.notSeries(it, b.author) } == true }.forEach { dao.clearSeries(it.id) }
      settings.collectionsCleared = true
    }
    // Nothing counts as new before the library has ever been opened.
    if (settings.libraryBrowsedAt == 0L) settings.libraryBrowsedAt = System.currentTimeMillis()
    settings.migrateFolders { uri -> androidx.documentfile.provider.DocumentFile.fromTreeUri(this, android.net.Uri.parse(uri))?.name }
    importer = BookImporter(this, db, settings)
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(DOWNLOAD_CHANNEL, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW)
    )
    // After a restore from backup, covers other than chosen ones are missing: forget them, so the
    // scan and the lookup bring them back.
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      // Covers chosen before they had their own folder (the only covers in the backup) move there.
      val custom = java.io.File(filesDir, "custom-covers").apply { mkdirs() }
      db.books().allCopies().filter { it.coverUri?.contains("/covers/custom-") == true }.forEach { b ->
        val old = java.io.File(android.net.Uri.parse(b.coverUri).path!!)
        val moved = java.io.File(custom, old.name)
        if (old.exists() && old.renameTo(moved)) db.books().upsertBook(b.copy(coverUri = android.net.Uri.fromFile(moved).toString()))
      }
      db.books().allCopies().filter { b ->
        b.coverUri?.startsWith("file:") == true && !java.io.File(android.net.Uri.parse(b.coverUri).path!!).exists()
      }.forEach { db.books().forgetCover(it.id) }
    }
    // Rescan on start unless a scan finished in the last 3 hours, and every few hours in the
    // background. (The library's refresh button, and new folders, scan straight away.)
    LibraryScanWorker.startIfStale(this)
    LibraryScanWorker.schedule(this)
    pl.ninozaur.audiobooks.library.AutoDownloadWorker.schedule(this)
    pl.ninozaur.audiobooks.library.Sync.init(this)
  }

  companion object {
    const val DOWNLOAD_CHANNEL = "downloads"
  }
}

val Context.app: App get() = applicationContext as App

/**
 * A phone folder the app may no longer read: after a backup is restored (a reinstall, a new
 * phone), Android doesn't give back folder access; choosing the folder again does.
 */
fun Context.needsAccess(source: Source): Boolean =
  !source.isRemote && contentResolver.persistedUriPermissions.none { it.uri.toString() == source.uri && it.isReadPermission }

/** A place the library lists books from: a phone folder (content:// tree) or a shared folder (http:// or smb://). */
data class Source(val uri: String, val name: String) {
  val isRemote: Boolean get() = pl.ninozaur.audiobooks.remote.isShareUri(uri)
}

/** Small settings kept in SharedPreferences. */
class Settings(private val prefs: SharedPreferences) {
  var sources: List<Source>
    get() = prefs.getString("sources", "[]")!!.let(::JSONArray).let { arr ->
      (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Source(o.getString("uri"), o.getString("name")) } }
    }
    set(v) {
      val arr = JSONArray()
      v.forEach { arr.put(JSONObject().put("uri", it.uri).put("name", it.name)) }
      prefs.edit().putString("sources", arr.toString()).apply()
    }

  fun addSource(source: Source) {
    sources = sources.filter { it.uri != source.uri } + source
  }

  var servers: List<Server>
    get() {
      val arr = JSONArray(prefs.getString("servers", "[]"))
      return (0 until arr.length()).map { i ->
        arr.getJSONObject(i).let { Server(it.getString("name"), it.getString("url"), it.getString("user"), it.getString("pass"), it.optString("alt")) }
      }
    }
    set(v) {
      val arr = JSONArray()
      v.forEach { arr.put(JSONObject().put("name", it.name).put("url", it.baseUrl).put("user", it.user).put("pass", it.pass).put("alt", it.altUrl)) }
      prefs.edit().putString("servers", arr.toString()).apply()
    }

  fun saveServer(server: Server) {
    servers = servers.filter { it.baseUrl != server.baseUrl } + server
  }

  /**
   * When a book plays from a share: "stream" it only, download the next "hour", or download the whole
   * "book" (the default) — so it keeps playing after leaving the WiFi.
   */
  var fromShare: String
    get() = prefs.getString("fromShare", "book")!!
    set(v) = prefs.edit().putString("fromShare", v).apply()

  /** The share a URL belongs to, by either of its addresses. */
  fun serverFor(url: String): Server? =
    servers.mapNotNull { s -> s.addresses.filter { url.startsWith(it.trimEnd('/')) }.maxOfOrNull { it.length }?.let { s to it } }
      .maxByOrNull { it.second }?.first

  /** The Authorization header for a URL on a share that needs a login. */
  fun authFor(url: String): String? = serverFor(url)?.takeIf { it.user.isNotBlank() }?.let { Credentials.basic(it.user, it.pass) }

  /**
   * The phone folder zips are unpacked into: the one the user chose, else the first phone folder
   * in the library.
   */
  var libraryFolder: String?
    get() = prefs.getString("libraryFolder", null)?.takeIf { f -> sources.any { it.uri == f } }
      ?: sources.firstOrNull { !it.isRemote }?.uri
    set(v) = prefs.edit().putString("libraryFolder", v).apply()

  /** Phone folders saved by the first version, before shares were sources too. */
  fun migrateFolders(nameOf: (String) -> String?) {
    val old = prefs.getStringSet("folders", null) ?: return
    old.forEach { addSource(Source(it, nameOf(it) ?: "Phone folder")) }
    prefs.edit().remove("folders").remove("knownZips").apply()
  }

  /** When the whole library was last opened; books added after it count as new. */
  var libraryBrowsedAt: Long
    get() = prefs.getLong("libraryBrowsedAt", 0)
    set(v) = prefs.edit().putLong("libraryBrowsedAt", v).apply()

  /** Last sleep timer chosen, in ms (-1: end of chapter). */
  var sleepDurationMs: Long
    get() = prefs.getLong("sleepDurationMs", 30 * 60_000L)
    set(v) = prefs.edit().putLong("sleepDurationMs", v).apply()

  var sleepFadeMs: Long
    get() = prefs.getLong("sleepFadeMs", 30_000L)
    set(v) = prefs.edit().putLong("sleepFadeMs", v).apply()

  var sleepRewindMs: Long
    get() = prefs.getLong("sleepRewindMs", 10_000L)
    set(v) = prefs.edit().putLong("sleepRewindMs", v).apply()

  var shakeToExtend: Boolean
    get() = prefs.getBoolean("shakeToExtend", true)
    set(v) = prefs.edit().putBoolean("shakeToExtend", v).apply()

  /** Folded author and series headers in the library. */
  var chapterTitlesTidied: Boolean
    get() = prefs.getBoolean("chapterTitlesTidied", false)
    set(v) = prefs.edit().putBoolean("chapterTitlesTidied", v).apply()

  /** The library's filter: the ticked choices (all of them: no filter). */
  var libraryFilter: Set<pl.ninozaur.audiobooks.library.LibraryFilter>
    get() = prefs.getString("libraryFilter", null)?.split(',')
      ?.mapNotNull { n -> pl.ninozaur.audiobooks.library.LibraryFilter.entries.firstOrNull { it.name == n } }?.toSet()
      ?: pl.ninozaur.audiobooks.library.LibraryFilter.all
    set(v) = prefs.edit().putString("libraryFilter", v.joinToString(",") { it.name }).apply()

  var librarySort: pl.ninozaur.audiobooks.library.LibrarySort
    get() = runCatching { pl.ninozaur.audiobooks.library.LibrarySort.valueOf(prefs.getString("librarySort", null)!!) }
      .getOrDefault(pl.ninozaur.audiobooks.library.LibrarySort.SURNAME)
    set(v) = prefs.edit().putString("librarySort", v.name).apply()

  var folded: Set<String>
    get() = prefs.getStringSet("folded", emptySet())!!
    set(v) = prefs.edit().putStringSet("folded", v).apply()

  /** Lengths of MP3s on shares read from their headers (once, for books scanned before). */
  var mp3LengthsFixed: Boolean
    get() = prefs.getBoolean("mp3Lengths2", false)
    set(v) = prefs.edit().putBoolean("mp3Lengths2", v).apply()

  var collectionsCleared: Boolean
    get() = prefs.getBoolean("collectionsCleared", false)
    set(v) = prefs.edit().putBoolean("collectionsCleared", v).apply()

  /** When the last full scan finished. */
  var scannedAt: Long
    get() = prefs.getLong("scannedAt", 0)
    set(v) = prefs.edit().putLong("scannedAt", v).apply()

  var namingVersion: Int
    get() = prefs.getInt("namingVersion", 1)
    set(v) = prefs.edit().putInt("namingVersion", v).apply()

  var lastBookId: Long
    get() = prefs.getLong("lastBookId", -1)
    set(v) = prefs.edit().putLong("lastBookId", v).apply()

  // ---------- playback ----------
  var skipBackMs: Long
    get() = prefs.getLong("skipBackMs", 30_000L)
    set(v) = prefs.edit().putLong("skipBackMs", v).apply()

  var skipForwardMs: Long
    get() = prefs.getLong("skipForwardMs", 30_000L)
    set(v) = prefs.edit().putLong("skipForwardMs", v).apply()

  /** Step back more the longer playback was paused (else a fixed 3 seconds). */
  /** The first-run guide has been seen (or skipped by an install that already had folders). */
  var welcomed: Boolean
    get() = prefs.getBoolean("welcomed", false)
    set(v) = prefs.edit().putBoolean("welcomed", v).apply()

  var smartRewind: Boolean
    get() = prefs.getBoolean("smartRewind", true)
    set(v) = prefs.edit().putBoolean("smartRewind", v).apply()

  /**
   * Sound options for books without their own: whether each is on for all books, and the level it
   * uses (also when turned on for one book).
   */
  fun soundOn(o: pl.ninozaur.audiobooks.playback.SoundOption): Boolean = prefs.getBoolean("sound.on.${o.key}", when (o) {
    // From before the options: these two were plain switches.
    pl.ninozaur.audiobooks.playback.SoundOption.EVEN -> prefs.getBoolean("evenVolume", false)
    pl.ninozaur.audiobooks.playback.SoundOption.SKIP -> prefs.getBoolean("skipSilence", false)
    else -> false
  })

  fun setSoundOn(o: pl.ninozaur.audiobooks.playback.SoundOption, on: Boolean) = prefs.edit().putBoolean("sound.on.${o.key}", on).apply()

  fun soundLevel(o: pl.ninozaur.audiobooks.playback.SoundOption): Int =
    prefs.getInt("sound.level.${o.key}", if (o == pl.ninozaur.audiobooks.playback.SoundOption.SKIP) 1 else 2).coerceIn(1, o.max)

  fun setSoundLevel(o: pl.ninozaur.audiobooks.playback.SoundOption, level: Int) = prefs.edit().putInt("sound.level.${o.key}", level).apply()

  // ---------- sleep ----------
  /** Start the sleep timer by itself when playback starts at night. */
  var nightTimer: Boolean
    get() = prefs.getBoolean("nightTimer", false)
    set(v) = prefs.edit().putBoolean("nightTimer", v).apply()

  /** The night, in minutes after midnight: from [nightFrom] to [nightTo] (next morning). */
  var nightFrom: Int
    get() = prefs.getInt("nightFrom", 22 * 60)
    set(v) = prefs.edit().putInt("nightFrom", v).apply()

  var nightTo: Int
    get() = prefs.getInt("nightTo", 6 * 60)
    set(v) = prefs.edit().putInt("nightTo", v).apply()

  // ---------- downloads ----------
  /** Download books on the bedside table from the computer (on WiFi, while charging). */
  var autoDownload: Boolean
    get() = prefs.getBoolean("autoDownload", true)
    set(v) = prefs.edit().putBoolean("autoDownload", v).apply()

  /** Remove downloads of books finished a week ago or more. */
  var removeFinishedDownloads: Boolean
    get() = prefs.getBoolean("removeFinishedDownloads", true)
    set(v) = prefs.edit().putBoolean("removeFinishedDownloads", v).apply()

  // ---------- library ----------
  /** Listen to books whose language tags and lookups can't tell (Whisper). */
  var languageDetection: Boolean
    get() = prefs.getBoolean("languageDetection", true)
    set(v) = prefs.edit().putBoolean("languageDetection", v).apply()

  /** Listen for spoken chapter announcements in long books without chapters (Whisper, while charging). */
  var whisperChapters: Boolean
    get() = prefs.getBoolean("whisperChapters", true)
    set(v) = prefs.edit().putBoolean("whisperChapters", v).apply()

  /** "Next in series" suggestions the user dismissed. */
  var dismissedNext: Set<String>
    get() = prefs.getStringSet("dismissedNext", emptySet())!!
    set(v) = prefs.edit().putStringSet("dismissedNext", v).apply()
}
