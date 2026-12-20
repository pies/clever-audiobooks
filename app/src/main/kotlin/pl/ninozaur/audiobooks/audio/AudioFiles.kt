package pl.ninozaur.audiobooks.audio

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import okhttp3.Request
import pl.ninozaur.audiobooks.Settings
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.chapters.Bytes
import pl.ninozaur.audiobooks.library.extension
import pl.ninozaur.audiobooks.metadata.id3Language
import pl.ninozaur.audiobooks.metadata.normalizeLanguage
import pl.ninozaur.audiobooks.remote.WebDav
import pl.ninozaur.audiobooks.remote.streamUrl
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Opens a book's files wherever they are: on the phone, downloaded, or on a share (with its login). */
private const val TAG = "AudioFiles"

class AudioFiles(private val context: Context, private val settings: Settings) {
  /** The language a file's tags give: the audio track's (.m4b), or ID3 TLAN / TXXX LANGUAGE (.mp3). */
  fun tagLanguage(uri: String): String? {
    if (uri.extension() == "mp3") {
      return runCatching { openStream(uri)?.use { id3Language(it.buffered()) } }
        .onFailure { Trail.w(TAG, "Can't read tags of $uri", it) }.getOrNull()
    }
    val ex = MediaExtractor()
    return try {
      val src = streamUrl(uri)
      ex.setDataSource(context, Uri.parse(src), settings.authFor(src)?.let { mapOf("Authorization" to it) })
      (0 until ex.trackCount).map { ex.getTrackFormat(it) }
        .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        ?.getString(MediaFormat.KEY_LANGUAGE).let(::normalizeLanguage)
    } catch (e: Exception) {
      null
    } finally {
      ex.release()
    }
  }

  /** Random access to a file on the phone, downloaded, or on the computer (by HTTP ranges). */
  fun openBytes(address: String): Bytes {
    val uri = streamUrl(address)
    val u = Uri.parse(uri)
    return when (u.scheme) {
      "http", "https" -> HttpBytes(uri, settings.authFor(uri))
      "file" -> FileChannelBytes(FileInputStream(File(u.path!!)).channel, null)
      else -> {
        val fd = context.contentResolver.openFileDescriptor(u, "r") ?: throw IOException("Can't open $uri")
        FileChannelBytes(FileInputStream(fd.fileDescriptor).channel, fd)
      }
    }
  }

  private class FileChannelBytes(private val ch: FileChannel, private val fd: ParcelFileDescriptor?) : Bytes {
    override val size = ch.size()
    override fun read(offset: Long, length: Int): ByteArray {
      val n = length.coerceAtMost((size - offset).coerceAtLeast(0).toInt())
      val buf = ByteBuffer.allocate(n)
      while (buf.hasRemaining()) if (ch.read(buf, offset + buf.position()) < 0) break
      return buf.array()
    }
    override fun close() { ch.close(); fd?.close() }
  }

  private class HttpBytes(private val url: String, private val auth: String?) : Bytes {
    private fun request(range: String) = Request.Builder().url(url).header("Range", range).apply { auth?.let { header("Authorization", it) } }.build()
    override val size: Long = WebDav.client.newCall(request("bytes=0-0")).execute().use { r ->
      r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: throw IOException("No ranges from ${r.request.url.host}")
    }
    override fun read(offset: Long, length: Int): ByteArray {
      if (length <= 0 || offset >= size) return ByteArray(0)
      val end = (offset + length - 1).coerceAtMost(size - 1)
      return WebDav.client.newCall(request("bytes=$offset-$end")).execute().use { r ->
        if (r.code != 206) throw IOException("${r.code} reading $url")
        r.body.bytes()
      }
    }
  }


  /** Reads a file on the phone or the computer; the caller closes it. */
  fun openStream(address: String): InputStream? {
    val uri = streamUrl(address)
    val u = Uri.parse(uri)
    return when (u.scheme) {
      "http", "https" -> {
        val req = Request.Builder().url(uri).apply { settings.authFor(uri)?.let { header("Authorization", it) } }.build()
        val resp = WebDav.client.newCall(req).execute()
        if (!resp.isSuccessful) { resp.close(); null } else resp.body.byteStream()
      }
      "file" -> File(u.path!!).inputStream()
      else -> context.contentResolver.openInputStream(u)
    }
  }

  /** A file's length from its audio track, or 0. */
  fun extractorDuration(address: String): Long {
    val uri = streamUrl(address)
    val ex = MediaExtractor()
    return try {
      ex.setDataSource(context, Uri.parse(uri), settings.authFor(uri)?.let { mapOf("Authorization" to it) })
      (0 until ex.trackCount).maxOfOrNull { ex.getTrackFormat(it).let { f -> if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L } } ?: 0L
    } catch (e: Exception) {
      Trail.w(TAG, "Can't get the length of $uri", e)
      0L
    } finally {
      ex.release()
    }
  }


  fun setSource(retriever: MediaMetadataRetriever, address: String) {
    val uri = streamUrl(address)
    val u = Uri.parse(uri)
    when (u.scheme) {
      "file" -> retriever.setDataSource(u.path)
      "http", "https" -> retriever.setDataSource(uri, settings.authFor(uri)?.let { mapOf("Authorization" to it) } ?: emptyMap())
      else -> retriever.setDataSource(context, u)
    }
  }
}
