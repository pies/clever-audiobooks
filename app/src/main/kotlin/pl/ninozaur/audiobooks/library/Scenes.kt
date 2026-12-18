package pl.ninozaur.audiobooks.library

import android.content.Context
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Chapter

/**
 * Where scenes start in a long file that has no chapters: after its longest pauses, 2 s and up.
 * Most books have no more than one such break every few minutes, and those breaks are scene
 * changes ("Łups!" has 94 in 12 hours). At most one per 10 minutes on average is kept (the
 * longest ones), each at least 3 minutes after the one before.
 */
fun sceneStarts(pauses: List<Pause>, durationMs: Long): List<Long> {
  val most = (durationMs / 600_000L).toInt()
  val chosen = mutableListOf<Pause>()
  for (p in pauses.filter { it.lengthMs >= 2_000 && it.endMs >= 180_000 && it.endMs <= durationMs - 180_000 }.sortedByDescending { it.lengthMs }) {
    if (chosen.size >= most) break
    if (chosen.none { kotlin.math.abs(it.endMs - p.endMs) < 180_000 }) chosen += p
  }
  // Start just before the speech does, as chapters from a file's list would.
  return chosen.map { (it.endMs - 300).coerceAtLeast(0) }.sorted()
}

/**
 * A book without chapters (none in its files, none announced) gets scenes in its long files, so
 * the chapter list can still move through it: "Scene 1", "Scene 2"… Short files stay one part
 * each. Chapters found later (Whisper listening again) replace them.
 */
suspend fun addScenes(context: Context, book: Book): Int {
  val dao = context.app.db.books()
  if (dao.chapters(book.id).isNotEmpty()) return 0
  val tracks = dao.tracks(book.id)
  val starts = tracks.map { t ->
    if (t.durationMs < WhisperChapterWorker.MIN_TRACK_MS) emptyList()
    else {
      val src = pl.ninozaur.audiobooks.remote.streamUrl(t.playUri)
      val headers = context.app.settings.authFor(src)?.let { mapOf("Authorization" to it) }
      val pauses = PauseMaps.cached(context, t.uri)
        ?: findPausesIn(context, src, headers, t.durationMs, PauseMaps.SENTENCE_MS).also { PauseMaps.save(context, t.uri, it) }
      sceneStarts(pauses, t.durationMs)
    }
  }
  if (starts.sumOf { it.size } < 2) return 0
  var n = 0
  val chapters = tracks.zip(starts).flatMap { (t, inFile) ->
    if (t.durationMs < WhisperChapterWorker.MIN_TRACK_MS) listOf(t.idx to (0L to t.title))
    else (listOf(0L) + inFile).map { t.idx to (it to context.getString(R.string.scene_n, ++n)) }
  }.mapIndexed { i, (track, at) -> Chapter(book.id, i, track, at.first, at.second, "scenes") }
  if (dao.chapters(book.id).isNotEmpty()) return 0  // found meanwhile
  dao.replaceChapters(book.id, chapters)
  Trail.i("Scenes", "${book.title}: ${chapters.size} scenes from its pauses")
  return chapters.size
}
