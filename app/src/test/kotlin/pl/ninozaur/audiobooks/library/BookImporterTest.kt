package pl.ninozaur.audiobooks.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.audio.findPauseRuns
import pl.ninozaur.audiobooks.chapters.Bytes
import pl.ninozaur.audiobooks.chapters.ChapterReader
import pl.ninozaur.audiobooks.chapters.FileChapter
import pl.ninozaur.audiobooks.chapters.bookChapters
import pl.ninozaur.audiobooks.chapters.parseAnnouncement
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.BookProgress
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.metadata.MissingNext
import pl.ninozaur.audiobooks.metadata.SeriesTitle
import pl.ninozaur.audiobooks.metadata.authorKey
import pl.ninozaur.audiobooks.metadata.authorNameKey
import pl.ninozaur.audiobooks.metadata.authorSortKey
import pl.ninozaur.audiobooks.metadata.canonicalAuthor
import pl.ninozaur.audiobooks.metadata.canonicalTitle
import pl.ninozaur.audiobooks.metadata.cleanAuthor
import pl.ninozaur.audiobooks.metadata.firstAuthor
import pl.ninozaur.audiobooks.metadata.groupAuthors
import pl.ninozaur.audiobooks.metadata.id3Language
import pl.ninozaur.audiobooks.metadata.isPolish
import pl.ninozaur.audiobooks.metadata.missingNext
import pl.ninozaur.audiobooks.metadata.normalizeLanguage
import pl.ninozaur.audiobooks.metadata.parseSeries
import pl.ninozaur.audiobooks.metadata.sameAuthor
import pl.ninozaur.audiobooks.metadata.searchBooks
import pl.ninozaur.audiobooks.metadata.seriesGaps
import pl.ninozaur.audiobooks.metadata.shelves
import pl.ninozaur.audiobooks.metadata.surnameFirst
import pl.ninozaur.audiobooks.metadata.titleAndAuthor
import pl.ninozaur.audiobooks.metadata.titleNameKey
import pl.ninozaur.audiobooks.playback.Sound
import pl.ninozaur.audiobooks.playback.SoundOption
import pl.ninozaur.audiobooks.playback.inNight
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class BookImporterTest {
  @Test fun naturalOrderSortsNumbersByValue() {
    val names = listOf("10-Kolor.mp3", "2-Kolor.mp3", "01-Kolor.mp3", "CD2/1.mp3", "CD1/12.mp3", "CD1/3.mp3")
    assertEquals(
      listOf("01-Kolor.mp3", "2-Kolor.mp3", "10-Kolor.mp3", "CD1/3.mp3", "CD1/12.mp3", "CD2/1.mp3"),
      names.sortedWith(naturalOrder),
    )
  }

  private fun zip(entries: List<String>, cs: Charset): File {
    val f = Files.createTempFile("t", ".zip").toFile()
    ZipOutputStream(f.outputStream(), cs).use { z ->
      entries.forEach { z.putNextEntry(ZipEntry(it)); z.write(it.toByteArray()); z.closeEntry() }
    }
    return f
  }

  private fun names(zip: File) = mutableListOf<String>().apply { Downloads.unzipEntries(zip) { path, _ -> add(path) } }.sorted()

  @Test fun unzipDropsWrapperFolderAndJunk() =
    assertEquals(listOf("01.mp3", "02.mp3"), names(zip(listOf("Book/01.mp3", "Book/02.mp3", "__MACOSX/Book/._01.mp3", "Book/._02.mp3"), Charsets.UTF_8)))

  // Without the UTF-8 flag, as zips made on Polish Windows store them.
  @Test fun unzipReadsCp852Names() =
    assertEquals(listOf("Pożyczalscy 01.mp3", "Żółw 02.mp3"), names(zip(listOf("Pożyczalscy 01.mp3", "Żółw 02.mp3"), Charset.forName("CP852"))))

  @Test fun realZip() {
    val z = File(System.getProperty("user.home"), "Downloads/Kolor_magii.zip")
    if (!z.exists()) return
    val names = ZipFile(z).use { f -> f.entries().toList().map { it.name } }.sortedWith(naturalOrder)
    println(names.take(3) + "…" + names.takeLast(2))
  }
}

