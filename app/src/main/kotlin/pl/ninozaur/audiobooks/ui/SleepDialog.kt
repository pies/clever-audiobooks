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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.playback.SleepTimer

private val DURATIONS = listOf(5, 10, 15, 20, 30, 45, 60, 90).map { it * 60_000L } + SleepTimer.END_OF_CHAPTER
private val FADES = listOf(0L, 10_000L, 30_000L, 60_000L, 120_000L)
private val REWINDS = listOf(0L, 10_000L, 30_000L, 60_000L)

@Composable
private fun label(ms: Long) = when {
  ms == SleepTimer.END_OF_CHAPTER -> stringResource(R.string.sleep_end_of_chapter)
  ms == 0L -> stringResource(R.string.off)
  ms < 60_000 -> stringResource(R.string.seconds_short, (ms / 1000).toInt())
  else -> stringResource(R.string.minutes_short, (ms / 60_000).toInt())
}

/** Choose a sleep timer, or turn it off. How it fades, steps back and reacts to shaking is in Settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepDialog(leftMs: Long?, onSet: (Long) -> Unit, onOff: () -> Unit, onDismiss: () -> Unit, onSettings: () -> Unit) {
  val settings = LocalContext.current.app.settings
  val last = settings.sleepDurationMs

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (leftMs != null) stringResource(R.string.sleep_in, formatTime(leftMs)) else stringResource(R.string.sleep_timer)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          DURATIONS.forEach { d ->
            FilterChip(
              selected = d == last && leftMs != null,
              onClick = {
                onSet(d)
                onDismiss()
              },
              label = { Text(label(d)) },
            )
          }
        }
        val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
        val before = stringResource(R.string.sleep_settings_before)
        val inSettings = stringResource(R.string.in_settings)
        val after = stringResource(R.string.sleep_settings_after)
        Text(
          buildAnnotatedString {
            append(before)
            withLink(LinkAnnotation.Clickable("settings", link) { onDismiss(); onSettings() }) { append(inSettings) }
            append(after)
          },
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    dismissButton = if (leftMs != null) ({ TextButton(onClick = { onOff(); onDismiss() }) { Text(stringResource(R.string.turn_off)) } }) else null,
  )
}
