package pl.ninozaur.audiobooks.playback

import android.content.Context
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Settings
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

/** In the car: speed, clear speech on/off, and louder in steps, each a tap; no sleep timer. */
private fun carButtons(context: Context, speed: Float, sound: Sound): List<CommandButton> {
  return listOf(
    CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.ic_speed)
      .setDisplayName(context.getString(R.string.car_speed, "%.2gx".format(speed)))
      .setSessionCommand(SessionCommand(CMD_SPEED_CYCLE, Bundle.EMPTY)).build(),
    CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.ic_equalizer)
      .setDisplayName(context.getString(R.string.car_clear_speech, context.getString(SoundOption.SPEECH.label(sound[SoundOption.SPEECH]))))
      .setSessionCommand(SessionCommand(CMD_SPEECH_TOGGLE, Bundle.EMPTY)).build(),
    CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.ic_volume_up)
      .setDisplayName(context.getString(R.string.car_louder, context.getString(SoundOption.LOUDER.label(sound[SoundOption.LOUDER]))))
      .setSessionCommand(SessionCommand(CMD_LOUDER_CYCLE, Bundle.EMPTY)).build(),
  )
}

/**
 * Skip back and forward where previous and next would be, then the sleep timer, or the car's
 * buttons while a car is connected. The notification, the lock screen and Android Auto all show
 * the system's one media session, which follows these.
 */
internal fun mediaButtons(context: Context, settings: Settings, sleepLeftMs: Long?, car: Boolean, speed: Float, sound: Sound): List<CommandButton> {
  val back = settings.skipBackMs
  val forward = settings.skipForwardMs
  return listOf(
    CommandButton.Builder(skipIcon(back, back = true)).setPlayerCommand(Player.COMMAND_SEEK_BACK)
      .setDisplayName(context.getString(R.string.back_s, (back / 1000).toInt())).setSlots(CommandButton.SLOT_BACK).build(),
    CommandButton.Builder(skipIcon(forward, back = false)).setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
      .setDisplayName(context.getString(R.string.forward_s, (forward / 1000).toInt())).setSlots(CommandButton.SLOT_FORWARD).build(),
  ) + if (car) carButtons(context, speed, sound) else listOf(sleepButton(context, sleepLeftMs))
}

private fun skipIcon(ms: Long, back: Boolean) = when (ms) {
  10_000L -> if (back) CommandButton.ICON_SKIP_BACK_10 else CommandButton.ICON_SKIP_FORWARD_10
  15_000L -> if (back) CommandButton.ICON_SKIP_BACK_15 else CommandButton.ICON_SKIP_FORWARD_15
  30_000L -> if (back) CommandButton.ICON_SKIP_BACK_30 else CommandButton.ICON_SKIP_FORWARD_30
  else -> if (back) CommandButton.ICON_SKIP_BACK else CommandButton.ICON_SKIP_FORWARD
}
