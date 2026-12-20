package pl.ninozaur.audiobooks.sync

import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.metadata.authorKey
import pl.ninozaur.audiobooks.metadata.firstAuthor

import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.remote.Shares
import pl.ninozaur.audiobooks.ui.Store

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book

/**
 * The listener's own data, as one JSON file: where each book is up to, stars, finished and hidden
 * books, speed and sound, the series and numbers (which the listener may have corrected), listening
 * statistics, and the settings (shares without their passwords). For moving to another copy of the
 * app (a new phone, the Play Store edition) and for keeping devices in step.
 *
 * Books are matched by their file address, else by title and author. A book that isn't in the
 * library yet (its folder not scanned on this phone) is kept and applied after the next scan.
 */
object Backup {
  const val VERSION = 1

  /** Settings that describe this phone, not the listener: not carried over. */
  private val LOCAL_ONLY = setOf("namingVersion", "lastBookId", "libraryFolder", "libraryBrowsedAt", "newSince", "language", "welcomed", "syncOn", "syncAccount", "syncedAt", "syncSignIn", "syncProblem", "scannedAt", "libraryFixes")

  data class Entry(
    val key: String, val title: String, val author: String?,
    val trackIndex: Int, val positionMs: Long, val speed: Float, val lastPlayedAt: Long,
    val finished: Boolean, val finishedAt: Long, val starred: Boolean, val hidden: Boolean,
    val audio: String?, val series: String?, val seriesIndex: Float?, val language: String?,
  )

  fun entryOf(b: Book) = Entry(
    b.sourceKey, b.title, b.author, b.trackIndex, b.positionMs, b.speed, b.lastPlayedAt,
    b.finished, b.finishedAt, b.starred, b.hidden, b.audio, b.series, b.seriesIndex, b.language,
  )

  fun toJson(e: Entry): JSONObject = JSONObject()
    .put("key", e.key).put("title", e.title).putOpt("author", e.author)
    .put("track", e.trackIndex).put("position", e.positionMs).put("speed", e.speed.toDouble()).put("played", e.lastPlayedAt)
    .put("finished", e.finished).put("finishedAt", e.finishedAt).put("starred", e.starred).put("hidden", e.hidden)
    .putOpt("audio", e.audio).putOpt("series", e.series).putOpt("number", e.seriesIndex?.toDouble()).putOpt("language", e.language)

  fun entryFrom(o: JSONObject) = Entry(
    o.getString("key"), o.getString("title"), o.optString("author").ifEmpty { null },
    o.optInt("track"), o.optLong("position"), o.optDouble("speed", 1.0).toFloat(), o.optLong("played"),
    o.optBoolean("finished"), o.optLong("finishedAt"), o.optBoolean("starred"), o.optBoolean("hidden"),
    o.optString("audio").ifEmpty { null }, o.optString("series").ifEmpty { null },
    if (o.has("number")) o.getDouble("number").toFloat() else null, o.optString("language").ifEmpty { null },
  )

  /** The local book an entry is about: the same file address, else the same title and author. */
  fun match(e: Entry, books: List<Book>): Book? =
    books.firstOrNull { it.sourceKey == e.key }
      ?: books.firstOrNull { normalizeTitle(it.title) == normalizeTitle(e.title) && firstAuthor(it.author)?.let(::authorKey) == firstAuthor(e.author)?.let(::authorKey) }

  /**
   * A local book with an entry applied. Where it's up to (and its speed, and whether finished)
   * comes from whichever was played last; stars and hidden carry over; the entry's sound, series,
   * number and language win, as the listener may have chosen or corrected them.
   */
  fun merge(local: Book, e: Entry): Book {
    var b = local
    if (e.lastPlayedAt > local.lastPlayedAt) {
      b = b.copy(trackIndex = e.trackIndex, positionMs = e.positionMs, speed = e.speed, lastPlayedAt = e.lastPlayedAt, finished = e.finished, finishedAt = e.finishedAt)
    }
    return b.copy(
      starred = local.starred || e.starred,
      hidden = local.hidden || e.hidden,
      audio = e.audio ?: local.audio,
      series = e.series ?: local.series,
      seriesIndex = if (e.series != null) e.seriesIndex else local.seriesIndex,
      language = e.language ?: local.language,
    )
  }

  // ---------- the file ----------

  suspend fun export(context: Context): String {
    val app = context.app
    val books = app.db.books().books() + app.db.books().hiddenBooks()
    val keyOf = books.associate { it.id to it.sourceKey }
    val o = JSONObject().put("app", "Clever Audiobooks").put("version", VERSION).put("exportedAt", System.currentTimeMillis())
    o.put("books", JSONArray().apply { books.forEach { put(toJson(entryOf(it))) } })
    o.put("listening", JSONArray().apply {
      app.db.books().allListening().forEach { l -> keyOf[l.bookId]?.let { put(JSONObject().put("day", l.day).put("key", it).put("ms", l.ms)) } }
    })
    o.put("settings", settingsJson(context.getSharedPreferences("settings", Context.MODE_PRIVATE)))
    return o.toString(1)
  }

  data class Imported(val updated: Int, val waiting: Int)

