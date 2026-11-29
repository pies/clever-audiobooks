package pl.ninozaur.audiobooks.library

import java.text.Normalizer
import kotlin.math.abs
import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Track

/**
 * A title reduced to what identifies the book: no "(Unabridged)", "[B008646FZ6]" or
 * "(Long Earth 01)", no accents or punctuation, lower case.
 */
fun normalizeTitle(title: String): String =
  Normalizer.normalize(title.replace(Regex("[(\\[][^)\\]]*[)\\]]"), " "), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}"), "")
    .replace('ł', 'l').replace('Ł', 'L')
    .lowercase()
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
    .trim()

/** Same book: same first author and title, and lengths within 2% (so abridged editions stay apart). */
fun sameBook(a: Book, b: Book): Boolean {
  if (normalizeTitle(a.title) != normalizeTitle(b.title)) return false
  val aa = firstAuthor(a.author)?.let(::authorKey)
  val ba = firstAuthor(b.author)?.let(::authorKey)
  if (aa != null && ba != null && aa != ba) return false
  if (a.durationMs <= 0 || b.durationMs <= 0) return aa != null && aa == ba
  return abs(a.durationMs - b.durationMs) <= 0.02 * maxOf(a.durationMs, b.durationMs)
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
 * those were used more recently. Run after each scan; a copy whose twin disappeared shows again.
 */
suspend fun mergeCopies(db: AppDatabase) {
  val dao = db.books()
  val books = dao.allCopies()
  val groups = mutableListOf<MutableList<Book>>()
  for (b in books.sortedWith(preferredCopy)) {
    groups.firstOrNull { g -> sameBook(g.first(), b) }?.add(b) ?: groups.add(mutableListOf(b))
  }
  for (g in groups) {
    val main = g.first()
    if (main.hiddenBy != null) dao.setHiddenBy(main.id, null)
    if (g.size == 1) continue
    val others = g.drop(1)
    others.filter { it.hiddenBy != main.id }.forEach { dao.setHiddenBy(it.id, main.id) }
    val latest = others.maxBy { it.lastPlayedAt }
    if (latest.lastPlayedAt > main.lastPlayedAt) {
      val (idx, pos) = positionAt(dao.tracks(main.id), absoluteMs(latest, dao.tracks(latest.id)))
      dao.upsertBook(
        main.copy(
          trackIndex = idx,
          positionMs = pos,
          lastPlayedAt = latest.lastPlayedAt,
          finished = latest.finished,
          speed = latest.speed,
          starred = main.starred || latest.starred,
          hiddenBy = null,
        )
      )
    } else if (!main.starred && others.any { it.starred }) {
      dao.setStarred(main.id, true)
    }
  }
}
