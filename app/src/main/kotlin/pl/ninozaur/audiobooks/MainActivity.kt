package pl.ninozaur.audiobooks

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.ZipImportWorker
import pl.ninozaur.audiobooks.playback.PlaybackService
import pl.ninozaur.audiobooks.playback.playBook
import pl.ninozaur.audiobooks.playback.playWhenReady
import pl.ninozaur.audiobooks.playback.rememberPlayer
import pl.ninozaur.audiobooks.remote.lanAllowed
import pl.ninozaur.audiobooks.remote.needsLanAccess
import pl.ninozaur.audiobooks.sync.Sync
import pl.ninozaur.audiobooks.ui.ComputerScreen
import pl.ninozaur.audiobooks.ui.HiddenBooksScreen
import pl.ninozaur.audiobooks.ui.HomeScreen
import pl.ninozaur.audiobooks.ui.LibraryScreen
import pl.ninozaur.audiobooks.ui.PlayerScreen
import pl.ninozaur.audiobooks.ui.SettingsScreen
import pl.ninozaur.audiobooks.ui.SourcesScreen
import pl.ninozaur.audiobooks.ui.StatsScreen
import pl.ninozaur.audiobooks.ui.WelcomeScreen
import pl.ninozaur.audiobooks.ui.WorkScreen
import pl.ninozaur.audiobooks.ui.rememberFolderPicker
import pl.ninozaur.audiobooks.ui.theme.AudiobooksTheme
import java.io.File

class MainActivity : ComponentActivity() {
  /** A zip opened or shared from another app (a browser's downloads, Files). */
  private var incomingZip by mutableStateOf<Uri?>(null)

  override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

  // Synced when opened (to carry on where another device left off) and when left.
  override fun onStart() {
    super.onStart()
    Trail.i("UI", "App opened")
    Sync.soon(this, 0)
  }

  override fun onStop() {
    super.onStop()
    Trail.i("UI", "App left")
    Sync.soon(this, 5)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    // New installs ask for notifications at the end of the guide, with a reason. The local network
    // (Android 17) is asked for when there are shares; they may have come with an imported backup.
    val ask = buildList {
      if (Build.VERSION.SDK_INT >= 33 && app.settings.welcomed) add(Manifest.permission.POST_NOTIFICATIONS)
      if (app.settings.welcomed && needsLanAccess()) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    if (ask.isNotEmpty()) registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
      if (granted[Manifest.permission.ACCESS_LOCAL_NETWORK] == true) lanAllowed()
    }.launch(ask.toTypedArray())
    if (savedInstanceState == null) incomingZip = zipFrom(intent)
    setContent {
      AudiobooksTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Content() }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    zipFrom(intent)?.let { incomingZip = it }
  }

  private fun zipFrom(intent: Intent?): Uri? = when (intent?.action) {
    Intent.ACTION_VIEW -> intent.data
    Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    else -> null
  }

