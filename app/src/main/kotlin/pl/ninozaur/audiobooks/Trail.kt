package pl.ninozaur.audiobooks

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The activity log: what the app did over the last week (books loaded and played, the player's
 * state, errors, share checks, scans, crashes), kept on the phone to find out afterwards why
 * something went wrong. It goes nowhere by itself: a bug report sends it only if the listener
 * leaves it in. One file a day, the oldest dropped after [KEEP_DAYS]; off in Settings deletes it.
 *
 * Lines go to logcat as well. Writing happens on a thread of its own, so logging never waits.
 */
object Trail {
  const val KEEP_DAYS = 7L
  /** A day's file stops growing here (a loop gone wrong mustn't fill the phone). */
  private const val MAX_DAY_BYTES = 4L * 1024 * 1024

  @Volatile private var dir: File? = null
  @Volatile var enabled = true
    private set

  private val writer = Executors.newSingleThreadExecutor { Thread(it, "trail").apply { isDaemon = true } }
  private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
  private val zone get() = ZoneId.systemDefault()

  fun init(filesDir: File, enabled: Boolean) {
    dir = File(filesDir, "trail")
    setEnabled(enabled)
  }

  /** Turned off, the log is deleted; on, it starts again. */
  fun setEnabled(on: Boolean) {
    enabled = on
    writer.execute { if (on) prune() else dir?.listFiles()?.forEach { it.delete() } }
  }

  fun i(tag: String, message: String) = log('I', tag, message, null)
  fun w(tag: String, message: String, error: Throwable? = null) = log('W', tag, message, error)
  fun e(tag: String, message: String, error: Throwable? = null) = log('E', tag, message, error)

  private fun log(level: Char, tag: String, message: String, error: Throwable?) {
    // (Not in JVM tests, which have no logcat.)
    runCatching {
      val priority = when (level) { 'E' -> android.util.Log.ERROR; 'W' -> android.util.Log.WARN; else -> android.util.Log.INFO }
      android.util.Log.println(priority, tag, message + (error?.let { "\n" + android.util.Log.getStackTraceString(it) } ?: ""))
    }
    if (!enabled || dir == null) return
    val at = System.currentTimeMillis()
    val thread = Thread.currentThread().name
    writer.execute { write(line(at, level, tag, message, error, thread)) }
  }

  /** The app is about to stop: written straight away, after what's waiting to be written. */
  fun crash(error: Throwable, thread: String) {
    if (!enabled || dir == null) return
    val line = line(System.currentTimeMillis(), 'E', "Crash", "The app stopped", error, thread)
    writer.execute { write(line) }
    writer.shutdown()
    runCatching { writer.awaitTermination(1, TimeUnit.SECONDS) }
  }

  private fun line(at: Long, level: Char, tag: String, message: String, error: Throwable?, thread: String): String = buildString {
    append(stamp.format(Instant.ofEpochMilli(at).atZone(zone))).append(' ').append(level).append('/').append(tag)
    if (thread != "main") append(" [").append(thread).append(']')
    append(": ").append(scrub(message))
    error?.let { append('\n').append(scrub(StringWriter().also { w -> it.printStackTrace(PrintWriter(w)) }.toString().trimEnd())) }
  }

  private fun write(line: String) {
    val d = dir ?: return
    runCatching {
      d.mkdirs()
      val f = File(d, "${LocalDate.now(zone)}.log")
      if (!f.exists()) prune()
      if (f.length() < MAX_DAY_BYTES) f.appendText(line + "\n")
      else if (f.length() < MAX_DAY_BYTES + 200) f.appendText("(The log is full for today.)\n")
    }
  }

  /** Drops days older than a week. */
  private fun prune() {
    val oldest = LocalDate.now(zone).minusDays(KEEP_DAYS - 1).toString()
    dir?.listFiles()?.filter { it.name.removeSuffix(".log") < oldest }?.forEach { it.delete() }
  }

  /** The whole log, oldest first (once what's waiting is written). */
  fun read(): String {
    runCatching { writer.submit {}.get(2, TimeUnit.SECONDS) }
    return dir?.listFiles()?.filter { it.name.endsWith(".log") }?.sortedBy { it.name }
      ?.joinToString("") { runCatching { it.readText() }.getOrDefault("") }.orEmpty()
  }

  /** A login in an address (user:password@) never goes in the log. */
  fun scrub(text: String): String = LOGIN.replace(text) { "${it.groupValues[1]}…@" }

  private val LOGIN = Regex("""([a-z][a-z0-9+.-]*://)[^/\s@]+@""", RegexOption.IGNORE_CASE)
}
