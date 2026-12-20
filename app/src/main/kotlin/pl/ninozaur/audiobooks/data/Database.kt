package pl.ninozaur.audiobooks.data

import pl.ninozaur.audiobooks.metadata.authorKey

import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.playback.Sound
import pl.ninozaur.audiobooks.remote.Shares

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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

@Database(entities = [Book::class, Track::class, Name::class, Chapter::class, Listening::class], version = 16, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
  abstract fun books(): BookDao
  abstract fun names(): NameDao

  companion object {
    fun create(context: Context): AppDatabase =
      Room.databaseBuilder(context, AppDatabase::class.java, "audiobooks.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16)
        .build()

    /**
     * The old per-book sound columns (equaliser preset, skip silence, even volume) go: [Book.audio]
     * replaced them. SQLite before Android 14 can't drop a column, so the table is made again. The
     * books' files and chapters are kept aside meanwhile: with foreign keys on, dropping the old
     * table would delete them too.
     */
    /** The car's own sound and speed per book. */
    private val MIGRATION_15_16 = object : Migration(15, 16) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN carAudio TEXT")
        db.execSQL("ALTER TABLE books ADD COLUMN carSpeed REAL")
      }
    }

    private val MIGRATION_14_15 = object : Migration(14, 15) {
      override fun migrate(db: SupportSQLiteDatabase) {
        val cols = "id, sourceKey, sourceId, title, author, coverUri, durationMs, trackIndex, positionMs, speed, lastPlayedAt, addedAt, finished, localDir, starred, hiddenBy, series, seriesIndex, lookedUp, lookupAfter, lookupTries, language, asleepTrack, asleepMs, chaptersChecked, whisperChecked, finishedAt, audio, hidden"
        db.execSQL("CREATE TABLE IF NOT EXISTS `books_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sourceKey` TEXT NOT NULL, `sourceId` TEXT, `title` TEXT NOT NULL, `author` TEXT, `coverUri` TEXT, `durationMs` INTEGER NOT NULL, `trackIndex` INTEGER NOT NULL, `positionMs` INTEGER NOT NULL, `speed` REAL NOT NULL, `lastPlayedAt` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, `finished` INTEGER NOT NULL, `localDir` TEXT, `starred` INTEGER NOT NULL DEFAULT 0, `hiddenBy` INTEGER, `series` TEXT, `seriesIndex` REAL, `lookedUp` INTEGER NOT NULL DEFAULT 0, `lookupAfter` INTEGER NOT NULL DEFAULT 0, `lookupTries` INTEGER NOT NULL DEFAULT 0, `language` TEXT, `asleepTrack` INTEGER, `asleepMs` INTEGER, `chaptersChecked` INTEGER NOT NULL DEFAULT 0, `whisperChecked` INTEGER NOT NULL DEFAULT 0, `finishedAt` INTEGER NOT NULL DEFAULT 0, `audio` TEXT, `hidden` INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("INSERT INTO books_new ($cols) SELECT $cols FROM books")
        db.execSQL("CREATE TEMP TABLE tracks_kept AS SELECT * FROM tracks")
        db.execSQL("CREATE TEMP TABLE chapters_kept AS SELECT * FROM chapters")
        // New books' ids go on from where they were, not from the highest one left.
        db.execSQL("CREATE TEMP TABLE seq_kept AS SELECT seq FROM sqlite_sequence WHERE name = 'books'")
        db.execSQL("DROP TABLE books")
        db.execSQL("ALTER TABLE books_new RENAME TO books")
        db.execSQL("UPDATE sqlite_sequence SET seq = max(seq, coalesce((SELECT seq FROM seq_kept), 0)) WHERE name = 'books'")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_books_sourceKey` ON `books` (`sourceKey`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_books_sourceId` ON `books` (`sourceId`)")
        db.execSQL("INSERT OR IGNORE INTO tracks SELECT * FROM tracks_kept")
        db.execSQL("INSERT OR IGNORE INTO chapters SELECT * FROM chapters_kept")
        db.execSQL("DROP TABLE tracks_kept")
        db.execSQL("DROP TABLE chapters_kept")
        db.execSQL("DROP TABLE seq_kept")
      }
    }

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

    /** Sound options per book, combinable, replacing one equaliser preset. */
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
