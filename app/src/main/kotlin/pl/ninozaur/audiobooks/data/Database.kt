package pl.ninozaur.audiobooks.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * One audiobook.
 *
 * - [sourceKey]: where the book is (a folder or file URI: content://, http:// or a path in app
 *   storage). A rescan finds the book by it, so the saved position survives.
 * - [sourceId]: the library source (phone folder or shared folder) it was found in; null for books
 *   downloaded one at a time.
 * - [localDir]: the folder in app storage holding the downloaded copy, if any.
 * - [starred]: on the bedside table (the home screen).
 * - [series], [seriesIndex]: from the name ("Discworld 08 - …") or looked up online.
 * - [lookedUp]: series and cover have been looked up online (done once per book).
 * - [hiddenBy]: another copy of the same book (e.g. on the phone while this one is on a share)
 *   that the library shows instead of this one.
 */
@Entity(tableName = "books", indices = [Index(value = ["sourceKey"], unique = true), Index("sourceId")])
data class Book(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val sourceKey: String,
  val sourceId: String? = null,
  val title: String,
  val author: String? = null,
  val coverUri: String? = null,
  val durationMs: Long = 0,
  val trackIndex: Int = 0,
  val positionMs: Long = 0,
  val speed: Float = 1f,
  val lastPlayedAt: Long = 0,
  val addedAt: Long = System.currentTimeMillis(),
  val finished: Boolean = false,
  val localDir: String? = null,
  @ColumnInfo(defaultValue = "0") val starred: Boolean = false,
  val hiddenBy: Long? = null,
  val series: String? = null,
  val seriesIndex: Float? = null,
  @ColumnInfo(defaultValue = "0") val lookedUp: Boolean = false,
  /** Not looked up again before this time (ms): the lookup service queued it for the shops. */
  @ColumnInfo(defaultValue = "0") val lookupAfter: Long = 0,
  /** How many times the lookup service has answered "pending" for it. */
  @ColumnInfo(defaultValue = "0") val lookupTries: Int = 0,
  /** "pl", "en", or null when not known: from the tags, else from the lookup. */
  val language: String? = null,
  /** Equaliser preset for this book; null: the default one (Settings). */
  val eqPreset: String? = null,
  /** Per-book overrides of the defaults in Settings; null: the default. */
  val skipSilence: Boolean? = null,
  val evenVolume: Boolean? = null,
  /** Where the listener last did something before the sleep timer stopped playback ("where did I fall asleep"). */
  val asleepTrack: Int? = null,
  val asleepMs: Long? = null,
  /** Chapters have been read from the files ([Chapter]); Whisper has listened for spoken ones. */
  @ColumnInfo(defaultValue = "0") val chaptersChecked: Boolean = false,
  @ColumnInfo(defaultValue = "0") val whisperChecked: Boolean = false,
  /** When it was finished (0: not finished). */
  @ColumnInfo(defaultValue = "0") val finishedAt: Long = 0,
  /** The book's own sound options ([pl.ninozaur.audiobooks.playback.Sound] as JSON); null: the defaults. */
  val audio: String? = null,
  /** Hidden by the user: not in the library, on the bedside table, in the car or in search (Settings lists them). */
  @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
) {
  val isDownloaded: Boolean get() = localDir != null
  val isRemote: Boolean get() = pl.ninozaur.audiobooks.remote.isShareUri(sourceKey)
}

