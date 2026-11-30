package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.data.Track
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pl.ninozaur.audiobooks.app

/** whisper.cpp through JNI (app/src/main/cpp/langid.cpp). */
object Whisper {
  init {
    System.loadLibrary("langid")
  }

  external fun load(modelPath: String): Long
  external fun free(handle: Long)
  /** Probabilities by language id, for 16 kHz mono samples; null on failure. */
  external fun detect(handle: Long, pcm: FloatArray, threads: Int): FloatArray?
  external fun langName(id: Int): String
  /** What is said (UTF-8), in "en", "pl" or "auto". */
  external fun transcribe(handle: Long, pcm: FloatArray, lang: String, threads: Int): ByteArray?
}

/**
 * Which language a book is read in, heard from 30 seconds of it by Whisper's smallest model
 * (32 MB, in the app). For books whose tags and online lookups don't tell.
 */
class SpokenLanguage(private val context: Context) {
  private val modelFile = File(context.filesDir, "whisper/ggml-tiny-q5_1.bin")

  /** The model, copied out of the app the first time (whisper.cpp reads it from a file). */
  suspend fun model(): File = withContext(Dispatchers.IO) {
    if (modelFile.exists()) return@withContext modelFile
    modelFile.parentFile!!.mkdirs()
    val part = File(modelFile.path + ".part")
    context.assets.open("whisper/ggml-tiny-q5_1.bin").use { i -> part.outputStream().use { i.copyTo(it) } }
    part.renameTo(modelFile)
    modelFile
  }

  /**
   * The language spoken in a file ("pl", "en", …) and how sure Whisper is, from 30 seconds a little
   * way in (past opening music and credits).
   */
  suspend fun detect(uri: String, durationMs: Long, headers: Map<String, String>?): Pair<String, Float>? = withContext(Dispatchers.IO) {
    val startMs = when {
      durationMs <= 0 -> 0L
      else -> (durationMs * 3 / 10).coerceAtMost(10 * 60_000L).coerceAtMost((durationMs - 35_000).coerceAtLeast(0))
    }
    val pcm = decode(uri, startMs * 1000, headers) ?: return@withContext null
    val handle = Whisper.load(model().path)
    if (handle == 0L) throw IOException("Can't load the Whisper model")
    try {
      val probs = Whisper.detect(handle, pcm, Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) ?: return@withContext null
      val best = probs.indices.maxBy { probs[it] }
      Whisper.langName(best) to probs[best]
    } finally {
      Whisper.free(handle)
    }
  }

  /** 30 seconds from [startUs] as 16 kHz mono floats, whatever the file's format. */
  /** [seconds] from [startUs] as 16 kHz mono floats, whatever the file's format. */
  fun decode(uri: String, startUs: Long, headers: Map<String, String>?, seconds: Int = SECONDS): FloatArray? {
    val ex = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      ex.setDataSource(context, Uri.parse(uri), headers)
      val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        ?: return null
      ex.selectTrack(track)
      val format = ex.getTrackFormat(track)
      ex.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
      codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, null, null, 0); start() }
      var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      var floatPcm = false
      val mono = Samples(rate * seconds + 4096)
      val info = MediaCodec.BufferInfo()
      var inputDone = false
      // Enough source samples for 30 s once resampled (the rate is known for sure only after decoding starts).
      fun enough() = mono.size >= rate * seconds
      while (!enough()) {
        if (!inputDone) {
          val i = codec.dequeueInputBuffer(10_000)
          if (i >= 0) {
            val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
            else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
          }
        }
        val o = codec.dequeueOutputBuffer(info, 10_000)
        when {
          o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let { f ->
            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
          }
          o >= 0 -> {
            val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
            buf.position(info.offset); buf.limit(info.offset + info.size)
            // Down to one channel: the average of all.
            if (floatPcm) {
              val f = buf.asFloatBuffer()
              while (f.remaining() >= channels) { var sum = 0f; repeat(channels) { sum += f.get() }; mono += sum / channels }
            } else {
              val s = buf.asShortBuffer()
              while (s.remaining() >= channels) { var sum = 0f; repeat(channels) { sum += s.get() / 32768f }; mono += sum / channels }
            }
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
          }
        }
      }
      if (mono.size < rate * seconds.coerceAtMost(5) / 2) return null
      // To 16 kHz, linearly; plenty for telling languages apart.
      val outN = (mono.size.toLong() * 16000 / rate).toInt().coerceAtMost(16000 * seconds)
      return FloatArray(outN) { k ->
        val x = k.toDouble() * rate / 16000
        val i = x.toInt().coerceAtMost(mono.size - 2)
        val t = (x - i).toFloat()
        mono.data[i] * (1 - t) + mono.data[i + 1] * t
      }
    } catch (e: Exception) {
      Log.w("SpokenLanguage", "Can't decode $uri", e)
      return null
    } finally {
      runCatching { codec?.stop() }
      codec?.release()
      ex.release()
    }
  }

  /** A growing array of samples, without boxing each one. */
  private class Samples(capacity: Int) {
    var data = FloatArray(capacity)
    var size = 0
    operator fun plusAssign(v: Float) {
      if (size == data.size) data = data.copyOf(size * 2)
      data[size++] = v
    }
  }

  companion object {
    private const val SECONDS = 30
  }
}

