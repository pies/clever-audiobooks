package android.text

/** Stands in for Android's Spanned in JVM tests: plain text. */
interface Spanned : CharSequence

/** Enough of Android's Html for the lookups to run in JVM tests: tags dropped, common entities decoded. */
object Html {
  const val FROM_HTML_MODE_LEGACY = 0

  @JvmStatic fun fromHtml(source: String, flags: Int): Spanned {
    val text = source
      .replace(Regex("<[^>]*>"), "")
      .replace(Regex("&#(\\d+);")) { it.groupValues[1].toInt().toChar().toString() }
      .replace(Regex("&#x([0-9a-fA-F]+);")) { it.groupValues[1].toInt(16).toChar().toString() }
      .replace("&quot;", "\"").replace("&apos;", "'")
      .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
    return object : Spanned, CharSequence by text { override fun toString() = text }
  }
}
