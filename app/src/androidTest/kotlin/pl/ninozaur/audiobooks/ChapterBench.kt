package pl.ninozaur.audiobooks

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test
import org.junit.runner.RunWith
import pl.ninozaur.audiobooks.library.SpokenLanguage
import pl.ninozaur.audiobooks.library.Whisper
import pl.ninozaur.audiobooks.library.chapterCandidates
import pl.ninozaur.audiobooks.library.parseAnnouncement

/**
 * Not a test: measures finding spoken chapters on the phone. Needs clips pushed to the app's
 * files/bench (16 kHz mono 16-bit PCM, `en_*.pcm`, `pl_*.pcm`) and `hour_pl.mp3`. (Vosk and
 * Android's own recognizer were measured here too, on 2026-11-29, and lost to Whisper: Vosk was
 * slower, or with a keyword list made up keywords; Android's heard nothing.) Results go to the log (tag ChapterBench). Run with `am instrument`, never
 * `connectedAndroidTest` (that uninstalls the app, and its library with it).
 */
@RunWith(AndroidJUnit4::class)
class ChapterBench {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val dir = File(context.filesDir, "bench")
  private val clips get() = dir.listFiles { f -> f.name.endsWith(".pcm") }!!.sortedBy { it.name }

  private fun log(s: String) = Log.i("ChapterBench", s)
  private fun lang(f: File) = f.name.substringBefore('_')
  private fun floats(f: File): FloatArray {
    val sb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return FloatArray(sb.remaining()) { sb.get() / 32768f }
  }

  @Test fun pauseFinding() {
    // (Measured 2026-11-29 on a Pixel 7 Pro, decoding an hour of MP3: one decoder 110 s, four at
    // once 74 s, eight 71 s.)
    for (file in listOf("hour_pl.mp3", "hour_en.m4b").filter { File(dir, it).exists() }) {
      val uri = "file://" + File(dir, file).path
      val t = SystemClock.elapsedRealtime()
      val p = pl.ninozaur.audiobooks.library.findPausesIn(context, uri, null, 3_600_000)
      val ms = SystemClock.elapsedRealtime() - t
      log("pauses $file from frames: $ms ms for 1 h; ${p.size} pauses; candidates (s): ${chapterCandidates(p, 3_600_000).map { it.endMs / 1000 }}")
    }
  }

  @Test fun whisper() {
    val handle = Whisper.load(kotlinx.coroutines.runBlocking { SpokenLanguage(context).model() }.path)
    try {
      for (f in clips) {
        val pcm = floats(f)
        val t = SystemClock.elapsedRealtime()
        val text = Whisper.transcribe(handle, pcm, lang(f), 4)?.let { String(it, Charsets.UTF_8) }
        log("whisper ${f.name}: ${SystemClock.elapsedRealtime() - t} ms | $text | chapter: ${text?.let(::parseAnnouncement)?.title}")
      }
    } finally {
      Whisper.free(handle)
    }
  }
}
