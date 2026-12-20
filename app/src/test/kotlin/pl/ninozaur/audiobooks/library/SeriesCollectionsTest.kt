package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.metadata.notSeries

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesCollectionsTest {
  @Test fun collectionsAndAuthorsAreNotSeries() {
    assertTrue(notSeries("Dzieła Stanisława Lema", "Stanisław Lem"))
    assertTrue(notSeries("Wielka kolekcja", "Terry Pratchett"))
    assertTrue(notSeries("Terry Pratchett", "Terry Pratchett"))
  }

  @Test fun realSeriesAre() {
    assertFalse(notSeries("Świat Dysku", "Terry Pratchett"))
    assertFalse(notSeries("Magic 2.0", "Scott Meyer"))
    assertFalse(notSeries("Wiedźmin", "Andrzej Sapkowski"))
  }
}
