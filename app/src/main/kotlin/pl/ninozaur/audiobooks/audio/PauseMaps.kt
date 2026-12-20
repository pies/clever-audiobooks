package pl.ninozaur.audiobooks.audio

import android.content.Context
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.remote.isShareUri
import pl.ninozaur.audiobooks.remote.streamUrl
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Where a file's pauses are, down to the short ones between sentences (0.35 s and up): read from
 * its frame headers in under a second an hour, and kept as a small file. Playback uses them to
 * land at the start of a sentence (smart rewind, "Fell asleep?") and to let the sleep timer stop
 * in a pause instead of mid-word.
 */
object PauseMaps {
  const val SENTENCE_MS = 350L
  private val memory = object : LinkedHashMap<String, List<Pause>>(8, 0.75f, true) {
    override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Pause>>) = size > 8
  }

  private fun file(context: Context, uri: String) = File(File(context.filesDir, "pauses").apply { mkdirs() }, "%08x.bin".format(uri.hashCode()))

  /** The saved map of a file, if there is one. */
  fun cached(context: Context, uri: String): List<Pause>? = synchronized(memory) {
    memory[uri] ?: runCatching {
      DataInputStream(file(context, uri).inputStream().buffered()).use { d ->
        if (d.readUTF() != uri) return@use null
        List(d.readInt()) { Pause(d.readInt().toLong(), d.readInt().toLong()) }
      }
    }.getOrNull()?.also { memory[uri] = it }
  }

  fun save(context: Context, uri: String, pauses: List<Pause>) {
    synchronized(memory) { memory[uri] = pauses }
    runCatching {
      DataOutputStream(file(context, uri).outputStream().buffered()).use { d ->
        d.writeUTF(uri)
        d.writeInt(pauses.size)
        pauses.forEach { d.writeInt(it.endMs.toInt()); d.writeInt(it.lengthMs.toInt()) }
      }
    }.onFailure { Trail.w("PauseMaps", "Can't save", it) }
  }

  /**
   * A track's map: saved, else read now from its frames when the file is on the phone (a share's
   * file would mean downloading it all again; those get theirs from the chapter search).
   */
  fun forTrack(context: Context, track: Track): List<Pause>? {
    cached(context, track.uri)?.let { return it }
    val local = track.localUri ?: track.uri.takeIf { !isShareUri(it) } ?: return null
    val pauses = pausesFromFrames(context, local, null, track.durationMs, SENTENCE_MS) ?: return null
    save(context, track.uri, pauses)
    return pauses
  }

  /** A track's map, saved or found now wherever the file is (a share's is read over the network) and saved. */
  fun find(context: Context, track: Track): List<Pause> {
    cached(context, track.uri)?.let { return it }
    val src = streamUrl(track.playUri)
    return findPausesIn(context, src, context.app.settings.authHeaders(src), track.durationMs, SENTENCE_MS).also { save(context, track.uri, it) }
  }

  /** Where speech starts again after the last pause at or before [ms], if one is within [lookBackMs]. */
  fun sentenceStart(pauses: List<Pause>, ms: Long, lookBackMs: Long, slackMs: Long = 300): Long? =
    pauses.lastOrNull { it.endMs <= ms + slackMs && it.endMs >= ms - lookBackMs }?.let { (it.endMs - 150).coerceAtLeast(0) }

  /** Where the first pause starting at or after [ms] begins, if within [withinMs]. */
  fun nextPauseStart(pauses: List<Pause>, ms: Long, withinMs: Long): Long? =
    pauses.firstOrNull { it.endMs - it.lengthMs >= ms }?.let { it.endMs - it.lengthMs }?.takeIf { it - ms <= withinMs }
}
