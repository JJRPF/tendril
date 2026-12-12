package com.jjrpf.tendril.wemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SsdpTest {
    @Test
    fun searchRequest() {
        assertEquals(
            "M-SEARCH * HTTP/1.1\r\nST: urn:Belkin:service:basicevent:1\r\nMX: 1\r\nMAN: \"ssdp:discover\"\r\nHOST: 239.255.255.250:1900\r\n\r\n",
            Ssdp.searchRequest(),
        )
    }

    @Test
    fun parsesWemoReply() {
        val reply = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=86400\r\nDATE: Sat, 23 Jan 2021 08:00:00 GMT\r\nEXT:\r\n" +
            "LOCATION: http://192.168.1.100:49153/setup.xml\r\nOPT: \"http://schemas.upnp.org/upnp/1/0/\"; ns=01\r\n" +
            "SERVER: Unspecified, UPnP/1.0, Unspecified\r\nX-User-Agent: redsonic\r\nST: urn:Belkin:service:basicevent:1\r\n" +
            "USN: uuid:Socket-1_0-SERIALNUMBER::urn:Belkin:service:basicevent:1\r\n\r\n"
        val r = Ssdp.parseResponse(reply)!!
        assertEquals("http://192.168.1.100:49153/setup.xml", r.location)
        assertEquals("uuid:Socket-1_0-SERIALNUMBER", r.udn)
        assertEquals("192.168.1.100", r.host)
        assertTrue(Ssdp.isWemo(r))
    }

    @Test
    fun ignoresOthers() {
        assertNull(Ssdp.parseResponse("NOTIFY * HTTP/1.1\r\nLOCATION: http://x/\r\n\r\n"))
        assertNull(Ssdp.parseResponse("HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n\r\n"))
        val other = Ssdp.parseResponse("HTTP/1.1 200 OK\r\nLOCATION: http://10.0.0.2/desc.xml\r\nST: upnp:rootdevice\r\nUSN: uuid:tv::upnp:rootdevice\r\n\r\n")!!
        assertFalse(Ssdp.isWemo(other))
    }
}
