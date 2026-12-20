package pl.ninozaur.audiobooks.ui

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import java.util.Locale

/**
 * A store's search page. The app doesn't read store pages (upolujebooka.pl is behind a bot check,
 * and others have no API); it opens them in a browser tab where you compare prices and buy, then
 * open or share the downloaded zip with the app.
 */
data class Store(val name: String, @StringRes val note: Int, val searchUrl: (String) -> String)

private val ALL_STORES = listOf(
  Store("upolujebooka.pl", R.string.store_upoluj) { q ->
    // Its search pages are /szukaj,<phrase>.html.
    "https://upolujebooka.pl/szukaj," + Uri.encode(q.trim()) + ".html"
  },
  Store("Libro.fm", R.string.store_librofm) { q -> "https://libro.fm/search?q=" + Uri.encode(q.trim()) },
)

/** The stores, the Polish one first on a phone in Polish, else last. */
val STORES: List<Store>
  get() = if (Locale.getDefault().language == "pl") ALL_STORES else ALL_STORES.reversed()

fun openStore(context: Context, store: Store, query: String) {
  CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(store.searchUrl(query)))
}

/** Asks what to look for (pre-filled, e.g. with a book's author and title) and which store to search. */
@Composable
fun StoreSearchDialog(initial: String, onDismiss: () -> Unit) {
  val context = LocalContext.current
  var query by remember { mutableStateOf(initial) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.find_to_buy)) },
    text = {
      Column {
        OutlinedTextField(
          query, { query = it },
          label = { Text(stringResource(R.string.title_or_author)) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) { openStore(context, STORES.first(), query); onDismiss() } }),
          modifier = Modifier.fillMaxWidth(),
        )
        STORES.forEach { store ->
          ListItem(
            headlineContent = { Text(store.name) },
            supportingContent = { Text(stringResource(store.note)) },
            modifier = Modifier.padding(top = 4.dp).clickable(enabled = query.isNotBlank()) {
              openStore(context, store, query)
              onDismiss()
            },
          )
        }
        Text(
          stringResource(R.string.after_buying),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(top = 8.dp),
        )
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
  )
}
