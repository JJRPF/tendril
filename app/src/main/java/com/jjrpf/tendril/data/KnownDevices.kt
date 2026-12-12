package com.jjrpf.tendril.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A plug seen before: where it was, so it can be found again when discovery misses it. */
data class KnownDevice(val udn: String, val name: String, val host: String, val port: Int)

/** Plugs seen on the home network, kept on the phone only. */
class KnownDevices(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("known_devices", Context.MODE_PRIVATE)

    fun all(): List<KnownDevice> = try {
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            KnownDevice(o.getString("udn"), o.optString("name"), o.getString("host"), o.getInt("port"))
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun put(device: KnownDevice) = save(all().filter { it.udn != device.udn } + device)

    fun remove(udn: String) = save(all().filter { it.udn != udn })

    private fun save(list: List<KnownDevice>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("udn", it.udn).put("name", it.name).put("host", it.host).put("port", it.port))
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "devices"
    }
}
