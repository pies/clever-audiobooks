package pl.ninozaur.audiobooks.playback

import androidx.media3.common.Player

// Names for the player's states and events, for the activity log.

internal fun logTime(ms: Long): String = if (ms < 0) "?" else "%d:%02d:%02d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60)

internal fun stateName(state: Int) = when (state) {
  Player.STATE_IDLE -> "idle"; Player.STATE_BUFFERING -> "buffering"; Player.STATE_READY -> "ready"; Player.STATE_ENDED -> "ended"; else -> "$state"
}

internal fun playWhenReadyReason(r: Int) = when (r) {
  Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "asked"
  Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "audio focus lost"
  Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "headphones out"
  Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote"
  Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "end of file"
  Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "suppressed too long"
  else -> "reason $r"
}

internal fun transitionReason(r: Int) = when (r) {
  Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeat"
  Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "next file"
  Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "seek"
  Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "loaded"
  else -> "reason $r"
}

internal fun commandName(c: Int) = when (c) {
  Player.COMMAND_PLAY_PAUSE -> "play/pause"; Player.COMMAND_PREPARE -> "prepare"; Player.COMMAND_STOP -> "stop"
  Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> "seek"; Player.COMMAND_SEEK_TO_MEDIA_ITEM -> "seek to file"
  Player.COMMAND_SEEK_BACK -> "back"; Player.COMMAND_SEEK_FORWARD -> "forward"
  Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> "next"
  Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> "previous"
  Player.COMMAND_SET_SPEED_AND_PITCH -> "speed"; Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS -> "set book"
  Player.COMMAND_SET_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS -> "volume"
  Player.COMMAND_RELEASE -> "release"
  else -> "command $c"
}
