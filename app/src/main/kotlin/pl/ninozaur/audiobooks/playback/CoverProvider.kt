package pl.ninozaur.audiobooks.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book

/**
 * Serves book covers as content://<package>.covers/<bookId>, read-only. Android Auto and the
 * system media controls load artwork through a content URI, and can't read the app's own files
 * or the phone folders it was given access to.
 */
class CoverProvider : ContentProvider() {
  override fun onCreate() = true

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    if (mode != "r") throw SecurityException("Read only")
    val ctx = context!!
    val id = uri.lastPathSegment?.toLongOrNull() ?: throw FileNotFoundException()
    val cover = runBlocking { ctx.app.db.books().book(id) }?.coverUri?.let(Uri::parse) ?: throw FileNotFoundException()
    return if (cover.scheme == "file") ParcelFileDescriptor.open(File(cover.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
    else ctx.contentResolver.openFileDescriptor(cover, "r") ?: throw FileNotFoundException()
  }

  override fun getType(uri: Uri) = "image/*"
  override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
  override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

  companion object {
    fun uriFor(context: Context, book: Book): Uri? =
      book.coverUri?.let { Uri.parse("content://${context.packageName}.covers/${book.id}") }
  }
}
