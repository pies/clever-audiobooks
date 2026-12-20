package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.library.SyncMerge.Day

class SyncMergeTest {
  private val jingo = Book(id = 1, sourceKey = "smb://nas/EN/Jingo", title = "Jingo", author = "Terry Pratchett")
  private val id = SyncMerge.idOf(jingo)

  private fun e(b: Book) = Backup.entryOf(b)

  /** A device's sync: its book stamped against what it wrote last time, merged with the others. */
  private fun sync(here: Book, before: SyncMerge.Stamped?, now: Long, vararg others: SyncMerge.Stamped) =
    SyncMerge.mergeAll(listOf(SyncMerge.stamp(id, e(here), before, now)), others.map { listOf(it) }).single()

  @Test fun theSameBookOnEveryDevice() {
    // Another device, another address, the author written another way.
    assertEquals(id, SyncMerge.idOf("Jingo", "Pratchett, Terry"))
    assertEquals(id, SyncMerge.idOf(jingo.copy(sourceKey = "content://tree/Jingo")))
  }

  @Test fun theDevicePlayedLastWinsEvenIfItSyncsLater() {
    val phone = SyncMerge.stamp(id, e(jingo.copy(trackIndex = 3, positionMs = 50_000, lastPlayedAt = 2_000)), null, 9_000)
    // The tablet played earlier, but syncs after the phone.
    val tablet = sync(jingo.copy(trackIndex = 1, positionMs = 10_000, lastPlayedAt = 1_000), null, 10_000, phone)
    assertEquals(3, tablet.entry.trackIndex)
    assertEquals(50_000L, tablet.entry.positionMs)
  }

  @Test fun aNewDeviceTakesEverything() {
    val phone = SyncMerge.stamp(id, e(jingo.copy(trackIndex = 3, lastPlayedAt = 2_000, starred = true, series = "Discworld", seriesIndex = 21f)), null, 9_000)
    val fresh = sync(jingo, null, 10_000, phone).entry
    assertEquals(3, fresh.trackIndex)
    assertTrue(fresh.starred)
    assertEquals(21f, fresh.seriesIndex)
  }

  @Test fun unstarringCarriesOver() {
    // Both starred, and synced.
    val starred = SyncMerge.stamp(id, e(jingo.copy(starred = true)), null, 1_000)
    val tabletBefore = sync(jingo.copy(starred = true), null, 1_000, starred)
    // The phone takes the star off later.
    val phone = SyncMerge.stamp(id, e(jingo.copy(starred = false)), starred, 5_000)
    // The tablet, unchanged, syncs: the star goes.
    assertFalse(sync(jingo.copy(starred = true), tabletBefore, 6_000, phone).entry.starred)
  }

  @Test fun whereYouAreGoesBackWhenStartedAgain() {
    val played = SyncMerge.stamp(id, e(jingo.copy(trackIndex = 9, positionMs = 1, lastPlayedAt = 2_000)), null, 3_000)
    // Started again on the phone (place and last played cleared), at 5 000.
    val reset = SyncMerge.stamp(id, e(jingo.copy(trackIndex = 0, positionMs = 0, lastPlayedAt = 0)), played, 5_000)
    assertEquals(5_000L, reset.stamps["place"])
    assertEquals(0, sync(jingo.copy(trackIndex = 9, positionMs = 1, lastPlayedAt = 2_000), played, 6_000, reset).entry.trackIndex)
  }

  @Test fun equalStampsGoToWhatIsSetTheSameEverywhere() {
    val a = SyncMerge.stamp(id, e(jingo.copy(starred = true)), null, 1)
    val b = SyncMerge.stamp(id, e(jingo.copy(starred = false, series = "Discworld", seriesIndex = 21f)), null, 1)
    val one = SyncMerge.merge(listOf(a, b)).entry
    val other = SyncMerge.merge(listOf(b, a)).entry
    assertTrue(one.starred)
    assertEquals("Discworld", one.series)
    assertEquals(one.copy(key = ""), other.copy(key = ""))
  }

  @Test fun booksOnlyAnotherDeviceHasAreKept() {
    val mort = Book(id = 2, sourceKey = "x", title = "Mort", author = "Terry Pratchett")
    val theirs = SyncMerge.stamp(SyncMerge.idOf(mort), e(mort), null, 1)
    val all = SyncMerge.mergeAll(listOf(SyncMerge.stamp(id, e(jingo), null, 1)), listOf(listOf(theirs)))
    assertEquals(setOf(id, SyncMerge.idOf(mort)), all.map { it.id }.toSet())
  }

  @Test fun listeningAddsUp() {
    val today = Day(100, id)
    // This device counted 30 min, 20 of them given by the tablet last time.
    val own = SyncMerge.own(mapOf(today to 30 * 60_000L), mapOf(today to 20 * 60_000L))
    assertEquals(10 * 60_000L, own[today])
    // The tablet now has 25 min, the laptop 5: they add up.
    assertEquals(30 * 60_000L, SyncMerge.addUp(listOf(mapOf(today to 25 * 60_000L), mapOf(today to 5 * 60_000L)))[today])
    // Nothing of its own: nothing to write.
    assertNull(SyncMerge.own(mapOf(today to 1_000L), mapOf(today to 1_000L))[today])
  }

  @Test fun fileRoundTrip() {
    val s = SyncMerge.stamp(id, e(jingo.copy(trackIndex = 2, lastPlayedAt = 7, starred = true)), null, 7)
    val f = SyncMerge.DeviceFile("dev", "Pixel", 8, listOf(s), mapOf(Day(1, id) to 60_000L))
    val back = SyncMerge.fileFrom(SyncMerge.toJson(f))!!
    assertEquals(f, back)
    // Not a sync file, or one from a newer app: left alone.
    assertNull(SyncMerge.fileFrom("{}"))
    assertNull(SyncMerge.fileFrom(SyncMerge.toJson(f).replace("\"sync\":1", "\"sync\":99")))
  }
}
