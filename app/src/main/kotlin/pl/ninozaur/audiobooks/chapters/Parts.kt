package pl.ninozaur.audiobooks.chapters

import pl.ninozaur.audiobooks.audio.Pause
import pl.ninozaur.audiobooks.audio.PauseMaps
import pl.ninozaur.audiobooks.audio.Whisper
import pl.ninozaur.audiobooks.audio.findPausesIn

import pl.ninozaur.audiobooks.remote.streamUrl

import android.content.Context
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Chapter

/**
 * Where parts start in a long file that has no chapters: about every 20–30 minutes, each after
 * the longest pause in that stretch (2 s and up is usually a scene change). Without any pause
 * there, at 25 minutes. The last 35 minutes or less stay one part; up to 50, two halves.
 */
fun partStarts(pauses: List<Pause>, durationMs: Long): List<Long> {
  val min = 60_000L
  val starts = mutableListOf<Long>()
  var from = 0L
  while (durationMs - from > 35 * min) {
    // The last 50 minutes or less: two halves, so the last part isn't a short one.
    val mid = from + (durationMs - from) / 2
    val window = if (durationMs - from <= 50 * min) mid - 5 * min..mid + 5 * min else from + 20 * min..from + 30 * min
    val at = pauses.filter { it.endMs in window }.maxByOrNull { it.lengthMs }?.endMs?.minus(300)
      ?: (window.first + window.last) / 2
    starts += at
    from = at
  }
  return starts
}

/**
 * A book without chapters (none in its files, none announced) gets its long files cut into parts
 * of 20–30 minutes, so the chapter list can still move through it: "Part 1", "Part 2"… Short
 * files stay one part each. Chapters found later (Whisper listening again) replace them.
 */
suspend fun addParts(context: Context, book: Book): Int {
  val dao = context.app.db.books()
  if (hasChapters(dao.chapters(book.id))) return 0
  val tracks = dao.tracks(book.id)
  val starts = tracks.map { t ->
    if (t.durationMs < WhisperChapterWorker.MIN_TRACK_MS) emptyList()
    else {
      val src = streamUrl(t.playUri)
      val headers = context.app.settings.authFor(src)?.let { mapOf("Authorization" to it) }
      val pauses = PauseMaps.cached(context, t.uri)
        ?: findPausesIn(context, src, headers, t.durationMs, PauseMaps.SENTENCE_MS).also { PauseMaps.save(context, t.uri, it) }
      partStarts(pauses, t.durationMs)
    }
  }
  if (starts.all { it.isEmpty() }) return 0
  var n = 0
  val chapters = tracks.zip(starts).flatMap { (t, inFile) ->
    if (t.durationMs < WhisperChapterWorker.MIN_TRACK_MS) listOf(t.idx to (0L to t.title))
    else (listOf(0L) + inFile).map { t.idx to (it to context.getString(R.string.part_n, ++n)) }
  }.mapIndexed { i, (track, at) -> Chapter(book.id, i, track, at.first, at.second, "parts") }
  if (hasChapters(dao.chapters(book.id))) return 0  // found meanwhile
  dao.replaceChapters(book.id, chapters)
  Trail.i("Parts", "${book.title}: ${chapters.size} parts of 20–30 minutes")
  return chapters.size
}

/** Chapters of its own (from its files, or announced); scenes from an earlier test build don't count. */
private fun hasChapters(chapters: List<Chapter>) = chapters.any { it.source != "scenes" }
