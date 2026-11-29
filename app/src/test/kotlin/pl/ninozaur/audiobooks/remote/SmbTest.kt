package pl.ninozaur.audiobooks.remote

import kotlin.random.Random
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmbPathTest {
  @Test fun parseAndBack() {
    val uri = "smb://nas/Audiobooks/%C5%9Awiat%20Dysku/01%20Rozdzia%C5%82.mp3"
    val p = SmbPath.parse(uri)
    assertEquals(SmbPath("nas", 445, "Audiobooks", "Świat Dysku/01 Rozdział.mp3"), p)
    assertEquals(uri, p.toString())
    assertEquals("Świat Dysku\\01 Rozdział.mp3", p.smbPath)
  }

  @Test fun portAndRoot() {
    val p = SmbPath.parse("smb://192.168.1.5:4445/")
    assertEquals(SmbPath("192.168.1.5", 4445, "", ""), p)
    assertEquals("smb://192.168.1.5:4445/", p.toString())
  }

  @Test fun children() {
    val host = SmbPath.parse("smb://pc/")
    val share = host.child("Audiobooks")
    assertEquals("smb://pc/Audiobooks", share.toString())
    assertEquals("smb://pc/Audiobooks/%C5%9Awiat%20Dysku", share.child("Świat Dysku").toString())
  }

  @Test fun whatUsersType() {
    assertEquals("smb://my-pc/Audiobooks/Pratchett", SmbPath.fromInput("\\\\my-pc\\Audiobooks\\Pratchett"))
    assertEquals("smb://my-pc/", SmbPath.fromInput("my-pc"))
    assertEquals("smb://nas/books", SmbPath.fromInput("SMB://nas/books"))
    assertEquals("smb://192.168.1.20/", SmbPath.fromInput(" 192.168.1.20 "))
    assertNull(SmbPath.fromInput("http://pc:8765/"))
    assertNull(SmbPath.fromInput(""))
  }

  @Test fun percentEncoding() {
    for (s in listOf("Straż nocna", "a%b", "100% (Unabridged)", "żółw/ę")) assertEquals(s, pctDecode(pctEncode(s)))
    assertEquals("Stra%C5%BC%20nocna", pctEncode("Straż nocna"))
  }
}

/** The local proxy, over a real socket, serving an in-memory file. */
class SmbProxyTest {
  private val data = Random(7).nextBytes(1_000_000)
  private val server = Server("pc", "smb://pc/", "", "")
  private val http = OkHttpClient()

  init {
    SmbProxy.serverFor = { uri -> server.takeIf { uri.startsWith("smb://pc/") } }
    SmbProxy.open = { _, _ ->
      object : RandomFile {
        override val size = data.size.toLong()
        override fun read(buf: ByteArray, offset: Long, length: Int): Int {
          if (offset >= size) return -1
          val n = minOf(length.toLong(), size - offset, 70_000).toInt() // short reads, like a network
          System.arraycopy(data, offset.toInt(), buf, 0, n)
          return n
        }
        override fun close() {}
      }
    }
  }

  private fun get(url: String, range: String? = null, method: String = "GET") =
    http.newCall(Request.Builder().url(url).method(method, null).apply { range?.let { header("Range", it) } }.build()).execute()

  private val url = streamUrl("smb://pc/Audiobooks/%C5%9Awiat%20Dysku/01.mp3")

  @Test fun wholeFile() = get(url).use { r ->
    assertEquals(200, r.code)
    assertEquals("audio/mpeg", r.header("Content-Type"))
    assertArrayEquals(data, r.body.bytes())
  }

  @Test fun ranges() {
    get(url, "bytes=1000-1999").use { r ->
      assertEquals(206, r.code)
      assertEquals("bytes 1000-1999/1000000", r.header("Content-Range"))
      assertArrayEquals(data.copyOfRange(1000, 2000), r.body.bytes())
    }
    get(url, "bytes=999000-").use { r -> assertArrayEquals(data.copyOfRange(999_000, 1_000_000), r.body.bytes()) }
    get(url, "bytes=-10").use { r -> assertArrayEquals(data.copyOfRange(999_990, 1_000_000), r.body.bytes()) }
    get(url, "bytes=0-0").use { r -> assertEquals("bytes 0-0/1000000", r.header("Content-Range")) }
    get(url, "bytes=2000000-").use { r -> assertEquals(416, r.code) }
  }

  @Test fun head() = get(url, method = "HEAD").use { r ->
    assertEquals(200, r.code)
    assertEquals("1000000", r.header("Content-Length"))
  }

  @Test fun othersCantUseIt() {
    val wrongToken = url.replace(Regex("/[0-9a-f]{32}/"), "/" + "0".repeat(32) + "/")
    get(wrongToken).use { r -> assertEquals(404, r.code) }
    get(streamUrl("smb://other-pc/x/y.mp3")).use { r -> assertEquals(404, r.code) }
  }

  @Test fun onlySmbGoesThroughIt() {
    assertEquals("http://pc:8765/a.mp3", streamUrl("http://pc:8765/a.mp3"))
    assertEquals("file:///x.mp3", streamUrl("file:///x.mp3"))
    assert(url.startsWith("http://127.0.0.1:"))
    assert(isShareUri("smb://pc/a") && isShareUri("http://pc/a") && !isShareUri("content://x"))
  }
}
