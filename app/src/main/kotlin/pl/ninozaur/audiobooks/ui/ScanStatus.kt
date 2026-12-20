package pl.ninozaur.audiobooks.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.audio.LanguageWorker
import pl.ninozaur.audiobooks.chapters.WhisperChapterWorker
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.ChapterWorker
import pl.ninozaur.audiobooks.library.DownloadWorker
import pl.ninozaur.audiobooks.library.LibraryScanWorker

/** Book id -> download progress (0..1), for downloads queued or running. */
@Composable
fun rememberDownloads(): Map<Long, Float> {
  val context = LocalContext.current
  val downloads by remember { WorkManager.getInstance(context).getWorkInfosByTagFlow(DownloadWorker.TAG) }.collectAsState(initial = emptyList())
  return downloads.filter { !it.state.isFinished }.mapNotNull { w ->
    val id = w.tags.firstOrNull { it.startsWith("book:") }?.removePrefix("book:")?.toLongOrNull() ?: return@mapNotNull null
    val total = w.progress.getLong(DownloadWorker.KEY_TOTAL, 0)
    id to if (total > 0) w.progress.getLong(DownloadWorker.KEY_DONE, 0).toFloat() / total else 0f
  }.toMap()
}

/** A progress line while the library is being rescanned. */
// "12 of 150", "12 z 150": the count, in any language.
private val SCAN_COUNT = Regex("(\\d+) \\S+ (\\d+)")

@Composable
fun ScanStatus(atBottomEdge: Boolean = true, onClick: () -> Unit = {}) {
  val context = LocalContext.current
  val wm = WorkManager.getInstance(context)
  val scans by remember { wm.getWorkInfosByTagFlow(LibraryScanWorker.TAG) }.collectAsState(initial = emptyList())
  val lookups by remember { wm.getWorkInfosForUniqueWorkFlow("lookup") }.collectAsState(initial = emptyList())
  val listening by remember { wm.getWorkInfosForUniqueWorkFlow(LanguageWorker.NAME) }.collectAsState(initial = emptyList())
  val listen = listening.firstOrNull { it.state == WorkInfo.State.RUNNING }?.progress?.getString(LanguageWorker.KEY_STATUS)
  val chapterWork by remember { wm.getWorkInfosForUniqueWorkFlow(ChapterWorker.NAME) }.collectAsState(initial = emptyList())
  val whisperWork by remember { wm.getWorkInfosByTagFlow(WhisperChapterWorker.TAG) }.collectAsState(initial = emptyList())
  val chapterStatus = (chapterWork + whisperWork).firstOrNull { it.state == WorkInfo.State.RUNNING }?.progress?.getString(ChapterWorker.KEY_STATUS)
  val toLookUp by remember { context.app.db.books().observeToLookUp() }.collectAsState(initial = 0)
  val scan = scans.firstOrNull { it.state == WorkInfo.State.RUNNING }
  val lookingUp = toLookUp > 0 && lookups.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
  val total by remember { context.app.db.books().observeVisibleCount() }.collectAsState(initial = 0)
  val status = scan?.progress?.getString(LibraryScanWorker.KEY_STATUS)
  val text: String? = when {
    scan != null -> status ?: stringResource(R.string.looking_for_books)
    // The book being looked up now, of all books: "book 12 of 150", as a scan says it.
    chapterStatus != null && !lookingUp -> chapterStatus
    listen != null && !lookingUp -> listen
    lookingUp -> stringResource(R.string.looking_up, (total - toLookUp + 1).coerceIn(1, total.coerceAtLeast(1)), total)
    else -> null
  }
  // Shown only for work that takes more than a second: a quick scan doesn't flash it.
  var shown by remember { mutableStateOf(false) }
  LaunchedEffect(text != null) {
    if (text != null) { delay(1_000); shown = true } else shown = false
  }
  if (!shown || text == null) return
  // How far along: a scan says "… 12 of 150"; the lookup is books done of all books.
  val done = when {
    scan != null -> SCAN_COUNT.find(status.orEmpty())?.let { m -> m.groupValues[1].toFloat() / m.groupValues[2].toFloat().coerceAtLeast(1f) } ?: 0f
    listen != null && !lookingUp -> SCAN_COUNT.find(listen)?.let { m -> (m.groupValues[1].toFloat() - 1) / m.groupValues[2].toFloat().coerceAtLeast(1f) } ?: 0f
    else -> if (total > 0) (total - toLookUp).toFloat() / total else 0f
  }
  val fill by animateFloatAsState(done.coerceIn(0f, 1f), label = "status")
  val color = MaterialTheme.colorScheme.secondaryContainer
  // Under the list, above the player: what the library is doing in the background. Its background
  // fills from the left as the work gets done; quieter than a running progress line.
  // Touched: what's been done and what's next.
  Surface(tonalElevation = 2.dp, modifier = Modifier.clickable(onClick = onClick)) {
    Box(
      Modifier.fillMaxWidth()
        .drawBehind { drawRect(color, size = size.copy(width = size.width * fill)) }
        .then(if (atBottomEdge) Modifier.navigationBarsPadding() else Modifier),
    ) {
      Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
  }
}
