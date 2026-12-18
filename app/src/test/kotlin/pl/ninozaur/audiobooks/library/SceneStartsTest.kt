package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneStartsTest {
  private val min = 60_000L

  @Test fun longPausesBecomeScenes() {
    // Sentence pauses every 20 s, scene breaks at 10, 25 and 40 minutes.
    val pauses = (1..180).map { Pause(it * 20_000L + 7_000, 600) } + listOf(Pause(10 * min, 3_000), Pause(25 * min, 2_100), Pause(40 * min, 4_000))
    assertEquals(listOf(10 * min - 300, 25 * min - 300, 40 * min - 300), sceneStarts(pauses.sortedBy { it.endMs }, 60 * min))
  }

  @Test fun atMostOnePerTenMinutesTheLongestKept() {
    val pauses = (1..20).map { Pause(it * 3 * min, if (it == 5) 5_000L else 2_000L + it) }
    val starts = sceneStarts(pauses, 60 * min)
    assertEquals(6, starts.size)
    assertTrue(15 * min - 300 in starts)
  }

  @Test fun breaksCloseTogetherCountOnce() {
    val pauses = listOf(Pause(10 * min, 2_500), Pause(10 * min + 30_000, 3_000), Pause(30 * min, 2_200))
    assertEquals(listOf(10 * min + 30_000 - 300, 30 * min - 300), sceneStarts(pauses, 60 * min))
  }

  @Test fun notRightAtTheStartOrEnd() {
    val pauses = listOf(Pause(60_000, 4_000), Pause(20 * min, 2_500), Pause(59 * min, 4_000))
    assertEquals(listOf(20 * min - 300), sceneStarts(pauses, 60 * min))
  }
}
