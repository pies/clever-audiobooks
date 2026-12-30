package pl.ninozaur.audiobooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.App
import pl.ninozaur.audiobooks.BuildConfig
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.library.DownloadWorker
import pl.ninozaur.audiobooks.metadata.firstAuthor

/** Says a book was hidden, with Undo, which shows it again. */
fun undoHide(scope: CoroutineScope, snackbar: SnackbarHostState, app: App, book: Book) {
  scope.launch {
    val r = snackbar.showSnackbar(app.getString(R.string.hidden_snack, book.title), actionLabel = app.getString(R.string.undo), duration = SnackbarDuration.Long)
    if (r == SnackbarResult.ActionPerformed) app.db.books().setHidden(book.id, false)
  }
}

/** What can be done with a book: choose a cover; download or remove the download of one on a share. */
@Composable
fun BookActions(item: BookProgress, downloading: Map<Long, Float>, onDismiss: () -> Unit, onHide: (Book) -> Unit = {}) {
  val context = LocalContext.current
  val app = context.app
  val scope = rememberCoroutineScope()
  val b = item.book
  val isDownloading = b.id in downloading
  var choosingCover by remember { mutableStateOf(false) }
  var shopping by remember { mutableStateOf(false) }
  var deleting by remember { mutableStateOf(false) }
  if (deleting) {
    DeleteLocalCopyDialog(b, onDismiss = onDismiss)
    return
  }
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
        MenuRow(Icons.Default.AddPhotoAlternate, stringResource(R.string.choose_cover)) { choosingCover = true }
        // For a book in a series, this looks for the series, so the next book is easy to find.
        if (BuildConfig.SHOPS) MenuRow(Icons.Default.ShoppingBag, if (b.series != null) stringResource(R.string.find_more_of, b.series) else stringResource(R.string.find_in_stores)) { shopping = true }
        chapterSearchLabel(b)?.let { label -> MenuRow(Icons.Default.Hearing, label) { findChaptersNow(context, b); onDismiss() } }
        if (!b.finished) MenuRow(Icons.Default.DoneAll, stringResource(R.string.mark_finished)) { app.scope.launch { markFinished(app, b) }; onDismiss() }
        if (b.finished || b.lastPlayedAt > 0) MenuRow(Icons.Default.RestartAlt, stringResource(R.string.mark_not_started)) { app.scope.launch { markNotStarted(app, b) }; onDismiss() }
        if (b.isRemote) {
          when {
            isDownloading -> MenuRow(Icons.Default.Close, stringResource(R.string.stop_download)) { DownloadWorker.cancel(context, b.id); onDismiss() }
            b.isDownloaded -> MenuRow(Icons.Default.DeleteOutline, stringResource(R.string.remove_download)) { app.scope.launch { app.downloads.removeDownload(b) }; onDismiss() }
            else -> MenuRow(Icons.Default.Download, stringResource(R.string.download)) { DownloadWorker.enqueue(context, b.id); onDismiss() }
          }
        }
        // A book in a phone folder: its files can go (it plays from the computer after, if it's there too).
        if (!b.isRemote) MenuRow(Icons.Default.DeleteOutline, stringResource(R.string.delete_from_phone)) { deleting = true }
        // Hidden books leave the library, the bedside table, the car and search; Settings lists them.
        MenuRow(Icons.Default.VisibilityOff, stringResource(R.string.hide)) { app.scope.launch { app.db.books().setHidden(b.id, true) }; onHide(b); onDismiss() }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
  )
}

/** One choice in a book's menu: an icon and what it does. */
@Composable
internal fun MenuRow(icon: ImageVector, text: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.width(16.dp))
    Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}
