// A port of pywemo's Device.setup / Device._setup
// (pywemo/ouimeaux_device/__init__.py, MIT, https://github.com/pywemo/pywemo), which follows
// Vadim Kantorov's wemosetup (https://github.com/vadimkantorov/wemosetup). The timing and retry
// logic is pywemo's: ConnectHomeNetwork sent twice per attempt, a quick first status check, then
// polling until a final status or the timeout, a few more seconds on status 3, then CloseSetup.
package com.jjrpf.tendril.wemo

import kotlinx.coroutines.CancellationException

/** Time, so the setup's waits can be tested without waiting. */
interface Clock {
    fun nowMs(): Long

    suspend fun sleep(ms: Long)

    object System : Clock {
        override fun nowMs() = java.lang.System.nanoTime() / 1_000_000

        override suspend fun sleep(ms: Long) = kotlinx.coroutines.delay(ms)
    }
}

/** GetNetworkStatus values. */
object NetworkStatus {
    const val TRYING = "0"
    const val CONNECTED = "1"
    const val BAD_PASSWORD = "2"
    const val HANDSHAKE = "3"
}

data class SetupOptions(
    /** Per attempt; at least 20 s, since plugs often take 10 to 15 s to connect. */
    val timeoutMs: Long = 20_000,
    /** Attempts, each sending ConnectHomeNetwork twice. pywemo defaults to 1; more succeed more often. */
    val attempts: Int = 2,
    val statusDelayMs: Long = 1_000,
    /** Overrides [WifiCrypto.detectMethod]; leave null. */
    val encryptMethod: EncryptMethod? = null,
    /** Overrides [WifiCrypto.defaultAddLengths]; leave null. */
    val addLengths: Boolean? = null,
)

sealed interface SetupProgress {
    data class Sending(val attempt: Int) : SetupProgress

    data class Status(val status: String, val attempt: Int, val elapsedMs: Long) : SetupProgress

    data object Closing : SetupProgress
}

data class SetupResult(
    val status: String,
    val closeStatus: String,
    val attempts: Int,
    val method: EncryptMethod?,
) {
    /** Connected, and CloseSetup said so too. With [status] 1 alone it most likely worked. */
    val confirmed: Boolean get() = status == NetworkStatus.CONNECTED && closeStatus == "success"
}

/** The password, encrypted the way [device] needs it, and the method chosen. */
data class EncryptedPassword(val value: String, val method: EncryptMethod?)