/** One file of a book. [localUri] is the downloaded copy, played instead of [uri] when present. */
@Entity(
  tableName = "tracks",
  primaryKeys = ["bookId", "idx"],
  foreignKeys = [ForeignKey(entity = Book::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
)
data class Track(
  val bookId: Long,
  val idx: Int,
  val uri: String,
  val title: String,
  val durationMs: Long,
  @ColumnInfo(defaultValue = "0") val size: Long = 0,
  val localUri: String? = null,
) {
  val playUri: String get() = localUri ?: uri
}

/**
 * A chapter: where it starts ([trackIdx] and [startMs] in that file) and its title. From the
 * files' chapter lists ([source] "file") or heard by Whisper ("whisper"). Books without any play
 * file by file, each file being a chapter.
 */
@Entity(
  tableName = "chapters",
  primaryKeys = ["bookId", "idx"],
  foreignKeys = [ForeignKey(entity = Book::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
)
data class Chapter(val bookId: Long, val idx: Int, val trackIdx: Int, val startMs: Long, val title: String, val source: String)

/** Listening time per day (days since 1970, local time) and book, for statistics. */
@Entity(tableName = "listening", primaryKeys = ["day", "bookId"])
data class Listening(val day: Long, val bookId: Long, val ms: Long)

/** A book with how far into it the listener is, for lists. */
data class BookProgress(@Embedded val book: Book, val playedMs: Long) {
  val fraction: Float get() = if (book.durationMs > 0) (playedMs.toFloat() / book.durationMs).coerceIn(0f, 1f) else 0f
}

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

  @Query("SELECT * FROM chapters WHERE source = 'whisper'")
  suspend fun heardChapters(): List<Chapter>

  @Query("UPDATE chapters SET title = :title WHERE bookId = :bookId AND idx = :idx")
  suspend fun setChapterTitle(bookId: Long, idx: Int, title: String)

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

  @Query("UPDATE books SET whisperChecked = 1 WHERE id = :id")
  suspend fun setWhisperChecked(id: Long)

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

  @Query("UPDATE books SET eqPreset = :preset WHERE id = :id")
  suspend fun setEqPreset(id: Long, preset: String?)

  @Query("UPDATE books SET skipSilence = :skip, evenVolume = :even WHERE id = :id")
  suspend fun setAudioOverrides(id: Long, skip: Boolean?, even: Boolean?)

  @Query("UPDATE books SET asleepTrack = :track, asleepMs = :ms WHERE id = :id")
  suspend fun setAsleep(id: Long, track: Int?, ms: Long?)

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

  /** A series found to be no series: cleared, and the book looked up again for a real one. */
  @Query("UPDATE books SET series = NULL, seriesIndex = NULL, lookedUp = 0 WHERE id = :id")
  suspend fun clearSeries(id: Long)

  @Query("UPDATE books SET starred = :starred WHERE id = :id")
  suspend fun setStarred(id: Long, starred: Boolean)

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
        eqPreset = existing.eqPreset,
        skipSilence = existing.skipSilence,
        evenVolume = existing.evenVolume,
        asleepTrack = existing.asleepTrack,
        asleepMs = existing.asleepMs,
        finishedAt = existing.finishedAt,
        hidden = existing.hidden,
        audio = existing.audio,
        // Files changed: their chapters are read again.
        chaptersChecked = existing.chaptersChecked && oldTracks.map { it.uri to it.size } == newTracks.map { it.uri to it.size },
        whisperChecked = existing.whisperChecked && oldTracks.map { it.uri to it.size } == newTracks.map { it.uri to it.size },
        // A cover the user picked wins over whatever the files have.
        coverUri = existing.coverUri?.takeIf { pl.ninozaur.audiobooks.library.isCustomCover(it) } ?: book.coverUri ?: existing.coverUri,
      )
    )
    deleteTracks(existing.id)
    upsertTracks(newTracks)
    return existing.id
  }
}

/**
 * How a book service spells a name: "a:<authorKey>" → "Iain M. Banks", or
 * "t:<authorKey>/<normalizeTitle>" → "Straż! Straż!". Filled by the lookup, applied by every scan.
 */
@Entity(tableName = "names")
data class Name(@PrimaryKey val key: String, val value: String, val source: String)

@Dao
interface NameDao {
  @Query("SELECT * FROM names")
  suspend fun all(): List<Name>

  /** The first service to spell a name wins, so spellings don't flip between services. */
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun add(name: Name): Long
}

