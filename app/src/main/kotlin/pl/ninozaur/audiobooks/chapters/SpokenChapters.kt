package pl.ninozaur.audiobooks.chapters

import pl.ninozaur.audiobooks.audio.LanguageWorker
import pl.ninozaur.audiobooks.audio.Pause
import pl.ninozaur.audiobooks.audio.PauseMaps
import pl.ninozaur.audiobooks.audio.SpokenLanguage
import pl.ninozaur.audiobooks.audio.Whisper
import pl.ninozaur.audiobooks.audio.findPausesIn

import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Chapter
import pl.ninozaur.audiobooks.data.Listening
import pl.ninozaur.audiobooks.remote.streamUrl

import pl.ninozaur.audiobooks.Trail
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.IOException
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Track

/**
 * Where to listen for a chapter announcement in a file: after its longest pauses only (chapter
 * breaks are the longest), at least 2 s long, not in the first seconds, 15 s apart, and at most
 * about ten per hour of audio. Listening after every short pause made a long book take hours.
 *
 * Once a book has shown how long its chapter breaks are ([learned]: the pauses before
 * announcements heard so far, two or more), only pauses of about that length are listened to,
 * nearest first, plus the two longest above it (a part break is often longer).
 */
fun chapterCandidates(pauses: List<Pause>, durationMs: Long, learned: List<Long> = emptyList()): List<Pause> {
  val most = maxOf(3, (durationMs / 360_000L).toInt())
  val usable = pauses.filter { it.lengthMs >= 2_000 && it.endMs > 5_000 }
  val ranked = if (learned.size >= 2) {
    val lo = learned.min() * 7 / 10
    val hi = learned.max() * 14 / 10
    val typical = learned.sorted()[learned.size / 2]
    usable.filter { it.lengthMs in lo..hi }.sortedBy { kotlin.math.abs(it.lengthMs - typical) } +
      usable.filter { it.lengthMs > hi }.sortedByDescending { it.lengthMs }.take(2)
  } else usable.sortedByDescending { it.lengthMs }
  val chosen = mutableListOf<Pause>()
  for (p in ranked) {
    if (chosen.size >= most) break
    if (chosen.none { kotlin.math.abs(it.endMs - p.endMs) < 15_000 }) chosen += p
  }
  return chosen.sortedBy { it.endMs }
}

/**
 * Listens for spoken chapter announcements in long books without chapters, while charging:
 * after each long pause, 6 seconds go to Whisper; "Chapter 12" and the like become chapters.
 */
class WhisperChapterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  private val app = context.app
  private val dao = app.db.books()
  private val spoken = SpokenLanguage(context)
  private var handle = 0L

  override suspend fun doWork(): Result {
    // One book the user asked for (from its menu), or the next book that hasn't been listened to.
    val only = inputData.getLong(KEY_BOOK, -1).takeIf { it >= 0 }
    if (only == null && !app.settings.whisperChapters) return Result.success()
    try {
      if (only != null) {
        dao.book(only)?.let { listen(it) }
        start(applicationContext)  // the background search carries on afterwards
      } else {
        while (true) listen(dao.nextForWhisper(MIN_TRACK_MS) ?: break)
        // Books searched before parts existed get theirs.
        for (b in dao.searchedWithoutChapters(MIN_TRACK_MS)) {
          runCatching { addParts(applicationContext, b) }.onFailure { Trail.w("Parts", "${b.title}: ${it.message}") }
        }
      }
    } catch (e: IOException) {
      return Result.retry()
    } finally {
      if (handle != 0L) Whisper.free(handle)
    }
    return Result.success()
  }

  private suspend fun hear(src: String, headers: Map<String, String>?, atMs: Long, lang: String): Announcement? {
    if (handle == 0L) handle = Whisper.load(spoken.model().path).takeIf { it != 0L } ?: throw IOException("Whisper didn't load")
    val pcm = spoken.decode(src, (atMs - 300) * 1000, headers, seconds = 6) ?: return null
    return Whisper.transcribe(handle, pcm, lang, 4)?.let { String(it, Charsets.UTF_8) }?.let(::parseAnnouncement)
  }

  private suspend fun status(text: String) = setProgress(workDataOf(LanguageWorker.KEY_STATUS to text))

  /** Listens for a book's chapter announcements, saving how far it got as it goes. */
  private suspend fun listen(book: Book) {
    val lang = book.language?.takeIf { it == "pl" || it == "en" } ?: "auto"
    val tracks = dao.tracks(book.id)
    // Saved after each file and each pause, so an interruption (unplugging, an update) carries on.
    val progress = WhisperProgress.load(applicationContext, book.id)
    for (t in tracks.filter { it.idx >= progress.next }) {
      val part = if (tracks.size > 1) applicationContext.getString(R.string.part_n_of, t.idx + 1, tracks.size) else ""
      status(applicationContext.getString(R.string.listening_chapters, book.title + part))
      if (t.durationMs >= 20 * 60_000L) {
        val src = streamUrl(t.playUri)
        val headers = app.settings.authFor(src)?.let { mapOf("Authorization" to it) }
        // The pauses are found once (down to the short ones between sentences, kept for playback)
        // and the ones to listen after saved; then each one is saved as it's done.
        val candidates = progress.candidates ?: run {
          val pauses = findPausesIn(applicationContext, src, headers, t.durationMs, PauseMaps.SENTENCE_MS)
          PauseMaps.save(applicationContext, t.uri, pauses)
          chapterCandidates(pauses, t.durationMs, progress.learned).also {
            progress.candidates = it
            progress.save(applicationContext, book.id)
          }
        }
        while (progress.checked < candidates.size) {
          val pause = candidates[progress.checked]
          hear(src, headers, pause.endMs, lang)?.let {
            progress.found[t.idx] = progress.found[t.idx].orEmpty() + FileChapter(pause.endMs, it.title)
            progress.learned += pause.lengthMs  // what a chapter break sounds like in this book
          }
          progress.checked++
          progress.save(applicationContext, book.id)
        }
        progress.heardMs += t.durationMs
      }
      progress.found.putIfAbsent(t.idx, emptyList())
      progress.next = t.idx + 1
      progress.candidates = null
      progress.checked = 0
      progress.save(applicationContext, book.id)
      // Nothing announced in the first hour and a half: this book doesn't say its chapters.
      if (progress.found.values.all { it.isEmpty() } && progress.heardMs >= 90 * 60_000L) {
        Trail.i("WhisperChapters", "${book.title}: no spoken chapters in the first 90 minutes; stopping")
        break
      }
    }
    fillGaps(book, tracks, progress, lang)
    // Tidied: "Rozdział trzeci. Bob." → "Rozdział 3. Bob" (and titles saved by earlier versions too).
    val perTrack = tracks.map { t -> progress.found[t.idx].orEmpty().sortedBy { it.startMs }.map { it.copy(title = parseAnnouncement(it.title)?.title ?: it.title) } }
    val chapters = bookChapters(perTrack.map { list -> if (list.isEmpty()) list else listOf(FileChapter(0, "Beginning")) + list })
      .filter { it.third.isNotEmpty() || it.second == 0L }
      .mapIndexed { i, (track, start, title) -> Chapter(book.id, i, track, start, title.ifBlank { "Chapter ${i + 1}" }, "whisper") }
    val announced = chapters.count { it.startMs > 0 } >= 2
    if (announced) dao.replaceChapters(book.id, chapters)
    Trail.i("WhisperChapters", "${book.title}: ${if (announced) chapters.size else 0} chapters")
    dao.setWhisperChecked(book.id)
    WhisperProgress.clear(applicationContext, book.id)
    // None announced: parts of 20–30 minutes instead.
    if (!announced) addParts(applicationContext, book)
  }

  /**
   * Chapters 1, 2, 4, 5 found: 3 was missed. Between its neighbours, shorter pauses (1.2 s and up)
   * are listened to as well, those nearest the book's chapter-break length first, about four per
   * missing chapter. Gaps of up to five chapters; numbering that jumps further is likely misheard.
   */
  private suspend fun fillGaps(book: Book, tracks: List<Track>, progress: WhisperProgress, lang: String) {
    if (progress.gapsDone) return
    data class Found(val track: Int, val ms: Long, val a: Announcement)
    val numbered = tracks.flatMap { t ->
      progress.found[t.idx].orEmpty().mapNotNull { f -> parseAnnouncement(f.title)?.takeIf { it.number != null }?.let { Found(t.idx, f.startMs, it) } }
    }.sortedWith(compareBy({ it.track }, { it.ms }))
    val typical = progress.learned.sorted().getOrNull(progress.learned.size / 2)
    for ((x, y) in numbered.zipWithNext()) {
      if (x.a.word != y.a.word) continue
      val missing = ((x.a.number!! + 1) until y.a.number!!).toMutableSet()
      if (missing.isEmpty() || missing.size > 5) continue
      status(applicationContext.getString(R.string.looking_for_missing, book.title, x.a.word.lowercase(), missing.joinToString()))
      var budget = missing.size * 4
      for (t in tracks.filter { it.idx in x.track..y.track && it.durationMs >= 20 * 60_000L }) {
        if (missing.isEmpty() || budget <= 0) break
        val from = if (t.idx == x.track) x.ms + 15_000 else 0
        val to = if (t.idx == y.track) y.ms - 15_000 else t.durationMs
        val src = streamUrl(t.playUri)
        val headers = app.settings.authFor(src)?.let { mapOf("Authorization" to it) }
        val pauses = PauseMaps.cached(applicationContext, t.uri)
          ?: findPausesIn(applicationContext, src, headers, t.durationMs, PauseMaps.SENTENCE_MS).also { PauseMaps.save(applicationContext, t.uri, it) }
        val near = pauses.filter { it.endMs in from..to && it.lengthMs >= 1_200 }
          .sortedBy { p -> typical?.let { kotlin.math.abs(p.lengthMs - it) } ?: -p.lengthMs }
        for (p in near) {
          if (missing.isEmpty() || budget-- <= 0) break
          val a = hear(src, headers, p.endMs, lang) ?: continue
          if (a.word == x.a.word && a.number in missing) {
            progress.found[t.idx] = progress.found[t.idx].orEmpty() + FileChapter(p.endMs, a.title)
            missing -= a.number!!
            Trail.i("WhisperChapters", "${book.title}: found the missing ${a.title}")
          }
        }
      }
    }
    progress.gapsDone = true
    progress.save(applicationContext, book.id)
  }

  companion object {
    /** Books with a file this long or longer and no chapters are listened to. */
    const val MIN_TRACK_MS = 20 * 60_000L
    const val NAME = "whisper-chapters"
    const val TAG = "whisper-chapters"
    const val KEY_BOOK = "book"

    /**
     * The background search. Finding pauses costs about a second per hour of audio now, so it no
     * longer waits for the charger: only for WiFi (files on a share) and a battery that isn't low.
     */
    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        NAME, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<WhisperChapterWorker>()
          .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiredNetworkType(NetworkType.UNMETERED).build())
          .addTag(TAG)
          .build(),
      )
    }

    /** One book, now (the user asked). The background search pauses meanwhile and carries on after. */
    fun startFor(context: Context, bookId: Long) {
      val wm = WorkManager.getInstance(context)
      wm.cancelUniqueWork(NAME)
      wm.enqueueUniqueWork(
        "$NAME-book", ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<WhisperChapterWorker>().setInputData(workDataOf(KEY_BOOK to bookId)).addTag(TAG).build(),
      )
    }
  }
}

