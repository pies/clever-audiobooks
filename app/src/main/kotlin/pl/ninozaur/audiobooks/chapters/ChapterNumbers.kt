package pl.ninozaur.audiobooks.chapters

import pl.ninozaur.audiobooks.library.matches

import pl.ninozaur.audiobooks.audio.Whisper

import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Chapter

/**
 * Spoken chapter announcements made tidy: "Rozdział trzeci. Bob." → "Rozdział 3. Bob",
 * "chapter twenty-eight. It's been three days." → "Chapter 28". Numbers let the chapter search
 * notice a missing one (1, 2, 4: chapter 3 was missed) and look for it.
 */
data class Announcement(val word: String, val number: Int?, val title: String)

private val WORDS = mapOf(
  "chapter" to "Chapter", "part" to "Part", "book" to "Book", "prologue" to "Prologue", "epilogue" to "Epilogue",
  "rozdział" to "Rozdział", "rozdzial" to "Rozdział", "część" to "Część", "czesc" to "Część", "księga" to "Księga", "ksiega" to "Księga",
  "prolog" to "Prolog", "epilog" to "Epilog",
)

private val EN_UNITS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
  "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
private val EN_TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90)

// Polish ordinals by stem, so any ending will do (pierwszy, pierwsza, pierwsze). Longer stems first:
// "dziewiętnast" before "dziewiąt", "dwudziest" before "dwunast".
private val PL_STEMS = listOf(
  "dziewięćdziesiąt" to 90, "dziewiecdziesiat" to 90, "osiemdziesiąt" to 80, "osiemdziesiat" to 80,
  "siedemdziesiąt" to 70, "siedemdziesiat" to 70, "sześćdziesiąt" to 60, "szescdziesiat" to 60,
  "pięćdziesiąt" to 50, "piecdziesiat" to 50, "czterdziest" to 40, "trzydziest" to 30, "dwudziest" to 20,
  "dziewiętnast" to 19, "dziewietnast" to 19, "osiemnast" to 18, "siedemnast" to 17, "szesnast" to 16,
  "piętnast" to 15, "pietnast" to 15, "czternast" to 14, "trzynast" to 13, "dwunast" to 12, "jedenast" to 11,
  "dziesiąt" to 10, "dziesiat" to 10, "dziewiąt" to 9, "dziewiat" to 9, "ósm" to 8, "osm" to 8,
  "siódm" to 7, "siodm" to 7, "szóst" to 6, "szost" to 6, "piąt" to 5, "piat" to 5, "czwart" to 4,
  "trzec" to 3, "drug" to 2, "pierwsz" to 1,
)

private val ROMAN = Regex("^[ivxlc]+$")

private fun roman(s: String): Int? {
  if (!ROMAN.matches(s)) return null
  val v = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100)
  var total = 0
  for (i in s.indices) {
    val a = v.getValue(s[i]); val b = if (i + 1 < s.length) v.getValue(s[i + 1]) else 0
    total += if (a < b) -a else a
  }
  return total.takeIf { it in 1..199 }
}

/** The number spoken at the start of [words] and how many words it took; null if there is none. */
private fun numberAt(words: List<String>): Pair<Int, Int>? {
  val w = words.firstOrNull() ?: return null
  w.toIntOrNull()?.let { return it to 1 }
  EN_UNITS.indexOf(w).takeIf { it > 0 }?.let { return it to 1 }
  // "twenty-eight" (one word) or "twenty eight"
  if ('-' in w) {
    val (a, b) = w.split('-', limit = 2)
    val t = EN_TENS[a]; val u = EN_UNITS.indexOf(b)
    if (t != null && u in 1..9) return t + u to 1
  }
  EN_TENS[w]?.let { t ->
    val u = words.getOrNull(1)?.let { EN_UNITS.indexOf(it) } ?: -1
    return if (u in 1..9) t + u to 2 else t to 1
  }
  PL_STEMS.firstOrNull { w.startsWith(it.first) }?.let { (_, n) ->
    // "dwudziesty pierwszy": tens, then a unit.
    if (n >= 20 && n % 10 == 0) {
      val unit = words.getOrNull(1)?.let { next -> PL_STEMS.firstOrNull { next.startsWith(it.first) && it.second in 1..9 } }
      if (unit != null) return n + unit.second to 2
    }
    return n to 1
  }
  roman(w)?.let { return it to 1 }
  return null
}

