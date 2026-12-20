package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.metadata.LookupApi
import pl.ninozaur.audiobooks.metadata.firstAuthor

import pl.ninozaur.audiobooks.R
import androidx.compose.ui.res.stringResource
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
/** Covers from the book services to choose from, plus one from the phone's photos. */
@Composable
fun CoverChooser(book: Book, onDismiss: () -> Unit) {
  val context = LocalContext.current
  var choices by remember { mutableStateOf<List<LookupApi.Cover>?>(null) }
  LaunchedEffect(book.id) { choices = LookupApi.covers(book.title, firstAuthor(book.author), book.language) }

  fun use(uri: Uri) {
    context.app.scope.launch {
      runCatching { context.app.importer.setCustomCover(book.id, uri) }
        .onFailure { Toast.makeText(context, context.getString(R.string.cant_get_cover, it.message ?: ""), Toast.LENGTH_LONG).show() }
    }
    onDismiss()
  }
  val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(::use) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.cover_for, book.title), maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = {
      Column {
        LazyVerticalGrid(
          columns = GridCells.Fixed(3),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.heightIn(max = 480.dp),
        ) {
          item {
            Box(
              Modifier.aspectRatio(0.7f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
              contentAlignment = Alignment.Center,
            ) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.AddPhotoAlternate, null)
                Text(stringResource(R.string.photos), style = MaterialTheme.typography.labelSmall)
              }
            }
          }
          items(choices.orEmpty(), key = { it.url }) { c ->
            Column(Modifier.clickable { use(Uri.parse(c.url)) }) {
              AsyncImage(
                model = c.url, contentDescription = c.label, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(0.7f).clip(RoundedCornerShape(8.dp)),
              )
              Text(c.source, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
        when {
          choices == null -> Row { CircularProgressIndicator(Modifier.padding(top = 12.dp).size(24.dp)) }
          choices!!.isEmpty() && LookupApi.enabled -> Text(stringResource(R.string.no_covers), modifier = Modifier.padding(top = 12.dp))
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
  )
}

@Composable
private fun Row(content: @Composable () -> Unit) =
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { content() }
