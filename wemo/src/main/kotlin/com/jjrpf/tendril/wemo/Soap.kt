// The request format and response handling follow pywemo's Action
// (pywemo/ouimeaux_device/api/service.py, MIT, https://github.com/pywemo/pywemo).
package com.jjrpf.tendril.wemo

import org.w3c.dom.Element

object Soap {
    private const val ENVELOPE_NS = "http://schemas.xmlsoap.org/soap/envelope/"

    fun soapAction(serviceType: String, action: String) = "\"$serviceType#$action\""

    /**
     * The request body, as pywemo sends it. Arguments are XML-escaped (pywemo sends them raw),
     * so a network name with `&` or `<` still makes a valid request.
     */
    fun envelope(serviceType: String, action: String, args: List<Pair<String, String>>): String {
        val argList = args.joinToString("\n") { (k, v) -> "<$k>${Xml.escape(v)}</$k>" }
        return """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body>
<u:$action xmlns:u="$serviceType">
$argList
</u:$action>
</s:Body>
</s:Envelope>"""
    }

    /** The response's output arguments by name, or a [SoapFault] if it is one. */
    fun parseResponse(xml: String, what: String): Map<String, String> {
        val envelope = try {
            Xml.parse(xml)
        } catch (e: Exception) {
            throw ActionException("$what: the device's answer is not XML", e)
        }
        val body = envelope.children().firstOrNull()
            ?: throw ActionException("$what: the device's answer has no SOAP body")
        val response = body.children().firstOrNull()
            ?: throw ActionException("$what: the device's answer is empty")
        if (response.localNameOrName == "Fault" && (response.namespaceURI == ENVELOPE_NS || response.namespaceURI == null)) {
            throw SoapFault("$what failed", faultDetail(response))
        }
        return response.children().associate { it.localNameOrName to (it.textContent ?: "") }
    }

    private fun faultDetail(fault: Element): String {
        val upnp = fault.getElementsByTagNameNS("*", "errorDescription").item(0)?.textContent
            ?: fault.getElementsByTagName("errorDescription").item(0)?.textContent
        val code = fault.getElementsByTagNameNS("*", "errorCode").item(0)?.textContent
            ?: fault.getElementsByTagName("errorCode").item(0)?.textContent
        val faultString = fault.childText("faultstring")
        return listOfNotNull(code?.let { "UPnP error $it" }, upnp, faultString).joinToString(", ").ifEmpty { "SOAP fault" }
    }
}