/** What an announcement says, from Whisper's text; null if it isn't one. */
fun parseAnnouncement(text: String): Announcement? {
  val clean = text.trim().trimStart('-', '.', ' ', '"', '\'')
  val words = clean.lowercase().split(Regex("[\\s,.:;!?\"]+")).filter { it.isNotEmpty() }
  val word = WORDS[words.firstOrNull() ?: return null] ?: return null
  val number = numberAt(words.drop(1))?.first
  val sentences = clean.split(Regex("(?<=[.!?])\\s+")).map { it.trim().trimEnd('.', ',', '!', '?') }.filter { it.isNotEmpty() }
  val afterNumber = if (sentences.size > 1) sentences[1] else ""
  if (number == null && word in setOf("Chapter", "Rozdział", "Part", "Część", "Book", "Księga")) return null  // "Chapter" alone: not sure
  val head = if (number != null) "$word $number" else word
  // A part announced together with its first chapter ("Część pierwsza. Rozdział pierwszy"): both,
  // numbered as the chapter.
  if (sentences.size > 1 && word in setOf("Część", "Part", "Księga", "Book")) {
    parseAnnouncement(afterNumber)?.takeIf { it.number != null }?.let { inner -> return Announcement(inner.word, inner.number, "$head. ${inner.title}") }
  }
  // A chapter's title, when it has one, and not the story's first words:
  // - "Chapter 3, Kalancho. In the darkness…": after a comma, up to the full stop;
  // - "Chapter 5. The Milk That Happens.": its own sentence, in title case or just a word or two
  //   ("Rozdział 3. Bob"); "Chapter 28. It's been three days." is the story beginning.
  val first = sentences.firstOrNull().orEmpty()
  val afterComma = numberEnd(first)?.let { end -> first.substring(end).trimStart().takeIf { it.startsWith(",") }?.drop(1)?.trim() }
  val extra = when {
    afterComma != null -> afterComma.takeIf { it.isNotBlank() && words(it) <= 6 }
    afterNumber.isNotBlank() && afterNumber.none(Char::isDigit) && (words(afterNumber) <= 2 || (words(afterNumber) <= 6 && titleCase(afterNumber))) -> afterNumber
    else -> null
  }
  val title = if (extra != null) "$head. ${extra.replaceFirstChar { it.uppercase() }}" else head
  return Announcement(word, number, title)
}

private fun words(s: String) = s.split(Regex("\\s+")).count { it.isNotEmpty() }

/** Most words capitalized, short joining words aside: "The Milk That Happens", "Rolling the Stone". */
private val SMALL = setOf("a", "an", "the", "and", "or", "of", "in", "on", "to", "for", "at", "by", "i", "w", "z", "na", "do", "o")
private fun titleCase(s: String): Boolean {
  val ws = s.split(Regex("[\\s,]+")).filter { it.isNotEmpty() && it.lowercase() !in SMALL }
  return ws.size >= 2 && ws.count { it.first().isUpperCase() } * 3 >= ws.size * 2 &&
    ws.drop(1).any { it.first().isUpperCase() }
}

/** Where the announcement's number ends in its first sentence ("Chapter 3|, Kalancho"), if it has one. */
private fun numberEnd(sentence: String): Int? {
  val word = Regex("^\\W*\\p{L}+\\s+").find(sentence) ?: return null  // "Chapter "
  val rest = sentence.substring(word.range.last + 1)
  val tokens = Regex("[\\p{L}\\d-]+").findAll(rest).take(2).toList()
  val (_, used) = numberAt(tokens.map { it.value.lowercase() }) ?: return null
  return word.range.last + 1 + tokens[used - 1].range.last + 1
}
