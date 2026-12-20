package pl.ninozaur.audiobooks.data

import pl.ninozaur.audiobooks.library.Whisper
import pl.ninozaur.audiobooks.library.isCustomCover
import pl.ninozaur.audiobooks.ui.markFinished
import pl.ninozaur.audiobooks.ui.markNotStarted

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {
  @Query(
    "SELECT b.*, b.positionMs + (SELECT COALESCE(SUM(t.durationMs), 0) FROM tracks t " +
      "WHERE t.bookId = b.id AND t.idx < b.trackIndex) AS playedMs " +
      "FROM books b WHERE b.hiddenBy IS NULL AND b.hidden = 0 ORDER BY b.lastPlayedAt DESC, b.title COLLATE NOCASE"
  )
  fun observeLibrary(): Flow<List<BookProgress>>

  @Query(
    "SELECT b.*, b.positionMs + (SELECT COALESCE(SUM(t.durationMs), 0) FROM tracks t " +
      "WHERE t.bookId = b.id AND t.idx < b.trackIndex) AS playedMs " +
      "FROM books b WHERE b.hiddenBy IS NULL AND b.hidden = 0 ORDER BY b.lastPlayedAt DESC, b.title COLLATE NOCASE"
  )
  suspend fun library(): List<BookProgress>

  @Query("SELECT * FROM books WHERE hiddenBy IS NULL AND hidden = 0 ORDER BY title COLLATE NOCASE")
  suspend fun books(): List<Book>

  @Query("SELECT * FROM books")
  suspend fun allCopies(): List<Book>

  /** A file's length, learned by the player, where the scan couldn't read one. */
  @Query("UPDATE tracks SET durationMs = :ms WHERE bookId = :bookId AND idx = :idx AND durationMs <= 0")
  suspend fun setUnknownDuration(bookId: Long, idx: Int, ms: Long): Int

  @Query("UPDATE books SET durationMs = (SELECT SUM(durationMs) FROM tracks WHERE bookId = :id) WHERE id = :id")
  suspend fun sumDuration(id: Long)

  /** Copies hidden behind the one shown ([Book.hiddenBy]), e.g. the share's copy of a phone book. */
  @Query("SELECT * FROM books WHERE hiddenBy IS NOT NULL")
  fun observeHidden(): Flow<List<Book>>

  @Query("UPDATE books SET hiddenBy = :hiddenBy WHERE id = :id")
  suspend fun setHiddenBy(id: Long, hiddenBy: Long?)

  @Query("SELECT * FROM books WHERE lastPlayedAt > 0 AND hiddenBy IS NULL AND hidden = 0 ORDER BY lastPlayedAt DESC LIMIT :limit")
  suspend fun recent(limit: Int): List<Book>

  @Query("SELECT * FROM books WHERE id = :id")
  suspend fun book(id: Long): Book?

  /** Books every file of which is on the phone, so they play without the network. */
  @Query("SELECT bookId FROM tracks GROUP BY bookId HAVING SUM(localUri IS NULL) = 0")
  fun observeFullyLocal(): Flow<List<Long>>

  @Query("SELECT bookId FROM tracks GROUP BY bookId HAVING SUM(localUri IS NULL) = 0")
  suspend fun fullyLocal(): List<Long>

  @Query("SELECT * FROM books WHERE id = :id")
  fun observeBook(id: Long): Flow<Book?>

  @Query("SELECT * FROM books WHERE sourceKey = :key")
  suspend fun bookBySource(key: String): Book?

  /** Books the next file of which is on the phone, so they go on without the network (for a while at least). */
  @Query("SELECT b.id FROM books b JOIN tracks t ON t.bookId = b.id AND t.idx = b.trackIndex WHERE t.localUri IS NOT NULL")
  fun observeNextLocal(): Flow<List<Long>>

  @Query("SELECT b.id FROM books b JOIN tracks t ON t.bookId = b.id AND t.idx = b.trackIndex WHERE t.localUri IS NOT NULL")
  suspend fun nextLocal(): List<Long>

  @Query("SELECT * FROM books WHERE sourceId = :sourceId")
  suspend fun booksInSource(sourceId: String): List<Book>

  @Query("SELECT * FROM tracks WHERE bookId = :bookId ORDER BY idx")
  suspend fun tracks(bookId: Long): List<Track>

  @Query("SELECT * FROM tracks WHERE bookId = :bookId ORDER BY idx")
  fun observeTracks(bookId: Long): Flow<List<Track>>

  @Upsert suspend fun upsertBook(book: Book): Long

  @Upsert suspend fun upsertTracks(tracks: List<Track>)

  @Query("DELETE FROM tracks WHERE bookId = :bookId")
  suspend fun deleteTracks(bookId: Long)

  @Query("DELETE FROM books WHERE id = :id")
  suspend fun deleteBook(id: Long)

  @Query(
    "UPDATE books SET trackIndex = :trackIndex, positionMs = :positionMs, lastPlayedAt = :now, " +
      "finished = :finished WHERE id = :id"
  )
  suspend fun savePosition(id: Long, trackIndex: Int, positionMs: Long, finished: Boolean, now: Long = System.currentTimeMillis())

  @Query("SELECT * FROM books WHERE lookedUp = 0 AND lookupAfter <= :now AND hiddenBy IS NULL AND hidden = 0 ORDER BY lastPlayedAt DESC, starred DESC LIMIT 1")
  suspend fun nextToLookUp(now: Long = System.currentTimeMillis()): Book?

  /** When the next book waiting for the lookup service is due, if any. */
  @Query("SELECT MIN(lookupAfter) FROM books WHERE lookedUp = 0 AND lookupAfter > 0 AND hiddenBy IS NULL AND hidden = 0")
  suspend fun nextLookupDue(): Long?

  // Books waiting for the lookup service's queue don't count: the status line is for work now.
  @Query("SELECT COUNT(*) FROM books WHERE lookedUp = 0 AND lookupTries = 0 AND hiddenBy IS NULL AND hidden = 0")
  fun observeToLookUp(): Flow<Int>

  @Query("SELECT COUNT(*) FROM books WHERE hiddenBy IS NULL AND hidden = 0")
  fun observeVisibleCount(): Flow<Int>

  // ---------- chapters ----------
  @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY idx")
  suspend fun chapters(bookId: Long): List<Chapter>



  @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY idx")
  fun observeChapters(bookId: Long): Flow<List<Chapter>>

  @Query("DELETE FROM chapters WHERE bookId = :bookId")
  suspend fun deleteChapters(bookId: Long)

  @Upsert suspend fun upsertChapters(chapters: List<Chapter>)

  @Transaction
  suspend fun replaceChapters(bookId: Long, chapters: List<Chapter>) {
    deleteChapters(bookId)
    upsertChapters(chapters)
  }

  /** A book whose files' chapter lists haven't been read yet. */
  @Query("SELECT * FROM books WHERE chaptersChecked = 0 AND hiddenBy IS NULL ORDER BY lastPlayedAt DESC LIMIT 1")
  suspend fun nextForChapters(): Book?

  @Query("UPDATE books SET chaptersChecked = 1 WHERE id = :id")
  suspend fun setChaptersChecked(id: Long)

  /** A long book with no chapters, for Whisper to listen for spoken ones. */
  @Query(
    "SELECT * FROM books b WHERE whisperChecked = 0 AND chaptersChecked = 1 AND hiddenBy IS NULL AND hidden = 0 " +
      "AND NOT EXISTS (SELECT 1 FROM chapters c WHERE c.bookId = b.id) " +
      "AND EXISTS (SELECT 1 FROM tracks t WHERE t.bookId = b.id AND t.durationMs > :minTrackMs) " +
      "ORDER BY starred DESC, lastPlayedAt DESC LIMIT 1"
  )
  suspend fun nextForWhisper(minTrackMs: Long): Book?

  /** Long books Whisper found no chapters in, still without any (they get parts of 20–30 minutes). */
  @Query(
    "SELECT * FROM books b WHERE whisperChecked = 1 AND hiddenBy IS NULL AND hidden = 0 " +
      "AND NOT EXISTS (SELECT 1 FROM chapters c WHERE c.bookId = b.id AND c.source != 'scenes') " +
      "AND EXISTS (SELECT 1 FROM tracks t WHERE t.bookId = b.id AND t.durationMs > :minTrackMs) " +
      "ORDER BY starred DESC, lastPlayedAt DESC"
  )
  suspend fun searchedWithoutChapters(minTrackMs: Long): List<Book>

  @Query("UPDATE books SET whisperChecked = 1 WHERE id = :id")
  suspend fun setWhisperChecked(id: Long)

  /** Every book waiting for Whisper to listen for spoken chapters, in the order it will (for the work page). */
  @Query(
    "SELECT * FROM books b WHERE whisperChecked = 0 AND chaptersChecked = 1 AND hiddenBy IS NULL AND hidden = 0 " +
      "AND NOT EXISTS (SELECT 1 FROM chapters c WHERE c.bookId = b.id) " +
      "AND EXISTS (SELECT 1 FROM tracks t WHERE t.bookId = b.id AND t.durationMs > :minTrackMs) " +
      "ORDER BY starred DESC, lastPlayedAt DESC"
  )
  fun observeWhisperQueue(minTrackMs: Long): Flow<List<Book>>

  // ---------- finished, per-book settings, falling asleep ----------
  /** Finished: off the bedside table, back to the start. */
  @Query("UPDATE books SET finished = 1, finishedAt = :now, trackIndex = 0, positionMs = 0, starred = 0 WHERE id = :id")
  suspend fun markFinished(id: Long, now: Long = System.currentTimeMillis())

  /** Not started: no progress at all. */
  @Query("UPDATE books SET finished = 0, finishedAt = 0, trackIndex = 0, positionMs = 0, lastPlayedAt = 0, asleepTrack = NULL, asleepMs = NULL WHERE id = :id")
  suspend fun markNotStarted(id: Long)

  @Query("UPDATE books SET hidden = :hidden WHERE id = :id")
  suspend fun setHidden(id: Long, hidden: Boolean)

  @Query("SELECT * FROM books WHERE hidden = 1 AND hiddenBy IS NULL ORDER BY title COLLATE NOCASE")
  fun observeHiddenBooks(): Flow<List<Book>>

  /** The cover file is gone (a restore doesn't bring back fetched covers): read or look it up again. */
  @Query("UPDATE books SET coverUri = NULL, lookedUp = 0 WHERE id = :id")
  suspend fun forgetCover(id: Long)

  @Query("UPDATE books SET audio = :audio WHERE id = :id")
  suspend fun setAudio(id: Long, audio: String?)

  @Query("UPDATE books SET carAudio = :audio WHERE id = :id")
  suspend fun setCarAudio(id: Long, audio: String?)

  @Query("UPDATE books SET carSpeed = :speed WHERE id = :id")
  suspend fun setCarSpeed(id: Long, speed: Float)

  @Query("UPDATE books SET asleepTrack = :track, asleepMs = :ms WHERE id = :id")
  suspend fun setAsleep(id: Long, track: Int?, ms: Long?)

  /** The "go back" offer goes (written only if there is one, so nothing redraws). */
  @Query("UPDATE books SET asleepTrack = NULL, asleepMs = NULL WHERE id = :id AND asleepTrack IS NOT NULL")
  suspend fun clearAsleep(id: Long)

  // ---------- listening statistics ----------
  @Query("INSERT INTO listening (day, bookId, ms) VALUES (:day, :bookId, :ms) ON CONFLICT(day, bookId) DO UPDATE SET ms = ms + :ms")
  suspend fun addListening(day: Long, bookId: Long, ms: Long)

  /** A day's listening from a backup: the larger of the two counts (the same listening, not more). */
  @Query("INSERT INTO listening (day, bookId, ms) VALUES (:day, :bookId, :ms) ON CONFLICT(day, bookId) DO UPDATE SET ms = MAX(ms, :ms)")
  suspend fun keepLongerListening(day: Long, bookId: Long, ms: Long)

  @Query("SELECT * FROM books WHERE hidden = 1 AND hiddenBy IS NULL")
  suspend fun hiddenBooks(): List<Book>

  @Query("SELECT * FROM listening WHERE day >= :fromDay")
  fun observeListening(fromDay: Long): Flow<List<Listening>>

  @Query("SELECT * FROM listening")
  suspend fun allListening(): List<Listening>

  /** Looked up, and still no language: for Whisper to listen to. */
  @Query("SELECT * FROM books WHERE language IS NULL AND lookedUp = 1 AND hiddenBy IS NULL ORDER BY lastPlayedAt DESC LIMIT 1")
  suspend fun nextWithoutLanguage(): Book?

  @Query("SELECT COUNT(*) FROM books WHERE language IS NULL AND lookedUp = 1 AND hiddenBy IS NULL")
  suspend fun countWithoutLanguage(): Int

  @Query("UPDATE books SET language = :language, lookedUp = CASE WHEN :relookup THEN 0 ELSE lookedUp END WHERE id = :id")
  suspend fun setLanguage(id: Long, language: String, relookup: Boolean)

  @Query("UPDATE books SET series = NULL, seriesIndex = NULL, lookedUp = 0")
  suspend fun resetSeries()


  /**
   * On or off the bedside table, with the book's hidden copies (the same book on a share and on the
   * phone): the copies are folded together after each scan, and a copy left starred would put the
   * book back.
   */
  @Query("UPDATE books SET starred = :starred WHERE id = :id OR hiddenBy = :id")
  suspend fun setStarred(id: Long, starred: Boolean)

  /** Looked up again from scratch: no language, and no series if [clearSeries]. */
  @Query("UPDATE books SET language = NULL, lookedUp = 0, lookupTries = 0, lookupAfter = 0, " +
    "series = CASE WHEN :clearSeries THEN NULL ELSE series END, seriesIndex = CASE WHEN :clearSeries THEN NULL ELSE seriesIndex END WHERE id = :id")
  suspend fun relook(id: Long, clearSeries: Boolean)

  @Query("UPDATE books SET speed = :speed WHERE id = :id")
  suspend fun saveSpeed(id: Long, speed: Float)

  /** Replaces a book's tracks, e.g. after a download. */
  @Transaction
  suspend fun replaceTracks(book: Book, tracks: List<Track>) {
    upsertBook(book)
    deleteTracks(book.id)
    upsertTracks(tracks.map { it.copy(bookId = book.id) })
  }

  /**
   * Adds or refreshes a scanned book. An existing book (same [Book.sourceKey]) keeps its id,
   * position, speed and downloaded copy. Returns the book id.
   */
  @Transaction
  suspend fun saveScanned(book: Book, tracks: List<Track>): Long {
    val existing = bookBySource(book.sourceKey)
    if (existing == null) {
      val id = upsertBook(book)
      upsertTracks(tracks.map { it.copy(bookId = id) })
      return id
    }
    val oldTracks = tracks(existing.id)
    val newTracks = tracks.map { t -> t.copy(bookId = existing.id, localUri = oldTracks.firstOrNull { it.uri == t.uri }?.localUri) }
    upsertBook(
      book.copy(
        id = existing.id,
        trackIndex = existing.trackIndex.coerceAtMost((newTracks.size - 1).coerceAtLeast(0)),
        positionMs = existing.positionMs,
        speed = existing.speed,
        lastPlayedAt = existing.lastPlayedAt,
        addedAt = existing.addedAt,
        finished = existing.finished,
        localDir = existing.localDir,
        starred = existing.starred,
        hiddenBy = existing.hiddenBy,
        // A series in the name wins; otherwise keep what the online lookup found.
        series = book.series ?: existing.series,
        seriesIndex = book.seriesIndex ?: existing.seriesIndex,
        lookedUp = existing.lookedUp,
        // Tags that say win; otherwise what the lookup found.
        language = book.language ?: existing.language,
        asleepTrack = existing.asleepTrack,
        asleepMs = existing.asleepMs,
        finishedAt = existing.finishedAt,
        hidden = existing.hidden,
        audio = existing.audio,
        carAudio = existing.carAudio,
        carSpeed = existing.carSpeed,
        // Files changed: their chapters are read again.
        chaptersChecked = existing.chaptersChecked && oldTracks.map { it.uri to it.size } == newTracks.map { it.uri to it.size },
        whisperChecked = existing.whisperChecked && oldTracks.map { it.uri to it.size } == newTracks.map { it.uri to it.size },
        // A cover the user picked wins over whatever the files have.
        coverUri = existing.coverUri?.takeIf { isCustomCover(it) } ?: book.coverUri ?: existing.coverUri,
      )
    )
    deleteTracks(existing.id)
    upsertTracks(newTracks)
    return existing.id
  }
}
