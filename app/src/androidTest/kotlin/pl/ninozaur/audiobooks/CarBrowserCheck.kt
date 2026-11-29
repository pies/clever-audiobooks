package pl.ninozaur.audiobooks

import android.content.ComponentName
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import pl.ninozaur.audiobooks.playback.PlaybackService

/**
 * Not a test: browses the library the way Android Auto does and logs what it sees (tag CarBrowser).
 * Run with `am instrument`, never `connectedAndroidTest` (that uninstalls the app and its library).
 */
@RunWith(AndroidJUnit4::class)
class CarBrowserCheck {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private fun log(s: String) = Log.i("CarBrowser", s)

  private fun describe(i: MediaItem): String {
    val m = i.mediaMetadata
    val e = m.extras
    val style = listOfNotNull(
      e?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, 0)?.takeIf { it > 0 }?.let { "folders=${if (it == 2) "grid" else "list"}" },
      e?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, 0)?.takeIf { it > 0 }?.let { "books=${if (it == 2) "grid" else "list"}" },
    )
    val done = e?.takeIf { it.containsKey(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS) }?.getInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS)
      ?.let { listOf("new", "started", "finished")[it] }
    val pct = e?.takeIf { it.containsKey(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE) }?.getDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE)
    return "${m.title} | ${m.subtitle ?: ""} ${style.joinToString(" ")}${done?.let { " [$it${pct?.let { p -> " %.0f%%".format(p * 100) } ?: ""}]" } ?: ""}" +
      if (m.artworkUri?.scheme == "android.resource") " (icon)" else ""
  }

  @Test fun browse() {
    // A browser must be called on its own thread; results are waited for here.
    val thread = android.os.HandlerThread("car").apply { start() }
    val handler = android.os.Handler(thread.looper)
    fun <T> on(block: () -> T): T = java.util.concurrent.FutureTask(block).also { handler.post(it) }.get(10, TimeUnit.SECONDS)
    val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
    val future = on { MediaBrowser.Builder(context, token).setApplicationLooper(thread.looper).buildAsync() }
    val b = future.get(10, TimeUnit.SECONDS)
    try {
      fun kids(id: String) = on { b.getChildren(id, 0, 200, null) }.get(10, TimeUnit.SECONDS).value.orEmpty()
      val root = on { b.getLibraryRoot(null) }.get(10, TimeUnit.SECONDS).value!!
      val tabs = kids(root.mediaId)
      tabs.forEach { log("tab: ${describe(it)}") }
      kids(tabs[0].mediaId).take(3).forEach { log("  bedside: ${describe(it)}") }
      val authors = kids(tabs[2].mediaId)
      log("authors: ${authors.size}")
      val pratchett = authors.firstOrNull { it.mediaMetadata.title.toString().contains("Pratchett") } ?: authors.first()
      log("  ${describe(pratchett)}")
      val inside = kids(pratchett.mediaId)
      inside.take(6).forEach { log("    ${describe(it)}") }
      inside.firstOrNull { it.mediaMetadata.isBrowsable == true }?.let { series -> kids(series.mediaId).take(4).forEach { log("      ${describe(it)}") } }
    } finally {
      on { MediaBrowser.releaseFuture(future) }
      thread.quitSafely()
    }
  }
}
