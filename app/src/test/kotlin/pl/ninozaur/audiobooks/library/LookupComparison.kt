package pl.ninozaur.audiobooks.library

import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * Not a unit test: asks every service about every book in a library export, to compare what each
 * finds. Runs only with LOOKUP_COMPARE=<books.tsv> (id, title, author, language, series, number)
 * and writes <books.tsv>.out.
 */
class LookupComparison {
  @Test fun compare() = runBlocking {
    val path = System.getenv("LOOKUP_COMPARE")
    Assume.assumeTrue(path != null)
    val out = File("$path" + (System.getenv("LOOKUP_OUT") ?: ".out")).printWriter()
    out.println("id\ttitle\tlang\tseries\tservice\tfoundSeries\tfoundIndex\tcover\tmatch")
    File(path!!).readLines().forEach { line ->
      val (id, title, author, lang, series) = line.split('\t')
      val polish = lang == "pl"
      val only = System.getenv("LOOKUP_SERVICES")?.split(',')
      for (s in listOf(Wikidata, OpenLibrary, Audible, LubimyCzytac, BibliotekaNarodowa, ITunes).filter { only == null || it.name in only }) {
        val info = runCatching { s.find(title, author.ifEmpty { null }, polish) }.onFailure { System.err.println("${s.name}: $it") }.getOrNull()
        out.println(listOf(id, title, lang, series, s.name, info?.series ?: "", info?.seriesIndex ?: "", if (info?.coverUrl != null) "y" else "", info?.label ?: "").joinToString("\t"))
        out.flush()
        Thread.sleep(300)
      }
    }
    out.close()
  }
}
