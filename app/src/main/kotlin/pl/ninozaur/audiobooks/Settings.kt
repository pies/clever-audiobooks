package pl.ninozaur.audiobooks

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.map
import okhttp3.Credentials
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.audio.Whisper
import pl.ninozaur.audiobooks.library.LibraryFilter
import pl.ninozaur.audiobooks.metadata.LibrarySort
import pl.ninozaur.audiobooks.metadata.relookWrongPolish
import pl.ninozaur.audiobooks.playback.Sound
import pl.ninozaur.audiobooks.playback.SoundOption
import pl.ninozaur.audiobooks.remote.Server
import pl.ninozaur.audiobooks.remote.isShareUri
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * A phone folder the app may no longer read: after a backup is restored (a reinstall, a new
 * phone), Android doesn't give back folder access; choosing the folder again does.
 */
fun Context.needsAccess(source: Source): Boolean =
  !source.isRemote && contentResolver.persistedUriPermissions.none { it.uri.toString() == source.uri && it.isReadPermission }

/** A place the library lists books from: a phone folder (content:// tree) or a shared folder (http:// or smb://). */
data class Source(val uri: String, val name: String) {
  val isRemote: Boolean get() = isShareUri(uri)
}

/** Small settings kept in SharedPreferences. */
class Settings(private val prefs: SharedPreferences) {
  private fun <T> pref(get: (String, T) -> T, put: SharedPreferences.Editor.(String, T) -> Unit, key: String, default: T) =
    object : ReadWriteProperty<Any?, T> {
      override fun getValue(thisRef: Any?, property: KProperty<*>) = get(key, default)
      override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = prefs.edit().apply { put(key, value) }.apply()
    }
  private fun bool(key: String, default: Boolean) = pref(prefs::getBoolean, { k, v -> putBoolean(k, v) }, key, default)
  private fun long(key: String, default: Long) = pref(prefs::getLong, { k, v -> putLong(k, v) }, key, default)
  private fun int(key: String, default: Int) = pref(prefs::getInt, { k, v -> putInt(k, v) }, key, default)
  private fun string(key: String, default: String) = pref({ k, d -> prefs.getString(k, d) ?: d }, { k, v -> putString(k, v) }, key, default)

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
  var fromShare by string("fromShare", "book")

  /** The share a URL belongs to, by either of its addresses. */
  fun serverFor(url: String): Server? =
    servers.mapNotNull { s -> s.addresses.filter { url.startsWith(it.trimEnd('/')) }.maxOfOrNull { it.length }?.let { s to it } }
      .maxByOrNull { it.second }?.first

  /** The Authorization header for a URL on a share that needs a login. */
  fun authFor(url: String): String? = serverFor(url)?.takeIf { it.user.isNotBlank() }?.let { Credentials.basic(it.user, it.pass) }

  /** [authFor] as request headers. */
  fun authHeaders(url: String): Map<String, String>? = authFor(url)?.let { mapOf("Authorization" to it) }

  /**
   * The phone folder zips are unpacked into: the one the user chose, else the first phone folder
   * in the library.
   */
  var libraryFolder: String?
    get() = prefs.getString("libraryFolder", null)?.takeIf { f -> sources.any { it.uri == f } }
      ?: sources.firstOrNull { !it.isRemote }?.uri
    set(v) = prefs.edit().putString("libraryFolder", v).apply()

  /** When the whole library was last opened; books added after it count as new. */
  var libraryBrowsedAt by long("libraryBrowsedAt", 0)
  /** Books added after this show as "New": set as each full scan starts, so they stay new until the next one. */
  var newSince by long("newSince", 0)

  /** Last sleep timer chosen, in ms (-1: end of chapter). */
  var sleepDurationMs by long("sleepDurationMs", 30 * 60_000L)

  var sleepFadeMs by long("sleepFadeMs", 30_000L)

  var sleepRewindMs by long("sleepRewindMs", 10_000L)

