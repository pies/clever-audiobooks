package pl.ninozaur.audiobooks.library

import java.io.IOException
import java.nio.ByteBuffer

/** Random access to a file's bytes: on the phone, downloaded, or on a share (HTTP ranges). */
interface Bytes : AutoCloseable {
  val size: Long
  fun read(offset: Long, length: Int): ByteArray
  override fun close() {}
}

/** A chapter found in a file: its start in that file and its title. */
data class FileChapter(val startMs: Long, val title: String)

/**
 * Reads the chapter list a file carries:
 * - MP4/M4B: a QuickTime chapter track (what iTunes, Audible, Libation and ffmpeg write) or a
 *   Nero "chpl" list;
 * - MP3: ID3v2 CHAP frames, else a CUESHEET tag (Libation writes both).
 * Empty when there is none.
 */
object ChapterReader {
  fun read(bytes: Bytes, extension: String): List<FileChapter> = try {
    when (extension.lowercase()) {
      "m4b", "m4a", "mp4", "aac" -> mp4(bytes)
      "mp3" -> id3(bytes)
      else -> emptyList()
    }.sortedBy { it.startMs }.distinctBy { it.startMs }
  } catch (e: IOException) {
    throw e
  } catch (e: Exception) {
    emptyList()
  }

  // ---------- MP4 ----------
  private class Atom(val type: String, val start: Long, val size: Long, val header: Int) {
    val body get() = start + header
    val end get() = start + size
  }

  private fun atoms(b: Bytes, from: Long, to: Long): List<Atom> {
    val out = mutableListOf<Atom>()
    var p = from
    while (p + 8 <= to) {
      val h = ByteBuffer.wrap(b.read(p, 16.coerceAtMost((to - p).toInt())))
      var size = h.int.toLong() and 0xffffffffL
      val type = String(ByteArray(4).also { h.get(it) }, Charsets.ISO_8859_1)
      var header = 8
      if (size == 1L && h.remaining() >= 8) { size = h.long; header = 16 }
      if (size == 0L) size = to - p
      if (size < header) break
      out += Atom(type, p, size, header)
      p += size
    }
    return out
  }

  private fun child(b: Bytes, parent: Atom, type: String, skip: Int = 0) =
    atoms(b, parent.body + skip, parent.end).firstOrNull { it.type == type }

  private fun children(b: Bytes, parent: Atom, type: String) = atoms(b, parent.body, parent.end).filter { it.type == type }

  private fun mp4(b: Bytes): List<FileChapter> {
    val moov = atoms(b, 0, b.size).firstOrNull { it.type == "moov" } ?: return emptyList()
    if (moov.size > 64 * 1024 * 1024) return emptyList()
    nero(b, moov).takeIf { it.isNotEmpty() }?.let { return it }
    return quicktime(b, moov)
  }

  /** moov/udta/chpl: version, flags, (reserved), count, then [start in 100 ns, title length, title]. */
  private fun nero(b: Bytes, moov: Atom): List<FileChapter> {
    val udta = child(b, moov, "udta") ?: return emptyList()
    val chpl = child(b, udta, "chpl") ?: return emptyList()
    val d = ByteBuffer.wrap(b.read(chpl.body, (chpl.size - chpl.header).toInt()))
    val version = d.get().toInt()
    d.position(4)
    if (version == 1) d.position(8)
    val count = d.get().toInt() and 0xff
    return (0 until count).map {
      val start = d.long / 10_000
      val len = d.get().toInt() and 0xff
      FileChapter(start, String(ByteArray(len).also { d.get(it) }, Charsets.UTF_8).trim())
    }
  }

