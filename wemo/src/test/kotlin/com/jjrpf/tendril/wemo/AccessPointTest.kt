package com.jjrpf.tendril.wemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessPointTest {
    // pywemo's APLIST from tests/ouimeaux_device/test_device.py
    private val apList = "Page:1/1/2$\nap_aes|6|100|WPA2PSK/AES,\nap_tkip|6|50|WPA2PSK/TKIP,\nap_open|1|85|OPEN/NONE,\n"

    @Test
    fun parsesPywemoList() {
        val aps = AccessPoint.parseList(apList)
        assertEquals(listOf("ap_aes", "ap_tkip", "ap_open"), aps.map { it.ssid })
        val aes = aps[0]
        assertEquals("6", aes.channel)
        assertEquals(100, aes.signal)
        assertEquals("WPA2PSK", aes.authMode)
        assertEquals("AES", aes.encryption)
        assertTrue(aes.isSupported)
        assertFalse(aps[1].isSupported)
        assertTrue(aps[2].isOpen)
        assertTrue(aps[2].isSupported)
    }

    @Test
    fun unknownAuth_isUnsupported() {
        val ap = AccessPoint.parseList("Page:1/1/1$\nwpa3_net|11|70|Unknown,\n").single()
        assertEquals("Unknown", ap.authString)
        assertFalse(ap.isSupported)
    }

    @Test
    fun ssidWithPipe_andDuplicates_andHidden() {
        val aps = AccessPoint.parseList(
            "Page:1/1/4$\r\na|b|3|40|WPA2PSK/TKIPAES,\r\nsame|1|20|WPA2PSK/AES,\r\nsame|6|90|WPA2PSK/AES,\r\n|6|90|WPA2PSK/AES,\r\n",
        )
        assertEquals(listOf("a|b", "same"), aps.map { it.ssid })
        assertEquals("3", aps[0].channel)
        assertTrue(aps[0].isSupported)
        assertEquals("6", aps[1].channel) // the stronger of the two
    }

    @Test
    fun emptyList() {
        assertEquals(emptyList<AccessPoint>(), AccessPoint.parseList("Page:1/1/0$\n"))
        assertEquals(emptyList<AccessPoint>(), AccessPoint.parseList(""))
    }
}
