package pl.ninozaur.audiobooks.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class StepBackTest {
  private val lengths = listOf(600_000L, 300_000L, 900_000L)

  @Test fun withinTheFile() = assertEquals(2 to 70_000L, BookPlayer.stepBack(2, 100_000, 30_000) { lengths[it] })

  @Test fun intoTheFileBefore() = assertEquals(1 to 290_000L, BookPlayer.stepBack(2, 20_000, 30_000) { lengths[it] })

  @Test fun pastAWholeShortFile() = assertEquals(0 to 595_000L, BookPlayer.stepBack(2, 5_000, 310_000) { lengths[it] })

  @Test fun notBeforeTheBook() = assertEquals(0 to 0L, BookPlayer.stepBack(0, 10_000, 30_000) { lengths[it] })

  @Test fun unknownLengthGoesToItsStart() = assertEquals(1 to 0L, BookPlayer.stepBack(2, 10_000, 30_000) { null })
}
