package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.playback.Sound
import pl.ninozaur.audiobooks.playback.SoundOption
import pl.ninozaur.audiobooks.playback.setBookSound

/**
 * One sound option: its name, on/off, and − / + for its level (where it has levels). The level
 * shows even when it's off: that's what turning it on gives.
 */
@Composable
fun SoundOptionRow(o: SoundOption, on: Boolean, level: Int, onOn: (Boolean) -> Unit, onLevel: (Int) -> Unit) {
  Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(stringResource(o.title), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(o.about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Spacer(Modifier.width(8.dp))
      Switch(checked = on, onCheckedChange = onOn)
    }
    if (o.max > 1) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onLevel(level - 1) }, enabled = level > 1) { Icon(Icons.Default.Remove, stringResource(R.string.less)) }
        Text(
          stringResource(o.label(level)),
          style = MaterialTheme.typography.labelLarge,
          color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
          modifier = Modifier.width(72.dp),
        )
        IconButton(onClick = { onLevel(level + 1) }, enabled = level < o.max) { Icon(Icons.Default.Add, stringResource(R.string.more)) }
      }
    }
  }
}

/** Short summary of what's on: "Speech · +6 dB · Even", or "Sound" when nothing is. */
@Composable
fun soundSummary(sound: Sound): String = SoundOption.entries.filter { sound[it] > 0 }.map { o ->
  when (o) {
    SoundOption.SPEECH -> stringResource(R.string.sound_short_speech)
    SoundOption.LOUDER -> stringResource(o.label(sound[o]))
    SoundOption.EVEN -> stringResource(R.string.sound_short_even)
    SoundOption.SKIP -> stringResource(R.string.sound_short_skip)
  }
}.joinToString(" · ").ifEmpty { stringResource(R.string.sound) }

/** Whether two sounds have the same level for every option (an absent option is off). */
private fun same(a: Sound, b: Sound) = SoundOption.entries.all { a[it] == b[it] }

/**
 * The current book's sound: each option on or off, stronger or weaker; or back to the defaults.
 *
 * A change shows at once: the dialog keeps its own copy, sends the change to the player, and ignores
 * the player's reports until one confirms it (or 3 s pass). A quick second tap then builds on what
 * is shown, instead of on a state the player hasn't reported yet.
 */
@Composable
fun SoundDialog(controller: MediaController?, sound: Sound, own: Boolean, onDismiss: () -> Unit, onSettings: () -> Unit) {
  val s = LocalContext.current.app.settings
  var shown by remember { mutableStateOf(sound) }
  var sent by remember { mutableStateOf<Sound?>(null) }
  val reported by rememberUpdatedState(sound)
  LaunchedEffect(sound) {
    val waiting = sent
    if (waiting == null || same(sound, waiting)) {
      shown = sound
      sent = null
    }
  }
  LaunchedEffect(sent) {
    if (sent != null) {
      delay(3_000)
      shown = reported // never confirmed: show what the player has
      sent = null
    }
  }
  fun change(to: Sound?) {
    val now = to ?: Sound.defaults(s)
    shown = now
    sent = now
    controller?.setBookSound(to)
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(if (own) R.string.sound_book_profile else R.string.sound_library_profile)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SoundOption.entries.forEach { o ->
          val on = shown[o] > 0
          SoundOptionRow(
            o, on, if (on) shown[o] else s.soundLevel(o),
            onOn = { change(shown.with(o, if (it) s.soundLevel(o) else 0)) },
            onLevel = { change(shown.with(o, it)) },
          )
        }
        val before = stringResource(if (own) R.string.sound_own_before else R.string.sound_all_before)
        val inSettings = stringResource(R.string.in_settings)
        val after = stringResource(if (own) R.string.sound_own_after else R.string.sound_all_after)
        Text(
          buildAnnotatedString {
            append(before)
            val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
            withLink(LinkAnnotation.Clickable("settings", link) { onDismiss(); onSettings() }) { append(inSettings) }
            append(after)
          },
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
    dismissButton = if (own) ({ TextButton(onClick = { change(null) }) { Text(stringResource(R.string.sound_use_library)) } }) else null,
  )
}
