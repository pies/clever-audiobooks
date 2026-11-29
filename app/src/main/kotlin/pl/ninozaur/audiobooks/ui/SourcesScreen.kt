package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.collectAsState
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.Source
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.needsAccess
import androidx.compose.foundation.clickable
import pl.ninozaur.audiobooks.library.LibraryScanWorker

/** Lets the user pick a phone folder; adds it as a library source with read and write access. */
@Composable
fun rememberFolderPicker(onAdded: (Source) -> Unit = {}): () -> Unit {
  val context = LocalContext.current
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
    if (uri != null) {
      // Write access lets zips be unpacked into the folder.
      context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
      val name = DocumentFile.fromTreeUri(context, uri)?.name ?: context.getString(R.string.phone_folder)
      val source = Source(uri.toString(), name)
      context.app.settings.addSource(source)
      LibraryScanWorker.start(context, source.uri)
      onAdded(source)
    }
  }
  return { launcher.launch(null) }
}

/** The phone folders and shared folders the library lists books from. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(onBack: () -> Unit, onAddShare: () -> Unit) {
  val context = LocalContext.current
  val settings = context.app.settings
  val scope = rememberCoroutineScope()
  var sources by remember { mutableStateOf(settings.sources) }
  var libraryFolder by remember { mutableStateOf(settings.libraryFolder) }
  var editing by remember { mutableStateOf<pl.ninozaur.audiobooks.remote.Server?>(null) }
  val reach by pl.ninozaur.audiobooks.remote.Shares.reachable.collectAsState()
  val addFolder = rememberFolderPicker {
    sources = settings.sources
    libraryFolder = settings.libraryFolder
  }

  fun remove(s: Source) {
    settings.sources = settings.sources.filter { it.uri != s.uri }
    sources = settings.sources
    libraryFolder = settings.libraryFolder
    if (!s.isRemote) runCatching {
      context.contentResolver.releasePersistableUriPermission(Uri.parse(s.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    // Its books go too, except ones downloaded to the phone.
    scope.launch {
      val db = context.app.db.books()
      db.booksInSource(s.uri).filter { !it.isDownloaded }.forEach { db.deleteBook(it.id) }
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.library_folders)) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
      )
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      Text(
        stringResource(R.string.sources_about),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(16.dp),
      )
      LazyColumn(Modifier.weight(1f, fill = false)) {
        items(sources, key = { it.uri }) { s ->
          val lost = context.needsAccess(s)
          ListItem(
            headlineContent = { Text(s.name) },
            supportingContent = {
              if (lost) Text(stringResource(R.string.needs_access), color = MaterialTheme.colorScheme.error)
              else if (s.isRemote) {
                val server = settings.serverFor(s.uri)
                val up = remember(reach, server) { server?.let { pl.ninozaur.audiobooks.remote.Shares.isReachable(it) } ?: true }
                val viaAway = server != null && server.altUrl.isNotBlank() && reach[server.baseUrl] == false && reach[server.altUrl] == true
                Column {
                  Text(s.uri)
                  Text(
                    when {
                      !up -> stringResource(R.string.out_of_reach) + if (server?.altUrl.isNullOrBlank()) stringResource(R.string.add_away_hint) else ""
                      viaAway -> stringResource(R.string.reached_away)
                      else -> stringResource(R.string.reachable) + if (server?.altUrl.isNullOrBlank()) stringResource(R.string.add_away_hint) else ""
                    },
                    color = if (up) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                  )
                }
              } else Text(if (s.uri == libraryFolder) stringResource(R.string.phone_folder_zips) else stringResource(R.string.phone_folder))
            },
            // Choosing the same folder again gives access back; its books keep their places. A
            // shared folder: its share's address for away from home.
            modifier = when {
              lost -> Modifier.clickable { addFolder() }
              s.isRemote -> Modifier.clickable { editing = settings.serverFor(s.uri) }
              else -> Modifier
            },
            leadingContent = {
              if (s.isRemote) Icon(Icons.Default.Computer, null)
              else RadioButton(selected = s.uri == libraryFolder, onClick = {
                settings.libraryFolder = s.uri
                libraryFolder = s.uri
              })
            },
            trailingContent = { IconButton(onClick = { remove(s) }) { Icon(Icons.Default.Close, stringResource(R.string.remove_named, s.name)) } },
          )
        }
      }
      Row(Modifier.padding(16.dp)) {
        OutlinedButton(onClick = addFolder, modifier = Modifier.padding(end = 8.dp)) {
          Icon(Icons.Default.PhoneAndroid, null, Modifier.padding(end = 8.dp))
          Text(stringResource(R.string.phone_folder))
        }
        OutlinedButton(onClick = onAddShare) {
          Icon(Icons.Default.Computer, null, Modifier.padding(end = 8.dp))
          Text(stringResource(R.string.shared_folder))
        }
      }
    }
  }
  editing?.let { server ->
    AwayAddressDialog(server, onDismiss = { editing = null }) { alt ->
      settings.saveServer(server.copy(altUrl = alt))
      editing = null
      pl.ninozaur.audiobooks.remote.Shares.recheck()
    }
  }
}

/**
 * A share's address for away from home: where the same computer answers over a VPN (NetBird,
 * Tailscale, WireGuard). Used whenever its home address doesn't answer; the library keeps the home
 * addresses, and scanning for new books happens at home.
 */
@Composable
private fun AwayAddressDialog(server: pl.ninozaur.audiobooks.remote.Server, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var text by remember { mutableStateOf(server.altUrl) }
  val address = if (server.isSmb) pl.ninozaur.audiobooks.remote.SmbPath.fromInput(text) ?: text.trim() else text.trim()
  val ok = address.isEmpty() || (if (server.isSmb) address.startsWith("smb://") else address.startsWith("http"))
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.away_title, server.name)) },
    text = {
      Column {
        Text(
          stringResource(R.string.away_about, server.baseUrl),
          style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
          text, { text = it }, label = { Text(stringResource(R.string.away_address)) }, singleLine = true,
          supportingText = { Text(stringResource(R.string.example, if (server.isSmb) "smb://100.64.0.5/" else "http://100.64.0.5:8765/")) },
        )
      }
    },
    confirmButton = { TextButton(enabled = ok, onClick = { onSave(address) }) { Text(stringResource(R.string.save)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
  )
}