  suspend fun import(context: Context, json: String): Imported {
    val o = JSONObject(json)
    require(o.optString("app") == "Clever Audiobooks") { "Not a Clever Audiobooks backup" }
    o.optJSONObject("settings")?.let { applySettings(context.getSharedPreferences("settings", Context.MODE_PRIVATE), it) }
    val (entries, listening) = entriesAndListening(o)
    val (updated, waiting) = apply(context, entries, listening)
    savePending(context, waiting.first, waiting.second)
    return Imported(updated, waiting.first.size)
  }

  /** Applies what an import couldn't place yet (books whose folders weren't scanned); after each scan. */
  suspend fun applyPending(context: Context) {
    val f = pendingFile(context)
    if (!f.exists()) return
    val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return
    val (entries, listening) = entriesAndListening(o)
    val (_, waiting) = apply(context, entries, listening)
    savePending(context, waiting.first, waiting.second)
  }

  private suspend fun apply(context: Context, entries: List<Entry>, listening: List<JSONObject>): Pair<Int, Pair<List<Entry>, List<JSONObject>>> {
    val dao = context.app.db.books()
    val books = dao.books() + dao.hiddenBooks()
    val waiting = mutableListOf<Entry>()
    val idOf = mutableMapOf<String, Long>()
    var updated = 0
    for (e in entries) {
      val local = match(e, books)
      if (local == null) { waiting += e; continue }
      idOf[e.key] = local.id
      val merged = merge(local, e)
      if (merged != local) { dao.upsertBook(merged); updated++ }
    }
    val waitingListening = mutableListOf<JSONObject>()
    for (l in listening) {
      val id = idOf[l.getString("key")] ?: books.firstOrNull { it.sourceKey == l.getString("key") }?.id
      if (id == null) { waitingListening += l; continue }
      dao.keepLongerListening(l.getLong("day"), id, l.getLong("ms"))
    }
    return updated to (waiting to waitingListening)
  }

  private fun entriesAndListening(o: JSONObject): Pair<List<Entry>, List<JSONObject>> {
    val entries = o.optJSONArray("books")?.let { a -> (0 until a.length()).map { entryFrom(a.getJSONObject(it)) } }.orEmpty()
    val listening = o.optJSONArray("listening")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
    return entries to listening
  }

  private fun pendingFile(context: Context) = File(context.filesDir, "import-pending.json")

  private fun savePending(context: Context, entries: List<Entry>, listening: List<JSONObject>) {
    val f = pendingFile(context)
    if (entries.isEmpty() && listening.isEmpty()) { f.delete(); return }
    f.writeText(JSONObject().put("books", JSONArray().apply { entries.forEach { put(toJson(it)) } })
      .put("listening", JSONArray().apply { listening.forEach { put(it) } }).toString())
  }

  // ---------- settings ----------

  private fun settingsJson(prefs: SharedPreferences): JSONObject {
    val o = JSONObject()
    for ((k, v) in prefs.all) {
      if (k in LOCAL_ONLY || v == null) continue
      when {
        // Shares: their addresses and users, never their passwords.
        k == "servers" && v is String -> o.put(k, JSONObject().put("t", "s").put("v", JSONArray(v).also { a ->
          for (i in 0 until a.length()) a.getJSONObject(i).put("pass", "")
        }.toString()))
        v is Boolean -> o.put(k, JSONObject().put("t", "b").put("v", v))
        v is Int -> o.put(k, JSONObject().put("t", "i").put("v", v))
        v is Long -> o.put(k, JSONObject().put("t", "l").put("v", v))
        v is Float -> o.put(k, JSONObject().put("t", "f").put("v", v.toDouble()))
        v is String -> o.put(k, JSONObject().put("t", "s").put("v", v))
        v is Set<*> -> o.put(k, JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() })))
      }
    }
    return o
  }

  private fun applySettings(prefs: SharedPreferences, o: JSONObject) {
    val e = prefs.edit()
    for (k in o.keys()) {
      if (k in LOCAL_ONLY) continue
      val x = o.getJSONObject(k)
      when (x.getString("t")) {
        "b" -> e.putBoolean(k, x.getBoolean("v"))
        "i" -> e.putInt(k, x.getInt("v"))
        "l" -> e.putLong(k, x.getLong("v"))
        "f" -> e.putFloat(k, x.getDouble("v").toFloat())
        "set" -> e.putStringSet(k, x.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
        "s" -> e.putString(k, if (k == "servers") keepPasswords(prefs.getString(k, "[]")!!, x.getString("v")) else x.getString("v"))
      }
    }
    e.apply()
  }

  /** Imported shares keep the passwords this phone already has for them. */
  private fun keepPasswords(mine: String, theirs: String): String {
    val known = JSONArray(mine).let { a -> (0 until a.length()).associate { a.getJSONObject(it).let { s -> s.getString("url") to s.optString("pass") } } }
    return JSONArray(theirs).also { a ->
      for (i in 0 until a.length()) a.getJSONObject(i).let { s -> known[s.getString("url")]?.let { p -> s.put("pass", p) } }
    }.toString()
  }
}