@Database(entities = [Book::class, Track::class, Name::class, Chapter::class, Listening::class], version = 14, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
  abstract fun books(): BookDao
  abstract fun names(): NameDao

  companion object {
    fun create(context: Context): AppDatabase =
      Room.databaseBuilder(context, AppDatabase::class.java, "audiobooks.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
        .build()

    /** Sound options per book, combinable, replacing one equaliser preset. */
    /** Books the lookup service queued for the shops are asked again later. */
    private val MIGRATION_13_14 = object : Migration(13, 14) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN lookupAfter INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE books ADD COLUMN lookupTries INTEGER NOT NULL DEFAULT 0")
      }
    }

    /**
     * Learned titles that added an edition note in brackets ("Roadkill (Original Recording)") are
     * forgotten, and books renamed by them get their own title back.
     */
    private val MIGRATION_12_13 = object : Migration(12, 13) {
      override fun migrate(db: SupportSQLiteDatabase) {
        for (note in listOf("(Original Recording)", "(Unabridged)", "(Abridged)", "(Dramatized)", "(Dramatised)")) {
          db.execSQL("UPDATE books SET title = rtrim(substr(title, 1, length(title) - length(?))) WHERE title LIKE ?", arrayOf<Any>(note, "% $note"))
          db.execSQL("DELETE FROM names WHERE key LIKE 't:%' AND value LIKE ?", arrayOf<Any>("% $note"))
        }
      }
    }

    /** The lookup service and new sources: books still without a series or cover are asked once more (gaps only are filled). */
    private val MIGRATION_11_12 = object : Migration(11, 12) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE books SET lookedUp = 0 WHERE series IS NULL OR coverUri IS NULL")
      }
    }

    private val MIGRATION_10_11 = object : Migration(10, 11) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN audio TEXT")
      }
    }

    /** Books the user hid. */
    private val MIGRATION_9_10 = object : Migration(9, 10) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
      }
    }

    /** Chapters, statistics, per-book audio settings, finished dates, "where did I fall asleep". */
    private val MIGRATION_8_9 = object : Migration(8, 9) {
      override fun migrate(db: SupportSQLiteDatabase) {
        for (col in listOf("eqPreset TEXT", "skipSilence INTEGER", "evenVolume INTEGER", "asleepTrack INTEGER", "asleepMs INTEGER",
          "chaptersChecked INTEGER NOT NULL DEFAULT 0", "whisperChecked INTEGER NOT NULL DEFAULT 0", "finishedAt INTEGER NOT NULL DEFAULT 0")) {
          db.execSQL("ALTER TABLE books ADD COLUMN $col")
        }
        db.execSQL("UPDATE books SET finishedAt = lastPlayedAt WHERE finished = 1")
        db.execSQL(CHAPTERS_SQL)
        db.execSQL(LISTENING_SQL)
      }
    }
    // As Room creates them (its schema check compares).
    private const val CHAPTERS_SQL = "CREATE TABLE IF NOT EXISTS `chapters` (`bookId` INTEGER NOT NULL, `idx` INTEGER NOT NULL, " +
      "`trackIdx` INTEGER NOT NULL, `startMs` INTEGER NOT NULL, `title` TEXT NOT NULL, `source` TEXT NOT NULL, " +
      "PRIMARY KEY(`bookId`, `idx`), FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
    private const val LISTENING_SQL = "CREATE TABLE IF NOT EXISTS `listening` (`day` INTEGER NOT NULL, `bookId` INTEGER NOT NULL, " +
      "`ms` INTEGER NOT NULL, PRIMARY KEY(`day`, `bookId`))"

    /** A book's language, from tags or the lookup (not folder names): every book is asked again. */
    private val MIGRATION_7_8 = object : Migration(7, 8) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN language TEXT")
        db.execSQL("UPDATE books SET lookedUp = 0")
      }
    }

    /** A book is Polish if any copy is (a PL folder): those without a series are asked again. */
    private val MIGRATION_6_7 = object : Migration(6, 7) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE books SET lookedUp = 0 WHERE series IS NULL")
      }
    }

    /** Wikidata came first among the book services: books still without a series are asked again. */
    private val MIGRATION_5_6 = object : Migration(5, 6) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE books SET lookedUp = 0 WHERE series IS NULL")
      }
    }

    /**
     * Spellings from the book services; every book is looked up again for them. Abbreviated
     * series ("DW") are cleared, for the lookup to name them.
     */
    private val MIGRATION_4_5 = object : Migration(4, 5) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS names (`key` TEXT NOT NULL, `value` TEXT NOT NULL, `source` TEXT NOT NULL, PRIMARY KEY(`key`))")
        db.execSQL("UPDATE books SET series = NULL WHERE length(series) <= 4 AND series = upper(series)")
        db.execSQL("UPDATE books SET lookedUp = 0")
      }
    }

    /** Series, and whether a book has been looked up online. */
    private val MIGRATION_3_4 = object : Migration(3, 4) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN series TEXT")
        db.execSQL("ALTER TABLE books ADD COLUMN seriesIndex REAL")
        db.execSQL("ALTER TABLE books ADD COLUMN lookedUp INTEGER NOT NULL DEFAULT 0")
      }
    }

    /** Copies of one book in two places are shown once. */
    private val MIGRATION_2_3 = object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN hiddenBy INTEGER")
      }
    }

    /** Shares as sources, downloads, and the bedside table. Books already started go on it. */
    private val MIGRATION_1_2 = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN sourceId TEXT")
        db.execSQL("ALTER TABLE books ADD COLUMN localDir TEXT")
        db.execSQL("ALTER TABLE books ADD COLUMN starred INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_books_sourceId ON books (sourceId)")
        db.execSQL("UPDATE books SET starred = 1 WHERE lastPlayedAt > 0 AND finished = 0")
        db.execSQL("ALTER TABLE tracks ADD COLUMN size INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE tracks ADD COLUMN localUri TEXT")
      }
    }
  }
}
