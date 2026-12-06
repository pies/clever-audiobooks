package pl.ninozaur.audiobooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.ninozaur.audiobooks.BugReports
import pl.ninozaur.audiobooks.CrashReports
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Trail

/**
 * A bug report: what happened, in the listener's words, and a list of everything else that goes
 * with it. The activity log can be left out, and looked at first. [crash]: the last crash's report,
 * sent along (and done with once sent).
 */
@Composable
fun ReportDialog(crash: String?, onDone: (sent: Boolean) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var text by remember { mutableStateOf("") }
  var withLog by remember { mutableStateOf(Trail.enabled) }
  var withLibrary by remember { mutableStateOf(false) }
  var sending by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  var showLog by remember { mutableStateOf(false) }
  val toService = BugReports.toService

  AlertDialog(
    onDismissRequest = { if (!sending) onDone(false) },
    title = { Text(stringResource(if (crash != null) R.string.report_crash_title else R.string.report_title)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = text, onValueChange = { text = it },
          label = { Text(stringResource(R.string.report_what)) },
          placeholder = { Text(stringResource(R.string.report_what_hint)) },
          minLines = 4, modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(if (toService) R.string.report_sent_to else R.string.report_sent_github), style = MaterialTheme.typography.bodyMedium)
        val small = MaterialTheme.typography.bodySmall
        Text("• " + stringResource(R.string.report_item_text), style = small)
        Text("• " + stringResource(R.string.report_item_about), style = small)
        if (crash != null) Text("• " + stringResource(R.string.report_item_crash), style = small)
        if (toService) {
          Text("• " + stringResource(R.string.report_item_settings), style = small)
          Row(
            Modifier.fillMaxWidth().clickable(enabled = Trail.enabled) { withLog = !withLog },
            verticalAlignment = Alignment.Top,
          ) {
            Checkbox(checked = withLog, onCheckedChange = { withLog = it }, enabled = Trail.enabled)
            Column(Modifier.padding(top = 12.dp)) {
              Text(stringResource(R.string.report_with_log), style = MaterialTheme.typography.bodyMedium)
              Text(
                stringResource(if (Trail.enabled) R.string.report_log_holds else R.string.report_log_off),
                style = small, color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              if (Trail.enabled) TextButton(onClick = { showLog = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text(stringResource(R.string.report_show_log))
              }
            }
          }
          Row(Modifier.fillMaxWidth().clickable { withLibrary = !withLibrary }, verticalAlignment = Alignment.Top) {
            Checkbox(checked = withLibrary, onCheckedChange = { withLibrary = it })
            Column(Modifier.padding(top = 12.dp)) {
              Text(stringResource(R.string.report_with_library), style = MaterialTheme.typography.bodyMedium)
              Text(stringResource(R.string.report_library_holds), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
          }
          Text(stringResource(R.string.report_kept), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (failed) Text(stringResource(R.string.report_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
      }
    },
    confirmButton = {
      TextButton(
        enabled = !sending && (text.isNotBlank() || crash != null),
        onClick = {
          if (!toService) {
            androidx.browser.customtabs.CustomTabsIntent.Builder().build().launchUrl(context, CrashReports.issueUrl(text, crash))
            if (crash != null) CrashReports.dismiss(context)
            onDone(true)
            return@TextButton
          }
          sending = true
          failed = false
          scope.launch {
            val ok = BugReports.send(context, text, crash, withLog, withLibrary)
            sending = false
            if (ok) {
              if (crash != null) CrashReports.dismiss(context)
              onDone(true)
            } else failed = true
          }
        },
      ) { Text(stringResource(if (sending) R.string.report_sending else R.string.report_send)) }
    },
    dismissButton = { TextButton(enabled = !sending, onClick = { onDone(false) }) { Text(stringResource(android.R.string.cancel)) } },
  )

  if (showLog) LogDialog { showLog = false }
}

/** The activity log as it would be sent, newest at the bottom (scrolled there). */
@Composable
private fun LogDialog(onClose: () -> Unit) {
  var lines by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(Unit) { lines = withContext(Dispatchers.IO) { Trail.read().lines().dropLastWhile { it.isEmpty() } } }
  val state = rememberLazyListState()
  LaunchedEffect(lines) { lines?.let { if (it.isNotEmpty()) state.scrollToItem(it.size - 1) } }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.report_log_title)) },
    text = {
      val l = lines
      when {
        l == null -> Text("…")
        l.isEmpty() -> Text(stringResource(R.string.report_log_empty))
        else -> LazyColumn(state = state, modifier = Modifier.heightIn(max = 480.dp)) {
          items(l) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp) }
        }
      }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
  )
}
