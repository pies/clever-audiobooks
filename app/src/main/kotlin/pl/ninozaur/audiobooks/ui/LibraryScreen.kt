package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.playback.showsPause
import pl.ninozaur.audiobooks.library.sortedNaturally
import androidx.compose.ui.res.pluralStringResource
import pl.ninozaur.audiobooks.R
import androidx.compose.ui.res.stringResource
import androidx.compose.material.icons.filled.Hearing
import pl.ninozaur.audiobooks.library.matches
import pl.ninozaur.audiobooks.library.LibraryFilter
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Checkbox
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Badge
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.library.DownloadWorker
import pl.ninozaur.audiobooks.library.LibraryScanWorker
import pl.ninozaur.audiobooks.library.authorSortKey
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import pl.ninozaur.audiobooks.library.LibrarySort
import pl.ninozaur.audiobooks.library.UNKNOWN_AUTHOR
import pl.ninozaur.audiobooks.library.surnameFirst
import pl.ninozaur.audiobooks.library.authorKey
import pl.ninozaur.audiobooks.library.firstAuthor
import pl.ninozaur.audiobooks.library.formatIndex
import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.library.shelves
import pl.ninozaur.audiobooks.library.seriesGaps
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import pl.ninozaur.audiobooks.library.naturalOrder
import pl.ninozaur.audiobooks.playback.PlayerUi