  /** The audio track's tref/chap names a text track; its samples are the chapter titles, its times their starts. */
  private fun quicktime(b: Bytes, moov: Atom): List<FileChapter> {
    val traks = children(b, moov, "trak")
    val chapId = traks.firstNotNullOfOrNull { t ->
      child(b, t, "tref")?.let { tref -> child(b, tref, "chap") }?.let { chap -> ByteBuffer.wrap(b.read(chap.body, 4)).int }
    } ?: return emptyList()
    val text = traks.firstOrNull { t ->
      val tkhd = child(b, t, "tkhd") ?: return@firstOrNull false
      val h = ByteBuffer.wrap(b.read(tkhd.body, 24))
      val version = h.get().toInt()
      h.position(if (version == 1) 20 else 12)
      h.int == chapId
    } ?: return emptyList()
    val mdia = child(b, text, "mdia") ?: return emptyList()
    val mdhd = child(b, mdia, "mdhd") ?: return emptyList()
    val mh = ByteBuffer.wrap(b.read(mdhd.body, 24))
    val mdVersion = mh.get().toInt()
    mh.position(if (mdVersion == 1) 20 else 12)
    val timescale = mh.int.toLong().takeIf { it > 0 } ?: return emptyList()
    val stbl = child(b, mdia, "minf")?.let { child(b, it, "stbl") } ?: return emptyList()
    fun table(type: String) = child(b, stbl, type)?.let { ByteBuffer.wrap(b.read(it.body, (it.size - it.header).toInt())) }

    // Sample start times from stts (count, delta pairs).
    val stts = table("stts") ?: return emptyList()
    stts.position(4)
    val starts = mutableListOf<Long>()
    var t = 0L
    repeat(stts.int) {
      val n = stts.int; val delta = stts.int.toLong() and 0xffffffffL
      repeat(n) { starts += t; t += delta }
    }
    // Sample sizes, chunk offsets and samples per chunk, to find each title in the file.
    val stsz = table("stsz") ?: return emptyList()
    stsz.position(4)
    val fixed = stsz.int
    val sampleCount = stsz.int
    val sizes = List(sampleCount) { if (fixed != 0) fixed else stsz.int }
    val offsets = (table("stco")?.let { s -> s.position(4); List(s.int) { s.int.toLong() and 0xffffffffL } }
      ?: table("co64")?.let { s -> s.position(4); List(s.int) { s.long } }) ?: return emptyList()
    val stsc = table("stsc") ?: return emptyList()
    stsc.position(4)
    val runs = List(stsc.int) { Triple(stsc.int, stsc.int, stsc.int) }  // first chunk (1-based), samples per chunk, description
    val sampleOffsets = mutableListOf<Long>()
    for ((ci, chunkOffset) in offsets.withIndex()) {
      val perChunk = runs.lastOrNull { it.first <= ci + 1 }?.second ?: 1
      var o = chunkOffset
      repeat(perChunk) {
        if (sampleOffsets.size < sizes.size) { sampleOffsets += o; o += sizes[sampleOffsets.size - 1] }
      }
    }
    return sampleOffsets.indices.mapNotNull { i ->
      if (i >= starts.size || sizes[i] < 2) return@mapNotNull null
      val raw = b.read(sampleOffsets[i], sizes[i].coerceAtMost(1024))
      val len = ((raw[0].toInt() and 0xff) shl 8) or (raw[1].toInt() and 0xff)
      val title = decodeText(raw.copyOfRange(2, (2 + len).coerceAtMost(raw.size)))
      FileChapter(starts[i] * 1000 / timescale, title)
    }
  }

  private fun decodeText(bytes: ByteArray): String =
    if (bytes.size >= 2 && ((bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) || (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())))
      String(bytes, Charsets.UTF_16).trim()
    else String(bytes, Charsets.UTF_8).trim()

  // ---------- MP3 ----------
  private fun id3(b: Bytes): List<FileChapter> {
    val h = b.read(0, 10)
    if (String(h, 0, 3, Charsets.ISO_8859_1) != "ID3") return emptyList()
    val version = h[3].toInt()
    if (version < 3) return emptyList()
    val size = synchsafe(h, 6)
    val tag = b.read(10, size.coerceAtMost((b.size - 10).toInt()))
    val chaps = mutableListOf<FileChapter>()
    var cue: String? = null
    frames(tag, 0, tag.size, version) { id, start, len ->
      when (id) {
        "CHAP" -> {
          var p = start
          while (p < start + len && tag[p].toInt() != 0) p++
          p++  // past the element id
          val startMs = int32(tag, p).toLong() and 0xffffffffL
          var title = ""
          frames(tag, p + 16, start + len, version) { sid, s, l -> if (sid == "TIT2") title = text(tag, s, l) }
          chaps += FileChapter(startMs, title)
        }
        "TXXX" -> {
          val parts = text(tag, start, len, keepNul = true).split('\u0000')
          if (parts.size >= 2 && parts[0].trim().equals("CUESHEET", ignoreCase = true)) cue = parts[1]
        }
      }
    }
    val cued = cue?.let(::cueSheet).orEmpty()
    if (chaps.isEmpty()) return cued
    // CHAP frames may carry no titles (Libation's don't); the cue sheet has them, by start time.
    return chaps.map { c ->
      if (c.title.isNotEmpty()) c
      else c.copy(title = cued.minByOrNull { kotlin.math.abs(it.startMs - c.startMs) }?.takeIf { kotlin.math.abs(it.startMs - c.startMs) < 1_000 }?.title.orEmpty())
    }
  }