class WifiSetup(
    private val device: SetupActions,
    private val clock: Clock = Clock.System,
) {
    /** The networks the plug can see. */
    suspend fun scan(): List<AccessPoint> = AccessPoint.parseList(device.getApList())

    /** Encrypts [password] for [ap] with the device's key material; empty for an open network. */
    suspend fun encrypt(ap: AccessPoint, password: String, options: SetupOptions = SetupOptions()): EncryptedPassword {
        if (ap.isOpen) return EncryptedPassword("", null)
        val meta = MetaInfo.parse(device.getMetaInfo())
        val method = options.encryptMethod ?: WifiCrypto.detectMethod(device.description.config)
        val addLengths = options.addLengths ?: WifiCrypto.defaultAddLengths(method)
        return EncryptedPassword(WifiCrypto.encryptAes128(password, meta, method, addLengths), method)
    }

    /**
     * Connects the plug to [ap]. Returns when the plug reports it connected; throws
     * [ShortPassword] for status 2 and [SetupException] when it did not connect.
     */
    suspend fun connect(
        ap: AccessPoint,
        password: String,
        options: SetupOptions = SetupOptions(),
        onProgress: (SetupProgress) -> Unit = {},
    ): SetupResult {
        if (ap.authString == "Unknown") {
            throw SetupException("The plug reports ${ap.ssid} with an unknown security mode, which may be one it cannot join (such as WPA3)")
        }
        if (ap.encryption !in AccessPoint.SUPPORTED_ENCRYPTIONS) {
            throw SetupException("${ap.ssid} uses ${ap.encryption} encryption; supported are ${AccessPoint.SUPPORTED_ENCRYPTIONS.joinToString()}")
        }
        val timeout = maxOf(options.timeoutMs, 20_000)
        val statusDelay = minOf(options.statusDelayMs, timeout / 2)
        val attempts = maxOf(1, options.attempts)

        val auth = if (ap.isOpen) "OPEN" else ap.authMode
        val encrypted = encrypt(ap, password, options)

        var status = ""
        var attemptsMade = 0
        val start = clock.nowMs()
        for (attempt in 1..attempts) {
            attemptsMade = attempt
            onProgress(SetupProgress.Sending(attempt))
            // pywemo: "success rate is much higher if the ConnectHomeNetwork command is sent twice".
            for (send in 0 until 2) {
                device.connectHomeNetwork(ap.ssid, auth, encrypted.value, ap.encryption, ap.channel)
                if (send == 0) clock.sleep(100)
            }
            val attemptStart = clock.nowMs()
            clock.sleep(minOf(500, statusDelay / 3))
            status = pollStatus(status)
            onProgress(SetupProgress.Status(status, attempt, clock.nowMs() - start))
            while (clock.nowMs() - attemptStart < timeout && status !in FINAL) {
                clock.sleep(statusDelay)
                status = pollStatus(status)
                onProgress(SetupProgress.Status(status, attempt, clock.nowMs() - start))
            }
            if (status in FINAL) break
        }
        // Status 3 usually comes just before 1: give it a few more seconds.
        if (status == NetworkStatus.HANDSHAKE) {
            var loops = 3
            while (loops > 0 && status !in FINAL) {
                clock.sleep(statusDelay)
                status = pollStatus(status)
                onProgress(SetupProgress.Status(status, attemptsMade, clock.nowMs() - start))
                loops--
            }
        }

        onProgress(SetupProgress.Closing)
        val closeStatus = try {
            device.closeSetup()
        } catch (e: CancellationException) {
            throw e
        } catch (e: WemoException) {
            // Missing on some firmware, which may still have worked. pywemo catches only a missing
            // action or a fault; when the plug has just joined the home network and dropped its own,
            // the call cannot get through either, so that is treated the same way.
            "CloseSetup not available"
        }

        when {
            status == NetworkStatus.BAD_PASSWORD ->
                throw ShortPassword("The plug rejected the password (Wemo needs at least 8 characters)")
            status == NetworkStatus.CONNECTED -> {
                if (closeStatus == "success") {
                    try {
                        device.setSetupDoneStatus()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: WemoException) {
                        // Not every device has it.
                    }
                }
                return SetupResult(status, closeStatus, attemptsMade, encrypted.method)
            }
            status == NetworkStatus.HANDSHAKE -> throw SetupException(
                "The plug did not finish connecting to ${ap.ssid}, but it reported status 3, which usually comes " +
                    "just before success: it may still connect shortly. Otherwise try again.",
            )
            else -> throw SetupException(
                "The plug did not connect to ${ap.ssid}. The password may be wrong, or this firmware may not " +
                    "accept setup this way. Try again.",
            )
        }
    }

    /**
     * One GetNetworkStatus. The plug's own network can drop for a moment while it joins the
     * home network, so a failed call keeps the [previous] status and polling goes on until the
     * timeout (pywemo would give up after its retries).
     */
    private suspend fun pollStatus(previous: String): String = try {
        device.getNetworkStatus()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ActionException) {
        previous
    }

    companion object {
        private val FINAL = setOf(NetworkStatus.CONNECTED, NetworkStatus.BAD_PASSWORD)

        /** Picks [ssid] from the plug's list, as pywemo does; throws [ApNotFound] if it is not there. */
        fun select(aps: List<AccessPoint>, ssid: String): AccessPoint =
            aps.firstOrNull { it.ssid == ssid } ?: throw ApNotFound("The plug cannot see $ssid. Try again.")
    }
}