/**
 * Listens to books whose language neither tags nor the lookup could tell, one at a time, over
 * WiFi (books on the computer are read from it). A book found to be Polish or English is
 * looked up again, for its series in that language.
 */
class LanguageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    val dao = app.db.books()
    if (!app.settings.languageDetection) return Result.success()
    val spoken = SpokenLanguage(applicationContext)
    val total = dao.countWithoutLanguage()
    var done = 0
    var relookup = false
    while (true) {
      val book = dao.nextWithoutLanguage() ?: break
      done++
      setProgress(workDataOf(KEY_STATUS to applicationContext.getString(R.string.listening_language, done, total)))
      val track = dao.tracks(book.id).maxByOrNull { it.durationMs.coerceAtMost(60 * 60_000L) } ?: dao.tracks(book.id).firstOrNull()
      val result = try {
        track?.let { t -> pl.ninozaur.audiobooks.remote.streamUrl(t.playUri).let { u -> spoken.detect(u, t.durationMs, app.settings.authFor(u)?.let { mapOf("Authorization" to it) }) } }
      } catch (e: IOException) {
        Log.w("LanguageWorker", "${book.title}: ${e.message}")
        return Result.retry()
      }
      Log.i("LanguageWorker", "${book.title}: $result")
      // Sure enough: that language. Otherwise "und", so it isn't asked again.
      val lang = result?.takeIf { it.second >= 0.5f }?.first ?: "und"
      val known = lang == "pl" || lang == "en"
      dao.setLanguage(book.id, lang, relookup = known && book.series == null)
      if (known && book.series == null) relookup = true
    }
    if (relookup) LookupWorker.start(applicationContext)
    return Result.success()
  }

  companion object {
    const val NAME = "language"
    const val KEY_STATUS = "status"

    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        NAME,
        ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<LanguageWorker>()
          .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build())
          .build(),
      )
    }
  }
}


/**
 * Where speech starts again after a long pause, in ms: the likely chapter breaks of a file.
 * Decodes the whole file once, measuring loudness in 50 ms steps; a pause is at least [minPauseMs]
 * well below the file's usual quiet level.
 */
fun pauses(context: Context, uri: String, headers: Map<String, String>?, minPauseMs: Long = 1_200): List<Pause> {
  val ex = MediaExtractor()
  var codec: MediaCodec? = null
  val levels = ArrayList<Float>()
  try {
    ex.setDataSource(context, Uri.parse(uri), headers)
    val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return emptyList()
    ex.selectTrack(track)
    val format = ex.getTrackFormat(track)
    codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, null, null, 0); start() }
    var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    var floatPcm = false
    var window = rate / 20
    var sum = 0.0
    var count = 0
    val info = MediaCodec.BufferInfo()
    var inputDone = false
    while (true) {
      if (!inputDone) {
        val i = codec.dequeueInputBuffer(10_000)
        if (i >= 0) {
          val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
          if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
          else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
        }
      }
      val o = codec.dequeueOutputBuffer(info, 10_000)
      if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        val f = codec.outputFormat
        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); window = rate / 20
        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
      } else if (o >= 0) {
        val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
        buf.position(info.offset); buf.limit(info.offset + info.size)
        if (floatPcm) {
          val f = buf.asFloatBuffer()
          while (f.remaining() >= channels) { val v = f.get(); repeat(channels - 1) { f.get() }; sum += v * v; if (++count == window) { levels += (sum / count).toFloat(); sum = 0.0; count = 0 } }
        } else {
          val sb = buf.asShortBuffer()
          while (sb.remaining() >= channels) { val v = sb.get() / 32768f; repeat(channels - 1) { sb.get() }; sum += v * v; if (++count == window) { levels += (sum / count).toFloat(); sum = 0.0; count = 0 } }
        }
        codec.releaseOutputBuffer(o, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
      }
    }
  } catch (e: Exception) {
    Log.w("Pauses", "Can't scan $uri", e)
    return emptyList()
  } finally {
    runCatching { codec?.stop() }
    codec?.release()
    ex.release()
  }
  return findPauseRuns(levels, 50, minPauseMs)
}

