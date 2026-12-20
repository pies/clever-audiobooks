package pl.ninozaur.audiobooks.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import pl.ninozaur.audiobooks.chapters.Bytes
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

class AacFramesTest {
  private class FileBytes(f: File) : Bytes {
    private val raf = RandomAccessFile(f, "r")
    override val size = raf.length()
    override fun read(offset: Long, length: Int): ByteArray {
      val n = minOf(length.toLong(), size - offset).toInt().coerceAtLeast(0)
      return ByteArray(n).also { raf.seek(offset); raf.readFully(it) }
    }
    override fun close() = raf.close()
  }

  @Test fun frameHeaders() {
    // Frames built bit by bit. SCE (000), tag, global_gain 160, long window, max_sfb 5, no predictor:
    fun bits(s: String) = s.chunked(8).map { it.padEnd(8, '0').toInt(2).toByte() }.toByteArray()
    assertEquals(160 to 5, aacFrameInfo(bits("000" + "0000" + "10100000" + "0" + "00" + "0" + "000101" + "0"), 4))
    // Short windows: max_sfb doesn't count.
    assertEquals(120 to -1, aacFrameInfo(bits("000" + "0000" + "01111000" + "0" + "10" + "0" + "1101" + "1111111"), 4))
    // CPE without a common window: the first channel's gain comes first.
    assertEquals(130 to 46, aacFrameInfo(bits("001" + "0000" + "0" + "10000010" + "0" + "00" + "0" + "101110" + "0"), 4))
    assertEquals(null, aacFrameInfo(bits("110" + "0000"), 1))  // a fill element
  }

  /** Real books: the pauses of 2 s+ that decoding finds in their first hour (checked with ffmpeg). */
  private fun check(path: String, real: List<Long>, atLeast: Int) {
    val f = File(System.getProperty("user.home"), path)
    Assume.assumeTrue(f.exists())
    val t = System.currentTimeMillis()
    val index = FileBytes(f).use { readAacIndex(it) }!!
    val found = f.inputStream().buffered(1 shl 16).use { aacPauses(index, it) }.filter { it.lengthMs >= 2_000 && it.endMs < 3_600_000 }.map { it.endMs / 1000 }
    println("${f.name}: ${index.sizes.size} frames in ${System.currentTimeMillis() - t} ms; pauses ${found.size}")
    val hit = real.count { r -> found.any { abs(it - r) <= 1 } }
    assertTrue("found $hit of ${real.size}", hit >= atLeast)
  }

  @Test fun projectHailMary() = check(
    "Media/Audiobooks/EN/Andy Weir - Project Hail Mary.m4b",
    listOf(12, 18, 21, 367, 652, 790, 1057, 1421, 1424, 1427, 2222, 2225, 2616, 2916, 3129, 3355), 13,
  )

  @Test fun theMartian() = check(
    "Media/Audiobooks/EN/Andy Weir - The Martian.m4b",
    listOf(4, 814, 1151, 1329, 1337, 1341, 1568, 1634, 1784, 1907, 1912, 2208, 2389, 2595, 2982, 2988, 3192, 3323), 17,
  )
}
