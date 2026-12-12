package com.jjrpf.tendril.net

import android.net.Network
import com.jjrpf.tendril.wemo.HttpResult
import com.jjrpf.tendril.wemo.HttpTransport
import com.jjrpf.tendril.wemo.OkHttpTransport
import java.io.IOException

/**
 * HTTP bound to [network], falling back to the app's default routing when Android refuses
 * the binding. Android refuses it (EPERM) while a VPN that does not allow bypassing is on,
 * such as Tailscale: apps may then use no network except through the VPN.
 */
class BoundTransport(private val network: Network, private val label: String) : HttpTransport {
    private val bound = OkHttpTransport(OkHttpTransport.defaultClient().newBuilder().socketFactory(network.socketFactory).build())
    private val plain = OkHttpTransport()

    /** Set once Android refused to bind a socket to [network]. */
    @Volatile
    var bindRefused = false
        private set

    override suspend fun get(url: String, timeoutMs: Long): HttpResult = run { it.get(url, timeoutMs) }

    override suspend fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Long): HttpResult =
        run { it.post(url, headers, body, timeoutMs) }

    private suspend fun run(call: suspend (HttpTransport) -> HttpResult): HttpResult {
        if (!bindRefused) {
            try {
                return call(bound)
            } catch (e: IOException) {
                if (!isBindRefused(e)) throw e
                bindRefused = true
                Diag.log("Android refused to send through $label ($network): ${e.message}. A VPN that does not allow bypassing blocks this; trying the default route instead.")
            }
        }
        return call(plain)
    }

    companion object {
        fun isBindRefused(e: Throwable): Boolean =
            generateSequence(e) { it.cause }.any { it.message?.contains("Binding socket to network") == true && it.message?.contains("EPERM") == true }
    }
}
