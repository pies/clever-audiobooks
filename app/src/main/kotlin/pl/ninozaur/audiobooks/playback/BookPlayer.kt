package pl.ninozaur.audiobooks.playback

import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Chapter

/**
 * The player as everything else sees it (the app, the notification, Android Auto): the book's
 * files, but with chapters. Previous/next go by chapter when the book has chapters (by file
 * otherwise), skips use the lengths in Settings, and the title is the current chapter's.
 */
class BookPlayer(player: Player, private val settings: Settings) : ForwardingPlayer(player) {
  /** The current book's chapters in order; empty: its files are its chapters. */
  var chapters: List<Chapter> = emptyList()
    set(v) {
      field = v
      lastChapter = -1
      refreshTitle()
    }
  var bookTitle: String = ""
  /** Each file's length as the library knows it: the player knows a file's only once it has opened it. */
  var fileLengths: List<Long> = emptyList()
  private val listeners = mutableSetOf<Player.Listener>()
  private var lastChapter = -1

  private val byChapter get() = chapters.size > 1

  /** The chapter playing now (index into [chapters]). */
  fun currentChapter(): Int {
    val t = currentMediaItemIndex
    val p = currentPosition + 500
    return chapters.indexOfLast { it.trackIdx < t || (it.trackIdx == t && it.startMs <= p) }.coerceAtLeast(0)
  }

  /** How many chapters the book has (0: none; its files stand for them). */
  val chapterCount get() = if (byChapter) chapters.size else 0

  /** Where the current chapter starts in the current file (0 if it began in an earlier one, or without chapters). */
  fun chapterStartInFile(): Long {
    if (!byChapter) return 0
    val ch = chapters[currentChapter()]
    return if (ch.trackIdx == currentMediaItemIndex) ch.startMs else 0
  }

  /** Where the current chapter ends in the current file; null without chapters. */
  fun chapterEndInFile(): Long? {
    if (!byChapter) return null
    val next = chapters.getOrNull(currentChapter() + 1)
    return if (next != null && next.trackIdx == currentMediaItemIndex) next.startMs else null
  }

  private fun go(c: Chapter) = seekTo(c.trackIdx, c.startMs)

  override fun seekToNext() {
    if (!byChapter) return super.seekToNextMediaItem()
    chapters.getOrNull(currentChapter() + 1)?.let(::go)
  }

  override fun seekToNextMediaItem() = seekToNext()

  /** Back to the start of this chapter, or to the previous one if this one has only just begun. */
  override fun seekToPrevious() {
    if (!byChapter) {
      if (currentPosition > 3_000 || !super.hasPreviousMediaItem()) seekTo(0) else super.seekToPreviousMediaItem()
      return
    }
    val c = currentChapter()
    val ch = chapters[c]
    val into = if (ch.trackIdx == currentMediaItemIndex) currentPosition - ch.startMs else Long.MAX_VALUE
    go(if (into > 3_000 || c == 0) ch else chapters[c - 1])
  }

  override fun seekToPreviousMediaItem() = seekToPrevious()

  override fun hasNextMediaItem() = if (byChapter) currentChapter() < chapters.lastIndex else super.hasNextMediaItem()
  override fun hasPreviousMediaItem() = if (byChapter) true else super.hasPreviousMediaItem()

  override fun isCommandAvailable(command: Int) = when (command) {
    COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
      byChapter || super.isCommandAvailable(command)
    else -> super.isCommandAvailable(command)
  }

  override fun getAvailableCommands(): Player.Commands {
    val c = super.getAvailableCommands()
    return if (!byChapter) c else c.buildUpon()
      .addAll(COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).build()
  }

  // Skips by the lengths in Settings; back across the start of a file goes on into the one before.
  override fun seekBack() {
    val window = Timeline.Window()
    val timeline = currentTimeline
    // The player's length of a file if it has one, else the library's.
    fun length(i: Int): Long? = timeline.takeIf { i < it.windowCount }?.getWindow(i, window)?.durationMs?.takeIf { it != C.TIME_UNSET && it > 0 }
      ?: fileLengths.getOrNull(i)?.takeIf { it > 0 }
    val (i, at) = stepBack(currentMediaItemIndex, currentPosition, settings.skipBackMs, ::length)
    seekTo(i, at)
  }

  override fun seekForward() {
    val d = duration
    val to = currentPosition + settings.skipForwardMs
    if (d > 0 && to >= d && currentMediaItemIndex < mediaItemCount - 1) seekTo(currentMediaItemIndex + 1, to - d)
    else seekTo(currentMediaItemIndex, if (d > 0) to.coerceAtMost(d) else to)
  }

  companion object {
    /**
     * Where [backMs] before [position] in file [index] is: in an earlier file if it goes past this
     * one's start. Without an earlier file's length, its start (better than guessing).
     */
    fun stepBack(index: Int, position: Long, backMs: Long, length: (Int) -> Long?): Pair<Int, Long> {
      var i = index
      var to = position - backMs
      while (to < 0 && i > 0) {
        val prev = length(i - 1) ?: return (i - 1) to 0L
        i--
        to += prev
      }
      return i to to.coerceAtLeast(0)
    }
  }

  override fun getSeekBackIncrement() = settings.skipBackMs
  override fun getSeekForwardIncrement() = settings.skipForwardMs

  /** With chapters, the title is the chapter's and the book's title stands under it. */
  override fun getMediaMetadata(): MediaMetadata {
    val m = super.getMediaMetadata()
    if (!byChapter) return m
    return m.buildUpon().setTitle(chapters[currentChapter()].title).setArtist(bookTitle).setSubtitle(bookTitle).build()
  }

  /** Why playback failed, in words for the listener; stands in for the player's own error until it's tried again. */
  var explained: PlaybackException? = null
    private set

  override fun getPlayerError(): PlaybackException? = super.getPlayerError()?.let { explained ?: it }

  /**
   * Says why playback failed. (Not the session's setPlaybackException: that takes away every command
   * with it, so no other book could be started either.)
   */
  fun explain(error: PlaybackException) {
    if (super.getPlayerError() == null) return
    explained = error
    val events = Player.Events(FlagSet.Builder().add(Player.EVENT_PLAYER_ERROR).build())
    listeners.toList().forEach {
      it.onPlayerErrorChanged(error)
      it.onPlayerError(error)
      it.onEvents(this, events)
    }
  }

  override fun prepare() {
    explained = null
    super.prepare()
  }

  override fun addListener(listener: Player.Listener) {
    listeners += listener
    super.addListener(listener)
  }

  override fun removeListener(listener: Player.Listener) {
    listeners -= listener
    super.removeListener(listener)
  }

  /** Called as playback moves on: tells the notification and Android Auto when the chapter changes. */
  fun refreshTitle() {
    val c = if (byChapter) currentChapter() else -1
    if (c == lastChapter) return
    lastChapter = c
    val m = mediaMetadata
    // The position "moves" too: the car's bar measures the chapter, and starts again at a new one.
    val at = Player.PositionInfo(null, currentMediaItemIndex, currentMediaItem, null, currentPeriodIndex, currentPosition, contentPosition, C.INDEX_UNSET, C.INDEX_UNSET)
    val events = Player.Events(FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).add(Player.EVENT_POSITION_DISCONTINUITY).build())
    listeners.toList().forEach {
      it.onMediaMetadataChanged(m)
      it.onPositionDiscontinuity(at, at, Player.DISCONTINUITY_REASON_INTERNAL)
      it.onEvents(this, events)
    }
  }
}
