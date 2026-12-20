package pl.ninozaur.audiobooks.library

import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Chapter
import java.text.CollationKey
import java.text.Collator
import java.util.Locale

// File names: which are audio and covers and how they sort; and a book's author from its tags.

val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "m4b", "aac", "ogg", "opus", "flac", "wav", "mka", "wma")
val IMAGE_NAMES = listOf("cover", "folder", "front", "albumart")

fun String.extension(): String = substringAfterLast('.', "").lowercase()

fun isAudio(name: String) = name.extension() in AUDIO_EXTENSIONS

/**
 * Whether a folder's files are separate books ("A A Milne - Chatka Puchatka.mp3",
 * "Astrid Lindgren - Pippi.mp3") rather than one book's chapters ("01 - Intro.mp3",
 * "Book 1.mp3", "Book 2.mp3", "Book - Chapter One.mp3"). Several .m4b files are several books
 * ("The Expanse, Book 1 - Leviathan Wakes.m4b", "The Expanse, Book 2 - Caliban's War.m4b").
 */
fun isShelf(names: List<String>): Boolean {
  if (names.size < 2) return false
  val stems = names.map { it.substringBeforeLast('.').trim() }
  // An .m4b is a whole book; the same name in two formats is still one.
  if (names.all { it.extension() == "m4b" } && stems.toSet().size > 1) return true
  // Chapters are usually numbered first.
  if (stems.any { it.first().isDigit() }) return false
  // Or named alike but for a number.
  val bare = stems.map { it.lowercase().replace(Regex("[^\\p{L}]+"), " ").trim() }
  if (bare.toSet().size < stems.size) return false
  // Or share a long beginning, the book's name.
  val common = stems.reduce { a, b -> a.commonPrefixWith(b, ignoreCase = true) }
  return common.trim().length < 4
}

fun isImage(name: String) = name.extension() in setOf("jpg", "jpeg", "png", "webp")

internal fun coverRank(name: String) =
  IMAGE_NAMES.indexOfFirst { name.lowercase().startsWith(it) }.let { if (it < 0) 99 else it }

/**
 * Compares text the Polish way: Ś after S (before T), Ł after L, and so on, with accents and case
 * otherwise mattering only to break ties. One collator per thread: they aren't thread-safe.
 */
private val polishCollator = ThreadLocal.withInitial {
  Collator.getInstance(Locale.forLanguageTag("pl")).apply { strength = Collator.SECONDARY }
}

/**
 * [alphabetical]'s sort key, worked out once: comparing two keys is far quicker than comparing the
 * texts again (which the collator does slowly), for sorting long lists.
 */
fun alphabeticalKey(s: String): CollationKey = polishCollator.get()!!.getCollationKey(s)

/** Polish alphabetical order, then the exact text, so different texts never count as equal. */
val alphabetical: Comparator<String> = Comparator { a, b -> polishCollator.get()!!.compare(a, b).takeIf { it != 0 } ?: a.compareTo(b) }

private val RUNS = Regex("\\d+|\\D+")

/** A text split into runs of digits and of other characters, lower case: [naturalOrder]'s sort key. */
fun naturalKey(s: String): List<String> = RUNS.findAll(s.lowercase()).map { it.value }.toList()

/** Sorts "2.mp3" before "10.mp3": runs of digits compare as numbers, words alphabetically (Polish order). */
val naturalOrder: Comparator<String> = Comparator { a, b -> compareNatural(naturalKey(a), naturalKey(b)) }

/** Sorted by [naturalOrder] of [key], each key split once (for long lists, such as the library). */
fun <T> Iterable<T>.sortedNaturally(key: (T) -> String): List<T> =
  map { it to naturalKey(key(it)) }.sortedWith { x, y -> compareNatural(x.second, y.second) }.map { it.first }

fun compareNatural(pa: List<String>, pb: List<String>): Int {
  for (i in 0 until minOf(pa.size, pb.size)) {
    val x = pa[i]
    val y = pb[i]
    // Most parts are the same ("Chapter " and "Chapter "): no need to ask the collator.
    if (x == y) continue
    val c =
      if (x[0].isDigit() && y[0].isDigit()) {
        x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 } ?: x.compareTo(y)
      } else polishCollator.get()!!.compare(x, y).takeIf { it != 0 } ?: x.compareTo(y)
    if (c != 0) return c
  }
  return pa.size.compareTo(pb.size)
}

/**
 * The author from audiobook tags. Taggers disagree on where the narrator goes: some use the album
 * artist (artist = author, album artist = narrator), others the composer. The artist is the author
 * in every convention seen so far, so it wins unless it's missing or is the narrator itself.
 */
fun pickAuthor(artist: String?, albumArtist: String?, composer: String?): String? {
  val a = artist?.trim()?.takeIf { it.isNotEmpty() }
  val aa = albumArtist?.trim()?.takeIf { it.isNotEmpty() }
  val narrator = composer?.trim()?.removePrefix("Read by ")?.trim()
  return when {
    a == null -> aa
    narrator != null && a.equals(narrator, ignoreCase = true) && aa != null -> aa
    else -> a
  }
}
