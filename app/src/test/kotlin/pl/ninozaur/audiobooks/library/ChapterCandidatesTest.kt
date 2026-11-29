package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterCandidatesTest {
  @Test fun onlyTheLongestPausesAMinuteApart() {
    val hour = 60 * 60_000L
    // A pause of ~1.3 s every 40 s (sentences), and three long ones (chapter breaks).
    val shortOnes = (1..90).map { Pause(it * 40_000L, 1_300) }
    val breaks = listOf(Pause(600_000, 4_000), Pause(1_500_000, 3_500), Pause(2_900_000, 5_000))
    val got = chapterCandidates(shortOnes + breaks, hour)
    assertEquals(listOf(600_000L, 1_500_000L, 2_900_000L), got)
  }

  @Test fun atMostAboutTenAnHour() {
    val hour = 60 * 60_000L
    val many = (1..60).map { Pause(it * 60_000L, 2_000L + it) }
    val got = chapterCandidates(many, hour)
    assertEquals(10, got.size)
    assertTrue(got == got.sorted())
    // The longest ones win.
    assertTrue(got.all { it >= 51 * 60_000L })
  }

  @Test fun notInTheFirstSeconds() = assertEquals(emptyList<Long>(), chapterCandidates(listOf(Pause(3_000, 3_000)), 30 * 60_000L))

  @Test fun pauseLengths() {
    val levels = List(20) { 1f } + List(30) { 0f } + List(20) { 1f }
    assertEquals(listOf(Pause(50 * 50L, 30 * 50L)), findPauseRuns(levels, 50, 1_200))
  }
}
