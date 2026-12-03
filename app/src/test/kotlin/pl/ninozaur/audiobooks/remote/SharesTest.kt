package pl.ninozaur.audiobooks.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharesTest {
  private val dav = Server("pies-desktop", "http://192.168.1.138:8765/", "", "", altUrl = "http://100.88.1.2:8765/")
  private val nas = Server("nas", "smb://192.168.1.20/", "me", "pw")
  private val book = "http://192.168.1.138:8765/Audiobooks/EN/Jingo/01.mp3"

  init { Shares.servers = { listOf(dav, nas) } }

  @Test fun atHomeTheHomeAddress() {
    Shares.setReachable(mapOf(dav.baseUrl to true, dav.altUrl to true))
    assertEquals(book, Shares.addressFor(book))
  }

  @Test fun awayTheAwayAddress() {
    Shares.setReachable(mapOf(dav.baseUrl to false, dav.altUrl to true))
    assertEquals("http://100.88.1.2:8765/Audiobooks/EN/Jingo/01.mp3", Shares.addressFor(book))
    assertTrue(Shares.isReachable(book))
    // Addresses on the away side still belong to the same share (its login, its proxy entry).
    assertEquals(dav, Shares.serverFor("http://100.88.1.2:8765/Audiobooks/EN/Jingo/01.mp3"))
  }

  @Test fun neitherAnswers() {
    Shares.setReachable(mapOf(dav.baseUrl to false, dav.altUrl to false, nas.baseUrl to false))
    assertEquals(book, Shares.addressFor(book))
    assertFalse(Shares.isReachable(book))
    assertFalse(Shares.isReachable("smb://192.168.1.20/books/a.mp3"))
  }

  @Test fun notCheckedYetCountsAsReachable() {
    Shares.setReachable(emptyMap())
    assertTrue(Shares.isReachable(book))
    assertEquals(book, Shares.addressFor(book))
  }

  @Test fun phoneFilesArentShares() {
    Shares.setReachable(mapOf(dav.baseUrl to false, dav.altUrl to false))
    assertTrue(Shares.isReachable("content://com.android.externalstorage.documents/tree/x"))
  }

  @Test fun oneAddressAnswersTheOtherDoesnt() {
    Shares.setReachable(mapOf(dav.baseUrl to false, dav.altUrl to true))
    assertFalse(Shares.answers(book))
    assertTrue(Shares.answers(Shares.addressFor(book)))
    assertTrue(Shares.answers("content://com.android.externalstorage.documents/tree/x"))
  }

  @Test fun theProxysAddressLeadsBackToTheShares() {
    val smb = "smb://192.168.1.20/books/Straż nocna/01 #1.mp3"
    assertEquals(smb, SmbProxy.original(SmbProxy.url(smb)))
    assertEquals(null, SmbProxy.original(book))
  }
}
