package pl.ninozaur.audiobooks.ui

import android.app.Activity
import android.app.TimePickerDialog
import android.net.Uri
import android.os.StatFs
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.ninozaur.audiobooks.AppLanguage
import pl.ninozaur.audiobooks.BuildConfig
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.chapters.WhisperChapterWorker
import pl.ninozaur.audiobooks.library.AutoDownloadWorker
import pl.ninozaur.audiobooks.playback.SoundOption
import pl.ninozaur.audiobooks.playback.refreshAudio
import pl.ninozaur.audiobooks.report.BugReports
import pl.ninozaur.audiobooks.report.CrashReports
import pl.ninozaur.audiobooks.sync.Backup
import pl.ninozaur.audiobooks.sync.Drive
import pl.ninozaur.audiobooks.sync.Sync
import java.time.LocalDate

/**
 * Everything that isn't needed while listening: where books come from, how playback behaves, the
 * sleep timer's details, downloads, and the smart features. Changes apply at once.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  controller: MediaController?,
  scrollTo: String? = null,
  onBack: () -> Unit,
  onSources: () -> Unit,
  onImportZip: () -> Unit,
  onStats: () -> Unit,
  onHidden: () -> Unit,
) {
  val context = LocalContext.current
  val s = context.app.settings
  // Local copies, so the screen redraws on change; each change is saved straight away.
  var skipBack by remember { mutableLongStateOf(s.skipBackMs) }
  var skipForward by remember { mutableLongStateOf(s.skipForwardMs) }
  var smartRewind by remember { mutableStateOf(s.smartRewind) }
  var soundOn by remember { mutableStateOf(SoundOption.entries.associateWith { s.soundOn(it) }) }
  var soundLevel by remember { mutableStateOf(SoundOption.entries.associateWith { s.soundLevel(it) }) }
  var fade by remember { mutableLongStateOf(s.sleepFadeMs) }
  var rewind by remember { mutableLongStateOf(s.sleepRewindMs) }
  var shake by remember { mutableStateOf(s.shakeToExtend) }
  var night by remember { mutableStateOf(s.nightTimer) }
  var nightFrom by remember { mutableIntStateOf(s.nightFrom) }
  var nightTo by remember { mutableIntStateOf(s.nightTo) }
  var autoDownload by remember { mutableStateOf(s.autoDownload) }
  var removeFinished by remember { mutableStateOf(s.removeFinishedDownloads) }
  var fromShare by remember { mutableStateOf(s.fromShare) }
  var language by remember { mutableStateOf(s.languageDetection) }
  var whisperChapters by remember { mutableStateOf(s.whisperChapters) }
  val app = context.app
  val scroll = rememberScrollState()
  // Where each section starts, to open at the one asked for ([scrollTo]: "sleep" or "sound").
  var sectionY by remember { mutableStateOf(mapOf<String, Int>()) }
  var scrolled by remember { mutableStateOf(false) }
  LaunchedEffect(sectionY) {
    val y = sectionY[scrollTo ?: return@LaunchedEffect] ?: return@LaunchedEffect
    if (!scrolled) { scrolled = true; scroll.scrollTo(y) }
  }
  fun Modifier.marks(key: String) = onGloballyPositioned { sectionY = sectionY + (key to it.positionInParent().y.toInt()) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.settings)) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
      )
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(bottom = 24.dp)) {
      // Language: the two choices by their own names, chosen on first start from the phone's.
      val activity = context as? Activity
      val lang = remember { AppLanguage.current(context) }
      Column(Modifier.padding(16.dp, 10.dp)) {
        Text(stringResource(R.string.language), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          AppLanguage.CHOICES.forEach { (tag, name) ->
            FilterChip(
              selected = tag == lang,
              onClick = { if (tag != lang && activity != null) AppLanguage.set(activity, tag) },
              label = { Text(name) },
            )
          }
        }
      }

      Section(stringResource(R.string.settings_library))
      LinkRow(Icons.Default.FolderOpen, stringResource(R.string.settings_sources), stringResource(R.string.settings_sources_sub), onSources)
      LinkRow(Icons.Default.FolderZip, stringResource(R.string.settings_zip), stringResource(R.string.settings_zip_sub), onImportZip)
      LinkRow(Icons.Default.Insights, stringResource(R.string.statistics), stringResource(R.string.settings_stats_sub), onStats)
      LinkRow(Icons.Default.VisibilityOff, stringResource(R.string.hidden_books), stringResource(R.string.settings_hidden_sub), onHidden)
      // Places, stars, statistics and settings as a file: for a new phone, or the Play Store edition.
      val scope = rememberCoroutineScope()
      val exportTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
          val result = runCatching {
            val json = Backup.export(context)
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } }
          }
          Toast.makeText(context, if (result.isSuccess) context.getString(R.string.saved) else context.getString(R.string.could_not_save, result.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
        }
      }
      val importFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
          val result = runCatching {
            val json = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } } ?: error(context.getString(R.string.cannot_read))
            Backup.import(context, json)
          }
          val msg = result.fold(
            { r -> context.resources.getQuantityString(R.plurals.imported_updated, r.updated, r.updated) + if (r.waiting > 0) context.resources.getQuantityString(R.plurals.imported_waiting, r.waiting, r.waiting) else "" },
            { context.getString(R.string.could_not_import, it.message ?: "") },
          )
          Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
      }
      LinkRow(Icons.Default.Upload, stringResource(R.string.export_backup), stringResource(R.string.export_backup_sub)) {
        exportTo.launch("clever-audiobooks-${LocalDate.now()}.json")
      }
      LinkRow(Icons.Default.Download, stringResource(R.string.import_backup), stringResource(R.string.import_backup_sub)) {
        importFrom.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
      }
      SyncRow()

      Section(stringResource(R.string.settings_playback))
      ChipRow(stringResource(R.string.skip_back), listOf(10_000L, 15_000L, 30_000L, 60_000L), skipBack, ::seconds) { skipBack = it; s.skipBackMs = it }
      ChipRow(stringResource(R.string.skip_forward), listOf(10_000L, 15_000L, 30_000L, 60_000L), skipForward, ::seconds) { skipForward = it; s.skipForwardMs = it }
      SwitchRow(stringResource(R.string.smart_rewind), stringResource(R.string.smart_rewind_sub), smartRewind) { smartRewind = it; s.smartRewind = it }

      Section(stringResource(R.string.sound_library_profile), Modifier.marks("sound"))
      Text(
        stringResource(R.string.sound_settings_about),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
      )
      SoundOption.entries.forEach { o ->
        Column(Modifier.padding(horizontal = 16.dp)) {
          SoundOptionRow(
            o, soundOn[o] == true, soundLevel[o] ?: 1,
            onOn = { soundOn = soundOn + (o to it); s.setSoundOn(o, it); controller?.refreshAudio() },
            onLevel = { l -> soundLevel = soundLevel + (o to l); s.setSoundLevel(o, l); controller?.refreshAudio() },
          )
        }
      }

      Section(stringResource(R.string.sleep_timer), Modifier.marks("sleep"))
      ChipRow(stringResource(R.string.fade_over), listOf(0L, 10_000L, 30_000L, 60_000L, 120_000L), fade, ::seconds) { fade = it; s.sleepFadeMs = it }
      ChipRow(stringResource(R.string.then_step_back), listOf(0L, 10_000L, 30_000L, 60_000L), rewind, ::seconds) { rewind = it; s.sleepRewindMs = it }
      SwitchRow(stringResource(R.string.shake), stringResource(R.string.shake_sub), shake) { shake = it; s.shakeToExtend = it }
      SwitchRow(stringResource(R.string.night_timer), stringResource(R.string.night_timer_sub, clock(nightFrom), clock(nightTo)), night) { night = it; s.nightTimer = it }
      if (night) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(stringResource(R.string.from), style = MaterialTheme.typography.bodyMedium)
          TextButton(onClick = {
            TimePickerDialog(context, { _, h, m -> nightFrom = h * 60 + m; s.nightFrom = nightFrom }, nightFrom / 60, nightFrom % 60, true).show()
          }) { Text(clock(nightFrom)) }
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.to), style = MaterialTheme.typography.bodyMedium)
          TextButton(onClick = {
            TimePickerDialog(context, { _, h, m -> nightTo = h * 60 + m; s.nightTo = nightTo }, nightTo / 60, nightTo % 60, true).show()
          }) { Text(clock(nightTo)) }
        }
      }

      Section(stringResource(R.string.settings_downloads))
      Column(Modifier.padding(16.dp, 6.dp)) {
        Text(stringResource(R.string.from_share_title), style = MaterialTheme.typography.bodyLarge)
        Text(
          stringResource(R.string.from_share_about),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          listOf("book" to stringResource(R.string.from_share_book), "hour" to stringResource(R.string.from_share_hour), "stream" to stringResource(R.string.from_share_stream)).forEach { (v, label) ->
            FilterChip(selected = fromShare == v, onClick = { fromShare = v; s.fromShare = v }, label = { Text(label) })
          }
        }
      }
      SwitchRow(stringResource(R.string.auto_download), stringResource(R.string.auto_download_sub), autoDownload) {
        autoDownload = it; s.autoDownload = it
        if (it) AutoDownloadWorker.start(context)
      }
      SwitchRow(stringResource(R.string.remove_finished), stringResource(R.string.remove_finished_sub), removeFinished) { removeFinished = it; s.removeFinishedDownloads = it }
      val used = remember { app.downloads.booksDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
      val free = remember { runCatching { StatFs(app.downloads.booksDir.path).availableBytes }.getOrDefault(0L) }
      Text(
        stringResource(R.string.downloads_space, Formatter.formatShortFileSize(context, used), Formatter.formatShortFileSize(context, free)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
      )

      Section(stringResource(R.string.settings_smart))
      SwitchRow(stringResource(R.string.detect_language), stringResource(R.string.detect_language_sub), language) { language = it; s.languageDetection = it }
      SwitchRow(stringResource(R.string.spoken_chapters), stringResource(R.string.spoken_chapters_sub), whisperChapters) {
        whisperChapters = it; s.whisperChapters = it
        if (it) WhisperChapterWorker.start(context)
      }

      Section(stringResource(R.string.settings_about))
      fun open(url: String) = CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
      var reporting by remember { mutableStateOf(false) }
      LinkRow(Icons.Default.BugReport, stringResource(R.string.settings_report), stringResource(R.string.settings_report_sub)) { reporting = true }
      if (reporting) {
        val crash by CrashReports.last.collectAsState()
        val sent = stringResource(R.string.report_sent)
        ReportDialog(crash) { ok ->
          reporting = false
          if (ok && BugReports.toService) Toast.makeText(context, sent, Toast.LENGTH_SHORT).show()
        }
      }
      var activityLog by remember { mutableStateOf(s.activityLog) }
      SwitchRow(stringResource(R.string.activity_log), stringResource(R.string.activity_log_sub), activityLog) {
        activityLog = it; s.activityLog = it; Trail.setEnabled(it)
      }
      LinkRow(Icons.Default.Info, stringResource(R.string.privacy_policy), stringResource(R.string.privacy_policy_sub)) {
        open("https://github.com/pies/clever-audiobooks/blob/main/PRIVACY.md")
      }
      LinkRow(Icons.Default.Info, stringResource(R.string.source_code), stringResource(R.string.source_code_sub)) {
        open("https://github.com/pies/clever-audiobooks")
      }
      Text(
        stringResource(R.string.version, BuildConfig.VERSION_NAME),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
      )
    }
  }
}

@Composable
private fun seconds(ms: Long) = if (ms == 0L) stringResource(R.string.off) else if (ms < 60_000) stringResource(R.string.seconds_short, (ms / 1000).toInt()) else stringResource(R.string.minutes_short, (ms / 60_000).toInt())

private fun clock(minutes: Int) = "%d:%02d".format(minutes / 60, minutes % 60)

@Composable
private fun Section(title: String, modifier: Modifier = Modifier) {
  HorizontalDivider(modifier.padding(top = 12.dp))
  Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp))
}

@Composable
private fun LinkRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
  Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.width(12.dp))
    Switch(checked = checked, onCheckedChange = onChange)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(title: String, values: List<Long>, selected: Long, label: @Composable (Long) -> String, onPick: (Long) -> Unit) {
  Column(Modifier.padding(16.dp, 6.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Spacer(Modifier.height(4.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      values.forEach { v -> FilterChip(selected = v == selected, onClick = { onPick(v) }, label = { Text(label(v)) }) }
    }
  }
}

/** Sync between devices: off (tap to sign in), or on (tap for sync now / stop). */
@Composable
private fun SyncRow() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val status by Sync.status.collectAsState()
  var asking by remember { mutableStateOf(false) }
  fun failed(e: Throwable) = Toast.makeText(context, context.getString(R.string.could_not_sign_in, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
  val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
    runCatching { Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(r.data) }
      .onSuccess { res -> res.accessToken?.let { t -> scope.launch { Sync.turnOn(context, t) } } }
      .onFailure(::failed)
  }
  fun startSignIn() {
    scope.launch {
      runCatching { Drive.authorize(context, null) }
        .onSuccess { res ->
          val pending = res.pendingIntent
          if (res.hasResolution() && pending != null) signIn.launch(IntentSenderRequest.Builder(pending.intentSender).build())
          else res.accessToken?.let { Sync.turnOn(context, it) }
        }
        .onFailure(::failed)
    }
  }
  val subtitle = when {
    !status.on -> stringResource(R.string.sync_off_sub)
    status.signInNeeded -> stringResource(R.string.sync_sign_in_again)
    else -> {
      val whenText = if (status.syncedAt == 0L) stringResource(R.string.sync_never)
        else stringResource(R.string.sync_last, DateUtils.getRelativeTimeSpanString(status.syncedAt).toString())
      val line = status.account?.let { stringResource(R.string.sync_on_sub, it, whenText) } ?: stringResource(R.string.sync_on_sub_plain, whenText)
      status.problem?.let { line + "\n" + stringResource(R.string.sync_problem, it) } ?: line
    }
  }
  LinkRow(Icons.Default.Sync, stringResource(R.string.sync_title), subtitle) {
    when {
      !status.on || status.signInNeeded -> startSignIn()
      else -> asking = true
    }
  }
  if (asking) {
    AlertDialog(
      onDismissRequest = { asking = false },
      title = { Text(stringResource(R.string.sync_title)) },
      text = {
        Column {
          Text(stringResource(R.string.sync_what))
          Spacer(Modifier.height(8.dp))
          Text(stringResource(R.string.sync_stop_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      },
      confirmButton = {
        TextButton(onClick = { asking = false; Sync.soon(context, 0) }) { Text(stringResource(R.string.sync_now)) }
      },
      dismissButton = {
        TextButton(onClick = { asking = false; scope.launch { Sync.turnOff(context) } }) { Text(stringResource(R.string.sync_stop)) }
      },
    )
  }
}
