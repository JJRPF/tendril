package com.jjrpf.tendril

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jjrpf.tendril.data.KnownDevice
import com.jjrpf.tendril.data.KnownDevices
import com.jjrpf.tendril.net.BoundTransport
import com.jjrpf.tendril.net.Diag
import com.jjrpf.tendril.net.JoinedPlugNetwork
import com.jjrpf.tendril.net.PlugAp
import com.jjrpf.tendril.net.PlugNetworks
import com.jjrpf.tendril.wemo.AccessPoint
import com.jjrpf.tendril.wemo.HttpTransport
import com.jjrpf.tendril.wemo.OkHttpTransport
import com.jjrpf.tendril.wemo.ResetKind
import com.jjrpf.tendril.wemo.SetupOptions
import com.jjrpf.tendril.wemo.SetupProgress
import com.jjrpf.tendril.wemo.ShortPassword
import com.jjrpf.tendril.wemo.Ssdp
import com.jjrpf.tendril.wemo.WemoDevice
import com.jjrpf.tendril.wemo.WifiSetup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Devices : Screen
    data object AddPlug : Screen
    data object ChooseNetwork : Screen
    data class Password(val ap: AccessPoint) : Screen
    data object Connecting : Screen
    data object FindAgain : Screen
    data class Detail(val udn: String) : Screen
}

data class PlugState(
    val udn: String,
    val name: String,
    val model: String,
    val host: String,
    val port: Int,
    /** Null while unknown or unreachable. */
    val on: Boolean?,
    val reachable: Boolean,
    val busy: Boolean = false,
)

data class HomeState(
    val plugs: List<PlugState> = emptyList(),
    val discovering: Boolean = false,
    val onWifi: Boolean = true,
)

sealed interface SetupOutcome {
    data class Connected(val ssid: String, val confirmed: Boolean) : SetupOutcome
    data class Failed(val message: String, val badPassword: Boolean) : SetupOutcome
}

