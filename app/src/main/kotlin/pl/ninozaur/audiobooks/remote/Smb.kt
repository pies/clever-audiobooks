package pl.ninozaur.audiobooks.remote

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/**
 * An SMB address, `smb://host[:port]/share/folder/file`: the file sharing built into Windows and
 * macOS, and what most NAS boxes offer. Path parts are percent-encoded, like a URL's.
 */
data class SmbPath(val host: String, val port: Int, val share: String, val path: String) {
  /** The path inside the share as SMB wants it: backslashes, no leading one. */
  val smbPath: String get() = path.replace('/', '\\')

  fun child(name: String) = copy(
    share = if (share.isEmpty()) name else share,
    path = if (share.isEmpty()) "" else if (path.isEmpty()) name else "$path/$name",
  )

  override fun toString(): String {
    val hostPart = if (port == 445) host else "$host:$port"
    val parts = listOf(share).filter { it.isNotEmpty() } + path.split('/').filter { it.isNotEmpty() }
    return "smb://$hostPart/" + parts.joinToString("/") { pctEncode(it) }
  }

  companion object {
    fun parse(uri: String): SmbPath {
      val rest = uri.removePrefix("smb://")
      val hostPort = rest.substringBefore('/')
      val parts = rest.substringAfter('/', "").split('/').filter { it.isNotEmpty() }.map { pctDecode(it) }
      return SmbPath(
        host = hostPort.substringBefore(':'),
        port = hostPort.substringAfter(':', "445").toIntOrNull() ?: 445,
        share = parts.firstOrNull().orEmpty(),
        path = parts.drop(1).joinToString("/"),
      )
    }

    /** Turns what the user typed into an smb:// address: `\\host\share`, `smb://host/share`, or a bare name. */
    fun fromInput(text: String): String? {
      val t = text.trim()
      return when {
        t.startsWith("smb://", ignoreCase = true) -> "smb://" + t.substring(6)
        t.startsWith("\\\\") -> "smb://" + t.removePrefix("\\\\").replace('\\', '/')
        t.isNotEmpty() && !t.contains("://") && !t.contains('/') && !t.contains(' ') -> "smb://$t/"
        else -> null
      }
    }
  }
}

/** Percent-encodes a path part (UTF-8), leaving letters, digits and - . _ ~ as they are. */
fun pctEncode(s: String): String = buildString {
  for (b in s.toByteArray()) {
    val c = b.toInt() and 0xFF
    if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c.toChar() in "-._~") append(c.toChar())
    else append('%').append("%02X".format(c))
  }
}

fun pctDecode(s: String): String {
  val out = ByteArrayOutputStream()
  var i = 0
  while (i < s.length) {
    val c = s[i]
    if (c == '%' && i + 2 < s.length && s.substring(i + 1, i + 3).toIntOrNull(16) != null) {
      out.write(s.substring(i + 1, i + 3).toInt(16)); i += 3
    } else {
      out.write(c.toString().toByteArray()); i++
    }
  }
  return out.toString("UTF-8")
}

/** A file open for reading, read in any order. */
interface RandomFile : Closeable {
  val size: Long

  /** Reads up to [length] bytes at [offset] into [buf]; returns how many, or -1 at the end. */
  fun read(buf: ByteArray, offset: Long, length: Int): Int
}

/** A file open for reading on an SMB share. */
class SmbFile(private val file: com.hierynomus.smbj.share.File) : RandomFile {
  override val size: Long = file.fileInformation.standardInformation.endOfFile
  override fun read(buf: ByteArray, offset: Long, length: Int): Int = if (offset >= size) -1 else file.read(buf, offset, 0, length)
  override fun close() = file.close()
}

/**
 * The SMB client, with one connection and login per computer and user, kept open between uses
 * and made again when it drops.
 */
