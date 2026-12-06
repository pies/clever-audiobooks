package pl.ninozaur.audiobooks.playback

import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.R
import androidx.annotation.StringRes
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import org.json.JSONObject
import pl.ninozaur.audiobooks.Settings

/**
 * The sound options, which can be combined: each is off (level 0) or on at a level from 1 to
 * [max]. [labels] name the levels.
 */
enum class SoundOption(val key: String, @StringRes val title: Int, val max: Int, @StringRes val labels: List<Int>, @StringRes val about: Int) {
  SPEECH("speech", R.string.sound_speech, 3, listOf(R.string.level_gentle, R.string.level_medium, R.string.level_strong), R.string.sound_speech_about),
  LOUDER("louder", R.string.sound_louder, 4, listOf(R.string.db_3, R.string.db_6, R.string.db_9, R.string.db_12), R.string.sound_louder_about),
  EVEN("even", R.string.sound_even, 3, listOf(R.string.level_light, R.string.level_medium, R.string.level_strong), R.string.sound_even_about),
  SKIP("skip", R.string.sound_skip, 1, listOf(R.string.level_on), R.string.sound_skip_about);

  @StringRes fun label(level: Int) = if (level <= 0) R.string.level_off else labels[(level - 1).coerceIn(0, labels.lastIndex)]
}

/** A level for each option (0: off). */
data class Sound(val levels: Map<SoundOption, Int>) {
  operator fun get(o: SoundOption) = levels[o] ?: 0
  fun with(o: SoundOption, level: Int) = Sound(levels + (o to level.coerceIn(0, o.max)))

  fun toJson(): String = JSONObject().apply { levels.forEach { (o, l) -> put(o.key, l) } }.toString()

  companion object {
    fun fromJson(json: String?): Sound? = json?.let { j ->
      runCatching { JSONObject(j).let { o -> Sound(SoundOption.entries.filter { o.has(it.key) }.associateWith { o.getInt(it.key) }) } }.getOrNull()
    }

    /** For books without their own: each option on at its level if it's on for all books (Settings). */
    fun defaults(s: Settings) = Sound(SoundOption.entries.associateWith { if (s.soundOn(it)) s.soundLevel(it) else 0 })

    /** A book's sound: its own choices over the defaults. */
    fun forBook(own: String?, s: Settings): Sound {
      val d = defaults(s)
      return fromJson(own)?.let { b -> Sound(d.levels + b.levels) } ?: d
    }
  }
}

/**
 * The player's sound on Android's DynamicsProcessing (Android 9+; earlier phones play unprocessed):
 * an equaliser for clear speech, input gain for loudness, a compressor for even volume, and a
 * limiter so none of it clips.
 */
class AudioEffects {
  private var dp: DynamicsProcessing? = null
  private var session = 0

  fun apply(audioSession: Int, sound: Sound) {
    if (Build.VERSION.SDK_INT < 28 || audioSession == 0) return
    try {
      if (session != audioSession) {
        release()
        session = audioSession
      }
      val speech = sound[SoundOption.SPEECH]
      val louder = sound[SoundOption.LOUDER]
      val even = sound[SoundOption.EVEN]
      if (speech == 0 && louder == 0 && even == 0) {
        dp?.enabled = false
        return
      }
      val cfg = DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
        true, EDGES.size, true, 1, false, 0, true,
      ).build()
      val p = dp ?: DynamicsProcessing(0, audioSession, cfg).also { dp = it }
      // Clear speech: the curve at half, full or one and a half strength.
      val eq = DynamicsProcessing.Eq(true, true, EDGES.size)
      EDGES.forEachIndexed { i, edge -> eq.setBand(i, DynamicsProcessing.EqBand(true, edge, SPEECH_CURVE[i] * speech / 2f)) }
      p.setPreEqAllChannelsTo(eq)
      p.setInputGainAllChannelsTo(3f * louder)
      // Even volume: light 2:1, medium 3:1, strong 5:1, each made up so speech comes out about as loud.
      val (ratio, threshold, makeup) = when (even) {
        1 -> Triple(2f, -30f, 4f)
        2 -> Triple(3f, -28f, 6f)
        3 -> Triple(5f, -32f, 9f)
        else -> Triple(1f, 0f, 0f)
      }
      val band = DynamicsProcessing.MbcBand(even > 0, 20000f, 5f, 120f, ratio, threshold, 6f, -90f, 1f, 0f, makeup)
      p.setMbcAllChannelsTo(DynamicsProcessing.Mbc(true, true, 1).apply { setBand(0, band) })
      p.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -2f, 0f))
      p.enabled = true
    } catch (e: Exception) {
      Trail.w("AudioEffects", "Can't apply $sound", e)
    }
  }

  fun release() {
    dp?.release()
    dp = null
    session = 0
  }

  companion object {
    /** Band upper edges (Hz) and the clear-speech curve (dB at medium): no rumble, more presence, softer sibilants. */
    private val EDGES = listOf(90f, 250f, 650f, 1600f, 3200f, 5200f, 8000f, 20000f)
    private val SPEECH_CURVE = listOf(-12f, -4f, -1f, 0f, 3f, 3.5f, 0f, -2f)
  }
}

/** How far to step back when playback resumes after [pausedMs]: a little after a short pause, more after a long one. */
fun smartRewindMs(pausedMs: Long): Long = when {
  pausedMs < 30_000 -> 0
  pausedMs < 5 * 60_000 -> 3_000
  pausedMs < 60 * 60_000 -> 8_000
  pausedMs < 24 * 60 * 60_000L -> 15_000
  pausedMs < 7 * 24 * 60 * 60_000L -> 30_000
  else -> 60_000
}

/** Whether [minuteOfDay] falls in the night from [from] to [to] (minutes after midnight; may pass midnight). */
fun inNight(minuteOfDay: Int, from: Int, to: Int): Boolean =
  if (from <= to) minuteOfDay in from until to else minuteOfDay >= from || minuteOfDay < to
