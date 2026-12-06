package pl.ninozaur.audiobooks

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailTest {
  @Test fun logsLinesKeepsAWeekAndForgetsWhenOff() {
    val files = Files.createTempDirectory("trail").toFile()
    val dir = File(files, "trail").apply { mkdirs() }
    val old = File(dir, "${LocalDate.now().minusDays(Trail.KEEP_DAYS)}.log").apply { writeText("old\n") }
    val recent = File(dir, "${LocalDate.now().minusDays(Trail.KEEP_DAYS - 1)}.log").apply { writeText("recent\n") }
    Trail.init(files, enabled = true)
    Trail.i("Test", "hello")
    Trail.w("Test", "trouble", IllegalStateException("boom"))
    val log = Trail.read()
    assertFalse("a week old is dropped", old.exists())
    assertTrue(recent.exists())
    assertTrue(log, log.startsWith("recent\n"))
    assertTrue(log, Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} I/Test( \[[^]]+])?: hello""").containsMatchIn(log))
    assertTrue(log, log.contains("java.lang.IllegalStateException: boom"))

    Trail.setEnabled(false)
    Trail.i("Test", "not kept")
    assertEquals("", Trail.read())
    Trail.setEnabled(true)
    files.deleteRecursively()
  }

  @Test fun loginsInAddressesAreHidden() {
    assertEquals("smb://…@nas/books and http://…@10.0.0.2:8080/a", Trail.scrub("smb://me:secret@nas/books and http://me@10.0.0.2:8080/a"))
    assertEquals("http://nas:8080/a@b.mp3", Trail.scrub("http://nas:8080/a@b.mp3"))
  }
}
