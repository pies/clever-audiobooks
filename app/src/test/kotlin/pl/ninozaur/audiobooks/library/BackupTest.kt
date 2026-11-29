package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.ninozaur.audiobooks.data.Book

class BackupTest {
  private val jingo = Book(id = 1, sourceKey = "http://pc:8765/Audiobooks/EN/Jingo", title = "Jingo", author = "Terry Pratchett")

  @Test fun roundTrip() {
    val b = jingo.copy(trackIndex = 3, positionMs = 120_000, speed = 1.25f, lastPlayedAt = 5_000, starred = true, series = "Discworld", seriesIndex = 21f, audio = "{\"speech\":2}", language = "en")
    val e = Backup.entryOf(b)
    assertEquals(e, Backup.entryFrom(Backup.toJson(e)))
  }

  @Test fun matchByAddressThenTitleAndAuthor() {
    val books = listOf(jingo, Book(id = 2, sourceKey = "content://tree/PL/Kolor magii", title = "Kolor magii", author = "Terry Pratchett"))
    assertEquals(1L, Backup.match(Backup.entryOf(jingo), books)?.id)
    // Another phone, another address: the same title and author.
    val elsewhere = Backup.entryOf(jingo.copy(sourceKey = "smb://nas/books/Jingo"))
    assertEquals(1L, Backup.match(elsewhere, books)?.id)
    assertNull(Backup.match(Backup.entryOf(jingo.copy(sourceKey = "x", title = "Mort")), books))
  }

  @Test fun whereYouAreComesFromTheLastPlayed() {
    val here = jingo.copy(trackIndex = 1, positionMs = 10_000, lastPlayedAt = 1_000)
    val newer = Backup.entryOf(jingo.copy(trackIndex = 5, positionMs = 99_000, lastPlayedAt = 2_000, speed = 1.5f))
    val older = Backup.entryOf(jingo.copy(trackIndex = 0, positionMs = 0, lastPlayedAt = 500))
    Backup.merge(here, newer).let { assertEquals(5, it.trackIndex); assertEquals(99_000L, it.positionMs); assertEquals(1.5f, it.speed) }
    Backup.merge(here, older).let { assertEquals(1, it.trackIndex); assertEquals(10_000L, it.positionMs) }
  }

  @Test fun choicesAndCorrectionsCarryOver() {
    val here = jingo.copy(series = "Discworld", seriesIndex = 20f)  // the lookup got it wrong
    val mine = Backup.entryOf(jingo.copy(starred = true, hidden = false, series = "Discworld", seriesIndex = 21f, audio = "{\"louder\":2}"))
    val merged = Backup.merge(here, mine)
    assertTrue(merged.starred)
    assertEquals(21f, merged.seriesIndex)
    assertEquals("{\"louder\":2}", merged.audio)
  }
}
