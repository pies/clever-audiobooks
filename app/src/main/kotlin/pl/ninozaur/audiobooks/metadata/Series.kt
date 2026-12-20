package pl.ninozaur.audiobooks.metadata

import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.normalizeTitle
import kotlin.math.floor

/** Books of one series: the same series name, language and first author. */
private fun seriesKey(b: Book): String? {
  val s = b.series ?: return null
  return listOf(normalizeTitle(s), if (isPolish(b)) "pl" else "", firstAuthor(b.author)?.let(::authorKey).orEmpty()).joinToString("|")
}

/**
 * The book after [book] in its series, if the library has it: the next number (8 after 7, also
 * after 7.5), not finished. A gap (no 9 after 8, but a 10) gives nothing: 10 isn't next.
 */
suspend fun nextInSeries(db: AppDatabase, book: Book): Book? {
  val key = seriesKey(book) ?: return null
  val idx = book.seriesIndex ?: return null
  val next = db.books().books()
    .filter { it.id != book.id && !it.finished && seriesKey(it) == key && (it.seriesIndex ?: -1f) > idx }
    .minByOrNull { it.seriesIndex!! } ?: return null
  return next.takeIf { it.seriesIndex!! <= floor(idx) + 1 }
}

/** A book the listener would read next in a series but doesn't have. */
data class MissingNext(val series: String, val author: String?, val index: Int, val key: String)

/**
 * For each series the listener has finished books of: the next number, when the library has
 * nothing further to listen to in it.
 */
fun missingNext(books: List<Book>): List<MissingNext> =
  books.filter { it.series != null && it.seriesIndex != null }.groupBy { seriesKey(it)!! }.mapNotNull { (key, list) ->
    val done = list.filter { it.finished }.maxOfOrNull { it.seriesIndex!! } ?: return@mapNotNull null
    // Something unfinished after it: the listener has the next book already.
    if (list.any { !it.finished && it.seriesIndex!! > done }) return@mapNotNull null
    val n = floor(done).toInt() + 1
    val b = list.first()
    MissingNext(list.groupingBy { it.series!! }.eachCount().maxBy { it.value }.key, b.author, n, "$key|$n")
  }

/** Whole numbers missing from a series, between 1 and the highest the library has (none past 100). */
fun seriesGaps(indices: List<Float>): List<Int> {
  val max = indices.maxOrNull()?.toInt() ?: return emptyList()
  if (max > 100) return emptyList()
  val have = indices.map { it.toInt() }.toSet()
  return (1..max).filter { it !in have }
}

/** Books matching [query] (a title, an author, a series), best first: "play The Long Earth". */
fun searchBooks(books: List<Book>, query: String): List<Book> {
  val words = normalizeTitle(query).split(' ').filter { it.isNotEmpty() }
  if (words.isEmpty()) return emptyList()
  fun score(b: Book): Int {
    val title = normalizeTitle(b.title)
    val all = normalizeTitle("${b.title} ${b.author.orEmpty()} ${b.series.orEmpty()}")
    return when {
      title == words.joinToString(" ") -> 4
      words.all { it in title.split(' ') } -> 3
      words.all { w -> all.split(' ').any { it.startsWith(w) } } -> 2
      else -> 0
    }
  }
  return books.map { it to score(it) }.filter { it.second > 0 }
    .sortedWith(compareByDescending<Pair<Book, Int>> { it.second }.thenByDescending { it.first.lastPlayedAt }).map { it.first }
}

/** A cover the user chose; the only covers kept in the backup (older ones were "covers/custom-…"). */
fun isCustomCover(uri: String) = "/custom-covers/" in uri