/**
 * Like [pauses], but quicker: the decoder is given input whenever it will take some (instead of
 * one frame, then waiting for output), each decoded block is copied at once, and loudness is
 * measured on every fourth sample of one channel, plenty to tell speech from silence.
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
  val pool = java.util.concurrent.Executors.newFixedThreadPool(parts)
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
        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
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
    Log.w("Pauses", "Can't scan $uri", e)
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
        val index = context.app.importer.openBytes(uri).use { readAacIndex(it) }
        index?.let { i -> openAudio(context, uri, headers)?.use { aacPauses(i, it.buffered(1 shl 16), minPauseMs) } }
      }
      else -> null
    }
  }.onFailure { Log.w("Pauses", "Can't read frames of $uri", it) }.getOrNull()
  // A long file whose frames show no pause at all is more likely one they don't describe well.
  return fromFrames?.takeIf { it.any { p -> p.lengthMs >= 1_200 } || durationMs < 10 * 60_000L }
}

/** A file's bytes from the phone, a phone folder or a share (http://, with its login). */
private fun openAudio(context: Context, uri: String, headers: Map<String, String>?): java.io.InputStream? {
  val u = Uri.parse(uri)
  return when (u.scheme) {
    "http", "https" -> {
      val req = okhttp3.Request.Builder().url(uri).apply { headers?.forEach { (k, v) -> header(k, v) } }.build()
      val resp = pl.ninozaur.audiobooks.remote.WebDav.client.newCall(req).execute()
      if (resp.isSuccessful) resp.body.byteStream() else { resp.close(); null }
    }
    "file" -> java.io.File(u.path!!).inputStream()
    else -> context.contentResolver.openInputStream(u)
  }
}

/** A pause in speech: where it ends (speech starts again) and how long it was. */
data class Pause(val endMs: Long, val lengthMs: Long)

/** Ends of quiet stretches in loudness steps of [stepMs]; quiet: some 23 dB below typical speech (the 60th percentile). */
fun findPauses(levels: List<Float>, stepMs: Long, minPauseMs: Long): List<Long> = findPauseRuns(levels, stepMs, minPauseMs).map { it.endMs }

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

/**
 * Where to listen for a chapter announcement in a file: after its longest pauses only (chapter
 * breaks are the longest), at least 2 s long, not in the first seconds, 15 s apart, and at most
 * about ten per hour of audio. Listening after every short pause made a long book take hours.
 *
 * Once a book has shown how long its chapter breaks are ([learned]: the pauses before
 * announcements heard so far, two or more), only pauses of about that length are listened to,
 * nearest first, plus the two longest above it (a part break is often longer).
 */
fun chapterCandidates(pauses: List<Pause>, durationMs: Long, learned: List<Long> = emptyList()): List<Pause> {
  val most = maxOf(3, (durationMs / 360_000L).toInt())
  val usable = pauses.filter { it.lengthMs >= 2_000 && it.endMs > 5_000 }
  val ranked = if (learned.size >= 2) {
    val lo = learned.min() * 7 / 10
    val hi = learned.max() * 14 / 10
    val typical = learned.sorted()[learned.size / 2]
    usable.filter { it.lengthMs in lo..hi }.sortedBy { kotlin.math.abs(it.lengthMs - typical) } +
      usable.filter { it.lengthMs > hi }.sortedByDescending { it.lengthMs }.take(2)
  } else usable.sortedByDescending { it.lengthMs }
  val chosen = mutableListOf<Pause>()
  for (p in ranked) {
    if (chosen.size >= most) break
    if (chosen.none { kotlin.math.abs(it.endMs - p.endMs) < 15_000 }) chosen += p
  }
  return chosen.sortedBy { it.endMs }
}

