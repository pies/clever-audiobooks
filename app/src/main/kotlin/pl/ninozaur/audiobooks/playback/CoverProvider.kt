package pl.ninozaur.audiobooks.playback

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import kotlinx.coroutines.runBlocking
import pl.ninozaur.libs.media.ReadOnlyFileProvider
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book

/**
 * Serves book covers as content://<package>.covers/<bookId>, read-only. Android Auto and the
 * system media controls load artwork through a content URI, and can't read the app's own files
 * or the phone folders it was given access to.
 */
class CoverProvider : ReadOnlyFileProvider() {
  override fun open(uri: Uri): ParcelFileDescriptor {
    val ctx = context!!
    val id = uri.lastPathSegment?.toLongOrNull() ?: notFound()
    val cover = runBlocking { ctx.app.db.books().book(id) }?.coverUri?.let(Uri::parse) ?: notFound()
    return if (cover.scheme == "file") ParcelFileDescriptor.open(File(cover.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
    else ctx.contentResolver.openFileDescriptor(cover, "r") ?: notFound()
  }

  companion object {
    fun uriFor(context: Context, book: Book): Uri? =
      book.coverUri?.let { Uri.parse("content://${context.packageName}.covers/${book.id}") }
  }
}
