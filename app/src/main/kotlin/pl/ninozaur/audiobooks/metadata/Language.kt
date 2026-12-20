package pl.ninozaur.audiobooks.metadata

import pl.ninozaur.audiobooks.app

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import pl.ninozaur.audiobooks.data.Book

/**
 * The language of a book: from its tags when they say ([Book.language], read by the scan), else
 * as the lookup found it, else Polish letters in the title. Folder names don't count.
 */
fun isPolish(book: Book): Boolean = when (book.language) {
  "pl" -> true
  null -> POLISH_LETTERS.containsMatchIn(book.title)
  else -> false
}

val POLISH_LETTERS = Regex("[ąćęłńóśźżĄĆĘŁŃÓŚŹŻ]")

/** "eng", "English", "en-GB" → "en"; "pol", "polski" → "pl"; anything else null (the app knows only these two). */
fun normalizeLanguage(tag: String?): String? {
  val t = tag?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "und" && it != "xxx" } ?: return null
  return when {
    t in setOf("eng", "en", "english", "angielski") || t.startsWith("en-") || t.startsWith("en_") -> "en"
    t in setOf("pol", "pl", "polish", "polski") || t.startsWith("pl-") || t.startsWith("pl_") -> "pl"
    else -> null
  }
}

/**
 * The language in an MP3's ID3v2 tag: a TLAN frame, or a TXXX "LANGUAGE" frame (as Libation and
 * others write it). Reads frame headers only, skipping pictures and the rest.
 */
fun id3Language(input: InputStream): String? {
  val s = DataInputStream(input)
  try {
    val h = ByteArray(10).also { s.readFully(it) }
    if (h[0] != 'I'.code.toByte() || h[1] != 'D'.code.toByte() || h[2] != '3'.code.toByte()) return null
    val version = h[3].toInt()
    if (version < 3) return null
    val size = synchsafe(h, 6)
    var read = 0
    val f = ByteArray(10)
    while (read + 10 <= size) {
      s.readFully(f)
      read += 10
      if (f[0].toInt() == 0) break
      val id = String(f, 0, 4, Charsets.ISO_8859_1)
      val frameSize = if (version >= 4) synchsafe(f, 4) else int32(f, 4)
      if (frameSize <= 0 || read + frameSize > size) break
      if ((id == "TLAN" || id == "TXXX") && frameSize < 4096) {
        val data = ByteArray(frameSize).also { s.readFully(it) }
        val parts = id3Text(data).replace("\uFEFF", "").split('\u0000').map { it.trim() }.filter { it.isNotEmpty() }
        when {
          id == "TLAN" -> normalizeLanguage(parts.firstOrNull())?.let { return it }
          parts.size >= 2 && parts[0].equals("LANGUAGE", ignoreCase = true) -> normalizeLanguage(parts[1])?.let { return it }
        }
      } else {
        skip(s, frameSize.toLong())
      }
      read += frameSize
    }
  } catch (_: EOFException) {
  }
  return null
}

private fun synchsafe(b: ByteArray, at: Int) =
  (b[at].toInt() and 0x7f shl 21) or (b[at + 1].toInt() and 0x7f shl 14) or (b[at + 2].toInt() and 0x7f shl 7) or (b[at + 3].toInt() and 0x7f)

private fun int32(b: ByteArray, at: Int) =
  (b[at].toInt() and 0xff shl 24) or (b[at + 1].toInt() and 0xff shl 16) or (b[at + 2].toInt() and 0xff shl 8) or (b[at + 3].toInt() and 0xff)

/**
 * An ID3 text frame's text: an encoding byte (Latin-1, UTF-16 with a BOM, UTF-16BE, UTF-8) and the
 * text; "\u0000" separates TXXX's description and value.
 */
internal fun id3Text(data: ByteArray): String {
  if (data.size <= 1) return ""
  val body = data.copyOfRange(1, data.size)
  return when (data[0].toInt()) {
    1 -> String(body, Charsets.UTF_16)
    2 -> String(body, Charsets.UTF_16BE)
    3 -> String(body, Charsets.UTF_8)
    else -> String(body, Charsets.ISO_8859_1)
  }
}

private fun skip(s: InputStream, n: Long) {
  var left = n
  while (left > 0) {
    val k = s.skip(left)
    if (k <= 0) {
      if (s.read() < 0) throw EOFException()
      left--
    } else left -= k
  }
}
