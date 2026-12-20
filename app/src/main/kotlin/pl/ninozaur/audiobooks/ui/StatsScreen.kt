package pl.ninozaur.audiobooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** How much and when you listen, and when you'll finish what's on the bedside table. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(onBack: () -> Unit) {
  val db = LocalContext.current.app.db.books()
  val today = LocalDate.now().toEpochDay()
  val listening by remember { db.observeListening(today - 365) }.collectAsState(initial = emptyList())
  val library by LocalContext.current.app.library.collectAsState()
  val books = library.orEmpty()
  val perDay = listening.groupBy { it.day }.mapValues { (_, l) -> l.sumOf { it.ms } }
  val last14 = (today - 13..today).map { it to (perDay[it] ?: 0L) }
  val week = (today - 6..today).sumOf { perDay[it] ?: 0L }
  // Days in a row with at least 5 minutes, up to today (or yesterday, if today hasn't started yet).
  var streak = 0
  var d = if ((perDay[today] ?: 0) >= 5 * 60_000) today else today - 1
  while ((perDay[d] ?: 0) >= 5 * 60_000) { streak++; d-- }
  val avg = (today - 13..today).sumOf { perDay[it] ?: 0L } / 14
  val finished = books.count { it.book.finished }
  val finishedThisYear = books.count { it.book.finished && it.book.finishedAt > 0 &&
    Instant.ofEpochMilli(it.book.finishedAt).atZone(ZoneId.systemDefault()).year == LocalDate.now().year }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.statistics)) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
      )
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Tile(stringResource(R.string.stats_today), formatLength(perDay[today] ?: 0), Modifier.weight(1f))
        Tile(stringResource(R.string.stats_week), formatLength(week), Modifier.weight(1f))
      }
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Tile(stringResource(R.string.stats_streak), pluralStringResource(R.plurals.days_count, streak, streak), Modifier.weight(1f))
        Tile(stringResource(R.string.stats_finished), stringResource(R.string.stats_finished_value, finished, finishedThisYear), Modifier.weight(1f))
      }
      Text(stringResource(R.string.stats_two_weeks), style = MaterialTheme.typography.titleSmall)
      val top = last14.maxOf { it.second }.coerceAtLeast(60_000)
      Row(Modifier.fillMaxWidth().height(120.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
        last14.forEach { (_, ms) ->
          Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
            Box(
              Modifier.fillMaxWidth().fillMaxHeight((ms.toFloat() / top).coerceIn(0.02f, 1f)).clip(RoundedCornerShape(3.dp))
                .background(if (ms > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            )
          }
        }
      }
      Text(stringResource(R.string.stats_average, formatLength(avg)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      val reading = books.filter { it.book.starred && !it.book.finished && it.playedMs > 0 }
      if (reading.isNotEmpty()) {
        Text(stringResource(R.string.stats_pace), style = MaterialTheme.typography.titleSmall)
        reading.forEach { b ->
          val left = (b.book.durationMs - b.playedMs).coerceAtLeast(0)
          val days = if (avg > 0) (left + avg - 1) / avg else null
          Text(
            stringResource(R.string.stats_left, b.book.title, formatLength(left)) + (days?.let { if (it <= 1) stringResource(R.string.stats_about_a_day) else pluralStringResource(R.plurals.about_days, it.toInt(), it.toInt()) } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
    }
  }
}

@Composable
private fun Tile(label: String, value: String, modifier: Modifier) {
  Card(modifier) {
    Column(Modifier.padding(12.dp)) {
      Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(value, style = MaterialTheme.typography.titleMedium)
    }
  }
}
