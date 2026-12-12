// Parts ported from pywemo (MIT, https://github.com/pywemo/pywemo): MetaInfo (pywemo/util.py),
// the ApList parsing in Device._setup (pywemo/ouimeaux_device/__init__.py) and its exceptions.
package com.jjrpf.tendril.wemo

open class WemoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A call could not reach the device, or it answered with something that is not SOAP. */
class ActionException(message: String, cause: Throwable? = null) : WemoException(message, cause)

/** The device answered a call with a SOAP fault. */
class SoapFault(message: String, val detail: String) : WemoException("$message: $detail")

/** The device has no such service or action. */
class UnknownService(message: String) : WemoException(message)

open class SetupException(message: String, cause: Throwable? = null) : WemoException(message, cause)

class ApNotFound(message: String) : SetupException(message)

/** Network status 2: the plug rejected the password, usually because it is under 8 characters. */
class ShortPassword(message: String) : SetupException(message)

/** The output of metainfo.GetMetaInfo: `mac|serial|sku|firmware|apSsid|modelName|...`. */
data class MetaInfo(
    val mac: String,
    val serialNumber: String,
    val deviceSku: String,
    val firmwareVersion: String,
    val accessPointSsid: String,
    val modelName: String,
) {
    companion object {
        fun parse(value: String): MetaInfo {
            if (value.any { it.isISOControl() }) throw SetupException("Invalid characters in MetaInfo")
            val v = value.split("|")
            if (v.size < 6) throw SetupException("Could not unpack MetaInfo: $value")
            return MetaInfo(v[0], v[1], v[2], v[3], v[4], v[5])
        }
    }
}

/** One network the plug can see, from WiFiSetup.GetApList. */
data class AccessPoint(
    val ssid: String,
    val channel: String,
    val signal: Int?,
    /** The whole `auth/encryption` column, e.g. `WPA2PSK/AES`, or `Unknown`. */
    val authString: String,
) {
    val authMode: String get() = authString.substringBefore('/', authString)
    val encryption: String get() = authString.substringAfter('/', "")

    /** Whether [WifiSetup] can join it: open, AES or TKIPAES. WPA3 shows as `Unknown`. */
    val isSupported: Boolean get() = authString != "Unknown" && encryption in SUPPORTED_ENCRYPTIONS

    val isOpen: Boolean get() = encryption == "NONE"

    companion object {
        val SUPPORTED_ENCRYPTIONS = setOf("NONE", "AES", "TKIPAES")

        /**
         * Parses the ApList value: a header line (`Page:1/1/2$`), then one network a line as
         * `ssid|channel|signal|auth/encryption,`. The SSID is everything before the last three
         * columns, so one containing `|` still parses. Hidden networks (empty SSID) are dropped,
         * and a network seen twice keeps its strongest entry.
         */
        fun parseList(apList: String): List<AccessPoint> {
            val byName = LinkedHashMap<String, AccessPoint>()
            for (raw in apList.split("\n").drop(1)) {
                val line = raw.trim().removeSuffix(",").trimEnd()
                if (line.isEmpty() || '|' !in line) continue
                val cols = line.split("|")
                if (cols.size < 4) continue
                val ssid = cols.dropLast(3).joinToString("|")
                if (ssid.isEmpty()) continue
                val ap = AccessPoint(
                    ssid = ssid,
                    channel = cols[cols.size - 3].trim(),
                    signal = cols[cols.size - 2].trim().toIntOrNull(),
                    authString = cols.last().trim(),
                )
                val seen = byName[ssid]
                if (seen == null || (ap.signal ?: -1) > (seen.signal ?: -1)) byName[ssid] = ap
            }
            return byName.values.toList()
        }
    }
}