/**
 * How far listening for a book's chapters got: the file being listened to ([next]), the pauses in
 * it to listen after ([candidates], once found) and how many of them are done ([checked]), what
 * each file announced, how much was heard, and how long its chapter breaks are ([learned]).
 */
class WhisperProgress(
  var next: Int = 0,
  var heardMs: Long = 0,
  val found: MutableMap<Int, List<FileChapter>> = mutableMapOf(),
  var candidates: List<Pause>? = null,
  var checked: Int = 0,
  /** Lengths of the pauses before announcements heard so far. */
  val learned: MutableList<Long> = mutableListOf(),
  /** Missing chapter numbers have been looked for. */
  var gapsDone: Boolean = false,
) {
  fun save(context: Context, bookId: Long) {
    val f = org.json.JSONObject()
    found.forEach { (track, list) ->
      f.put(track.toString(), org.json.JSONArray().apply { list.forEach { put(org.json.JSONArray().put(it.startMs).put(it.title)) } })
    }
    val o = org.json.JSONObject().put("next", next).put("heard", heardMs).put("found", f).put("checked", checked)
      .put("learned", org.json.JSONArray().apply { learned.forEach { put(it) } }).put("gapsDone", gapsDone)
    candidates?.let { c -> o.put("pauses", org.json.JSONArray().apply { c.forEach { put(org.json.JSONArray().put(it.endMs).put(it.lengthMs)) } }) }
    prefs(context).edit().putString(bookId.toString(), o.toString()).apply()
  }

  companion object {
    private fun prefs(context: Context) = context.getSharedPreferences("whisper-chapters", Context.MODE_PRIVATE)

    fun load(context: Context, bookId: Long): WhisperProgress {
      val json = prefs(context).getString(bookId.toString(), null) ?: return WhisperProgress()
      return runCatching {
        val o = org.json.JSONObject(json)
        val f = o.getJSONObject("found")
        WhisperProgress(
          o.getInt("next"), o.getLong("heard"),
          f.keys().asSequence().associate { k ->
            val a = f.getJSONArray(k)
            k.toInt() to (0 until a.length()).map { a.getJSONArray(it).let { c -> FileChapter(c.getLong(0), c.getString(1)) } }
          }.toMutableMap(),
          o.optJSONArray("pauses")?.let { a -> (0 until a.length()).map { a.getJSONArray(it).let { p -> Pause(p.getLong(0), p.getLong(1)) } } }
            // Saved by an earlier version: positions only.
            ?: o.optJSONArray("candidates")?.let { a -> (0 until a.length()).map { Pause(a.getLong(it), 2_000) } },
          o.optInt("checked", 0),
          o.optJSONArray("learned")?.let { a -> MutableList(a.length()) { a.getLong(it) } } ?: mutableListOf(),
          o.optBoolean("gapsDone", false),
        )
      }.getOrDefault(WhisperProgress())
    }

    fun clear(context: Context, bookId: Long) = prefs(context).edit().remove(bookId.toString()).apply()
  }
}