data class SetupState(
    val scanning: Boolean = false,
    val scanned: Boolean = false,
    val plugAps: List<PlugAp> = emptyList(),
    /** The plug network being joined, or "" for "any plug network". */
    val joining: String? = null,
    val plugName: String? = null,
    val plugUdn: String? = null,
    val loadingNetworks: Boolean = false,
    val networks: List<AccessPoint> = emptyList(),
    val log: List<String> = emptyList(),
    val connecting: Boolean = false,
    val outcome: SetupOutcome? = null,
    val finding: Boolean = false,
    val found: Boolean = false,
    /** Why the last step on the Add a plug screen failed; stays until the next try. */
    val error: String? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val networks = PlugNetworks(app)
    private val known = KnownDevices(app)

    private val _stack = MutableStateFlow<List<Screen>>(listOf(Screen.Devices))
    val stack: StateFlow<List<Screen>> = _stack.asStateFlow()

    private val _home = MutableStateFlow(HomeState())
    val home: StateFlow<HomeState> = _home.asStateFlow()

    private val _setup = MutableStateFlow(SetupState())
    val setup: StateFlow<SetupState> = _setup.asStateFlow()

    /** One-off messages for a snackbar. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val devices = HashMap<String, WemoDevice>()
    private var refreshJob: Job? = null
    private var setupJob: Job? = null
    private var plugNetwork: JoinedPlugNetwork? = null
    private var plugDevice: WemoDevice? = null

    init {
        _home.update { it.copy(plugs = known.all().map { k -> k.toState() }) }
        refresh()
    }

    fun consumeMessage() = _message.update { null }

    // --- Navigation ---

    fun open(screen: Screen) = _stack.update { it + screen }

    fun back() {
        val s = _stack.value
        if (s.size <= 1) return
        val next = s.dropLast(1)
        _stack.value = next
        if (next.last() == Screen.Devices) leaveSetup()
    }

    private fun replaceAll(vararg screens: Screen) {
        _stack.value = screens.toList()
    }

    // --- Home control ---

    private fun homeTransport(): HttpTransport {
        val wifi = networks.homeWifi() ?: return OkHttpTransport()
        return BoundTransport(wifi, "the home Wi-Fi")
    }

    /** Binds the SSDP socket to Wi-Fi when Android allows it (a VPN may refuse; the default route then serves). */
    private fun bindOrNot(wifi: android.net.Network?, socket: java.net.DatagramSocket) {
        if (wifi == null) return
        try {
            wifi.bindSocket(socket)
        } catch (e: java.io.IOException) {
            Diag.log("Could not bind discovery to Wi-Fi (${e.message}); using the default route")
        }
    }

    /** SSDP discovery, plus a direct look at each plug seen before, since multicast is unreliable. */
    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            val wifi = networks.homeWifi()
            _home.update { it.copy(discovering = true, onWifi = wifi != null) }
            try {
                val transport = homeTransport()
                val replies = try {
                    networks.withMulticast {
                        Ssdp.discover(durationMs = 3_000, configure = { socket -> bindOrNot(wifi, socket) })
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                val found = coroutineScope {
                    val fromSsdp = replies.map { r ->
                        async { runCatching { WemoDevice.connect(r.location, transport, timeoutMs = 4_000) }.getOrNull() }
                    }
                    val seen = replies.map { it.udn }.toSet()
                    val fromKnown = known.all().filter { it.udn !in seen }.map { k ->
                        async {
                            WemoDevice.probe(k.host, transport, listOf(k.port) + (WemoDevice.PROBE_PORTS - k.port), matchUdn = k.udn, timeoutMs = 2_000)
                        }
                    }
                    (fromSsdp + fromKnown).awaitAll().filterNotNull()
                }.distinctBy { it.description.udn }
                val states = coroutineScope {
                    found.map { d -> async { d to runCatching { d.getBinaryState() }.getOrNull() } }.awaitAll()
                }
                for ((d, _) in states) {
                    devices[d.description.udn] = d
                    known.put(KnownDevice(d.description.udn, d.description.friendlyName, d.host, d.port))
                }
                val reachable = states.associate { (d, s) -> d.description.udn to d.toState(s) }
                val all = known.all().map { k -> reachable[k.udn] ?: k.toState() }
                _home.update { it.copy(plugs = all.sortedBy { p -> p.name.lowercase() }) }
            } finally {
                _home.update { it.copy(discovering = false) }
            }
        }
    }

    private fun updatePlug(udn: String, f: (PlugState) -> PlugState) =
        _home.update { h -> h.copy(plugs = h.plugs.map { if (it.udn == udn) f(it) else it }) }

    private fun device(udn: String): WemoDevice? = devices[udn].also {
        if (it == null) _message.value = "That plug is not reachable right now. Refresh to look for it again."
    }

    fun toggle(udn: String, on: Boolean) {
        val d = device(udn) ?: return
        updatePlug(udn) { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val state = d.setBinaryState(on)
                updatePlug(udn) { it.copy(on = state == 1, reachable = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Could not switch ${d.description.friendlyName}: ${e.message}"
                updatePlug(udn) { it.copy(reachable = false) }
            } finally {
                updatePlug(udn) { it.copy(busy = false) }
            }
        }
    }

    fun rename(udn: String, name: String) {
        val d = device(udn) ?: return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                d.changeFriendlyName(trimmed)
                updatePlug(udn) { it.copy(name = trimmed) }
                known.put(KnownDevice(udn, trimmed, d.host, d.port))
                devices[udn] = WemoDevice(d.baseUrl, d.description.copy(friendlyName = trimmed), homeTransport())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Could not rename: ${e.message}"
            }
        }
    }

    fun reset(udn: String, kind: ResetKind) {
        val d = device(udn) ?: return
        viewModelScope.launch {
            try {
                val status = d.reset(kind)
                val what = when (kind) {
                    ResetKind.DATA -> "Name, icon and rules cleared"
                    ResetKind.WIFI -> "Wi-Fi settings cleared: the plug now opens its own setup network"
                    ResetKind.FACTORY -> "Factory reset done: the plug now opens its own setup network"
                }
                _message.value = if (status == "success") what else "$what (the plug answered \"$status\", which usually still means it worked)"
                if (kind != ResetKind.DATA) {
                    known.remove(udn)
                    devices.remove(udn)
                    _home.update { h -> h.copy(plugs = h.plugs.filter { it.udn != udn }) }
                    replaceAll(Screen.Devices)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Reset failed: ${e.message}"
            }
        }
    }

    fun forget(udn: String) {
        known.remove(udn)
        devices.remove(udn)
        _home.update { h -> h.copy(plugs = h.plugs.filter { it.udn != udn }) }
        replaceAll(Screen.Devices)
    }

    // --- Setup over the plug's own network ---

    fun startSetup() {
        leaveSetup()
        Diag.log("Add a plug: Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}")
        _setup.value = SetupState()
        open(Screen.AddPlug)
        scanPlugs()
    }

    fun scanPlugs() {
        if (!networks.canScan()) {
            _setup.update { it.copy(scanned = true) }
            return
        }
        viewModelScope.launch {
            _setup.update { it.copy(scanning = true) }
            val aps = try {
                networks.scan()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            _setup.update { it.copy(scanning = false, scanned = true, plugAps = aps) }
        }
    }

    /** Joins [ssid] (or any plug network, with null), finds the plug there and lists the networks it sees. */
    fun joinPlug(ssid: String?) = startOnPlugNetwork(ssid ?: "") { networks.join(ssid) }

    /** Uses the plug network the phone is already on (joined in Android's settings). */
    fun useJoinedPlugNetwork() {
        val network = networks.plugNetworksJoined().firstOrNull()
        if (network == null) {
            Diag.log("No Wi-Fi network with a 10.22.22.x address: the phone is not on a plug's network")
            _setup.update { it.copy(error = "The phone is not on a plug's network right now (no 10.22.22.x address).") }
            return
        }
        startOnPlugNetwork(networks.currentWifiSsid() ?: "") { networks.adopt(network) }
    }

    private fun startOnPlugNetwork(label: String, join: suspend () -> JoinedPlugNetwork?) {
        setupJob?.cancel()
        setupJob = viewModelScope.launch {
            plugNetwork?.release()
            plugNetwork = null
            _setup.update { it.copy(joining = label, networks = emptyList(), outcome = null, log = emptyList(), error = null) }
            try {
                val joined = join()
                if (joined == null) {
                    _setup.update { it.copy(error = "Could not join the plug's network. Is the plug in setup mode (blinking)?") }
                    return@launch
                }
                plugNetwork = joined
                Diag.log("On ${joined.ssid ?: "the plug's network"}: ${networks.describe(joined.network)}")
                val device = findPlug(joined)
                if (device == null) {
                    joined.release()
                    plugNetwork = null
                    _setup.update {
                        it.copy(error = "Joined ${joined.ssid ?: "the network"}, but no Wemo plug answered at ${WemoDevice.SETUP_HOST}. The details below say why.")
                    }
                    return@launch
                }
                Diag.log("Found ${device.description.friendlyName} (${device.description.modelName}, firmware ${device.description.firmwareVersion}) at ${device.baseUrl}; config ${device.description.config.filterKeys { it in setOf("rtos", "iot", "new_algo", "binaryOption") }}")
                plugDevice = device
                _setup.update { it.copy(plugName = joined.ssid ?: device.description.friendlyName, plugUdn = device.description.udn) }
                open(Screen.ChooseNetwork)
                loadNetworksNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: VpnBlocks) {
                Diag.log("Stopped: the VPN blocks the plug's network")
                plugNetwork?.release()
                plugNetwork = null
                _setup.update { it.copy(error = e.message) }
            } catch (e: Exception) {
                Diag.error("Setup failed", e)
                _setup.update { it.copy(error = "Could not talk to the plug: ${e.message}") }
            } finally {
                _setup.update { it.copy(joining = null) }
            }
        }
    }

    /**
     * Looks for the plug at 10.22.22.1 on every setup port at once, for about 20 seconds: right
     * after joining, the plug's web server can take a moment to answer.
     */
    private suspend fun findPlug(joined: JoinedPlugNetwork): WemoDevice? {
        val deadline = System.currentTimeMillis() + 20_000
        var round = 0
        val logged = HashSet<String>()
        while (true) {
            round++
            val found = coroutineScope {
                WemoDevice.SETUP_PORTS.map { port ->
                    async {
                        WemoDevice.probe(WemoDevice.SETUP_HOST, joined.transport, listOf(port), timeoutMs = 3_000) { p, e ->
                            val why = Diag.describe(e).replace(Regex(":\\d{5}/"), ":<port>/")
                            if (synchronized(logged) { logged.add(why) }) Diag.log("Probe round $round, port $p (and others like it): $why")
                        }
                    }
                }.awaitAll().firstOrNull { it != null }
            }
            if (found != null) return found
            if (System.currentTimeMillis() > deadline) {
                if (joined.transport.bindRefused) throw VpnBlocks()
                return null
            }
            delay(2_000)
        }
    }

    private class VpnBlocks : Exception(
        "A VPN on this phone (such as Tailscale) does not let apps use the plug's Wi-Fi, so Tendril cannot reach the plug. " +
            "In the VPN app, exclude Tendril (split tunneling or excluded apps), or pause the VPN while you set up the plug, then try again.",
    )

    fun loadNetworks() {
        setupJob?.cancel()
        setupJob = viewModelScope.launch { loadNetworksNow() }
    }

    private suspend fun loadNetworksNow() {
        val device = plugDevice ?: return
        _setup.update { it.copy(loadingNetworks = true) }
        try {
            val list = WifiSetup(device).scan().sortedByDescending { it.signal ?: -1 }
            _setup.update { it.copy(networks = list) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.error("GetApList failed", e)
            _message.value = "The plug could not list networks: ${e.message}"
        } finally {
            _setup.update { it.copy(loadingNetworks = false) }
        }
    }

    fun chooseNetwork(ap: AccessPoint) {
        if (ap.isOpen) connect(ap, "") else open(Screen.Password(ap))
    }

    fun connect(ap: AccessPoint, password: String) {
        val device = plugDevice ?: return
        setupJob?.cancel()
        open(Screen.Connecting)
        _setup.update { it.copy(connecting = true, outcome = null, log = listOf("Encrypting the password for this plug")) }
        setupJob = viewModelScope.launch {
            var lastStatus: String? = null
            fun log(line: String) = _setup.update { it.copy(log = it.log + line) }
            try {
                val result = WifiSetup(device).connect(ap, password, SetupOptions()) { p ->
                    when (p) {
                        is SetupProgress.Sending -> {
                            lastStatus = null
                            log(if (p.attempt == 1) "Sending ${ap.ssid} to the plug" else "Trying again (attempt ${p.attempt})")
                        }
                        is SetupProgress.Status -> if (p.status != lastStatus) {
                            Diag.log("Network status ${p.status} after ${p.elapsedMs} ms (attempt ${p.attempt})")
                            lastStatus = p.status
                            log(statusText(p.status))
                        }
                        SetupProgress.Closing -> log("Closing setup")
                    }
                }
                log(if (result.confirmed) "The plug joined ${ap.ssid}" else "The plug most likely joined ${ap.ssid}")
                _setup.update { it.copy(outcome = SetupOutcome.Connected(ap.ssid, result.confirmed)) }
                // The plug has left its own network: go back to the home Wi-Fi and look for it there.
                plugNetwork?.release()
                plugNetwork = null
                plugDevice = null
                findAgain()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.error("Setup on ${ap.ssid} failed", e)
                _setup.update {
                    it.copy(outcome = SetupOutcome.Failed(e.message ?: e.toString(), badPassword = e is ShortPassword))
                }
            } finally {
                _setup.update { it.copy(connecting = false) }
            }
        }
    }

    private fun statusText(status: String) = when (status) {
        "0" -> "The plug is connecting to the network"
        "3" -> "The plug is finishing the handshake"
        "1" -> "The plug is connected"
        "2" -> "The plug rejected the password"
        "" -> "Waiting for the plug"
        else -> "The plug reports status $status"
    }

    private suspend fun findAgain() {
        val udn = _setup.value.plugUdn
        _setup.update { it.copy(finding = true, found = false) }
        replaceAll(Screen.Devices, Screen.FindAgain)
        try {
            // Android takes a few seconds to return to the home Wi-Fi, and the plug to boot onto it.
            val deadline = System.currentTimeMillis() + 120_000
            delay(3_000)
            while (System.currentTimeMillis() < deadline) {
                val wifi = networks.homeWifi()
                if (wifi != null) {
                    val replies = try {
                        networks.withMulticast { Ssdp.discover(durationMs = 3_000, configure = { bindOrNot(wifi, it) }) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        emptyList()
                    }
                    val reply = replies.firstOrNull { it.udn == udn }
                    if (reply != null) {
                        val d = runCatching { WemoDevice.connect(reply.location, homeTransport()) }.getOrNull()
                        if (d != null) {
                            devices[d.description.udn] = d
                            known.put(KnownDevice(d.description.udn, d.description.friendlyName, d.host, d.port))
                            val state = runCatching { d.getBinaryState() }.getOrNull()
                            _home.update { h ->
                                h.copy(plugs = (h.plugs.filter { it.udn != d.description.udn } + d.toState(state)).sortedBy { it.name.lowercase() })
                            }
                            _setup.update { it.copy(found = true) }
                            return
                        }
                    }
                }
                delay(2_000)
            }
        } finally {
            _setup.update { it.copy(finding = false) }
        }
    }

    fun retryFind() {
        setupJob?.cancel()
        setupJob = viewModelScope.launch { findAgain() }
    }

    /** Ends the setup flow: drops the plug's network so the phone returns to the home Wi-Fi. */
    private fun leaveSetup() {
        setupJob?.cancel()
        setupJob = null
        plugNetwork?.release()
        plugNetwork = null
        plugDevice = null
    }

    fun finishSetup(openDevice: Boolean) {
        val udn = _setup.value.plugUdn
        leaveSetup()
        if (openDevice && udn != null && devices.containsKey(udn)) replaceAll(Screen.Devices, Screen.Detail(udn)) else replaceAll(Screen.Devices)
        refresh()
    }

    override fun onCleared() {
        plugNetwork?.release()
    }

    private fun KnownDevice.toState() = PlugState(udn, name, "", host, port, on = null, reachable = false)

    private fun WemoDevice.toState(state: Int?) = PlugState(
        udn = description.udn,
        name = description.friendlyName,
        model = description.modelDescription.ifEmpty { description.modelName },
        host = host,
        port = port,
        on = state?.let { it == 1 },
        reachable = state != null,
    )
}
