package pl.ninozaur.audiobooks.report

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.ui.Store
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId

/**
 * Crashes and freezes, kept on the phone and sent only when the listener chooses: the next start
 * offers a bug report with the crash in it (see [BugReports]). Nothing is sent by itself. (The Play
 * Store edition's crashes also show in the Play Console.)
 */
object CrashReports {
  private const val ISSUES = "https://github.com/pies/clever-audiobooks/issues/new"

  private fun file(context: Context) = File(context.filesDir, "last-crash.txt")

  private val _last = MutableStateFlow<String?>(null)
  /** The last crash's report, if there's one not yet sent or dismissed. */
  val last: StateFlow<String?> = _last

  /** Saves a crash's report before the app stops; the usual handling then carries on. */
  fun install(context: Context) {
    val app = context.applicationContext
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, e ->
      runCatching { file(app).writeText(report(e, thread.name)) }
      runCatching { Trail.crash(e, thread.name) }
      previous?.uncaughtException(thread, e)
    }
  }

  /** What's saved: the app and Android versions, the phone model, and where it failed. */
  fun report(e: Throwable, thread: String): String {
    val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
    return buildString {
      append(BugReports.about())
      appendLine("Thread: $thread")
      appendLine()
      append(trace.lineSequence().take(60).joinToString("\n"))
    }
  }

  /**
   * At start (off the main thread): how the app last ended, from Android's own record, goes in the
   * activity log. A freeze ("not responding") or a crash in native code, which the handler above
   * can't see, is offered like a crash. Then the last crash, if any, is offered.
   */
  fun check(context: Context, settings: Settings) {
    val updated = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
    if (Build.VERSION.SDK_INT >= 30) runCatching { exits(context, settings, updated) }.onFailure { Trail.w("Exit", "Can't read how the app ended", it) }
    val f = file(context).takeIf { it.exists() }
    // One from before the app was last updated is dropped: that version is gone, and the update may well have fixed it.
    if (f != null && f.lastModified() < updated) f.delete()
    _last.value = f?.takeIf { it.exists() }?.readText()
  }

  @RequiresApi(30)
  private fun exits(context: Context, settings: Settings, updated: Long) {
    val am = context.getSystemService(ActivityManager::class.java)
    val seen = settings.exitsSeenAt
    val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 10).filter { it.timestamp > seen }.sortedBy { it.timestamp }
    if (exits.isEmpty()) return
    settings.exitsSeenAt = exits.maxOf { it.timestamp }
    for (x in exits) {
      val what = reason(x.reason)
      Trail.i("Exit", "${at(x.timestamp)}: $what (${x.description ?: "no details"}; importance ${x.importance}, ${x.pss / 1024} MB)")
      val serious = x.reason == ApplicationExitInfo.REASON_ANR || x.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
      if (!serious || x.timestamp < updated || seen == 0L) continue
      val f = file(context)
      if (f.exists() && f.lastModified() >= x.timestamp) continue
      val trace = if (x.reason == ApplicationExitInfo.REASON_ANR) runCatching { x.traceInputStream?.bufferedReader()?.use { mainThread(it.readText()) } }.getOrNull() else null
      val report = buildString {
        append(BugReports.about())
        appendLine("Ended: $what at ${at(x.timestamp)}")
        x.description?.let { appendLine("Details: $it") }
        trace?.let { appendLine(); append(it) }
      }
      Trail.w("Exit", report)
      f.writeText(report)
    }
  }

  private fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime().withNano(0).toString().replace('T', ' ')

  /** The main thread's stack from a "not responding" trace: where the app was stuck. */
  internal fun mainThread(trace: String): String {
    val lines = trace.lines()
    val start = lines.indexOfFirst { it.startsWith("\"main\"") }
    if (start < 0) return lines.take(60).joinToString("\n")
    return lines.drop(start).takeWhile { it.isNotBlank() }.take(80).joinToString("\n")
  }

  private fun reason(r: Int) = when (r) {
    ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
    ApplicationExitInfo.REASON_CRASH -> "crash"
    ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
    ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
    ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android for memory"
    ApplicationExitInfo.REASON_SIGNALED -> "closed by Android (signal)"
    ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user"
    ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
    ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "closed for using too much"
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
    ApplicationExitInfo.REASON_FREEZER -> "frozen"
    ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"
    ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "package changed"
    else -> "other ($r)"
  }

  fun dismiss(context: Context) {
    file(context).delete()
    _last.value = null
  }

  /** A new GitHub issue (for a build without the report service): what was written and the crash, cut to what a link can carry. */
  fun issueUrl(text: String, report: String?): Uri {
    val firstLine = report?.lineSequence()?.dropWhile { it.isNotBlank() }?.drop(1)?.firstOrNull().orEmpty()
    val title = if (report != null) "Crash: " + firstLine.take(100) else text.lineSequence().first().take(100)
    val body = text.ifBlank { "What were you doing when it happened?\n\n" } +
      "\n\n```\n${(report ?: BugReports.about()).take(5_000)}\n```"
    return Uri.parse(ISSUES).buildUpon()
      .appendQueryParameter("title", title)
      .appendQueryParameter("body", body)
      .build()
  }
}
