package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.BuildConfig
import android.content.Context
import android.text.Html
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Name
import pl.ninozaur.audiobooks.remote.WebDav

/**
 * What a book service knows about a book. [label] describes the match, e.g. "Guards! Guards! (2014)";
 * [title] and [authors] are the service's spelling.
 */
data class BookInfo(
  val series: String?, val seriesIndex: Float?, val coverUrl: String?, val source: String = "", val label: String = "",
  val title: String? = null, val authors: List<String> = emptyList(),
)

/** A service that can be asked about a book by title and author. */
interface BookService {
  val name: String

  /**
   * Every matching edition, best first. [other] asks the other way when the usual one finds
   * nothing: with or without the author in the query, whichever the service didn't try first.
   */
  suspend fun search(title: String, author: String?, other: Boolean = false, polish: Boolean = false): List<BookInfo>

  /** The best match: one with a series or a cover if there is one. [polish]: the book is in Polish. */
  suspend fun find(title: String, author: String?, polish: Boolean = false): BookInfo? {
    val all = search(title, author, polish = polish).ifEmpty { search(title, author, other = true, polish = polish) }
    return all.firstOrNull { it.series != null || it.coverUrl != null } ?: all.firstOrNull()
  }
}

private fun titlesMatch(a: String, b: String): Boolean {
  val x = normalizeTitle(a)
  val y = normalizeTitle(b)
  return x.isNotEmpty() && y.isNotEmpty() && (x == y || x.startsWith("$y ") || y.startsWith("$x "))
}

private fun authorsMatch(want: String?, have: List<String>): Boolean =
  want == null || have.isEmpty() || have.any { h -> authors(h).any { sameAuthor(it, want) } }

/** How the open services see the app: who's asking, without anything about the user. */
private const val USER_AGENT = "Audiobooks/1.0 (personal Android audiobook player; series lookup)"

/**
 * A page or JSON. "Too many requests" (429, as Wikidata answers when asked quickly) waits as long
 * as the service says, up to two minutes, and asks again, twice.
 */
private suspend fun get(url: String, userAgent: String = "Mozilla/5.0 (Android) Audiobooks"): String {
  repeat(3) {
    val (code, body, wait) = withContext(Dispatchers.IO) {
      val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
      WebDav.client.newCall(req).execute().use { r ->
        Triple(r.code, if (r.isSuccessful) r.body.string() else null, r.header("Retry-After")?.toLongOrNull())
      }
    }
    if (body != null) return body
    if (code != 429 && code != 503) throw IOException("$code from ${url.toHttpUrl().host}")
    delay(((wait ?: 30) * 1000).coerceAtMost(120_000))
  }
  throw IOException("${url.toHttpUrl().host} is busy")
}

/** Audible's public catalogue: series with numbers and covers, mostly for English books. */
object Audible : BookService {
  override val name = "Audible"

  // Searching with the author finds the right edition; without it, a misspelled author ("Staniwslaw").
  override suspend fun search(title: String, author: String?, other: Boolean, polish: Boolean): List<BookInfo> {
    if (other && author == null) return emptyList()
    val out = mutableListOf<BookInfo>()
    val url = "https://api.audible.com/1.0/catalog/products".toHttpUrl().newBuilder()
      .addQueryParameter("title", title)
      .apply { if (!other) author?.let { addQueryParameter("author", it) } }
      .addQueryParameter("num_results", "10")
      .addQueryParameter("response_groups", "media,series,contributors")
      .build().toString()
    val products = JSONObject(get(url)).optJSONArray("products") ?: return out
    for (i in 0 until products.length()) {
      val p = products.getJSONObject(i)
      val authorNames = p.optJSONArray("authors")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("name") } }.orEmpty()
      if (!titlesMatch(p.optString("title"), title) || !authorsMatch(author, authorNames)) continue
      // Books are often in a main series and a sub-series ("Discworld" and "Discworld: City Watch"); take the main one.
      // A series without a number for the book means "related", e.g. a story collection: not in it.
      // In the main series without a number but numbered in a sub-series ("A Blink of the Screen",
      // "Discworld: Ankh-Morpork City Watch" 1.5): a companion, in no series.
      val all = p.optJSONArray("series")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        .filter { "abridged" !in it.optString("title").lowercase() }
      val main = all.filter { ':' !in it.optString("title") }
      val companion = main.isNotEmpty() && main.none { it.optString("sequence").isNotBlank() }
      val series = all.filter { it.optString("sequence").isNotBlank() }
        .sortedBy { ':' in it.optString("title") }
        .firstOrNull()?.takeUnless { companion }
      val cover = p.optJSONObject("product_images")?.let { it.optString("500").ifEmpty { null } }
      out += BookInfo(
        series?.optString("title"), series?.optString("sequence")?.replace(',', '.')?.toFloatOrNull(), cover,
        name, listOfNotNull(p.optString("title"), p.optString("subtitle").ifEmpty { null }).joinToString(": "),
        title = p.optString("title"), authors = authorNames,
      )
    }
    return out
  }
}

