package pl.ninozaur.audiobooks.ui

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
        Text(o.title, style = MaterialTheme.typography.bodyLarge)
        Text(o.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Spacer(Modifier.width(8.dp))
      Switch(checked = on, onCheckedChange = onOn)
    }
    if (o.max > 1) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onLevel(level - 1) }, enabled = level > 1) { Icon(Icons.Default.Remove, "Less") }
        Text(
          o.label(level),
          style = MaterialTheme.typography.labelLarge,
          color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
          modifier = Modifier.width(72.dp),
        )
        IconButton(onClick = { onLevel(level + 1) }, enabled = level < o.max) { Icon(Icons.Default.Add, "More") }
      }
    }
  }
}

/** Short summary of what's on: "Speech · +6 dB · Even", or "Sound" when nothing is. */
fun soundSummary(sound: Sound): String = SoundOption.entries.filter { sound[it] > 0 }.joinToString(" · ") { o ->
  when (o) {
    SoundOption.SPEECH -> "Speech"
    SoundOption.LOUDER -> o.label(sound[o])
    SoundOption.EVEN -> "Even"
    SoundOption.SKIP -> "Skip"
  }
}.ifEmpty { "Sound" }

/** The current book's sound: each option on or off, stronger or weaker; or back to the defaults. */
@Composable
fun SoundDialog(controller: MediaController?, sound: Sound, own: Boolean, onDismiss: () -> Unit, onSettings: () -> Unit) {
  val s = LocalContext.current.app.settings
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (own) "Book sound profile" else "Library sound profile") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SoundOption.entries.forEach { o ->
          val on = sound[o] > 0
          SoundOptionRow(
            o, on, if (on) sound[o] else s.soundLevel(o),
            onOn = { controller?.setBookSound(sound.with(o, if (it) s.soundLevel(o) else 0)) },
            onLevel = { controller?.setBookSound(sound.with(o, it)) },
          )
        }
        Text(
          buildAnnotatedString {
            if (own) append("Only this book uses it. The library profile is ") else append("All books use it; change it ")
            val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
            withLink(LinkAnnotation.Clickable("settings", link) { onDismiss(); onSettings() }) { append("in Settings") }
            append(if (own) "." else ". Changing it here gives this book its own.")
          },
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    dismissButton = if (own) ({ TextButton(onClick = { controller?.setBookSound(null) }) { Text("Use library profile") } }) else null,
  )
}
