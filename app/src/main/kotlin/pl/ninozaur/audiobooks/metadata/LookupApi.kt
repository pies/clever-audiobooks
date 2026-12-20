package pl.ninozaur.audiobooks.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import pl.ninozaur.audiobooks.BuildConfig
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.remote.WebDav
import pl.ninozaur.audiobooks.ui.Cover
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The lookup service (a separate server): one request answers a book's series, number, language
 * and cover, from its cache or by asking the sources itself. It is sent only the title, author,
 * language and whether the book already has a cover. Off when the build has no address or key
 * (LOOKUP_API_URL and LOOKUP_API_KEY in local.properties).
 */
object LookupApi {
  const val NAME = "Lookup API"

  data class Answer(
    val series: String?, val index: Float?, val language: String?, val coverUrl: String?,
    val title: String?, val author: String?,
    /** The service queued the book for the shops: ask again in [retryAfterS] seconds. */
    val pending: Boolean = false, val retryAfterS: Int = 0,
  )

  /** The service is busy (too many requests from here, or its daily share of new books is used): wait. */
  class Busy(val retryAfterS: Int) : Exception("Lookup service busy for ${retryAfterS}s")

  val enabled get() = BuildConfig.LOOKUP_API_URL.isNotEmpty() && BuildConfig.LOOKUP_API_KEY.isNotEmpty()

  // A new book can take the server a while (it spaces out its requests to each source).
  private val client by lazy { WebDav.client.newBuilder().callTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

  /** The service's answer, or null when it's off, unreachable or fails. Throws [Busy] when it asks to wait. */
  suspend fun lookup(title: String, author: String?, language: String?, hasCover: Boolean): Answer? {
    if (!enabled) return null
    val url = "${BuildConfig.LOOKUP_API_URL.trimEnd('/')}/v1/lookup".toHttpUrl().newBuilder()
      .addQueryParameter("title", title)
      .apply { author?.let { addQueryParameter("author", it) } }
      .apply { language?.let { addQueryParameter("lang", it) } }
      .apply { if (hasCover) addQueryParameter("hasCover", "1") }
      .build()
    val request = Request.Builder().url(url).header("X-API-Key", BuildConfig.LOOKUP_API_KEY).build()
    return withContext(Dispatchers.IO) {
      try {
        client.newCall(request).execute().use { r ->
          if (r.code == 429 || r.code == 503) {
            throw Busy(r.header("Retry-After")?.toIntOrNull()?.coerceIn(5, 86_400) ?: 60)
          }
          if (!r.isSuccessful) {
            Trail.w("LookupApi", "HTTP ${r.code}")
            null
          } else parse(r.body.string())
        }
      } catch (e: IOException) {
        Trail.w("LookupApi", "Unreachable: ${e.message}")
        null
      } catch (e: JSONException) {
        Trail.w("LookupApi", "Bad answer: ${e.message}")
        null
      }
    }
  }

  /** A cover a source has for a book: its picture, the source's name and the edition it's from. */
  data class Cover(val url: String, val source: String, val label: String)

  /** Every cover the sources have for a book, for the listener to choose from; empty when unreachable. */
  suspend fun covers(title: String, author: String?, language: String?): List<Cover> {
    if (!enabled) return emptyList()
    val url = "${BuildConfig.LOOKUP_API_URL.trimEnd('/')}/v1/covers".toHttpUrl().newBuilder()
      .addQueryParameter("title", title)
      .apply { author?.let { addQueryParameter("author", it) } }
      .apply { language?.let { addQueryParameter("lang", it) } }
      .build()
    val request = Request.Builder().url(url).header("X-API-Key", BuildConfig.LOOKUP_API_KEY).build()
    return withContext(Dispatchers.IO) {
      runCatching {
        client.newCall(request).execute().use { r ->
          if (!r.isSuccessful) return@use emptyList()
          val a = JSONObject(r.body.string()).getJSONArray("covers")
          (0 until a.length()).map { a.getJSONObject(it).let { c -> Cover(c.getString("url"), c.optString("source"), c.optString("label")) } }
        }
      }.onFailure { Trail.w("LookupApi", "Covers: ${it.message}") }.getOrDefault(emptyList())
    }
  }

  fun parse(json: String): Answer {
    val o = JSONObject(json)
    fun str(k: String) = o.optString(k).takeIf { it.isNotEmpty() }
    return Answer(
      series = str("series"),
      index = if (o.has("index")) o.optDouble("index").toFloat() else null,
      language = str("language"),
      coverUrl = str("coverUrl"),
      title = str("title"),
      author = str("author"),
      pending = o.optBoolean("pending", false),
      retryAfterS = o.optInt("retryAfter", 0),
    )
  }
}
