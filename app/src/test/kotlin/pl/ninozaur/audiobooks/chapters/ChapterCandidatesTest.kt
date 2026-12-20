package pl.ninozaur.audiobooks.chapters

import pl.ninozaur.audiobooks.audio.Pause
import pl.ninozaur.audiobooks.audio.findPauseRuns

import pl.ninozaur.audiobooks.data.Chapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterCandidatesTest {
  @Test fun onlyTheLongestPausesApart() {
    val hour = 60 * 60_000L
    // A pause of ~1.3 s every 40 s (sentences), and three long ones (chapter breaks).
    val shortOnes = (1..90).map { Pause(it * 40_000L, 1_300) }
    val breaks = listOf(Pause(600_000, 4_000), Pause(1_500_000, 3_500), Pause(2_900_000, 5_000))
    val got = chapterCandidates(shortOnes + breaks, hour).map { it.endMs }
    assertEquals(listOf(600_000L, 1_500_000L, 2_900_000L), got)
  }

  @Test fun atMostAboutTenAnHour() {
    val hour = 60 * 60_000L
    val many = (1..60).map { Pause(it * 60_000L, 2_000L + it) }  // a minute apart, so the 15 s rule doesn't bite
    val got = chapterCandidates(many, hour).map { it.endMs }
    assertEquals(10, got.size)
    assertTrue(got == got.sorted())
    // The longest ones win.
    assertTrue(got.all { it >= 51 * 60_000L })
  }

  @Test fun notInTheFirstSeconds() = assertEquals(emptyList<Pause>(), chapterCandidates(listOf(Pause(3_000, 3_000)), 30 * 60_000L))

  @Test fun pauseLengths() {
    val levels = List(20) { 1f } + List(30) { 0f } + List(20) { 1f }
    assertEquals(listOf(Pause(50 * 50L, 30 * 50L)), findPauseRuns(levels, 50, 1_200))
  }
}

class ChapterCandidatesSpacingTest {
  // "Część pierwsza" after a long pause, then "Rozdział pierwszy" 21 s later: both are listened to.
  @Test fun closeAnnouncementsBothKept() =
    org.junit.Assert.assertEquals(listOf(93_000L, 114_000L), chapterCandidates(listOf(Pause(93_000, 5_000), Pause(114_000, 2_500)), 3_600_000).map { it.endMs })
}

class LearnedChapterPausesTest {
  // Chapter breaks in this book were 3.0 and 3.4 s, so 2.1–4.76 s is about that length. Listened
  // to: those (nearest first), and the two longest above (a part break); not the 2.05 s pause, nor
  // the other long ones.
  @Test fun aboutTheLearnedLength() {
    val pauses = listOf(
      Pause(100_000, 2_050), Pause(200_000, 3_200), Pause(300_000, 9_000), Pause(400_000, 2_600),
      Pause(500_000, 5_000), Pause(600_000, 12_000), Pause(700_000, 11_000),
    )
    val got = chapterCandidates(pauses, 30 * 60_000L, learned = listOf(3_000, 3_400)).map { it.endMs }
    org.junit.Assert.assertEquals(listOf(200_000L, 400_000L, 600_000L, 700_000L), got)
  }

  @Test fun oneAnnouncementIsntEnoughToLearnFrom() =
    org.junit.Assert.assertEquals(
      listOf(100_000L, 200_000L, 300_000L),
      chapterCandidates(listOf(Pause(100_000, 2_100), Pause(200_000, 3_200), Pause(300_000, 9_000)), 30 * 60_000L, learned = listOf(3_000)).map { it.endMs },
    )
}
