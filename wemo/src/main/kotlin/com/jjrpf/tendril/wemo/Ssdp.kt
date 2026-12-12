// The search request follows pywemo's ssdp.py (MIT, https://github.com/pywemo/pywemo).
package com.jjrpf.tendril.wemo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI

/** UPnP discovery of Wemo devices on the local network. */
object Ssdp {
    const val MULTICAST_GROUP = "239.255.255.250"
    const val MULTICAST_PORT = 1900

    /** The service every Wemo has, as pywemo searches for. */
    const val WEMO_ST = "urn:Belkin:service:basicevent:1"

    data class Response(val location: String, val usn: String, val st: String, val headers: Map<String, String>) {
        /** The device's UDN, from the USN (`uuid:Socket-1_0-XXXX::urn:...`). */
        val udn: String get() = usn.substringBefore("::")

        val host: String? get() = runCatching { URI(location).host }.getOrNull()
    }

    fun searchRequest(st: String = WEMO_ST, mx: Int = 1): String =
        listOf(
            "M-SEARCH * HTTP/1.1",
            "ST: $st",
            "MX: $mx",
            "MAN: \"ssdp:discover\"",
            "HOST: $MULTICAST_GROUP:$MULTICAST_PORT",
            "",
            "",
        ).joinToString("\r\n")

    /** Parses one reply; null unless it is an HTTP 200 with a LOCATION. */
    fun parseResponse(text: String): Response? {
        val lines = text.split("\r\n", "\n")
        val statusLine = lines.firstOrNull()?.trim() ?: return null
        if (!statusLine.startsWith("HTTP/1.1 200") && !statusLine.startsWith("HTTP/1.0 200")) return null
        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            val i = line.indexOf(':')
            if (i <= 0) continue
            headers[line.substring(0, i).trim().uppercase()] = line.substring(i + 1).trim()
        }
        val location = headers["LOCATION"] ?: return null
        return Response(location, headers["USN"].orEmpty(), headers["ST"].orEmpty(), headers)
    }

    /** Whether a reply is from a Wemo: it answers our ST. Other devices sometimes answer anything. */
    fun isWemo(r: Response): Boolean =
        r.st.equals(WEMO_ST, ignoreCase = true) || r.usn.contains(WEMO_ST, ignoreCase = true)

    /**
     * Sends the search a few times and collects the Wemo replies for [durationMs], one per UDN.
     * On Android, hold a WifiManager.MulticastLock meanwhile.
     */
    suspend fun discover(
        durationMs: Long = 3_000,
        sends: Int = 3,
        st: String = WEMO_ST,
        /** Called on the socket before the first send; Android binds it to the Wi-Fi network here. */
        configure: (DatagramSocket) -> Unit = {},
    ): List<Response> =
        withContext(Dispatchers.IO) {
            val found = LinkedHashMap<String, Response>()
            DatagramSocket().use { socket ->
                configure(socket)
                val group = InetAddress.getByName(MULTICAST_GROUP)
                val request = searchRequest(st).toByteArray(Charsets.US_ASCII)
                val buf = ByteArray(2048)
                val start = System.nanoTime() / 1_000_000
                val sendEvery = durationMs / (sends + 1)
                var sent = 0
                var nextSend = start
                while (true) {
                    val now = System.nanoTime() / 1_000_000
                    if (now - start >= durationMs) break
                    if (sent < sends && now >= nextSend) {
                        socket.send(DatagramPacket(request, request.size, group, MULTICAST_PORT))
                        sent++
                        nextSend = now + sendEvery
                    }
                    val wait = minOf(durationMs - (now - start), if (sent < sends) nextSend - now else Long.MAX_VALUE)
                    socket.soTimeout = wait.coerceIn(1, 1_000).toInt()
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val reply = parseResponse(String(packet.data, 0, packet.length, Charsets.UTF_8)) ?: continue
                    if (!isWemo(reply)) continue
                    found[reply.udn.ifEmpty { reply.location }] = reply
                }
            }
            found.values.toList()
        }
}
