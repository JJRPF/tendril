package com.jjrpf.tendril.wemo

import org.yaml.snakeyaml.Yaml

/**
 * pywemo's recorded device traffic (vcrpy cassettes, copied unchanged into
 * src/test/resources/pywemo-vcr from pywemo's tests/vcr; pywemo is MIT, see LICENSE-pywemo there).
 */
object Vcr {
    data class Interaction(
        val method: String,
        val uri: String,
        val requestHeaders: Map<String, List<String>>,
        val requestBody: String?,
        val status: Int,
        val responseBody: String,
    )

    @Suppress("UNCHECKED_CAST")
    fun load(name: String): List<Interaction> {
        val text = Vcr::class.java.getResource("/pywemo-vcr/$name")!!.readText()
        val doc = Yaml().load<Map<String, Any>>(text)
        return (doc["interactions"] as List<Map<String, Any>>).map { i ->
            val req = i["request"] as Map<String, Any?>
            val res = i["response"] as Map<String, Any?>
            Interaction(
                method = req["method"] as String,
                uri = req["uri"] as String,
                requestHeaders = (req["headers"] as Map<String, List<String>>?).orEmpty(),
                requestBody = req["body"] as String?,
                status = (res["status"] as Map<String, Any>)["code"] as Int,
                responseBody = ((res["body"] as Map<String, Any?>)["string"] as String?).orEmpty(),
            )
        }
    }

    /** The recorded setup.xml body of a device cassette. */
    fun setupXml(name: String): String = load(name).first { it.uri.endsWith("/setup.xml") }.responseBody
}

/** Replays cassettes: each request must match a recorded one (method, URL and, for POST, SOAP action). */
class VcrTransport(vararg cassettes: String) : HttpTransport {
    private val interactions = cassettes.flatMap { Vcr.load(it) }.toMutableList()
    val requests = mutableListOf<Pair<String, String?>>()

    override suspend fun get(url: String, timeoutMs: Long): HttpResult {
        requests += url to null
        val i = interactions.firstOrNull { it.method == "GET" && it.uri == url }
            ?: return HttpResult(404, "")
        return HttpResult(i.status, i.responseBody)
    }

    override suspend fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Long): HttpResult {
        requests += url to body
        val action = headers["SOAPACTION"]
        val i = interactions.firstOrNull {
            it.method == "POST" && it.uri == url && it.requestHeaders["SOAPACTION"]?.firstOrNull() == action
        } ?: throw java.io.IOException("No recorded interaction for POST $url $action")
        interactions.remove(i)
        return HttpResult(i.status, i.responseBody)
    }
}
