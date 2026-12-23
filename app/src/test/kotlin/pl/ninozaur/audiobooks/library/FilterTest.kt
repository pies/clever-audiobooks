package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress

class FilterTest {
  private fun book(id: Long, key: String, finished: Boolean = false, pos: Long = 0) =
    Book(id = id, sourceKey = key, title = "B$id", positionMs = pos, finished = finished)

  private val phoneNew = BookProgress(book(1, "content://tree/a"), 0)
  private val shareStarted = BookProgress(book(2, "http://pc:8765/b", pos = 5_000), 5_000)
  private val downloadedFinished = BookProgress(book(3, "smb://nas/books/c", finished = true), 0)
  private val onPhone = setOf(3L)

  @Test fun groups() {
    assertEquals(LibraryFilter.NEW, progressOf(phoneNew))
    assertEquals(LibraryFilter.STARTED, progressOf(shareStarted))
    assertEquals(LibraryFilter.FINISHED, progressOf(downloadedFinished))
    assertEquals(LibraryFilter.LOCAL, placeOf(phoneNew.book, onPhone))
    assertEquals(LibraryFilter.SHARED, placeOf(shareStarted.book, onPhone))
    assertEquals(LibraryFilter.DOWNLOADED, placeOf(downloadedFinished.book, onPhone))
  }

  @Test fun eachGroupMustMatch() {
    val startedOnAShare = setOf(LibraryFilter.STARTED, LibraryFilter.SHARED, LibraryFilter.POLISH, LibraryFilter.ENGLISH, LibraryFilter.OTHER_LANGUAGE)
    assertTrue(matches(shareStarted, startedOnAShare, onPhone))
    assertFalse(matches(phoneNew, startedOnAShare, onPhone))
    assertFalse(matches(downloadedFinished, startedOnAShare, onPhone))
    // Within a group, any ticked choice will do.
    val notFinished = LibraryFilter.all - LibraryFilter.FINISHED
    assertTrue(matches(phoneNew, notFinished, onPhone) && matches(shareStarted, notFinished, onPhone))
    assertFalse(matches(downloadedFinished, notFinished, onPhone))
  }

  @Test fun allTickedShowsEverything() {
    for (b in listOf(phoneNew, shareStarted, downloadedFinished)) assertTrue(matches(b, LibraryFilter.all, onPhone))
  }

  @Test fun language() {
    assertEquals(LibraryFilter.ENGLISH, languageOf(Book(id = 4, sourceKey = "x", title = "Jingo", language = "en")))
    assertEquals(LibraryFilter.POLISH, languageOf(Book(id = 5, sourceKey = "x", title = "Jingo", language = "pl")))
    // Only the metadata counts: not a guess from the title. Other languages, "und" (the spoken check
    // wasn't sure) and none yet are all "other or unknown".
    assertEquals(LibraryFilter.OTHER_LANGUAGE, languageOf(Book(id = 6, sourceKey = "x", title = "Łups!")))
    assertEquals(LibraryFilter.OTHER_LANGUAGE, languageOf(Book(id = 7, sourceKey = "x", title = "Mort", language = "de")))
    assertEquals(LibraryFilter.OTHER_LANGUAGE, languageOf(Book(id = 8, sourceKey = "x", title = "Mort", language = "und")))
    val polishOnly = LibraryFilter.all - LibraryFilter.ENGLISH - LibraryFilter.OTHER_LANGUAGE
    assertFalse(matches(BookProgress(Book(id = 4, sourceKey = "x", title = "Jingo", language = "en"), 0), polishOnly, onPhone))
    assertTrue(matches(BookProgress(Book(id = 6, sourceKey = "x", title = "Łups!", language = "pl"), 0), polishOnly, onPhone))
  }

  @Test fun aFilterSavedBeforeLanguagesShowsThemAll() {
    val saved = setOf(LibraryFilter.STARTED, LibraryFilter.LOCAL, LibraryFilter.DOWNLOADED, LibraryFilter.SHARED)
    assertEquals(saved + LibraryFilter.POLISH + LibraryFilter.ENGLISH + LibraryFilter.OTHER_LANGUAGE, LibraryFilter.restore(saved))
    // A group with something ticked stays as it was.
    val polishStarted = saved + LibraryFilter.POLISH
    assertEquals(polishStarted, LibraryFilter.restore(polishStarted))
  }
}
