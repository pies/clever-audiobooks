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

/** A WebDAV share, such as the one this project's server/ scripts run on the computer. */
data class Server(val name: String, val baseUrl: String, val user: String, val pass: String)

data class RemoteEntry(val name: String, val url: HttpUrl, val isDir: Boolean, val size: Long)

class AuthException : IOException("Wrong user name or password")

class WebDav(val server: Server) {
  private val auth: String? = server.user.takeIf { it.isNotBlank() }?.let { Credentials.basic(it, server.pass) }

  /** Adds the login, if the share has one. */
  fun Request.Builder.withAuth(): Request.Builder = apply { auth?.let { header("Authorization", it) } }

  private val root: HttpUrl = server.baseUrl.trimEnd('/').plus("/").toHttpUrl()

  fun url(path: String): HttpUrl = root.resolve(path.trimStart('/')) ?: root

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
              out += RemoteEntry(name, url, isDir, size)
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

/** A WebDAV share found on the local network through mDNS. */
data class FoundServer(val name: String, val baseUrl: String)

/** Watches the local network for WebDAV shares (`_webdav._tcp`). */
@Suppress("DEPRECATION")
fun discoverServers(context: Context): Flow<List<FoundServer>> = callbackFlow {
  val nsd = context.getSystemService(NsdManager::class.java)
  val found = linkedMapOf<String, FoundServer>()
  val listener = object : NsdManager.DiscoveryListener {
    override fun onDiscoveryStarted(serviceType: String) {}
    override fun onDiscoveryStopped(serviceType: String) {}
    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
    override fun onServiceLost(info: NsdServiceInfo) {
      found.remove(info.serviceName)
      trySend(found.values.toList())
    }
    override fun onServiceFound(info: NsdServiceInfo) {
      nsd.resolveService(info, object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
        override fun onServiceResolved(info: NsdServiceInfo) {
          val host = info.host ?: return
          // Skip IPv6 link-local and Docker bridge addresses the computer also advertises.
          if (host.hostAddress?.contains(':') == true || host.hostAddress?.startsWith("172.") == true) return
          val path = info.attributes["path"]?.let { String(it) } ?: "/"
          found[info.serviceName] = FoundServer(info.serviceName, "http://${host.hostAddress}:${info.port}$path")
          trySend(found.values.toList())
        }
      })
    }
  }
  nsd.discoverServices("_webdav._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
  awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}
