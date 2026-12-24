package pl.ninozaur.audiobooks.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.library.LibraryFilter
import pl.ninozaur.audiobooks.library.languageOf
import pl.ninozaur.audiobooks.library.LibraryScanWorker
import pl.ninozaur.audiobooks.library.matches
import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.library.sortedNaturally
import pl.ninozaur.audiobooks.metadata.LibrarySort
import pl.ninozaur.audiobooks.metadata.UNKNOWN_AUTHOR
import pl.ninozaur.audiobooks.metadata.authorKey
import pl.ninozaur.audiobooks.metadata.seriesGaps
import pl.ninozaur.audiobooks.metadata.shelves
import pl.ninozaur.audiobooks.metadata.surnameFirst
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
  onWork: () -> Unit,
  onBack: () -> Unit,
) {
  val context = LocalContext.current
  val app = context.app
  val scope = rememberCoroutineScope()
  val books by app.library.collectAsState()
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
  // The choices offered: languages no book has aren't (unless unticked, so they can be ticked again).
  val languages = remember(books) { books.orEmpty().map { languageOf(it.book) }.toSet() }
  fun offered(g: Int) = LibraryFilter.entries.filter { it.group == g && (g != 2 || it in languages || it !in filter) }

  val shown = remember(books, query, filter, onPhone) {
    val q = query?.let(::normalizeTitle).orEmpty()
    books.orEmpty()
      .filter { !filtered || matches(it, filter, onPhone) }
      .filter { q.isEmpty() || normalizeTitle("${it.book.title} ${it.book.author.orEmpty()} ${it.book.series.orEmpty()}").contains(q) }
  }
  // Grouped by author (co-written books go with the author who has the most books), then series;
  // books by title (so "Discworld 8" comes before "Discworld 10"). By title, or by date added
  // (newest first): one list, no groups.
  val flat = sort == LibrarySort.TITLE || sort == LibrarySort.ADDED
  val groups = remember(shown, sort) { if (flat) emptyList() else shelves(shown, bySurname = sort == LibrarySort.SURNAME) }
  val byTitle = remember(shown, sort) {
    when (sort) {
      LibrarySort.TITLE -> shown.sortedNaturally { it.book.title }
      LibrarySort.ADDED -> shown.sortedNaturally { it.book.title }.sortedByDescending { it.book.addedAt }
      else -> emptyList()
    }
  }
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
                Icon(Icons.Default.FilterAlt, if (filtered) stringResource(R.string.filter_on) else stringResource(R.string.filter), tint = if (filtered) MaterialTheme.colorScheme.primary else LocalContentColor.current)
              }
            }
            // Ticking keeps the menu open, so several choices can be changed at once.
            DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
              LibraryFilter.groupNames.forEachIndexed { g, groupName ->
                val options = offered(g)
                // No language group for a library in one language.
                if (g == 2 && options.size < 2) return@forEachIndexed
                if (g > 0) HorizontalDivider()
                Text(stringResource(groupName), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(16.dp, 8.dp, 16.dp, 4.dp))
                options.forEach { f ->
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
                  leadingIcon = { Icon(if (s == sort) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked, null) },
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
        ScanStatus(atBottomEdge = current == null, onClick = onWork)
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
            val parts = LibraryFilter.groupNames.indices.mapNotNull { g ->
              // Of what the menu offers: a ticked choice no book has isn't worth saying.
              val inGroup = offered(g)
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
          // One book in the list: tap to play, hold for its menu.
          @Composable
          fun Row(item: BookProgress, inSeries: Boolean = false) = BookRow(
            item,
            downloadProgress = downloading[item.book.id],
            isNew = item.book.addedAt > newSince,
            inSeries = inSeries,
            alsoOnShare = item.book.id in twins,
            onStar = { scope.launch { app.db.books().setStarred(item.book.id, !item.book.starred) } },
            modifier = Modifier.combinedClickable(onClick = { onPlay(item.book.id) }, onLongClick = { actionsFor = item }),
          )
          items(byTitle, key = { it.book.id }) { item ->
            Row(item)
          }
          groups.forEach { shelf ->
            val authorKey = "a:${authorKey(shelf.author)}"
            val authorOpen = isOpen(authorKey)
            stickyHeader(key = authorKey) {
              val unknown = shelf.author == UNKNOWN_AUTHOR
              val name = when {
                unknown -> stringResource(R.string.unknown_author)
                sort == LibrarySort.SURNAME -> surnameFirst(shelf.author)
                else -> shelf.author
              }
              // Touch and hold: something for all their books.
              FoldHeader(name, shelf.count, authorOpen, level = 0, onLongClick = {
                groupFor = BookGroup(name, shelf.series.flatMap { it.second } + shelf.others, if (unknown) "" else shelf.author)
              }, onClick = { toggle(authorKey) })
            }
            if (authorOpen) {
              shelf.series.forEach { (series, list) ->
                // The Polish translation of a series is a row of its own ("Bobiverse (PL)"), which
                // the tidied name alone doesn't tell apart.
                val seriesKey = "s:${authorKey(shelf.author)}/${normalizeTitle(series)}" + if (series.endsWith(" (PL)")) "/pl" else ""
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
                  Row(item, inSeries = true)
                }
              }
              items(shelf.others, key = { it.book.id }) { item ->
                Row(item)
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