class PickAuthorTest {
  @Test fun narratorInAlbumArtist() =
    assertEquals("Terry Pratchett & Stephen Baxter", pickAuthor("Terry Pratchett & Stephen Baxter", "Michael Fenton-Stevens", null))

  @Test fun narratorInComposer() = assertEquals("Terry Pratchett", pickAuthor("Terry Pratchett", null, "Read by Stephen Briggs"))

  @Test fun onlyAlbumArtist() = assertEquals("Terry Pratchett", pickAuthor(null, "Terry Pratchett", null))

  @Test fun artistIsNarrator() = assertEquals("Iain M. Banks", pickAuthor("Peter Kenny", "Iain M. Banks", "Peter Kenny"))
}

class AuthorsTest {
  @Test fun firstOfSeveral() {
    assertEquals("Terry Pratchett", firstAuthor("Terry Pratchett & Stephen Baxter"))
    assertEquals("Terry Pratchett", firstAuthor("Terry Pratchett, Stephen Baxter"))
    assertEquals("Terry Pratchett", firstAuthor("Terry Pratchett i Stephen Baxter"))
    assertEquals("Terry Pratchett", firstAuthor("Terry Pratchett; Stephen Baxter"))
  }

  @Test fun lastCommaFirst() {
    assertEquals("Brian Cox", firstAuthor("Cox, Brian"))
    assertEquals("Iain M. Banks", firstAuthor("Iain M. Banks"))
  }

  @Test fun sortsBySurname() =
    assertEquals(listOf("Iain M. Banks", "Brian Cox", "Terry Pratchett"), listOf("Terry Pratchett", "Brian Cox", "Iain M. Banks").sortedBy(::authorSortKey))
}

class CopiesTest {
  private fun book(title: String, author: String?, ms: Long, key: String = title) =
    Book(sourceKey = key, title = title, author = author, durationMs = ms)

  @Test fun phoneAndLibationCopiesMatch() {
    val phone = book("(Long Earth 01) The Long Earth", "Terry Pratchett & Stephen Baxter", 41_300_000, "content://a")
    val share = book("The Long Earth (Unabridged)", "Terry Pratchett, Stephen Baxter", 41_250_000, "http://b")
    assertEquals(true, sameBook(phone, share))
  }

  @Test fun abridgedStaysApart() =
    assertEquals(false, sameBook(book("Nation", "Terry Pratchett", 40_000_000), book("Nation", "Terry Pratchett", 20_000_000)))

  // Co-authors in either order: one book ("The Long Utopia" on the phone and on a share).
  @Test fun coAuthorsInEitherOrderMatch() {
    assertEquals(true, sameBook(book("The Long Utopia", "Stephen Baxter, Terry Pratchett", 43_454_628), book("The Long Utopia", "Terry Pratchett, Stephen Baxter", 43_454_628)))
    assertEquals(false, sameBook(book("Nation", "Terry Pratchett", 40_000_000), book("Nation", "Stephen Baxter", 40_000_000)))
  }

  // The computer's new copy taking over from the phone's: "Równoumagicznienie" kept Świat Dysku #3.
  @Test fun copyTakingOverKeepsSeriesAndLanguage() {
    val phone = book("Równoumagicznienie", "Terry Pratchett", 40_000_000).copy(series = "Świat Dysku", seriesIndex = 3f, language = "pl")
    val share = book("Równoumagicznienie", "Terry Pratchett", 40_000_000).copy(seriesIndex = 3f)
    val shown = share.withDetailsOf(phone)
    assertEquals("Świat Dysku", shown.series)
    assertEquals(3f, shown.seriesIndex)
    assertEquals("pl", shown.language)
    // What it has stays.
    val own = share.copy(series = "Discworld", seriesIndex = 4f, language = "en").withDetailsOf(phone)
    assertEquals(Triple("Discworld", 4f, "en"), Triple(own.series, own.seriesIndex, own.language))
  }

  @Test fun polishTitlesNormalize() = assertEquals("straz straz", normalizeTitle("Straż! Straż!"))

  @Test fun positionMapsAcrossSplits() {
    val t = { i: Int, ms: Long -> Track(1, i, "u$i", "t", ms) }
    val parts = listOf(t(0, 1000), t(1, 1000), t(2, 1000))
    assertEquals(2 to 500L, positionAt(parts, 2500))
    assertEquals(0 to 2500L, positionAt(listOf(t(0, 3000)), 2500))
  }
}

