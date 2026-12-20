package pl.ninozaur.audiobooks.report

import android.Manifest
import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import androidx.core.app.NotificationManagerCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.Trail
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.needsAccess
import pl.ninozaur.audiobooks.playback.PlaybackService
import pl.ninozaur.audiobooks.remote.Shares
import pl.ninozaur.audiobooks.sync.Sync
import java.io.File

/**
 * The app as it is when a bug report is sent: the player, the network and shares, background work,
 * Android's limits on the app, sync and storage. (Folder access goes with the settings, the time
 * zone with the app and phone.) Each part is read on
 * its own, so one that fails says why instead of losing the rest.
 */
object Diagnostics {
  suspend fun state(context: Context): JSONObject {
    val out = JSONObject()
    suspend fun part(name: String, read: suspend () -> Any?) {
      out.put(name, runCatching { read() }.getOrElse { "can't read: $it" })
    }
    part("player") { withContext(Dispatchers.Main) { PlaybackService.snapshot?.invoke() ?: "the player isn't running" } }
    part("network") { network(context) }
    part("shares") { shares(context) }
    part("work") { work(context) }
    part("battery") { battery(context) }
    part("sync") { Sync.describe(context) }
    part("storage") { storage(context) }
    return out
  }

  private fun network(context: Context): JSONObject {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    fun describe(n: Network): JSONObject {
      val c = cm.getNetworkCapabilities(n) ?: return JSONObject().put("capabilities", "none")
      val kinds = listOf(
        NetworkCapabilities.TRANSPORT_WIFI to "wifi", NetworkCapabilities.TRANSPORT_CELLULAR to "mobile",
        NetworkCapabilities.TRANSPORT_VPN to "vpn", NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet",
        NetworkCapabilities.TRANSPORT_BLUETOOTH to "bluetooth",
      ).filter { c.hasTransport(it.first) }.map { it.second }
      return JSONObject().put("kinds", JSONArray(kinds))
        .put("internet", c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        .put("validated", c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        .put("metered", !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }
    @Suppress("DEPRECATION")
    val all = cm.allNetworks
    return JSONObject()
      .put("active", cm.activeNetwork?.let(::describe) ?: "none")
      .put("all", JSONArray(all.map(::describe)))
      .put("dataSaver", cm.restrictBackgroundStatus)
  }

  private fun shares(context: Context): JSONObject = JSONObject()
    .put("checkedAt", Shares.checkedAt)
    // Android 17: without it, every share looks down.
    .put("localNetworkAllowed", if (Build.VERSION.SDK_INT >= 37) context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED else "not asked before Android 17")
    .put("addresses", JSONArray(Shares.reachable.value.map { (address, up) -> JSONObject().put("address", Trail.scrub(address)).put("answers", up) }))

  private suspend fun work(context: Context): JSONArray = withContext(Dispatchers.IO) {
    val infos = WorkManager.getInstance(context).getWorkInfos(WorkQuery.fromStates(WorkInfo.State.entries)).get()
    JSONArray(infos.sortedBy { it.tags.sorted().joinToString() }.map { w ->
      JSONObject()
        .put("tags", JSONArray(w.tags.filterNot { it.startsWith("pl.ninozaur") }.ifEmpty { w.tags }.sorted()))
        .put("state", w.state.name).put("attempts", w.runAttemptCount)
        .put("nextRunAt", w.nextScheduleTimeMillis.takeIf { it != Long.MAX_VALUE })
        .put("everyMs", w.periodicityInfo?.repeatIntervalMillis)
        .put("stopReason", w.stopReason)
        .put("needs", w.constraints.let { c ->
          listOfNotNull(
            c.requiredNetworkType.name.takeIf { it != "NOT_REQUIRED" },
            "charging".takeIf { c.requiresCharging() }, "battery not low".takeIf { c.requiresBatteryNotLow() },
            "idle".takeIf { c.requiresDeviceIdle() }, "storage not low".takeIf { c.requiresStorageNotLow() },
          ).joinToString()
        })
    })
  }

  /** What Android lets the app do in the background. */
  private fun battery(context: Context): JSONObject {
    val pm = context.getSystemService(PowerManager::class.java)
    val am = context.getSystemService(ActivityManager::class.java)
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = battery?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) }
    return JSONObject()
      .put("ignoringOptimisation", pm.isIgnoringBatteryOptimizations(context.packageName))
      .put("powerSaver", pm.isPowerSaveMode).put("deviceIdle", pm.isDeviceIdleMode)
      .put("level", level).put("charging", battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 })
      .apply {
        if (Build.VERSION.SDK_INT >= 28) {
          put("backgroundRestricted", am.isBackgroundRestricted)
          val bucket = context.getSystemService(UsageStatsManager::class.java).appStandbyBucket
          put("standbyBucket", when (bucket) {
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"; UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working set"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"; UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "restricted"; else -> "$bucket"
          })
        }
      }
      .put("notificationsAllowed", NotificationManagerCompat.from(context).areNotificationsEnabled())
  }

  /** Which library folders the app can still read (phone folders lose access after a restore). */
  fun folders(context: Context): JSONArray =
    JSONArray(context.app.settings.sources.map { s ->
      JSONObject().put("name", s.name).put("uri", Trail.scrub(s.uri)).put("kind", if (s.isRemote) "share" else "phone")
        .apply { if (!s.isRemote) put("readable", !context.needsAccess(s)) else put("reachable", Shares.isReachable(s.uri)) }
    })

  private fun storage(context: Context): JSONObject {
    fun size(f: File): Long = if (f.isDirectory) f.listFiles()?.sumOf(::size) ?: 0 else f.length()
    val books = context.app.downloads.booksDir
    return JSONObject()
      .put("freeBytes", runCatching { StatFs(books.path).availableBytes }.getOrNull())
      .put("downloadsBytes", size(books))
      .put("databaseBytes", context.getDatabasePath("audiobooks.db").length())
      .put("activityLogBytes", size(File(context.filesDir, "trail")))
      .put("appFilesBytes", size(context.filesDir))
  }

  /**
   * Android's own log of this app (the app's process only, which is all an app may read): what
   * the libraries it uses say, which the activity log doesn't hold. The newest [lines].
   */
  fun logcat(lines: Int = 5_000): String = runCatching {
    val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "$lines", "--pid", "${Process.myPid()}")
      .redirectErrorStream(true).start()
    p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }
  }.map { Trail.scrub(it) }.getOrElse { "can't read: $it" }
}
