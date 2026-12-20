package pl.ninozaur.audiobooks.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import okhttp3.Request
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.remote.WebDav
import java.io.File
import java.io.InputStream
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * Where speech starts again after a long pause ([minPauseMs] or longer), decoding the whole file:
 * the likely chapter breaks.
 */
fun pausesFast(context: Context, uri: String, headers: Map<String, String>?, minPauseMs: Long = 1_200): List<Pause> {
  val (_, levels) = levelsBetween(context, uri, headers, 0, Long.MAX_VALUE) ?: return emptyList()
  return findPauseRuns(levels.asList(), 50, minPauseMs)
}

/**
 * Like [pausesFast], with the file cut into [parts] decoded at once on separate threads (each
 * with its own decoder): the phone's decoder is the slow part, and it has cores to spare.
 */
fun pausesParallel(context: Context, uri: String, headers: Map<String, String>?, minPauseMs: Long = 1_200, parts: Int = 4): List<Pause> {
  val durationUs = MediaExtractor().run {
    try {
      setDataSource(context, Uri.parse(uri), headers)
      (0 until trackCount).map { getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        ?.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }?.getLong(MediaFormat.KEY_DURATION)
    } catch (e: Exception) { null } finally { release() }
  } ?: return pausesFast(context, uri, headers, minPauseMs)
  val pool = Executors.newFixedThreadPool(parts)
  try {
    val pieces = (0 until parts).map { k ->
      pool.submit<Pair<Long, FloatArray>?> { levelsBetween(context, uri, headers, durationUs * k / parts, durationUs * (k + 1) / parts) }
    }.map { it.get() }
    if (pieces.any { it == null }) return pausesFast(context, uri, headers, minPauseMs)
    // Each piece's levels go where its first decoded sample falls (50 ms each).
    val total = (durationUs / 50_000 + 1).toInt()
    val levels = FloatArray(total) { Float.NaN }
    for ((startUs, l) in pieces.filterNotNull()) {
      val first = (startUs / 50_000).toInt()
      for (i in l.indices) if (first + i in 0 until total) levels[first + i] = l[i]
    }
    // A gap between pieces counts as loud, so it can't make a pause.
    return findPauseRuns(levels.map { if (it.isNaN()) 1f else it }, 50, minPauseMs)
  } finally {
    pool.shutdown()
  }
}

/**
 * Loudness every 50 ms from [fromUs] to [toUs], and where the first measurement falls. The decoder
 * is given input whenever it will take some, each decoded block is copied at once, and loudness is
 * measured on every fourth sample of one channel, plenty to tell speech from silence.
 */
private fun levelsBetween(context: Context, uri: String, headers: Map<String, String>?, fromUs: Long, toUs: Long): Pair<Long, FloatArray>? {
  val ex = MediaExtractor()
  var codec: MediaCodec? = null
  val levels = ArrayList<Float>()
  var firstUs = -1L
  try {
    ex.setDataSource(context, Uri.parse(uri), headers)
    val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
    ex.selectTrack(track)
    if (fromUs > 0) ex.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    val format = ex.getTrackFormat(track)
    codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, null, null, 0); start() }
    var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    var floatPcm = false
    val step = 4
    var window = rate / 20 / step
    var sum = 0.0
    var count = 0
    var shorts = ShortArray(0)
    var floats = FloatArray(0)
    val info = MediaCodec.BufferInfo()
    var inputDone = false
    while (true) {
      while (!inputDone) {
        val i = codec.dequeueInputBuffer(0)
        if (i < 0) break
        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
        if (n < 0 || ex.sampleTime >= toUs) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
      }
      val o = codec.dequeueOutputBuffer(info, 2_000)
      if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        val f = codec.outputFormat
        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); window = rate / 20 / step
        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
      } else if (o >= 0) {
        if (firstUs < 0 && info.size > 0) firstUs = info.presentationTimeUs
        val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
        buf.position(info.offset); buf.limit(info.offset + info.size)
        val stride = channels * step
        if (floatPcm) {
          val fb = buf.asFloatBuffer(); val n = fb.remaining()
          if (floats.size < n) floats = FloatArray(n)
          fb.get(floats, 0, n)
          var k = 0
          while (k < n) { val v = floats[k]; sum += v * v; if (++count == window) { levels += (sum / count).toFloat(); sum = 0.0; count = 0 }; k += stride }
        } else {
          val sb = buf.asShortBuffer(); val n = sb.remaining()
          if (shorts.size < n) shorts = ShortArray(n)
          sb.get(shorts, 0, n)
          var k = 0
          while (k < n) { val v = shorts[k] / 32768f; sum += v * v; if (++count == window) { levels += (sum / count).toFloat(); sum = 0.0; count = 0 }; k += stride }
        }
        codec.releaseOutputBuffer(o, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
      }
    }
  } catch (e: Exception) {
    Trail.w("Pauses", "Can't scan $uri", e)
    return null
  } finally {
    runCatching { codec?.stop() }
    codec?.release()
    ex.release()
  }
  return firstUs.coerceAtLeast(0) to levels.toFloatArray()
}

