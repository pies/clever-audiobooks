package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LookupApiTest {
  @Test fun fullAnswer() {
    val a = LookupApi.parse("""{"series":"Discworld","index":21,"language":"en","coverUrl":"https://x/y.jpg","author":"Terry Pratchett","title":"Jingo","source":"Wikidata"}""")
    assertEquals(LookupApi.Answer("Discworld", 21f, "en", "https://x/y.jpg", "Jingo", "Terry Pratchett"), a)
  }

  @Test fun nothingFound() {
    val a = LookupApi.parse("""{"cachedAt":"2026-11-29T16:00:00Z","asked":{"title":"Purpurella"}}""")
    assertNull(a.series)
    assertNull(a.index)
    assertNull(a.language)
    assertNull(a.coverUrl)
  }
}