/** lubimyczytac.pl, for Polish books: "Cykl: Świat Dysku (tom 11)" and covers. Reads the search page. */
object LubimyCzytac : BookService {
  override val name = "lubimyczytac.pl"
  private val CARD = Regex("""class="book-card book-card--l""")
  private val TITLE = Regex("""class="book-card__title"[^>]*title="([^"]*)"""")
  private val AUTHOR = Regex("""class="book-card__author">(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
  private val CYCLE = Regex("""book-card__detail--cycle">.*?<a[^>]*>\s*([^<]+?)\s*\(tom\s*([\d.,]+)[^)]*\)""", RegexOption.DOT_MATCHES_ALL)
  private val LINK = Regex("""<a[^>]*>([^<]+)</a>""")
  private val COVER = Regex("""class="book-card__cover-image" src="([^"]+)"""")

  private fun text(html: String) = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString().trim()

  // The title alone finds the book; with the author, books about the author come first.
  override suspend fun search(title: String, author: String?, other: Boolean, polish: Boolean): List<BookInfo> {
    if (other && author == null) return emptyList()
    val out = mutableListOf<BookInfo>()
    val url = "https://lubimyczytac.pl/szukaj/ksiazki".toHttpUrl().newBuilder()
      .addQueryParameter("phrase", if (other) listOfNotNull(title, author).joinToString(" ") else title)
      .build().toString()
    val page = get(url)
    for (card in CARD.split(page).drop(1).take(10)) {
      val t = TITLE.find(card)?.groupValues?.get(1)?.let(::text) ?: continue
      val a = AUTHOR.find(card)?.groupValues?.get(1)?.let { div -> LINK.findAll(div).map { text(it.groupValues[1]) }.toList() }.orEmpty()
      if (!titlesMatch(t, title) || !authorsMatch(author, a)) continue
      val cycle = CYCLE.find(card)
      // Search results have small covers; the same picture is there at 352x500.
      val cover = COVER.find(card)?.groupValues?.get(1)?.replace("170x243", "352x500")
      out += BookInfo(cycle?.groupValues?.get(1)?.let(::text), cycle?.groupValues?.get(2)?.replace(',', '.')?.toFloatOrNull(), cover, name, t, title = t, authors = a)
    }
    return out
  }
}

/**
 * Wikidata: open, and series are one item with a name in each language ("Discworld" and "Świat
 * Dysku", "Culture series" and "Seria o Kulturze"), with the book's number in it. Names come in
 * English, or in Polish for Polish books. Hardly any covers.
 */
object Wikidata : BookService {
  override val name = "Wikidata"
  private const val API = "https://www.wikidata.org/w/api.php"
  // Wikimedia asks automated clients to say what they are.
  private const val AGENT = USER_AGENT
  private val SERIES_WORD = Regex("\\s*\\((book |novel )?series\\)$|\\s+(book |novel )?series$", RegexOption.IGNORE_CASE)

  private fun JSONObject.claims(prop: String): List<JSONObject> =
    optJSONObject("claims")?.optJSONArray(prop)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
  private fun JSONObject.itemId(): String? =
    optJSONObject("mainsnak")?.optJSONObject("datavalue")?.optJSONObject("value")?.optString("id")?.ifEmpty { null }
  private fun JSONObject.items(prop: String) = claims(prop).mapNotNull { it.itemId() }
  private fun JSONObject.label(lang: String): String? = optJSONObject("labels")?.optJSONObject(lang)?.optString("value")?.ifEmpty { null }
  private fun JSONObject.ordinal(): String? =
    optJSONObject("qualifiers")?.optJSONArray("P1545")?.optJSONObject(0)?.optJSONObject("datavalue")?.optString("value")?.ifEmpty { null }

  private suspend fun entities(ids: Collection<String>): JSONObject {
    if (ids.isEmpty()) return JSONObject()
    delay(1_000)
    val url = API.toHttpUrl().newBuilder()
      .addQueryParameter("action", "wbgetentities").addQueryParameter("ids", ids.distinct().take(50).joinToString("|"))
      .addQueryParameter("props", "claims|labels").addQueryParameter("languages", "en|pl").addQueryParameter("format", "json")
      .build().toString()
    return JSONObject(get(url, AGENT)).optJSONObject("entities") ?: JSONObject()
  }

  /**
   * The book's language, found from which of its names the title is ("Straż nocna" is the Polish
   * name of Night Watch), and the match in that language. Null language when its names are the
   * same in both ("Solaris") or it isn't found; the match is then the English one.
   */
  suspend fun resolve(title: String, author: String?): Pair<String?, BookInfo?> {
    val en = search(title, author, polish = false).firstOrNull()
    val pl = search(title, author, polish = true).firstOrNull()
    fun exact(i: BookInfo?) = i?.title?.let { normalizeTitle(it) == normalizeTitle(title) } == true
    return when {
      en != null && pl != null -> when {
        normalizeTitle(en.title.orEmpty()) == normalizeTitle(pl.title.orEmpty()) -> null to en
        exact(pl) && !exact(en) -> "pl" to pl
        exact(en) && !exact(pl) -> "en" to en
        else -> null to en
      }
      pl != null -> "pl" to pl
      en != null -> "en" to en
      else -> null to null
    }
  }

  // [other] searches the other language: a Polish book's English title, or the other way round.
  override suspend fun search(title: String, author: String?, other: Boolean, polish: Boolean): List<BookInfo> {
    val lang = if (polish != other) "pl" else "en"
    val alt = if (lang == "pl") "en" else "pl"
    val url = API.toHttpUrl().newBuilder()
      .addQueryParameter("action", "wbsearchentities").addQueryParameter("search", title)
      .addQueryParameter("language", lang).addQueryParameter("uselang", lang).addQueryParameter("type", "item")
      .addQueryParameter("limit", "10").addQueryParameter("format", "json")
      .build().toString()
    val found = JSONObject(get(url, AGENT)).optJSONArray("search") ?: return emptyList()
    val hits = (0 until found.length()).map { found.getJSONObject(it) }
      .filter { h -> titlesMatch(h.optString("label"), title) }
      .map { it.getString("id") }
    if (hits.isEmpty()) return emptyList()
    val items = entities(hits)
    // A translation or an edition points to its work (P629), which has the series.
    val works = hits.map { id -> items.optJSONObject(id)?.items("P629")?.firstOrNull() ?: id }.distinct()
    val missing = works.filter { !items.has(it) }
    if (missing.isNotEmpty()) entities(missing).let { more -> more.keys().forEach { items.put(it, more.get(it)) } }
    val books = works.mapNotNull { items.optJSONObject(it) }.filter { it.claims("P50").isNotEmpty() }.take(3)
    if (books.isEmpty()) return emptyList()
    val related = entities(books.flatMap { it.items("P50") + it.items("P179") })

    val out = mutableListOf<BookInfo>()
    for (work in books) {
      val authorNames = work.items("P50").mapNotNull { related.optJSONObject(it)?.let { a -> a.label(lang) ?: a.label(alt) } }
      if (!authorsMatch(author, authorNames)) continue
      // The book's place in a series: a top series (not part of another the book is in) with a
      // number. In a top series without a number ("A Blink of the Screen" in Discworld): a companion.
      val claims = work.claims("P179").filter { it.itemId() != null }
      val ids = claims.mapNotNull { it.itemId() }
      val top = claims.filter { c -> related.optJSONObject(c.itemId()!!)?.items("P361")?.none { it in ids } ?: true }
      val chosen = top.firstOrNull { it.ordinal() != null } ?: if (top.isNotEmpty()) null else claims.firstOrNull { it.ordinal() != null }
      val seriesName = chosen?.itemId()?.let { related.optJSONObject(it) }?.let { it.label(lang) ?: it.label(alt) }?.replace(SERIES_WORD, "")
      val label = work.label(lang) ?: work.label(alt)
      out += BookInfo(
        seriesName, chosen?.ordinal()?.replace(',', '.')?.toFloatOrNull()?.takeIf { seriesName != null },
        null, name, label.orEmpty(), title = label, authors = authorNames,
      )
    }
    return out
  }
}

/** Open Library: covers of many editions (some Polish too), no series. */
object OpenLibrary : BookService {
  override val name = "Open Library"

  override suspend fun search(title: String, author: String?, other: Boolean, polish: Boolean): List<BookInfo> {
    if (other && author == null) return emptyList()
    val url = "https://openlibrary.org/search.json".toHttpUrl().newBuilder()
      .addQueryParameter("title", title)
      .apply { if (!other) author?.let { addQueryParameter("author", it) } }
      .addQueryParameter("fields", "title,author_name,cover_i,first_publish_year")
      .addQueryParameter("limit", "10")
      .build().toString()
    val docs = JSONObject(get(url)).optJSONArray("docs") ?: return emptyList()
    return (0 until docs.length()).map { docs.getJSONObject(it) }
      .filter { it.has("cover_i") && titlesMatch(it.optString("title"), title) }
      .map { BookInfo(null, null, "https://covers.openlibrary.org/b/id/${it.getLong("cover_i")}-L.jpg", name, it.optString("title")) }
  }
}

/**
 * Biblioteka Narodowa, the Polish national library (data.bn.org.pl, open): nearly every Polish
 * book and audiobook, with the series it belongs to from the catalogue record. No covers.
 *
 * A record's series fields (MARC 490) mix the book's own series ("Ekspansja / James S. A. Corey ;
 * 1") with publishers' collections ("Fantastyka", "Wielka kolekcja / Terry Pratchett ; 17"). Only
 * series signed with the book's author count, and a number only when it isn't a publisher's
 * volume ("t. 10") and every record agrees on it.
 */
object BibliotekaNarodowa : BookService {
  override val name = "Biblioteka Narodowa"
  private val KINDS = setOf("książka", "audiobook", "dokument elektroniczny")

  override suspend fun search(title: String, author: String?, other: Boolean, polish: Boolean): List<BookInfo> {
    if (other) return emptyList()
    val surname = author?.let { authors(it).firstOrNull() }?.substringAfterLast(' ')
    val url = "https://data.bn.org.pl/api/institutions/bibs.json".toHttpUrl().newBuilder()
      .addQueryParameter("title", title)
      .apply { surname?.let { addQueryParameter("author", it) } }
      .addQueryParameter("limit", "20")
      .build().toString()
    val bibs = JSONObject(get(url, USER_AGENT)).optJSONArray("bibs") ?: return emptyList()
    val records = (0 until bibs.length()).map { bibs.getJSONObject(it) }
      .filter { it.optString("kind") in KINDS && titlesMatch(it.optString("title").substringBefore(" / "), title) }
    if (records.isEmpty()) return emptyList()
    // Each record's series signed with the author: name -> number ("" for none or a volume).
    val seen = records.map { r -> seriesOf(r, surname) }
    val names = seen.flatMap { it.keys }.groupingBy { it }.eachCount()
    val best = names.maxByOrNull { it.value }?.key
    val numbers = seen.mapNotNull { it[best] }.toSet()
    val index = numbers.singleOrNull()?.toFloatOrNull()
    val first = records.first()
    val writer = fields(first, "100").firstOrNull()?.get("a")?.trimEnd(',', ' ')?.let { surnameFirst ->
      surnameFirst.split(", ", limit = 2).let { if (it.size == 2) "${it[1]} ${it[0]}" else surnameFirst }
    }
    val t = first.optString("title").substringBefore(" / ").trim()
    return listOf(BookInfo(best, if (best != null) index else null, null, name, t, title = t, authors = listOfNotNull(writer)))
  }

  /** The MARC fields with this tag, as subfield code -> text. */
  private fun fields(record: JSONObject, tag: String): List<Map<String, String>> {
    val fields = record.optJSONObject("marc")?.optJSONArray("fields") ?: return emptyList()
    return (0 until fields.length()).mapNotNull { fields.getJSONObject(it).optJSONObject(tag) }.map { f ->
      val subs = f.optJSONArray("subfields") ?: return@map emptyMap()
      (0 until subs.length()).map { subs.getJSONObject(it) }.flatMap { o -> o.keys().asSequence().map { it to o.getString(it) }.toList() }.toMap()
    }
  }

  private fun seriesOf(record: JSONObject, surname: String?): Map<String, String> =
    fields(record, "490").mapNotNull { f ->
      val a = f["a"] ?: return@mapNotNull null
      val (series, by) = a.split(" / ", limit = 2).let { it[0].trim() to it.getOrNull(1).orEmpty() }
      if (by.isEmpty() || COLLECTION.containsMatchIn(series)) return@mapNotNull null
      if (surname != null && !by.contains(surname, ignoreCase = true)) return@mapNotNull null
      // "; 2" is the book's place in the series; "; t. 18" is a publisher's volume.
      val v = (f["v"] ?: a.substringAfter(";", "")).trim()
      series to (if (v.startsWith("t.")) "" else Regex("""^\d+(?:[.,]\d+)?""").find(v)?.value?.replace(',', '.').orEmpty())
    }.toMap()
}

/**
 * Apple's iTunes Search API (free, no key): English audiobooks, whose names often carry the series
 * ("Off to Be the Wizard: Magic 2.0, Book 1 (Unabridged)"), with large covers. Hardly any Polish ones.
 */
object ITunes : BookService {
  override val name = "Apple Books"
  private val EDITION = Regex("""\s*\((Un)?abridged\)\s*$""", RegexOption.IGNORE_CASE)
  private val WORDS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
  // "Title: Series, Book 1", "Title (Series, Book 1)", "Title (Series—Book One): Subtitle"
  private val AFTER_COLON = Regex("""^(.+?): (.+?),? Book (\w+)$""")
  private val IN_BRACKETS = Regex("""^(.+?) \((.+?)(?:,|—| -)\s*Book (\w+)\)(?::.*)?$""")

  override suspend fun search(title: String, author: String?, other: Boolean, polish: Boolean): List<BookInfo> {
    if (polish || (other && author == null)) return emptyList()
    val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
      .addQueryParameter("term", if (other) title else listOfNotNull(title, author).joinToString(" "))
      .addQueryParameter("media", "audiobook")
      .addQueryParameter("country", "us")
      .addQueryParameter("limit", "10")
      .build().toString()
    val results = JSONObject(get(url, USER_AGENT)).optJSONArray("results") ?: return emptyList()
    return (0 until results.length()).map { results.getJSONObject(it) }.mapNotNull { r ->
      val full = EDITION.replace(r.optString("collectionName"), "")
      val (t, series, number) = parse(full)
      val by = r.optString("artistName")
      if (!titlesMatch(t, title) || !authorsMatch(author, listOf(by))) return@mapNotNull null
      val cover = r.optString("artworkUrl100").takeIf { it.isNotEmpty() }?.replace("100x100bb", "600x600bb")
      BookInfo(series, number, cover, name, full, title = t, authors = listOf(by))
    }
  }

  /** The title, series and number in an audiobook's name, if it has them. */
  fun parse(full: String): Triple<String, String?, Float?> {
    val m = IN_BRACKETS.find(full) ?: AFTER_COLON.find(full) ?: return Triple(full, null, null)
    val (t, series, n) = m.destructured
    val number = n.toFloatOrNull() ?: WORDS.indexOf(n.lowercase()).takeIf { it >= 0 }?.let { it + 1f }
    return Triple(t.trim(), series.trim(), number)
  }
}

/** Every cover the services offer for a book, for the user to choose from. */
suspend fun coverChoices(book: Book): List<BookInfo> {
  val author = firstAuthor(book.author)
  // Wikidata has hardly any covers.
  return (servicesFor(isPolish(book)) - Wikidata - BibliotekaNarodowa).flatMap { s ->
    runCatching { s.search(book.title, author, polish = isPolish(book)) }.getOrDefault(emptyList())
  }.filter { it.coverUrl != null }.distinctBy { it.coverUrl }
}

/**
 * Wikidata first, then the Polish national library for Polish books or Apple's audiobooks for
 * others, then Open Library. The full edition also asks lubimyczytac.pl and Audible (after the
 * national library for Polish books, before Apple for others); the store edition doesn't.
 */
fun servicesFor(polish: Boolean): List<BookService> {
  val shops = when {
    !BuildConfig.SHOPS -> emptyList()
    polish -> listOf(LubimyCzytac, Audible)
    else -> listOf(Audible, LubimyCzytac)
  }
  val open = if (polish) listOf(BibliotekaNarodowa) else listOf(ITunes)
  return listOf(Wikidata) + (if (polish) open + shops else shops + open) + OpenLibrary
}

/**
 * Looks up series and covers of books not yet looked up, one book at a time. Fills in only what
 * the book lacks: a series or number in the name, or a cover from the files, stays.
 */
class LookupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    val dao = app.db.books()
    while (true) {
      val book = dao.nextToLookUp() ?: run {
        // Books queued by the lookup service: wake up when the next one is due.
        dao.nextLookupDue()?.let { due -> startLater(applicationContext, due - System.currentTimeMillis()) }
        // Books the lookup couldn't place in a language: Whisper listens to them.
        if (dao.countWithoutLanguage() > 0) LanguageWorker.start(applicationContext)
        return Result.success()
      }
      val author = firstAuthor(book.author)
      // The language: from the tags (of this copy or another), else from which of the book's names
      // on Wikidata the title is, else Polish letters in the title.
      var language = book.language ?: dao.allCopies().firstOrNull { it.hiddenBy == book.id && it.language != null }?.language
      // The lookup service first: one request, answered from its cache or by the sources it asks.
      // Unreachable or off: the app asks the sources itself, as below.
      val answer = try {
        LookupApi.lookup(book.title, author, language, hasCover = book.coverUri != null)
      } catch (busy: LookupApi.Busy) {
        // The service asks to wait: carry on then, rather than asking the sources from here.
        Log.i("Lookup", busy.message.orEmpty())
        startLater(applicationContext, busy.retryAfterS * 1000L)
        return Result.success()
      }
      answer?.let { a ->
        var series = a.series
        var seriesIndex = a.index
        var coverUrl = a.coverUrl
        val lang = language ?: a.language
        // The full edition also asks Audible, which the service doesn't, for what's still missing.
        if (BuildConfig.SHOPS && lang != "pl" && (series == null || (coverUrl == null && book.coverUri == null))) {
          val au = try { Audible.find(book.title, author, false) } catch (e: Exception) { null }
          if (series == null && au?.series != null) { series = au.series; seriesIndex = au.seriesIndex }
          if (coverUrl == null) coverUrl = au?.coverUrl
        }
        Log.i("Lookup", "${book.title}: ${series ?: "no series"}${seriesIndex?.let { " #$it" } ?: ""}, ${lang ?: "language unknown"} (${LookupApi.NAME}${if (a.pending) ", more to come" else ""})")
        if (a.pending && book.lookupTries < MAX_TRIES) {
          // Queued for the shops: what's known now goes in, and the book is asked again later,
          // waiting twice as long each time (up to an hour).
          val waitS = (maxOf(a.retryAfterS, 30).toLong() shl book.lookupTries).coerceAtMost(3_600)
          save(book, series, seriesIndex, coverUrl, lang, again = System.currentTimeMillis() + waitS * 1000)
        } else save(book, series, seriesIndex, coverUrl, lang)
        learnNames(book, BookInfo(null, null, null, LookupApi.NAME, title = a.title, authors = listOfNotNull(a.author)))
        continue
      }
      var wiki: BookInfo? = null
      try {
        if (language == null) Wikidata.resolve(book.title, author).let { (l, i) -> language = l; wiki = i }
        else wiki = Wikidata.find(book.title, author, language == "pl")
      } catch (e: IOException) {
        Log.w("Lookup", "Wikidata: ${e.message}")
        return Result.retry()
      } catch (e: Exception) {
        Log.w("Lookup", "Wikidata failed for ${book.title}", e)
      }
      if (language == null && POLISH_LETTERS.containsMatchIn(book.title)) language = "pl"
      val polish = language == "pl"
      // The series from the first service that has one (in the book's language), the cover likewise,
      // and names from the first match at all, preferring a bookshop's spelling (on the cover) to Wikidata's.
      var series: String? = null
      var seriesIndex: Float? = null
      var coverUrl: String? = null
      var named: BookInfo? = null
      // When the language is still unknown: which bookshop has the title exactly.
      val exact = mutableMapOf<String, BookInfo>()
      for (service in servicesFor(polish)) {
        if (series != null && (coverUrl != null || book.coverUri != null)) break
        val info = if (service == Wikidata) wiki else try {
          service.find(book.title, author, polish)
        } catch (e: IOException) {
          // Offline or the service is down: try again later, without marking the book.
          Log.w("Lookup", "${service.name}: ${e.message}")
          return Result.retry()
        } catch (e: Exception) {
          Log.w("Lookup", "${service.name} failed for ${book.title}", e)
          null
        }
        if (info != null && info.title?.let { normalizeTitle(it) == normalizeTitle(book.title) } == true) exact[info.source] = info
        if (info != null) {
          if (named == null || (named.source == Wikidata.name && info.authors.isNotEmpty())) named = info
          // A series named in the other language ("Kultura" for an English "Inversions") only counts
          // once it's known what that series is called in the book's own language.
          if (series == null && info.series != null) {
            val own = if (fromOwnLanguage(polish, info)) info.series else translateSeries(book, polish, info.series)
            if (own != null) { series = own; seriesIndex = info.seriesIndex }
          }
          if (coverUrl == null) coverUrl = info.coverUrl
        }
        delay(1_500)
      }
      // Unknown language, but only lubimyczytac.pl has this exact title: Polish, and its series is
      // in the book's language after all. Only Audible: English.
      if (language == null) {
        val lc = exact[LubimyCzytac.name]
        val au = exact[Audible.name]
        if (lc != null && au == null) {
          language = "pl"
          if (series == null && lc.series != null) { series = lc.series; seriesIndex = lc.seriesIndex }
        } else if (au != null && lc == null) language = "en"
      }
      save(book, series, seriesIndex, coverUrl, language)
      named?.let { learnNames(book, it) }
      delay(1_500)
    }
  }

  /**
   * Fills what the book lacks (a series, number, cover or language it has stays) and marks it
   * looked up — or, with [again], to be asked again at that time.
   */
  private suspend fun save(book: Book, series: String?, seriesIndex: Float?, coverUrl: String?, language: String?, again: Long? = null) {
    val app = applicationContext.app
    val dao = app.db.books()
    val cover = if (book.coverUri == null) coverUrl?.let { app.importer.downloadCover(book.sourceKey, it) } else null
    val fresh = dao.book(book.id) ?: return
    // Whichever source said so, a publisher's collection or the author's name isn't a series.
    val real = series?.takeIf { !notSeries(it, book.author) }
    dao.upsertBook(
      fresh.copy(
        series = fresh.series ?: real,
        seriesIndex = fresh.seriesIndex ?: seriesIndex.takeIf { real != null },
        coverUri = fresh.coverUri ?: cover,
        language = fresh.language ?: language,
        lookedUp = again == null,
        lookupAfter = again ?: 0,
        lookupTries = if (again != null) fresh.lookupTries + 1 else 0,
      )
    )
  }

  private fun fromOwnLanguage(polish: Boolean, info: BookInfo) =
    if (info.source == Wikidata.name) true
    else if (polish) info.source == LubimyCzytac.name || info.source == BibliotekaNarodowa.name
    else info.source != LubimyCzytac.name && info.source != BibliotekaNarodowa.name

  /**
   * The English name of a series lubimyczytac.pl gave in Polish for an English book: another
   * English book of the author with a series is looked up there, and if lubimyczytac puts it in
   * the same series, that's the name ("Kultura" is "Culture"). Remembered in the name cache.
   * Polish names for Polish books found only on Audible aren't guessed: null.
   */
  private suspend fun translateSeries(book: Book, bookIsPolish: Boolean, polish: String): String? {
    if (bookIsPolish) return null
    val app = applicationContext.app
    val author = firstAuthor(book.author) ?: return null
    val key = "s:" + authorKey(author) + "/" + normalizeTitle(polish)
    app.db.names().all().firstOrNull { it.key == key }?.let { return it.value }
    val siblings = app.db.books().books()
      .filter { it.id != book.id && it.series != null && !isPolish(it) && firstAuthor(it.author)?.let(::authorKey) == authorKey(author) }
      .sortedBy { it.seriesIndex ?: Float.MAX_VALUE }
      .distinctBy { normalizeTitle(it.series!!) }
      .take(3)
    if (!BuildConfig.SHOPS) return null
    for (s in siblings) {
      delay(1_500)
      val theirs = runCatching { LubimyCzytac.find(s.title, author)?.series }.getOrNull() ?: continue
      if (normalizeTitle(theirs) == normalizeTitle(polish)) {
        app.db.names().add(Name(key, s.series!!, LubimyCzytac.name))
        return s.series
      }
    }
    return null
  }

  /**
   * Remembers how [info]'s service spells the book's authors and title, and respells the books:
   * all of them when an author is new (so "Iain M Banks" is fixed everywhere), else just this one.
   */
  private suspend fun learnNames(book: Book, info: BookInfo) {
    val app = applicationContext.app
    val names = app.db.names()
    var newAuthor = false
    for (a in authors(book.author)) {
      val theirs = info.authors.flatMap(::authors).firstOrNull { sameAuthor(a, it) } ?: continue
      if (names.add(Name(authorNameKey(a), theirs, info.source)) != -1L) newAuthor = true
      names.add(Name(authorNameKey(theirs), theirs, info.source))
    }
    val known = names.all().associate { it.key to it.value }
    val author = canonicalAuthor(book.author, known)
    // Only spelling: accents, punctuation, capitals; never another title. Brackets don't count when
    // comparing, so a name that adds some ("Roadkill (Original Recording)") isn't learned either.
    val t = info.title
    fun brackets(s: String) = s.count { it == '(' || it == '[' }
    if (t != null && t != book.title && normalizeTitle(t) == normalizeTitle(book.title) && brackets(t) <= brackets(book.title)) {
      names.add(Name(titleNameKey(author, book.title), t, info.source))
    }
    val all = names.all().associate { it.key to it.value }
    val dao = app.db.books()
    val books = if (newAuthor) dao.books() else listOfNotNull(dao.book(book.id))
    for (b in books) {
      val a = canonicalAuthor(b.author, all)
      val respelled = b.copy(author = a, title = canonicalTitle(a, b.title, all))
      if (respelled != b) dao.upsertBook(respelled)
    }
  }

  companion object {
    /** How many times a book is asked again while the lookup service's queue works on it. */
    const val MAX_TRIES = 8

    /** Runs again in [delayMs], for books the lookup service queued. */
    fun startLater(context: Context, delayMs: Long) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        "lookup-later",
        ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<LookupWorker>()
          .setInitialDelay(delayMs.coerceAtLeast(5_000), java.util.concurrent.TimeUnit.MILLISECONDS)
          .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
          .build(),
      )
    }

    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        "lookup",
        ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<LookupWorker>()
          .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
          .build(),
      )
    }
  }
}

/** Publishers' collections ("Dzieła Stanisława Lema", "Wielka kolekcja", "Lektury"): not series. */
internal val COLLECTION = Regex("""(?i)kolekcj|lektur|bestseller|klasyka|biblioteka|dzieła|pisma|utwory|wybór""")

/** A "series" that's really a publisher's collection, or the author's own name. */
fun notSeries(series: String, author: String?): Boolean =
  COLLECTION.containsMatchIn(series) || authors(author).any { authorKey(it) == authorKey(series) }
