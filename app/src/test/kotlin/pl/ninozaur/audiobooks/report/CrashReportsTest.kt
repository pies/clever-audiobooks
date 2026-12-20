package pl.ninozaur.audiobooks.report

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.ninozaur.audiobooks.App
import pl.ninozaur.audiobooks.BuildConfig

class CrashReportsTest {
  @Test fun reportSaysWhereItFailed() {
    val r = CrashReports.report(IllegalStateException("boom"), "main")
    assertTrue(r, r.contains("App: ${BuildConfig.VERSION_NAME}"))
    assertTrue(r, r.contains("Thread: main"))
    assertTrue(r, r.contains("java.lang.IllegalStateException: boom"))
    assertTrue(r, r.lines().size <= 66)
  }

  @Test fun freezeTraceKeepsTheMainThread() {
    val trace = """
      ----- pid 123 at 2026-12-06 -----
      "Signal Catcher" daemon prio=10 tid=2
        at a.b(c)

      "main" prio=5 tid=1 Blocked
        at X.wait(X.kt:1)
        at Looper.loop(Looper.java:2)

      "worker" prio=5 tid=3
        at q.r(s)
    """.trimIndent()
    assertEquals(
      listOf("\"main\" prio=5 tid=1 Blocked", "  at X.wait(X.kt:1)", "  at Looper.loop(Looper.java:2)"),
      CrashReports.mainThread(trace).lines(),
    )
  }
}
