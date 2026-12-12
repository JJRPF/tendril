package com.jjrpf.tendril.wemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoapTest {
    @Test
    fun envelope_isByteForBytePywemos() {
        val recorded = Vcr.load("Test_F7C063.test_turn_on.yaml").filter { it.method == "POST" }
        assertEquals(recorded[0].requestBody, Soap.envelope("urn:Belkin:service:basicevent:1", "SetBinaryState", listOf("BinaryState" to "1")))
        assertEquals(recorded[1].requestBody, Soap.envelope("urn:Belkin:service:basicevent:1", "GetBinaryState", emptyList()))
    }

    @Test
    fun envelope_escapesArguments() {
        val body = Soap.envelope("urn:Belkin:service:WiFiSetup:1", "ConnectHomeNetwork", listOf("ssid" to "Tom & Jerry <5G>"))
        assertTrue(body, body.contains("<ssid>Tom &amp; Jerry &lt;5G&gt;</ssid>"))
        // and the device reads it back as the original
        assertEquals("Tom & Jerry <5G>", Xml.parse(body).getElementsByTagName("ssid").item(0).textContent)
    }

    @Test
    fun parsesRecordedResponse() {
        val r = Vcr.load("Test_F7C063.test_turn_on.yaml").first { it.method == "POST" }
        val out = Soap.parseResponse(r.responseBody, "SetBinaryState")
        assertEquals("1", out["BinaryState"])
        assertEquals("0", out["CountdownEndTime"])
    }

    @Test
    fun fault() {
        val xml = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>
            <faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>
            <detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>401</errorCode><errorDescription>Invalid Action</errorDescription></UPnPError></detail>
            </s:Fault></s:Body></s:Envelope>"""
        val e = runCatching { Soap.parseResponse(xml, "x.Y") }.exceptionOrNull()
        assertTrue(e is SoapFault)
        assertTrue(e!!.message!!, e.message!!.contains("401") && e.message!!.contains("Invalid Action"))
    }

    @Test(expected = ActionException::class)
    fun notSoap() {
        Soap.parseResponse("<html><body>404</body></html>x", "x.Y")
    }
}
