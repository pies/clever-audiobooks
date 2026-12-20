package pl.ninozaur.audiobooks.metadata

import androidx.annotation.StringRes
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.library.alphabeticalKey
import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.library.sortedNaturally

/**
 * The first author of a book, in "First Last" form, for grouping the library.
 *
 * Tags list several authors as "A & B", "A and B", "A i B" (Polish), "A; B", "A / B" or "A, B";
 * a single author is sometimes "Last, First". A comma between two single words is read as
 * "Last, First"; otherwise a comma separates authors.
 */
fun firstAuthor(author: String?): String? = authors(author).firstOrNull()

private val AUTHOR_SEPARATORS = Regex("\\s+(&|and|i|und|et)\\s+|\\s*[;/]\\s*", RegexOption.IGNORE_CASE)
private val SPACES = Regex("\\s+")

/** All authors of a book, in "First Last" form, in tag order. */
fun authors(author: String?): List<String> {
  // "Astrid Lindgren czyta Edyta Jungowska": the reader isn't an author.
  val a = author?.replace(READ_BY, "")?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
  return a.split(AUTHOR_SEPARATORS).flatMap { chunk ->
    val parts = chunk.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size == 2 && parts.all { ' ' !in it }) listOf("${parts[1]} ${parts[0]}") else parts
  }
}

/**
 * The author a book is filed under: of its authors, the one with the most books in the library,
 * so co-written books sit with the rest of that author's books whatever order the tags use.
 */
fun groupAuthors(authorTags: List<String?>): List<String?> {
  // Each name reduced once: a large library has the same few hundred authors many times over.
  val keys = HashMap<String, String>()
  fun key(name: String) = keys.getOrPut(name) { authorKey(name) }
  val lists = authorTags.map { tag -> authors(tag).distinctBy(::key) }
  // Spellings that differ only in dots, case or a title ("Iain M. Banks", "Professor Brian Cox")
  // are one author, shown in the spelling used most (the shorter one on a tie).
  val counts = lists.flatten().groupingBy(::key).eachCount()
  val spelling = lists.flatten().groupBy(::key).mapValues { (_, v) ->
    v.groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length }).first().key
  }
  return lists.map { names -> names.maxByOrNull { counts[key(it)] ?: 0 }?.let { spelling[key(it)] } }
}

private val HONORIFIC = Regex("^((professor|prof|dr|sir|dame|lord|lady|ks|mgr|inż)\\.?\\s+)+", RegexOption.IGNORE_CASE)

/** An author's name reduced for comparing: no "Professor", "Dr", "Sir"…, middle initials, dots or case. */
fun authorKey(name: String): String =
  // Middle initials are dropped too: "Janusz A. Zajdel" is "Janusz Zajdel".
  normalizeTitle(name.trim().replace(HONORIFIC, "")).split(' ').filterIndexed { i, w -> i == 0 || w.length > 1 }.joinToString(" ")

