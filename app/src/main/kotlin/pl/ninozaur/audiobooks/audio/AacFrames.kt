package pl.ninozaur.audiobooks.audio

import pl.ninozaur.audiobooks.chapters.Bytes
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Finds pauses in an M4B/M4A (AAC) without decoding it, like [mp3Pauses] for MP3. The file's index
 * says where each AAC frame is; the first bytes of a frame say how many frequency bands it carries
 * (max_sfb) and its global gain. Encoders show silence one of two ways: digital silence carries
 * few bands (5 where speech has 46); faint background noise keeps its bands, but its loudest
 * gain stays near the file's lowest. A single odd 50 ms window inside a pause is let through.
 *
 * Checked on four audiobooks (two publishers, 44.1 and 22 kHz, 64 and 128 kbps) against real
 * loudness: 78 of 80 pauses of 2 s or more found.
 */
class AacIndex(
  val timescale: Int,
  val sizes: IntArray,
  /** Per chunk, in file order: where it starts and its first sample. */
  val chunkOffsets: LongArray,
  val chunkFirstSample: IntArray,
  /** Sample durations: (count, duration) runs. */
  val stts: List<Pair<Int, Int>>,
)

/** The audio track's frame index of an MP4, or null when there isn't one (or it isn't in order). */
fun readAacIndex(b: Bytes): AacIndex? {
  val moov = mp4Atoms(b, 0, b.size).firstOrNull { it.type == "moov" } ?: return null
  if (moov.size > 128L * 1024 * 1024) return null
  val trak = mp4Atoms(b, moov.body, moov.end).filter { it.type == "trak" }.firstOrNull { t ->
    val hdlr = mp4Path(b, t, "mdia", "hdlr") ?: return@firstOrNull false
    String(b.read(hdlr.body + 8, 4), Charsets.ISO_8859_1) == "soun"
  } ?: return null
  val mdhd = mp4Path(b, trak, "mdia", "mdhd") ?: return null
  val mh = ByteBuffer.wrap(b.read(mdhd.body, 24))
  val timescale = if (mh.get(0).toInt() == 1) mh.getInt(20) else mh.getInt(12)
  val stbl = mp4Path(b, trak, "mdia", "minf", "stbl") ?: return null
  fun table(type: String): ByteBuffer? =
    mp4Atoms(b, stbl.body, stbl.end).firstOrNull { it.type == type }?.let { ByteBuffer.wrap(b.read(it.body, (it.size - it.header).toInt())) }

  val stsz = table("stsz") ?: return null
  stsz.position(4)
  val fixed = stsz.int
  val count = stsz.int
  val sizes = IntArray(count) { if (fixed != 0) fixed else stsz.int }
  val offsets = table("stco")?.let { s -> s.position(4); LongArray(s.int) { s.int.toLong() and 0xffffffffL } }
    ?: table("co64")?.let { s -> s.position(4); LongArray(s.int) { s.long } } ?: return null
  val stsc = table("stsc") ?: return null
  stsc.position(4)
  val runs = List(stsc.int) { Triple(stsc.int, stsc.int, stsc.int) }  // first chunk (1-based), samples per chunk, description
  val first = IntArray(offsets.size)
  var sample = 0
  for (c in offsets.indices) {
    first[c] = sample
    sample += runs.last { c + 1 >= it.first }.second
  }
  // Frames are read in one pass through the file: they must come in time order.
  for (c in 1 until offsets.size) if (offsets[c] < offsets[c - 1]) return null
  val stts = table("stts") ?: return null
  stts.position(4)
  val durations = List(stts.int) { stts.int to stts.int }
  return AacIndex(timescale, sizes, offsets, first, durations)
}

/**
 * The pauses of at least [minPauseMs], reading each frame's first bytes from [input] (the whole
 * file, from its first byte), in one pass. Lengths have 0.2 s added: frame edges make them read short.
 */
