package com.jjrpf.tendril.wemo

import org.junit.Assert.assertEquals
import org.junit.Test

/** Known answers from pywemo's tests (test_wifi_setup.py and test_device.py's test_encryption). */
class WifiCryptoTest {
    private val meta = MetaInfo.parse("XXXXXXXXXXXX|123456A1234567|dummy|||")

    @Test
    fun encryptPassword_method2Key() {
        assertEquals(
            "x/ef1yCNTONuU+ZT3c4kAg==",
            WifiCrypto.encryptPassword(
                "password",
                "XXXXXX123456A1234567XXXXXXb3{8t;80dIN{ra83eC1s?M70?683@2Yf",
                "XXXXXX12",
                "XXXXXX123456A123",
            ),
        )
    }

    @Test
    fun encryptPassword_method1Key() {
        assertEquals(
            "SQj7n2iACdGZnHNrbLM72w==",
            WifiCrypto.encryptPassword("password", "XXXXXX123456A1234567XXXXXX", "XXXXXX12", "XXXXXX123456A123"),
        )
    }

    @Test
    fun method1_withLengths() {
        assertEquals("SQj7n2iACdGZnHNrbLM72w==1808", WifiCrypto.encryptAes128("password", meta, EncryptMethod.ORIGINAL, true))
    }

    @Test
    fun method2_withoutLengths() {
        assertEquals("x/ef1yCNTONuU+ZT3c4kAg==", WifiCrypto.encryptAes128("password", meta, EncryptMethod.RTOS, false))
    }

    @Test
    fun method3_withoutLengths() {
        assertEquals("1hicWq2JPF+E6MLnpXJgCw==", WifiCrypto.encryptAes128("password", meta, EncryptMethod.BINARY_OPTION, false))
    }

    @Test
    fun method3Constant_isDerivedAsPywemoDoes() {
        assertEquals(WifiCrypto.BINARY_OPTION_EXTRA, WifiCrypto.binaryOptionExtra())
    }

    @Test
    fun keyData_methods() {
        val m = MetaInfo("AABBCCDDEEFF", "SERIAL", "", "", "", "")
        assertEquals("AABBCCSERIALDDEEFF", WifiCrypto.keyData(m, EncryptMethod.ORIGINAL))
        assertEquals("AABBCCSERIALDDEEFF" + WifiCrypto.RTOS_SUFFIX, WifiCrypto.keyData(m, EncryptMethod.RTOS))
        // mac[:3] + mac[9:12] + serial + extra + mac[6:9] + mac[3:6]
        assertEquals("AABEFFSERIAL" + WifiCrypto.BINARY_OPTION_EXTRA + "DDEBCC", WifiCrypto.keyData(m, EncryptMethod.BINARY_OPTION))
    }

    @Test
    fun lengthSuffix_isTwoHexDigitsEach() {
        // 20 characters encrypt to 32 bytes, 44 base64 characters: 0x2c, then 0x14.
        val out = WifiCrypto.encryptAes128("a".repeat(20), meta, EncryptMethod.ORIGINAL, true)
        assertEquals("2c14", out.takeLast(4))
        assertEquals(48, out.length)
    }

    @Test
    fun detectMethod_followsPywemo() {
        assertEquals(EncryptMethod.RTOS, WifiCrypto.detectMethod(mapOf("rtos" to "1")))
        assertEquals(EncryptMethod.ORIGINAL, WifiCrypto.detectMethod(mapOf("rtos" to "1", "iot" to "1")))
        assertEquals(EncryptMethod.ORIGINAL, WifiCrypto.detectMethod(emptyMap()))
        assertEquals(false, WifiCrypto.defaultAddLengths(EncryptMethod.RTOS))
        assertEquals(true, WifiCrypto.defaultAddLengths(EncryptMethod.ORIGINAL))
        assertEquals(true, WifiCrypto.defaultAddLengths(EncryptMethod.BINARY_OPTION))
    }

    @Test(expected = SetupException::class)
    fun emptyPassword_isRefused() {
        WifiCrypto.encryptAes128("", meta, EncryptMethod.ORIGINAL, true)
    }

    @Test(expected = SetupException::class)
    fun overlongPassword_isRefused() {
        WifiCrypto.encryptAes128("p".repeat(200), meta, EncryptMethod.ORIGINAL, true)
    }

    @Test(expected = SetupException::class)
    fun metaInfoWithControlCharacters_isRefused() {
        MetaInfo.parse("XX\u0000XX|serial|a|b|c|d")
    }
}
