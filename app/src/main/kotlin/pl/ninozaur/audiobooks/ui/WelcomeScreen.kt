package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.library.LibraryScanWorker

import android.Manifest
import android.app.Activity
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.ninozaur.audiobooks.AppLanguage
import pl.ninozaur.audiobooks.BuildConfig
import pl.ninozaur.audiobooks.remote.lanAllowed
import pl.ninozaur.audiobooks.remote.needsLanAccess
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.library.Backup

/**
 * The first start: the language, where books come from, and what the app does by itself
 * (what goes online, what stays on the phone). Notifications are asked for at the end, with a
 * reason, rather than as soon as the app opens.
 *
 * [onSharedFolder] leaves the guide for the shared-folder screen (the guide counts as seen), which
 * comes back to the folders page ([startPage] 1), so more folders can be added there.
 */
@Composable
fun WelcomeScreen(onDone: () -> Unit, onSharedFolder: () -> Unit, startPage: Int = 0) {
  val context = LocalContext.current
  val activity = context as? Activity
  val scope = rememberCoroutineScope()
  var page by rememberSaveable { mutableIntStateOf(startPage) }
  // The folders added so far: listed on the folders page, which stays open for more.
  var sources by remember { mutableStateOf(context.app.settings.sources) }
  fun finish() {
    context.app.settings.welcomed = true
    onDone()
  }
  // At the end: notifications, and the local network if an imported backup brought shares (Android 17).
  val askAtEnd = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
    if (granted[Manifest.permission.ACCESS_LOCAL_NETWORK] == true) context.lanAllowed()
    finish()
  }
  fun askAndFinish() {
    val ask = buildList {
      if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
      if (context.needsLanAccess()) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    if (ask.isEmpty()) finish() else askAtEnd.launch(ask.toTypedArray())
  }
  val pickFolder = rememberFolderPicker { sources = context.app.settings.sources }
  val importFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    uri ?: return@rememberLauncherForActivityResult
    scope.launch {
      val result = runCatching {
        val json = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } } ?: error(context.getString(R.string.cannot_read))
        Backup.import(context, json)
      }
      result.onFailure { Toast.makeText(context, context.getString(R.string.could_not_import, it.message ?: ""), Toast.LENGTH_LONG).show() }
      // The backup's settings may include folders: their books are scanned and placed.
      if (result.isSuccess) { LibraryScanWorker.start(context); sources = context.app.settings.sources }
    }
  }

  Column(
    Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Spacer(Modifier.height(24.dp))
    when (page) {
      0 -> {
        Icon(Icons.Default.AutoStories, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.welcome_text), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.language), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        val lang = remember { AppLanguage.current(context) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          AppLanguage.CHOICES.forEach { (tag, name) ->
            FilterChip(selected = tag == lang, onClick = { if (tag != lang && activity != null) AppLanguage.set(activity, tag) }, label = { Text(name) })
          }
        }
        Spacer(Modifier.weight(1f))
        Button(onClick = { page = 1 }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.next)) }
      }
      1 -> {
        Text(stringResource(R.string.welcome_books_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.welcome_books_text), style = MaterialTheme.typography.bodyLarge)
        if (sources.isNotEmpty()) {
          Text(stringResource(R.string.welcome_added), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
          sources.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(if (s.isRemote) Icons.Default.Computer else Icons.Default.PhoneAndroid, null, Modifier.padding(end = 16.dp), tint = MaterialTheme.colorScheme.primary)
              Column {
                Text(s.name, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(if (s.isRemote) R.string.shared_folder else R.string.phone_folder), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
        }
        Choice(Icons.Default.PhoneAndroid, stringResource(R.string.add_phone_folder), stringResource(R.string.welcome_phone_folder_sub)) { pickFolder() }
        Choice(Icons.Default.Computer, stringResource(R.string.add_shared_folder), stringResource(R.string.welcome_shared_folder_sub)) {
          context.app.settings.welcomed = true
          onSharedFolder()
        }
        Choice(Icons.Default.Download, stringResource(R.string.import_backup), stringResource(R.string.welcome_import_sub)) {
          importFrom.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        }
        Spacer(Modifier.weight(1f))
        if (sources.isNotEmpty()) Button(onClick = { page = 2 }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.welcome_continue)) }
        else TextButton(onClick = { page = 2 }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.later)) }
      }
      else -> {
        Text(stringResource(R.string.welcome_by_itself_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.welcome_online), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.welcome_on_phone), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.welcome_settings_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Sideloaded copies only show in Android Auto with its "Unknown sources" setting.
        if (BuildConfig.SHOPS) Text(stringResource(R.string.welcome_car), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (Build.VERSION.SDK_INT >= 33) Text(stringResource(R.string.welcome_notifications), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Button(
          onClick = { askAndFinish() },
          modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.welcome_start)) }
      }
    }
  }
}

@Composable
private fun Choice(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
  OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(icon, null, Modifier.padding(end = 16.dp))
      Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(subtitle, style = MaterialTheme.typography.bodySmall)
      }
    }
  }
}
