package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.R
import androidx.compose.ui.res.stringResource
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.app.TimePickerDialog
import android.os.StatFs
import android.text.format.Formatter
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
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.playback.SoundOption
import pl.ninozaur.audiobooks.playback.refreshAudio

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
        title = { Text("Settings") },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
      )
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(bottom = 24.dp)) {
      // Language: the two choices by their own names, chosen on first start from the phone's.
      val activity = context as? android.app.Activity
      val lang = remember { pl.ninozaur.audiobooks.AppLanguage.current(context) }
      Column(Modifier.padding(16.dp, 10.dp)) {
        Text(stringResource(R.string.language), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          pl.ninozaur.audiobooks.AppLanguage.CHOICES.forEach { (tag, name) ->
            FilterChip(
              selected = tag == lang,
              onClick = { if (tag != lang && activity != null) pl.ninozaur.audiobooks.AppLanguage.set(activity, tag) },
              label = { Text(name) },
            )
          }
        }
      }

      Section(stringResource(R.string.settings_library))
      LinkRow(Icons.Default.FolderOpen, "Folders and shares", "Where books come from", onSources)
      LinkRow(Icons.Default.FolderZip, "Add a book from a zip", "As bought from web stores", onImportZip)
      LinkRow(Icons.Default.BarChart, "Statistics", "Listening time, streaks, finished books", onStats)
      LinkRow(Icons.Default.VisibilityOff, "Hidden books", "Books you hid, to show again", onHidden)
      // Places, stars, statistics and settings as a file: for a new phone, or the Play Store edition.
      val scope = androidx.compose.runtime.rememberCoroutineScope()
      val exportTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
          val result = runCatching {
            val json = pl.ninozaur.audiobooks.library.Backup.export(context)
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } }
          }
          Toast.makeText(context, if (result.isSuccess) "Saved" else "Couldn't save: ${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
        }
      }
      val importFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
          val result = runCatching {
            val json = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } } ?: error("Can't read it")
            pl.ninozaur.audiobooks.library.Backup.import(context, json)
          }
          val msg = result.fold(
            { r -> "Imported: ${r.updated} books updated" + if (r.waiting > 0) "; ${r.waiting} more once their folders are scanned" else "" },
            { "Couldn't import: ${it.message}" },
          )
          Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
      }
      LinkRow(Icons.Default.Upload, "Export your places and settings", "Where you are in each book, stars, statistics, settings") {
        exportTo.launch("clever-audiobooks-${java.time.LocalDate.now()}.json")
      }
      LinkRow(Icons.Default.Download, "Import a backup", "From another phone or the other edition of the app") {
        importFrom.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
      }

      Section("Playback")
      ChipRow("Skip back", listOf(10_000L, 15_000L, 30_000L, 60_000L), skipBack, ::seconds) { skipBack = it; s.skipBackMs = it }
      ChipRow("Skip forward", listOf(10_000L, 15_000L, 30_000L, 60_000L), skipForward, ::seconds) { skipForward = it; s.skipForwardMs = it }
      SwitchRow("Smart rewind", "Step back a little after a short pause, more after a long one", smartRewind) { smartRewind = it; s.smartRewind = it }

      Section("Library sound profile", Modifier.marks("sound"))
      Text(
        "For all books, unless a book has its own profile (the Sound button on the player). Turning an option on for one book uses the level set here.",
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

      Section("Sleep timer", Modifier.marks("sleep"))
      ChipRow("Fade out over the last", listOf(0L, 10_000L, 30_000L, 60_000L, 120_000L), fade, ::seconds) { fade = it; s.sleepFadeMs = it }
      ChipRow("Then step back", listOf(0L, 10_000L, 30_000L, 60_000L), rewind, ::seconds) { rewind = it; s.sleepRewindMs = it }
      SwitchRow("Shake to start over", "Also up to a minute after it stopped", shake) { shake = it; s.shakeToExtend = it }
      SwitchRow("At night, start it by itself", "Whenever playback starts between ${clock(nightFrom)} and ${clock(nightTo)}", night) { night = it; s.nightTimer = it }
      if (night) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
          Text("From", style = MaterialTheme.typography.bodyMedium)
          TextButton(onClick = {
            TimePickerDialog(context, { _, h, m -> nightFrom = h * 60 + m; s.nightFrom = nightFrom }, nightFrom / 60, nightFrom % 60, true).show()
          }) { Text(clock(nightFrom)) }
          Spacer(Modifier.width(8.dp))
          Text("to", style = MaterialTheme.typography.bodyMedium)
          TextButton(onClick = {
            TimePickerDialog(context, { _, h, m -> nightTo = h * 60 + m; s.nightTo = nightTo }, nightTo / 60, nightTo % 60, true).show()
          }) { Text(clock(nightTo)) }
        }
      }

      Section("Downloads")
      Column(Modifier.padding(16.dp, 6.dp)) {
        Text("When a book plays from a shared folder", style = MaterialTheme.typography.bodyLarge)
        Text(
          "Downloaded books keep playing after you leave the WiFi",
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          listOf("book" to "Download the whole book", "hour" to "Download the next hour", "stream" to "Just stream it").forEach { (v, label) ->
            FilterChip(selected = fromShare == v, onClick = { fromShare = v; s.fromShare = v }, label = { Text(label) })
          }
        }
      }
      SwitchRow("Download the bedside table", "Books from the computer, on WiFi while charging", autoDownload) {
        autoDownload = it; s.autoDownload = it
        if (it) pl.ninozaur.audiobooks.library.AutoDownloadWorker.start(context)
      }
      SwitchRow("Remove finished downloads", "A week after a book is finished", removeFinished) { removeFinished = it; s.removeFinishedDownloads = it }
      val used = remember { app.importer.booksDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
      val free = remember { runCatching { StatFs(app.importer.booksDir.path).availableBytes }.getOrDefault(0L) }
      Text(
        "Downloads take ${Formatter.formatShortFileSize(context, used)}; ${Formatter.formatShortFileSize(context, free)} free.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
      )

      Section("Smart features")
      SwitchRow("Hear each book's language", "Listen to books whose language tags and lookups can't tell", language) { language = it; s.languageDetection = it }
      SwitchRow("Find spoken chapters", "Listen for “Chapter 12” in long books without chapters, while charging", whisperChapters) {
        whisperChapters = it; s.whisperChapters = it
        if (it) pl.ninozaur.audiobooks.library.WhisperChapterWorker.start(context)
      }
    }
  }
}

private fun seconds(ms: Long) = if (ms == 0L) "Off" else if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min"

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
private fun ChipRow(title: String, values: List<Long>, selected: Long, label: (Long) -> String, onPick: (Long) -> Unit) {
  Column(Modifier.padding(16.dp, 6.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Spacer(Modifier.height(4.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      values.forEach { v -> FilterChip(selected = v == selected, onClick = { onPick(v) }, label = { Text(label(v)) }) }
    }
  }
}
