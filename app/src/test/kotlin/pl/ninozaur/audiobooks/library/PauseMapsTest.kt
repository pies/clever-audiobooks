package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PauseMapsTest {
  // Sentences ending at 10.0 s, 14.5 s, 21.0 s (pauses of 0.5 s, 0.4 s, 0.8 s), then a long gap.
  private val pauses = listOf(Pause(10_500, 500), Pause(14_900, 400), Pause(21_800, 800))

  @Test fun sentenceStart() {
    // Rewound to 16 s: the sentence that started at 14.9 s (just before speech, 150 ms early).
    assertEquals(14_750L, PauseMaps.sentenceStart(pauses, 16_000, 4_000))
    // Nothing within 1 s back: stays where it was.
    assertNull(PauseMaps.sentenceStart(pauses, 20_000, 1_000))
    // A pause ending a moment after the target counts (the sentence starts there).
    assertEquals(21_650L, PauseMaps.sentenceStart(pauses, 21_600, 4_000))
  }

  @Test fun nextPauseStart() {
    // Timer ends at 12 s: the next pause begins at 14.5 s.
    assertEquals(14_500L, PauseMaps.nextPauseStart(pauses, 12_000, 20_000))
    // None within 1 s.
    assertNull(PauseMaps.nextPauseStart(pauses, 12_000, 1_000))
    // After the last one: none.
    assertNull(PauseMaps.nextPauseStart(pauses, 30_000, 20_000))
  }
}
