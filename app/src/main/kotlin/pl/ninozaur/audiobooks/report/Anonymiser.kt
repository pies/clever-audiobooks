package pl.ninozaur.audiobooks.report

import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.library.Node
import pl.ninozaur.audiobooks.library.matches
import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.metadata.authorKey
import pl.ninozaur.audiobooks.metadata.authors
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Takes the names out of a bug report: book titles, authors and series, file and folder names,
 * and shared folders' names and addresses become codes such as "book-3fa9c1". A code is a keyed
 * hash of the name with this install's own secret, so the same book has the same code in every
 * report from the phone, but the code can't be traced back by hashing guessed titles.
 *
 * Names are found where they appear whole (not inside longer words), in any case, also as they're
 * written in addresses (%20 and + for spaces). Names under 3 characters, and common words of
 * addresses ("document", "storage"), are left alone.
 */
class Anonymiser(secret: ByteArray, names: List<Pair<String, String>>) {
  /** The names, as written, in a tree of their lower-case letters; a node that ends a name has its code. */
  private class Node { val next = HashMap<Char, Node>(2); var code: String? = null }
  private val root = Node()
  val isEmpty get() = root.next.isEmpty()

  private val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }

  /** A name's code: what it is, and the first bytes of its keyed hash. */
  fun code(kind: String, name: String): String =
    "$kind-" + mac.doFinal("$kind\u0000${name.trim().lowercase()}".toByteArray()).take(3).joinToString("") { "%02x".format(it) }

  init {
    for ((kind, raw) in names) {
      val name = raw.trim()
      if (name.length < MIN_LENGTH || name.lowercase() in COMMON) continue
      val code = code(kind, name)
      for (form in forms(kind, name)) {
        var n = root
        for (c in form.lowercase()) n = n.next.getOrPut(c) { Node() }
        if (n.code == null) n.code = code
      }
    }
  }

  private fun Char.inWord() = isLetterOrDigit()

  /** Whether a name may start at [i]: at a word's start, or just after an escape like %2F in an address. */
  private fun startsAt(s: String, i: Int) = i == 0 || !s[i - 1].inWord() || !s[i].inWord() ||
    (i >= 3 && s[i - 3] == '%' && s[i - 2].isHex() && s[i - 1].isHex())

  /** Whether a name may end before [j]: at a word's end, or just before an escape. */
  private fun endsAt(s: String, j: Int) = j == s.length || !s[j].inWord() || !s[j - 1].inWord() || s[j] == '%'

  private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

  /**
   * The ways a name is written: as it is, as in an address, and as the app keeps it for matching
   * and folding ("Stanisław Lem" → "stanislaw lem", "A. A. Milne" → "a a milne").
   */
  private fun forms(kind: String, name: String): List<String> = listOfNotNull(
    name,
    normalizeTitle(name),
    if (kind == "author") authorKey(name) else null,
    URLEncoder.encode(name, "UTF-8"),
    URLEncoder.encode(name, "UTF-8").replace("+", "%20"),
    uriEncode(name),
    uriEncode(name, PATH_CHARS),
    runCatching { URLDecoder.decode(name, "UTF-8") }.getOrDefault(name),
  ).filter { it.length >= MIN_LENGTH }.distinct()

  /**
   * As a name is written in an address: letters, digits and [kept] as they are, the rest %-escaped.
   * Android keeps -_.!~*'() ; a web address's path (OkHttp) keeps , ; = : @ & + $ too.
   */
  private fun uriEncode(name: String, kept: String = "-_.!~*'()"): String = buildString {
    for (b in name.toByteArray()) {
      val c = b.toInt() and 0xff
      if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in kept)) append(c.toChar()) else append("%%%02X".format(c))
    }
  }

  /** [s] with every name in it replaced by its code (the longest name, where several start at one place). */
  fun text(s: String): String {
    if (isEmpty) return s
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
      // Names start only at the start of a word.
      if (startsAt(s, i)) {
        var n: Node? = root
        var j = i
        var end = -1
        var code: String? = null
        while (j < s.length) {
          n = n!!.next[s[j].lowercaseChar()] ?: break
          j++
          // A name ends only at the end of a word.
          if (n.code != null && endsAt(s, j)) { end = j; code = n.code }
        }
        if (code != null) { out.append(code); i = end; continue }
      }
      out.append(s[i])
      i++
    }
    return out.toString()
  }

  /** A JSON tree with the names taken out of every text in it (keys stay). */
  fun json(value: Any?): Any? = when (value) {
    is JSONObject -> JSONObject().also { out -> value.keys().forEach { k -> out.put(k, json(value.get(k))) } }
    is JSONArray -> JSONArray().also { out -> for (i in 0 until value.length()) out.put(json(value.get(i))) }
    is String -> text(value)
    else -> value
  }

  companion object {
    private const val MIN_LENGTH = 3
    private const val PATH_CHARS = "-_.!~*'(),;=:@&+$"
    /** Parts of addresses and words that say nothing about anyone. */
    private val COMMON = setOf(
      "tree", "document", "primary", "storage", "emulated", "android", "data", "files", "books", "cache", "sdcard",
      "http", "https", "smb", "localhost", "content", "mp3", "m4a", "m4b", "jpg", "png", "chapter", "rozdział", "part", "część",
    )

    /** The folder and file names in an address: each part of its path, decoded. */
    fun pathParts(uri: String): List<String> {
      val decoded = runCatching { URLDecoder.decode(uri.replace("+", "%2B"), "UTF-8") }.getOrDefault(uri)
      return decoded.substringAfter("://").split('/', ':').map { it.trim() }
        // Not numbers, nor app or system names like com.android.externalstorage.documents.
        .filter { it.length >= MIN_LENGTH && !it.all { c -> c.isDigit() || c == '.' } && !Regex("[a-z0-9_]+(\\.[a-z0-9_]+)+").matches(it) }
    }

    /** A shared folder's host (and port) in an address. */
    fun host(url: String): String? = url.substringAfter("://", "").substringBefore('/').substringAfter('@').takeIf { it.isNotEmpty() }

    /** A new install's secret. */
    fun newSecret(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
  }
}
