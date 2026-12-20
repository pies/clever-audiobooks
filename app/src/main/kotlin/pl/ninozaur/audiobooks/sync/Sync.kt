package pl.ninozaur.audiobooks.sync

import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Listening

import pl.ninozaur.audiobooks.Trail
import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.app

/**
 * Keeps the listener's devices in step through their Google Drive: where each book is up to, stars,
 * hidden books, sound, series and language corrections, and listening statistics. Settings and
 * folders stay each device's own. See [SyncMerge] for how devices agree.
 *
 * Syncs when the app opens and closes, shortly after playback pauses, and every hour.
 */
object Sync {
  data class Status(val on: Boolean, val account: String?, val syncedAt: Long, val signInNeeded: Boolean, val problem: String?)

  private val _status = MutableStateFlow(Status(false, null, 0, false, null))
  val status: StateFlow<Status> = _status

  /** Books whose place another device moved; the player picks it up if the book is loaded. */
  val placeMoved = MutableSharedFlow<Long>(extraBufferCapacity = 32)

  private val lock = Mutex()

  private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

  private fun load(context: Context) = prefs(context).let { p ->
    Status(p.getBoolean("syncOn", false), p.getString("syncAccount", null), p.getLong("syncedAt", 0), p.getBoolean("syncSignIn", false), p.getString("syncProblem", null))
  }

  private fun save(context: Context, s: Status) {
    prefs(context).edit().putBoolean("syncOn", s.on).putString("syncAccount", s.account).putLong("syncedAt", s.syncedAt)
      .putBoolean("syncSignIn", s.signInNeeded).putString("syncProblem", s.problem).apply()
    _status.value = s
  }

  /** Sync as it is now, for a bug report (not the account). */
  fun describe(context: Context): JSONObject {
    val s = load(context)
    return JSONObject().put("on", s.on).put("account", if (s.account.isNullOrEmpty()) "" else "(set)")
      .put("syncedAt", s.syncedAt).put("signInNeeded", s.signInNeeded).put("problem", s.problem)
      .put("otherDevices", cacheDir(context).listFiles()?.size ?: 0)
  }

  /** At start: the saved status, and syncing scheduled if it's on. */
  fun init(context: Context) {
    _status.value = load(context)
    if (_status.value.on) { schedule(context); soon(context) }
  }

  /** Turned on with a token the listener just gave. */
  suspend fun turnOn(context: Context, token: String) {
    val email = runCatching { Drive(token).email() }.getOrNull()
    save(context, Status(true, email, 0, false, null))
    schedule(context)
    soon(context, 0)
  }

  /** Turned off: this device's file is removed from the Drive; the other devices keep theirs. */
  suspend fun turnOff(context: Context) {
    val s = _status.value
    save(context, Status(false, null, 0, false, null))
    WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
    WorkManager.getInstance(context).cancelUniqueWork(SOON)
    val state = State.load(context)
    runCatching { state.fileId?.let { id -> Drive.token(context, s.account)?.let { Drive(it).delete(id) } } }
    stateFile(context).delete()
    cacheDir(context).deleteRecursively()
  }

  // ---------- when ----------

  private const val PERIODIC = "sync-periodic"
  private const val SOON = "sync-soon"
  private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

