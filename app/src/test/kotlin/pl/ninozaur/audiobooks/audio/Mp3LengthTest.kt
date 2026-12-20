package pl.ninozaur.audiobooks.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class Mp3LengthTest {
  /** An MPEG-1 Layer III frame at 32 kHz, with [tag] ("Xing", "Info", "VBRI") at its place. */
  private fun mp3(mono: Boolean, tag: String?, frames: Int, id3: Int = 0, headerAt44k: Boolean = false): ByteArray {
    val out = ByteArrayOutputStream()
    if (id3 > 0) {
      out.write("ID3".toByteArray()); out.write(byteArrayOf(4, 0, 0))
      out.write(byteArrayOf(((id3 shr 21) and 0x7f).toByte(), ((id3 shr 14) and 0x7f).toByte(), ((id3 shr 7) and 0x7f).toByte(), (id3 and 0x7f).toByte()))
      out.write(ByteArray(id3))
    }
    val frame = ByteArray(417)
    frame[0] = 0xFF.toByte(); frame[1] = 0xFB.toByte(); frame[2] = 0x98.toByte(); frame[3] = if (mono) 0xC0.toByte() else 0
    if (tag != null) {
      val at = if (tag == "VBRI") 36 else if (mono) 21 else 36
      tag.toByteArray().copyInto(frame, at)
      fun int(i: Int, v: Int) { for (k in 0..3) frame[i + k] = (v ushr (24 - 8 * k)).toByte() }
      if (tag == "VBRI") int(at + 14, frames) else { int(at + 4, 1); int(at + 8, frames) }
    }
    if (headerAt44k) frame[2] = 0x90.toByte()  // 44.1 kHz; 128 kbps there is 417 bytes too
    out.write(frame)
    // An audio frame after it, at 32 kHz.
    out.write(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x98.toByte(), 0)); out.write(ByteArray(413))
    return out.toByteArray()
  }

  private fun length(b: ByteArray) = mp3HeaderDurationMs(ByteArrayInputStream(b))

  // 1152 samples a frame at 32 kHz: 36 ms.
  @Test fun xing() = assertEquals(36_000L, length(mp3(mono = false, tag = "Xing", frames = 1000)))
  @Test fun infoInMono() = assertEquals(36_000L, length(mp3(mono = true, tag = "Info", frames = 1000)))
  @Test fun vbri() = assertEquals(36_000L, length(mp3(mono = false, tag = "VBRI", frames = 1000)))
  @Test fun afterAnId3Tag() = assertEquals(36_000L, length(mp3(mono = false, tag = "Xing", frames = 1000, id3 = 5000)))
  @Test fun noHeader() = assertNull(length(mp3(mono = false, tag = null, frames = 0)))

  // The header frame says 44.1 kHz, the audio is 32 kHz (as in The Pattern Seekers): the audio's rate counts.
  @Test fun headerFrameWithAnotherRate() = assertEquals(36_000L, length(mp3(mono = false, tag = "Xing", frames = 1000, headerAt44k = true)))

  // The Pattern Seekers: 571 342 frames at 32 kHz is 5 h 42 min 48 s, not the 10 h 35 min guessed.
  @Test fun aLongBook() = assertEquals(20_568_312L, length(mp3(mono = false, tag = "Xing", frames = 571_342)))
}