class GroupAuthorsTest {
  @Test fun coWrittenGoesToTheBusierAuthor() = assertEquals(
    listOf("Terry Pratchett", "Terry Pratchett", "Terry Pratchett"),
    groupAuthors(listOf("Terry Pratchett", "Stephen Baxter & Terry Pratchett", "Terry Pratchett, Ian Stewart, Jack Cohen")),
  )
}

class NamingTest {
  @Test fun yearIsNotAnAuthor() = assertEquals("The Carpet People" to null, titleAndAuthor(null, "1992 - The Carpet People"))
  @Test fun authorFromName() = assertEquals("Kosiarz" to "Terry Pratchett", titleAndAuthor(null, "Terry Pratchett - Kosiarz"))
  @Test fun readByDropped() = assertEquals("Consider Phlebas", titleAndAuthor("Consider Phlebas Read by Peter Kenny", "x").first)
  @Test fun spellingsMerged() = assertEquals("Iain M Banks", cleanAuthor("Iain M Banks/Iain M. Banks"))
  @Test fun groupsSpellings() = assertEquals(
    listOf("Iain M Banks", "Iain M Banks", "Iain M Banks"),
    groupAuthors(listOf("Iain M Banks", "Iain M. Banks", "Iain M Banks")),
  )
}

class UnabridgedTest {
  @Test fun dropped() = assertEquals("Surface Detail", titleAndAuthor("Surface Detail (Unabridged)", "x").first)
}

class HonorificTest {
  @Test fun professorIsTheSamePerson() =
    assertEquals(listOf("Brian Cox", "Brian Cox"), groupAuthors(listOf("Professor Brian Cox", "Cox, Brian")))
}

class DiscTest {
  @Test fun discDropped() {
    assertEquals("I'm a Stranger Here Myself", titleAndAuthor("I'm a Stranger Here Myself - Disc 1 of 5", "x").first)
    assertEquals("Journeys in English", titleAndAuthor("Journeys in English Disk 1", "x").first)
    assertEquals("Shakespeare - The World as Stage", titleAndAuthor("Shakespeare - The World as Stage -- Disc 1 of 5", "x").first)
    assertEquals("Catch-22", titleAndAuthor("Catch-22", "x").first)
  }
}

class TrailingTagsTest {
  @Test fun yearAndStoreIdDropped() {
    assertEquals("The Quantum Universe", titleAndAuthor("The Quantum Universe (2021) [Amazon B0924YMXZ3]", "x").first)
    assertEquals("Discworld 06 - Wyrd Sisters", titleAndAuthor("Discworld 06 -  Wyrd Sisters", "x").first)
  }
}

class SeriesTest {
  @Test fun dash() = assertEquals(SeriesTitle("Discworld", 8f, "Guards! Guards!"), parseSeries("Discworld 08 - Guards! Guards!"))
  @Test fun seriesNameWithANumber() {
    assertEquals(SeriesTitle("Magic 2.0", 1f, "Off to Be the Wizard"), parseSeries("Magic 2.0 1 - Off to Be the Wizard"))
    assertEquals(SeriesTitle("Discworld", 8f, "Guards! Guards!"), parseSeries("Discworld 08. Guards! Guards!"))
    assertEquals(SeriesTitle("Discworld", 2.5f, "Interlude"), parseSeries("Discworld 2.5 - Interlude"))
  }
  @Test fun parens() = assertEquals(SeriesTitle("Long Earth", 1f, "The Long Earth"), parseSeries("(Long Earth 01) The Long Earth"))
  @Test fun numberOnly() = assertEquals(SeriesTitle(null, 8f, "Straż! Straż!"), parseSeries("08 - Straż! Straż!"))
  @Test fun plainTitles() {
    assertEquals(SeriesTitle(null, null, "Catch-22"), parseSeries("Catch-22"))
    assertEquals(SeriesTitle(null, null, "Shakespeare - The World as Stage"), parseSeries("Shakespeare - The World as Stage"))
    assertEquals(SeriesTitle(null, null, "The Science of Discworld II The Globe"), parseSeries("The Science of Discworld II The Globe"))
  }
}

