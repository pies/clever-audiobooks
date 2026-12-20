package pl.ninozaur.audiobooks.playback

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A sleep timer in the manner of Smart AudioBook Player:
 * - it counts down only while the book plays;
 * - over the last [fadeMs] the volume fades out, slowly at first (not when it stops at the end
 *   of the chapter);
 * - at the end playback pauses, the volume comes back, and the book steps back [rewindMs];
 * - shaking the phone while it runs starts it over (with a short buzz), and shaking it within
 *   [graceMs] after it stopped plays on with a fresh timer.
 * [durationMs] of [END_OF_CHAPTER] means "until the current chapter ends": [chapterEnd] gives
 * where it ends in the current file (null: at the end of the file).
 * When it stops playback, [onAsleep] gets where the listener last did something (file, position):
 * that's about where they fell asleep.
 */
class SleepTimer(
  private val context: Context,
  private val player: Player,
  private val scope: CoroutineScope,
  private val onChange: () -> Unit,
  private val chapterEnd: () -> Long? = { null },
  private val onAsleep: (track: Int, positionMs: Long) -> Unit = { _, _ -> },
  /**
   * While it runs, where the listener last did something (null once it's off or done), for keeping
   * on disk: Android may close the app before the timer ends, and the offer should come anyway.
   */
  private val keep: (Pair<Int, Long>?) -> Unit = {},
  /** Where the next pause starts in a file, at or after a position (within 20 s); null if unknown. */
  private val nextPause: (track: Int, fromMs: Long) -> Long? = { _, _ -> null },
  /** Where the sentence at a position starts, if known. */
  private val sentenceStart: (track: Int, atMs: Long) -> Long? = { _, _ -> null },
) : SensorEventListener {
  var durationMs: Long = 0
    private set
  /** Time left while running; null when off. */
  var remainingMs: Long? = null
    private set
  var fadeMs: Long = 30_000
  var rewindMs: Long = 10_000
  var shakeToExtend: Boolean = true
  private val graceMs = GRACE_MS

  private var job: Job? = null
  /** For "end of chapter": the file playing when the timer started, and where in it the chapter ends. */
  private var chapterIndex = 0
  private var chapterEndMs = 0L
  /** The last thing the listener did: where playback was then. */
  private var lastTrack = 0
  private var lastPosition = 0L
  private var stoppedAt = 0L
  private var lastShake = 0L
  private val sensors = context.getSystemService(SensorManager::class.java)
  private var listening = false

  val isRunning get() = remainingMs != null

  /** Just stopped: a shake now still starts it again. The service stays in the foreground meanwhile. */
  val inGrace get() = !isRunning && stoppedAt > 0 && SystemClock.elapsedRealtime() - stoppedAt < graceMs

  // Shakes must reach us with the screen off and the app in the background: a wake-up sensor where
  // the phone has one, and the CPU kept awake while listening.
  private val wakeLock = context.getSystemService(PowerManager::class.java)
    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audiobooks:sleep-shake")?.apply { setReferenceCounted(false) }

  // The end has been moved to the next pause (done once, as the fade begins).
  private var endPlanned = false

  fun start(durationMs: Long) {
    this.durationMs = durationMs
    endPlanned = false
    chapterIndex = player.currentMediaItemIndex
    chapterEndMs = chapterEnd() ?: player.duration
    noteInteraction()
    remainingMs = timeLeft()
    player.volume = 1f
    listen(true)
    job?.cancel()
    job = scope.launch { run() }
    onChange()
  }

  fun cancel() {
    if (isRunning) Trail.i("Sleep", "Timer off")
    job?.cancel()
    remainingMs = null
    player.volume = 1f
    stoppedAt = 0
    keep(null)
    listen(false)
    onChange()
  }

  /** Back to the full time, as a shake does. */
  fun extend() {
    if (durationMs == 0L) return
    Trail.i("Sleep", "Timer extended (${remainingMs?.let { "${it / 1000} s left" } ?: "had stopped"})")
    buzz()
    // A sound too, when time was running out: it had stopped, was fading out, or was in its last
    // tenth. Not for a shake early on, when nothing was about to happen.
    val left = remainingMs
    val runningOut = when {
      !isRunning || left == null -> true
      left < fadeMs -> true
      durationMs == END_OF_CHAPTER -> false
      else -> left <= durationMs / 10
    }
    if (runningOut) chime()
    if (!isRunning && !player.isPlaying) player.play()
    start(durationMs)
  }

  /** The listener did something (started the timer, shook, seeked, pressed play). */
  fun noteInteraction() {
    lastTrack = player.currentMediaItemIndex
    lastPosition = player.currentPosition
    keep(lastTrack to lastPosition)
  }

  private fun timeLeft(): Long =
    if (durationMs == END_OF_CHAPTER) {
      val end = if (chapterEndMs > 0) chapterEndMs else player.duration
      val left = (end - player.currentPosition).coerceAtLeast(0)
      (left / player.playbackParameters.speed).toLong()
    } else durationMs

  private suspend fun run() {
    var last = SystemClock.elapsedRealtime()
    var lastReport = 0L
    while (scope.isActive) {
      delay(100)
      val now = SystemClock.elapsedRealtime()
      var left = if (durationMs == END_OF_CHAPTER) {
        // Follows the file: seeking moves the end, and a new file means the chapter is over.
        if (player.isPlaying) timeLeft() else remainingMs ?: 0
      } else {
        (remainingMs ?: 0) - if (player.isPlaying) now - last else 0
      }
      last = now
      // As the fade is about to begin, the end moves (by up to 20 s) to where the next pause
      // starts, so the timer never stops in the middle of a sentence.
      if (!endPlanned && durationMs != END_OF_CHAPTER && left <= fadeMs + 2_000) {
        endPlanned = true
        val speed = player.playbackParameters.speed
        val endAt = player.currentPosition + (left * speed).toLong()
        nextPause(player.currentMediaItemIndex, endAt)?.let { pauseAt ->
          val extra = ((pauseAt - endAt) / speed).toLong()
          if (extra in 0..20_000) left += extra
        }
      }
      remainingMs = left
      // A curve, not a line: most of the drop comes at the end, like falling asleep. Not at the end
      // of a chapter: that ends by itself, and its last words shouldn't be lost in a fade.
      val fades = durationMs != END_OF_CHAPTER
      player.volume = if (fades && left < fadeMs) (left.toFloat() / fadeMs).coerceIn(0f, 1f).pow(1.5f) else 1f
      val chapterOver = durationMs == END_OF_CHAPTER && player.currentMediaItemIndex != chapterIndex
      if (left <= 0 || chapterOver) {
        finish()
        return
      }
      if (now - lastReport >= 1000) {
        lastReport = now
        onChange()
      }
    }
  }

  private fun finish() {
    Trail.i("Sleep", "Time's up: pausing")
    // Where the listener last did something, taken first: the step back below is a seek, and a
    // seek while the timer runs counts as something done (the offer to go back then had nowhere to go).
    val track = lastTrack
    val position = lastPosition
    remainingMs = null
    player.pause()
    player.volume = 1f
    val back = (player.currentPosition - rewindMs).coerceAtLeast(0)
    player.seekTo(if (rewindMs > 0) sentenceStart(player.currentMediaItemIndex, back) ?: back else back)
    onAsleep(track, position)
    keep(null)
    stoppedAt = SystemClock.elapsedRealtime()
    onChange()
    // Keep listening a little longer: a shake now means "I'm still awake".
    scope.launch {
      delay(graceMs)
      if (!isRunning) {
        listen(false)
        onChange()  // the service may leave the foreground now
      }
    }
  }

  private fun listen(on: Boolean) {
    val want = on && shakeToExtend
    if (want == listening) return
    listening = want
    val accel = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true) ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
    if (want) {
      wakeLock?.acquire(3 * 60 * 60_000L)
      sensors.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
    } else {
      sensors.unregisterListener(this)
      if (wakeLock?.isHeld == true) wakeLock.release()
    }
  }

  override fun onSensorChanged(e: SensorEvent) {
    val g = sqrt(e.values[0].pow(2) + e.values[1].pow(2) + e.values[2].pow(2)) / SensorManager.GRAVITY_EARTH
    val now = SystemClock.elapsedRealtime()
    // A firm shake, at most once a second; turning over in bed shouldn't count.
    if (g < SHAKE_G || now - lastShake < 1000) return
    lastShake = now
    if (isRunning || (stoppedAt > 0 && now - stoppedAt < graceMs)) scope.launch { extend() }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

  // A soft piano chord (C and E, high), played where the book is heard: earphones, the car.
  private val sounds = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
      .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
  ).build()
  private val extendedSound = sounds.load(context, R.raw.sleep_extended, 1)

  /** Says the timer starts over. */
  private fun chime() {
    sounds.play(extendedSound, 1f, 1f, 1, 0, 1f)
  }

  private fun buzz() {
    if (Build.VERSION.SDK_INT < 31) return
    val vm = context.getSystemService(VibratorManager::class.java) ?: return
    vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
  }

  fun release() {
    job?.cancel()
    listen(false)
    sounds.release()
  }

  companion object {
    const val END_OF_CHAPTER = -1L
    private const val SHAKE_G = 2.3f
    /** How long after stopping a shake still plays on. */
    const val GRACE_MS = 20_000L
  }
}
