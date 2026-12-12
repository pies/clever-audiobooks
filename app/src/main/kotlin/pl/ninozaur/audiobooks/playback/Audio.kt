package pl.ninozaur.audiobooks.playback

import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.R
import androidx.annotation.StringRes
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

/** A book's sound on the player: the shared processing (ninozaur-libs), with what fails in the trail. */
class AudioEffects {
  private val effects = pl.ninozaur.libs.sound.AudioEffects { message, e -> Trail.w("AudioEffects", message, e) }

  fun apply(audioSession: Int, sound: Sound) =
    effects.apply(audioSession, sound[SoundOption.SPEECH], sound[SoundOption.LOUDER], sound[SoundOption.EVEN])

  fun release() = effects.release()
}

/** Whether [minuteOfDay] falls in the night from [from] to [to] (minutes after midnight; may pass midnight). */
fun inNight(minuteOfDay: Int, from: Int, to: Int): Boolean =
  if (from <= to) minuteOfDay in from until to else minuteOfDay >= from || minuteOfDay < to