@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
  ui: PlayerUi,
  controller: MediaController?,
  newSince: Long,
  onPlay: (Long) -> Unit,
  onOpenPlayer: () -> Unit,
  onSources: () -> Unit,
  onBack: () -> Unit,
) {
  val context = LocalContext.current
  val app = context.app
  val scope = rememberCoroutineScope()
  val books by remember { app.db.books().observeLibrary() }.collectAsState(initial = null)
  val work = WorkManager.getInstance(context)
  var actionsFor by remember { mutableStateOf<BookProgress?>(null) }
  var groupFor by remember { mutableStateOf<BookGroup?>(null) }
  val addFolder = rememberFolderPicker()
  val downloading = rememberDownloads()
  val twins = rememberShareTwins()
  val snackbar = remember { SnackbarHostState() }
  var sort by remember { mutableStateOf(app.settings.librarySort) }
  var sortMenu by remember { mutableStateOf(false) }
  // null: not searching.
  var query by remember { mutableStateOf<String?>(null) }
  // Ticked filter choices; all of them: not filtered.
  var filter by remember { mutableStateOf(app.settings.libraryFilter) }
  var filterMenu by remember { mutableStateOf(false) }
  val filtered = filter != LibraryFilter.all
  val onPhone by app.fullyLocal.collectAsState()
  fun setFilter(f: Set<LibraryFilter>) { filter = f; app.settings.libraryFilter = f }

  val shown = remember(books, query, filter, onPhone) {
    val q = query?.let(::normalizeTitle).orEmpty()
    books.orEmpty()
      .filter { !filtered || matches(it, filter, onPhone) }
      .filter { q.isEmpty() || normalizeTitle("${it.book.title} ${it.book.author.orEmpty()} ${it.book.series.orEmpty()}").contains(q) }
  }
  // Grouped by author (co-written books go with the author who has the most books), then series;
  // books by title (so "Discworld 8" comes before "Discworld 10"). By title: one list, no groups.
  val groups = remember(shown, sort) { if (sort == LibrarySort.TITLE) emptyList() else shelves(shown, bySurname = sort == LibrarySort.SURNAME) }
  val byTitle = remember(shown, sort) { if (sort == LibrarySort.TITLE) shown.sortedNaturally { it.book.title } else emptyList() }
  val searching = !query.isNullOrBlank()
  // Folded authors ("a:<author>") and series ("s:<author>/<series>"), remembered between visits.
  var folded by remember { mutableStateOf(app.settings.folded) }
  fun isOpen(key: String) = searching || filtered || key !in folded
  fun toggle(key: String) {
    folded = if (key in folded) folded - key else folded + key
    app.settings.folded = folded
  }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      TopAppBar(
        title = {
          if (query == null) Text(stringResource(R.string.library))
          else {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            TextField(
              query!!, { query = it },
              placeholder = { Text(stringResource(R.string.search_hint)) },
              singleLine = true,
              colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent),
              modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
          }
        },
        navigationIcon = {
          IconButton(onClick = { if (query != null) query = null else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        },
        actions = {
          if (query == null) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Search, stringResource(R.string.search)) }
          else if (query!!.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, stringResource(R.string.clear)) }
          Box {
            IconButton(onClick = { filterMenu = true }) {
              BadgedBox(badge = { if (filtered) Badge() }) {
                Icon(Icons.Default.FilterList, if (filtered) stringResource(R.string.filter_on) else stringResource(R.string.filter), tint = if (filtered) MaterialTheme.colorScheme.primary else LocalContentColor.current)
              }
            }
            // Ticking keeps the menu open, so several choices can be changed at once.
            DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
              LibraryFilter.groupNames.forEachIndexed { g, groupName ->
                if (g > 0) HorizontalDivider()
                Text(stringResource(groupName), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(16.dp, 8.dp, 16.dp, 4.dp))
                LibraryFilter.entries.filter { it.group == g }.forEach { f ->
                  DropdownMenuItem(
                    text = { Text(stringResource(f.label)) },
                    leadingIcon = { Checkbox(checked = f in filter, onCheckedChange = null) },
                    onClick = { setFilter(if (f in filter) filter - f else filter + f) },
                  )
                }
              }
              if (filtered) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text(stringResource(R.string.show_all)) }, onClick = { setFilter(LibraryFilter.all); filterMenu = false })
              }
            }
          }
          Box {
            IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.sort_by)) }
            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
              LibrarySort.entries.forEach { s ->
                DropdownMenuItem(
                  text = { Text(stringResource(s.label)) },
                  leadingIcon = { if (s == sort) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                  onClick = { sort = s; app.settings.librarySort = s; sortMenu = false },
                )
              }
            }
          }
          if (query == null) IconButton(onClick = { LibraryScanWorker.start(context, fresh = true) }) { Icon(Icons.Default.Refresh, stringResource(R.string.rescan)) }
        },
      )
    },
    bottomBar = {
      Column {
        val current = books?.firstOrNull { it.book.id == ui.bookId }
        ScanStatus(atBottomEdge = current == null)
        if (current != null) MiniPlayer(current, ui, controller, onOpenPlayer)
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      // What the filter leaves out, said where the list starts.
      if (filtered && books != null) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
          Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val or = stringResource(R.string.filter_or)
            val names = LibraryFilter.entries.associateWith { stringResource(it.label) }
            val groups = LibraryFilter.groupNames.map { stringResource(it) }
            val parts = (0..1).mapNotNull { g ->
              val inGroup = LibraryFilter.entries.filter { it.group == g }
              val on = inGroup.filter { it in filter }
              if (on.size == inGroup.size) null else if (on.isEmpty()) stringResource(R.string.filter_nothing, groups[g].lowercase()) else on.joinToString(or) { names.getValue(it) }
            }
            Text(
              stringResource(R.string.filtered_summary, parts.joinToString(", "), shown.size, books!!.size),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { setFilter(LibraryFilter.all) }) { Text(stringResource(R.string.clear)) }
          }
        }
      }
      when {
        books == null -> {}
        books!!.isEmpty() && app.settings.sources.isEmpty() -> EmptyLibrary(onAddFolder = addFolder, onSources = onSources)
        filtered && !searching && shown.isEmpty() -> Text(
          stringResource(R.string.no_match_filter),
          modifier = Modifier.padding(16.dp),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        searching && shown.isEmpty() -> Text(
          stringResource(if (filtered) R.string.no_match_query_filter else R.string.no_match_query, query!!.trim()),
          modifier = Modifier.padding(16.dp),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> LazyColumn(contentPadding = PaddingValues(bottom = 8.dp)) {
          items(byTitle, key = { it.book.id }) { item ->
            BookRow(
              item,
              downloadProgress = downloading[item.book.id],
              isNew = item.book.addedAt > newSince,
              alsoOnShare = item.book.id in twins,
              onStar = { scope.launch { app.db.books().setStarred(item.book.id, !item.book.starred) } },
              modifier = Modifier.combinedClickable(onClick = { onPlay(item.book.id) }, onLongClick = { actionsFor = item }),
            )
          }
          groups.forEach { shelf ->
            val authorKey = "a:${authorKey(shelf.author)}"
            val authorOpen = isOpen(authorKey)
            stickyHeader(key = authorKey) {
              val name = if (sort == LibrarySort.SURNAME && shelf.author != UNKNOWN_AUTHOR) surnameFirst(shelf.author) else shelf.author
              // Touch and hold: something for all their books.
              FoldHeader(name, shelf.count, authorOpen, level = 0, onLongClick = {
                groupFor = BookGroup(shelf.author, shelf.series.flatMap { it.second } + shelf.others, shelf.author)
              }, onClick = { toggle(authorKey) })
            }
            if (authorOpen) {
              shelf.series.forEach { (series, list) ->
                val seriesKey = "s:${authorKey(shelf.author)}/${normalizeTitle(series)}"
                val seriesOpen = isOpen(seriesKey)
                // Gaps in the numbers: books of the series the library doesn't have.
                val gaps = seriesGaps(list.mapNotNull { it.book.seriesIndex })
                val note = if (gaps.isEmpty()) null else context.resources.getQuantityString(R.plurals.missing_count, gaps.size, gaps.size) + if (gaps.size <= 4) " (${gaps.joinToString(", ")})" else ""
                item(key = seriesKey) {
                  FoldHeader(series, list.size, seriesOpen, level = 1, note = note, onLongClick = {
                    groupFor = BookGroup(series, list, listOfNotNull(shelf.author.takeIf { it != UNKNOWN_AUTHOR }, series).joinToString(" "))
                  }, onClick = { toggle(seriesKey) })
                }
                if (seriesOpen) items(list, key = { it.book.id }) { item ->
                  BookRow(
                    item,
                    downloadProgress = downloading[item.book.id],
                    isNew = item.book.addedAt > newSince,
                    inSeries = true,
                    alsoOnShare = item.book.id in twins,
                    onStar = { scope.launch { app.db.books().setStarred(item.book.id, !item.book.starred) } },
                    modifier = Modifier.combinedClickable(onClick = { onPlay(item.book.id) }, onLongClick = { actionsFor = item }),
                  )
                }
              }
              items(shelf.others, key = { it.book.id }) { item ->
                BookRow(
                  item,
                  downloadProgress = downloading[item.book.id],
                  isNew = item.book.addedAt > newSince,
                  alsoOnShare = item.book.id in twins,
                  onStar = { scope.launch { app.db.books().setStarred(item.book.id, !item.book.starred) } },
                  modifier = Modifier.combinedClickable(onClick = { onPlay(item.book.id) }, onLongClick = { actionsFor = item }),
                )
              }
            }
          }
        }
      }
    }
  }

  actionsFor?.let { item -> BookActions(item, downloading, onDismiss = { actionsFor = null }, onHide = { b -> undoHide(scope, snackbar, app, b) }) }
  groupFor?.let { g ->
    GroupActions(g, downloading, onDismiss = { groupFor = null }, onHidden = { hidden ->
      scope.launch {
        val r = snackbar.showSnackbar(
          context.resources.getQuantityString(R.plurals.hidden_group_snack, hidden.size, hidden.size),
          actionLabel = context.getString(R.string.undo), duration = SnackbarDuration.Long,
        )
        if (r == SnackbarResult.ActionPerformed) hidden.forEach { app.db.books().setHidden(it.id, false) }
      }
    })
  }
}

