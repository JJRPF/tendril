package com.jjrpf.tendril.wemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceDescriptionTest {
    @Test
    fun rtosSwitch() {
        val d = DeviceDescription.parse(Vcr.setupXml("WEMO_WW_4.00.20101902.PVT-RTOS-SNSV4.yaml"))
        assertEquals("WeMo Device", d.friendlyName)
        assertEquals("uuid:Socket-1_0-SERIALNUMBER", d.udn)
        assertEquals("SERIALNUMBER", d.serialNumber)
        assertEquals("001122334455", d.mac)
        assertEquals("Socket", d.modelName)
        assertEquals("WEMO_WW_4.00.20101902.PVT-RTOS-SNSV4", d.firmwareVersion)
        assertEquals("1", d.config["rtos"])
        assertEquals("1", d.config["new_algo"])
        assertEquals(0, d.binaryState)
        assertEquals(EncryptMethod.RTOS, WifiCrypto.detectMethod(d.config))
        assertEquals("/upnp/control/WiFiSetup1", d.service("WiFiSetup")?.controlUrl)
        assertEquals("/upnp/control/basicevent1", d.service("basicevent")?.controlUrl)
        assertNotNull(d.service("metainfo"))
        // iconList has children, so it is not in config.
        assertNull(d.config["iconList"])
    }

    @Test
    fun owrtSwitches_useMethod1() {
        for (name in listOf("WeMo_WW_2.00.11420.PVT-OWRT-SNSV2.yaml", "WeMo_US_2.00.2769.PVT.yaml")) {
            val d = DeviceDescription.parse(Vcr.setupXml(name))
            assertEquals(name, EncryptMethod.ORIGINAL, WifiCrypto.detectMethod(d.config))
            assertNotNull(name, d.service("basicevent"))
            assertNotNull(name, d.service("WiFiSetup"))
            assert(d.udn.startsWith("uuid:")) { name }
        }
    }

    @Test(expected = WemoException::class)
    fun otherManufacturer_isRefused() {
        DeviceDescription.parse(
            """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><manufacturer>Acme</manufacturer></device></root>""",
        )
    }

    @Test(expected = WemoException::class)
    fun doctype_isRefused() {
        DeviceDescription.parse(
            """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><root><device><manufacturer>&x;</manufacturer></device></root>""",
        )
    }

    @Test(expected = WemoException::class)
    fun notXml_isRefused() {
        DeviceDescription.parse("<html>nope")
    }
}
