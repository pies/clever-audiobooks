package pl.ninozaur.audiobooks.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import pl.ninozaur.audiobooks.R

/**
 * The player as the car sees it. Its bar is the chapter playing (the part of it in the current
 * file), so it visibly moves in a long one-file book, and dragging it moves within the chapter.
 * Under the book's title: "Chapter 12 of 24", or "Part 3 of 10" for a book whose files are its parts.
 */
class CarPlayer(private val context: Context, private val book: BookPlayer) : ForwardingPlayer(book) {
  private fun start() = book.chapterStartInFile()

  /** Where the chapter ends in the file; unknown while the file's length is. */
  private fun end(): Long {
    val d = book.duration
    return if (d == C.TIME_UNSET) C.TIME_UNSET else book.chapterEndInFile() ?: d
  }

  override fun getCurrentPosition() = (book.currentPosition - start()).coerceAtLeast(0)
  override fun getContentPosition() = (book.contentPosition - start()).coerceAtLeast(0)

  override fun getDuration(): Long = end().let { if (it == C.TIME_UNSET) it else (it - start()).coerceAtLeast(0) }
  override fun getContentDuration() = duration

  override fun getBufferedPosition() = (book.bufferedPosition - start()).coerceIn(0, duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE)
  override fun getContentBufferedPosition() = bufferedPosition

  /** The car's bar: a place in the chapter. */
  override fun seekTo(positionMs: Long) = book.seekTo(start() + positionMs)

  /** The car stopping (when it's turned off, say) is a pause: a stopped player has nothing to show or go on with. */
  override fun stop() = book.pause()

  override fun getMediaMetadata(): MediaMetadata {
    val m = book.mediaMetadata
    val where = when {
      book.chapterCount > 1 -> context.getString(R.string.chapter_of, book.currentChapter() + 1, book.chapterCount)
      book.mediaItemCount > 1 -> context.getString(R.string.part_of, book.currentMediaItemIndex + 1, book.mediaItemCount)
      else -> null
    }
    val title = book.bookTitle.ifEmpty { m.albumTitle?.toString().orEmpty() }
    return m.buildUpon().setTitle(title).setDisplayTitle(title)
      .setArtist(where ?: m.artist).setSubtitle(where ?: m.artist).build()
  }
}
