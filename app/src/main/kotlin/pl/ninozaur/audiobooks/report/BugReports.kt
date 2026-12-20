package pl.ninozaur.audiobooks.report

import android.content.Context
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.App
import pl.ninozaur.audiobooks.AppLanguage
import pl.ninozaur.audiobooks.BuildConfig
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Chapter
import pl.ninozaur.audiobooks.metadata.LookupApi
import pl.ninozaur.audiobooks.metadata.authors
import pl.ninozaur.audiobooks.playback.SoundOption
import pl.ninozaur.audiobooks.remote.WebDav
import java.io.ByteArrayOutputStream
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * Bug reports, sent only when the listener taps Send: what they wrote, the app and phone, the
 * settings and diagnostics, the last crash if there's one, and the library if they put it in. The
 * names in it (books, authors, files, folders, shares) can be left out: they become codes. They go to the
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
    appendLine("Time zone: ${ZonedDateTime.now().let { "${it.zone.id} (${it.offset.id})" }}")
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
      SoundOption.entries.forEach { o -> put(o.key, JSONObject().put("on", s.soundOn(o)).put("level", s.soundLevel(o))) }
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

  /**
   * The names in this phone's library, settings and shares, each with what it is: what a report
   * without names leaves out.
   */
  suspend fun names(context: Context): List<Pair<String, String>> = withContext(Dispatchers.IO) {
    val app = context.app
    val dao = app.db.books()
    val out = mutableListOf<Pair<String, String>>()
    fun paths(uri: String?) { uri?.let { Anonymiser.pathParts(it).forEach { p -> out += "path" to p } } }
    for (b in (dao.allCopies() + dao.hiddenBooks()).distinctBy { it.id }) {
      out += "book" to b.title
      b.author?.let { a -> out += "author" to a; (a.split(',', ';', '&') + authors(a)).forEach { out += "author" to it } }
      b.series?.let { out += "series" to it }
      paths(b.sourceKey); paths(b.localDir); paths(b.coverUri)
      for (t in dao.tracks(b.id)) { out += "file" to t.title; paths(t.uri); paths(t.localUri) }
    }
    for (s in app.settings.sources) { out += "folder" to s.name; paths(s.uri) }
    for (s in app.settings.servers) {
      out += "share" to s.name
      for (a in s.addresses) {
        Anonymiser.host(a)?.let { h -> out += "share" to h; out += "share" to h.substringBefore(':') }
        paths(a)
      }
    }
    out
  }

  /** This install's secret for name codes (made the first time; it never leaves the phone). */
  private fun secret(context: Context): ByteArray {
    val prefs = context.getSharedPreferences("report", Context.MODE_PRIVATE)
    prefs.getString("secret", null)?.let { return Base64.decode(it, Base64.NO_WRAP) }
    return Anonymiser.newSecret().also { prefs.edit().putString("secret", Base64.encodeToString(it, Base64.NO_WRAP)).apply() }
  }

  /**
   * A report as it will be sent: what was written, the app and phone, settings and diagnostics
   * (the activity log, the app's state, and Android's log of the app when names go too), the last
   * crash, and the library if asked for. Without [withNames], every name is a code instead.
   */
  suspend fun build(context: Context, text: String, crash: String?, withNames: Boolean, withLibrary: Boolean): JSONObject =
    withContext(Dispatchers.IO) {
      val diagnostics = JSONObject()
        .put("settings", settings(context))
        .put("state", Diagnostics.state(context))
        .apply { if (withLibrary) put("library", runCatching { library(context) }.getOrElse { "can't read: $it" }) }
        .apply { crash?.let { put("crash", it) } }
        .apply { if (Trail.enabled) put("log", Trail.read().takeLast(MAX_LOG_CHARS)) }
        // Android's log holds whatever the app's parts wrote: only with the names, as there's no knowing what's in it.
        .apply { if (withNames) put("androidLog", Diagnostics.logcat()) }
      val anonymised = if (withNames) diagnostics else Anonymiser(secret(context), names(context)).let { a ->
        // Chapter titles are often plain words ("Network", "10."): coded where they are, not wherever such a word appears.
        diagnostics.optJSONArray("library")?.let { books ->
          for (i in 0 until books.length()) books.getJSONObject(i).optJSONArray("chapters")?.let { cs ->
            for (j in 0 until cs.length()) cs.getJSONObject(j).let { c -> c.put("title", a.code("chapter", c.optString("title"))) }
          }
        }
        a.json(diagnostics) as JSONObject
      }
      JSONObject()
        .put("text", text.trim())
        .put("about", about())
        .put("sentAt", OffsetDateTime.now().toString())
        .put("names", withNames)
        .also { out -> anonymised.keys().forEach { k -> out.put(k, anonymised.get(k)) } }
    }

  /** Sends a report made by [build]; false when it couldn't be (no network, or the service didn't take it). */
  suspend fun send(report: JSONObject): Boolean = withContext(Dispatchers.IO) {
    val json = report.toString()
    val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(json.toByteArray()) } }.toByteArray()
    val request = Request.Builder()
      .url("${BuildConfig.LOOKUP_API_URL.trimEnd('/')}/v1/reports")
      .header("X-API-Key", BuildConfig.LOOKUP_API_KEY)
      .header("Content-Encoding", "gzip")
      .post(zipped.toRequestBody("application/json".toMediaType()))
      .build()
    val client = WebDav.client.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()
    runCatching { client.newCall(request).execute().use { it.isSuccessful.also { ok -> if (!ok) Trail.w("BugReport", "HTTP ${it.code}") } } }
      .onFailure { Trail.w("BugReport", "Can't send: ${it.message}") }
      .getOrDefault(false)
      .also { if (it) Trail.i("BugReport", "Sent (${zipped.size / 1024} KB${if (report.optBoolean("names")) "" else ", without names"}${if (report.has("library")) ", with the library" else ""})") }
  }
}