object Smb {
  private val client by lazy {
    SMBClient(
      SmbConfig.builder()
        // Android has no MD4, which NTLM logins need; BouncyCastle has.
        .withSecurityProvider(BCSecurityProvider())
        .withTimeout(30, TimeUnit.SECONDS)
        .withSoTimeout(60, TimeUnit.SECONDS)
        .build()
    )
  }
  private val sessions = HashMap<String, Session>()
  private val shares = HashMap<String, DiskShare>()

  private fun key(server: Server, p: SmbPath) = "${p.host}:${p.port}|${server.user}"

  /** "DOMAIN\user" or "user"; empty means a guest. */
  private fun auth(server: Server): AuthenticationContext {
    val u = server.user.trim()
    if (u.isEmpty()) return AuthenticationContext.guest()
    val (domain, user) = if ('\\' in u) u.substringBefore('\\') to u.substringAfter('\\') else null to u
    return AuthenticationContext(user, server.pass.toCharArray(), domain)
  }

  @Synchronized
  private fun session(server: Server, p: SmbPath): Session {
    val k = key(server, p)
    sessions[k]?.takeIf { it.connection.isConnected }?.let { return it }
    shares.keys.filter { it.startsWith("$k|") }.forEach { shares.remove(it) }
    val conn = client.connect(p.host, p.port)
    return try {
      conn.authenticate(auth(server)).also { sessions[k] = it }
    } catch (e: Exception) {
      conn.close()
      throw loginError(e)
    }
  }

  @Synchronized
  private fun share(server: Server, p: SmbPath): DiskShare {
    val k = "${key(server, p)}|${p.share}"
    shares[k]?.takeIf { it.isConnected }?.let { return it }
    return (session(server, p).connectShare(p.share) as? DiskShare ?: throw IOException("${p.share} isn't a folder share"))
      .also { shares[k] = it }
  }

  /** A wrong password and a refused guest both mean: ask for a login. */
  private fun loginError(e: Exception): Exception {
    val status = (e as? SMBApiException)?.status ?: (e.cause as? SMBApiException)?.status
    return if (status in setOf(NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_ACCESS_DENIED, NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED) ||
      e.message?.contains("guest", ignoreCase = true) == true
    ) AuthException() else e
  }

  /** Runs [block], once more on a fresh connection if the old one had dropped. */
  private fun <T> withRetry(server: Server, p: SmbPath, block: () -> T): T = try {
    block()
  } catch (e: com.hierynomus.protocol.transport.TransportException) {
    synchronized(this) { sessions.remove(key(server, p)) }
    block()
  } catch (e: SMBApiException) {
    throw loginError(e)
  }

  /** The folder shares of a computer (not the hidden ones ending in $). */
  suspend fun shares(server: Server, uri: String): List<RemoteEntry> = withContext(Dispatchers.IO) {
    val p = SmbPath.parse(uri)
    withRetry(server, p) {
      ServerService(SMBTransportFactories.SRVSVC.getTransport(session(server, p))).shares1
        .filter { (it.type and 0xFFFF) == 0 && !it.netName.endsWith("$") }
        .map { RemoteEntry(it.netName, p.child(it.netName).toString(), true, 0) }
    }
  }

  /** One folder's files and folders; at the top of a computer, its shares. */
  suspend fun list(server: Server, uri: String): List<RemoteEntry> {
    val p = SmbPath.parse(uri)
    if (p.share.isEmpty()) return shares(server, uri)
    return withContext(Dispatchers.IO) {
      withRetry(server, p) {
        share(server, p).list(p.smbPath)
          .filter { it.fileName != "." && it.fileName != ".." }
          .map {
            val dir = it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
            RemoteEntry(it.fileName, p.child(it.fileName).toString(), dir, it.endOfFile)
          }
      }
    }
  }

  /** Opens a file for reading; the caller closes it. */
  fun open(server: Server, uri: String): SmbFile {
    val p = SmbPath.parse(uri)
    return withRetry(server, p) {
      SmbFile(
        share(server, p).openFile(
          p.smbPath, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        )
      )
    }
  }
}