class ShelvesTest {
  private var id = 0L
  private fun bp(title: String, author: String, series: String? = null, n: Float? = null) =
    BookProgress(
      Book(id = ++id, sourceKey = "k$id", title = title, author = author, series = series, seriesIndex = n), 0,
    )

  @Test fun translationsApart() {
    val s = shelves(listOf(
      bp("We Are Legion (We Are Bob)", "Dennis E. Taylor", "Bobiverse", 1f),
      bp("For We Are Many", "Dennis E. Taylor", "Bobiverse", 2f),
      bp("Nasze imię Legion", "Dennis E. Taylor", "Bobiverse", 1f),
      bp("Gdyż jest nas wielu", "Dennis E. Taylor", "Bobiverse", 2f),
    ))
    assertEquals(listOf("Bobiverse", "Bobiverse (PL)"), s.single().series.map { it.first })
  }

  @Test fun seriesInOrderThenOthers() {
    val s = shelves(listOf(
      bp("Mort", "Terry Pratchett", "Discworld", 4f),
      bp("Nation", "Terry Pratchett"),
      bp("Guards! Guards!", "Terry Pratchett", "Discworld", 8f),
      bp("The Long Earth", "Terry Pratchett & Stephen Baxter", "Long Earth", 1f),
    )).single()
    assertEquals("Terry Pratchett", s.author)
    assertEquals(listOf("Discworld", "Long Earth"), s.series.map { it.first })
    assertEquals(listOf("Mort", "Guards! Guards!"), s.series[0].second.map { it.book.title })
    // A series is a group from its first book on.
    assertEquals(listOf("The Long Earth"), s.series[1].second.map { it.book.title })
    assertEquals(listOf("Nation"), s.others.map { it.book.title })
  }
}

class MiddleInitialTest {
  @Test fun sameAuthor() {
    assertEquals(authorKey("Janusz Zajdel"), authorKey("Janusz A. Zajdel"))
    assertEquals(listOf("Janusz Zajdel", "Janusz Zajdel"), groupAuthors(listOf("Janusz Zajdel", "Janusz A. Zajdel")).let { l -> l.map { it!!.replace("A. ", "") } })
  }
}

class AbbrevSeriesTest {
  @Test fun abbreviated() = assertEquals(SeriesTitle(null, 38f, "I Shall Wear Midnight"), parseSeries("DW38-I Shall Wear Midnight"))
  @Test fun yearIsNotSeries() = assertEquals(SeriesTitle(null, null, "2012- A Blink of the Screen"), parseSeries("2012- A Blink of the Screen"))
}

class ShelfTest {
  @Test fun separateBooks() {
    assertTrue(isShelf(listOf("A A Milne - Chatka Puchatka.mp3", "Astrid Lindgren - Pippi Pończoszanka.mp3", "Hanna Bakuła - Wnuczkożonka.mp3")))
    assertTrue(isShelf(listOf("James S. A. Corey - The Expanse, Book 1 - Leviathan Wakes.m4b", "James S. A. Corey - The Expanse, Book 2 - Calibans War.m4b")))
    assertTrue(isShelf(listOf("Robin Sloan - Moonbound.mp3", "Simon Baron-Cohen - The Pattern Seekers.mp3")))
    // Same author, different books.
    assertTrue(isShelf(listOf("Astrid Lindgren - Pippi na poludniowym Pacyfiku.mp3", "Christian Dreller - Czy slonie.mp3", "Christian Dreller - Skad sie biora dziury.mp3")))
  }

  @Test fun chapters() {
    assertFalse(isShelf(listOf("01 - Intro.mp3", "02 - The Road.mp3")))
    assertFalse(isShelf(listOf("Chatka Puchatka 1.mp3", "Chatka Puchatka 2.mp3")))
    assertFalse(isShelf(listOf("Book - Chapter One.mp3", "Book - Chapter Two.mp3")))
    assertFalse(isShelf(listOf("Raft [147323221X].m4b", "Raft [147323221X].mp3")))
    assertFalse(isShelf(listOf("Book.mp3")))
  }

