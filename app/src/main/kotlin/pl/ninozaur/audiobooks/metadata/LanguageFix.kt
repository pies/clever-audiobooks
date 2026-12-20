package pl.ninozaur.audiobooks.metadata

import android.content.Context
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book

/**
 * Once: until 2026-12-16 the lookup service took some English books for Polish (Wikidata keeps
 * their English title only as a name for all languages, "Unseen Academicals"), and described them
 * in Polish. A looked-up language stays, so those books stayed Polish, each in a "(PL)" series of
 * its own. Books the lookup made Polish whose titles have no Polish letters are looked up again,
 * without a language; a Polish-lettered series of such a book came from the same answer and goes
 * too. Polish titles without Polish letters ("Kosiarz") just come back Polish (or are listened to
 * again, where the lookup can't tell).
 */
suspend fun relookWrongPolish(context: Context) {
  val settings = context.app.settings
  if (settings.libraryFixes >= 1) return
  val dao = context.app.db.books()
  val books = (dao.allCopies() + dao.hiddenBooks()).distinctBy { it.id }
  val suspect = books.filter(::maybeWrongPolish)
  for (b in suspect) dao.relook(b.id, clearSeries = b.series?.let { POLISH_LETTERS.containsMatchIn(it) } == true)
  settings.libraryFixes = 1
  Trail.i("Lookup", "Looking up again ${suspect.size} books that may have been taken for Polish by mistake")
  if (suspect.isNotEmpty()) LookupWorker.start(context)
}

internal fun maybeWrongPolish(b: Book): Boolean =
  b.language == "pl" && b.lookedUp && !POLISH_LETTERS.containsMatchIn(b.title)
