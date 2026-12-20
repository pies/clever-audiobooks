package pl.ninozaur.audiobooks.data

import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.library.Whisper
import pl.ninozaur.audiobooks.playback.Sound
import pl.ninozaur.audiobooks.remote.isShareUri

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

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
  /** Where the listener last did something before the sleep timer stopped playback ("where did I fall asleep"). */
  val asleepTrack: Int? = null,
  val asleepMs: Long? = null,
  /** Chapters have been read from the files ([Chapter]); Whisper has listened for spoken ones. */
  @ColumnInfo(defaultValue = "0") val chaptersChecked: Boolean = false,
  @ColumnInfo(defaultValue = "0") val whisperChecked: Boolean = false,
  /** When it was finished (0: not finished). */
  @ColumnInfo(defaultValue = "0") val finishedAt: Long = 0,
  /** The book's own sound options ([Sound] as JSON); null: the defaults. */
  val audio: String? = null,
  /** Hidden by the user: not in the library, on the bedside table, in the car or in search (Settings lists them). */
  @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
  /** Sound options changed in the car, over [audio] (JSON like it); null: the car plays it as the phone does. */
  val carAudio: String? = null,
  /** Speed chosen in the car; null: the car plays it at [speed]. */
  val carSpeed: Float? = null,
) {
  val isDownloaded: Boolean get() = localDir != null
  val isRemote: Boolean get() = isShareUri(sourceKey)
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
 * files' chapter lists ([source] "file"), heard by Whisper ("whisper"), or, in books
 * with neither, parts of 20–30 minutes cut at long pauses ("parts"). Books without any play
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
