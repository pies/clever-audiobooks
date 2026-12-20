package pl.ninozaur.audiobooks.ui

import pl.ninozaur.audiobooks.audio.Pause

import pl.ninozaur.audiobooks.metadata.formatIndex

import pl.ninozaur.audiobooks.playback.playOrPause
import pl.ninozaur.audiobooks.remote.Shares

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.playback.PlayerUi
import pl.ninozaur.audiobooks.playback.showsPause

@Composable
fun BookRow(
  item: BookProgress,
  downloadProgress: Float?,
  onStar: () -> Unit,
  modifier: Modifier = Modifier,
  isNew: Boolean = false,
  coverSize: Int = 64,
  /** Shown under its series header: the number goes before the title instead of a series line. */
  inSeries: Boolean = false,
  /** A phone copy of a book that is on the computer too. */
  alsoOnShare: Boolean = false,
) {
  val b = item.book
  // A book on a share that's out of reach, and not on the phone, can't play now: dimmed.
  val app = LocalContext.current.app
  val reach by Shares.reachable.collectAsState()
  val onPhone by app.fullyLocal.collectAsState()
  val playable = remember(reach, onPhone, b) { app.playableNow(b) }
  Row(
    modifier.fillMaxWidth().padding(start = if (inSeries) 32.dp else 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
      .alpha(if (playable) 1f else 0.45f),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Cover(b, Modifier.size(coverSize.dp))
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1f)) {
      if (isNew) Text(stringResource(R.string.badge_new), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
      val number = b.seriesIndex?.let { "${formatIndex(it)}. " }.takeIf { inSeries }.orEmpty()
      Text(number + b.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (!inSeries && b.series != null) {
        Text(
          b.series + (b.seriesIndex?.let { " #${formatIndex(it)}" } ?: ""),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
      }
      b.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
      Spacer(Modifier.height(6.dp))
      Row(verticalAlignment = Alignment.CenterVertically) {
        // No end dot: Material's "stop indicator" reads as a stray mark in a list.
        LinearProgressIndicator(
          progress = { if (b.finished) 1f else item.fraction },
          modifier = Modifier.weight(1f).height(4.dp),
          drawStopIndicator = {},
        )
        Spacer(Modifier.width(8.dp))
        Text(
          when {
            !playable -> stringResource(R.string.plays_on_home_wifi)
            b.finished -> stringResource(R.string.finished)
            item.playedMs > 0 -> stringResource(R.string.time_left, formatLength(b.durationMs - item.playedMs))
            else -> formatLength(b.durationMs)
          },
          style = MaterialTheme.typography.labelSmall,
        )
      }
    }
    Spacer(Modifier.width(8.dp))
    // Where it plays from: a cloud for the computer (touch it to download), a ticked cloud for a
    // copy on this phone of a book on the computer (touch it to delete that copy), a ring while
    // downloading (touch it to stop).
    var asking by remember { mutableStateOf(false) }
    when {
      downloadProgress != null -> IconButton(onClick = { asking = true }) {
        CircularProgressIndicator(progress = { downloadProgress }, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
      }
      (b.isRemote && b.isDownloaded) || alsoOnShare -> IconButton(onClick = { asking = true }) {
        Icon(Icons.Default.CloudDone, stringResource(R.string.cloud_done), tint = MaterialTheme.colorScheme.primary)
      }
      b.isRemote -> IconButton(onClick = { asking = true }) {
        Icon(Icons.Default.Cloud, stringResource(R.string.cloud), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      else -> Box(Modifier.size(24.dp))
    }
    if (asking) {
      if (downloadProgress != null) StopDownloadDialog(b, downloadProgress, onDismiss = { asking = false })
      else if (b.isRemote && !b.isDownloaded) DownloadDialog(listOf(b), stringResource(R.string.download_q, b.title), onDismiss = { asking = false })
      else DeleteLocalCopyDialog(b, onDismiss = { asking = false })
    }
    IconButton(onClick = onStar) {
      Icon(
        if (b.starred) Icons.Default.Star else Icons.Default.StarBorder,
        if (b.starred) stringResource(R.string.untable) else stringResource(R.string.table),
        tint = if (b.starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
fun MiniPlayer(item: BookProgress, ui: PlayerUi, controller: MediaController?, onOpen: () -> Unit) {
  Surface(tonalElevation = 3.dp, modifier = Modifier.clickable(onClick = onOpen)) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Cover(item.book, Modifier.size(48.dp))
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(item.book.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(ui.trackTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      IconButton(onClick = { playOrPause(controller, ui) }, colors = faintIconButtonColors()) {
        val pause = ui.showsPause()
        Icon(if (pause) Icons.Default.Pause else Icons.Default.PlayArrow, if (pause) stringResource(R.string.pause) else stringResource(R.string.play))
      }
    }
  }
}

@Composable
internal fun EmptyLibrary(onAddFolder: () -> Unit, onSources: () -> Unit) {
  Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleLarge)
      Text(stringResource(R.string.home_empty_text), style = MaterialTheme.typography.bodyMedium)
      TextButton(onClick = onAddFolder) { Text(stringResource(R.string.add_phone_folder)) }
      TextButton(onClick = onSources) { Text(stringResource(R.string.add_shared_folder)) }
    }
  }
}
