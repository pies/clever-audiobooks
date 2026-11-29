package pl.ninozaur.audiobooks.library

import java.io.InputStream

/**
 * Finds pauses in an MP3 without decoding it: each frame's side info says, per granule (576
 * samples), how many bits the audio took and its global gain. Encoders show silence one of two
 * ways: digital silence takes no bits at all; faint background noise keeps taking bits, but its
 * gain drops to the file's lowest level. Reading only this, an hour of MP3 takes a second or two
 * where decoding it takes over a minute on a phone.
 *
 * Checked on four audiobooks from different publishers against real loudness: 35 of 36 pauses of
 * 2 s or more found, the extra ones being real pauses just under 2 s.
 */
class Mp3Granules(val secondsPerGranule: Double, val bits: ShortArray, val gain: ByteArray, val count: Int)

private val BITRATES_MPEG1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
private val BITRATES_MPEG2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
private val RATES = mapOf(3 to intArrayOf(44100, 48000, 32000), 2 to intArrayOf(22050, 24000, 16000), 0 to intArrayOf(11025, 12000, 8000))

/** Reads the granules of an MP3 stream; null when it isn't MP3 (no frames found). */
fun readMp3Granules(input: InputStream): Mp3Granules? {
  val r = Reader(input)
  // An ID3v2 tag at the start: skipped whole (it may hold a cover of a few hundred KB).
  if (r.ensure(10) && r.byte(0) == 'I'.code && r.byte(1) == 'D'.code && r.byte(2) == '3'.code) {
    r.skip(10L + (((r.byte(6) and 0x7f) shl 21) or ((r.byte(7) and 0x7f) shl 14) or ((r.byte(8) and 0x7f) shl 7) or (r.byte(9) and 0x7f)))
  }
  var bits = ShortArray(1 shl 16)
  var gain = ByteArray(1 shl 16)
  var n = 0
  var version = -1
  var rate = 0
  while (r.ensure(4)) {
    val h = (r.byte(0) shl 24) or (r.byte(1) shl 16) or (r.byte(2) shl 8) or r.byte(3)
    val ver = (h ushr 19) and 3
    val bri = (h ushr 12) and 15
    val sri = (h ushr 10) and 3
    val ok = (h ushr 21) and 0x7ff == 0x7ff && (h ushr 17) and 3 == 1 && ver != 1 && bri != 0 && bri != 15 && sri != 3 &&
      (version < 0 || (ver == version && RATES.getValue(ver)[sri] == rate))
    if (!ok) { r.skip(1); continue }
    val mpeg1 = ver == 3
    val sr = RATES.getValue(ver)[sri]
    if (version < 0) { version = ver; rate = sr }
    val br = (if (mpeg1) BITRATES_MPEG1 else BITRATES_MPEG2)[bri] * 1000
    val size = (if (mpeg1) 144 else 72) * br / sr + ((h ushr 9) and 1)
    val channels = if ((h ushr 6) and 3 == 3) 1 else 2
    val sideStart = 4 + if ((h ushr 16) and 1 == 0) 2 else 0
    if (!r.ensure(sideStart + 32)) break
    val b = BitReader(r, sideStart)
    if (mpeg1) { b.get(9); b.get(if (channels == 1) 5 else 3); b.get(4 * channels) } else { b.get(8); b.get(if (channels == 1) 1 else 2) }
    repeat(if (mpeg1) 2 else 1) {
      var spent = 0
      var g = 0
      repeat(channels) {
        spent += b.get(12)       // part2_3_length: bits of audio data
        b.get(9)                 // big_values
        g = maxOf(g, b.get(8))   // global_gain
        b.get(if (mpeg1) 4 else 9); b.get(1); b.get(22); b.get(if (mpeg1) 3 else 2)
      }
      if (n == bits.size) { bits = bits.copyOf(n * 2); gain = gain.copyOf(n * 2) }
      bits[n] = (spent / channels).toShort()
      gain[n] = g.toByte()
      n++
    }
    r.skip(maxOf(size, 1).toLong())
  }
  if (n == 0) return null
  return Mp3Granules(576.0 / rate, bits, gain, n)
}

/** Pauses of at least [minPauseMs] in 50 ms steps (lengths with 0.2 s added: frame edges make them read short). */
fun mp3Pauses(g: Mp3Granules, minPauseMs: Long = 1_200): List<Pause> {
  // The file's typical bits (median), and its low gain level among granules that hold audio.
  val bitsHist = IntArray(4096)
  for (i in 0 until g.count) bitsHist[g.bits[i].toInt() and 0xfff]++
  val medianBits = percentile(bitsHist, g.count, 50)
  val nearlyNone = medianBits * 0.05
  val gainHist = IntArray(256)
  var audible = 0
  for (i in 0 until g.count) if (g.bits[i] > nearlyNone) { gainHist[g.gain[i].toInt() and 0xff]++; audible++ }
  val floor = percentile(gainHist, audible, 20) + 4
  // A 50 ms window is quiet when all its granules are.
  val windows = ((g.count * g.secondsPerGranule) * 20).toInt() + 1
  val loud = BooleanArray(windows)
  for (i in 0 until g.count) {
    val quiet = g.bits[i] <= nearlyNone || (g.gain[i].toInt() and 0xff) <= floor
    if (!quiet) loud[(i * g.secondsPerGranule * 20).toInt().coerceAtMost(windows - 1)] = true
  }
  val out = mutableListOf<Pause>()
  var run = 0
  for (w in 0 until windows) {
    if (!loud[w]) run++ else {
      if (run * 50L + 200 >= minPauseMs) out += Pause(w * 50L, run * 50L + 200)
      run = 0
    }
  }
  return out
}

