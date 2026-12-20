package pl.ninozaur.audiobooks.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import pl.ninozaur.audiobooks.BuildConfig
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.audio.Pause
import pl.ninozaur.audiobooks.chapters.partTitles
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.metadata.firstAuthor
import pl.ninozaur.audiobooks.playback.PlayerUi
import pl.ninozaur.audiobooks.playback.playOrPause
import pl.ninozaur.audiobooks.playback.setSleep
import pl.ninozaur.audiobooks.playback.showsPause
import pl.ninozaur.audiobooks.playback.sleepOff

private val SPEEDS = listOf(0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.3f, 1.5f, 1.75f, 2f)

/** How far, in minutes, the "fell asleep" offer can go back (up to the whole sleep). */
private val BACK_STEPS_MIN = listOf(1, 5, 10, 15, 30, 45, 60, 90)

/** A chapter as the player shows it: from the files' chapter lists, or a whole file. */
private data class Part(val track: Int, val startMs: Long, val title: String)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen(controller: MediaController?, ui: PlayerUi, onBack: () -> Unit, onSettings: (section: String) -> Unit) {
  val context = LocalContext.current
  val app = context.app
  val db = app.db.books()
  val book by remember(ui.bookId) { ui.bookId?.let { db.observeBook(it) } ?: flowOf(null) }.collectAsState(initial = null)
  val tracks by remember(ui.bookId) { ui.bookId?.let { db.observeTracks(it) } ?: flowOf(emptyList()) }.collectAsState(initial = emptyList())
  val chapters by remember(ui.bookId) { ui.bookId?.let { db.observeChapters(it) } ?: flowOf(emptyList()) }.collectAsState(initial = emptyList())
  // Parts cut at long pauses (in books with no chapters) are called that, not chapters.
  val cutIntoParts = chapters.any { it.source == "parts" }
  val chaptersWord = stringResource(if (cutIntoParts) R.string.parts else R.string.chapters)
  var dragging by remember { mutableStateOf<Float?>(null) }
  var speedMenu by remember { mutableStateOf(false) }
  var soundMenu by remember { mutableStateOf(false) }
  var moreMenu by remember { mutableStateOf(false) }
  var sleepDialog by remember { mutableStateOf(false) }
  var chapterList by remember { mutableStateOf(false) }
  var shopping by remember { mutableStateOf(false) }
  var choosingCover by remember { mutableStateOf(false) }
  val settings = app.settings

  // Chapters: the files' lists, else each file is one.
  val parts = if (chapters.size > 1) chapters.map { Part(it.trackIdx, it.startMs, it.title) }
  else partTitles(tracks.map { it.title }).let { names -> tracks.mapIndexed { i, t -> Part(t.idx, 0, names[i]) } }
  val current = parts.indexOfLast { it.track < ui.trackIndex || (it.track == ui.trackIndex && it.startMs <= ui.positionMs + 500) }.coerceAtLeast(0)