  @Test fun seriesFromFileName() {
    assertEquals(40f, parseSeries(titleAndAuthor(null, "Terry Pratchett - 40 - Para w ruch").first).index)
    val bob = parseSeries(titleAndAuthor(null, "Dennis E Taylor - Bobiverse 1 - We Are Legion (We Are Bob) [B01L0831K6]").first)
    assertEquals("Bobiverse", bob.series)
    assertEquals(1f, bob.index)
  }
}

class PolishNarratorTest {
  @Test fun authorWithoutReader() {
    assertEquals("Astrid Lindgren", cleanAuthor("Astrid Lindgren czyta Edyta Jungowska"))
    assertEquals("Astrid Lindgren", cleanAuthor("Astrid Lindgren, czytają Edyta Jungowska i Jan Kowalski"))
    assertEquals("Stanisław Lem", cleanAuthor("Stanisław Lem (lektor: Jan Kowalski)"))
    assertEquals("Terry Pratchett, Stephen Baxter", cleanAuthor("Terry Pratchett, Stephen Baxter"))
  }

  @Test fun capitals() {
    assertEquals("Pippi pończoszanka", titleAndAuthor("PIPPI POŃCZOSZANKA", "x").first)
    assertEquals("Raft", titleAndAuthor("Raft", "x").first)
  }

  @Test fun audibleSeriesSuffix() {
    val b = parseSeries("Babylon's Ashes: The Expanse, Book 6")
    assertEquals("The Expanse", b.series); assertEquals(6f, b.index); assertEquals("Babylon's Ashes", b.title)
    val e = parseSeries(titleAndAuthor(null, "James S. A. Corey - The Expanse, Book 1 - Leviathan Wakes").first)
    assertEquals("The Expanse", e.series); assertEquals(1f, e.index); assertEquals("Leviathan Wakes", e.title)
    assertEquals("Bobiverse", parseSeries("Not Till We Are Lost: Bobiverse, Book 5").series)
  }
}

class NameCacheTest {
  @Test fun fuzzyAuthors() {
    assertTrue(sameAuthor("Staniwslaw Lem", "Stanisław Lem"))
    assertTrue(sameAuthor("Iain M Banks", "Iain M. Banks"))
    assertTrue(sameAuthor("James S.A. Corey", "James S. A. Corey"))
    assertFalse(sameAuthor("Stephen Baxter", "Stephen King"))
    assertFalse(sameAuthor("Jan Lem", "Jan Lim"))
  }

  @Test fun respell() {
    val names = mapOf(
      authorNameKey("Staniwslaw Lem") to "Stanisław Lem",
      authorNameKey("Iain M. Banks") to "Iain M. Banks",
      titleNameKey("Stanisław Lem", "Bajki Robotow") to "Bajki robotów",
    )
    assertEquals("Stanisław Lem", canonicalAuthor("Staniwslaw Lem", names))
    assertEquals("Iain M. Banks", canonicalAuthor("Iain M Banks", names))
    assertEquals("Terry Pratchett, Stephen Baxter", canonicalAuthor("Terry Pratchett, Stephen Baxter", names))
    assertEquals("Bajki robotów", canonicalTitle("Stanisław Lem", "Bajki Robotow", names))
    assertEquals("Solaris", canonicalTitle("Stanisław Lem", "Solaris", names))
  }
}

class SurnameTest {
  @Test fun surnameFirst() {
    assertEquals("Pratchett, Terry", surnameFirst("Terry Pratchett"))
    assertEquals("Le Guin, Ursula K.", surnameFirst("Ursula K. Le Guin"))
    assertEquals("Corey, James S. A.", surnameFirst("James S. A. Corey"))
    assertEquals("Homer", surnameFirst("Homer"))
  }

  @Test fun capitalsOnly() {
    val names = mapOf(
      titleNameKey("Terry Pratchett", "Thief of Time") to "Thief Of Time",
      titleNameKey("Terry Pratchett", "Men At Arms") to "Men at Arms",
    )
    assertEquals("Thief of Time", canonicalTitle("Terry Pratchett", "Thief of Time", names))
    assertEquals("Men at Arms", canonicalTitle("Terry Pratchett", "Men At Arms", names))
  }
}

class TechTagsTest {
  @Test fun ripperTags() {
    val name = "2008 - The Folklore of Discworld (Stevens) 32k 12.58.21 {179mb}"
    val (title, author) = titleAndAuthor(null, name)
    assertEquals(null, author)
    val s = parseSeries(title)
    assertEquals(null, s.series)
    assertEquals(null, s.index)
  }
}

