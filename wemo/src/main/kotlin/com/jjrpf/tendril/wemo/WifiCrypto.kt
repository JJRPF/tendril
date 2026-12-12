// Ported from pywemo (MIT, https://github.com/pywemo/pywemo):
//   pywemo/ouimeaux_device/api/wifi_setup.py  encrypt_password
//   pywemo/ouimeaux_device/__init__.py        Device.encrypt_aes128
// pywemo's version in turn comes from Vadim Kantorov's wemosetup
// (https://github.com/vadimkantorov/wemosetup).
package com.jjrpf.tendril.wemo

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** How the plug derives the key for the Wi-Fi password: see [WifiCrypto.keyData]. */
enum class EncryptMethod(val number: Int) {
    /** The original method: `mac[:6] + serial + mac[6:12]`. */
    ORIGINAL(1),

    /** Method 1 plus a constant, for RTOS firmware (`rtos=1` without `iot=1`). */
    RTOS(2),

    /** The `binaryOption=1` method, with the key material mixed with a constant. */
    BINARY_OPTION(3);

    companion object {
        fun of(number: Int): EncryptMethod =
            entries.firstOrNull { it.number == number }
                ?: throw SetupException("Encryption method $number must be 1, 2 or 3")
    }
}

object WifiCrypto {
    /** Method 2's constant, appended to method 1's key data. */
    const val RTOS_SUFFIX = "b3{8t;80dIN{ra83eC1s?M70?683@2Yf"

    /**
     * Method 3's constant. pywemo derives it from "Onboard$Application@Device&Information#Wemo"
     * by interleaving the characters and base64-encoding the result; [binaryOptionExtra] does the
     * same, and a test checks it gives this value.
     */
    const val BINARY_OPTION_EXTRA = "bVduaWFyZkllaWVAb3RjbHAkcm9uT2Jh"

    internal fun binaryOptionExtra(): String {
        val characters = "Onboard\$Application@Device&Information#Wemo"
        var mixed = ""
        characters.forEachIndexed { i, c -> mixed = if (i % 2 == 0) mixed + c else c + mixed }
        return Base64.getEncoder().encodeToString(mixed.toByteArray()).substring(0, 32)
    }

    /**
     * The method pywemo picks from setup.xml's extra `<device>` elements: `rtos=1` without
     * `iot=1` means method 2, everything else method 1. (The Belkin app's own rule, binaryOption
     * then new_algo, works less often, pywemo notes.)
     */
    fun detectMethod(deviceConfig: Map<String, String>): EncryptMethod {
        val rtos = deviceConfig["rtos"] == "1"
        val iot = deviceConfig["iot"] == "1"
        return if (rtos && !iot) EncryptMethod.RTOS else EncryptMethod.ORIGINAL
    }

    /** Methods 1 and 3 append the length suffix; method 2 does not (pywemo's default). */
    fun defaultAddLengths(method: EncryptMethod): Boolean = method != EncryptMethod.RTOS

    fun keyData(meta: MetaInfo, method: EncryptMethod): String {
        val mac = meta.mac
        val serial = meta.serialNumber
        return when (method) {
            EncryptMethod.ORIGINAL -> mac.safe(0, 6) + serial + mac.safe(6, 12)
            EncryptMethod.RTOS -> mac.safe(0, 6) + serial + mac.safe(6, 12) + RTOS_SUFFIX
            EncryptMethod.BINARY_OPTION ->
                mac.safe(0, 3) + mac.safe(9, 12) + serial + BINARY_OPTION_EXTRA +
                    mac.safe(6, 9) + mac.safe(3, 6)
        }
    }

    /**
     * AES-128-CBC with PKCS7 padding, base64 output. The key is the first 16 bytes of
     * MD5(key + salt): an OpenSSL EVP_BytesToKey-style derivation with one round.
     */
    fun encryptPassword(password: String, key: String, salt: String, iv: String): String {
        val md5 = MessageDigest.getInstance("MD5")
        md5.update(key.toByteArray(Charsets.UTF_8))
        md5.update(salt.toByteArray(Charsets.UTF_8))
        val derivedKey = md5.digest().copyOf(16)
        val ivBytes = iv.toByteArray(Charsets.UTF_8)
        if (ivBytes.size != 16) throw SetupException("Device meta information is not supported (IV is ${ivBytes.size} bytes)")
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding") // PKCS5 in the JCE is PKCS7 for 16-byte blocks
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKey, "AES"), IvParameterSpec(ivBytes))
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }

    /**
     * The password as the plug expects it in ConnectHomeNetwork. With [addLengths] it ends in
     * `xxyy`: the lengths, in two hex digits each, of the encrypted and the original password.
     */
    fun encryptAes128(password: String, meta: MetaInfo, method: EncryptMethod, addLengths: Boolean): String {
        if (password.isEmpty()) throw SetupException("A password is required for AES")
        val keyData = keyData(meta, method)
        val salt = keyData.safe(0, 8)
        val iv = keyData.safe(0, 16)
        var encrypted = encryptPassword(password, keyData, salt, iv)
        val lenEncrypted = encrypted.length
        val lenOriginal = password.length
        if (lenEncrypted > 255 || lenOriginal > 255) {
            throw SetupException(
                "Wemo needs the Wi-Fi password to be at most 255 characters, also after encryption " +
                    "($lenOriginal, and $lenEncrypted encrypted)",
            )
        }
        if (addLengths) encrypted += "%02x%02x".format(lenEncrypted, lenOriginal)
        return encrypted
    }

    /** Python-style slicing: never throws for a short string. */
    private fun String.safe(from: Int, to: Int): String {
        val start = from.coerceAtMost(length)
        val end = to.coerceIn(start, length)
        return substring(start, end)
    }
}
