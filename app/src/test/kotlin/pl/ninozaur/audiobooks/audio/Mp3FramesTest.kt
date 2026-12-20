package pl.ninozaur.audiobooks.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

class Mp3FramesTest {
  /** A minute of granules (~26 ms each): speech with given (bits, gain), and a quiet stretch. */
  private fun granules(quietFrom: Double, quietTo: Double, quietBits: Int, quietGain: Int): Mp3Granules {
    val spg = 576.0 / 22050
    val n = (60 / spg).toInt()
    val bits = ShortArray(n); val gain = ByteArray(n)
    val rnd = Random(1)
    for (i in 0 until n) {
      val t = i * spg
      val quiet = t in quietFrom..quietTo
      bits[i] = (if (quiet) quietBits else 1500 + (i % 7) * 20).toShort()
      gain[i] = (if (quiet) quietGain else 150 + rnd.nextInt(30)).toByte()  // speech: the gain jumps about
    }
    return Mp3Granules(spg, bits, gain, n)
  }

  @Test fun digitalSilenceTakesNoBits() {
    val p = mp3Pauses(granules(20.0, 23.0, 0, 210), 2_000)
    assertEquals(1, p.size)
    assertTrue(p[0].endMs in 22_900..23_200 && p[0].lengthMs in 2_900..3_300)
  }

  @Test fun noisySilenceHasTheLowestGain() {
    // Constant bitrate: the bits don't change in the pause, only the gain drops.
    val p = mp3Pauses(granules(30.0, 32.5, 1500, 120), 2_000)
    assertEquals(1, p.size)
    assertTrue(p[0].endMs in 32_400..32_700)
  }

  @Test fun speechAloneHasNoPauses() = assertEquals(emptyList<Pause>(), mp3Pauses(granules(-1.0, -1.0, 0, 0), 1_200))

  /** On a real audiobook: the pauses of 2 s+ that decoding finds in its first hour (checked with ffmpeg). */
  @Test fun realBook() {
    val f = File(System.getProperty("user.home"), "Media/Audiobooks/PL/Dennis E Taylor - Bobiverse PL 1 - Nasze imie Legion, nasze imie Bob.mp3")
    Assume.assumeTrue(f.exists())
    val t = System.currentTimeMillis()
    val g = f.inputStream().use { readMp3Granules(it) }!!
    val found = mp3Pauses(g).filter { it.lengthMs >= 2_000 && it.endMs < 3_600_000 }.map { it.endMs / 1000 }
    println("read ${g.count} granules in ${System.currentTimeMillis() - t} ms; pauses: $found")
    val real = listOf(17L, 31, 94, 114, 547, 631, 1002, 1235, 1276, 1364, 1394, 1400, 2661, 2947, 3360, 3595)
    val hit = real.count { r -> found.any { abs(it - r) <= 1 } }
    assertTrue("found $hit of ${real.size}", hit >= 15)
  }
}