/**
 * A file's pauses, the quickest way there is: an MP3's or M4B's are read from its frames without
 * decoding (under a second an hour); other files, and ones whose frames show no pauses at all
 * (which a long book doesn't have), are decoded, four parts at once.
 */
fun findPausesIn(context: Context, uri: String, headers: Map<String, String>?, durationMs: Long, minPauseMs: Long = 1_200): List<Pause> =
  pausesFromFrames(context, uri, headers, durationMs, minPauseMs) ?: pausesParallel(context, uri, headers, minPauseMs)

/** A file's pauses from its frame headers (MP3, M4B); null when they can't tell (then only decoding can). */
fun pausesFromFrames(context: Context, uri: String, headers: Map<String, String>?, durationMs: Long, minPauseMs: Long = 1_200): List<Pause>? {
  val fromFrames = runCatching {
    when (uri.substringBefore('?').substringAfterLast('/').substringAfterLast('.').lowercase()) {
      "mp3" -> openAudio(context, uri, headers)?.use { readMp3Granules(it.buffered(1 shl 16)) }?.let { mp3Pauses(it, minPauseMs) }
      "m4b", "m4a", "mp4", "aac" -> {
        val index = context.app.files.openBytes(uri).use { readAacIndex(it) }
        index?.let { i -> openAudio(context, uri, headers)?.use { aacPauses(i, it.buffered(1 shl 16), minPauseMs) } }
      }
      else -> null
    }
  }.onFailure { Trail.w("Pauses", "Can't read frames of $uri", it) }.getOrNull()
  // A long file whose frames show no pause at all is more likely one they don't describe well.
  return fromFrames?.takeIf { it.any { p -> p.lengthMs >= 1_200 } || durationMs < 10 * 60_000L }
}

/** A file's bytes from the phone, a phone folder or a share (http://, with its login). */
private fun openAudio(context: Context, uri: String, headers: Map<String, String>?): InputStream? {
  val u = Uri.parse(uri)
  return when (u.scheme) {
    "http", "https" -> {
      val req = Request.Builder().url(uri).apply { headers?.forEach { (k, v) -> header(k, v) } }.build()
      val resp = WebDav.client.newCall(req).execute()
      if (resp.isSuccessful) resp.body.byteStream() else { resp.close(); null }
    }
    "file" -> File(u.path!!).inputStream()
    else -> context.contentResolver.openInputStream(u)
  }
}

/** A pause in speech: where it ends (speech starts again) and how long it was. */
data class Pause(val endMs: Long, val lengthMs: Long)

/** Quiet stretches in loudness steps of [stepMs]; quiet: some 23 dB below typical speech (the 60th percentile). */
fun findPauseRuns(levels: List<Float>, stepMs: Long, minPauseMs: Long): List<Pause> {
  if (levels.isEmpty()) return emptyList()
  val quiet = levels.sorted()[levels.size * 3 / 5] * 0.005f + 1e-9f
  val out = mutableListOf<Pause>()
  var run = 0
  for ((i, l) in levels.withIndex()) {
    if (l < quiet) run++ else {
      if (run * stepMs >= minPauseMs) out += Pause(i * stepMs, run * stepMs)
      run = 0
    }
  }
  return out
}