/** Says a book was hidden, with Undo, which shows it again. */
fun undoHide(scope: kotlinx.coroutines.CoroutineScope, snackbar: SnackbarHostState, app: pl.ninozaur.audiobooks.App, book: pl.ninozaur.audiobooks.data.Book) {
  scope.launch {
    val r = snackbar.showSnackbar(app.getString(R.string.hidden_snack, book.title), actionLabel = app.getString(R.string.undo), duration = SnackbarDuration.Long)
    if (r == SnackbarResult.ActionPerformed) app.db.books().setHidden(book.id, false)
  }
}

/** What can be done with a book: choose a cover; download or remove the download of one on a share. */
@Composable
fun BookActions(item: BookProgress, downloading: Map<Long, Float>, onDismiss: () -> Unit, onHide: (pl.ninozaur.audiobooks.data.Book) -> Unit = {}) {
  val context = LocalContext.current
  val app = context.app
  val scope = rememberCoroutineScope()
  val b = item.book
  val isDownloading = b.id in downloading
  var choosingCover by remember { mutableStateOf(false) }
  var shopping by remember { mutableStateOf(false) }
  if (choosingCover) {
    CoverChooser(b, onDismiss = onDismiss)
    return
  }
  if (shopping) {
    StoreSearchDialog(listOfNotNull(firstAuthor(b.author), b.series ?: b.title).joinToString(" "), onDismiss = onDismiss)
    return
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = {
      Column {
        Text(
          when {
            !b.isRemote -> stringResource(R.string.where_local)
            isDownloading -> stringResource(R.string.where_downloading)
            b.isDownloaded -> stringResource(R.string.where_downloaded)
            else -> stringResource(R.string.where_remote)
          },
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(bottom = 8.dp),
        )
        MenuRow(Icons.Default.Image, stringResource(R.string.choose_cover)) { choosingCover = true }
        // For a book in a series, this looks for the series, so the next book is easy to find.
        MenuRow(Icons.Default.ShoppingBag, if (b.series != null) stringResource(R.string.find_more_of, b.series) else stringResource(R.string.find_in_stores)) { shopping = true }
        chapterSearchLabel(b)?.let { label -> MenuRow(Icons.Default.Hearing, label) { findChaptersNow(context, b); onDismiss() } }
        if (!b.finished) MenuRow(Icons.Default.DoneAll, stringResource(R.string.mark_finished)) { app.scope.launch { markFinished(app, b) }; onDismiss() }
        if (b.finished || b.lastPlayedAt > 0) MenuRow(Icons.Default.RestartAlt, stringResource(R.string.mark_not_started)) { app.scope.launch { markNotStarted(app, b) }; onDismiss() }
        if (b.isRemote) {
          when {
            isDownloading -> MenuRow(Icons.Default.Close, stringResource(R.string.stop_download)) { DownloadWorker.cancel(context, b.id); onDismiss() }
            b.isDownloaded -> MenuRow(Icons.Default.DeleteOutline, stringResource(R.string.remove_download)) { app.scope.launch { app.importer.removeDownload(b) }; onDismiss() }
            else -> MenuRow(Icons.Default.Download, stringResource(R.string.download)) { DownloadWorker.enqueue(context, b.id); onDismiss() }
          }
        }
        // Hidden books leave the library, the bedside table, the car and search; Settings lists them.
        MenuRow(Icons.Default.VisibilityOff, stringResource(R.string.hide)) { app.scope.launch { app.db.books().setHidden(b.id, true) }; onHide(b); onDismiss() }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
  )
}

/** One choice in a book's menu: an icon and what it does. */
@Composable
internal fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.width(16.dp))
    Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** A tappable author (level 0) or series (level 1) header with a fold arrow and a book count. */
@Composable
private fun FoldHeader(title: String, count: Int, open: Boolean, level: Int, note: String? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
  Surface(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
    Row(
      Modifier.padding(start = if (level == 0) 8.dp else 24.dp, end = 16.dp, top = if (level == 0) 12.dp else 4.dp, bottom = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        if (open) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight,
        if (open) stringResource(R.string.fold) else stringResource(R.string.unfold),
        tint = MaterialTheme.colorScheme.primary,
      )
      Spacer(Modifier.width(4.dp))
      Text(
        title,
        style = if (level == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.weight(1f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(listOfNotNull("$count", note).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** Book id -> download progress (0..1), for downloads queued or running. */
@Composable
fun rememberDownloads(): Map<Long, Float> {
  val context = LocalContext.current
  val downloads by remember { WorkManager.getInstance(context).getWorkInfosByTagFlow(DownloadWorker.TAG) }.collectAsState(initial = emptyList())
  return downloads.filter { !it.state.isFinished }.mapNotNull { w ->
    val id = w.tags.firstOrNull { it.startsWith("book:") }?.removePrefix("book:")?.toLongOrNull() ?: return@mapNotNull null
    val total = w.progress.getLong(DownloadWorker.KEY_TOTAL, 0)
    id to if (total > 0) w.progress.getLong(DownloadWorker.KEY_DONE, 0).toFloat() / total else 0f
  }.toMap()
}

/** A progress line while the library is being rescanned. */
// "12 of 150", "12 z 150": the count, in any language.
private val SCAN_COUNT = Regex("(\\d+) \\S+ (\\d+)")

@Composable
fun ScanStatus(atBottomEdge: Boolean = true) {
  val context = LocalContext.current
  val wm = WorkManager.getInstance(context)
  val scans by remember { wm.getWorkInfosByTagFlow(LibraryScanWorker.TAG) }.collectAsState(initial = emptyList())
  val lookups by remember { wm.getWorkInfosForUniqueWorkFlow("lookup") }.collectAsState(initial = emptyList())
  val listening by remember { wm.getWorkInfosForUniqueWorkFlow(pl.ninozaur.audiobooks.library.LanguageWorker.NAME) }.collectAsState(initial = emptyList())
  val listen = listening.firstOrNull { it.state == WorkInfo.State.RUNNING }?.progress?.getString(pl.ninozaur.audiobooks.library.LanguageWorker.KEY_STATUS)
  val chapterWork by remember { wm.getWorkInfosForUniqueWorkFlow(pl.ninozaur.audiobooks.library.ChapterWorker.NAME) }.collectAsState(initial = emptyList())
  val whisperWork by remember { wm.getWorkInfosByTagFlow(pl.ninozaur.audiobooks.library.WhisperChapterWorker.TAG) }.collectAsState(initial = emptyList())
  val chapterStatus = (chapterWork + whisperWork).firstOrNull { it.state == WorkInfo.State.RUNNING }?.progress?.getString(pl.ninozaur.audiobooks.library.ChapterWorker.KEY_STATUS)
  val toLookUp by remember { context.app.db.books().observeToLookUp() }.collectAsState(initial = 0)
  val scan = scans.firstOrNull { it.state == WorkInfo.State.RUNNING }
  val lookingUp = toLookUp > 0 && lookups.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
  val total by remember { context.app.db.books().observeVisibleCount() }.collectAsState(initial = 0)
  val status = scan?.progress?.getString(LibraryScanWorker.KEY_STATUS)
  val text: String? = when {
    scan != null -> status ?: stringResource(R.string.looking_for_books)
    // The book being looked up now, of all books: "book 12 of 150", as a scan says it.
    chapterStatus != null && !lookingUp -> chapterStatus
    listen != null && !lookingUp -> listen
    lookingUp -> stringResource(R.string.looking_up, (total - toLookUp + 1).coerceIn(1, total.coerceAtLeast(1)), total)
    else -> null
  }
  // Shown only for work that takes more than a second: a quick scan doesn't flash it.
  var shown by remember { mutableStateOf(false) }
  LaunchedEffect(text != null) {
    if (text != null) { kotlinx.coroutines.delay(1_000); shown = true } else shown = false
  }
  if (!shown || text == null) return
  // How far along: a scan says "… 12 of 150"; the lookup is books done of all books.
  val done = when {
    scan != null -> SCAN_COUNT.find(status.orEmpty())?.let { m -> m.groupValues[1].toFloat() / m.groupValues[2].toFloat().coerceAtLeast(1f) } ?: 0f
    listen != null && !lookingUp -> SCAN_COUNT.find(listen)?.let { m -> (m.groupValues[1].toFloat() - 1) / m.groupValues[2].toFloat().coerceAtLeast(1f) } ?: 0f
    else -> if (total > 0) (total - toLookUp).toFloat() / total else 0f
  }
  val fill by animateFloatAsState(done.coerceIn(0f, 1f), label = "status")
  val color = MaterialTheme.colorScheme.secondaryContainer
  // Under the list, above the player: what the library is doing in the background. Its background
  // fills from the left as the work gets done; quieter than a running progress line.
  Surface(tonalElevation = 2.dp) {
    Box(
      Modifier.fillMaxWidth()
        .drawBehind { drawRect(color, size = size.copy(width = size.width * fill)) }
        .then(if (atBottomEdge) Modifier.navigationBarsPadding() else Modifier),
    ) {
      Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
  }
}

@Composable
fun BookRow(
  item: BookProgress,
  downloadProgress: Float?,
  onStar: () -> Unit,
  modifier: Modifier = Modifier,
  isNew: Boolean = false,
  coverSize: Int = 64,
  /** Shown under its series header: the number goes before the title instead of a series line. */
  inSeries: Boolean = false,
  /** A phone copy of a book that is on the computer too. */
  alsoOnShare: Boolean = false,
) {
  val b = item.book
  // A book on a share that's out of reach, and not on the phone, can't play now: dimmed.
  val app = LocalContext.current.app
  val reach by pl.ninozaur.audiobooks.remote.Shares.reachable.collectAsState()
  val onPhone by app.fullyLocal.collectAsState()
  val playable = remember(reach, onPhone, b) { app.playableNow(b) }
  Row(
    modifier.fillMaxWidth().padding(start = if (inSeries) 32.dp else 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
      .alpha(if (playable) 1f else 0.45f),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Cover(b, Modifier.size(coverSize.dp))
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1f)) {
      if (isNew) Text(stringResource(R.string.badge_new), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
      val number = b.seriesIndex?.let { "${formatIndex(it)}. " }.takeIf { inSeries }.orEmpty()
      Text(number + b.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (!inSeries && b.series != null) {
        Text(
          b.series + (b.seriesIndex?.let { " #${formatIndex(it)}" } ?: ""),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
      }
      b.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
      Spacer(Modifier.height(6.dp))
      Row(verticalAlignment = Alignment.CenterVertically) {
        // No end dot: Material's "stop indicator" reads as a stray mark in a list.
        LinearProgressIndicator(
          progress = { if (b.finished) 1f else item.fraction },
          modifier = Modifier.weight(1f).height(4.dp),
          drawStopIndicator = {},
        )
        Spacer(Modifier.width(8.dp))
        Text(
          when {
            !playable -> stringResource(R.string.plays_on_home_wifi)
            b.finished -> stringResource(R.string.finished)
            item.playedMs > 0 -> stringResource(R.string.time_left, formatLength(b.durationMs - item.playedMs))
            else -> formatLength(b.durationMs)
          },
          style = MaterialTheme.typography.labelSmall,
        )
      }
    }
    Spacer(Modifier.width(8.dp))
    // Where it plays from: a cloud for the computer (touch it to download), a ticked cloud for a
    // copy on this phone of a book on the computer (touch it to delete that copy), a ring while
    // downloading (touch it to stop).
    var asking by remember { mutableStateOf(false) }
    when {
      downloadProgress != null -> IconButton(onClick = { asking = true }) {
        CircularProgressIndicator(progress = { downloadProgress }, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
      }
      (b.isRemote && b.isDownloaded) || alsoOnShare -> IconButton(onClick = { asking = true }) {
        Icon(Icons.Default.CloudDone, stringResource(R.string.cloud_done), tint = MaterialTheme.colorScheme.primary)
      }
      b.isRemote -> IconButton(onClick = { asking = true }) {
        Icon(Icons.Default.Cloud, stringResource(R.string.cloud), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      else -> Box(Modifier.size(24.dp))
    }
    if (asking) {
      if (downloadProgress != null) StopDownloadDialog(b, downloadProgress, onDismiss = { asking = false })
      else if (b.isRemote && !b.isDownloaded) DownloadDialog(b, onDismiss = { asking = false })
      else DeleteLocalCopyDialog(b, onDismiss = { asking = false })
    }
    IconButton(onClick = onStar) {
      Icon(
        if (b.starred) Icons.Default.Star else Icons.Default.StarBorder,
        if (b.starred) stringResource(R.string.untable) else stringResource(R.string.table),
        tint = if (b.starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
fun MiniPlayer(item: BookProgress, ui: PlayerUi, controller: MediaController?, onOpen: () -> Unit) {
  Surface(tonalElevation = 3.dp, modifier = Modifier.clickable(onClick = onOpen)) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Cover(item.book, Modifier.size(48.dp))
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(item.book.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(ui.trackTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      IconButton(onClick = { pl.ninozaur.audiobooks.playback.playOrPause(controller, ui) }, colors = faintIconButtonColors()) {
        val pause = ui.showsPause()
        Icon(if (pause) Icons.Default.Pause else Icons.Default.PlayArrow, if (pause) stringResource(R.string.pause) else stringResource(R.string.play))
      }
    }
  }
}

@Composable
private fun EmptyLibrary(onAddFolder: () -> Unit, onSources: () -> Unit) {
  Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleLarge)
      Text(stringResource(R.string.home_empty_text), style = MaterialTheme.typography.bodyMedium)
      TextButton(onClick = onAddFolder) { Text(stringResource(R.string.add_phone_folder)) }
      TextButton(onClick = onSources) { Text(stringResource(R.string.add_shared_folder)) }
    }
  }
}