private fun percentile(hist: IntArray, total: Int, p: Int): Int {
  var seen = 0
  val target = total.toLong() * p / 100
  for (v in hist.indices) { seen += hist[v]; if (seen > target) return v }
  return hist.lastIndex
}

/** Reads a stream through a buffer, looking ahead a few bytes and skipping the rest. */
/**
 * An MP3's length from its first frame's Xing, Info or VBRI header, which most encoders write: the
 * number of frames, so the length is exact. Null without one. Android's own reader guesses the
 * length of a file from a share from the first frame's bitrate, which for a variable-bitrate book
 * can be nearly twice the real length (and the same book on the phone then doesn't match it).
 */
fun mp3HeaderDurationMs(input: InputStream): Long? {
  val r = Reader(input)
  if (r.ensure(10) && r.byte(0) == 'I'.code && r.byte(1) == 'D'.code && r.byte(2) == '3'.code) {
    r.skip(10L + (((r.byte(6) and 0x7f) shl 21) or ((r.byte(7) and 0x7f) shl 14) or ((r.byte(8) and 0x7f) shl 7) or (r.byte(9) and 0x7f)))
  }
  // The first frame, within the first few KB after the tag.
  var scanned = 0
  while (r.ensure(4) && scanned < 8192) {
    val h = (r.byte(0) shl 24) or (r.byte(1) shl 16) or (r.byte(2) shl 8) or r.byte(3)
    val ver = (h ushr 19) and 3
    val bri = (h ushr 12) and 15
    val sri = (h ushr 10) and 3
    if ((h ushr 21) and 0x7ff != 0x7ff || (h ushr 17) and 3 != 1 || ver == 1 || bri == 15 || sri == 3) { r.skip(1); scanned++; continue }
    val mpeg1 = ver == 3
    val rate = RATES.getValue(ver)[sri]
    val samples = if (mpeg1) 1152 else 576
    val mono = (h ushr 6) and 3 == 3
    // Xing/Info sits after the side info; VBRI 32 bytes after the header.
    val xing = 4 + if (mpeg1) (if (mono) 17 else 32) else (if (mono) 9 else 17)
    if (!r.ensure(maxOf(xing, 36) + 16)) return null
    fun tag(at: Int, t: String) = t.indices.all { r.byte(at + it) == t[it].code }
    fun int(at: Int) = (r.byte(at) shl 24) or (r.byte(at + 1) shl 16) or (r.byte(at + 2) shl 8) or r.byte(at + 3)
    val frames = when {
      (tag(xing, "Xing") || tag(xing, "Info")) && int(xing + 4) and 1 != 0 -> int(xing + 8)
      tag(36, "VBRI") -> int(36 + 14)
      else -> return null
    }
    if (frames <= 0) return null
    // The rate the audio frames have: some encoders write the header frame with another one
    // (44.1 kHz in front of 32 kHz audio), which would make the book a third shorter.
    val br = (if (mpeg1) BITRATES_MPEG1 else BITRATES_MPEG2)[bri] * 1000
    r.skip(((if (mpeg1) 144 else 72) * br / rate + ((h ushr 9) and 1)).toLong().coerceAtLeast(4))
    var audioRate = rate
    var looked = 0
    while (r.ensure(4) && looked < 4096) {
      val n = (r.byte(0) shl 24) or (r.byte(1) shl 16) or (r.byte(2) shl 8) or r.byte(3)
      val nsri = (n ushr 10) and 3
      if ((n ushr 21) and 0x7ff == 0x7ff && (n ushr 17) and 3 == 1 && (n ushr 19) and 3 == ver && (n ushr 12) and 15 != 15 && nsri != 3) {
        audioRate = RATES.getValue(ver)[nsri]
        break
      }
      r.skip(1); looked++
    }
    return frames.toLong() * samples * 1000 / audioRate
  }
  return null
}

private class Reader(private val input: InputStream) {
  private var buf = ByteArray(1 shl 16)
  private var pos = 0
  private var len = 0
  private var eof = false

  fun ensure(n: Int): Boolean {
    if (len - pos >= n) return true
    if (pos > 0) { System.arraycopy(buf, pos, buf, 0, len - pos); len -= pos; pos = 0 }
    if (buf.size < n) buf = buf.copyOf(n)
    while (len < n && !eof) {
      val k = input.read(buf, len, buf.size - len)
      if (k < 0) eof = true else len += k
    }
    return len - pos >= n
  }

  fun byte(i: Int) = buf[pos + i].toInt() and 0xff

  fun skip(n: Long) {
    var left = n
    val inBuf = minOf(left, (len - pos).toLong())
    pos += inBuf.toInt(); left -= inBuf
    while (left > 0) {
      val k = input.skip(left)
      if (k <= 0) { if (input.read() < 0) { eof = true; return } else left-- } else left -= k
    }
  }
}

private class BitReader(private val r: Reader, start: Int) {
  private var bit = start * 8
  fun get(n: Int): Int {
    var v = 0
    repeat(n) { v = (v shl 1) or ((r.byte(bit ushr 3) ushr (7 - (bit and 7))) and 1); bit++ }
    return v
  }
}
