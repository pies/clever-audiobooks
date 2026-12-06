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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
import pl.ninozaur.audiobooks.Diagnostics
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

/** The parts of the diagnostics, each of which can be left out. */
private enum class ReportPart(val title: Int, val about: Int) {
  LOG(R.string.report_part_log, R.string.report_part_log_about),
  ANDROID_LOG(R.string.report_part_android_log, R.string.report_part_android_log_about),
  STATE(R.string.report_part_state, R.string.report_part_state_about),
}

/**
 * A bug report: what happened, in the listener's words, and a list of everything else that goes
 * with it. Diagnostics go unless left out (all of them, or a part), and can be looked at first; the
 * library goes only if put in. [crash]: the last crash's report,
 * sent along (and done with once sent).
 */
@Composable
fun ReportDialog(crash: String?, onDone: (sent: Boolean) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var text by remember { mutableStateOf("") }
  // Diagnostics: in unless left out (the activity log only if it's kept). The library: out unless put in.
  val available = ReportPart.entries.filter { it != ReportPart.LOG || Trail.enabled }
  var parts by remember { mutableStateOf(available.toSet()) }
  var choosing by remember { mutableStateOf(false) }
  var withLibrary by remember { mutableStateOf(false) }
  var sending by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  var showing by remember { mutableStateOf(false) }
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
        val dim = MaterialTheme.colorScheme.onSurfaceVariant
        Text("• " + stringResource(R.string.report_item_text), style = small)
        Text("• " + stringResource(R.string.report_item_about), style = small)
        if (crash != null) Text("• " + stringResource(R.string.report_item_crash), style = small)
        if (toService) {
          Text("• " + stringResource(R.string.report_item_settings), style = small)
          // Diagnostics: one box for all of it, or each part on its own.
          val all = parts.containsAll(available)
          val box = when { all -> ToggleableState.On; parts.isEmpty() -> ToggleableState.Off; else -> ToggleableState.Indeterminate }
          val toggleAll = { parts = if (all) emptySet() else available.toSet() }
          Row(Modifier.fillMaxWidth().clickable(onClick = toggleAll), verticalAlignment = Alignment.Top) {
            TriStateCheckbox(state = box, onClick = toggleAll)
            Column(Modifier.padding(top = 12.dp)) {
              Text(stringResource(R.string.report_with_diagnostics), style = MaterialTheme.typography.bodyMedium)
              Text(stringResource(R.string.report_diagnostics_holds), style = small, color = dim)
              if (!Trail.enabled) Text(stringResource(R.string.report_log_off), style = small, color = dim)
              Row {
                TextButton(onClick = { showing = true }, enabled = parts.isNotEmpty(), contentPadding = PaddingValues(end = 16.dp)) {
                  Text(stringResource(R.string.report_show))
                }
                TextButton(onClick = { choosing = !choosing }, contentPadding = PaddingValues(0.dp)) {
                  Text(stringResource(if (choosing) R.string.report_choose_done else R.string.report_choose))
                }
              }
            }
          }
          if (choosing) ReportPart.entries.forEach { part ->
            val enabled = part in available
            val toggle = { parts = if (part in parts) parts - part else parts + part }
            Row(Modifier.fillMaxWidth().padding(start = 32.dp).clickable(enabled = enabled, onClick = toggle), verticalAlignment = Alignment.Top) {
              Checkbox(checked = part in parts, onCheckedChange = { toggle() }, enabled = enabled)
              Column(Modifier.padding(top = 12.dp)) {
                Text(stringResource(part.title), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(part.about), style = small, color = dim)
              }
            }
          }
          Row(Modifier.fillMaxWidth().clickable { withLibrary = !withLibrary }, verticalAlignment = Alignment.Top) {
            Checkbox(checked = withLibrary, onCheckedChange = { withLibrary = it })
            Column(Modifier.padding(top = 12.dp)) {
              Text(stringResource(R.string.report_with_library), style = MaterialTheme.typography.bodyMedium)
              Text(stringResource(R.string.report_library_holds), style = small, color = dim)
            }
          }
          Text(stringResource(R.string.report_kept), style = small, color = dim)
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
            val ok = BugReports.send(
              context, text, crash,
              includeLog = ReportPart.LOG in parts, includeAndroidLog = ReportPart.ANDROID_LOG in parts,
              includeState = ReportPart.STATE in parts, includeLibrary = withLibrary,
            )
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

  if (showing) DiagnosticsDialog(ReportPart.entries.filter { it in parts }) { showing = false }
}

/** The diagnostics as they would be sent, a part at a time; the logs open at their newest line. */
@Composable
private fun DiagnosticsDialog(parts: List<ReportPart>, onClose: () -> Unit) {
  val context = LocalContext.current
  var part by remember { mutableStateOf(parts.first()) }
  var lines by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(part) {
    lines = null
    lines = withContext(Dispatchers.IO) {
      when (part) {
        ReportPart.LOG -> Trail.read()
        ReportPart.ANDROID_LOG -> Diagnostics.logcat()
        ReportPart.STATE -> Diagnostics.state(context).toString(2)
      }.lines().dropLastWhile { it.isEmpty() }
    }
  }
  val state = rememberLazyListState()
  LaunchedEffect(lines) { lines?.let { if (it.isNotEmpty()) state.scrollToItem(if (part == ReportPart.STATE) 0 else it.size - 1) } }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.report_diagnostics_title)) },
    text = {
      Column {
        if (parts.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          parts.forEach { p -> FilterChip(selected = p == part, onClick = { part = p }, label = { Text(stringResource(p.title)) }) }
        }
        val l = lines
        when {
          l == null -> Text("…")
          l.isEmpty() -> Text(stringResource(R.string.report_log_empty))
          else -> LazyColumn(state = state, modifier = Modifier.heightIn(max = 480.dp)) {
            items(l) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp) }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
  )
}
