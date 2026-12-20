package pl.ninozaur.audiobooks.playback

import android.content.Context

/**
 * While the sleep timer runs: the book, and where the listener last did something, kept on disk.
 * Android sometimes closes the app while it plays (for memory, mostly), and the timer never ends;
 * at the next start the "Fell asleep?" offer comes anyway.
 */
class AwakePoint(context: Context) {
  private val prefs = context.getSharedPreferences("sleep", Context.MODE_PRIVATE)

  /** Where the listener last did something in a book (file, position); null: the timer is off or done. */
  fun keep(bookId: Long?, at: Pair<Int, Long>?) = prefs.edit().apply {
    if (at == null || bookId == null) clear() else putLong("book", bookId).putInt("track", at.first).putLong("ms", at.second)
  }.apply()

  /** The point kept by a run the app was closed during (book, file, position), taken once. */
  fun takeLeftOver(): Triple<Long, Int, Long>? {
    if (!prefs.contains("book")) return null
    val point = Triple(prefs.getLong("book", 0), prefs.getInt("track", 0), prefs.getLong("ms", 0))
    prefs.edit().clear().apply()
    return point
  }
}
