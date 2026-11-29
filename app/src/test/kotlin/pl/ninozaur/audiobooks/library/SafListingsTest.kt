package pl.ninozaur.audiobooks.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafListingsTest {
  private val rows = listOf(SafListings.Row("primary:A/Jingo/01.mp3", "01.mp3", false, 1000, 5))

  private fun file() = File.createTempFile("listings", ".json").apply { deleteOnExit() }

  @Test fun anUnchangedFolderIsNotAskedAgain() {
    val f = file()
    SafListings(f).apply { put("primary:A/Jingo", 100, rows); save() }
    val next = SafListings(f)
    assertEquals(rows, next.get("primary:A/Jingo", 100))
    // Something added, removed or renamed in it: its time changed.
    assertNull(next.get("primary:A/Jingo", 101))
  }

  @Test fun lookingAfreshAsksEveryFolderButRemembersThem() {
    val f = file()
    SafListings(f).apply { put("primary:A/Jingo", 100, rows); save() }
    val fresh = SafListings(f, reuse = false)
    assertNull(fresh.get("primary:A/Jingo", 100))
    fresh.put("primary:A/Jingo", 100, rows)
    fresh.save()
    assertEquals(rows, SafListings(f).get("primary:A/Jingo", 100))
  }

  @Test fun foldersGoneSinceAreForgotten() {
    val f = file()
    SafListings(f).apply { put("primary:A/Jingo", 100, rows); put("primary:A/Mort", 200, rows); save() }
    // The next scan only meets Jingo.
    SafListings(f).apply { get("primary:A/Jingo", 100); save() }
    assertNull(SafListings(f).get("primary:A/Mort", 200))
  }
}
