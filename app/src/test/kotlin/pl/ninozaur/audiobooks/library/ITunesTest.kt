package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Test

class ITunesTest {
  @Test fun seriesAfterColon() =
    assertEquals(Triple("Off to Be the Wizard", "Magic 2.0", 1f), ITunes.parse("Off to Be the Wizard: Magic 2.0, Book 1"))

  @Test fun titleWithBrackets() =
    assertEquals(Triple("We Are Legion (We Are Bob)", "Bobiverse", 1f), ITunes.parse("We Are Legion (We Are Bob): Bobiverse, Book 1"))

  @Test fun seriesInBracketsWithWords() =
    assertEquals(Triple("Transmission", "The Invasion Chronicles", 1f), ITunes.parse("Transmission (The Invasion Chronicles—Book One): A Science Fiction Thriller"))

  @Test fun noSeries() = assertEquals(Triple("Lightless", null, null), ITunes.parse("Lightless"))
}
