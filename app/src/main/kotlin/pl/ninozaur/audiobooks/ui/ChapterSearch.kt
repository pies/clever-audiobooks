package pl.ninozaur.audiobooks.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.chapters.WhisperChapterWorker
import pl.ninozaur.audiobooks.data.Book

/**
 * "Find chapters now" for a book whose files carry no chapter list and have a long one in them
 * (shorter files are taken as chapters already); "again" once it has been listened to. Null: not
 * offered.
 */
@Composable
fun chapterSearchLabel(book: Book): String? {
  val db = LocalContext.current.app.db.books()
  val chapters by remember(book.id) { db.observeChapters(book.id) }.collectAsState(initial = null)
  val tracks by remember(book.id) { db.observeTracks(book.id) }.collectAsState(initial = null)
  val ch = chapters ?: return null
  val tr = tracks ?: return null
  if (ch.any { it.source == "file" } || tr.none { it.durationMs >= 20 * 60_000L }) return null
  return stringResource(if (book.whisperChecked) R.string.find_chapters_again else R.string.find_chapters_now)
}

/** Listens for the book's chapter announcements straight away; the status line shows how far it got. */
fun findChaptersNow(context: Context, book: Book) {
  WhisperChapterWorker.startFor(context, book.id)
  Toast.makeText(context, context.getString(R.string.finding_chapters_in, book.title), Toast.LENGTH_SHORT).show()
}