private val SPOKEN_CHAPTER = Regex(
  "^\\W*(chapter|rozdzia[łl]|cz[ęe][śs][ćc]|part|book|ksi[ęe]ga|prologu?e?|prolog|epilogu?e?|epilog|interlude|intermezzo|introduction|wst[ęe]p|preface|przedmowa|afterword|pos[łl]owie)(?!\\p{L})",
  RegexOption.IGNORE_CASE,
)

/** A chapter title from what Whisper heard, if it's an announcement ("Chapter 12. The Road"); else null. */
fun spokenChapterTitle(text: String): String? {
  val t = text.trim().trimStart('-', '.', ' ', '"')
  if (!SPOKEN_CHAPTER.containsMatchIn(t)) return null
  val sentence = t.split(Regex("(?<=[.!?])\\s")).take(2).joinToString(" ").trim().trimEnd('.', ',')
  return sentence.take(50).replaceFirstChar { it.uppercase() }
}

/**
 * Listens for spoken chapter announcements in long books without chapters, while charging:
 * after each long pause, 6 seconds go to Whisper; "Chapter 12" and the like become chapters.
 */
class WhisperChapterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  private val app = context.app
  private val dao = app.db.books()
  private val spoken = SpokenLanguage(context)
  private var handle = 0L

  override suspend fun doWork(): Result {
    // One book the user asked for (from its menu), or the next book that hasn't been listened to.
    val only = inputData.getLong(KEY_BOOK, -1).takeIf { it >= 0 }
    if (only == null && !app.settings.whisperChapters) return Result.success()
    try {
      if (only != null) {
        dao.book(only)?.let { listen(it) }
        start(applicationContext)  // the background search carries on afterwards
      } else {
        while (true) listen(dao.nextForWhisper(MIN_TRACK_MS) ?: break)
      }
    } catch (e: IOException) {
      return Result.retry()
    } finally {
      if (handle != 0L) Whisper.free(handle)
    }
    return Result.success()
  }

  private suspend fun hear(src: String, headers: Map<String, String>?, atMs: Long, lang: String): Announcement? {
    if (handle == 0L) handle = Whisper.load(spoken.model().path).takeIf { it != 0L } ?: throw IOException("Whisper didn't load")
    val pcm = spoken.decode(src, (atMs - 300) * 1000, headers, seconds = 6) ?: return null
    return Whisper.transcribe(handle, pcm, lang, 4)?.let { String(it, Charsets.UTF_8) }?.let(::parseAnnouncement)
  }

  private suspend fun status(text: String) = setProgress(workDataOf(LanguageWorker.KEY_STATUS to text))

  /** Listens for a book's chapter announcements, saving how far it got as it goes. */
  private suspend fun listen(book: pl.ninozaur.audiobooks.data.Book) {
    val lang = book.language?.takeIf { it == "pl" || it == "en" } ?: "auto"
    val tracks = dao.tracks(book.id)
    // Saved after each file and each pause, so an interruption (unplugging, an update) carries on.
    val progress = WhisperProgress.load(applicationContext, book.id)
    for (t in tracks.filter { it.idx >= progress.next }) {
      val part = if (tracks.size > 1) applicationContext.getString(R.string.part_n_of, t.idx + 1, tracks.size) else ""
      status(applicationContext.getString(R.string.listening_chapters, book.title + part))
      if (t.durationMs >= 20 * 60_000L) {
        val src = pl.ninozaur.audiobooks.remote.streamUrl(t.playUri)
        val headers = app.settings.authFor(src)?.let { mapOf("Authorization" to it) }
        // The pauses are found once (down to the short ones between sentences, kept for playback)
        // and the ones to listen after saved; then each one is saved as it's done.
        val candidates = progress.candidates ?: run {
          val pauses = findPausesIn(applicationContext, src, headers, t.durationMs, PauseMaps.SENTENCE_MS)
          PauseMaps.save(applicationContext, t.uri, pauses)
          chapterCandidates(pauses, t.durationMs, progress.learned).also {
            progress.candidates = it
            progress.save(applicationContext, book.id)
          }
        }
        while (progress.checked < candidates.size) {
          val pause = candidates[progress.checked]
          hear(src, headers, pause.endMs, lang)?.let {
            progress.found[t.idx] = progress.found[t.idx].orEmpty() + FileChapter(pause.endMs, it.title)
            progress.learned += pause.lengthMs  // what a chapter break sounds like in this book
          }
          progress.checked++
          progress.save(applicationContext, book.id)
        }
        progress.heardMs += t.durationMs
      }
      progress.found.putIfAbsent(t.idx, emptyList())
      progress.next = t.idx + 1
      progress.candidates = null
      progress.checked = 0
      progress.save(applicationContext, book.id)
      // Nothing announced in the first hour and a half: this book doesn't say its chapters.
      if (progress.found.values.all { it.isEmpty() } && progress.heardMs >= 90 * 60_000L) {
        Log.i("WhisperChapters", "${book.title}: no spoken chapters in the first 90 minutes; stopping")
        break
      }
    }
    fillGaps(book, tracks, progress, lang)
    // Tidied: "Rozdział trzeci. Bob." → "Rozdział 3. Bob" (and titles saved by earlier versions too).
    val perTrack = tracks.map { t -> progress.found[t.idx].orEmpty().sortedBy { it.startMs }.map { it.copy(title = parseAnnouncement(it.title)?.title ?: it.title) } }
    val chapters = bookChapters(perTrack.map { list -> if (list.isEmpty()) list else listOf(FileChapter(0, "Beginning")) + list })
      .filter { it.third.isNotEmpty() || it.second == 0L }
      .mapIndexed { i, (track, start, title) -> pl.ninozaur.audiobooks.data.Chapter(book.id, i, track, start, title.ifBlank { "Chapter ${i + 1}" }, "whisper") }
    if (chapters.count { it.startMs > 0 } >= 2) dao.replaceChapters(book.id, chapters)
    Log.i("WhisperChapters", "${book.title}: ${chapters.size} chapters")
    dao.setWhisperChecked(book.id)
    WhisperProgress.clear(applicationContext, book.id)
  }

  /**
   * Chapters 1, 2, 4, 5 found: 3 was missed. Between its neighbours, shorter pauses (1.2 s and up)
   * are listened to as well, those nearest the book's chapter-break length first, about four per
   * missing chapter. Gaps of up to five chapters; numbering that jumps further is likely misheard.
   */
  private suspend fun fillGaps(book: pl.ninozaur.audiobooks.data.Book, tracks: List<Track>, progress: WhisperProgress, lang: String) {
    if (progress.gapsDone) return
    data class Found(val track: Int, val ms: Long, val a: Announcement)
    val numbered = tracks.flatMap { t ->
      progress.found[t.idx].orEmpty().mapNotNull { f -> parseAnnouncement(f.title)?.takeIf { it.number != null }?.let { Found(t.idx, f.startMs, it) } }
    }.sortedWith(compareBy({ it.track }, { it.ms }))
    val typical = progress.learned.sorted().getOrNull(progress.learned.size / 2)
    for ((x, y) in numbered.zipWithNext()) {
      if (x.a.word != y.a.word) continue
      val missing = ((x.a.number!! + 1) until y.a.number!!).toMutableSet()
      if (missing.isEmpty() || missing.size > 5) continue
      status(applicationContext.getString(R.string.looking_for_missing, book.title, x.a.word.lowercase(), missing.joinToString()))
      var budget = missing.size * 4
      for (t in tracks.filter { it.idx in x.track..y.track && it.durationMs >= 20 * 60_000L }) {
        if (missing.isEmpty() || budget <= 0) break
        val from = if (t.idx == x.track) x.ms + 15_000 else 0
        val to = if (t.idx == y.track) y.ms - 15_000 else t.durationMs
        val src = pl.ninozaur.audiobooks.remote.streamUrl(t.playUri)
        val headers = app.settings.authFor(src)?.let { mapOf("Authorization" to it) }
        val pauses = PauseMaps.cached(applicationContext, t.uri)
          ?: findPausesIn(applicationContext, src, headers, t.durationMs, PauseMaps.SENTENCE_MS).also { PauseMaps.save(applicationContext, t.uri, it) }
        val near = pauses.filter { it.endMs in from..to && it.lengthMs >= 1_200 }
          .sortedBy { p -> typical?.let { kotlin.math.abs(p.lengthMs - it) } ?: -p.lengthMs }
        for (p in near) {
          if (missing.isEmpty() || budget-- <= 0) break
          val a = hear(src, headers, p.endMs, lang) ?: continue
          if (a.word == x.a.word && a.number in missing) {
            progress.found[t.idx] = progress.found[t.idx].orEmpty() + FileChapter(p.endMs, a.title)
            missing -= a.number!!
            Log.i("WhisperChapters", "${book.title}: found the missing ${a.title}")
          }
        }
      }
    }
    progress.gapsDone = true
    progress.save(applicationContext, book.id)
  }

  companion object {
    /** Books with a file this long or longer and no chapters are listened to. */
    const val MIN_TRACK_MS = 20 * 60_000L
    const val NAME = "whisper-chapters"
    const val TAG = "whisper-chapters"
    const val KEY_BOOK = "book"

    /**
     * The background search. Finding pauses costs about a second per hour of audio now, so it no
     * longer waits for the charger: only for WiFi (files on a share) and a battery that isn't low.
     */
    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        NAME, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<WhisperChapterWorker>()
          .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiredNetworkType(NetworkType.UNMETERED).build())
          .addTag(TAG)
          .build(),
      )
    }

    /** One book, now (the user asked). The background search pauses meanwhile and carries on after. */
    fun startFor(context: Context, bookId: Long) {
      val wm = WorkManager.getInstance(context)
      wm.cancelUniqueWork(NAME)
      wm.enqueueUniqueWork(
        "$NAME-book", ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<WhisperChapterWorker>().setInputData(workDataOf(KEY_BOOK to bookId)).addTag(TAG).build(),
      )
    }
  }
}