class LanguageTest {
  private fun frame(id: String, payload: ByteArray) =
    id.toByteArray() + byteArrayOf(0, 0, (payload.size shr 8).toByte(), payload.size.toByte(), 0, 0) + payload

  private fun tag(vararg frames: ByteArray): ByteArray {
    val body = frames.fold(ByteArray(0)) { a, b -> a + b } + ByteArray(16)
    val n = body.size
    return "ID3".toByteArray() + byteArrayOf(3, 0, 0, (n shr 21 and 0x7f).toByte(), (n shr 14 and 0x7f).toByte(), (n shr 7 and 0x7f).toByte(), (n and 0x7f).toByte()) + body
  }

  @Test fun tlan() {
    val t = tag(frame("TIT2", byteArrayOf(0) + "Kolor magii".toByteArray()), frame("TLAN", byteArrayOf(0) + "pol".toByteArray()))
    assertEquals("pl", id3Language(t.inputStream()))
  }

  @Test fun txxxAfterPicture() {
    val t = tag(
      frame("APIC", ByteArray(5000)),
      frame("TXXX", byteArrayOf(3) + "LANGUAGE".toByteArray() + byteArrayOf(0) + "English".toByteArray()),
    )
    assertEquals("en", id3Language(t.inputStream()))
  }

  @Test fun none() {
    assertEquals(null, id3Language(tag(frame("TIT2", byteArrayOf(0) + "Solaris".toByteArray())).inputStream()))
    assertEquals(null, id3Language(ByteArray(100).inputStream()))
  }

  @Test fun names() {
    assertEquals("en", normalizeLanguage("eng"))
    assertEquals("en", normalizeLanguage("en-GB"))
    assertEquals("pl", normalizeLanguage("Polski"))
    assertEquals(null, normalizeLanguage("und"))
  }

  @Test fun notFromFolders() {
    val b = Book(sourceKey = "http://x/Audiobooks/PL/Kolor%20magii.mp3", title = "Kolor magii")
    assertFalse(isPolish(b))
    assertTrue(isPolish(b.copy(language = "pl")))
    assertTrue(isPolish(b.copy(title = "Straż nocna")))
  }
}

class ChapterReaderTest {
  private class FileBytes(f: File) : Bytes {
    private val raf = RandomAccessFile(f, "r")
    override val size = raf.length()
    override fun read(offset: Long, length: Int): ByteArray {
      raf.seek(offset)
      val n = length.coerceAtMost((size - offset).toInt())
      return ByteArray(n).also { raf.readFully(it) }
    }
    override fun close() = raf.close()
  }

  private fun libation(ext: String) = File(System.getProperty("user.home"), "Music/Libation/Books")
    .listFiles()?.sortedBy { it.name }?.flatMap { it.listFiles()?.toList().orEmpty() }?.firstOrNull { it.extension == ext }

  @Test fun mp3Chap() {
    val f = libation("mp3")
    org.junit.Assume.assumeTrue(f != null)
    val ch = FileBytes(f!!).use { ChapterReader.read(it, "mp3") }
    assertEquals(27, ch.size)
    assertEquals("Opening Credits", ch[0].title)
    assertEquals(10908L, ch[1].startMs)
  }

  @Test fun m4bChapterTrack() {
    val f = libation("m4b")
    org.junit.Assume.assumeTrue(f != null)
    val ch = FileBytes(f!!).use { ChapterReader.read(it, "m4b") }
    assertTrue("found ${ch.size}", ch.size > 5)
    assertEquals(0L, ch[0].startMs)
    println("m4b: ${ch.size} chapters, first ${ch.take(3)}")
  }

  @Test fun cue() {
    val c = ChapterReader.cueSheet("FILE \"x.mp3\" MP3\nTRACK 1 AUDIO\n  TITLE \"Opening Credits\"\n  INDEX 01 0:00:00\nTRACK 2 AUDIO\n  TITLE \"1\"\n  INDEX 01 0:10:68")
    assertEquals(listOf(FileChapter(0, "Opening Credits"), FileChapter(10906, "1")), c)
  }

