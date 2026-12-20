package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.metadata.authorSortKey

import org.junit.Assert.assertEquals
import org.junit.Test

class SortTest {
  private val names = listOf("Olga Tokarczuk", "Ewelina Ślotała", "Andrzej Sapkowski", "Wisława Szymborska", "Stanisław Lem", "Zofia Łuczak")

  @Test fun bySurname() = assertEquals(
    listOf("Stanisław Lem", "Zofia Łuczak", "Andrzej Sapkowski", "Wisława Szymborska", "Ewelina Ślotała", "Olga Tokarczuk"),
    names.sortedWith(compareBy(alphabetical) { authorSortKey(it) }),
  )

  @Test fun byFirstName() = assertEquals(
    listOf("Andrzej Sapkowski", "Ewelina Ślotała", "Olga Tokarczuk", "Stanisław Lem", "Wisława Szymborska", "Zofia Łuczak"),
    names.sortedWith(alphabetical),
  )

  @Test fun titles() = assertEquals(
    listOf("Straż nocna", "Świat Dysku 2", "Świat Dysku 10", "Zbrojni", "Żółw"),
    listOf("Żółw", "Świat Dysku 10", "Zbrojni", "Straż nocna", "Świat Dysku 2").sortedWith(naturalOrder),
  )

  @Test fun caseAloneDoesntMerge() = assertEquals(2, listOf("terry pratchett", "Terry Pratchett").sortedWith(alphabetical).distinct().size)
}