fun aacPauses(index: AacIndex, input: InputStream, minPauseMs: Long = 1_200): List<Pause> {
  val totalSamples = index.stts.sumOf { it.first.toLong() * it.second }
  val windows = (totalSamples * 20 / index.timescale).toInt() + 2
  val maxGain = ShortArray(windows) { -1 }
  val maxBands = ByteArray(windows)
  val notLong = BooleanArray(windows)  // a short-window frame (or one not understood): its bands say nothing
  val seen = BooleanArray(windows)
  val bandsSeen = IntArray(64)

  var pos = 0L
  val head = ByteArray(32)
  var run = 0
  var left = index.stts.firstOrNull()?.first ?: 0
  var at = 0L  // the sample's start, in timescale units
  for (c in index.chunkOffsets.indices) {
    val end = if (c + 1 < index.chunkFirstSample.size) index.chunkFirstSample[c + 1] else index.sizes.size
    var offset = index.chunkOffsets[c]
    for (s in index.chunkFirstSample[c] until minOf(end, index.sizes.size)) {
      val size = index.sizes[s]
      if (offset > pos) { skipFully(input, offset - pos); pos = offset }
      val n = readUpTo(input, head, minOf(size, head.size))
      pos += n
      val w = (at * 20 / index.timescale).toInt().coerceIn(0, windows - 1)
      seen[w] = true
      val f = aacFrameInfo(head, n)
      if (f == null) notLong[w] = true
      else {
        if (f.second < 0) notLong[w] = true
        else {
          bandsSeen[f.second]++
          if (f.second > maxBands[w]) maxBands[w] = f.second.toByte()
        }
        if (f.first > maxGain[w]) maxGain[w] = f.first.toShort()
      }
      offset += size
      // Next sample's time.
      while (left == 0 && run + 1 < index.stts.size) { run++; left = index.stts[run].first }
      at += index.stts.getOrNull(run)?.second ?: 0
      left--
    }
  }

  // The file's usual band count, and its low gain level (10th percentile of each window's loudest).
  val usual = bandsSeen.indices.maxByOrNull { bandsSeen[it] } ?: 0
  val gainHist = IntArray(256)
  var counted = 0
  for (w in 0 until windows) if (maxGain[w] >= 0) { gainHist[maxGain[w].toInt()]++; counted++ }
  var floor = 255
  var acc = 0
  for (v in gainHist.indices) { acc += gainHist[v]; if (acc > counted / 10) { floor = v; break } }
  floor += 4

  val out = mutableListOf<Pause>()
  var quietRun = 0
  var gap = 0
  for (w in 0 until windows) {
    val quiet = seen[w] && ((!notLong[w] && maxBands[w] <= usual / 4) || maxGain[w] in 0..floor)
    if (quiet) { quietRun += 1 + gap; gap = 0 }
    else if (quietRun > 0) {
      gap++
      if (gap > 1) {  // one odd window inside a pause is let through, not two
        if (quietRun * 50L + 200 >= minPauseMs) out += Pause((w - gap + 1) * 50L, quietRun * 50L + 200)
        quietRun = 0; gap = 0
      }
    }
  }
  return out
}

/** (global gain, max_sfb) of an AAC frame's first channel; max_sfb -1 for short windows; null if not understood. */
fun aacFrameInfo(frame: ByteArray, length: Int): Pair<Int, Int>? {
  val b = BitsOf(frame, length)
  return try {
    // (max_sfb, or -1 for short windows; window groups; max_sfb as written, for the mid/side mask)
    fun icsInfo(): Triple<Int, Int, Int> {
      b.get(1); val ws = b.get(2); b.get(1)
      return if (ws == 2) {
        val msfb = b.get(4); val grouping = b.get(7)
        Triple(-1, 1 + Integer.bitCount(grouping.inv() and 0x7f), msfb)
      } else {
        val msfb = b.get(6)
        if (b.get(1) == 1) throw IllegalStateException("predictor")  // not AAC-LC
        Triple(msfb, 1, msfb)
      }
    }
    when (b.get(3).also { b.get(4) }) {
      0 -> { val g = b.get(8); g to icsInfo().first }  // SCE
      1 -> if (b.get(1) == 1) {  // CPE, common window: info, mid/side mask, then the first channel
        val (m, groups, raw) = icsInfo()
        if (b.get(2) == 1) b.get(groups * raw)
        b.get(8) to m
      } else { val g = b.get(8); g to icsInfo().first }
      else -> null
    }
  } catch (e: Exception) {
    null
  }
}

private class BitsOf(private val bytes: ByteArray, private val length: Int) {
  private var bit = 0
  fun get(n: Int): Int {
    var v = 0
    repeat(n) {
      if (bit ushr 3 >= length) throw IndexOutOfBoundsException()
      v = (v shl 1) or ((bytes[bit ushr 3].toInt() ushr (7 - (bit and 7))) and 1); bit++
    }
    return v
  }
}

private fun skipFully(input: InputStream, n: Long) {
  var left = n
  while (left > 0) {
    val k = input.skip(left)
    if (k > 0) left -= k else if (input.read() < 0) throw EOFException() else left--
  }
}

private fun readUpTo(input: InputStream, buf: ByteArray, n: Int): Int {
  var got = 0
  while (got < n) { val k = input.read(buf, got, n - got); if (k < 0) break; got += k }
  return got
}

// ---------- MP4 boxes ----------
internal class Mp4Atom(val type: String, val start: Long, val size: Long, val header: Int) {
  val body get() = start + header
  val end get() = start + size
}

internal fun mp4Atoms(b: Bytes, from: Long, to: Long): List<Mp4Atom> {
  val out = mutableListOf<Mp4Atom>()
  var p = from
  while (p + 8 <= to) {
    val h = ByteBuffer.wrap(b.read(p, 16.coerceAtMost((to - p).toInt())))
    var size = h.int.toLong() and 0xffffffffL
    val type = String(ByteArray(4).also { h.get(it) }, Charsets.ISO_8859_1)
    var header = 8
    if (size == 1L && h.remaining() >= 8) { size = h.long; header = 16 }
    if (size == 0L) size = to - p
    if (size < header) break
    out += Mp4Atom(type, p, size, header)
    p += size
  }
  return out
}

internal fun mp4Path(b: Bytes, from: Mp4Atom, vararg path: String): Mp4Atom? {
  var at = from
  for (type in path) at = mp4Atoms(b, at.body, at.end).firstOrNull { it.type == type } ?: return null
  return at
}