/** Author tag tidied: duplicate spellings ("Iain M Banks/Iain M. Banks") merged. */
fun cleanAuthor(author: String?): String? {
  val names = authors(author).distinctBy(::authorKey)
  return names.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

private val UNABRIDGED = Regex("\\s*[(\\[]unabridged[)\\]]", RegexOption.IGNORE_CASE)

private val DISC = Regex("\\s*[-–,:(\\[]*\\s*\\b(disc|disk|cd|część|czesc)\\s*\\d+(\\s*(of|/|z)\\s*\\d+)?[)\\]]?\\s*$", RegexOption.IGNORE_CASE)

/** "(2021)", "[Amazon B0924YMXZ3]", "[B008646FZ6]" at the end of a folder name. */
private val TRAILING_TAGS = Regex("(\\s*(\\(\\d{4}\\)|\\[[^\\]]*\\]))+\\s*$")

// "Read by …", and the Polish "czyta …" / "czytają …" / "lektor: …" (\\b doesn't know Polish letters).
// What rippers add to folder names: "32k" (bitrate), "12.58.21" (length), "{179mb}" (size).
private val TECH_TAGS = Regex("\\s+\\d{2,3}k(?=\\s|$)|\\s+\\d{1,2}[.:]\\d{2}[.:]\\d{2}(?=\\s|$)|\\s*\\{[^}]*\\}", RegexOption.IGNORE_CASE)
private val READ_BY = Regex(
  "\\s*[-–,(\\[]?\\s*(?<!\\p{L})(read by|narrated by|czyta(?:ją|li|ł|ła)?|lektor(?:ka|zy)?)(?=[\\s:]).*$",
  RegexOption.IGNORE_CASE,
)

/**
 * Title and, from the name, maybe an author. The album tag wins for the title; names like
 * "Author - Title" give an author, but not "1992 - Title" or "08 - Title". "Read by …", "(Unabridged)" and "Disc 1 of 5" are dropped.
 */
fun titleAndAuthor(album: String?, name: String): Pair<String, String?> {
  var title = album?.takeIf { it.isNotBlank() } ?: name
  var author: String? = null
  if (" - " in name) {
    val before = name.substringBefore(" - ").trim()
    val after = name.substringAfter(" - ").trim()
    if (!before.all { it.isDigit() || it.isWhitespace() }) author = before
    if (album.isNullOrBlank()) title = after
  }
  // "PIPPI POŃCZOSZANKA" → "Pippi pończoszanka".
  if (title.count { it.isLetter() } > 1 && title.none { it.isLowerCase() }) title = title.lowercase().replaceFirstChar { it.uppercase() }
  title = title.replace(TECH_TAGS, " ").replace(READ_BY, "").replace(UNABRIDGED, "").replace(DISC, "").replace(TRAILING_TAGS, "")
    .replace(SPACES, " ").trim().ifEmpty { title }
  return title to author
}

/** Sort key for an author: surname first, so "Terry Pratchett" sorts under P. */
fun authorSortKey(name: String): String = surnameFirst(name).replace(",", "").lowercase()

// Words that belong to a surname: "Ursula K. Le Guin", "Jan van Eyck".
private val PARTICLES = setOf("van", "von", "de", "der", "den", "du", "la", "le", "di", "da", "del", "ten", "ter")

/** "Pratchett, Terry"; "Le Guin, Ursula K."; a single name stays as it is. */
fun surnameFirst(name: String): String {
  val words = name.trim().split(SPACES).filter { it.isNotEmpty() }
  if (words.size < 2) return name.trim()
  var start = words.lastIndex
  while (start > 1 && words[start - 1].lowercase() in PARTICLES) start--
  return words.drop(start).joinToString(" ") + ", " + words.take(start).joinToString(" ")
}

/** How the library is ordered: by author surname or first name (grouped), or by title (one list). */
enum class LibrarySort(@StringRes val label: Int) { SURNAME(R.string.sort_surname), FIRST_NAME(R.string.sort_first_name), TITLE(R.string.sort_title), ADDED(R.string.sort_added) }

/** A title split into series, number in it, and the book's own title. */
data class SeriesTitle(val series: String?, val index: Float?, val title: String)

private val SERIES_IN_PARENS = Regex("^\\((.+?)\\s+(\\d+(?:[.,]\\d+)?)\\)\\s*(.+)$")
// A dot ends the number only with a space after it ("Discworld 08. Guards!"): "Magic 2.0 1 - …" is
// book 1 of "Magic 2.0", not book 2 of "Magic".
private val SERIES_DASH = Regex("^(.*?\\p{L}.*?)\\s+#?(\\d+(?:[.,]\\d+)?)(?:\\s*[-–:]\\s*|\\.\\s+)(.+)$")
private val ABBREV_NUMBER = Regex("^([A-Z]{1,4})\\s?(\\d+(?:[.,]\\d+)?)\\s*[-–:.]\\s*(.+)$")
// "Babylon's Ashes: The Expanse, Book 6" (Audible's style).
private val SERIES_SUFFIX = Regex("^(.+?):\\s*(.*?\\p{L}.*?),?\\s+(?:book|part|volume|vol\\.|tom|część|księga)\\s*(\\d+(?:[.,]\\d+)?)$", RegexOption.IGNORE_CASE)
// "The Expanse, Book 1 - …" leaves "The Expanse, Book".
private val SERIES_WORD = Regex("[,\\s]+(?:book|part|volume|vol\\.?|tom|część|księga)$", RegexOption.IGNORE_CASE)
private val NUMBER_DASH = Regex("^#?(\\d+(?:[.,]\\d+)?)\\s*[-–:.]\\s+(.+)$")

/**
 * Finds a series in a title: "Discworld 08 - Guards! Guards!", "(Long Earth 01) The Long Earth",
 * or just a number, "08 - Straż! Straż!" (the series name then comes from the online lookup).
 */
fun parseSeries(title: String): SeriesTitle {
  val parsed = parseSeriesRaw(title).let { it.copy(series = it.series?.replace(SERIES_WORD, "")?.takeIf(String::isNotBlank)) }
  // "2012 - …" is a year, not a book number.
  return if (parsed.index != null && parsed.index >= 1900 && parsed.index < 2100) SeriesTitle(null, null, title) else parsed
}

private fun parseSeriesRaw(title: String): SeriesTitle {
  SERIES_SUFFIX.matchEntire(title)?.let { m ->
    return SeriesTitle(m.groupValues[2].trim(), m.groupValues[3].replace(',', '.').toFloat(), m.groupValues[1].trim())
  }
  SERIES_IN_PARENS.matchEntire(title)?.let { m ->
    return SeriesTitle(m.groupValues[1].trim(), m.groupValues[2].replace(',', '.').toFloat(), m.groupValues[3].trim())
  }
  SERIES_DASH.matchEntire(title)?.let { m ->
    return SeriesTitle(m.groupValues[1].trim(), m.groupValues[2].replace(',', '.').toFloat(), m.groupValues[3].trim())
  }
  // "DW38-I Shall Wear Midnight": an abbreviated series; the name usually comes from the folder.
  ABBREV_NUMBER.matchEntire(title)?.let { m ->
    // Only the number: "DW" isn't a name to show, and the lookup can fill in "Discworld".
    return SeriesTitle(null, m.groupValues[2].replace(',', '.').toFloat(), m.groupValues[3].trim())
  }
  NUMBER_DASH.matchEntire(title)?.let { m ->
    return SeriesTitle(null, m.groupValues[1].replace(',', '.').toFloat(), m.groupValues[2].trim())
  }
  return SeriesTitle(null, null, title)
}

/** "8", "2.5". */
fun formatIndex(i: Float): String = if (i == i.toInt().toFloat()) i.toInt().toString() else i.toString()

/** One author's shelf: series (two books or more) in reading order, then the other books by title. */
data class AuthorShelf(val author: String, val series: List<Pair<String, List<BookProgress>>>, val others: List<BookProgress>) {
  val count get() = series.sumOf { it.second.size } + others.size
}

/** The shelf of books without an author (shown as R.string.unknown_author). */
const val UNKNOWN_AUTHOR = "Unknown author"

/** Groups books by author (see [groupAuthors]) and, within an author, by series. */
fun shelves(books: List<BookProgress>, bySurname: Boolean = true): List<AuthorShelf> {
  val filedUnder = books.zip(groupAuthors(books.map { it.book.author })).associate { (b, a) -> b.book.id to (a ?: UNKNOWN_AUTHOR) }
  val byAuthor = books.groupBy { filedUnder.getValue(it.book.id) }
  // Each author's sort key worked out once, not at every comparison.
  val sortKey = byAuthor.keys.associateWith { alphabeticalKey(if (bySurname) authorSortKey(it) else it) }
  return byAuthor.entries
    .sortedWith(
      compareBy<Map.Entry<String, *>> { it.key == UNKNOWN_AUTHOR }
        .thenBy { sortKey.getValue(it.key) }
        .thenBy { it.key }, // never merge two names that sort alike
    )
    .map { (author, list) ->
      // Translations apart: Polish "Bobiverse" books aren't in the English series of that name.
      val bySeries = list.filter { it.book.series != null }.groupBy { normalizeTitle(it.book.series!!) to isPolish(it.book) }
      val languages = bySeries.keys.groupingBy { it.first }.eachCount()
      // A series is a group from its first book on, so books gather as the lookup finds them.
      val series = bySeries
        .map { (key, books) ->
          // The spelling used most names the series.
          val name = books.groupingBy { it.book.series!! }.eachCount().maxBy { it.value }.key +
            if (key.second && (languages[key.first] ?: 0) > 1) " (PL)" else ""
          name to books.sortedNaturally { it.book.title }.sortedBy { it.book.seriesIndex ?: Float.MAX_VALUE }
        }
        .sortedNaturally { it.first }
      val inSeries = series.flatMap { it.second }.map { it.book.id }.toSet()
      AuthorShelf(author, series, list.filter { it.book.id !in inSeries }.sortedNaturally { it.book.title })
    }
}

/** Edits between two strings, for names spelled slightly wrong ("Staniwslaw" for "Stanisław"). */
fun editDistance(a: String, b: String): Int {
  var prev = IntArray(b.length + 1) { it }
  for (i in 1..a.length) {
    val cur = IntArray(b.length + 1)
    cur[0] = i
    for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
    prev = cur
  }
  return prev[b.length]
}

/** One person: the same [authorKey], or a typo or two in a longer name. */
fun sameAuthor(a: String, b: String): Boolean {
  val x = authorKey(a)
  val y = authorKey(b)
  if (x == y) return x.isNotEmpty()
  // The surname must agree; the rest may have a slip.
  if (x.substringAfterLast(' ') != y.substringAfterLast(' ')) return false
  return minOf(x.length, y.length) >= 8 && editDistance(x, y) <= 2
}

fun authorNameKey(author: String) = "a:" + authorKey(author)

fun titleNameKey(author: String?, title: String) = "t:" + authorKey(firstAuthor(author) ?: "") + "/" + normalizeTitle(title)

/** Authors spelled as the book services spell them, where they are known. */
fun canonicalAuthor(author: String?, names: Map<String, String>): String? =
  authors(author).map { names[authorNameKey(it)] ?: it }.distinctBy(::authorKey).takeIf { it.isNotEmpty() }?.joinToString(", ")

/** A title spelled as the book services spell it ("Straz Straz" → "Straż! Straż!"), where known. */
fun canonicalTitle(author: String?, title: String, names: Map<String, String>): String {
  val theirs = names[titleNameKey(author, title)] ?: return title
  // Differing only in capitals, the one with fewer wins: "Men at Arms", but not Audible's "Thief Of Time".
  val caseOnly = theirs.lowercase() == title.lowercase()
  return if (caseOnly && theirs.count(Char::isUpperCase) >= title.count(Char::isUpperCase)) title else theirs
}
