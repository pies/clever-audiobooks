package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.metadata.nextInSeries

import pl.ninozaur.audiobooks.app

import pl.ninozaur.audiobooks.App
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.AutoDownloadWorker
/** Finished: off the bedside table, and the next in its series goes on (and is downloaded, if set). */
suspend fun markFinished(app: App, book: Book) {
  app.db.books().markFinished(book.id)
  nextInSeries(app.db, book)?.let { next ->
    app.db.books().setStarred(next.id, true)
    AutoDownloadWorker.start(app)
  }
}

suspend fun markNotStarted(app: App, book: Book) = app.db.books().markNotStarted(book.id)