/**
 * How far listening for a book's chapters got: the file being listened to ([next]), the pauses in
 * it to listen after ([candidates], once found) and how many of them are done ([checked]), what
 * each file announced, how much was heard, and how long its chapter breaks are ([learned]).
 */
class WhisperProgress(
  var next: Int = 0,
  var heardMs: Long = 0,
  val found: MutableMap<Int, List<FileChapter>> = mutableMapOf(),
  var candidates: List<Pause>? = null,
  var checked: Int = 0,
  /** Lengths of the pauses before announcements heard so far. */
  val learned: MutableList<Long> = mutableListOf(),
  /** Missing chapter numbers have been looked for. */
  var gapsDone: Boolean = false,
) {
  fun save(context: Context, bookId: Long) {
    val f = org.json.JSONObject()
    found.forEach { (track, list) ->
      f.put(track.toString(), org.json.JSONArray().apply { list.forEach { put(org.json.JSONArray().put(it.startMs).put(it.title)) } })
    }
    val o = org.json.JSONObject().put("next", next).put("heard", heardMs).put("found", f).put("checked", checked)
      .put("learned", org.json.JSONArray().apply { learned.forEach { put(it) } }).put("gapsDone", gapsDone)
    candidates?.let { c -> o.put("pauses", org.json.JSONArray().apply { c.forEach { put(org.json.JSONArray().put(it.endMs).put(it.lengthMs)) } }) }
    prefs(context).edit().putString(bookId.toString(), o.toString()).apply()
  }

  companion object {
    private fun prefs(context: Context) = context.getSharedPreferences("whisper-chapters", Context.MODE_PRIVATE)

    fun load(context: Context, bookId: Long): WhisperProgress {
      val json = prefs(context).getString(bookId.toString(), null) ?: return WhisperProgress()
      return runCatching {
        val o = org.json.JSONObject(json)
        val f = o.getJSONObject("found")
        WhisperProgress(
          o.getInt("next"), o.getLong("heard"),
          f.keys().asSequence().associate { k ->
            val a = f.getJSONArray(k)
            k.toInt() to (0 until a.length()).map { a.getJSONArray(it).let { c -> FileChapter(c.getLong(0), c.getString(1)) } }
          }.toMutableMap(),
          o.optJSONArray("pauses")?.let { a -> (0 until a.length()).map { a.getJSONArray(it).let { p -> Pause(p.getLong(0), p.getLong(1)) } } }
            // Saved by an earlier version: positions only.
            ?: o.optJSONArray("candidates")?.let { a -> (0 until a.length()).map { Pause(a.getLong(it), 2_000) } },
          o.optInt("checked", 0),
          o.optJSONArray("learned")?.let { a -> MutableList(a.length()) { a.getLong(it) } } ?: mutableListOf(),
          o.optBoolean("gapsDone", false),
        )
      }.getOrDefault(WhisperProgress())
    }

    fun clear(context: Context, bookId: Long) = prefs(context).edit().remove(bookId.toString()).apply()
  }
}
