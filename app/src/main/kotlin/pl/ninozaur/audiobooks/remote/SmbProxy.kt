package pl.ninozaur.audiobooks.remote

import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.audio.Whisper
import pl.ninozaur.audiobooks.library.extension
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Serves files on SMB shares over HTTP on this phone only (127.0.0.1), with byte ranges, so
 * everything that already plays, seeks, reads tags and chapters and downloads over HTTP works on
 * SMB shares unchanged: the player, Android's media readers, Whisper, downloads, covers.
 *
 * Addresses carry a random token made at each start, so other apps on the phone can't use it, and
 * are made on the spot with [url]: the library keeps the smb:// addresses.
 */
object SmbProxy {
  private const val TAG = "SmbProxy"

  /** Finds the share (with its login) for an smb:// address; set by the app at start. */
  @Volatile var serverFor: (String) -> Server? = { null }

  /** Opens a file on a share (tests swap in their own files). */
  @Volatile var open: (Server, String) -> RandomFile = { server, uri -> Smb.open(server, uri) }

  private val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
  private val pool = Executors.newCachedThreadPool { r -> Thread(r, TAG).apply { isDaemon = true } }
  private val socket: ServerSocket by lazy {
    ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { s ->
      Thread({ while (true) runCatching { s.accept() }.getOrNull()?.let { c -> pool.execute { serve(c) } } }, TAG).apply { isDaemon = true }.start()
    }
  }

  /** The local http:// address for an smb:// file; the file's name stays at the end for its extension. */
  fun url(smbUri: String): String {
    val id = Base64.getUrlEncoder().withoutPadding().encodeToString(smbUri.toByteArray())
    val name = smbUri.substringAfterLast('/').ifEmpty { "file" }
    return "http://127.0.0.1:${socket.localPort}/$token/$id/$name"
  }

  /** The smb:// address behind one of [url]'s; null for any other address. */
  fun original(url: String): String? {
    val parts = url.removePrefix("http://127.0.0.1:").takeIf { it != url }?.split('/') ?: return null
    if (parts.size < 3 || parts[1] != token) return null
    return runCatching { String(Base64.getUrlDecoder().decode(parts[2])) }.getOrNull()
  }

  private fun serve(client: Socket): Unit = client.use { c -> serveOn(c) }

  private fun serveOn(c: Socket) {
    c.soTimeout = 60_000
    val input = BufferedInputStream(c.getInputStream())
    val out = c.getOutputStream()
    val requestLine = readLine(input) ?: return
    val headers = generateSequence { readLine(input)?.takeIf { it.isNotEmpty() } }
      .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
    val (method, target) = requestLine.split(' ').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
    val parts = target.split('/')
    if (parts.size < 3 || parts[1] != token) return respond(out, 404, "Not Found")
    val smbUri = runCatching { String(Base64.getUrlDecoder().decode(parts[2])) }.getOrNull()
      ?: return respond(out, 404, "Not Found")
    val server = serverFor(smbUri) ?: return respond(out, 404, "Not Found")
    try {
      open(server, smbUri).use { f ->
        val size = f.size
        // "bytes=a-b", "bytes=a-" or "bytes=-n" (the last n bytes)
        val range = headers["range"]?.removePrefix("bytes=")?.substringBefore(',')
        var start = 0L
        var end = size - 1
        if (range != null) {
          val a = range.substringBefore('-').trim()
          val b = range.substringAfter('-').trim()
          if (a.isEmpty()) start = (size - (b.toLongOrNull() ?: 0)).coerceAtLeast(0)
          else {
            start = a.toLongOrNull() ?: 0
            if (b.isNotEmpty()) end = (b.toLongOrNull() ?: end).coerceAtMost(size - 1)
          }
          if (start >= size) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
          }
        }
        val length = end - start + 1
        val head = StringBuilder()
          .append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
          .append("Content-Type: ${contentType(smbUri)}\r\n")
          .append("Content-Length: $length\r\n")
          .append("Accept-Ranges: bytes\r\n")
          .apply { if (range != null) append("Content-Range: bytes $start-$end/$size\r\n") }
          .append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray())
        if (method == "HEAD") return
        val buf = ByteArray(256 * 1024)
        var at = start
        while (at <= end) {
          val n = f.read(buf, at, minOf(buf.size.toLong(), end - at + 1).toInt())
          if (n <= 0) break
          out.write(buf, 0, n)
          at += n
        }
        out.flush()
      }
    } catch (e: AuthException) {
      respond(out, 401, "Unauthorized")
    } catch (e: SocketException) {
      // The player stopped reading (a seek or a pause): nothing to report.
    } catch (e: Exception) {
      runCatching { Trail.w(TAG, "Can't serve ${smbUri.substringAfterLast('/')}", e) } // (no Log in JVM tests)
      runCatching { respond(out, 502, "Bad Gateway") }
    }
  }

  private fun respond(out: OutputStream, code: Int, text: String) {
    out.write("HTTP/1.1 $code $text\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
    out.flush()
  }

  /** One header line, without its CRLF; null at the end. */
  private fun readLine(input: InputStream): String? {
    val sb = StringBuilder()
    while (true) {
      val b = input.read()
      if (b < 0) return if (sb.isEmpty()) null else sb.toString()
      if (b == '\n'.code) return sb.toString().trimEnd('\r')
      sb.append(b.toChar())
      if (sb.length > 8192) return null
    }
  }

  private fun contentType(uri: String) = when (uri.substringAfterLast('.').lowercase()) {
    "mp3" -> "audio/mpeg"
    "m4a", "m4b", "mp4", "aac" -> "audio/mp4"
    "ogg", "oga", "opus" -> "audio/ogg"
    "flac" -> "audio/flac"
    "wav" -> "audio/wav"
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "webp" -> "image/webp"
    else -> "application/octet-stream"
  }
}

/**
 * An address that can be opened over HTTP now: on the share's away-from-home address when only
 * that one answers, and smb:// files through [SmbProxy]. Others stay as they are.
 */
fun streamUrl(uri: String): String {
  val now = if (isShareUri(uri)) Shares.addressFor(uri) else uri
  return if (now.startsWith("smb://")) SmbProxy.url(now) else now
}

/** Whether an address is on a share on the network (WebDAV or SMB), not on the phone. */
fun isShareUri(uri: String): Boolean = uri.startsWith("http") || uri.startsWith("smb://")
