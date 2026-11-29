package pl.ninozaur.audiobooks

import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportsTest {
  @Test fun reportSaysWhereItFailed() {
    val r = CrashReports.report(IllegalStateException("boom"), "main")
    assertTrue(r, r.contains("App: ${BuildConfig.VERSION_NAME}"))
    assertTrue(r, r.contains("Thread: main"))
    assertTrue(r, r.contains("java.lang.IllegalStateException: boom"))
    assertTrue(r, r.lines().size <= 66)
  }
}
