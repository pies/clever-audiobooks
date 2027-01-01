package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.metadata.authorKey
import pl.ninozaur.audiobooks.metadata.authors
import java.text.Normalizer
import kotlin.math.abs

/**
 * A title reduced to what identifies the book: no "(Unabridged)", "[B008646FZ6]" or
 * "(Long Earth 01)", no accents or punctuation, lower case.
 */
fun normalizeTitle(title: String): String =
  Normalizer.normalize(title.replace(BRACKETS, " "), Normalizer.Form.NFD)
    .replace(MARKS, "")
    .replace('ł', 'l').replace('Ł', 'L')
    .lowercase()
    .replace(NOT_WORDS, " ")
    .trim()

private val BRACKETS = Regex("[(\\[][^)\\]]*[)\\]]")
private val MARKS = Regex("\\p{M}")
private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")

/**
 * Same book: same title, an author in common (co-authors can be listed in either order), and
 * lengths within 2% (so abridged editions stay apart).
 */
fun sameBook(a: Book, b: Book): Boolean = sameBook(Copy(a), Copy(b))

/** A book with its title and author reduced once, for comparing with many others. */
private class Copy(val book: Book) {
  val title = normalizeTitle(book.title)
  val authors = authors(book.author).map(::authorKey).toSet()
}

private fun sameBook(a: Copy, b: Copy): Boolean {
  if (a.title != b.title) return false
  val shared = a.authors.any { it in b.authors }
  if (a.authors.isNotEmpty() && b.authors.isNotEmpty() && !shared) return false
  val ad = a.book.durationMs
  val bd = b.book.durationMs
  if (ad <= 0 || bd <= 0) return shared
  return abs(ad - bd) <= 0.02 * maxOf(ad, bd)
}

/** The copy to show: one on the phone, then one downloaded from a share, then the oldest. */
private val preferredCopy = compareBy<Book>({ it.isRemote }, { !it.isDownloaded }, { it.addedAt })

/** Time from the start of the book. */
fun absoluteMs(book: Book, tracks: List<Track>): Long = tracks.take(book.trackIndex).sumOf { it.durationMs } + book.positionMs

/** Track and position for a time from the start of the book. */
fun positionAt(tracks: List<Track>, ms: Long): Pair<Int, Long> {
  var left = ms
  tracks.forEachIndexed { i, t ->
    if (left < t.durationMs || i == tracks.lastIndex) return i to left.coerceAtMost(t.durationMs.coerceAtLeast(0))
    left -= t.durationMs
  }
  return 0 to 0
}

/**
 * Finds copies of one book in several places (a phone folder and a share, say) and hides all but
 * one. The shown copy takes over the listening progress, stars and speed of the hidden ones when
 * those were used more recently, and a series or language it lacks. Run after each scan; a copy
 * whose twin disappeared shows again.
 */
suspend fun mergeCopies(db: AppDatabase) {
  val dao = db.books()
  val books = dao.allCopies()
  // Only books with the same title can be copies: compared within those.
  val groups = mutableListOf<MutableList<Copy>>()
  for (sameTitle in books.sortedWith(preferredCopy).map(::Copy).groupBy { it.title }.values) {
    val here = mutableListOf<MutableList<Copy>>()
    for (c in sameTitle) here.firstOrNull { g -> sameBook(g.first(), c) }?.add(c) ?: here.add(mutableListOf(c))
    groups += here
  }
  for (g in groups.map { g -> g.map { it.book } }) {
    val main = g.first()
    if (main.hiddenBy != null) dao.setHiddenBy(main.id, null)
    if (g.size == 1) continue
    val others = g.drop(1)
    others.filter { it.hiddenBy != main.id }.forEach { dao.setHiddenBy(it.id, main.id) }
    var shown = others.fold(main) { b, o -> b.withDetailsOf(o) }.copy(hiddenBy = null, starred = g.any { it.starred })
    val latest = others.maxBy { it.lastPlayedAt }
    if (latest.lastPlayedAt > main.lastPlayedAt) {
      val (idx, pos) = positionAt(dao.tracks(main.id), absoluteMs(latest, dao.tracks(latest.id)))
      shown = shown.copy(trackIndex = idx, positionMs = pos, lastPlayedAt = latest.lastPlayedAt, finished = latest.finished, speed = latest.speed)
    }
    if (shown != main.copy(hiddenBy = null)) dao.upsertBook(shown)
  }
}

/**
 * The copy shown instead of [other] keeps what [other] knew that it doesn't: the series (with its
 * number) and the language. Otherwise a new copy taking over loses what the lookup found.
 */
fun Book.withDetailsOf(other: Book): Book {
  val takesSeries = series == null && other.series != null
  return copy(
    series = if (takesSeries) other.series else series,
    seriesIndex = if (takesSeries) other.seriesIndex ?: seriesIndex else seriesIndex,
    language = language ?: other.language,
  )
}
