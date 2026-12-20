package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.metadata.authorKey
import pl.ninozaur.audiobooks.metadata.groupAuthors
import pl.ninozaur.audiobooks.metadata.isPolish
import pl.ninozaur.audiobooks.metadata.shelves

import org.junit.Assert.assertTrue
import org.junit.Test
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress

/** How the library's grouping and search cope with a very large library (5000 books). */
class LargeLibraryTest {
  private val books = (1..5000).map { i ->
    val author = "Author${i % 700} Surname${(i * 7) % 650}"
    BookProgress(
      Book(id = i.toLong(), sourceKey = "k$i", title = "Book title number $i", author = author,
        series = if (i % 3 == 0) "Series ${i % 400}" else null, seriesIndex = if (i % 3 == 0) (i % 12).toFloat() else null),
      playedMs = 0,
    )
  }

  private fun ms(block: () -> Unit): Long {
    repeat(15) { block() } // warm up
    val t = System.nanoTime(); repeat(5) { block() }; return (System.nanoTime() - t) / 5_000_000
  }

  @Test fun groupingAndSearchStayQuick() {
    val shelves = ms { shelves(books, bySurname = true) }
    val search = ms { books.filter { normalizeTitle("${it.book.title} ${it.book.author.orEmpty()} ${it.book.series.orEmpty()}").contains("surname12") } }
    val group = ms { groupAuthors(books.map { it.book.author }) }
    val keys = ms { books.forEach { authorKey(it.book.author!!) } }
    val polish = ms { books.forEach { isPolish(it.book) } }
    val norm = ms { books.forEach { normalizeTitle(it.book.series ?: "") } }
    val natural = ms { books.sortedNaturally { it.book.title } }
    println("5000 books: shelves ${shelves} ms, one search ${search} ms; groupAuthors $group, authorKey×5000 $keys, isPolish $polish, normalize $norm, natural sort $natural")
    assertTrue("shelves took $shelves ms", shelves < 300)
    assertTrue("search took $search ms", search < 100)
  }
}
