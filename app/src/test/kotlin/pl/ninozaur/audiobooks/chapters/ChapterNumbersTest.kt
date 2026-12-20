package pl.ninozaur.audiobooks.chapters

import pl.ninozaur.audiobooks.audio.Whisper

import pl.ninozaur.audiobooks.data.Chapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterNumbersTest {
  private fun t(s: String) = parseAnnouncement(s)?.title

  // What Whisper heard at real chapter starts (ChapterBench, 2026-11-29).
  @Test fun english() {
    assertEquals("Chapter 10", t(" Chapter 10 They knocked so we... Chapter 10 They knocked so we..."))
    assertEquals("Chapter 28", t(" Chapter 28. It's been three days. Chapter 28."))
    assertEquals("Chapter 3", t(" chapter three. All right, I said, look."))
    assertEquals("Chapter 6", t(" Chapter 6. Okay, if I'm going to die."))
    assertEquals("Chapter 28", t("Chapter twenty-eight. It's been three days."))
    assertEquals("Chapter 21. The road", t("Chapter twenty one. The road."))
    assertEquals("Chapter 4", t("Chapter IV"))
  }

  @Test fun polish() {
    assertEquals("Część 1. Rozdział 1", t(" Część pierwsza. Rozdział pierwsze. Bob, wersja jeden zero."))
    assertEquals(1, parseAnnouncement(" Część pierwsza. Rozdział pierwsze. Bob")?.number)
    assertEquals("Rozdział 3. Bob", t(" Rozdział trzeci. Bob. 25 c. 2.133."))
    assertEquals("Rozdział 4. Bob", t(" Rozdział czwarty. Bob. 15 lipca 2013. 33."))
    assertEquals("Rozdział 21", t("Rozdział dwudziesty pierwszy. Następnego dnia rano wstałem wcześnie."))
    assertEquals("Rozdział 19", t("Rozdział dziewiętnasty"))
    assertEquals("Rozdział 9", t("Rozdział dziewiąty"))
    assertEquals("Rozdział 12", t("Rozdział dwunasty"))
  }

  // Pratchett's "Nation", as Whisper heard its chapter starts.
  @Test fun titles() {
    assertEquals("Chapter 3. Kalancho", t("Chapter 3, Kalancho. In the darkness of the wreck"))
    assertEquals("Chapter 4. Bargains, covenants and promises", t("Chapter 4, bargains, covenants and promises"))
    assertEquals("Chapter 6. A Star Is Born", t("Chapter 6, A Star Is Born. Daphne-Flipd Disparingly"))
    assertEquals("Chapter 10. Believing is seeing", t("Chapter 10, believing is seeing. The cave was waiting"))
    assertEquals("Chapter 5. The Milk That Happens", t("Chapter 5. The Milk That Happens"))
    assertEquals("Chapter 9. Rolling the Stone", t("Chapter 9. Rolling the Stone"))
    assertEquals("Chapter 13. Truths", t("Chapter 13. Truths"))
    // Title and story run together: only the number is sure.
    assertEquals("Chapter 1", t("Chapter 1. The plague The snow came down so thickly that"))
  }

  @Test fun numbers() {
    assertEquals(3, parseAnnouncement("Rozdział trzeci")?.number)
    assertEquals("Rozdział", parseAnnouncement("Rozdział trzeci")?.word)
    assertEquals(null, parseAnnouncement("Prologue. The beginning")?.number)
    assertEquals("Prologue", t("Prologue. It was dark"))
  }

  @Test fun notAnnouncements() {
    assertNull(t("Pragnąłbym zadedykować tę książkę mojej żonie"))
    assertNull(t("Chapter and verse, he said, laughing at the idea"))
  }
}
