package pl.ninozaur.audiobooks.ui

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.emptyFlow
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.Source
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.library.LibraryScanWorker
import pl.ninozaur.audiobooks.library.isAudio
import pl.ninozaur.audiobooks.library.naturalOrder
import pl.ninozaur.audiobooks.remote.AuthException
import pl.ninozaur.audiobooks.remote.FoundServer
import pl.ninozaur.audiobooks.remote.RemoteEntry
import pl.ninozaur.audiobooks.remote.Server
import pl.ninozaur.audiobooks.remote.SmbPath
import pl.ninozaur.audiobooks.remote.discoverServers
import pl.ninozaur.audiobooks.remote.remoteFolders

/** Finds shares on the WiFi (WebDAV, or SMB from Windows, macOS and NAS boxes) and lets the user add one of their folders to the library. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComputerScreen(onBack: () -> Unit, onAdded: () -> Unit) {
  val context = LocalContext.current
  val settings = context.app.settings

  // Android 17 asks before an app may talk to devices on the local network.
  var mayUseLan by remember { mutableStateOf(Build.VERSION.SDK_INT < 37) }
  val askLan = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { mayUseLan = true }
  LaunchedEffect(Unit) { if (!mayUseLan) askLan.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }

  val found by remember(mayUseLan) { if (mayUseLan) discoverServers(context) else emptyFlow() }.collectAsState(initial = emptyList())
  var saved by remember { mutableStateOf(settings.servers) }
  var server by remember { mutableStateOf<Server?>(null) }
  var askLogin by remember { mutableStateOf<FoundServer?>(null) }
  /** The login asked for again was turned down (null: none was tried); the user name tried. */
  var wrongLogin by remember { mutableStateOf<String?>(null) }
  val path = remember { mutableStateListOf<RemoteEntry>() }
  var entries by remember { mutableStateOf<List<RemoteEntry>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableIntStateOf(0) }

  LaunchedEffect(server, path.lastOrNull(), reload) {
    val s = server ?: return@LaunchedEffect
    val folders = remoteFolders(s)
    entries = null
    error = null
    try {
      entries = folders.list(path.lastOrNull()?.uri ?: folders.root)
        .filter { it.isDir || isAudio(it.name) }
        .sortedWith(compareBy<RemoteEntry> { !it.isDir }.thenBy(naturalOrder) { it.name })
    } catch (e: AuthException) {
      wrongLogin = s.user.takeIf { s.user.isNotBlank() || s.pass.isNotEmpty() }
      askLogin = FoundServer(s.name, s.baseUrl)
      server = null
    } catch (e: Exception) {
      error = e.message ?: e.toString()
    }
  }

  fun back() {
    when {
      path.isNotEmpty() -> path.removeAt(path.lastIndex)
      server != null -> server = null
      else -> onBack()
    }
  }
  BackHandler(onBack = ::back)

  fun addCurrent() {
    val s = server ?: return
    val uri = path.lastOrNull()?.uri ?: remoteFolders(s).root
    val source = Source(uri, path.lastOrNull()?.name ?: s.name)
    settings.addSource(source)
    LibraryScanWorker.start(context, source.uri)
    Toast.makeText(context, context.getString(R.string.added_source, source.name), Toast.LENGTH_LONG).show()
    onAdded()
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(path.lastOrNull()?.name ?: server?.name ?: stringResource(R.string.shared_folders)) },
        navigationIcon = { IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
        actions = {
          if (server == null) IconButton(onClick = { wrongLogin = null; askLogin = FoundServer("", "") }) { Icon(Icons.Default.Add, stringResource(R.string.add_share_by_address)) }
        },
      )
    },
    floatingActionButton = {
      // At the top of an SMB computer the list shows its shares: a whole computer can't be added.
      val atComputer = server?.isSmb == true && path.isEmpty() && SmbPath.parse(server!!.baseUrl).share.isEmpty()
      if (server != null && error == null && !atComputer) {
        ExtendedFloatingActionButton(
          onClick = ::addCurrent,
          icon = { Icon(Icons.Default.Add, null) },
          text = { Text(stringResource(R.string.add_this_folder)) },
        )
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      val s = server
      if (s == null) {
        val all = (saved.map { FoundServer(it.name, it.baseUrl) } + found).distinctBy { it.baseUrl }
        if (found.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (all.isEmpty()) {
          Text(
            stringResource(R.string.looking_for_computers),
            modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
          )
        }
        LazyColumn {
          items(all, key = { it.baseUrl }) { f ->
            ListItem(
              headlineContent = { Text(f.name) },
              supportingContent = { Text(f.baseUrl) },
              leadingContent = { Icon(Icons.Default.Computer, null) },
              modifier = Modifier.clickable {
                // Try without a login first; the share asks for one if it needs it.
                val known = saved.firstOrNull { it.baseUrl == f.baseUrl } ?: Server(f.name, f.baseUrl, "", "").also {
                  settings.saveServer(it)
                  saved = settings.servers
                }
                path.clear()
                server = known
              },
            )
          }
        }
      } else {
        if (entries == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let {
          Text(stringResource(R.string.cannot_reach, s.name, it), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
          TextButton(onClick = { reload++ }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.try_again)) }
        }
        LazyColumn {
          items(entries ?: emptyList(), key = { it.uri }) { e ->
            ListItem(
              headlineContent = { Text(e.name) },
              supportingContent = if (!e.isDir) ({ Text("%.0f MB".format(e.size / 1e6)) }) else null,
              leadingContent = { Icon(if (e.isDir) Icons.Default.Folder else Icons.Default.AudioFile, null) },
              modifier = if (e.isDir) Modifier.clickable { path.add(e) } else Modifier,
            )
          }
        }
      }
    }
  }

  askLogin?.let { f ->
    LoginDialog(
      initial = f,
      wrongUser = wrongLogin,
      onDismiss = { askLogin = null },
      onLogin = { newServer ->
        settings.saveServer(newServer)
        saved = settings.servers
        askLogin = null
        path.clear()
        server = newServer
      },
    )
  }
}

