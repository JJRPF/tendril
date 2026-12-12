// Calls and their arguments follow pywemo (MIT, https://github.com/pywemo/pywemo):
// pywemo/ouimeaux_device/__init__.py (probe_wemo, Device.reset), switch.py (set_state) and
// api/service.py (Action, its timeouts and retries).
package com.jjrpf.tendril.wemo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.URI

/** The calls Wi-Fi setup makes, so [WifiSetup] can be tested without a device. */
interface SetupActions {
    val description: DeviceDescription

    suspend fun getApList(): String

    suspend fun getMetaInfo(): String

    suspend fun connectHomeNetwork(ssid: String, auth: String, password: String, encrypt: String, channel: String): Map<String, String>

    suspend fun getNetworkStatus(): String

    /** CloseSetup's `status`; throws [UnknownService] or [SoapFault] where the firmware lacks it. */
    suspend fun closeSetup(): String

    suspend fun setSetupDoneStatus()
}

/** What [WemoDevice.reset] clears; the codes are basicevent.ReSetup's. */
enum class ResetKind(val code: Int) {
    /** Name, icon and rules ("Clear Personalized Info"). */
    DATA(1),

    /** Wi-Fi settings only ("Change Wi-Fi"): the plug opens its setup network again. */
    WIFI(5),

    /** Both: a factory restore. */
    FACTORY(2),
}

