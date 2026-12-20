package pl.ninozaur.audiobooks.library

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.ninozaur.audiobooks.App
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.audio.LanguageWorker
import pl.ninozaur.audiobooks.audio.Whisper
import pl.ninozaur.audiobooks.chapters.WhisperChapterWorker
import pl.ninozaur.audiobooks.metadata.LookupWorker
import pl.ninozaur.audiobooks.metadata.authors
import pl.ninozaur.audiobooks.sync.Backup
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal fun Context.progressNotification(id: Int, title: String, text: String, done: Long = 0, total: Long = 0) =
  ForegroundInfo(
    id,
    NotificationCompat.Builder(this, App.DOWNLOAD_CHANNEL)
      .setSmallIcon(android.R.drawable.stat_sys_download)
      .setContentTitle(title)
      .setContentText(text)
      .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total == 0L)
      .setOngoing(true)
      .setSilent(true)
      .build(),
    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
  )

internal fun Context.notifyDone(id: Int, text: String) {
  val n = NotificationCompat.Builder(this, App.DOWNLOAD_CHANNEL)
    .setSmallIcon(android.R.drawable.stat_sys_download_done)
    .setContentTitle(text)
    .build()
  getSystemService(NotificationManager::class.java).notify(id, n)
}

/**
 * Rescans library sources in the background, so closing the app doesn't cut a scan short.
 * With no source given it scans them all. Progress is a "status" string.
 */
class LibraryScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = scanLock.withLock { scan() }

  private suspend fun scan(): Result {
    val app = applicationContext.app
    val only = inputData.getString(KEY_SOURCE)
    val fresh = inputData.getBoolean(KEY_FRESH, false)
    val sources = app.settings.sources.filter { only == null || it.uri == only }
    val scanStart = System.currentTimeMillis()
    Trail.i("LibraryScan", "Scan of ${if (only == null) "all ${sources.size} folders" else "one folder"}${if (fresh) ", fresh" else ""}${if (inputData.getBoolean(KEY_ONE_OFF, false)) ", asked for" else ""} (attempt ${runAttemptCount + 1})")
    // Android may refuse a foreground notification for a scan started in the background (the
    // periodic one); it then runs as ordinary background work.
    // Not for the first second: a quick scan doesn't flash a notification.
    val startedAt = SystemClock.elapsedRealtime()
    suspend fun show(status: String) {
      if (SystemClock.elapsedRealtime() - startedAt < 1_000) return
      runCatching { setForeground(applicationContext.progressNotification(NOTIFICATION, applicationContext.getString(R.string.notif_updating), status)) }
    }
    show(applicationContext.getString(R.string.looking_for_books))
    var failed = false
    // When the rules for titles and authors change, every book's name is read again once.
    val reread = app.settings.namingVersion < NAMING_VERSION
    // Series found online under older rules may be wrong: clear them; names and the lookup refill them.
    if (reread) app.db.books().resetSeries()
    // All sources at once: the phone folder and the shares wait on different things. Progress is
    // the books of all of them together ("book 40 of 211").
    val counts = ConcurrentHashMap<Int, Pair<Int, Int>>()
    val statusLock = Mutex()
    var shownAt = 0L
    coroutineScope {
      sources.mapIndexed { k, s ->
        launch {
          try {
            app.importer.scanSource(s, reread, fresh) { done, total ->
              counts[k] = done to total
              // Four times a second at most: each update is a notification, and slow.
              val now = SystemClock.elapsedRealtime()
              if (now - shownAt < 250 && done < total) return@scanSource
              shownAt = now
              statusLock.withLock {
                val status = applicationContext.getString(R.string.scanning_all, counts.values.sumOf { it.first }, counts.values.sumOf { it.second })
                setProgress(workDataOf(KEY_STATUS to status))
                show(status)
              }
            }
          } catch (e: Exception) {
            if (e is CancellationException) throw e
            // A share that's off, or a folder that was removed: keep its books and try next time.
            Trail.w("LibraryScan", "Can't scan ${s.uri}", e)
            failed = true
          }
        }
      }
    }
    if (reread && !failed && only == null) app.settings.namingVersion = NAMING_VERSION
    if (!failed && only == null) {
      app.settings.scannedAt = System.currentTimeMillis()
      // What this scan found is new now; what the one before found isn't any more.
      app.settings.newSince = scanStart
      // A full scan started by hand (or on opening the app): the next automatic one is 4 hours from now.
      if (inputData.getBoolean(KEY_ONE_OFF, false)) schedule(applicationContext, restart = true)
    }
    val books = app.db.books().books().size
    Trail.i("LibraryScan", "Scan ${if (failed) "partly failed" else "done"} in ${(System.currentTimeMillis() - scanStart) / 1000} s: $books books")
    mergeCopies(app.db)
    // An imported backup's books that weren't in the library yet: placed now if they've appeared.
    runCatching { Backup.applyPending(applicationContext) }.onFailure { Trail.w("LibraryScan", "Backup entries", it) }
    LookupWorker.start(applicationContext)
    // Books already looked up without a language found can be listened to meanwhile.
    LanguageWorker.start(applicationContext)
    ChapterWorker.start(applicationContext)
    AutoDownloadWorker.start(applicationContext)
    return if (failed && runAttemptCount < 2) Result.retry() else Result.success()
  }

  companion object {
    const val TAG = "scan"
    const val KEY_STATUS = "status"

    /** Bump when title/author rules change. */
    private const val NAMING_VERSION = 12

    /** One scan at a time: the one after it then finds little to do. */
    private val scanLock = Mutex()
    private const val KEY_SOURCE = "source"
    private const val KEY_FRESH = "fresh"
    /** A scan asked for once (not the automatic one every 4 hours). */
    private const val KEY_ONE_OFF = "oneOff"
    private const val NOTIFICATION = 1001

    /** Rescans everything every few hours, so new books on the phone or the shares show up. */
    /** The automatic full scan every 4 hours; [restart]: counted from now. */
    fun schedule(context: Context, restart: Boolean = false) {
      val req = PeriodicWorkRequestBuilder<LibraryScanWorker>(4, TimeUnit.HOURS)
        .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
        .addTag(TAG)
        .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("scan-periodic", if (restart) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** A full scan, unless one finished less than 3 hours ago (and the naming rules are the same). */
    fun startIfStale(context: Context) {
      val s = context.app.settings
      val age = System.currentTimeMillis() - s.scannedAt
      if (s.namingVersion >= NAMING_VERSION && age in 0 until TimeUnit.HOURS.toMillis(3)) return
      start(context)
    }

    /** [fresh]: every phone folder listed again, not only the changed ones (the refresh button). */
    fun start(context: Context, sourceUri: String? = null, fresh: Boolean = false) {
      val req = OneTimeWorkRequestBuilder<LibraryScanWorker>()
        .setInputData(workDataOf(KEY_SOURCE to sourceUri, KEY_FRESH to fresh, KEY_ONE_OFF to true))
        .addTag(TAG)
        .build()
      // A full scan already queued covers everything; a single folder queues behind it.
      if (sourceUri == null) WorkManager.getInstance(context).enqueueUniqueWork("scan-all", ExistingWorkPolicy.KEEP, req)
      else WorkManager.getInstance(context).enqueueUniqueWork("scan:$sourceUri", ExistingWorkPolicy.REPLACE, req)
    }
  }
}

/**
 * Reads the chapter lists in books' files (once per book, again when its files change). Books on
 * a computer that can't be reached are tried again later. Then Whisper may look for spoken chapters.
 */
class ChapterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    val dao = app.db.books()
    var done = 0
    while (true) {
      val book = dao.nextForChapters() ?: break
      done++
      setProgress(workDataOf(KEY_STATUS to applicationContext.getString(R.string.reading_chapters, done)))
      try {
        val n = app.importer.readChapters(book)
        if (n > 0) Trail.i("Chapters", "${book.title}: $n chapters")
      } catch (e: IOException) {
        if (book.isRemote) {
          Trail.w("Chapters", "${book.title}: ${e.message}")
          return Result.retry()
        }
        dao.setChaptersChecked(book.id)
      } catch (e: Exception) {
        Trail.w("Chapters", "Can't read chapters of ${book.title}", e)
        dao.setChaptersChecked(book.id)
      }
    }
    if (app.settings.whisperChapters) WhisperChapterWorker.start(applicationContext)
    return Result.success()
  }

  companion object {
    const val NAME = "chapters"
    const val KEY_STATUS = "status"

    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ChapterWorker>().build())
    }
  }
}
