package pl.ninozaur.audiobooks.library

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
      setProgress(workDataOf(KEY_STATUS to "Listening for the language: book $done of $total"))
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
fun pauses(context: Context, uri: String, headers: Map<String, String>?, minPauseMs: Long = 1_200): List<Long> {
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
  return findPauses(levels, 50, minPauseMs)
}

/** Ends of quiet stretches in loudness steps of [stepMs]; quiet: some 23 dB below typical speech (the 60th percentile). */
fun findPauses(levels: List<Float>, stepMs: Long, minPauseMs: Long): List<Long> {
  if (levels.isEmpty()) return emptyList()
  val quiet = levels.sorted()[levels.size * 3 / 5] * 0.005f + 1e-9f
  val out = mutableListOf<Long>()
  var run = 0
  for ((i, l) in levels.withIndex()) {
    if (l < quiet) run++ else {
      if (run * stepMs >= minPauseMs) out += i * stepMs
      run = 0
    }
  }
  return out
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
  override suspend fun doWork(): Result {
    val app = applicationContext.app
    if (!app.settings.whisperChapters) return Result.success()
    val dao = app.db.books()
    val spoken = SpokenLanguage(applicationContext)
    var handle = 0L
    var done = 0
    try {
      while (true) {
        val book = dao.nextForWhisper(20 * 60_000L) ?: break
        done++
        setProgress(workDataOf(LanguageWorker.KEY_STATUS to "Listening for chapters: ${book.title}"))
        if (handle == 0L) handle = Whisper.load(spoken.model().path).takeIf { it != 0L } ?: return Result.failure()
        val lang = book.language?.takeIf { it == "pl" || it == "en" } ?: "auto"
        val tracks = dao.tracks(book.id)
        val perTrack = tracks.map { t ->
          if (t.durationMs < 20 * 60_000L) return@map emptyList()
          val src = pl.ninozaur.audiobooks.remote.streamUrl(t.playUri)
          val headers = app.settings.authFor(src)?.let { mapOf("Authorization" to it) }
          val found = mutableListOf<FileChapter>()
          var last = -60_000L
          for (at in pauses(applicationContext, src, headers).filter { it > 5_000 }) {
            if (at - last < 60_000) continue  // chapters aren't a minute apart
            val pcm = spoken.decode(src, (at - 300) * 1000, headers, seconds = 6) ?: continue
            val text = Whisper.transcribe(handle, pcm, lang, 4)?.let { String(it, Charsets.UTF_8) } ?: continue
            spokenChapterTitle(text)?.let { found += FileChapter(at, it); last = at }
          }
          found
        }
        val chapters = bookChapters(perTrack.map { list -> if (list.isEmpty()) list else listOf(FileChapter(0, "Beginning")) + list })
          .filter { it.third.isNotEmpty() || it.second == 0L }
          .mapIndexed { i, (track, start, title) -> pl.ninozaur.audiobooks.data.Chapter(book.id, i, track, start, title.ifBlank { "Chapter ${i + 1}" }, "whisper") }
        if (chapters.count { it.startMs > 0 } >= 2) dao.replaceChapters(book.id, chapters)
        Log.i("WhisperChapters", "${book.title}: ${chapters.size} chapters")
        dao.setWhisperChecked(book.id)
      }
    } catch (e: IOException) {
      return Result.retry()
    } finally {
      if (handle != 0L) Whisper.free(handle)
    }
    return Result.success()
  }

  companion object {
    const val NAME = "whisper-chapters"

    fun start(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        NAME, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<WhisperChapterWorker>()
          .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).setRequiredNetworkType(NetworkType.UNMETERED).build())
          .build(),
      )
    }
  }
}
