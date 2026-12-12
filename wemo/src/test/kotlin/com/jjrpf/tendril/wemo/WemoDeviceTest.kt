package com.jjrpf.tendril.wemo

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WemoDeviceTest {
    private val device = "WeMo_WW_2.00.11420.PVT-OWRT-SNSV2.yaml"

    @Test
    fun turnOn_replaysPywemoCassette() = runTest {
        val transport = VcrTransport(device, "Test_F7C063.test_turn_on.yaml")
        val d = WemoDevice.connect("http://192.168.1.100:49153/setup.xml", transport)
        assertEquals("192.168.1.100", d.host)
        assertEquals(49153, d.port)
        assertEquals(1, d.setBinaryState(true))
        assertEquals(1, d.getBinaryState())
        // The bodies sent match pywemo's recorded ones exactly (VcrTransport matched URL and action).
        val recorded = Vcr.load("Test_F7C063.test_turn_on.yaml").filter { it.method == "POST" }.map { it.requestBody }
        assertEquals(recorded, transport.requests.filter { it.second != null }.map { it.second })
    }

    @Test
    fun turnOff_replaysPywemoCassette() = runTest {
        val transport = VcrTransport(device, "Test_F7C063.test_turn_off.yaml")
        val d = WemoDevice.connect("http://192.168.1.100:49153/setup.xml", transport)
        assertEquals(0, d.setBinaryState(false))
        assertEquals(0, d.getBinaryState())
    }

    @Test
    fun probe_triesPortsInOrder_andMatchesUdn() = runTest {
        val transport = VcrTransport(device)
        val found = WemoDevice.probe("192.168.1.100", transport, ports = listOf(49152, 49153))
        assertNotNull(found)
        assertEquals(49153, found!!.port)
        assertEquals(
            listOf("http://192.168.1.100:49152/setup.xml", "http://192.168.1.100:49153/setup.xml"),
            transport.requests.map { it.first },
        )
        assertNull(WemoDevice.probe("192.168.1.100", VcrTransport(device), ports = listOf(49153), matchUdn = "uuid:other"))
    }

    @Test
    fun missingService_isUnknownService() = runTest {
        val d = WemoDevice("http://h:1", DeviceDescription.parse(Vcr.setupXml(device)).copy(services = emptyList()), VcrTransport())
        val e = runCatching { d.getBinaryState() }.exceptionOrNull()
        assertTrue(e is UnknownService)
    }

    @Test
    fun overHttp_withOkHttp() = runTest {
        MockWebServer().use { server ->
            val setup = Vcr.setupXml("WEMO_WW_4.00.20101902.PVT-RTOS-SNSV4.yaml")
            server.enqueue(MockResponse().setBody(setup))
            server.enqueue(MockResponse().setResponseCode(500).setBody(
                """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>-1</errorCode><errorDescription>Invalid Action</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>""",
            ))
            server.enqueue(MockResponse().setBody(
                """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:ChangeFriendlyNameResponse xmlns:u="urn:Belkin:service:basicevent:1"><FriendlyName>Lamp</FriendlyName></u:ChangeFriendlyNameResponse></s:Body></s:Envelope>""",
            ))
            server.enqueue(MockResponse().setBody(
                """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:ReSetupResponse xmlns:u="urn:Belkin:service:basicevent:1"><Reset>success</Reset></u:ReSetupResponse></s:Body></s:Envelope>""",
            ))
            val transport = OkHttpTransport()
            val d = WemoDevice.connect(server.url("/setup.xml").toString(), transport)
            assertEquals("/setup.xml", server.takeRequest().path)

            val fault = runCatching { d.closeSetup() }.exceptionOrNull()
            assertTrue(fault.toString(), fault is SoapFault)
            val req = server.takeRequest()
            assertEquals("/upnp/control/WiFiSetup1", req.path)
            assertEquals("\"urn:Belkin:service:WiFiSetup:1#CloseSetup\"", req.getHeader("SOAPACTION"))
            assertTrue(req.getHeader("Content-Type")!!.startsWith("text/xml"))

            d.changeFriendlyName("Lamp & Co")
            val rename = server.takeRequest().body.readUtf8()
            assertTrue(rename, rename.contains("<FriendlyName>Lamp &amp; Co</FriendlyName>"))

            assertEquals("success", d.reset(ResetKind.FACTORY))
            assertTrue(server.takeRequest().body.readUtf8().contains("<Reset>2</Reset>"))
        }
    }

    @Test
    fun resetCodes_matchPywemo() {
        assertEquals(1, ResetKind.DATA.code)
        assertEquals(5, ResetKind.WIFI.code)
        assertEquals(2, ResetKind.FACTORY.code)
    }
}
