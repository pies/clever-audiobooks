package pl.ninozaur.audiobooks.chapters

import pl.ninozaur.audiobooks.data.Chapter

import org.junit.Assert.assertEquals
import org.junit.Test

class PartTitlesTest {
  @Test fun sharedNameDropped() =
    assertEquals(listOf("Part 1", "Part 2", "Part 10"), partTitles(listOf("Discworld 21 - Jingo - 01", "Discworld 21 - Jingo - 02", "Discworld 21 - Jingo - 10")))

  @Test fun singleDigitsKeepTheirNumber() =
    assertEquals(listOf("Part 1", "Part 2"), partTitles(listOf("Jingo 01", "Jingo 02")))

  @Test fun namedPartsKept() =
    assertEquals(listOf("Prologue", "The Watch"), partTitles(listOf("Jingo - Prologue", "Jingo - The Watch")))

  @Test fun chapterWordsKept() =
    assertEquals(listOf("Chapter 1", "Chapter 2"), partTitles(listOf("Chapter 1", "Chapter 2")))

  @Test fun polishChapterWordsKept() =
    assertEquals(listOf("Rozdział 1", "Rozdział 2"), partTitles(listOf("Rozdział 1", "Rozdział 2")))

  @Test fun sharedEndingDropped() =
    assertEquals(listOf("Part 1", "Part 2"), partTitles(listOf("Jingo 1 (Unabridged)", "Jingo 2 (Unabridged)")))

  @Test fun nothingSharedKept() =
    assertEquals(listOf("Intro", "Outro"), partTitles(listOf("Intro", "Outro")))

  @Test fun oneFileKept() = assertEquals(listOf("Jingo"), partTitles(listOf("Jingo")))
}
