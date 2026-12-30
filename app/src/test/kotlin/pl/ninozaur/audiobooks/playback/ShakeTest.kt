package pl.ninozaur.audiobooks.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShakeTest {
  /** Readings every 60 ms (the sensor's UI rate); the shakes they complete, by index. */
  private fun shakes(vararg g: Float): List<Int> {
    val s = Shake()
    return g.indices.filter { s.reading(g[it], it * 60L) }
  }

  @Test fun twoJoltsAreAShake() {
    // Out, back, out: the second jolt completes it.
    assertEquals(listOf(4), shakes(1f, 1f, 1.8f, 0.6f, 1.9f, 1f))
    // Down to almost nothing (the phone swinging) counts as a jolt too.
    assertEquals(listOf(3), shakes(1f, 0.2f, 1f, 1.8f, 1f))
  }

  @Test fun oneSoftJoltIsNot() {
    assertTrue(shakes(1f, 1.2f, 1.9f, 1.9f, 1.9f, 1.3f, 1f, 1f, 1f).isEmpty())
  }

  @Test fun turningOverIsNot() {
    // A slow roll: under 1.7 g and over 0.3 g all the way.
    assertTrue(shakes(1f, 1.2f, 1.5f, 1.6f, 1.4f, 0.8f, 0.5f, 0.7f, 1f, 1.3f, 1f).isEmpty())
  }

  @Test fun joltsTooFarApartAreNot() {
    val s = Shake()
    assertFalse(s.reading(1.8f, 0))
    assertFalse(s.reading(1f, 60))
    assertFalse(s.reading(1.8f, 1_000))  // 1 s later: a jolt of its own
    assertTrue(s.reading(1f, 1_060) || s.reading(1.8f, 1_500))
  }

  @Test fun oneHardJoltIsEnough() {
    assertEquals(listOf(1), shakes(1f, 2.5f, 1f))
  }

  @Test fun atMostOneShakeASecond() {
    // Shaking on: one shake at the start, the next after a second.
    val g = FloatArray(40) { if (it % 2 == 0) 1.9f else 0.2f }
    val at = shakes(*g)
    assertEquals(1, at.first())
    assertTrue(at.zipWithNext().all { (a, b) -> (b - a) * 60 >= 1000 })
  }
}
