package pl.ninozaur.audiobooks.playback

import pl.ninozaur.audiobooks.Settings

import pl.ninozaur.audiobooks.app
import android.content.ComponentName
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay

/** What the UI shows about playback; refreshed from the MediaController. */
data class PlayerUi(
  val bookId: Long? = null,
  val isPlaying: Boolean = false,
  val trackIndex: Int = 0,
  val trackCount: Int = 0,
  val trackTitle: String = "",
  val positionMs: Long = 0,
  val durationMs: Long = 0,
  val speed: Float = 1f,
  /** Sleep timer time left; null when it's off. */
  val sleepLeftMs: Long? = null,
  /** The sleep timer runs to the end of the chapter. */
  val sleepToChapterEnd: Boolean = false,
  /** The book's sound options in effect, and whether the book has its own. */
  val sound: Sound = Sound(emptyMap()),
  val soundOwn: Boolean = false,
  /** Why playback stopped, when it failed (a share out of reach). */
  val error: String? = null,
)

/** Connects to [PlaybackService] for as long as the calling composable is shown. */
@Composable
fun rememberPlayer(): Pair<MediaController?, PlayerUi> {
  val context = LocalContext.current
  var controller by remember { mutableStateOf<MediaController?>(null) }
  // Until the player has said which book it has, the last one played: the bar under the bedside
  // table and the library shows as soon as the screen does.
  val last = remember { context.app.settings.lastBookId.takeIf { it > 0 } }
  var ui by remember { mutableStateOf(PlayerUi(bookId = last)) }
  fun update(c: MediaController) {
    val now = c.snapshot()
    ui = if (now.bookId == null && c.mediaItemCount == 0) now.copy(bookId = last) else now
  }

  DisposableEffect(Unit) {
    // Bound with the app, not the screen: a screen's bindings are dropped when Android destroys it,
    // and letting go of the controller afterwards would then crash ("Service not registered").
    val app = context.applicationContext
    val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    future.addListener({ controller = runCatching { future.get() }.getOrNull() }, context.mainExecutor)
    onDispose { MediaController.releaseFuture(future) }
  }

  // Changes straight away (a book loaded, play, pause), and the position ticking while playing.
  DisposableEffect(controller) {
    val c = controller ?: return@DisposableEffect onDispose {}
    val listener = object : androidx.media3.common.Player.Listener {
      override fun onEvents(player: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) = update(c)
    }
    c.addListener(listener)
    onDispose { c.removeListener(listener) }
  }
  LaunchedEffect(controller) {
    val c = controller ?: return@LaunchedEffect
    while (true) {
      update(c)
      delay(if (c.isPlaying) 250 else 1000)
    }
  }
  return controller to ui
}

private fun MediaController.snapshot() = PlayerUi(
  // Rounded up to the second, as countdowns are: a fresh 30-minute timer shows 30:00 for its first
  // second, then 29:59.
  sleepLeftMs = sessionExtras.takeIf { it.containsKey(PlaybackService.EXTRA_SLEEP_LEFT) }
    ?.getLong(PlaybackService.EXTRA_SLEEP_LEFT)?.let { (it + 999) / 1000 * 1000 },
  sleepToChapterEnd = sessionExtras.getBoolean(PlaybackService.EXTRA_SLEEP_CHAPTER_END),
  bookId = currentMediaItem?.mediaId?.let { PlaybackService.parseBookId(it) },
  isPlaying = isPlaying,
  trackIndex = currentMediaItemIndex,
  trackCount = mediaItemCount,
  trackTitle = mediaMetadata.subtitle?.toString() ?: mediaMetadata.title?.toString() ?: "",
  positionMs = currentPosition.coerceAtLeast(0),
  durationMs = duration.takeIf { it > 0 } ?: 0,
  speed = playbackParameters.speed,
  sound = Sound.fromJson(sessionExtras.getString(PlaybackService.EXTRA_SOUND)) ?: Sound(emptyMap()),
  soundOwn = sessionExtras.getBoolean(PlaybackService.EXTRA_SOUND_OWN),
  error = playerError?.message,
)

/** The current book's own sound; null: back to the defaults. */
fun MediaController.setBookSound(sound: Sound?) {
  sendCustomCommand(
    androidx.media3.session.SessionCommand(PlaybackService.CMD_SOUND_SET, android.os.Bundle.EMPTY),
    android.os.Bundle().apply { putString(PlaybackService.EXTRA_SOUND, sound?.toJson()) },
  )
}

/** Settings or a book's sound changed: the player applies them again. */
fun MediaController.refreshAudio() {
  sendCustomCommand(androidx.media3.session.SessionCommand(PlaybackService.CMD_AUDIO_REFRESH, android.os.Bundle.EMPTY), android.os.Bundle.EMPTY)
}

/** Sets the sleep timer ([SleepTimer.END_OF_CHAPTER] for the end of the current file). */
fun MediaController.setSleep(durationMs: Long) {
  sendCustomCommand(
    androidx.media3.session.SessionCommand(PlaybackService.CMD_SLEEP_SET, android.os.Bundle.EMPTY),
    android.os.Bundle().apply { putLong(PlaybackService.EXTRA_SLEEP_DURATION, durationMs) },
  )
}

fun MediaController.sleepOff() {
  sendCustomCommand(androidx.media3.session.SessionCommand(PlaybackService.CMD_SLEEP_OFF, android.os.Bundle.EMPTY), android.os.Bundle.EMPTY)
}

/** Starts a book from its saved position (the service expands the id into tracks). */
fun MediaController.playBook(bookId: Long) {
  setMediaItem(MediaItem.Builder().setMediaId("book:$bookId").build())
  prepare()
  play()
}


/**
 * Play pressed before the player was ready (just after the app opened): kept, and the player
 * starts as soon as it can. Pressed again before that, it's let go.
 */
val playWhenReady = androidx.compose.runtime.mutableStateOf(false)

/** Play or pause; before the player is ready, remembered for when it is. */
fun playOrPause(controller: MediaController?, ui: PlayerUi) {
  when {
    controller == null -> playWhenReady.value = !playWhenReady.value
    ui.isPlaying -> controller.pause()
    else -> controller.play()
  }
}

/** Whether the play button shows pause: playing, or about to. */
fun PlayerUi.showsPause() = isPlaying || playWhenReady.value