  var shakeToExtend by bool("shakeToExtend", true)

  /** The library's filter: the ticked choices (all of them: no filter). */
  var libraryFilter: Set<LibraryFilter>
    get() = prefs.getString("libraryFilter", null)?.split(',')
      ?.mapNotNull { n -> LibraryFilter.entries.firstOrNull { it.name == n } }?.toSet()
      ?: LibraryFilter.all
    set(v) = prefs.edit().putString("libraryFilter", v.joinToString(",") { it.name }).apply()

  var librarySort: LibrarySort
    get() = runCatching { LibrarySort.valueOf(prefs.getString("librarySort", null)!!) }
      .getOrDefault(LibrarySort.SURNAME)
    set(v) = prefs.edit().putString("librarySort", v.name).apply()

  /** Folded author and series headers in the library. */
  var folded: Set<String>
    get() = prefs.getStringSet("folded", emptySet())!!
    set(v) = prefs.edit().putStringSet("folded", v).apply()

  /** When the last full scan finished. */
  var scannedAt by long("scannedAt", 0)

  var namingVersion by int("namingVersion", 1)

  /** One-time corrections of the library done (see [relookWrongPolish]). */
  var libraryFixes by int("libraryFixes", 0)

  var lastBookId by long("lastBookId", -1)

  // ---------- playback ----------
  var skipBackMs by long("skipBackMs", 30_000L)

  var skipForwardMs by long("skipForwardMs", 30_000L)

  /** The first-run guide has been seen (or skipped by an install that already had folders). */
  var welcomed by bool("welcomed", false)

  /** Step back more the longer playback was paused (else a fixed 3 seconds). */
  var smartRewind by bool("smartRewind", true)

  /**
   * Sound options for books without their own: whether each is on for all books, and the level it
   * uses (also when turned on for one book).
   */
  fun soundOn(o: SoundOption): Boolean = prefs.getBoolean("sound.on.${o.key}", false)

  fun setSoundOn(o: SoundOption, on: Boolean) = prefs.edit().putBoolean("sound.on.${o.key}", on).apply()

  fun soundLevel(o: SoundOption): Int =
    prefs.getInt("sound.level.${o.key}", if (o == SoundOption.SKIP) 1 else 2).coerceIn(1, o.max)

  fun setSoundLevel(o: SoundOption, level: Int) = prefs.edit().putInt("sound.level.${o.key}", level).apply()

  // ---------- sleep ----------
  /** Start the sleep timer by itself when playback starts at night. */
  var nightTimer by bool("nightTimer", false)

  /** The night, in minutes after midnight: from [nightFrom] to [nightTo] (next morning). */
  var nightFrom by int("nightFrom", 22 * 60)

  var nightTo by int("nightTo", 6 * 60)

  // ---------- downloads ----------
  /** Download books on the bedside table from the computer (on WiFi, while charging). */
  var autoDownload by bool("autoDownload", true)

  /** Remove downloads of books finished a week ago or more. */
  var removeFinishedDownloads by bool("removeFinishedDownloads", true)

  // ---------- library ----------
  /** Listen to books whose language tags and lookups can't tell (Whisper). */
  var languageDetection by bool("languageDetection", true)

  /** Listen for spoken chapter announcements in long books without chapters (Whisper, while charging). */
  var whisperChapters by bool("whisperChapters", true)

  // ---------- bug reports ----------
  /** Keep the activity log (a week of what the app did, for bug reports). */
  var activityLog by bool("activityLog", true)

  /** The newest of Android's records of how the app ended that's been read. */
  var exitsSeenAt by long("exitsSeenAt", 0)

  /** "Next in series" suggestions the user dismissed. */
  var dismissedNext: Set<String>
    get() = prefs.getStringSet("dismissedNext", emptySet())!!
    set(v) = prefs.edit().putStringSet("dismissedNext", v).apply()
}
