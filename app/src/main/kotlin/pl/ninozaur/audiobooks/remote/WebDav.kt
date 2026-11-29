package pl.ninozaur.audiobooks.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Xml
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser

/**
 * A shared folder on the network: WebDAV (`http://…`, such as this project's server/ scripts) or
 * SMB (`smb://host/…`, Windows and macOS file sharing, NAS boxes).
 */
data class Server(val name: String, val baseUrl: String, val user: String, val pass: String, val altUrl: String = "") {
  val isSmb: Boolean get() = baseUrl.startsWith("smb://")

  /** Its addresses: the home one, then the one for away from home (a VPN address), if set. */
  val addresses: List<String> get() = listOf(baseUrl) + listOfNotNull(altUrl.takeIf { it.isNotBlank() })
}

/** A file or folder on a share; [uri] is its full address (http:// or smb://). */
data class RemoteEntry(val name: String, val uri: String, val isDir: Boolean, val size: Long)

class AuthException : IOException("Wrong user name or password")

/** A share's folders, whatever kind of share it is. */
interface RemoteFolders {
  /** The address of the share's top folder. */
  val root: String
  suspend fun list(dir: String): List<RemoteEntry>
}

fun remoteFolders(server: Server): RemoteFolders = if (server.isSmb) SmbFolders(server) else WebDav(server)

class SmbFolders(private val server: Server) : RemoteFolders {
  override val root: String = SmbPath.parse(server.baseUrl).toString()
  override suspend fun list(dir: String) = Smb.list(server, dir)
}

class WebDav(val server: Server) : RemoteFolders {
  private val auth: String? = server.user.takeIf { it.isNotBlank() }?.let { Credentials.basic(it, server.pass) }

  /** Adds the login, if the share has one. */
  fun Request.Builder.withAuth(): Request.Builder = apply { auth?.let { header("Authorization", it) } }

  private val rootUrl: HttpUrl = server.baseUrl.trimEnd('/').plus("/").toHttpUrl()

  fun url(path: String): HttpUrl = rootUrl.resolve(path.trimStart('/')) ?: rootUrl

  override val root: String get() = rootUrl.toString()

  override suspend fun list(dir: String): List<RemoteEntry> = list(dir.toHttpUrl())

  /** Lists one folder. */
  suspend fun list(dir: HttpUrl): List<RemoteEntry> = withContext(Dispatchers.IO) {
    val body =
      """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>"""
    val req = Request.Builder().url(dir).withAuth().header("Depth", "1")
      .method("PROPFIND", body.toRequestBody()).build()
    client.newCall(req).execute().use { resp ->
      if (resp.code == 401) throw AuthException()
      if (resp.code != 207) throw IOException("Server answered ${resp.code}")
      parse(resp.body.string(), dir)
    }
  }

  private fun parse(xml: String, dir: HttpUrl): List<RemoteEntry> {
    val p = Xml.newPullParser()
    p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    p.setInput(xml.reader())
    val out = mutableListOf<RemoteEntry>()
    var href = ""
    var isDir = false
    var size = 0L
    var text = StringBuilder()
    while (p.next() != XmlPullParser.END_DOCUMENT) {
      when (p.eventType) {
        XmlPullParser.START_TAG -> {
          text = StringBuilder()
          when (p.name) {
            "response" -> { href = ""; isDir = false; size = 0 }
            "collection" -> isDir = true
          }
        }
        XmlPullParser.TEXT -> text.append(p.text)
        XmlPullParser.END_TAG -> when (p.name) {
          "href" -> href = text.toString().trim()
          "getcontentlength" -> size = text.toString().trim().toLongOrNull() ?: 0
          "response" -> {
            val url = dir.resolve(href) ?: continue
            if (url.encodedPath.trimEnd('/') != dir.encodedPath.trimEnd('/')) {
              val name = URLDecoder.decode(url.encodedPath.trimEnd('/').substringAfterLast('/'), "UTF-8")
              out += RemoteEntry(name, url.toString(), isDir, size)
            }
          }
        }
      }
    }
    return out
  }

  companion object {
    val client: OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .build()
  }
}

/** A share found on the local network through mDNS. */
data class FoundServer(val name: String, val baseUrl: String)

/**
 * Watches the local network for shares: WebDAV (`_webdav._tcp`) and SMB (`_smb._tcp`, which
 * macOS, NAS boxes and Samba announce; Windows doesn't, so a Windows PC is added by its name).
 */
@Suppress("DEPRECATION")
fun discoverServers(context: Context): Flow<List<FoundServer>> = callbackFlow {
  val nsd = context.getSystemService(NsdManager::class.java)
  val found = linkedMapOf<String, FoundServer>()
  fun watch(type: String, address: (host: String, info: NsdServiceInfo) -> String) = object : NsdManager.DiscoveryListener {
    override fun onDiscoveryStarted(serviceType: String) {}
    override fun onDiscoveryStopped(serviceType: String) {}
    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
    override fun onServiceLost(info: NsdServiceInfo) {
      found.remove("$type/${info.serviceName}")
      trySend(found.values.toList())
    }
    override fun onServiceFound(info: NsdServiceInfo) {
      nsd.resolveService(info, object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
        override fun onServiceResolved(info: NsdServiceInfo) {
          val host = info.host?.hostAddress ?: return
          // Skip IPv6 link-local and Docker bridge addresses the computer also advertises.
          if (host.contains(':') || host.startsWith("172.")) return
          found["$type/${info.serviceName}"] = FoundServer(info.serviceName, address(host, info))
          trySend(found.values.toList())
        }
      })
    }
  }
  val webdav = watch("_webdav._tcp") { host, info ->
    "http://$host:${info.port}" + (info.attributes["path"]?.let { String(it) } ?: "/")
  }
  val smb = watch("_smb._tcp") { host, info -> if (info.port == 445 || info.port <= 0) "smb://$host/" else "smb://$host:${info.port}/" }
  nsd.discoverServices("_webdav._tcp", NsdManager.PROTOCOL_DNS_SD, webdav)
  nsd.discoverServices("_smb._tcp", NsdManager.PROTOCOL_DNS_SD, smb)
  awaitClose {
    runCatching { nsd.stopServiceDiscovery(webdav) }
    runCatching { nsd.stopServiceDiscovery(smb) }
  }
}
