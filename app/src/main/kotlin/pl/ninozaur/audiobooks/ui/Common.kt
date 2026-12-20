package pl.ninozaur.audiobooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.metadata.firstAuthor
import pl.ninozaur.audiobooks.metadata.formatIndex

/**
 * A book's cover: the picture if it has one, otherwise a drawn cover with the title and author on a
 * colour taken from the series (so a series looks alike), or the book icon when there's no title.
 */
@Composable
fun Cover(book: Book?, modifier: Modifier = Modifier) =
  Cover(book?.coverUri, modifier, book?.title, book?.author, book?.series, book?.seriesIndex)

@Composable
fun Cover(
  uri: String?,
  modifier: Modifier = Modifier,
  title: String? = null,
  author: String? = null,
  series: String? = null,
  seriesIndex: Float? = null,
) {
  Box(
    modifier.clip(RoundedCornerShape(8)).background(MaterialTheme.colorScheme.surfaceVariant),
    contentAlignment = Alignment.Center,
  ) {
    when {
      uri != null ->
        AsyncImage(model = uri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
      title != null -> GeneratedCover(title, author, series, seriesIndex)
      else -> Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** A drawn stand-in cover. Text sizes follow the box, so one shape serves the list and the player. */
@Composable
private fun GeneratedCover(title: String, author: String?, series: String?, seriesIndex: Float?) {
  val (top, bottom) = coverColors(series ?: firstAuthor(author) ?: title)
  BoxWithConstraints(
    Modifier.fillMaxSize().background(Brush.linearGradient(listOf(top, bottom))),
  ) {
    val w = maxWidth.value
    val pad = (w * 0.09f).dp
    val titleSize = (w * 0.125f).coerceIn(7f, 34f).sp
    val smallSize = (w * 0.07f).coerceIn(5f, 15f).sp
    Column(Modifier.matchParentSize().padding(pad), verticalArrangement = Arrangement.spacedBy(pad * 0.4f)) {
      if (series != null) {
        Text(
          series + (seriesIndex?.let { " #${formatIndex(it)}" } ?: ""),
          color = Color.White.copy(alpha = 0.85f), fontSize = smallSize, lineHeight = smallSize,
          maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
      }
      Text(
        title, color = Color.White, fontSize = titleSize, lineHeight = titleSize * 1.1f,
        fontWeight = FontWeight.Bold, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(),
      )
      firstAuthor(author)?.let {
        Spacer(Modifier.weight(1f))
        Text(
          it, color = Color.White.copy(alpha = 0.9f), fontSize = smallSize, lineHeight = smallSize,
          textAlign = TextAlign.Start, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
}

/** A deep, readable background pair for [seed], the same every time, spread around the hue wheel. */
private fun coverColors(seed: String): Pair<Color, Color> {
  val hue = ((seed.hashCode() % 360) + 360) % 360
  return Color.hsv(hue.toFloat(), 0.42f, 0.52f) to Color.hsv(((hue + 24) % 360).toFloat(), 0.55f, 0.34f)
}

/** 1:05:09 or 5:09. */
fun formatTime(ms: Long): String {
  val s = ms / 1000
  val h = s / 3600
  val m = (s % 3600) / 60
  val sec = s % 60
  return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** 12 h 5 min. */
fun formatLength(ms: Long): String {
  val min = ms / 60_000
  return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
}

/** A faint shape behind player buttons, so they read as buttons without shouting. */
@Composable
fun faintIconButtonColors() = IconButtonDefaults.iconButtonColors(
  containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
  disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f),
)

@Composable
fun faintTextButtonColors() = ButtonDefaults.textButtonColors(
  containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
)