  @Test fun onlySplitsCount() {
    assertEquals(emptyList<Triple<Int, Long, String>>(), bookChapters(listOf(listOf(FileChapter(0, "a")), listOf(FileChapter(0, "b")))))
    assertEquals(3, bookChapters(listOf(listOf(FileChapter(0, "a"), FileChapter(5000, "b")), emptyList())).size)
  }
}

class SmartFeaturesTest {
  @Test fun rewind() {
    assertEquals(0L, pl.ninozaur.libs.sound.smartRewindMs(10_000))
    assertEquals(3_000L, pl.ninozaur.libs.sound.smartRewindMs(2 * 60_000))
    assertEquals(15_000L, pl.ninozaur.libs.sound.smartRewindMs(8 * 60 * 60_000L))
    assertEquals(60_000L, pl.ninozaur.libs.sound.smartRewindMs(30L * 24 * 60 * 60_000))
  }

  @Test fun night() {
    assertTrue(inNight(23 * 60, 22 * 60, 6 * 60))
    assertTrue(inNight(2 * 60, 22 * 60, 6 * 60))
    assertFalse(inNight(12 * 60, 22 * 60, 6 * 60))
    assertTrue(inNight(13 * 60, 12 * 60, 14 * 60))
  }

  @Test fun pausesFound() {
    // 2 s of speech, 1.5 s quiet, 2 s speech, 0.5 s quiet, 1 s speech (50 ms steps).
    val loud = List(40) { 0.1f }; val quiet = List(30) { 0.00001f }; val short = List(10) { 0.00001f }
    val levels = loud + quiet + loud + short + List(20) { 0.1f }
    assertEquals(listOf(70 * 50L), findPauseRuns(levels, 50, 1_200).map { it.endMs })
  }

  @Test fun notAnAnnouncement() = assertEquals(null, parseAnnouncement("He opened the book and read the first chapter."))

  private var id = 0L
  private fun b(title: String, series: String?, n: Float?, finished: Boolean = false) =
    Book(id = ++id, sourceKey = "k$id", title = title, author = "Terry Pratchett", series = series, seriesIndex = n, finished = finished)

  @Test fun missing() {
    val books = listOf(b("Mort", "Discworld", 4f, true), b("Sourcery", "Discworld", 5f, true), b("Nation", null, null))
    val m = missingNext(books).single()
    assertEquals(6, m.index); assertEquals("Discworld", m.series)
    // The next one is there and not finished yet: nothing is missing.
    assertEquals(emptyList<MissingNext>(), missingNext(books + b("Wyrd Sisters", "Discworld", 6f)))
  }

  @Test fun gaps() = assertEquals(listOf(2, 3, 5), seriesGaps(listOf(1f, 4f, 6f, 6.5f)))

  @Test fun search() {
    val books = listOf(b("The Long Earth", "Long Earth", 1f), b("The Long War", "Long Earth", 2f), b("Mort", "Discworld", 4f))
    assertEquals("The Long Earth", searchBooks(books, "the long earth").first().title)
    assertEquals("Mort", searchBooks(books, "mort").single().title)
    assertEquals(2, searchBooks(books, "long").size)
  }
}

typealias S = Sound
typealias O = SoundOption

class SoundTest {
  @Test fun bookOverDefaults() {
    val defaults = S(mapOf(O.SPEECH to 2, O.LOUDER to 0, O.EVEN to 0, O.SKIP to 1))
    val own = S.fromJson("""{"louder":3,"skip":0}""")!!
    val merged = S(defaults.levels + own.levels)
    assertEquals(2, merged[O.SPEECH]); assertEquals(3, merged[O.LOUDER]); assertEquals(0, merged[O.SKIP])
  }

  @Test fun jsonRoundTrip() {
    val s = S(mapOf(O.SPEECH to 1, O.EVEN to 3))
    assertEquals(s, S.fromJson(s.toJson()))
    assertEquals(null, S.fromJson("not json"))
  }

  @Test fun labelsAndSummary() {
    assertEquals(R.string.db_9, O.LOUDER.label(3)); assertEquals(R.string.level_off, O.EVEN.label(0))
    assertEquals(R.string.level_strong, O.SPEECH.label(7))
    assertEquals(4, S(emptyMap()).with(O.LOUDER, 9)[O.LOUDER])
  }
}