@Composable
private fun LoginDialog(initial: FoundServer, wrongUser: String?, onDismiss: () -> Unit, onLogin: (Server) -> Unit) {
  var address by remember { mutableStateOf(initial.baseUrl) }
  var user by remember { mutableStateOf(wrongUser.orEmpty()) }
  var pass by remember { mutableStateOf("") }
  // "\\my-pc\Audiobooks", "smb://nas/books" or a bare name: SMB; "http://…": WebDAV.
  val smb = SmbPath.fromInput(address)
  val url = smb ?: address.trim()
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(initial.name.ifEmpty { stringResource(R.string.add_share) }) },
    text = {
      Column {
        if (wrongUser != null) Text(stringResource(R.string.wrong_login), color = MaterialTheme.colorScheme.error)
        OutlinedTextField(
          address, { address = it }, label = { Text(stringResource(R.string.address)) }, singleLine = true,
          supportingText = { Text(stringResource(R.string.address_help)) },
        )
        OutlinedTextField(user, { user = it }, label = { Text(stringResource(R.string.user_optional)) }, singleLine = true,
          supportingText = if (smb != null) ({ Text(stringResource(R.string.user_help)) }) else null,
        )
        OutlinedTextField(pass, { pass = it }, label = { Text(stringResource(R.string.password)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
      }
    },
    confirmButton = {
      TextButton(
        enabled = url.startsWith("smb://") || url.startsWith("http://") || url.startsWith("https://"),
        onClick = {
          val name = initial.name.ifEmpty { if (smb != null) SmbPath.parse(smb).host else url.substringAfter("://").substringBefore('/') }
          onLogin(Server(name, url, user.trim(), pass))
        },
      ) { Text(stringResource(R.string.connect)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
  )
}
