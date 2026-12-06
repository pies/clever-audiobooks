package pl.ninozaur.audiobooks.playback

import android.content.Context
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.playback.PlaybackService.Companion.CMD_CHAPTER_NEXT
import pl.ninozaur.audiobooks.playback.PlaybackService.Companion.CMD_CHAPTER_PREVIOUS
import pl.ninozaur.audiobooks.playback.PlaybackService.Companion.CMD_LOUDER_CYCLE
import pl.ninozaur.audiobooks.playback.PlaybackService.Companion.CMD_SLEEP_TOGGLE
import pl.ninozaur.audiobooks.playback.PlaybackService.Companion.CMD_SPEECH_TOGGLE
import pl.ninozaur.audiobooks.playback.PlaybackService.Companion.CMD_SPEED_CYCLE

// The buttons of the system's media session: the notification, the lock screen and Android Auto.

/** The moon in the notification and on the lock screen: starts the last timer, or starts it over. */
private fun sleepButton(context: Context, sleepLeftMs: Long?) = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
  .setCustomIconResId(R.drawable.ic_bedtime)
  .setDisplayName(
    sleepLeftMs?.let { context.getString(R.string.sleep_in_min_restart, (it / 60_000 + 1).toInt()) }
      ?: context.getString(R.string.sleep_timer)
  )
  .setSessionCommand(SessionCommand(CMD_SLEEP_TOGGLE, Bundle.EMPTY))
  .build()

/** Back and forward by the skip lengths, where previous and next would be. */
private fun skipButtons(context: Context, settings: Settings): List<CommandButton> {
  val back = settings.skipBackMs
  val forward = settings.skipForwardMs
  return listOf(
    CommandButton.Builder(skipIcon(back, back = true)).setPlayerCommand(Player.COMMAND_SEEK_BACK)
      .setDisplayName(context.getString(R.string.back_s, (back / 1000).toInt())).setSlots(CommandButton.SLOT_BACK).build(),
    CommandButton.Builder(skipIcon(forward, back = false)).setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
      .setDisplayName(context.getString(R.string.forward_s, (forward / 1000).toInt())).setSlots(CommandButton.SLOT_FORWARD).build(),
  )
}

/** The notification and the lock screen: skips, then the sleep timer. */
internal fun phoneButtons(context: Context, settings: Settings, sleepLeftMs: Long?): List<CommandButton> =
  skipButtons(context, settings) + sleepButton(context, sleepLeftMs)

/**
 * The car: skips beside play, then (in the order the car shows them, the rest under "more") clear
 * speech and louder, which depend on the car's speakers, previous and next chapter, and speed.
 * No sleep timer.
 */
internal fun carButtons(context: Context, settings: Settings, speed: Float, sound: Sound, chapters: Boolean): List<CommandButton> {
  // With the others, not beside play (which previous/next icons would claim, and the skips hold).
  fun button(icon: Int, name: String, command: String) = CommandButton.Builder(icon).setSlots(CommandButton.SLOT_OVERFLOW)
    .setDisplayName(name).setSessionCommand(SessionCommand(command, Bundle.EMPTY)).build()
  fun custom(icon: Int, name: String, command: String) = CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(icon)
    .setDisplayName(name).setSessionCommand(SessionCommand(command, Bundle.EMPTY)).build()
  return skipButtons(context, settings) + listOfNotNull(
    custom(SPEECH_ICONS[sound[SoundOption.SPEECH].coerceIn(0, SPEECH_ICONS.lastIndex)],
      context.getString(R.string.car_clear_speech, context.getString(SoundOption.SPEECH.label(sound[SoundOption.SPEECH]))), CMD_SPEECH_TOGGLE),
    custom(LOUDER_ICONS[sound[SoundOption.LOUDER].coerceIn(0, LOUDER_ICONS.lastIndex)],
      context.getString(R.string.car_louder, context.getString(SoundOption.LOUDER.label(sound[SoundOption.LOUDER]))), CMD_LOUDER_CYCLE),
    if (chapters) button(CommandButton.ICON_PREVIOUS, context.getString(R.string.previous_chapter), CMD_CHAPTER_PREVIOUS) else null,
    if (chapters) button(CommandButton.ICON_NEXT, context.getString(R.string.next_chapter), CMD_CHAPTER_NEXT) else null,
    custom(SPEED_ICONS.entries.firstOrNull { kotlin.math.abs(it.key - speed) < 0.01f }?.value ?: R.drawable.ic_speed,
      context.getString(R.string.car_speed, "%.2gx".format(speed)), CMD_SPEED_CYCLE),
  )
}

// The car's buttons show what's chosen: car buttons are icons only, so each state has its own.
/** Clear speech off (all three bars dim), gentle, medium, strong: one to three solid bars. */
private val SPEECH_ICONS = listOf(R.drawable.ic_car_speech_0, R.drawable.ic_car_speech_1, R.drawable.ic_car_speech_2, R.drawable.ic_car_speech_3)
/** Louder off to +12 dB: none to four solid steps. */
private val LOUDER_ICONS = listOf(R.drawable.ic_car_louder_0, R.drawable.ic_car_louder_1, R.drawable.ic_car_louder_2, R.drawable.ic_car_louder_3, R.drawable.ic_car_louder_4)
/** The speed as a number, for each speed the car's button steps through (others: a dial). */
private val SPEED_ICONS = mapOf(
  0.9f to R.drawable.ic_car_speed_0_9, 1f to R.drawable.ic_car_speed_1_0, 1.1f to R.drawable.ic_car_speed_1_1, 1.2f to R.drawable.ic_car_speed_1_2,
  1.3f to R.drawable.ic_car_speed_1_3, 1.5f to R.drawable.ic_car_speed_1_5, 1.75f to R.drawable.ic_car_speed_1_75, 2f to R.drawable.ic_car_speed_2_0,
)

private fun skipIcon(ms: Long, back: Boolean) = when (ms) {
  10_000L -> if (back) CommandButton.ICON_SKIP_BACK_10 else CommandButton.ICON_SKIP_FORWARD_10
  15_000L -> if (back) CommandButton.ICON_SKIP_BACK_15 else CommandButton.ICON_SKIP_FORWARD_15
  30_000L -> if (back) CommandButton.ICON_SKIP_BACK_30 else CommandButton.ICON_SKIP_FORWARD_30
  else -> if (back) CommandButton.ICON_SKIP_BACK else CommandButton.ICON_SKIP_FORWARD
}
