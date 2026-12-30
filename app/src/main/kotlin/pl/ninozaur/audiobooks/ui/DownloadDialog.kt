package pl.ninozaur.audiobooks.ui

import android.os.StatFs
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.DownloadWorker

/**
 * Before downloading books from the computer (one, or all of an author's): how big they are and how
 * much room the phone has where downloads go. Download is off when they won't fit.
 */
@Composable
fun DownloadDialog(books: List<Book>, title: String, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val app = context.app
  var size by remember { mutableStateOf<Long?>(null) }
  LaunchedEffect(books) { size = books.sumOf { b -> app.db.books().tracks(b.id).sumOf { it.size.coerceAtLeast(0) } } }
  val free = remember { runCatching { StatFs(app.downloads.booksDir.path).availableBytes }.getOrNull() }
  fun bytes(n: Long) = Formatter.formatShortFileSize(context, n)
  val fits = size == null || free == null || size!! < free

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(size?.let { stringResource(R.string.book_size, bytes(it)) } ?: stringResource(R.string.book_size_unknown))
        Text(free?.let { stringResource(R.string.free_space, bytes(it)) } ?: stringResource(R.string.free_space_unknown))
        if (!fits) {
          Text(stringResource(R.string.no_room), color = MaterialTheme.colorScheme.error)
        } else {
          Text(
            stringResource(R.string.download_about),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = { books.forEach { DownloadWorker.enqueue(context, it.id) }; onDismiss() }, enabled = fits && size != null) { Text(stringResource(R.string.download)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
  )
}

/** While a book downloads: stop it, or leave it going. */
@Composable
fun StopDownloadDialog(book: Book, progress: Float, onDismiss: () -> Unit) {
  val context = LocalContext.current
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.downloading_title, book.title), maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = { Text(stringResource(R.string.percent_done, (progress * 100).toInt())) },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.keep_going)) } },
    dismissButton = { TextButton(onClick = { DownloadWorker.cancel(context, book.id); onDismiss() }) { Text(stringResource(R.string.stop_download)) } },
  )
}

/** Book ids shown in the library that hide a copy on the computer: the shown one is on the phone too. */
@Composable
fun rememberShareTwins(): Set<Long> {
  val app = LocalContext.current.app
  val hidden by remember { app.db.books().observeHidden() }.collectAsState(initial = emptyList())
  return remember(hidden) { hidden.filter { it.isRemote }.mapNotNull { it.hiddenBy }.toSet() }
}

/**
 * Deletes the phone's copy of a book. One also on the computer keeps its place, star and speed and
 * plays from the computer afterwards; one only on the phone leaves the library (said plainly first).
 */
@Composable
fun DeleteLocalCopyDialog(book: Book, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val app = context.app
  val download = book.isRemote
  val onlyHere = !download && book.id !in rememberShareTwins()
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        when {
          download -> stringResource(R.string.remove_download_q)
          onlyHere -> stringResource(R.string.delete_only_copy_q, book.title)
          else -> stringResource(R.string.delete_copy_q)
        }
      )
    },
    text = {
      Text(
        when {
          download -> stringResource(R.string.remove_download_about, book.title)
          onlyHere -> stringResource(R.string.delete_only_copy_about)
          else -> stringResource(R.string.delete_copy_about, book.title)
        }
      )
    },
    confirmButton = {
      TextButton(onClick = {
        // Not the dialog's scope: closing the dialog mustn't stop a delete halfway.
        app.scope.launch {
          runCatching { app.downloads.deleteLocalCopy(book) }
            .onFailure { Toast.makeText(context, context.getString(R.string.cannot_delete, it.message ?: ""), Toast.LENGTH_LONG).show() }
        }
        onDismiss()
      }) { Text(if (download) stringResource(R.string.remove) else stringResource(R.string.delete)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
  )
}
