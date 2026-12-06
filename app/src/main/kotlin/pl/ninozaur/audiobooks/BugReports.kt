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
import org.json.JSONObject
import pl.ninozaur.audiobooks.library.LookupApi

/**
 * Bug reports, sent only when the listener taps Send: what they wrote, the app and phone, the last
 * crash if there's one, and (unless they leave it out) the [Trail] activity log. They go to the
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
  }

  /** Sends a report; false when it couldn't be (no network, or the service didn't take it). */
  suspend fun send(text: String, crash: String?, includeLog: Boolean): Boolean = withContext(Dispatchers.IO) {
    val log = if (includeLog && Trail.enabled) Trail.read().takeLast(MAX_LOG_CHARS) else null
    val json = JSONObject()
      .put("text", text.trim())
      .put("about", about())
      .put("sentAt", java.time.OffsetDateTime.now().toString())
      .apply { crash?.let { put("crash", it) } }
      .apply { log?.let { put("log", it) } }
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
      .also { if (it) Trail.i("BugReport", "Sent (${zipped.size / 1024} KB${if (log != null) ", with the log" else ""})") }
  }
}
