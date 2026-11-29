package pl.ninozaur.audiobooks.ui

import android.os.StatFs
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.library.DownloadWorker

/** An author's or a series' books, for doing something with all of them. [search] is what shops look for. */
data class BookGroup(val title: String, val books: List<BookProgress>, val search: String)

/**
 * What can be done with all of an author's (or a series') books: the bedside table, downloads,
 * finished or not started, shops, hiding. Marking finished or not started asks first: it loses
 * where the listener is in each.
 */
@Composable
fun GroupActions(group: BookGroup, downloading: Map<Long, Float>, onDismiss: () -> Unit, onHidden: (List<pl.ninozaur.audiobooks.data.Book>) -> Unit) {
  val context = LocalContext.current
  val app = context.app
  val books = group.books.map { it.book }
  var confirm by remember { mutableStateOf<String?>(null) }
  var shopping by remember { mutableStateOf(false) }
  if (shopping) {
    StoreSearchDialog(group.search, onDismiss = onDismiss)
    return
  }

  val toDownload = books.filter { it.isRemote && !it.isDownloaded && it.id !in downloading }
  when (confirm) {
    "finished", "notStarted" -> {
      val finished = confirm == "finished"
      // In series order: each finished book puts the next on the bedside table, and the next one
      // marked takes it off again, so only the book after the last one stays there.
      val which = (if (finished) books.filter { !it.finished } else books.filter { it.finished || it.lastPlayedAt > 0 })
        .sortedWith(compareBy({ it.series }, { it.seriesIndex }))
      AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(if (finished) R.plurals.group_finished_q else R.plurals.group_not_started_q, which.size, which.size)) },
        text = { Text(stringResource(R.string.group_lost_places)) },
        confirmButton = {
          TextButton(onClick = {
            app.scope.launch { which.forEach { if (finished) markFinished(app, it) else markNotStarted(app, it) } }
            onDismiss()
          }) { Text(stringResource(R.string.mark)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
      )
      return
    }
    "download" -> {
      var size by remember { mutableStateOf<Long?>(null) }
      LaunchedEffect(Unit) { size = toDownload.sumOf { b -> app.db.books().tracks(b.id).sumOf { it.size.coerceAtLeast(0) } } }
      val free = remember { runCatching { StatFs(app.importer.booksDir.path).availableBytes }.getOrNull() }
      fun bytes(n: Long) = Formatter.formatShortFileSize(context, n)
      val fits = size == null || free == null || size!! < free
      AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.group_download_q, toDownload.size, toDownload.size)) },
        text = {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            size?.let { Text(stringResource(R.string.book_size, bytes(it))) }
            Text(free?.let { stringResource(R.string.free_space, bytes(it)) } ?: stringResource(R.string.free_space_unknown))
            if (!fits) Text(stringResource(R.string.no_room), color = MaterialTheme.colorScheme.error)
          }
        },
        confirmButton = {
          TextButton(onClick = { toDownload.forEach { DownloadWorker.enqueue(context, it.id) }; onDismiss() }, enabled = fits && size != null) {
            Text(stringResource(R.string.download))
          }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
      )
      return
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(group.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = {
      Column {
        Text(
          pluralStringResource(R.plurals.books_count, books.size, books.size),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val allStarred = books.all { it.starred }
        MenuRow(if (allStarred) Icons.Default.StarBorder else Icons.Default.Star, stringResource(if (allStarred) R.string.group_untable else R.string.group_table)) {
          app.scope.launch { books.forEach { app.db.books().setStarred(it.id, !allStarred) } }
          onDismiss()
        }
        MenuRow(Icons.Default.ShoppingBag, stringResource(R.string.group_find_more, group.title)) { shopping = true }
        if (toDownload.isNotEmpty()) MenuRow(Icons.Default.Download, stringResource(R.string.group_download)) { confirm = "download" }
        val going = books.filter { it.id in downloading }
        if (going.isNotEmpty()) MenuRow(Icons.Default.Close, stringResource(R.string.stop_download)) { going.forEach { DownloadWorker.cancel(context, it.id) }; onDismiss() }
        val downloaded = books.filter { it.isRemote && it.isDownloaded }
        if (downloaded.isNotEmpty()) MenuRow(Icons.Default.DeleteOutline, stringResource(R.string.group_remove_downloads)) {
          app.scope.launch { downloaded.forEach { app.importer.removeDownload(it) } }
          onDismiss()
        }
        if (books.any { !it.finished }) MenuRow(Icons.Default.DoneAll, stringResource(R.string.group_finished)) { confirm = "finished" }
        if (books.any { it.finished || it.lastPlayedAt > 0 }) MenuRow(Icons.Default.RestartAlt, stringResource(R.string.group_not_started)) { confirm = "notStarted" }
        MenuRow(Icons.Default.VisibilityOff, stringResource(R.string.group_hide)) {
          app.scope.launch { books.forEach { app.db.books().setHidden(it.id, true) } }
          onHidden(books)
          onDismiss()
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
  )
}
