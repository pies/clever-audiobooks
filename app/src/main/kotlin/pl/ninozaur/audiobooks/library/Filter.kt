package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.R
import androidx.annotation.StringRes
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress

/**
 * What the library can be narrowed to, in two groups: how far a book is ([group] 0) and where it
 * plays from (1). A book shows when it matches a ticked choice in each group.
 */
enum class LibraryFilter(val group: Int, @StringRes val label: Int) {
  NEW(0, R.string.filter_new),
  STARTED(0, R.string.filter_started),
  FINISHED(0, R.string.filter_finished),
  LOCAL(1, R.string.filter_local),
  DOWNLOADED(1, R.string.filter_downloaded),
  SHARED(1, R.string.filter_shared);

  companion object {
    val groupNames = listOf(R.string.filter_group_progress, R.string.filter_group_where)
    val all: Set<LibraryFilter> = entries.toSet()
  }
}

/** New (not started), started, or finished. */
fun progressOf(item: BookProgress): LibraryFilter = when {
  item.book.finished -> LibraryFilter.FINISHED
  item.playedMs > 0 || item.book.positionMs > 0 || item.book.trackIndex > 0 -> LibraryFilter.STARTED
  else -> LibraryFilter.NEW
}

/** In a phone folder, on a share with all its files downloaded, or on a share (streamed). */
fun placeOf(book: Book, fullyLocal: Set<Long>): LibraryFilter = when {
  !book.isRemote -> LibraryFilter.LOCAL
  book.id in fullyLocal -> LibraryFilter.DOWNLOADED
  else -> LibraryFilter.SHARED
}

fun matches(item: BookProgress, on: Set<LibraryFilter>, fullyLocal: Set<Long>): Boolean =
  progressOf(item) in on && placeOf(item.book, fullyLocal) in on
