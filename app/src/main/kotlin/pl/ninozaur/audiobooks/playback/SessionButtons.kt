package pl.ninozaur.audiobooks.playback

import android.content.Context
import android.os.Bundle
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
import pl.ninozaur.libs.media.CarButtons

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
private fun skipButtons(context: Context, settings: Settings): List<CommandButton> = CarButtons.skips(
  settings.skipBackMs, settings.skipForwardMs,
  context.getString(R.string.back_s, (settings.skipBackMs / 1000).toInt()), context.getString(R.string.forward_s, (settings.skipForwardMs / 1000).toInt()),
)

/** The notification and the lock screen: skips, then the sleep timer. */
internal fun phoneButtons(context: Context, settings: Settings, sleepLeftMs: Long?): List<CommandButton> =
  skipButtons(context, settings) + sleepButton(context, sleepLeftMs)

/**
 * The car: skips beside play, then (in the order the car shows them, the rest under "more") clear
 * speech and louder, which depend on the car's speakers, previous and next chapter, and speed.
 * No sleep timer.
 */
internal fun carButtons(context: Context, settings: Settings, speed: Float, sound: Sound, chapters: Boolean): List<CommandButton> =
  skipButtons(context, settings) + listOfNotNull(
    CarButtons.speech(sound[SoundOption.SPEECH],
      context.getString(R.string.car_clear_speech, context.getString(SoundOption.SPEECH.label(sound[SoundOption.SPEECH]))), CMD_SPEECH_TOGGLE),
    CarButtons.louder(sound[SoundOption.LOUDER],
      context.getString(R.string.car_louder, context.getString(SoundOption.LOUDER.label(sound[SoundOption.LOUDER]))), CMD_LOUDER_CYCLE),
    if (chapters) CarButtons.overflow(CommandButton.ICON_PREVIOUS, context.getString(R.string.previous_chapter), CMD_CHAPTER_PREVIOUS) else null,
    if (chapters) CarButtons.overflow(CommandButton.ICON_NEXT, context.getString(R.string.next_chapter), CMD_CHAPTER_NEXT) else null,
    CarButtons.speed(speed, context.getString(R.string.car_speed, "%.2gx".format(speed)), CMD_SPEED_CYCLE),
  )
