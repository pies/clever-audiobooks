package pl.ninozaur.audiobooks.ui

import android.os.StatFs
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.DownloadWorker

/**
 * Before downloading a book from the computer: how big it is and how much room the phone has
 * where downloads go. Download is off when it won't fit.
 */
@Composable
fun DownloadDialog(book: Book, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val app = context.app
  var size by remember { mutableStateOf<Long?>(null) }
  var sizeKnown by remember { mutableStateOf(true) }
  LaunchedEffect(book.id) {
    val tracks = app.db.books().tracks(book.id)
    // Shares added before sizes were kept have 0 for some files until the next scan.
    sizeKnown = tracks.none { it.size <= 0 }
    size = tracks.sumOf { it.size.coerceAtLeast(0) }
  }
  val free = remember { runCatching { StatFs(app.importer.booksDir.path).availableBytes }.getOrNull() }
  fun bytes(n: Long) = Formatter.formatShortFileSize(context, n)
  val fits = size == null || free == null || !sizeKnown || size!! < free

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Download ${book.title}?", maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          when {
            size == null -> "Book size: …"
            !sizeKnown -> "Book size: at least ${bytes(size!!)}"
            else -> "Book size: ${bytes(size!!)}"
          },
        )
        Text(free?.let { "Free on this phone: ${bytes(it)}" } ?: "Free on this phone: unknown")
        if (!fits) {
          Text("There isn't enough room for this book.", color = MaterialTheme.colorScheme.error)
        } else {
          Text(
            "It plays from the phone afterwards, without WiFi. You can remove the download later.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = { DownloadWorker.enqueue(context, book.id); onDismiss() }, enabled = fits && size != null) { Text("Download") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

/** While a book downloads: stop it, or leave it going. */
@Composable
fun StopDownloadDialog(book: Book, progress: Float, onDismiss: () -> Unit) {
  val context = LocalContext.current
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Downloading ${book.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = { Text("${(progress * 100).toInt()}% done.") },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Keep going") } },
    dismissButton = { TextButton(onClick = { DownloadWorker.cancel(context, book.id); onDismiss() }) { Text("Stop download") } },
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
 * Deletes the phone's copy of a book that is also on the computer. Its place, star and speed stay;
 * it plays from the computer afterwards.
 */
@Composable
fun DeleteLocalCopyDialog(book: Book, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val app = context.app
  val download = book.isRemote
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (download) "Remove the download?" else "Delete the phone copy?") },
    text = {
      Text(
        if (download) "${book.title} stays in the library and plays from the computer, from where you left off."
        else "The files of ${book.title} are deleted from this phone's folder. The book stays in the library and plays " +
          "from the computer, from where you left off."
      )
    },
    confirmButton = {
      TextButton(onClick = {
        // Not the dialog's scope: closing the dialog mustn't stop a delete halfway.
        app.scope.launch {
          runCatching { app.importer.deleteLocalCopy(book) }
            .onFailure { Toast.makeText(context, "Can't delete it: ${it.message}", Toast.LENGTH_LONG).show() }
        }
        onDismiss()
      }) { Text(if (download) "Remove" else "Delete") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
