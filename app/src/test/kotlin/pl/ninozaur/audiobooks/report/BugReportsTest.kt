package pl.ninozaur.audiobooks.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BugReportsTest {
  @Test fun settingsLeaveOutLoginsAndTheAccount() {
    val s = BugReports.settings(mapOf(
      "servers" to """[{"name":"NAS","url":"http://192.168.1.2:8765/","user":"me","pass":"secret","alt":"http://100.1.1.1:8765/"}]""",
      "syncAccount" to "someone@example.com",
      "sleepFadeMs" to 30_000L,
      "folded" to setOf("a"),
    ))
    val text = s.toString()
    assertFalse(text, text.contains("secret") || text.contains("\"me\"") || text.contains("someone@"))
    val nas = s.getJSONArray("servers").getJSONObject(0)
    assertEquals("NAS", nas.getString("name"))
    assertEquals("http://100.1.1.1:8765/", nas.getString("alt"))
    assertEquals(true, nas.getBoolean("login"))
    assertEquals("(set)", s.getString("syncAccount"))
    assertEquals(30_000L, s.getLong("sleepFadeMs"))
    assertEquals("a", s.getJSONArray("folded").getString(0))
  }
}
