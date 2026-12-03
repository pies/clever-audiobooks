package pl.ninozaur.audiobooks.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.library.authorKey
import pl.ninozaur.audiobooks.library.formatIndex
import pl.ninozaur.audiobooks.library.searchBooks
import pl.ninozaur.audiobooks.library.shelves
import pl.ninozaur.audiobooks.remote.Shares

/** What Android Auto shows to browse: its tabs, the books in them, and how far each was listened to. */
class CarLibrary(private val context: Context) {
  private val db get() = context.app.db.books()

  /**
   * The books that can play now: on the phone (at least the file to go on from), or on a share that
   * answers. The car offers only these.
   */
  suspend fun available(): Set<Long> {
    Shares.checked()
    val onPhone = db.fullyLocal().toSet() + db.nextLocal()
    return db.books().filter { !it.isRemote || it.id in onPhone || Shares.isReachable(it.sourceKey) }.map { it.id }.toSet()
  }

  /** Books matching a search, of those that can play now. */
  suspend fun search(query: String): List<Book> = available().let { now -> searchBooks(db.books().filter { it.id in now }, query) }

  /** The top of the car's browser. */
  fun root() = folder(ROOT, context.getString(R.string.car_root))

  /**
   * The car's book browser. The four sections are Android Auto's tabs (with icons); the bedside
   * table and recent books are cover grids, the rest lists. Each book shows how far it's been
   * listened to, and an author's series are folders of their own, in order.
   */
  suspend fun children(parentId: String): List<MediaItem> {
    suspend fun withProgress(books: List<Book>): List<MediaItem> {
      val played = db.library().associate { it.book.id to it.playedMs }
      return books.map { bookItem(it, played[it.id]) }
    }
    val now = if (parentId == ROOT) emptySet() else available()
    suspend fun books() = db.books().filter { it.id in now }
    suspend fun shelves() = shelves(db.library().filter { it.book.id in now })
    return when {
      parentId == ROOT -> listOf(
        folder(BEDSIDE, context.getString(R.string.home_title), icon = R.drawable.ic_bedtime, playables = GRID),
        folder(RECENT, context.getString(R.string.car_recent), icon = R.drawable.ic_tab_recent, playables = GRID),
        folder(AUTHORS, context.getString(R.string.car_authors), icon = R.drawable.ic_tab_authors, folders = LIST),
        folder(ALL, context.getString(R.string.car_all), icon = R.drawable.ic_tab_all, playables = LIST),
      )
      parentId == BEDSIDE -> withProgress(books().filter { it.starred }.sortedByDescending { it.lastPlayedAt })
      parentId == RECENT -> withProgress(db.recent(Int.MAX_VALUE).filter { it.id in now }.take(10))
      parentId == ALL -> withProgress(books())
      parentId == AUTHORS -> shelves().map {
        folder("$AUTHOR${authorKey(it.author)}", it.author, "${it.count} books", folders = LIST, playables = LIST)
      }
      parentId.startsWith(AUTHOR) -> {
        val key = parentId.removePrefix(AUTHOR)
        shelves().firstOrNull { authorKey(it.author) == key }?.let { shelf ->
          shelf.series.map { (name, books) -> folder("$SERIES$key|$name", name, "${books.size} books", playables = LIST) } +
            shelf.others.map { bookItem(it.book, it.playedMs) }
        }.orEmpty()
      }
      parentId.startsWith(SERIES) -> {
        val (key, name) = parentId.removePrefix(SERIES).split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        shelves().firstOrNull { authorKey(it.author) == key }?.series?.firstOrNull { it.first == name }?.second
          ?.map { bookItem(it.book, it.playedMs) }.orEmpty()
      }
      else -> emptyList()
    }
  }

  /**
   * A folder in the car's browser. [folders] and [playables] say how Android Auto lays out what's
   * inside it (list or grid); [icon] shows on its tab.
   */
  private fun folder(id: String, title: String, subtitle: String? = null, icon: Int? = null, folders: Int? = null, playables: Int? = null) =
    MediaItem.Builder()
      .setMediaId(id)
      .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setIsBrowsable(true).setIsPlayable(false)
          .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS)
          .apply { icon?.let { setArtworkUri(Uri.parse("android.resource://${context.packageName}/$it")) } }
          .setExtras(Bundle().apply {
            folders?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it) }
            playables?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, it) }
          })
          .build()
      ).build()

  /**
   * A book in the car's lists, with how far it's been listened to ([playedMs], when known: Android
   * Auto draws it as a bar, and marks finished books).
   */
  fun bookItem(book: Book, playedMs: Long? = null) = MediaItem.Builder()
    .setMediaId("book:${book.id}")
    .setMediaMetadata(
      MediaMetadata.Builder().setTitle(book.title).setArtist(book.author).setAlbumTitle(book.title)
        .setSubtitle(book.series?.let { s -> s + (book.seriesIndex?.let { " #${formatIndex(it)}" } ?: "") } ?: book.author.orEmpty())
        .setExtras(Bundle().apply {
          val fraction = if (book.durationMs > 0 && playedMs != null) (playedMs.toDouble() / book.durationMs).coerceIn(0.0, 1.0) else null
          putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, when {
            book.finished -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
            (playedMs ?: 0) > 0 || book.lastPlayedAt > 0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
            else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
          })
          if (!book.finished && fraction != null && fraction > 0) putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, fraction)
        })
        .setArtworkUri(CoverProvider.uriFor(context, book))
        .setIsBrowsable(false).setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK).build()
    ).build()


  companion object {
    private const val ROOT = "root"
    private const val BEDSIDE = "bedside"
    private const val RECENT = "recent"
    private const val AUTHORS = "authors"
    private const val AUTHOR = "author:"
    private const val SERIES = "series:"
    private const val LIST = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
    private const val GRID = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
    private const val ALL = "all"
    val CAR_PACKAGES = setOf("com.google.android.projection.gearhead", "com.google.android.apps.automotive.media")
  }
}

/** One file of a book, as the player's queue holds it. */
internal fun trackItem(context: Context, book: Book, track: Track, name: String = track.title) = MediaItem.Builder()
  .setMediaId("book:${book.id}:${track.idx}")
  .setUri(Uri.parse(pl.ninozaur.audiobooks.remote.streamUrl(track.playUri)))
  .setMediaMetadata(
    MediaMetadata.Builder()
      .setTitle(name)
      .setArtist(book.author)
      .setAlbumTitle(book.title)
      .setDisplayTitle(book.title)
      .setSubtitle(name)
      .setArtworkUri(CoverProvider.uriFor(context, book))
      .setTrackNumber(track.idx + 1)
      .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
      .build()
  ).build()