/** One Wemo device at [baseUrl] (`http://host:port`), described by its setup.xml. */
class WemoDevice(
    val baseUrl: String,
    override val description: DeviceDescription,
    private val transport: HttpTransport,
) : SetupActions {
    val host: String get() = URI(baseUrl).host
    val port: Int get() = URI(baseUrl).port

    /**
     * Calls [action] on [service] and returns its output arguments. A failure to reach the device
     * is retried ([attempts] in all, as pywemo does); a SOAP fault is not.
     */
    suspend fun call(
        service: String,
        action: String,
        args: List<Pair<String, String>> = emptyList(),
        timeoutMs: Long = TIMEOUTS[action] ?: DEFAULT_TIMEOUT_MS,
        attempts: Int = 3,
    ): Map<String, String> {
        val svc = description.service(service) ?: throw UnknownService("${description.friendlyName} has no $service service")
        val url = resolve(svc.controlUrl)
        // The body sets Content-Type (text/xml).
        val headers = mapOf("SOAPACTION" to Soap.soapAction(svc.serviceType, action))
        val body = Soap.envelope(svc.serviceType, action, args)
        var last: Exception? = null
        repeat(attempts) { attempt ->
            val result = try {
                transport.post(url, headers, body, timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                last = e
                if (attempt < attempts - 1) delay(RETRY_DELAY_MS)
                return@repeat
            }
            try {
                return Soap.parseResponse(result.body, "$service.$action")
            } catch (e: ActionException) {
                // Not SOAP at all: a 404 means the action does not exist on this firmware.
                if (result.code == 404) throw UnknownService("$service.$action is not available (HTTP 404)")
                throw ActionException("$service.$action: HTTP ${result.code}", e)
            }
        }
        throw ActionException("Could not reach ${description.friendlyName} at $baseUrl ($service.$action)", last)
    }

    private fun resolve(path: String): String =
        if (path.startsWith("http://") || path.startsWith("https://")) path
        else baseUrl.trimEnd('/') + "/" + path.trimStart('/')

    // --- Home control ---

    /** 1 on, 0 off (BinaryState can be `1|...` on some devices; the first field is the state). */
    suspend fun getBinaryState(): Int =
        call("basicevent", "GetBinaryState")["BinaryState"].parseState()

    /** Sets the state and returns what the device reports back. */
    suspend fun setBinaryState(on: Boolean): Int {
        val out = call("basicevent", "SetBinaryState", listOf("BinaryState" to if (on) "1" else "0"))
        // Some firmware answers "Error" when the state is already the one asked for.
        return out["BinaryState"]?.takeIf { it != "Error" }.parseState(default = if (on) 1 else 0)
    }

    suspend fun changeFriendlyName(name: String) {
        call("basicevent", "ChangeFriendlyName", listOf("FriendlyName" to name))
    }

    /** Returns ReSetup's `Reset` value: `success`, or `reset_remote` on some units, which still worked. */
    suspend fun reset(kind: ResetKind): String =
        call("basicevent", "ReSetup", listOf("Reset" to kind.code.toString()))["Reset"]?.trim()?.lowercase() ?: "unknown"

    // --- Setup, over the plug's own network ---

    override suspend fun getApList(): String =
        call("WiFiSetup", "GetApList")["ApList"] ?: throw SetupException("GetApList returned no ApList")

    override suspend fun getMetaInfo(): String =
        call("metainfo", "GetMetaInfo")["MetaInfo"] ?: throw SetupException("GetMetaInfo returned no MetaInfo")

    override suspend fun connectHomeNetwork(ssid: String, auth: String, password: String, encrypt: String, channel: String) =
        call(
            "WiFiSetup",
            "ConnectHomeNetwork",
            listOf("ssid" to ssid, "auth" to auth, "password" to password, "encrypt" to encrypt, "channel" to channel),
        )

    override suspend fun getNetworkStatus(): String =
        call("WiFiSetup", "GetNetworkStatus")["NetworkStatus"]?.trim() ?: ""

    override suspend fun closeSetup(): String =
        call("WiFiSetup", "CloseSetup")["status"]?.trim() ?: "unknown"

    override suspend fun setSetupDoneStatus() {
        call("basicevent", "SetSetupDoneStatus")
    }

    override fun toString() = "WemoDevice(${description.friendlyName} at $baseUrl)"

    companion object {
        const val DEFAULT_TIMEOUT_MS = 10_000L
        private const val RETRY_DELAY_MS = 500L
        private val TIMEOUTS = mapOf("GetApList" to 10_000L)

        /** The address a plug has on its own setup network. */
        const val SETUP_HOST = "10.22.22.1"

        /** pywemo's order: the most common port first. */
        val PROBE_PORTS = listOf(49153, 49152, 49154, 49151, 49155, 49156, 49157, 49158, 49159)

        /** On its own network the plug usually serves on 49152, then 49153 and up. */
        val SETUP_PORTS = listOf(49152, 49153, 49154, 49155, 49156, 49157, 49158, 49159, 49151)

        /** Fetches and parses [setupUrl] (`http://host:port/setup.xml`). */
        suspend fun connect(setupUrl: String, transport: HttpTransport, timeoutMs: Long = DEFAULT_TIMEOUT_MS): WemoDevice {
            val result = try {
                transport.get(setupUrl, timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                throw ActionException("Could not fetch $setupUrl", e)
            } catch (e: RuntimeException) {
                // e.g. a SecurityException or an illegal-state error from the HTTP stack
                throw ActionException("Could not fetch $setupUrl", e)
            }
            if (result.code != 200) throw ActionException("$setupUrl: HTTP ${result.code}")
            val uri = URI(setupUrl)
            return WemoDevice("http://${uri.host}:${uri.port}", DeviceDescription.parse(result.body), transport)
        }

        /**
         * Finds the port [host] serves setup.xml on, trying [ports] in order, and returns the
         * device, or null. With [matchUdn], a different device on that host is skipped.
         */
        suspend fun probe(
            host: String,
            transport: HttpTransport,
            ports: List<Int> = PROBE_PORTS,
            matchUdn: String? = null,
            timeoutMs: Long = 3_000,
            /** Told why each port failed, for diagnostics. */
            onFailure: (port: Int, error: Exception) -> Unit = { _, _ -> },
        ): WemoDevice? {
            for (port in ports) {
                val device = try {
                    connect("http://$host:$port/setup.xml", transport, timeoutMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: WemoException) {
                    onFailure(port, e)
                    continue
                }
                if (matchUdn != null && device.description.udn != matchUdn) continue
                return device
            }
            return null
        }

        private fun String?.parseState(default: Int = 0): Int =
            this?.substringBefore('|')?.trim()?.toIntOrNull() ?: default
    }
}
