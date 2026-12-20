package pl.ninozaur.audiobooks.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.library.LibraryScanWorker
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Whether the app must still be allowed to reach the home network (Android 17 asks): only once
 * there are shares. A share screen asks as it opens; shares that come in with an imported backup
 * are asked for when the app starts or the guide ends.
 */
fun Context.needsLanAccess(): Boolean = Build.VERSION.SDK_INT >= 37 &&
  app.settings.servers.isNotEmpty() &&
  checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

/** Allowed to reach the home network just now: the shares are checked, and scanned, at once. */
fun Context.lanAllowed() {
  Trail.i("Shares", "Local network allowed")
  Shares.recheck()
  LibraryScanWorker.start(this)
}

/**
 * Which shares can be reached right now, by which address. Each address is tried with a quick
 * connection (2 s) when the app starts and whenever the network changes, so books on a share that
 * is off, or out of reach away from home, show as such, and a share's away-from-home address
 * (a VPN one) is used when its home one doesn't answer.
 */
object Shares {
  private const val TAG = "Shares"

  /** Address → reachable. An address not checked yet is taken as reachable. */
  private val _reachable = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  val reachable: StateFlow<Map<String, Boolean>> = _reachable

  @Volatile var servers: () -> List<Server> = { emptyList() }

  /** When the shares were last checked (0: not yet). */
  @Volatile var checkedAt = 0L
    private set

  /** For tests: what answers. */
  internal fun setReachable(map: Map<String, Boolean>) { _reachable.value = map }

  private var scope: CoroutineScope? = null
  private var pending: Job? = null

  /** Starts watching the network; checks now and after every change. */
  fun start(context: Context, scope: CoroutineScope) {
    this.scope = scope
    context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) = recheck()
      override fun onLost(network: Network) = recheck()
      override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = recheck()
    })
    recheck()
  }

  /** Checks again soon, once the network has settled (changes come in bursts). */
  fun recheck() {
    val s = scope ?: return
    pending?.cancel()
    pending = s.launch { delay(1_500); check() }
  }

  /** Checks every address of every share now. */
  suspend fun check() = withContext(Dispatchers.IO) {
    val addresses = servers().flatMap { it.addresses }.distinct()
    val results = addresses.map { a -> async { a to probe(a) } }.awaitAll().toMap()
    _reachable.value = results
    checkedAt = System.currentTimeMillis()
    Trail.i(TAG, results.entries.joinToString { "${it.key.substringAfter("://").substringBefore('/')}: ${if (it.value) "up" else "down"}" })
  }

  /** Waits for the first check, if there hasn't been one yet (2 s at most). */
  suspend fun checked() {
    if (_reachable.value.isEmpty() && servers().isNotEmpty()) check()
  }

  /** About to play [uri]: makes sure what's known of its share is true now (a share that answers says so at once). */
  suspend fun confirm(uri: String) {
    val server = serverFor(uri) ?: return
    val base = server.addresses.firstOrNull { addressFor(uri).startsWith(it.trimEnd('/')) }
    if (base != null && _reachable.value[base] == true && withContext(Dispatchers.IO) { probe(base) }) return
    check()
  }

  /** Whether the very address [uri] is on answers (its share may still answer at its other one). */
  fun answers(uri: String): Boolean =
    serverFor(uri)?.addresses?.filter { uri.startsWith(it.trimEnd('/')) }?.maxByOrNull { it.length }?.let(::isUp) ?: true

  private fun isUp(address: String) = _reachable.value[address] ?: true

  /** Whether a share (by either address) answers. */
  fun isReachable(server: Server) = server.addresses.any(::isUp)

  /** Whether the share holding [uri] answers; true for anything not on a share. */
  fun isReachable(uri: String): Boolean = serverFor(uri)?.let(::isReachable) ?: true

  /**
   * The address to use for [uri] now: as it is while its share's home address answers (or nothing
   * is known yet), on the away-from-home address when only that one does.
   */
  fun addressFor(uri: String): String {
    val server = serverFor(uri) ?: return uri
    val base = server.addresses.firstOrNull { uri.startsWith(it.trimEnd('/')) } ?: return uri
    if (isUp(base)) return uri
    val other = server.addresses.firstOrNull { it != base && isUp(it) } ?: return uri
    return other.trimEnd('/') + uri.removePrefix(base.trimEnd('/'))
  }

  fun serverFor(uri: String): Server? =
    servers().mapNotNull { s -> s.addresses.filter { uri.startsWith(it.trimEnd('/')) }.maxOfOrNull { it.length }?.let { s to it } }
      .maxByOrNull { it.second }?.first

  /** A quick connection to the address's host and port. */
  private fun probe(address: String): Boolean {
    val hostPort = address.substringAfter("://").substringBefore('/')
    val host = hostPort.substringBefore(':')
    val port = hostPort.substringAfter(':', "").toIntOrNull()
      ?: if (address.startsWith("smb://")) 445 else if (address.startsWith("https")) 443 else 80
    return runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 2_000) }; true }.getOrDefault(false)
  }
}
