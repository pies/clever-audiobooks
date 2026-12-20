package pl.ninozaur.audiobooks

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.audio.AudioFiles
import pl.ninozaur.audiobooks.data.AppDatabase
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.library.AutoDownloadWorker
import pl.ninozaur.audiobooks.library.BookImporter
import pl.ninozaur.audiobooks.library.Downloads
import pl.ninozaur.audiobooks.library.LibraryScanWorker
import pl.ninozaur.audiobooks.library.matches
import pl.ninozaur.audiobooks.library.mergeCopies
import pl.ninozaur.audiobooks.metadata.relookWrongPolish
import pl.ninozaur.audiobooks.remote.Shares
import pl.ninozaur.audiobooks.remote.SmbProxy
import pl.ninozaur.audiobooks.report.BugReports
import pl.ninozaur.audiobooks.report.CrashReports
import pl.ninozaur.audiobooks.sync.Sync
import java.io.File

class App : Application() {
  lateinit var db: AppDatabase
  lateinit var importer: BookImporter
  lateinit var files: AudioFiles
  lateinit var downloads: Downloads
  lateinit var settings: Settings

  /**
   * The library, read once for the whole app from its start and kept up to date: screens show it
   * straight away instead of an empty bedside table ("0 books") until their own read finishes.
   * Null until the first read.
   */
  lateinit var library: StateFlow<List<BookProgress>?>
  /** For work that must finish even when the screen that started it goes away. */
  val scope = MainScope()

  /** Books all of whose files are on the phone (they play without the network). */
  val fullyLocal: StateFlow<Set<Long>> by lazy {
    db.books().observeFullyLocal().map { it.toSet() }.stateIn(scope, SharingStarted.Eagerly, emptySet())
  }

  /** Whether a book can play right now: on the phone, or its share answers (a book on a share that's out of reach can't). */
  fun playableNow(book: Book): Boolean =
    !book.isRemote || book.id in fullyLocal.value || Shares.isReachable(book.sourceKey)

  override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

  override fun onCreate() {
    super.onCreate()
    CrashReports.install(this)
    AppLanguage.apply(this)
    db = AppDatabase.create(this)
    library = db.books().observeLibrary().stateIn(scope, SharingStarted.Eagerly, null)
    settings = Settings(getSharedPreferences("settings", MODE_PRIVATE))
    Trail.init(filesDir, settings.activityLog)
    Trail.i("App", "Started: " + BugReports.about().lines().filter { it.isNotBlank() }.joinToString("; "))
    scope.launch(Dispatchers.IO) { CrashReports.check(this@App, settings) }
    scope.launch(Dispatchers.IO) { runCatching { relookWrongPolish(this@App) }.onFailure { Trail.w("Lookup", "Can't correct languages", it) } }
    // SMB files are played and read through a local proxy, which needs each share's login.
    SmbProxy.serverFor = { settings.serverFor(it) }
    // Which shares answer now, and by which address; checked again whenever the network changes.
    Shares.servers = { settings.servers }
    Shares.start(this, scope)
    // Nothing counts as new before the library has ever been opened.
    if (settings.libraryBrowsedAt == 0L) settings.libraryBrowsedAt = System.currentTimeMillis()
    // Until the first scan with this rule: what was new when the library was last opened.
    if (settings.newSince == 0L) settings.newSince = settings.libraryBrowsedAt
    files = AudioFiles(this, settings)
    downloads = Downloads(this, db, settings)
    importer = BookImporter(this, db, settings, files)
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(DOWNLOAD_CHANNEL, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW)
    )
    // After a restore from backup, covers other than chosen ones are missing: forget them, so the
    // scan and the lookup bring them back.
    scope.launch(Dispatchers.IO) {
      db.books().allCopies().filter { b ->
        b.coverUri?.startsWith("file:") == true && !File(Uri.parse(b.coverUri).path!!).exists()
      }.forEach { db.books().forgetCover(it.id) }
      // Copies of one book shown as one now, not at the next scan (after an update that matches them better).
      runCatching { mergeCopies(db) }.onFailure { Trail.w("App", "Merging copies", it) }
    }
    // Rescan on start unless a scan finished in the last 3 hours, and every few hours in the
    // background. (The library's refresh button, and new folders, scan straight away.)
    LibraryScanWorker.startIfStale(this)
    LibraryScanWorker.schedule(this)
    AutoDownloadWorker.schedule(this)
    Sync.init(this)
  }

  companion object {
    const val DOWNLOAD_CHANNEL = "downloads"
  }
}

val Context.app: App get() = applicationContext as App
