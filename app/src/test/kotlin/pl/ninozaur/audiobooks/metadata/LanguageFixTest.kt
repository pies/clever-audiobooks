package pl.ninozaur.audiobooks.metadata

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.ninozaur.audiobooks.data.Book

class LanguageFixTest {
  private fun book(title: String, language: String?, lookedUp: Boolean = true) =
    Book(sourceKey = "k:$title", title = title, author = "Terry Pratchett", language = language, lookedUp = lookedUp)

  @Test fun englishTitlesTakenForPolishAreLookedUpAgain() {
    assertEquals(true, maybeWrongPolish(book("Unseen Academicals", "pl")))
    assertEquals(true, maybeWrongPolish(book("The Science of Discworld", "pl")))
    // Polish without Polish letters: looked up again too, and comes back Polish.
    assertEquals(true, maybeWrongPolish(book("Kosiarz", "pl")))
  }

  @Test fun othersStay() {
    assertEquals(false, maybeWrongPolish(book("Straż nocna", "pl")))
    assertEquals(false, maybeWrongPolish(book("Unseen Academicals", "en")))
    assertEquals(false, maybeWrongPolish(book("Unseen Academicals", null)))
    assertEquals(false, maybeWrongPolish(book("Unseen Academicals", "pl", lookedUp = false)))
  }
}
