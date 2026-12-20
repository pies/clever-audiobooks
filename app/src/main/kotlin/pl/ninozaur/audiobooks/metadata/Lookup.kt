package pl.ninozaur.audiobooks.metadata

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.audio.LanguageWorker
import pl.ninozaur.audiobooks.audio.Whisper
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Name
import pl.ninozaur.audiobooks.library.normalizeTitle
import java.util.concurrent.TimeUnit

/**
 * Looks up series, numbers, languages and covers of books not yet looked up, one book at a time,
 * through the lookup service ([LookupApi]), which asks the catalogues and shops. Fills in only what
 * the book lacks: a series or number in the name, or a cover from the files, stays. Without the
 * service (a build without its address), books aren't looked up.
 */
class LookupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!LookupApi.enabled) return Result.success()
    val dao = applicationContext.app.db.books()
    while (true) {
      val book = dao.nextToLookUp() ?: run {
        // Books queued by the lookup service: wake up when the next one is due.
        dao.nextLookupDue()?.let { due -> startLater(applicationContext, due - System.currentTimeMillis()) }
        // Books the lookup couldn't place in a language: Whisper listens to them.
        if (dao.countWithoutLanguage() > 0) LanguageWorker.start(applicationContext)
        return Result.success()
      }
      // The language from the tags (of this copy or another); else the service works it out.
      val language = book.language ?: dao.allCopies().firstOrNull { it.hiddenBy == book.id && it.language != null }?.language
      val a = try {
        LookupApi.lookup(book.title, firstAuthor(book.author), language, hasCover = book.coverUri != null)
      } catch (busy: LookupApi.Busy) {
        // The service asks to wait: carry on then.
        Trail.i("Lookup", busy.message.orEmpty())
        startLater(applicationContext, busy.retryAfterS * 1000L)
        return Result.success()
      } ?: return Result.retry() // unreachable: later
      val lang = language ?: a.language
      Trail.i("Lookup", "${book.title}: ${a.series ?: "no series"}${a.index?.let { " #$it" } ?: ""}, ${lang ?: "language unknown"}${if (a.pending) ", more to come" else ""}")
      if (a.pending && book.lookupTries < MAX_TRIES) {
        // Queued for the shops: what's known now goes in, and the book is asked again later,
        // waiting twice as long each time (up to an hour).
        val waitS = (maxOf(a.retryAfterS, 30).toLong() shl book.lookupTries).coerceAtMost(3_600)
        save(book, a.series, a.index, a.coverUrl, lang, again = System.currentTimeMillis() + waitS * 1000)
      } else save(book, a.series, a.index, a.coverUrl, lang)
      learnNames(book, a.title, listOfNotNull(a.author))
    }
  }

  /**
   * Fills what the book lacks (a series, number, cover or language it has stays) and marks it
   * looked up — or, with [again], to be asked again at that time.
   */
  private suspend fun save(book: Book, series: String?, seriesIndex: Float?, coverUrl: String?, language: String?, again: Long? = null) {
    val app = applicationContext.app
    val dao = app.db.books()
    val cover = if (book.coverUri == null) coverUrl?.let { app.importer.downloadCover(book.sourceKey, it) } else null
    val fresh = dao.book(book.id) ?: return
    // Whichever source said so, a publisher's collection or the author's name isn't a series.
    val real = series?.takeIf { !notSeries(it, book.author) }
    dao.upsertBook(
      fresh.copy(
        series = fresh.series ?: real,
        seriesIndex = fresh.seriesIndex ?: seriesIndex.takeIf { real != null },
        coverUri = fresh.coverUri ?: cover,
        language = fresh.language ?: language,
        lookedUp = again == null,
        lookupAfter = again ?: 0,
        lookupTries = if (again != null) fresh.lookupTries + 1 else 0,
      )
    )
  }

  /**
   * Remembers how the lookup spells the book's authors and title, and respells the books:
   * all of them when an author is new (so "Iain M Banks" is fixed everywhere), else just this one.
   */
  private suspend fun learnNames(book: Book, title: String?, theirAuthors: List<String>) {
    val app = applicationContext.app
    val names = app.db.names()
    var newAuthor = false
    for (a in authors(book.author)) {
      val theirs = theirAuthors.flatMap(::authors).firstOrNull { sameAuthor(a, it) } ?: continue
      if (names.add(Name(authorNameKey(a), theirs, LookupApi.NAME)) != -1L) newAuthor = true
      names.add(Name(authorNameKey(theirs), theirs, LookupApi.NAME))
    }
    val known = names.all().associate { it.key to it.value }
    val author = canonicalAuthor(book.author, known)
    // Only spelling: accents, punctuation, capitals; never another title. Brackets don't count when
    // comparing, so a name that adds some ("Roadkill (Original Recording)") isn't learned either.
    val t = title
    fun brackets(s: String) = s.count { it == '(' || it == '[' }
    if (t != null && t != book.title && normalizeTitle(t) == normalizeTitle(book.title) && brackets(t) <= brackets(book.title)) {
      names.add(Name(titleNameKey(author, book.title), t, LookupApi.NAME))
    }
    val all = names.all().associate { it.key to it.value }
    val dao = app.db.books()
    val books = if (newAuthor) dao.books() else listOfNotNull(dao.book(book.id))
    for (b in books) {
      val a = canonicalAuthor(b.author, all)
      val respelled = b.copy(author = a, title = canonicalTitle(a, b.title, all))
      if (respelled != b) dao.upsertBook(respelled)
    }
  }

  companion object {
    /** How many times a book is asked again while the lookup service's queue works on it. */
    const val MAX_TRIES = 8

    /** Runs again in [delayMs], for books the lookup service queued. */
    fun startLater(context: Context, delayMs: Long) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        "lookup-later",
        ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<LookupWorker>()
          .setInitialDelay(delayMs.coerceAtLeast(5_000), TimeUnit.MILLISECONDS)
          .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
          .build(),
      )
    }

    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        "lookup",
        ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<LookupWorker>()
          .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
          .build(),
      )
    }
  }
}

/** Publishers' collections ("Dzieła Stanisława Lema", "Wielka kolekcja", "Lektury"): not series. */
internal val COLLECTION = Regex("""(?i)kolekcj|lektur|bestseller|klasyka|biblioteka|dzieła|pisma|utwory|wybór""")

/** A "series" that's really a publisher's collection, or the author's own name. */
fun notSeries(series: String, author: String?): Boolean =
  COLLECTION.containsMatchIn(series) || authors(author).any { authorKey(it) == authorKey(series) }
