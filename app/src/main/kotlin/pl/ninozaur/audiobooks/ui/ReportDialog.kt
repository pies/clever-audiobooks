package pl.ninozaur.audiobooks.ui

import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import org.json.JSONObject
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.metadata.authors
import pl.ninozaur.audiobooks.report.BugReports
import pl.ninozaur.audiobooks.report.CrashReports

/**
 * A bug report: what happened, in the listener's words, and a list of everything else that goes
 * with it. The choices are about what's personal: the library goes only if put in, and private
 * names (books, authors, files, folders, shares) become codes if the listener asks. "Show what's sent"
 * shows the report as it will go. [crash]: the last crash's report, sent along (and done with once sent).
 */
@Composable
fun ReportDialog(crash: String?, onDone: (sent: Boolean) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var text by remember { mutableStateOf("") }
  var anonymise by remember { mutableStateOf(false) }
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
        if (toService) Text("• " + stringResource(R.string.report_item_diagnostics), style = small)
        if (crash != null) Text("• " + stringResource(R.string.report_item_crash), style = small)
        if (toService) {
          if (!Trail.enabled) Text(stringResource(R.string.report_log_off), style = small, color = dim)
          Choice(withLibrary, { withLibrary = it }, R.string.report_with_library, R.string.report_library_holds)
          Choice(anonymise, { anonymise = it }, R.string.report_anonymise, R.string.report_anonymise_holds)
          TextButton(onClick = { showing = true }) { Text(stringResource(R.string.report_show)) }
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
            CustomTabsIntent.Builder().build().launchUrl(context, CrashReports.issueUrl(text, crash))
            if (crash != null) CrashReports.dismiss(context)
            onDone(true)
            return@TextButton
          }
          sending = true
          failed = false
          scope.launch {
            val ok = BugReports.send(BugReports.build(context, text, crash, withNames = !anonymise, withLibrary = withLibrary))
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

  if (showing) SentDialog({ BugReports.build(context, text, crash, withNames = !anonymise, withLibrary = withLibrary) }) { showing = false }
}

@Composable
private fun Choice(checked: Boolean, onChange: (Boolean) -> Unit, title: Int, about: Int) {
  Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.Top) {
    Checkbox(checked = checked, onCheckedChange = onChange)
    Column(Modifier.padding(top = 12.dp)) {
      Text(stringResource(title), style = MaterialTheme.typography.bodyMedium)
      Text(stringResource(about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** The report as it will be sent, a part at a time; the logs open at their newest line. */
@Composable
private fun SentDialog(build: suspend () -> JSONObject, onClose: () -> Unit) {
  var report by remember { mutableStateOf<JSONObject?>(null) }
  LaunchedEffect(Unit) { report = build() }
  // The report's parts: the logs on their own (long), everything else together.
  val tabs = listOf(
    R.string.report_tab_report to null, R.string.report_tab_log to "log",
    R.string.report_tab_android_log to "androidLog", R.string.report_tab_library to "library",
  ).filter { (_, key) -> key == null || report?.has(key) == true }
  var tab by remember { mutableStateOf<String?>(null) }
  var lines by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(report, tab) {
    val r = report ?: return@LaunchedEffect
    lines = null
    lines = withContext(Dispatchers.Default) {
      when (tab) {
        null -> JSONObject(r.toString()).apply { remove("log"); remove("androidLog"); remove("library") }.toString(2)
        "library" -> r.getJSONArray("library").toString(2)
        else -> r.getString(tab!!)
      }.lines().dropLastWhile { it.isEmpty() }
    }
  }
  val state = rememberLazyListState()
  LaunchedEffect(lines) { lines?.let { if (it.isNotEmpty()) state.scrollToItem(if (tab == "log" || tab == "androidLog") it.size - 1 else 0) } }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.report_sent_title)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (tabs.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          tabs.forEach { (label, key) -> FilterChip(selected = key == tab, onClick = { tab = key }, label = { Text(stringResource(label)) }) }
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
