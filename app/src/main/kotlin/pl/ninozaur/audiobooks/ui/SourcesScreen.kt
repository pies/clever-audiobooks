package pl.ninozaur.audiobooks.ui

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
      val name = DocumentFile.fromTreeUri(context, uri)?.name ?: "Phone folder"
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
        title = { Text("Library folders") },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
      )
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      Text(
        "Books in these folders are listed automatically. Shared folders play over WiFi until you download a book. " +
          "Zips you add are unpacked into the selected phone folder.",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(16.dp),
      )
      LazyColumn(Modifier.weight(1f, fill = false)) {
        items(sources, key = { it.uri }) { s ->
          val lost = context.needsAccess(s)
          ListItem(
            headlineContent = { Text(s.name) },
            supportingContent = {
              if (lost) Text("Needs access again (after a restore): tap to allow", color = MaterialTheme.colorScheme.error)
              else Text(
                if (s.isRemote) s.uri
                else if (s.uri == libraryFolder) "Phone folder · zips are unpacked here"
                else "Phone folder"
              )
            },
            // Choosing the same folder again gives access back; its books keep their places.
            modifier = if (lost) Modifier.clickable { addFolder() } else Modifier,
            leadingContent = {
              if (s.isRemote) Icon(Icons.Default.Computer, null)
              else RadioButton(selected = s.uri == libraryFolder, onClick = {
                settings.libraryFolder = s.uri
                libraryFolder = s.uri
              })
            },
            trailingContent = { IconButton(onClick = { remove(s) }) { Icon(Icons.Default.Close, "Remove ${s.name}") } },
          )
        }
      }
      Row(Modifier.padding(16.dp)) {
        OutlinedButton(onClick = addFolder, modifier = Modifier.padding(end = 8.dp)) {
          Icon(Icons.Default.PhoneAndroid, null, Modifier.padding(end = 8.dp))
          Text("Phone folder")
        }
        OutlinedButton(onClick = onAddShare) {
          Icon(Icons.Default.Computer, null, Modifier.padding(end = 8.dp))
          Text("Shared folder")
        }
      }
    }
  }
}