  private fun schedule(context: Context) {
    val req = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS).setConstraints(online).build()
    // UPDATE, not KEEP: keeps the schedule, but a saved request names the worker's class, which
    // moved from .library to .sync (December 2026).
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
  }

  /** A sync shortly; asked again before it runs, it waits again (so a burst of pauses syncs once). */
  fun soon(context: Context, delaySeconds: Long = 20) {
    if (!_status.value.on) return
    val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).setInitialDelay(delaySeconds, TimeUnit.SECONDS).build()
    WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, req)
  }

  // ---------- what this device remembers ----------

  private fun stateFile(context: Context) = File(context.filesDir, "sync-state.json")
  private fun cacheDir(context: Context) = File(context.filesDir, "sync-cache")

  /** This device's name in the Drive, what it last wrote, and what it was given by the others. */
  private class State(
    val device: String, val fileId: String?, val books: Map<String, SyncMerge.Stamped>,
    val given: Map<SyncMerge.Day, Long>, val seen: Map<String, String>,
  ) {
    fun json() = JSONObject().put("device", device).putOpt("fileId", fileId)
      .put("books", JSONArray().apply { books.values.forEach { put(SyncMerge.stampedJson(it)) } })
      .put("given", SyncMerge.listeningJson(given))
      .put("seen", JSONObject(seen))
      .toString()

    companion object {
      fun load(context: Context): State {
        val o = runCatching { JSONObject(stateFile(context).readText()) }.getOrNull()
          ?: return State(UUID.randomUUID().toString(), null, emptyMap(), emptyMap(), emptyMap())
        val books = o.optJSONArray("books")?.let { a -> (0 until a.length()).map { SyncMerge.stampedFrom(a.getJSONObject(it)) } }.orEmpty()
        val seen = o.optJSONObject("seen")?.let { s -> s.keys().asSequence().associateWith { s.getString(it) } }.orEmpty()
        return State(o.getString("device"), o.optString("fileId").ifEmpty { null }, books.associateBy { it.id }, SyncMerge.listeningFrom(o.optJSONArray("given")), seen)
      }
    }
  }

  // ---------- a sync ----------

  suspend fun run(context: Context) = lock.withLock {
    val status = load(context)
    if (!status.on) return@withLock
    val token = runCatching { Drive.token(context, status.account) }.getOrElse { e ->
      save(context, status.copy(problem = e.message)); throw IOException(e)
    }
    if (token == null) { save(context, status.copy(signInNeeded = true)); return@withLock }
    try {
      syncWith(context, Drive(token))
      Trail.i("Sync", "Synced")
      save(context, load(context).copy(syncedAt = System.currentTimeMillis(), signInNeeded = false, problem = null))
    } catch (e: Drive.Unauthorized) {
      // The token ran out early: forgotten, and the next try gets a new one.
      Drive.forget(context, token)
      throw e
    } catch (e: IOException) {
      Trail.w("Sync", "Failed: ${e.message}")
      save(context, load(context).copy(problem = e.message))
      throw e
    }
  }

  private suspend fun syncWith(context: Context, drive: Drive) {
    val dao = context.app.db.books()
    val state = State.load(context)
    val now = System.currentTimeMillis()
    val myName = "device-${state.device}.json"

    // This device's books, stamped against what it last wrote; and the ones it only heard of.
    val local = (dao.books() + dao.hiddenBooks()).groupBy(SyncMerge::idOf).mapValues { it.value.first() }
    val mine = local.map { (id, b) -> SyncMerge.stamp(id, Backup.entryOf(b), state.books[id], now) } +
      state.books.values.filter { it.id !in local }

    // The other devices' files: read again only when changed.
    val files = drive.list()
    val cache = cacheDir(context).apply { mkdirs() }
    val others = files.filter { it.name.startsWith("device-") && it.name != myName }.mapNotNull { f ->
      val cached = File(cache, f.id + ".json")
      val json = if (state.seen[f.id] == f.modifiedTime && cached.exists()) cached.readText() else drive.read(f.id).also { cached.writeText(it) }
      SyncMerge.fileFrom(json)
    }
    // Files of devices that are gone.
    cache.listFiles()?.filter { c -> files.none { it.id + ".json" == c.name } }?.forEach { it.delete() }

    // Books: each part from the newest change, applied where this device has the book.
    val merged = SyncMerge.mergeAll(mine, others.map { it.books })
    val stampedMine = mine.associateBy { it.id }
    for (m in merged) {
      val book = local[m.id] ?: continue
      val fresh = dao.book(book.id) ?: continue
      val e = m.entry
      val was = stampedMine[m.id]?.entry ?: continue
      var b = fresh
      // Each part only if it hasn't changed here since this sync began (it may be playing here).
      if (listOf(fresh.trackIndex, fresh.positionMs, fresh.speed, fresh.lastPlayedAt, fresh.finished, fresh.finishedAt) ==
        listOf(was.trackIndex, was.positionMs, was.speed, was.lastPlayedAt, was.finished, was.finishedAt)) {
        b = b.copy(trackIndex = e.trackIndex, positionMs = e.positionMs, speed = e.speed, lastPlayedAt = e.lastPlayedAt, finished = e.finished, finishedAt = e.finishedAt)
      }
      if (fresh.starred == was.starred) b = b.copy(starred = e.starred)
      if (fresh.hidden == was.hidden) b = b.copy(hidden = e.hidden)
      if (fresh.audio == was.audio) b = b.copy(audio = e.audio)
      if (fresh.series == was.series && fresh.seriesIndex == was.seriesIndex) b = b.copy(series = e.series, seriesIndex = e.seriesIndex)
      if (fresh.language == was.language) b = b.copy(language = e.language)
      if (b != fresh) {
        if (b.trackIndex != fresh.trackIndex || b.positionMs != fresh.positionMs || b.finished != fresh.finished) {
          Trail.i("Sync", "Book ${b.id} \"${b.title}\": place from another device, file ${fresh.trackIndex + 1} ${fresh.positionMs / 1000} s → file ${b.trackIndex + 1} ${b.positionMs / 1000} s${if (b.finished != fresh.finished) ", finished: ${b.finished}" else ""}")
        }
        dao.upsertBook(b)
        if (b.trackIndex != fresh.trackIndex || b.positionMs != fresh.positionMs) placeMoved.tryEmit(b.id)
      }
    }

    // Listening: this device's own goes in its file; the others' are added to it here.
    val idOfBook = local.entries.associate { (id, b) -> b.id to id }
    val counted = mutableMapOf<SyncMerge.Day, Long>()
    dao.allListening().forEach { l -> idOfBook[l.bookId]?.let { id -> SyncMerge.Day(l.day, id).let { k -> counted[k] = (counted[k] ?: 0L) + l.ms } } }
    val own = SyncMerge.own(counted, state.given)
    val theirs = SyncMerge.addUp(others.map { it.listening }).filterKeys { it.id in local }
    for (k in theirs.keys + state.given.keys) {
      if (k.id !in local) continue
      val delta = (theirs[k] ?: 0L) - (state.given[k] ?: 0L)
      if (delta != 0L) dao.addListening(k.day, local.getValue(k.id).id, delta)
    }

    // This device's file: everything it knows, and its own listening.
    val file = SyncMerge.DeviceFile(state.device, "${Build.MANUFACTURER} ${Build.MODEL}", now, merged, own)
    val fileId = files.firstOrNull { it.name == myName }?.id ?: state.fileId?.takeIf { id -> files.any { it.id == id } }
    val written = drive.write(fileId, myName, SyncMerge.toJson(file))
    val seen = files.filter { it.id != written }.associate { it.id to it.modifiedTime }
    stateFile(context).writeText(State(state.device, written, merged.associateBy { it.id }, theirs, seen).json())
  }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = try {
    Sync.run(applicationContext)
    Result.success()
  } catch (e: IOException) {
    if (runAttemptCount < 3) Result.retry() else Result.failure()
  }
}
