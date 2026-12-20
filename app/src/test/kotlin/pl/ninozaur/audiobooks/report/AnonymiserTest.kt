package pl.ninozaur.audiobooks.report

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnonymiserTest {
  private val secret = ByteArray(32) { it.toByte() }
  private val names = listOf(
    "book" to "Carpe Jugulum", "author" to "Terry Pratchett", "series" to "Discworld",
    "share" to "Audiobooks on Fury", "share" to "192.168.1.138:8765", "share" to "192.168.1.138",
    "book" to "It",
  ) + Anonymiser.pathParts("content://com.android.externalstorage.documents/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FTerry%20Pratchett%2FDiscworld%2023%20-%20Carpe%20Jugulum").map { "path" to it }
  private val a = Anonymiser(secret, names)

  @Test fun namesBecomeTheSameCodesEverywhere() {
    val line = a.text("Loading book 41 \"Carpe Jugulum\" by terry pratchett (Discworld) from http://192.168.1.138:8765/x")
    assertFalse(line, line.contains("Carpe") || line.contains("pratchett") || line.contains("Discworld") || line.contains("192.168"))
    val code = Regex("book-[0-9a-f]{6}").find(line)!!.value
    assertEquals(code, Regex("book-[0-9a-f]{6}").find(a.text("Now: Carpe Jugulum"))!!.value)
    assertTrue(line, line.contains("Loading book 41"))
    // Another install's secret gives other codes.
    assertNotEquals(code, Regex("book-[0-9a-f]{6}").find(Anonymiser(ByteArray(32), names).text("Carpe Jugulum"))!!.value)
  }

  @Test fun onlyWholeWordsAndNotTooShort() {
    assertEquals("Discworlds", a.text("Discworlds"))
    assertEquals("It plays", a.text("It plays"))
    assertEquals("192.168.1.1380", a.text("192.168.1.1380"))
  }

  @Test fun addressesLoseTheirNames() {
    val uri = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FTerry%20Pratchett%2FDiscworld%2023%20-%20Carpe%20Jugulum%2F01.mp3"
    val out = a.text(uri)
    assertFalse(out, out.contains("Pratchett") || out.contains("Jugulum") || out.contains("Audiobooks"))
    assertTrue(out, out.startsWith("content://com.android.externalstorage.documents/tree/primary%3A"))
    assertFalse(a.text("smb://nas/Terry+Pratchett/").contains("Pratchett"))
  }

  @Test fun jsonKeepsItsKeysAndNumbers() {
    val j = a.json(JSONObject().put("title", "Carpe Jugulum").put("positionMs", 5).put("files", JSONArray().put("Discworld"))) as JSONObject
    assertEquals(5, j.getInt("positionMs"))
    assertTrue(j.getString("title").startsWith("book-"))
    assertTrue(j.getJSONArray("files").getString(0).startsWith("series-"))
  }
}

class AnonymiserKeysTest {
  @Test fun theAppsOwnKeysForNamesToo() {
    val a = Anonymiser(ByteArray(32), listOf("author" to "Stanisław Lem", "author" to "A. A. Milne", "series" to "Świat Dysku"))
    val out = a.text("a:stanislaw lem, a:a a milne, s:x/swiat dysku")
    assertFalse(out, out.contains("lem") || out.contains("milne") || out.contains("dysku"))
    assertEquals(a.text("Stanisław Lem"), a.text("stanislaw lem"))
  }
}

class AnonymiserAddressesTest {
  @Test fun namesAsAndroidWritesThemInAddresses() {
    val a = Anonymiser(ByteArray(32), listOf("file" to "13 Rincewind's Adventures in Roundworld", "book" to "Guards! Guards!"))
    val out = a.text("content://x/document/primary%3AB%2F13%20Rincewind's%20Adventures%20in%20Roundworld.mp3 and Guards!%20Guards!")
    assertFalse(out, out.contains("Rincewind") || out.contains("Guards"))
  }

  @Test fun namesAsWebAddressesWriteThem() {
    val a = Anonymiser(ByteArray(32), listOf("book" to "Bogowie, honor, Ankh-Morpork"))
    val out = a.text("http://nas/pl/x%20-%2021%20-%20Bogowie,%20honor,%20Ankh-Morpork.mp3")
    assertFalse(out, out.contains("Bogowie") || out.contains("Morpork"))
  }
}
