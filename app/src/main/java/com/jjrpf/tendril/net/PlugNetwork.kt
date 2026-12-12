package com.jjrpf.tendril.net

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import com.jjrpf.tendril.wemo.HttpTransport
import com.jjrpf.tendril.wemo.OkHttpTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** A plug's own setup network, as seen in a Wi-Fi scan. */
data class PlugAp(val ssid: String, val level: Int)

/**
 * A connection to a plug's setup network, held until [release]. All traffic to the plug goes
 * through [transport], which is bound to that network: it has no internet, and Android would
 * otherwise send the requests over mobile data or the home Wi-Fi.
 */
class JoinedPlugNetwork internal constructor(
    val network: Network,
    val ssid: String?,
    private val connectivity: ConnectivityManager,
    private val callback: ConnectivityManager.NetworkCallback,
) {
    val transport: HttpTransport = OkHttpTransport(
        OkHttpTransport.defaultClient().newBuilder().socketFactory(network.socketFactory).build(),
    )

    private var released = false

    /** Drops the plug's network; Android goes back to the home Wi-Fi. */
    fun release() {
        if (released) return
        released = true
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (_: IllegalArgumentException) {
        }
    }
}

class PlugNetworks(private val context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** The runtime permissions a Wi-Fi scan needs on this Android version. */
    val scanPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(android.Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        }

    /** Scan results need fine location before Android 13; coarse is requested with it, as Android asks. */
    fun canScan(): Boolean = scanPermissions.take(1).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    val isWifiOn: Boolean get() = wifi.isWifiEnabled

    /**
     * Scans for plugs' setup networks (`Wemo.Mini.XXX`, `WeMo.Switch.XXX`, ...). Android limits
     * how often an app may scan; when it refuses, the last results are used.
     */
    @SuppressLint("MissingPermission") // canScan() is checked first
    @Suppress("DEPRECATION") // startScan and ScanResult.SSID: still the only way to list networks
    suspend fun scan(timeoutMs: Long = 8_000): List<PlugAp> {
        if (!canScan()) return emptyList()
        val done = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                done.complete(Unit)
            }
        }
        val appContext = context.applicationContext
        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        try {
            if (wifi.startScan()) withTimeoutOrNull(timeoutMs) { done.await() }
        } finally {
            appContext.unregisterReceiver(receiver)
        }
        return wifi.scanResults
            .map { PlugAp(it.SSID.orEmpty().removeSurrounding("\""), it.level) }
            .filter { isPlugSsid(it.ssid) }
            .groupBy { it.ssid }
            .map { (_, same) -> same.maxBy { it.level } }
            .sortedByDescending { it.level }
    }

    /**
     * Joins a plug's network: [ssid] exactly, or, when null, any network that looks like a
     * plug's (Android then shows its own list to pick from). Android asks the person to confirm.
     * Returns null if it was declined or did not connect within [timeoutMs].
     */
    suspend fun join(ssid: String?, timeoutMs: Long = 60_000): JoinedPlugNetwork? {
        val specifier = WifiNetworkSpecifier.Builder().apply {
            if (ssid != null) setSsid(ssid) else setSsidPattern(PLUG_SSID_PATTERN)
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    private var joined: JoinedPlugNetwork? = null

                    override fun onAvailable(network: Network) {
                        if (joined != null || !cont.isActive) return
                        val info = connectivity.getNetworkCapabilities(network)?.transportInfo as? android.net.wifi.WifiInfo
                        @Suppress("DEPRECATION")
                        val name = info?.ssid?.removeSurrounding("\"")?.takeUnless { it == WifiManager.UNKNOWN_SSID } ?: ssid
                        joined = JoinedPlugNetwork(network, name, connectivity, this)
                        cont.resume(joined)
                    }

                    override fun onUnavailable() {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                cont.invokeOnCancellation {
                    try {
                        connectivity.unregisterNetworkCallback(callback)
                    } catch (_: IllegalArgumentException) {
                    }
                }
                connectivity.requestNetwork(request, callback)
            }
        }
    }

    /**
     * The home Wi-Fi network, if the phone is on one: a Wi-Fi network with internet, which a
     * plug's setup network never has.
     */
    @Suppress("DEPRECATION") // allNetworks: the active network may be mobile data while on Wi-Fi
    fun homeWifi(): Network? {
        fun Network.isHomeWifi(): Boolean {
            val caps = connectivity.getNetworkCapabilities(this) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        connectivity.activeNetwork?.takeIf { it.isHomeWifi() }?.let { return it }
        return connectivity.allNetworks.firstOrNull { it.isHomeWifi() }
    }

    /** Holds a multicast lock while [block] runs: Android drops multicast replies without one. */
    suspend fun <T> withMulticast(block: suspend () -> T): T {
        val lock = wifi.createMulticastLock("tendril-ssdp").apply { setReferenceCounted(false) }
        lock.acquire()
        try {
            return block()
        } finally {
            lock.release()
        }
    }

    companion object {
        /** `Wemo.` or `WeMo.` and anything after: `.` matches one character in a simple glob. */
        val PLUG_SSID_PATTERN = PatternMatcher("We.o\\..*", PatternMatcher.PATTERN_SIMPLE_GLOB)

        fun isPlugSsid(ssid: String): Boolean = ssid.startsWith("wemo.", ignoreCase = true)
    }
}
