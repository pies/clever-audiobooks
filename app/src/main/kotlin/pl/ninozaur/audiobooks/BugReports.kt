package pl.ninozaur.audiobooks

import android.os.Build
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import pl.ninozaur.audiobooks.library.LookupApi

/**
 * Bug reports, sent only when the listener taps Send: what they wrote, the app and phone, the
 * settings, the last crash if there's one, the [Trail] activity log (unless they leave it out) and
 * the library (if they put it in). They go to the
 * lookup service, which keeps them for the developer; a build without the service opens a GitHub
 * issue instead, for the listener to read and post (without the log, which a public issue mustn't hold).
 */
object BugReports {
  /** Reports go to the service (with the log); else to a GitHub issue. */
  val toService get() = LookupApi.enabled

  /** At most this much log goes (its newest part): about a week of normal use. */
  private const val MAX_LOG_CHARS = 12_000_000

  /** The app and the phone, as a report starts. */
  fun about(): String = buildString {
    appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.FLAVOR}${BuildConfig.BUILD_TYPE.takeIf { it != "release" }?.let { " $it" } ?: ""}${BuildConfig.GIT_COMMIT.takeIf { it.isNotEmpty() }?.let { ", $it" } ?: ""})")
    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}")
    appendLine("Time zone: ${java.time.ZonedDateTime.now().let { "${it.zone.id} (${it.offset.id})" }}")
  }

  /**
   * The settings as they are now, and whether each library folder can still be read or reached.
   * Shared folders keep their names and addresses but not their logins; the Google account used
   * for sync is only said to be there.
   */
  fun settings(context: Context): JSONObject =
    settings(context.getSharedPreferences("settings", Context.MODE_PRIVATE).all).put("inEffect", inEffect(context, context.app.settings))
      .put("folderAccess", runCatching { Diagnostics.folders(context) }.getOrElse { "can't read: $it" })

  /** Every setting's value in use, defaults included (stored settings hold only what was changed). */
  private fun inEffect(context: Context, s: Settings): JSONObject = JSONObject()
    .put("language", AppLanguage.current(context))
    .put("skipBackMs", s.skipBackMs).put("skipForwardMs", s.skipForwardMs).put("smartRewind", s.smartRewind)
    .put("sound", JSONObject().apply {
      pl.ninozaur.audiobooks.playback.SoundOption.entries.forEach { o -> put(o.key, JSONObject().put("on", s.soundOn(o)).put("level", s.soundLevel(o))) }
    })
    .put("sleepDurationMs", s.sleepDurationMs).put("sleepFadeMs", s.sleepFadeMs).put("sleepRewindMs", s.sleepRewindMs)
    .put("shakeToExtend", s.shakeToExtend).put("nightTimer", s.nightTimer).put("nightFrom", s.nightFrom).put("nightTo", s.nightTo)
    .put("fromShare", s.fromShare).put("autoDownload", s.autoDownload).put("removeFinishedDownloads", s.removeFinishedDownloads)
    .put("languageDetection", s.languageDetection).put("whisperChapters", s.whisperChapters)
    .put("librarySort", s.librarySort.name).put("libraryFilter", JSONArray(s.libraryFilter.map { it.name }.sorted()))
    .put("libraryFolder", s.libraryFolder).put("sources", JSONArray(s.sources.map { JSONObject().put("name", it.name).put("uri", it.uri) }))
    .put("lastBookId", s.lastBookId).put("newSince", s.newSince).put("scannedAt", s.scannedAt)
    .put("activityLog", s.activityLog).put("welcomed", s.welcomed)

  internal fun settings(prefs: Map<String, Any?>): JSONObject {
    val out = JSONObject()
    for ((k, v) in prefs.toSortedMap()) {
      out.put(k, when {
        k == "servers" -> runCatching {
          val all = JSONArray(v as String)
          JSONArray((0 until all.length()).map { i ->
            all.getJSONObject(i).let { o ->
              JSONObject().put("name", o.optString("name")).put("url", o.optString("url")).put("alt", o.optString("alt"))
                .put("login", o.optString("user").isNotEmpty() || o.optString("pass").isNotEmpty())
            }
          })
        }.getOrDefault("?")
        k.contains("account", ignoreCase = true) || k.contains("pass", ignoreCase = true) || k.contains("token", ignoreCase = true) ->
          if (v == null || v == "") "" else "(set)"
        v is Set<*> -> JSONArray(v.toList())
        else -> v
      })
    }
    return out
  }

  /**
   * The whole library, hidden books too: each book as the app keeps it (title, author, series,
   * language, where it's stored, where the listener is, bedside table, finished, hidden, sound),
   * with its files and chapters.
   */
  suspend fun library(context: Context): JSONArray {
    val dao = context.app.db.books()
    val books = (dao.allCopies() + dao.hiddenBooks()).distinctBy { it.id }.sortedBy { it.id }
    return JSONArray(books.map { b ->
      JSONObject()
        .put("id", b.id).put("title", b.title).put("author", b.author)
        .put("series", b.series).put("seriesIndex", b.seriesIndex?.toDouble()).put("language", b.language)
        .put("source", b.sourceKey).put("sourceId", b.sourceId).put("downloadedTo", b.localDir).put("cover", b.coverUri)
        .put("durationMs", b.durationMs).put("trackIndex", b.trackIndex).put("positionMs", b.positionMs)
        .put("speed", b.speed.toDouble()).put("carSpeed", b.carSpeed?.toDouble())
        .put("lastPlayedAt", b.lastPlayedAt).put("addedAt", b.addedAt)
        .put("bedsideTable", b.starred).put("finished", b.finished).put("finishedAt", b.finishedAt)
        .put("hidden", b.hidden).put("hiddenBy", b.hiddenBy)
        .put("asleepTrack", b.asleepTrack).put("asleepMs", b.asleepMs)
        .put("audio", b.audio).put("carAudio", b.carAudio)
        .put("lookedUp", b.lookedUp).put("lookupTries", b.lookupTries)
        .put("chaptersChecked", b.chaptersChecked).put("whisperChecked", b.whisperChecked)
        .put("files", JSONArray(dao.tracks(b.id).map { t ->
          JSONObject().put("idx", t.idx).put("title", t.title).put("uri", t.uri).put("durationMs", t.durationMs)
            .put("size", t.size).put("downloaded", t.localUri != null)
        }))
        .put("chapters", JSONArray(dao.chapters(b.id).map { c ->
          JSONObject().put("file", c.trackIdx).put("startMs", c.startMs).put("title", c.title).put("source", c.source)
        }))
    })
  }

  /** Sends a report; false when it couldn't be (no network, or the service didn't take it). */
  suspend fun send(
    context: Context, text: String, crash: String?,
    includeLog: Boolean, includeAndroidLog: Boolean, includeState: Boolean, includeLibrary: Boolean,
  ): Boolean = withContext(Dispatchers.IO) {
    val log = if (includeLog && Trail.enabled) Trail.read().takeLast(MAX_LOG_CHARS) else null
    val androidLog = if (includeAndroidLog) Diagnostics.logcat() else null
    val state = if (includeState) Diagnostics.state(context) else null
    val library = if (includeLibrary) runCatching { library(context) }.onFailure { Trail.w("BugReport", "Can't read the library", it) }.getOrNull() else null
    val json = JSONObject()
      .put("text", text.trim())
      .put("about", about())
      .put("sentAt", java.time.OffsetDateTime.now().toString())
      .apply { crash?.let { put("crash", it) } }
      .put("settings", settings(context))
      .apply { state?.let { put("state", it) } }
      .apply { library?.let { put("library", it) } }
      .apply { log?.let { put("log", it) } }
      .apply { androidLog?.let { put("androidLog", it) } }
      .toString()
    val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(json.toByteArray()) } }.toByteArray()
    val request = Request.Builder()
      .url("${BuildConfig.LOOKUP_API_URL.trimEnd('/')}/v1/reports")
      .header("X-API-Key", BuildConfig.LOOKUP_API_KEY)
      .header("Content-Encoding", "gzip")
      .post(zipped.toRequestBody("application/json".toMediaType()))
      .build()
    val client = pl.ninozaur.audiobooks.remote.WebDav.client.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()
    runCatching { client.newCall(request).execute().use { it.isSuccessful.also { ok -> if (!ok) Trail.w("BugReport", "HTTP ${it.code}") } } }
      .onFailure { Trail.w("BugReport", "Can't send: ${it.message}") }
      .getOrDefault(false)
      .also { if (it) Trail.i("BugReport", "Sent (${zipped.size / 1024} KB${if (log != null) ", with the log" else ""}${if (androidLog != null) ", Android's log" else ""}${if (state != null) ", the state" else ""}${if (library != null) ", with the library" else ""})") }
  }
}
