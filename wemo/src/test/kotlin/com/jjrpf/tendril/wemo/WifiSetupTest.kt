package com.jjrpf.tendril.wemo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of pywemo's setup tests (tests/ouimeaux_device/test_device.py), on a fake device. */
class WifiSetupTest {
    private class FakeClock : Clock {
        var now = 0L
        override fun nowMs() = now
        override suspend fun sleep(ms: Long) {
            now += ms
        }
    }

    private class FakeDevice(
        config: Map<String, String> = emptyMap(),
        /** Status by time: the status at a given time is the last entry at or before it. */
        val statusAt: (Long) -> String,
        val clock: FakeClock,
        val closeThrows: Boolean = false,
    ) : SetupActions {
        override val description = DeviceDescription.parse(Vcr.setupXml("WeMo_WW_2.00.11420.PVT-OWRT-SNSV2.yaml"))
            .let { it.copy(config = config) }
        val connects = mutableListOf<List<String>>()
        var closed = 0
        var setupDone = 0
        var statusCalls = 0

        override suspend fun getApList() = "Page:1/1/2$\nap_aes|6|100|WPA2PSK/AES,\nap_tkip|6|50|WPA2PSK/TKIP,\nap_open|1|85|OPEN/NONE,\n"
        override suspend fun getMetaInfo() = "XXXXXXXXXXXX|123456A1234567|dummy|||"
        override suspend fun connectHomeNetwork(ssid: String, auth: String, password: String, encrypt: String, channel: String): Map<String, String> {
            connects += listOf(ssid, auth, password, encrypt, channel)
            return mapOf("PairingStatus" to "Connecting")
        }
        override suspend fun getNetworkStatus(): String {
            statusCalls++
            return statusAt(clock.now)
        }
        override suspend fun closeSetup(): String {
            closed++
            if (closeThrows) throw SoapFault("CloseSetup failed", "Invalid Action")
            return "success"
        }
        override suspend fun setSetupDoneStatus() {
            setupDone++
        }
    }

    private suspend fun run(
        ssid: String,
        password: String = "password",
        config: Map<String, String> = emptyMap(),
        options: SetupOptions = SetupOptions(attempts = 1),
        closeThrows: Boolean = false,
        statusAt: (Long) -> String,
    ): Triple<Result<SetupResult>, FakeDevice, FakeClock> {
        val clock = FakeClock()
        val device = FakeDevice(config, statusAt, clock, closeThrows)
        val setup = WifiSetup(device, clock)
        val ap = WifiSetup.select(setup.scan(), ssid)
        return Triple(runCatching { setup.connect(ap, password, options) }, device, clock)
    }

    @Test
    fun success_firstTry_sendsConnectTwice() = runTest {
        val (r, d, _) = run("ap_open") { "1" }
        val result = r.getOrThrow()
        assertEquals("1", result.status)
        assertEquals("success", result.closeStatus)
        assertTrue(result.confirmed)
        assertEquals(2, d.connects.size)
        assertEquals(listOf("ap_open", "OPEN", "", "NONE", "1"), d.connects[0])
        assertEquals(1, d.closed)
        assertEquals(1, d.setupDone)
    }

    @Test
    fun success_secondAttempt() = runTest {
        // The first attempt times out after 20 s; the second connects.
        val (r, d, _) = run("ap_open", options = SetupOptions(attempts = 2)) { t -> if (t < 21_000) "0" else "1" }
        assertEquals(2, r.getOrThrow().attempts)
        assertEquals(4, d.connects.size)
    }

    @Test
    fun aes_encryptsWithMethod1AndLengths() = runTest {
        val (r, d, _) = run("ap_aes") { "1" }
        r.getOrThrow()
        assertEquals(listOf("ap_aes", "WPA2PSK", "SQj7n2iACdGZnHNrbLM72w==1808", "AES", "6"), d.connects[0])
        assertEquals(EncryptMethod.ORIGINAL, r.getOrThrow().method)
    }

    @Test
    fun aes_rtosDevice_usesMethod2WithoutLengths() = runTest {
        val (r, d, _) = run("ap_aes", config = mapOf("rtos" to "1")) { "1" }
        r.getOrThrow()
        assertEquals("x/ef1yCNTONuU+ZT3c4kAg==", d.connects[0][2])
    }

    @Test
    fun shortPassword_status2() = runTest {
        val (r, d, _) = run("ap_open", password = "short") { "2" }
        assertTrue(r.exceptionOrNull() is ShortPassword)
        assertEquals(1, d.closed)
    }

    @Test
    fun status3_givesUpWithHint() = runTest {
        val (r, _, clock) = run("ap_open") { "3" }
        val e = r.exceptionOrNull()
        assertTrue(e is SetupException && e !is ShortPassword)
        assertTrue(e!!.message!!.contains("status 3"))
        // 20 s of polling, then three more seconds.
        assertTrue(clock.now in 23_000..25_000)
    }

    @Test
    fun status3_thenConnects() = runTest {
        val (r, _, _) = run("ap_open") { t -> if (t < 20_500) "3" else "1" }
        assertEquals("1", r.getOrThrow().status)
    }

    @Test
    fun neverConnects() = runTest {
        val (r, d, _) = run("ap_open") { "0" }
        assertTrue(r.exceptionOrNull()!!.message!!.contains("did not connect"))
        assertEquals(0, d.setupDone)
    }

    @Test
    fun timeoutIsAtLeast20s() = runTest {
        val (_, _, clock) = run("ap_open", options = SetupOptions(attempts = 1, timeoutMs = 1_000)) { "0" }
        assertTrue(clock.now >= 20_000)
    }

    @Test
    fun closeSetupMissing_stillSucceeds() = runTest {
        val (r, d, _) = run("ap_open", closeThrows = true) { "1" }
        val result = r.getOrThrow()
        assertFalse(result.confirmed)
        assertEquals(0, d.setupDone)
    }

    @Test
    fun apNotFound() = runTest {
        val e = runCatching { WifiSetup.select(AccessPoint.parseList("Page:1/1/0$\n"), "missing") }.exceptionOrNull()
        assertTrue(e is ApNotFound)
    }

    @Test
    fun unsupportedEncryption() = runTest {
        val (r, d, _) = run("ap_tkip") { "1" }
        assertTrue(r.exceptionOrNull()!!.message!!.contains("TKIP"))
        assertEquals(0, d.connects.size)
    }

    @Test
    fun unknownAuth() = runTest {
        val clock = FakeClock()
        val setup = WifiSetup(FakeDevice(statusAt = { "1" }, clock = clock), clock)
        val e = runCatching { setup.connect(AccessPoint("wpa3", "1", 50, "Unknown"), "password") }.exceptionOrNull()
        assertTrue(e!!.message!!.contains("WPA3"))
    }

    @Test
    fun statusErrors_keepPolling() = runTest {
        val clock = FakeClock()
        var calls = 0
        val device = object : SetupActions by FakeDevice(statusAt = { "1" }, clock = clock) {
            override suspend fun getNetworkStatus(): String {
                calls++
                if (calls < 3) throw ActionException("network dropped")
                return "1"
            }
        }
        val result = WifiSetup(device, clock).connect(AccessPoint("ap_open", "1", 85, "OPEN/NONE"), "")
        assertEquals("1", result.status)
        assertEquals(3, calls)
    }
}
