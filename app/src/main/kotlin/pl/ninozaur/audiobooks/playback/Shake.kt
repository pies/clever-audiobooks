package pl.ninozaur.audiobooks.playback

import kotlin.math.abs

/**
 * Tells a shake from the accelerometer's readings (in g; 1 at rest): two jolts within
 * [WITHIN_MS], or one hard one. A jolt is a reading [JOLT_G] or more away from 1 g (a push one
 * way, or the phone swinging back); each counts once, from when it starts, and a swing from one
 * way straight to the other (fast shaking skips the readings in between) is a new one. Turning over in bed is
 * one slow movement, not two jolts. After a shake, the next one counts a second later at the soonest.
 */
class Shake {
  /** The way the last reading went: 1 a push, -1 a swing back, 0 neither. */
  private var way = 0
  private var lastJolt = Long.MIN_VALUE / 2
  private var lastShake = Long.MIN_VALUE / 2

  /** A reading at [nowMs]; true when it completes a shake. */
  fun reading(g: Float, nowMs: Long): Boolean {
    val dir = if (abs(g - 1f) < JOLT_G) 0 else if (g > 1f) 1 else -1
    val starts = dir != 0 && dir != way
    way = dir
    if (!starts || nowMs - lastShake < 1000) return false
    val shake = g >= HARD_G || nowMs - lastJolt <= WITHIN_MS
    lastJolt = nowMs
    if (shake) { lastShake = nowMs; lastJolt = Long.MIN_VALUE / 2 }
    return shake
  }

  companion object {
    const val JOLT_G = 0.7f
    const val HARD_G = 2.3f
    const val WITHIN_MS = 800L
  }
}