  @Composable
  private fun Content() {
    val settings = app.settings
    val scope = rememberCoroutineScope()
    // Screens: "home", "library", "player", "sources", "computer".
    // Debug builds: "adb shell am start -n pl.ninozaur.audiobooks/.MainActivity --ez showWelcome true" shows the guide again.
    val showWelcome = BuildConfig.DEBUG && intent.getBooleanExtra("showWelcome", false)
    // Debug builds: "--es screen work" (or any screen's name) opens that screen.
    val debugScreen = if (BuildConfig.DEBUG) intent.getStringExtra("screen") else null
    var screen by rememberSaveable { mutableStateOf(debugScreen ?: if (settings.welcomed && !showWelcome) "home" else "welcome") }
    // Books added after this show as "New", until the next full scan (read again as the library changes).
    val library by app.library.collectAsState()
    val newSince = remember(library) { settings.newSince }
    LaunchedEffect(screen) { Trail.i("UI", "Screen: $screen") }
    val (controller, ui) = rememberPlayer()

    // Zip import: unpacked into the library folder, which must be a phone folder the app may write to.
    var waitingZip by remember { mutableStateOf<Uri?>(null) }
    fun canWrite(folder: String?) =
      folder != null && contentResolver.persistedUriPermissions.any { it.uri.toString() == folder && it.isWritePermission }
    fun startImport(zip: Uri) {
      scope.launch {
        val name = displayName(zip)?.substringBeforeLast('.') ?: "Book"
        Toast.makeText(this@MainActivity, getString(R.string.adding_ellipsis, name), Toast.LENGTH_SHORT).show()
        val cached = File(cacheDir, "import-${System.nanoTime()}.zip")
        try {
          withContext(Dispatchers.IO) {
            contentResolver.openInputStream(zip)!!.use { i -> cached.outputStream().use { i.copyTo(it) } }
          }
          ZipImportWorker.enqueue(this@MainActivity, cached, name)
        } catch (e: Exception) {
          cached.delete()
          Toast.makeText(this@MainActivity, getString(R.string.cant_read_zip, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
      }
    }
    val pickLibraryFolder = rememberFolderPicker { source ->
      settings.libraryFolder = source.uri
      waitingZip?.let { startImport(it) }
      waitingZip = null
    }
    fun importZip(zip: Uri) {
      if (canWrite(settings.libraryFolder)) startImport(zip)
      else {
        waitingZip = zip
        Toast.makeText(this@MainActivity, getString(R.string.choose_library_folder), Toast.LENGTH_LONG).show()
        pickLibraryFolder()
      }
    }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::importZip) }
    LaunchedEffect(incomingZip) {
      incomingZip?.let {
        importZip(it)
        incomingZip = null
      }
    }

    // A book touched before the player is connected (it can take a few seconds after the app
    // starts, more during a scan) is played once it is, instead of the touch being lost.
    var pendingPlay by remember { mutableStateOf<Long?>(null) }
    fun start(c: MediaController, id: Long) {
      val current = c.currentMediaItem?.mediaId?.let { PlaybackService.parseBookId(it) }
      val load = current != id || c.playbackState == Player.STATE_IDLE
      Trail.i("UI", "Play book $id: ${if (load) "loading it" else "already loaded, playing"} (player had ${current ?: "nothing"}, state ${c.playbackState})")
      if (load) c.playBook(id) else c.play()
    }
    LaunchedEffect(controller) {
      val c = controller ?: return@LaunchedEffect
      val pending = pendingPlay
      Trail.i("UI", "Player connected: ${c.currentMediaItem?.mediaId ?: "nothing loaded"}, state ${c.playbackState}${pending?.let { ", book $it waiting to play" } ?: ""}")
      if (pending != null) {
        pendingPlay = null
        start(c, pending)
      } else if (c.mediaItemCount == 0 && settings.lastBookId > 0) {
        // A fresh start: have the last book ready (paused), so the player and its play button work.
        Trail.i("UI", "Getting the last book ready: ${settings.lastBookId}")
        c.setMediaItem(MediaItem.Builder().setMediaId("book:${settings.lastBookId}").build())
        c.prepare()
      }
      // Play pressed before the player was ready.
      if (playWhenReady.value) {
        playWhenReady.value = false
        if (pending == null) c.play()
      }
    }
    // A tap reads the player as it is now: the screens may hold on to an older play() (Compose keeps
    // the first reference to it), from before the player connected, and the book would then wait
    // for a connection that had already come, with the last book playing instead.
    val connected by rememberUpdatedState(controller)
    // A book that did wait is played as soon as the player is there.
    LaunchedEffect(controller, pendingPlay) {
      val c = controller ?: return@LaunchedEffect
      val id = pendingPlay ?: return@LaunchedEffect
      pendingPlay = null
      Trail.i("UI", "Playing book $id, which waited for the player")
      start(c, id)
    }
    fun play(id: Long) {
      val c = connected
      if (c == null) { Trail.i("UI", "Book $id tapped before the player connected: waiting"); pendingPlay = id } else start(c, id)
      screen = "player"
    }

    // Settings opened from the player's sleep or sound dialog starts at that section and goes back there.
    var settingsSection by remember { mutableStateOf<String?>(null) }
    var settingsBack by remember { mutableStateOf("home") }
    var workBack by remember { mutableStateOf("home") }
    // The shared-folder screen goes back to where it was opened from: the folders, or the guide.
    var computerBack by rememberSaveable { mutableStateOf("sources") }
    BackHandler(screen != "home" && screen != "welcome") {
      screen = when (screen) {
        "computer" -> computerBack
        "sources", "stats", "hidden" -> "settings"
        "settings" -> settingsBack
        "work" -> workBack
        else -> "home"
      }
    }
    when (screen) {
      "welcome" -> WelcomeScreen(
        onDone = { computerBack = "sources"; screen = "home" },
        onSharedFolder = { computerBack = "welcome"; screen = "computer" },
        startPage = if (computerBack == "welcome") 1 else 0,
      )
      "player" -> PlayerScreen(controller, ui, onBack = { screen = "home" }, onSettings = { section ->
        settingsSection = section; settingsBack = "player"; screen = "settings"
      })
      "sources" -> SourcesScreen(onBack = { screen = "settings" }, onAddShare = { computerBack = "sources"; screen = "computer" })
      "settings" -> SettingsScreen(
        controller = controller,
        scrollTo = settingsSection,
        onBack = { screen = settingsBack },
        onSources = { screen = "sources" },
        onImportZip = { pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
        onStats = { screen = "stats" },
        onHidden = { screen = "hidden" },
      )
      "hidden" -> HiddenBooksScreen(onBack = { screen = "settings" })
      "work" -> WorkScreen(onBack = { screen = workBack })
      "stats" -> StatsScreen(onBack = { screen = "settings" })
      "computer" -> ComputerScreen(onBack = { screen = computerBack }, onAdded = { screen = if (computerBack == "welcome") "welcome" else "home" })
      "library" -> LibraryScreen(
        ui = ui,
        controller = controller,
        newSince = newSince,
        onPlay = ::play,
        onOpenPlayer = { screen = "player" },
        onSources = { screen = "sources" },
        onWork = { workBack = "library"; screen = "work" },
        onBack = { screen = "home" },
      )
      else -> HomeScreen(
        ui = ui,
        controller = controller,
        newSince = newSince,
        onPlay = ::play,
        onOpenPlayer = { screen = "player" },
        onLibrary = { screen = "library" },
        onSources = { screen = "sources" },
        onSettings = { settingsSection = null; settingsBack = "home"; screen = "settings" },
        onWork = { workBack = "home"; screen = "work" },
      )
    }
  }

  private fun displayName(uri: Uri): String? =
    runCatching {
      contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
      }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
}