  private inline fun frames(tag: ByteArray, from: Int, to: Int, version: Int, each: (String, Int, Int) -> Unit) {
    var p = from
    while (p + 10 <= to) {
      if (tag[p].toInt() == 0) break
      val id = String(tag, p, 4, Charsets.ISO_8859_1)
      val len = if (version >= 4) synchsafe(tag, p + 4) else int32(tag, p + 4)
      if (len <= 0 || p + 10 + len > to) break
      each(id, p + 10, len)
      p += 10 + len
    }
  }

  private fun text(tag: ByteArray, start: Int, len: Int, keepNul: Boolean = false): String {
    if (len <= 1) return ""
    val body = tag.copyOfRange(start + 1, start + len)
    val s = when (tag[start].toInt()) {
      1 -> String(body, Charsets.UTF_16)
      2 -> String(body, Charsets.UTF_16BE)
      3 -> String(body, Charsets.UTF_8)
      else -> String(body, Charsets.ISO_8859_1)
    }.replace("﻿", "")
    return if (keepNul) s else s.trimEnd('\u0000').trim()
  }

  /** "TRACK 2 AUDIO / TITLE "1" / INDEX 01 0:10:68" (minutes:seconds:frames, 75 frames a second). */
  fun cueSheet(cue: String): List<FileChapter> {
    val out = mutableListOf<FileChapter>()
    var title = ""
    for (line in cue.replace("\\n", "\n").lines().map { it.trim() }) {
      when {
        line.startsWith("TITLE", ignoreCase = true) -> title = line.substringAfter(' ').trim().trim('"')
        line.startsWith("INDEX 01", ignoreCase = true) -> {
          val t = line.substringAfter("INDEX 01").trim().split(':').mapNotNull { it.toLongOrNull() }
          if (t.size == 3) out += FileChapter(t[0] * 60_000 + t[1] * 1000 + t[2] * 1000 / 75, title)
        }
      }
    }
    return out
  }

  private fun synchsafe(b: ByteArray, at: Int) =
    (b[at].toInt() and 0x7f shl 21) or (b[at + 1].toInt() and 0x7f shl 14) or (b[at + 2].toInt() and 0x7f shl 7) or (b[at + 3].toInt() and 0x7f)

  private fun int32(b: ByteArray, at: Int) =
    (b[at].toInt() and 0xff shl 24) or (b[at + 1].toInt() and 0xff shl 16) or (b[at + 2].toInt() and 0xff shl 8) or (b[at + 3].toInt() and 0xff)
}

/**
 * A book's chapters from its files' lists: (track, start, title). A list only counts if it splits
 * a file at least once; a lone chapter per file says nothing the files don't.
 */
fun bookChapters(perTrack: List<List<FileChapter>>): List<Triple<Int, Long, String>> {
  if (perTrack.none { it.size > 1 }) return emptyList()
  return perTrack.flatMapIndexed { t, list ->
    (list.ifEmpty { listOf(FileChapter(0, "")) }).let { l -> if (l.first().startMs > 1_000) listOf(FileChapter(0, "")) + l else l }
      .map { Triple(t, it.startMs, it.title) }
  }
}

/**
 * Names for a book's files when they stand in for chapters: without what all the names share,
 * like "Discworld 21 - Jingo - 01" … "- 24" → "Part 1" … "Part 24". Names that already say
 * "Chapter 3" or "Rozdział 3" are kept, and so is everything when the files share nothing.
 */
fun partTitles(titles: List<String>): List<String> {
  if (titles.size < 2) return titles
  fun cut(n: Int, s: String) = n.coerceAtMost(s.length)
  var pre = titles.reduce { a, b -> a.commonPrefixWith(b) }
  while (pre.isNotEmpty() && pre.last().isLetterOrDigit()) pre = pre.dropLast(1)
  var suf = titles.reduce { a, b -> a.commonSuffixWith(b) }
  while (suf.isNotEmpty() && suf.first().isLetterOrDigit()) suf = suf.drop(1)
  if (pre.isBlank() && suf.isBlank()) return titles
  if (PART_WORD.containsMatchIn(pre)) return titles
  val rest = titles.map { t -> t.substring(cut(pre.length, t), (t.length - suf.length).coerceAtLeast(cut(pre.length, t))).trim(' ', '-', '_', '.', ':', '–', '—') }
  if (rest.any { it.isEmpty() }) return titles
  return rest.map { r -> r.toIntOrNull()?.let { "Part $it" } ?: r }
}

private val PART_WORD = Regex("""(?i)(chapter|part|rozdzia[łl]|cz[ęe][śs][ćc]|track)\W*$""")
