package pl.ninozaur.audiobooks.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.ChapterWorker
import pl.ninozaur.audiobooks.library.LanguageWorker
import pl.ninozaur.audiobooks.library.LibraryScanWorker
import pl.ninozaur.audiobooks.library.LookupApi
import pl.ninozaur.audiobooks.library.Sync
import pl.ninozaur.audiobooks.library.WhisperChapterWorker

/** How many books of a queue are named; the rest are counted. */
private const val SHOWN = 8

/**
 * What the app does in the background, opened from the status bar: for each kind of work, how much
 * is done, what's being done now, and what's next, in the order the app will take it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val app = context.app
  val wm = remember { WorkManager.getInstance(context) }
  val library by app.library.collectAsState()
  val books = library.orEmpty().map { it.book }
  val whisperQueue by remember { app.db.books().observeWhisperQueue(WhisperChapterWorker.MIN_TRACK_MS) }.collectAsState(initial = emptyList())
  val downloading = rememberDownloads()
  val sync by Sync.status.collectAsState()

  fun running(infos: List<WorkInfo>) = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
  val scan = running(remember { wm.getWorkInfosByTagFlow(LibraryScanWorker.TAG) }.collectAsState(initial = emptyList()).value)
  val lookup = running(remember { wm.getWorkInfosForUniqueWorkFlow("lookup") }.collectAsState(initial = emptyList()).value +
    remember { wm.getWorkInfosForUniqueWorkFlow("lookup-later") }.collectAsState(initial = emptyList()).value)
  val language = running(remember { wm.getWorkInfosForUniqueWorkFlow(LanguageWorker.NAME) }.collectAsState(initial = emptyList()).value)
  val chapters = running(remember { wm.getWorkInfosForUniqueWorkFlow(ChapterWorker.NAME) }.collectAsState(initial = emptyList()).value)
  val spoken = running(remember { wm.getWorkInfosByTagFlow(WhisperChapterWorker.TAG) }.collectAsState(initial = emptyList()).value)
  // "Asked again at…" and "5 min ago" stay current.
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
  val clock = remember { DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()) }

  // The queues, in the order each worker takes its books.
  val toLookUp = books.filter { !it.lookedUp }.sortedWith(
    compareBy<Book> { it.lookupAfter > now }.thenBy { it.lookupAfter }.thenByDescending { it.lastPlayedAt }.thenByDescending { it.starred },
  )
  val toTellLanguage = books.filter { it.language == null && it.lookedUp }.sortedByDescending { it.lastPlayedAt }
  val toReadChapters = books.filter { !it.chaptersChecked }.sortedByDescending { it.lastPlayedAt }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.work_title)) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
      )
    },
  ) { padding ->
    LazyColumn(Modifier.padding(padding).fillMaxSize()) {
      item {
        Section(
          stringResource(R.string.work_scan),
          done = app.settings.scannedAt.takeIf { it > 0 }
            ?.let { stringResource(R.string.work_scan_last, DateUtils.getRelativeTimeSpanString(it, now, DateUtils.MINUTE_IN_MILLIS).toString()) }
            ?: stringResource(R.string.work_scan_never),
          now = scan?.progress?.getString(LibraryScanWorker.KEY_STATUS) ?: scan?.let { stringResource(R.string.looking_for_books) },
          note = stringResource(R.string.work_scan_when),
        )
      }
      item {
        Section(
          stringResource(R.string.work_lookup),
          done = if (LookupApi.enabled) stringResource(R.string.work_done_of, books.count { it.lookedUp }, books.size) else stringResource(R.string.work_lookup_off),
          now = lookup?.let { toLookUp.firstOrNull { it.lookupAfter <= now }?.title },
          // The book being looked up now isn't next too.
          next = toLookUp.drop(if (lookup != null && toLookUp.firstOrNull()?.let { it.lookupAfter <= now } == true) 1 else 0).map { b -> if (b.lookupAfter > now) stringResource(R.string.work_lookup_again, b.title, clock.format(Instant.ofEpochMilli(b.lookupAfter))) else b.title },
        )
      }
      item {
        Section(
          stringResource(R.string.work_language),
          done = stringResource(R.string.work_done_of, books.count { it.language != null }, books.size),
          now = language?.progress?.getString(LanguageWorker.KEY_STATUS),
          next = toTellLanguage.drop(if (language != null) 1 else 0).map { it.title },
          note = stringResource(R.string.work_language_how),
        )
      }
      item {
        Section(
          stringResource(R.string.work_chapters),
          done = stringResource(R.string.work_done_of, books.count { it.chaptersChecked }, books.size),
          now = chapters?.progress?.getString(ChapterWorker.KEY_STATUS),
          next = toReadChapters.drop(if (chapters != null) 1 else 0).map { it.title },
        )
      }
      item {
        Section(
          stringResource(R.string.work_spoken),
          done = null,
          now = spoken?.progress?.getString(ChapterWorker.KEY_STATUS),
          // The book being listened to stays in the queue until it's done: not next too.
          next = whisperQueue.drop(if (spoken != null) 1 else 0).map { it.title },
          note = stringResource(if (app.settings.whisperChapters) R.string.work_spoken_when else R.string.work_spoken_off),
        )
      }
      item {
        val titles = books.associate { it.id to it.title }
        Section(
          stringResource(R.string.settings_downloads),
          done = null,
          next = downloading.mapNotNull { (id, p) -> titles[id]?.let { stringResource(R.string.work_percent, it, (p * 100).toInt()) } },
          note = stringResource(R.string.work_downloads_when),
        )
      }
      if (sync.on) item {
        Section(
          stringResource(R.string.sync_title),
          done = if (sync.syncedAt == 0L) stringResource(R.string.sync_never)
            else stringResource(R.string.sync_last, DateUtils.getRelativeTimeSpanString(sync.syncedAt, now, DateUtils.MINUTE_IN_MILLIS).toString()),
        )
      }
    }
  }
}

/** One kind of work: how much is done, what's happening now, and the next few books (then a count). */
@Composable
private fun Section(title: String, done: String?, now: String? = null, next: List<String>? = null, note: String? = null) {
  Column(Modifier.padding(16.dp, 12.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    done?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    now?.let { Text(stringResource(R.string.work_now, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary) }
    if (next != null) {
      if (next.isEmpty()) {
        Text(stringResource(R.string.work_nothing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      } else {
        Text(stringResource(R.string.work_next), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
        next.take(SHOWN).forEach { Text("· $it", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (next.size > SHOWN) {
          Text(pluralStringResource(R.plurals.work_more, next.size - SHOWN, next.size - SHOWN), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
  }
  HorizontalDivider()
}
