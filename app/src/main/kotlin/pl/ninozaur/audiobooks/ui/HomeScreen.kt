package pl.ninozaur.audiobooks.ui

import androidx.compose.ui.res.pluralStringResource
import pl.ninozaur.audiobooks.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.needsAccess
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.library.naturalOrder
import pl.ninozaur.audiobooks.library.missingNext
import pl.ninozaur.audiobooks.library.firstAuthor
import androidx.compose.material.icons.filled.Close
import pl.ninozaur.audiobooks.playback.PlayerUi

/**
 * The bedside table: starred books (a book you start is starred for you), most recently played
 * first, and a way into the whole library with how many more books and how many new ones it has.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
  ui: PlayerUi,
  controller: MediaController?,
  newSince: Long,
  onPlay: (Long) -> Unit,
  onOpenPlayer: () -> Unit,
  onLibrary: () -> Unit,
  onSources: () -> Unit,
  onSettings: () -> Unit,
  onWork: () -> Unit,
) {
  val context = LocalContext.current
  var crash by remember { mutableStateOf(pl.ninozaur.audiobooks.CrashReports.pending(context)) }
  val app = context.app
  val scope = rememberCoroutineScope()
  val books by app.library.collectAsState()
  val downloading = rememberDownloads()
  val twins = rememberShareTwins()
  var actionsFor by remember { mutableStateOf<BookProgress?>(null) }
  val addFolder = rememberFolderPicker()
  var shopping by remember { mutableStateOf(false) }
  var shopFor by remember { mutableStateOf("") }
  val snackbar = remember { SnackbarHostState() }
  var dismissed by remember { mutableStateOf(app.settings.dismissedNext) }

  val all = books.orEmpty()
  // Books that can play now first; ones on a share out of reach after them.
  val reach by pl.ninozaur.audiobooks.remote.Shares.reachable.collectAsState()
  val onPhone by app.fullyLocal.collectAsState()
  val table = remember(all, reach, onPhone) { all.filter { it.book.starred }.sortedBy { !app.playableNow(it.book) } }
    .sortedWith(compareByDescending<BookProgress> { it.book.lastPlayedAt }.thenBy(naturalOrder) { it.book.title })
  val new = all.count { it.book.addedAt > newSince }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.home_title)) },
        actions = {
          IconButton(onClick = { shopping = true }) { Icon(Icons.Default.ShoppingBag, stringResource(R.string.home_shop)) }
          IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, stringResource(R.string.settings)) }
        },
      )
    },
    bottomBar = {
      Column {
        val current = all.firstOrNull { it.book.id == ui.bookId }
        ScanStatus(atBottomEdge = current == null, onClick = onWork)
        if (current != null) MiniPlayer(current, ui, controller, onOpenPlayer)
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      // Not read yet (only just after the app starts): nothing, rather than an empty table.
      if (books == null) return@Column
      if (all.isEmpty() && app.settings.sources.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.home_empty_text), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = addFolder) { Text(stringResource(R.string.add_phone_folder)) }
            TextButton(onClick = onSources) { Text(stringResource(R.string.add_shared_folder)) }
          }
        }
        return@Column
      }
      LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        // The last crash, if any: offered to send (it opens as a GitHub issue to read first).
        crash?.let { report ->
          item {
            Card(Modifier.fillMaxWidth().padding(16.dp)) {
              Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.crash_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.crash_text), style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.align(Alignment.End)) {
                  TextButton(onClick = { pl.ninozaur.audiobooks.CrashReports.dismiss(context); crash = null }) { Text(stringResource(R.string.crash_dismiss)) }
                  TextButton(onClick = {
                    androidx.browser.customtabs.CustomTabsIntent.Builder().build().launchUrl(context, pl.ninozaur.audiobooks.CrashReports.issueUrl(report))
                    pl.ninozaur.audiobooks.CrashReports.dismiss(context); crash = null
                  }) { Text(stringResource(R.string.crash_send)) }
                }
              }
            }
          }
        }
        // After a restore from backup: phone folders need access again.
        val lost = app.settings.sources.filter { context.needsAccess(it) }
        if (lost.isNotEmpty()) {
          item {
            Card(onClick = onSources, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
              Text(
                stringResource(R.string.home_access_again, lost.joinToString { it.name }),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
              )
            }
          }
        }
        if (table.isEmpty() && books != null) {
          item {
            Text(
              stringResource(R.string.home_table_empty),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(16.dp),
            )
          }
        }
        items(table, key = { it.book.id }) { item ->
          BookRow(
            item,
            alsoOnShare = item.book.id in twins,
            downloadProgress = downloading[item.book.id],
            coverSize = 80,
            onStar = { scope.launch { app.db.books().setStarred(item.book.id, false) } },
            modifier = Modifier.combinedClickable(onClick = { onPlay(item.book.id) }, onLongClick = { actionsFor = item }),
          )
        }
        // Series the listener has finished all they have of: the next number, to find in stores.
        val next = missingNext(all.map { it.book }).filter { it.key !in dismissed }
        if (next.isNotEmpty()) {
          item {
            Text(
              stringResource(R.string.home_next_in_series),
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp),
            )
          }
          items(next, key = { it.key }) { m ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
              Text("${m.series} #${m.index}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
              TextButton(onClick = {
                shopFor = listOfNotNull(firstAuthor(m.author), m.series, "${m.index}").joinToString(" ")
                shopping = true
              }) { Text(stringResource(R.string.find)) }
              IconButton(onClick = {
                dismissed = dismissed + m.key
                app.settings.dismissedNext = dismissed
              }) { Icon(Icons.Default.Close, stringResource(R.string.not_interested)) }
            }
          }
        }
        item {
          Card(onClick = onLibrary, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.AutoMirrored.Filled.LibraryBooks, null, Modifier.padding(end = 16.dp))
              Column {
                Text(stringResource(R.string.home_choose_library), style = MaterialTheme.typography.titleMedium)
                Text(
                  pluralStringResource(R.plurals.books_count, all.size, all.size) +
                    if (new > 0) " · " + stringResource(R.string.new_count, new) else "",
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (new > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
    }
  }

  actionsFor?.let { item -> BookActions(item, downloading, onDismiss = { actionsFor = null }, onHide = { b -> undoHide(scope, snackbar, app, b) }) }
  if (shopping) StoreSearchDialog(shopFor, onDismiss = { shopping = false; shopFor = "" })
}