  Scaffold(
    topBar = {
      TopAppBar(
        title = {},
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
        actions = {
          Box {
            IconButton(onClick = { moreMenu = true }) { Icon(Icons.Default.Menu, stringResource(R.string.more)) }
            DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
              if (parts.size > 1) DropdownMenuItem(text = { Text(chaptersWord) }, onClick = { chapterList = true; moreMenu = false })
              book?.let { b ->
                if (!b.finished) DropdownMenuItem(text = { Text(stringResource(R.string.mark_finished)) }, onClick = {
                  moreMenu = false
                  controller?.pause()
                  app.scope.launch { markFinished(app, b) }
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.mark_not_started)) }, onClick = {
                  moreMenu = false
                  controller?.pause()
                  controller?.seekTo(0, 0)
                  app.scope.launch { markNotStarted(app, b) }
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.change_cover)) }, onClick = { choosingCover = true; moreMenu = false })
                if (BuildConfig.SHOPS) DropdownMenuItem(text = { Text(if (b.series != null) stringResource(R.string.find_more_of, b.series) else stringResource(R.string.find_in_stores)) }, onClick = { shopping = true; moreMenu = false })
                chapterSearchLabel(b)?.let { label ->
                  DropdownMenuItem(text = { Text(label) }, onClick = { findChaptersNow(context, b); moreMenu = false })
                }
              }
            }
          }
        },
      )
    },
  ) { padding ->
    Column(
      Modifier.padding(padding).fillMaxSize().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      // Touch the cover to play or pause (another cover is chosen from the menu); a book without one shows a button.
      // The cover takes all the room the controls leave, which keeps them at the bottom.
      Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(1f, matchHeightConstraintsFirst = true), contentAlignment = Alignment.Center) {
          Cover(book, Modifier.matchParentSize().clickable(onClickLabel = stringResource(if (ui.showsPause()) R.string.pause else R.string.play)) { playOrPause(controller, ui) })
          if (book != null && book?.coverUri == null) {
            FilledTonalButton(onClick = { choosingCover = true }, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
              Icon(Icons.Default.AddPhotoAlternate, null, Modifier.padding(end = 8.dp))
              Text(stringResource(R.string.choose_cover))
            }
          }
        }
      }
      Text(book?.title ?: "", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
      book?.author?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
      // Where things are in the whole book (ms from its start): each file's start, and the chapters'.
      val lengths = tracks.mapIndexed { i, t -> if (i == ui.trackIndex && ui.durationMs > 0) ui.durationMs else t.durationMs.coerceAtLeast(0) }
      val offsets = lengths.runningFold(0L) { a, b -> a + b }
      val total = offsets.lastOrNull() ?: 0L
      fun abs(track: Int, ms: Long) = (offsets.getOrNull(track) ?: 0L) + ms
      fun seekAbs(to: Long) {
        val i = (lengths.indices.lastOrNull { offsets[it] <= to } ?: 0).coerceAtMost((tracks.size - 1).coerceAtLeast(0))
        controller?.seekTo(i, (to - offsets.getOrElse(i) { 0L }).coerceAtLeast(0))
      }
      // The sleep timer paused the book: offer to go back, by steps, up to where the listener last
      // did something (started the timer, moved in the book). It stays while the listener finds their
      // place (playing too), until used, closed, or 15 minutes listened.
      book?.let { b ->
        val track = b.asleepTrack
        val at = b.asleepMs
        if (track != null && at != null) {
          val stoppedAt = abs(ui.trackIndex, ui.positionMs)
          val span = stoppedAt - abs(track, at)
          if (span > 0) FellAsleepCard(
            spanMs = span, speed = ui.speed,
            onBack = { ms -> seekAbs(stoppedAt - ms) },
            onBackAll = { controller?.seekTo(track, at) },
            onDone = { app.scope.launch { db.setAsleep(b.id, null, null) } },
          )
        }
      }

      val starts = parts.map { abs(it.track, it.startMs) }
      val byChapter = parts.size > 1 && total > 0

      // After letting go, the bar stays where it was let go until the player reports getting there
      // (it reports once a second), instead of jumping back first.
      var seekingTo by remember { mutableStateOf<Long?>(null) }
      LaunchedEffect(seekingTo) {
        if (seekingTo != null) { delay(3_000); seekingTo = null }
      }
      val now = abs(ui.trackIndex, ui.positionMs)
      LaunchedEffect(now) {
        seekingTo?.let { if (kotlin.math.abs(now - it) < 2_000) seekingTo = null }
      }
      val shown = seekingTo ?: now

      // The chapters, each with its length; behind each, how much of it has been heard: all of
      // the ones before, the current one as far as it's got, none of the ones after.
      if (chapterList) {
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = (current - 3).coerceAtLeast(0))
        val heard = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        AlertDialog(
          onDismissRequest = { chapterList = false },
          title = { Text(chaptersWord) },
          text = {
            LazyColumn(state = listState, modifier = Modifier.heightIn(max = 480.dp)) {
              itemsIndexed(parts) { i, p ->
                val start = starts[i]
                val end = starts.getOrNull(i + 1) ?: total
                val done = when {
                  i < current -> 1f
                  i == current && end > start -> ((shown - start).toFloat() / (end - start)).coerceIn(0f, 1f)
                  else -> 0f
                }
                Row(
                  Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(MaterialTheme.shapes.small)
                    .drawBehind { if (done > 0f) drawRect(heard, size = size.copy(width = size.width * done)) }
                    .clickable { controller?.seekTo(p.track, p.startMs); chapterList = false }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    p.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (i == current) FontWeight.Bold else null,
                    color = if (i == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                  )
                  if (end > start) Text(formatTime(end - start), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                }
              }
            }
          },
          confirmButton = { TextButton(onClick = { chapterList = false }) { Text(stringResource(R.string.close)) } },
        )
      }


      if (byChapter) {
        // The whole book, with a mark at each chapter; touch it for the chapter list.
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { chapterList = true }.padding(vertical = 4.dp)) {
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(shown), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
              stringResource(if (cutIntoParts) R.string.part_of else if (chapters.size > 1) R.string.chapter_of else R.string.part_of, current + 1, parts.size),
              style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("-" + formatTime((total - shown).coerceAtLeast(0)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          Spacer(Modifier.height(6.dp))
          val done = MaterialTheme.colorScheme.primary
          val rest = MaterialTheme.colorScheme.surfaceVariant
          val mark = MaterialTheme.colorScheme.surface
          Canvas(Modifier.fillMaxWidth().height(8.dp)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(rest, cornerRadius = r)
            drawRoundRect(done, size = Size(size.width * (shown.toFloat() / total).coerceIn(0f, 1f), size.height), cornerRadius = r)
            starts.drop(1).forEach { st ->
              val x = size.width * st / total
              drawLine(mark, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
            }
          }
        }
      }

      // The chapter (or, without chapters, the file) playing now.
      val from = if (byChapter) starts[current] else abs(ui.trackIndex, 0)
      val to = if (byChapter) starts.getOrNull(current + 1) ?: total else abs(ui.trackIndex, ui.durationMs.coerceAtLeast(0))
      // Sleeping at the end of the chapter: the countdown is the chapter's time left (in listening
      // time), worked out from the same numbers, so the two never differ.
      val sleepLeft = if (ui.sleepToChapterEnd && ui.sleepLeftMs != null) ((to - shown).coerceAtLeast(0) / ui.speed.coerceAtLeast(0.1f)).toLong() else ui.sleepLeftMs
      Column(Modifier.fillMaxWidth()) {
        val span = (to - from).coerceAtLeast(1)
        if (byChapter) Spacer(Modifier.height(12.dp))
        Slider(
          value = dragging ?: ((shown - from).toFloat() / span).coerceIn(0f, 1f),
          onValueChange = { dragging = it },
          onValueChangeFinished = {
            dragging?.let {
              val target = from + (it * span).toLong()
              seekingTo = target
              seekAbs(target)
            }
            dragging = null
          },
          // No dot at the end of the track: the end of the chapter needs no marking.
          track = { state -> SliderDefaults.Track(sliderState = state, drawStopIndicator = null) },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          val pos = dragging?.let { from + (it * span).toLong() } ?: shown
          Text(formatTime((pos - from).coerceAtLeast(0)), style = MaterialTheme.typography.labelMedium)
          Text("-" + formatTime((to - pos).coerceAtLeast(0)), style = MaterialTheme.typography.labelMedium)
        }
      }

      // Playback failed (a share out of reach): why, until it plays again.
      ui.error?.let { message ->
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
          Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(12.dp))
        }
      }

      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(onClick = { controller?.seekToPrevious() }, enabled = parts.size > 1, colors = faintIconButtonColors()) { Icon(Icons.Default.SkipPrevious, stringResource(R.string.previous_chapter)) }
        IconButton(onClick = { controller?.seekBack() }, modifier = Modifier.size(56.dp), colors = faintIconButtonColors()) {
          Icon(backIcon(settings.skipBackMs), stringResource(R.string.back_seconds, (settings.skipBackMs / 1000).toInt()), Modifier.size(36.dp))
        }
        FilledIconButton(onClick = { playOrPause(controller, ui) }, modifier = Modifier.size(72.dp)) {
          val pause = ui.showsPause()
          Icon(if (pause) Icons.Default.Pause else Icons.Default.PlayArrow, if (pause) stringResource(R.string.pause) else stringResource(R.string.play), Modifier.size(40.dp))
        }
        IconButton(onClick = { controller?.seekForward() }, modifier = Modifier.size(56.dp), colors = faintIconButtonColors()) {
          Icon(forwardIcon(settings.skipForwardMs), stringResource(R.string.forward_seconds, (settings.skipForwardMs / 1000).toInt()), Modifier.size(36.dp))
        }
        IconButton(onClick = { controller?.seekToNext() }, enabled = parts.size > 1 && current < parts.lastIndex, colors = faintIconButtonColors()) { Icon(Icons.Default.SkipNext, stringResource(R.string.next_chapter)) }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { sleepDialog = true }, colors = faintTextButtonColors()) {
          Icon(Icons.Default.Bedtime, null, Modifier.padding(end = 6.dp))
          Text(sleepLeft?.let { formatTime(it) } ?: stringResource(R.string.sleep))
        }
        // Here, not with the other dialogs: its title shows the same countdown as the button.
        if (sleepDialog) {
          SleepDialog(
            leftMs = sleepLeft,
            onSet = { controller?.setSleep(it) },
            onOff = { controller?.sleepOff() },
            onDismiss = { sleepDialog = false },
            onSettings = { onSettings("sleep") },
          )
        }
        Box {
          TextButton(onClick = { speedMenu = true }, colors = faintTextButtonColors()) {
            Icon(Icons.Default.Speed, stringResource(R.string.speed), Modifier.padding(end = 6.dp))
            Text("%.2gx".format(ui.speed))
          }
          DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
            SPEEDS.forEach { s ->
              DropdownMenuItem(text = { Text("%.2gx".format(s)) }, onClick = {
                controller?.setPlaybackSpeed(s)
                speedMenu = false
              })
            }
          }
        }
        // The book's sound: clear speech, louder, even volume, skip silence.
        TextButton(onClick = { soundMenu = true }, colors = faintTextButtonColors()) {
          Icon(Icons.Default.GraphicEq, stringResource(R.string.sound), Modifier.padding(end = 6.dp))
          Text(soundSummary(ui.sound), maxLines = 1)
        }
      }
    }
  }
  if (soundMenu) SoundDialog(controller, ui.sound, ui.soundOwn, onDismiss = { soundMenu = false }, onSettings = { onSettings("sound") })
  if (choosingCover) book?.let { b -> CoverChooser(b, onDismiss = { choosingCover = false }) }
  if (shopping) book?.let { b ->
    StoreSearchDialog(listOfNotNull(firstAuthor(b.author), b.series ?: b.title).joinToString(" "), onDismiss = { shopping = false })
  }

}

