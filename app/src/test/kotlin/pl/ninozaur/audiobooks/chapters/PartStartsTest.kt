package pl.ninozaur.audiobooks.chapters

import pl.ninozaur.audiobooks.audio.Pause

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PartStartsTest {
  private val min = 60_000L

  @Test fun cutAtTheLongestPauseBetween20And30Minutes() {
    val pauses = listOf(Pause(18 * min, 5_000), Pause(22 * min, 2_100), Pause(27 * min, 3_000), Pause(29 * min, 1_500), Pause(50 * min, 2_500))
    assertEquals(listOf(27 * min - 300), partStarts(pauses, 60 * min))
  }

  @Test fun noPauseThereCutsAt25Minutes() {
    assertEquals(listOf(25 * min, 50 * min, 70 * min), partStarts(emptyList(), 90 * min))
  }

  @Test fun theLastStretchIsHalved() {
    assertEquals(listOf(22 * min), partStarts(listOf(Pause(15 * min, 4_000), Pause(22 * min + 300, 2_000)), 45 * min))
  }

  @Test fun shortFileStaysWhole() {
    assertEquals(emptyList<Long>(), partStarts(listOf(Pause(20 * min, 3_000)), 35 * min))
  }

  @Test fun twelveHoursMakeAbout30Parts() {
    // A sentence pause every 20 s, a scene break every 7 minutes.
    val pauses = (1..2160).map { i -> Pause(i * 20_000L, if (i % 21 == 0) 2_500L else 600L) }
    val starts = partStarts(pauses, 720 * min)
    assertTrue(starts.size in 24..35)
    val lengths = (listOf(0L) + starts).zip(starts + 720 * min).map { (a, b) -> b - a }
    assertTrue(lengths.dropLast(2).all { it in 20 * min..30 * min })
    assertTrue(lengths.takeLast(2).all { it in 15 * min..35 * min })
    assertTrue(starts.all { s -> pauses.any { it.endMs - 300 == s && it.lengthMs == 2_500L } })
  }
}
