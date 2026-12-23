package pl.ninozaur.audiobooks.library

import androidx.annotation.StringRes
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.metadata.isPolish

/**
 * What the library can be narrowed to, in three groups: how far a book is ([group] 0), where it
 * plays from (1) and its language (2). A book shows when it matches a ticked choice in each group.
 */
enum class LibraryFilter(val group: Int, @StringRes val label: Int) {
  NEW(0, R.string.filter_new),
  STARTED(0, R.string.filter_started),
  FINISHED(0, R.string.filter_finished),
  LOCAL(1, R.string.filter_local),
  DOWNLOADED(1, R.string.filter_downloaded),
  SHARED(1, R.string.filter_shared),
  POLISH(2, R.string.filter_polish),
  ENGLISH(2, R.string.filter_english),
  OTHER_LANGUAGE(2, R.string.filter_other_language);

  companion object {
    val groupNames = listOf(R.string.filter_group_progress, R.string.filter_group_where, R.string.filter_group_language)
    val all: Set<LibraryFilter> = entries.toSet()

    /**
     * A saved filter, with every choice of a group it has none of: a filter saved before the
     * group existed (language came later) would otherwise show nothing.
     */
    fun restore(saved: Set<LibraryFilter>): Set<LibraryFilter> =
      saved + entries.groupBy { it.group }.values.filter { group -> group.none { it in saved } }.flatten()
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

/** Polish, English, or another (or unknown); without a language from tags or the lookup, Polish letters in the title make it Polish. */
fun languageOf(book: Book): LibraryFilter = when {
  book.language == "en" -> LibraryFilter.ENGLISH
  isPolish(book) -> LibraryFilter.POLISH
  else -> LibraryFilter.OTHER_LANGUAGE
}

fun matches(item: BookProgress, on: Set<LibraryFilter>, fullyLocal: Set<Long>): Boolean =
  progressOf(item) in on && placeOf(item.book, fullyLocal) in on && languageOf(item.book) in on
