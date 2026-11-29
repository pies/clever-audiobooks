package pl.ninozaur.audiobooks

import android.content.Context
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Crashes, kept on the phone and sent only when the listener chooses: the next start offers it,
 * and sending opens a new GitHub issue with the report filled in, to read and edit first. Nothing
 * is sent by itself. (The Play Store edition's crashes also show in the Play Console.)
 */
object CrashReports {
  private const val ISSUES = "https://github.com/pies/clever-audiobooks/issues/new"

  private fun file(context: Context) = File(context.filesDir, "last-crash.txt")

  /** Saves a crash's report before the app stops; the usual handling then carries on. */
  fun install(context: Context) {
    val app = context.applicationContext
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, e ->
      runCatching { file(app).writeText(report(e, thread.name)) }
      previous?.uncaughtException(thread, e)
    }
  }

  /** What's saved: the app and Android versions, the phone model, and where it failed. */
  fun report(e: Throwable, thread: String): String {
    val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
    return buildString {
      appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.FLAVOR})")
      appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
      appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}")
      appendLine("Thread: $thread")
      appendLine()
      append(trace.lineSequence().take(60).joinToString("\n"))
    }
  }

  /** The last crash's report, if there's one not yet sent or dismissed. */
  fun pending(context: Context): String? = file(context).takeIf { it.exists() }?.readText()

  fun dismiss(context: Context) {
    file(context).delete()
  }

  /** A new GitHub issue with the report in it (cut to what a link can carry). */
  fun issueUrl(report: String): Uri {
    val firstLine = report.lineSequence().dropWhile { it.isNotBlank() }.drop(1).firstOrNull().orEmpty()
    val title = "Crash: " + firstLine.take(100)
    val body = "What were you doing when it happened?\n\n\n```\n${report.take(5_000)}\n```"
    return Uri.parse(ISSUES).buildUpon()
      .appendQueryParameter("title", title)
      .appendQueryParameter("body", body)
      .build()
  }
}