private fun backIcon(ms: Long): ImageVector = when (ms) {
  10_000L -> Icons.Default.Replay10
  30_000L -> Icons.Default.Replay30
  else -> Icons.Default.FastRewind
}

private fun forwardIcon(ms: Long): ImageVector = when (ms) {
  10_000L -> Icons.Default.Forward10
  30_000L -> Icons.Default.Forward30
  else -> Icons.Default.FastForward
}

/**
 * "Fell asleep? Go back:" with steps back, and the whole way back to where the listener last did
 * something ([spanMs] of the book before where it stopped). Steps are in listening time, like the
 * timer: at 1.5x, "5 min" goes back 7.5 minutes of the book. [onBack] gets the book time to go back.
 */
@Composable
private fun FellAsleepCard(spanMs: Long, speed: Float, onBack: (Long) -> Unit, onBackAll: () -> Unit, onDone: () -> Unit) {
  Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
    Column(Modifier.padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 4.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.fell_asleep), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = onDone) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
      }
      val pace = speed.coerceAtLeast(0.1f)
      val listened = (spanMs / pace).toLong()
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Steps shorter than the whole by a minute or more; the whole is the last one.
        BACK_STEPS_MIN.filter { it * 60_000L <= listened - 60_000 }.forEach { min ->
          SuggestionChip(onClick = { onBack((min * 60_000L * pace).toLong()); onDone() }, label = { Text(stringResource(R.string.back_min, min)) })
        }
        SuggestionChip(onClick = { onBackAll(); onDone() }, label = { Text(stringResource(R.string.back_all, formatTime(listened))) })
      }
    }
  }
}
