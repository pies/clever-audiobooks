package pl.ninozaur.audiobooks.sync

import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.metadata.authorKey
import pl.ninozaur.audiobooks.metadata.firstAuthor

import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Listening

import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.data.Book

/**
 * How devices agree, without a server: each device keeps its own file in the listener's Drive and
 * never writes another's, so nothing is lost to two devices writing at once.
 *
 * A device's file holds every book it knows of (its own and the ones it heard of), each part of a
 * book's state with a stamp: when it was last changed. Reading all the files, each part goes to
 * the newest stamp. Where a book is up to is stamped with when it was played, so the device that
 * played last wins even if it syncs later; stars, hiding, sound, series and language with when this
 * device first saw the change. Equal stamps (never changed since syncing began) go to the value
 * that's set (starred, hidden, a series), then to the same pick on every device.
 *
 * Listening statistics are each device's own, and add up: a device's file holds only what it
 * listened to, and the others' are added to its own.
 */
object SyncMerge {
  const val VERSION = 1

  /** The parts of a book's state, each stamped on its own. */
  val PARTS = listOf("place", "starred", "hidden", "audio", "series", "language")

  /** The same book on every device: its title and author, whatever the files are called. */
  fun idOf(title: String, author: String?) =
    normalizeTitle(title) + "|" + (firstAuthor(author)?.let(::authorKey) ?: "")

  fun idOf(b: Book) = idOf(b.title, b.author)

  data class Stamped(val id: String, val entry: Backup.Entry, val stamps: Map<String, Long>)

  private fun value(e: Backup.Entry, part: String): Any? = when (part) {
    "place" -> listOf(e.trackIndex, e.positionMs, e.speed, e.lastPlayedAt, e.finished, e.finishedAt)
    "starred" -> e.starred
    "hidden" -> e.hidden
    "audio" -> e.audio
    "series" -> e.series to e.seriesIndex
    "language" -> e.language
    else -> error(part)
  }

  /** Whether a part is set (for equal stamps: a star beats no star). */
  private fun isSet(e: Backup.Entry, part: String) = when (part) {
    "starred" -> e.starred
    "hidden" -> e.hidden
    "audio" -> e.audio != null
    "series" -> e.series != null
    "language" -> e.language != null
    else -> false
  }

  private fun take(e: Backup.Entry, part: String, from: Backup.Entry): Backup.Entry = when (part) {
    "place" -> e.copy(trackIndex = from.trackIndex, positionMs = from.positionMs, speed = from.speed, lastPlayedAt = from.lastPlayedAt, finished = from.finished, finishedAt = from.finishedAt)
    "starred" -> e.copy(starred = from.starred)
    "hidden" -> e.copy(hidden = from.hidden)
    "audio" -> e.copy(audio = from.audio)
    "series" -> e.copy(series = from.series, seriesIndex = from.seriesIndex)
    "language" -> e.copy(language = from.language)
    else -> error(part)
  }

  /**
   * A book as this device has it now, stamped: parts unchanged since the last sync ([before]) keep
   * their stamps, changed parts are stamped [now], and where it's up to with when it was played.
   * On the first sync nothing but the playing has a known time (stamp 0).
   */
  fun stamp(id: String, e: Backup.Entry, before: Stamped?, now: Long): Stamped {
    val stamps = PARTS.associateWith { part ->
      when {
        before != null && value(before.entry, part) == value(e, part) -> before.stamps[part] ?: 0L
        part == "place" -> when {
          before == null -> e.lastPlayedAt
          e.lastPlayedAt > before.entry.lastPlayedAt -> e.lastPlayedAt
          else -> now  // marked finished, or started again: not played, but changed
        }
        before == null -> 0L
        else -> now
      }
    }
    return Stamped(id, e, stamps)
  }

  /** One book from several devices: each part from the newest stamp. The first is this device's. */
  fun merge(all: List<Stamped>): Stamped {
    var entry = all.first().entry
    val stamps = mutableMapOf<String, Long>()
    for (part in PARTS) {
      val best = all.maxWith(compareBy<Stamped>({ it.stamps[part] ?: 0L }, { isSet(it.entry, part) }, { value(it.entry, part).toString() }))
      entry = take(entry, part, best.entry)
      stamps[part] = best.stamps[part] ?: 0L
    }
    return Stamped(all.first().id, entry, stamps)
  }

  /** Every book any device knows of, merged; this device's first, so its file names are kept. */
  fun mergeAll(mine: List<Stamped>, others: List<List<Stamped>>): List<Stamped> =
    (mine + others.flatten()).groupBy { it.id }.values.map(::merge)

  /** Listening by day and book. */
  data class Day(val day: Long, val id: String)

  /** The other devices' listening, added up. */
  fun addUp(others: List<Map<Day, Long>>): Map<Day, Long> {
    val sum = mutableMapOf<Day, Long>()
    others.forEach { m -> m.forEach { (k, ms) -> sum[k] = (sum[k] ?: 0L) + ms } }
    return sum
  }

  /** This device's own listening: what it counts, less what it was given by the others. */
  fun own(counted: Map<Day, Long>, given: Map<Day, Long>): Map<Day, Long> =
    counted.mapValues { (k, ms) -> (ms - (given[k] ?: 0L)).coerceAtLeast(0L) }.filterValues { it > 0 }

  // ---------- the files ----------

  data class DeviceFile(val device: String, val name: String, val updatedAt: Long, val books: List<Stamped>, val listening: Map<Day, Long>)

  fun stampedJson(s: Stamped): JSONObject = Backup.toJson(s.entry).put("id", s.id).put("stamps", JSONObject(s.stamps))

  fun stampedFrom(o: JSONObject): Stamped {
    val st = o.optJSONObject("stamps")
    return Stamped(o.getString("id"), Backup.entryFrom(o), PARTS.associateWith { st?.optLong(it) ?: 0L })
  }

  fun listeningJson(m: Map<Day, Long>) = JSONArray().apply { m.forEach { (k, ms) -> put(JSONObject().put("day", k.day).put("id", k.id).put("ms", ms)) } }

  fun listeningFrom(a: JSONArray?): Map<Day, Long> =
    (0 until (a?.length() ?: 0)).associate { a!!.getJSONObject(it).let { o -> Day(o.getLong("day"), o.getString("id")) to o.getLong("ms") } }

  fun toJson(f: DeviceFile): String = JSONObject()
    .put("app", "Clever Audiobooks").put("sync", VERSION)
    .put("device", f.device).put("name", f.name).put("updatedAt", f.updatedAt)
    .put("books", JSONArray().apply { f.books.forEach { put(stampedJson(it)) } })
    .put("listening", listeningJson(f.listening))
    .toString()

  /** A device's file; null for anything else, or one from a newer app that this one can't read. */
  fun fileFrom(json: String): DeviceFile? = runCatching {
    val o = JSONObject(json)
    if (o.optString("app") != "Clever Audiobooks" || o.optInt("sync") > VERSION) return null
    val books = o.optJSONArray("books")?.let { a -> (0 until a.length()).map { stampedFrom(a.getJSONObject(it)) } }.orEmpty()
    DeviceFile(o.getString("device"), o.optString("name"), o.optLong("updatedAt"), books, listeningFrom(o.optJSONArray("listening")))
  }.getOrNull()
}
