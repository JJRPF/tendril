package com.jjrpf.tendril.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jjrpf.tendril.AppViewModel
import com.jjrpf.tendril.HomeState
import com.jjrpf.tendril.PlugState
import com.jjrpf.tendril.Screen
import com.jjrpf.tendril.SetupOutcome
import com.jjrpf.tendril.SetupState
import com.jjrpf.tendril.wemo.AccessPoint
import com.jjrpf.tendril.wemo.ResetKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TendrilApp(vm: AppViewModel) {
    val stack by vm.stack.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val setup by vm.setup.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val screen = stack.last()

    LaunchedEffect(message) {
        val m = message ?: return@LaunchedEffect
        vm.consumeMessage()
        snackbar.showSnackbar(m)
    }
    BackHandler(enabled = stack.size > 1) { vm.back() }

    val title = when (screen) {
        Screen.Devices -> "Tendril"
        Screen.AddPlug -> "Add a plug"
        Screen.ChooseNetwork -> "Choose your Wi-Fi"
        is Screen.Password -> screen.ap.ssid
        Screen.Connecting -> "Connecting"
        Screen.FindAgain -> "Finding the plug"
        is Screen.Detail -> home.plugs.firstOrNull { it.udn == screen.udn }?.name ?: "Plug"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (stack.size > 1) {
                        IconButton(onClick = { vm.back() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    if (screen == Screen.Devices) {
                        IconButton(onClick = { vm.refresh() }, enabled = !home.discovering) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (screen == Screen.Devices) {
                ExtendedFloatingActionButton(
                    onClick = { vm.startSetup() },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Add a plug") },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (screen) {
                Screen.Devices -> DevicesScreen(home, onOpen = { vm.open(Screen.Detail(it)) }, onToggle = vm::toggle)
                Screen.AddPlug -> AddPlugScreen(vm, setup)
                Screen.ChooseNetwork -> ChooseNetworkScreen(setup, onRefresh = vm::loadNetworks, onChoose = vm::chooseNetwork)
                is Screen.Password -> PasswordScreen(screen.ap, onConnect = { vm.connect(screen.ap, it) })
                Screen.Connecting -> ConnectingScreen(setup, onTryAgain = { vm.back() }, onCancel = { vm.finishSetup(false) })
                Screen.FindAgain -> FindAgainScreen(setup, onOpen = { vm.finishSetup(true) }, onRetry = vm::retryFind, onDone = { vm.finishSetup(false) })
                is Screen.Detail -> {
                    val plug = home.plugs.firstOrNull { it.udn == screen.udn }
                    if (plug == null) {
                        Text("This plug is no longer listed.", Modifier.padding(16.dp))
                    } else {
                        DetailScreen(
                            plug,
                            onToggle = { vm.toggle(plug.udn, it) },
                            onRename = { vm.rename(plug.udn, it) },
                            onReset = { vm.reset(plug.udn, it) },
                            onForget = { vm.forget(plug.udn) },
                        )
                    }
                }
            }
        }
    }
}

// 1. Devices on the home network

@Composable
private fun DevicesScreen(home: HomeState, onOpen: (String) -> Unit, onToggle: (String, Boolean) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (home.discovering) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!home.onWifi) {
            Notice("The phone is not on Wi-Fi. Plugs on the home network are found over Wi-Fi.")
        }
        if (home.plugs.isEmpty() && !home.discovering) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No plugs found", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Plugs on this Wi-Fi network show up here. To set up a new or reset plug, tap Add a plug.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                items(home.plugs, key = { it.udn }) { plug ->
                    ListItem(
                        modifier = Modifier.clickable { onOpen(plug.udn) },
                        headlineContent = { Text(plug.name.ifEmpty { "Wemo plug" }) },
                        supportingContent = {
                            Text(if (plug.reachable) listOf(plug.model, plug.host).filter { it.isNotEmpty() }.joinToString(" · ") else "Not reachable")
                        },
                        trailingContent = {
                            if (plug.busy) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            } else {
                                Switch(
                                    checked = plug.on == true,
                                    enabled = plug.reachable && plug.on != null,
                                    onCheckedChange = { onToggle(plug.udn, it) },
                                )
                            }
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

// 2. Add a plug: find its setup network and join it

@Composable
private fun AddPlugScreen(vm: AppViewModel, setup: SetupState) {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        vm.scanPlugs()
    }
    val canScan = vm.networks.canScan()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            "Plug in a new or factory-reset Wemo. When its light blinks, it has opened its own Wi-Fi network, " +
                "named like Wemo.Mini.XXX. Tendril joins that network to set the plug up; Android will ask you to allow it.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(16.dp))
        if (!vm.networks.isWifiOn) {
            Notice("Wi-Fi is off. Turn it on to set up a plug.")
            OutlinedButton(onClick = { context.startActivity(Intent(Settings.Panel.ACTION_WIFI)) }) { Text("Wi-Fi settings") }
            Spacer(Modifier.height(16.dp))
        }
        val joining = setup.joining
        if (joining != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(if (joining.isEmpty()) "Joining the plug's network…" else "Joining $joining…")
            }
            Spacer(Modifier.height(16.dp))
        }

        if (!canScan) {
            Text(
                if (asked) "Without the permission Tendril cannot list nearby plugs, but Android can still find them for you below."
                else "To list nearby plugs, Tendril needs to see Wi-Fi networks. It does not use your location.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = { permissions.launch(vm.networks.scanPermissions) }) { Text("Allow listing networks") }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Plugs nearby", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (setup.scanning) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = vm::scanPlugs) { Icon(Icons.Filled.Refresh, contentDescription = "Scan again") }
                }
            }
            if (setup.scanned && setup.plugAps.isEmpty() && !setup.scanning) {
                Text("No plug networks found yet. Make sure the plug is blinking, then scan again.", style = MaterialTheme.typography.bodyMedium)
            }
            for (ap in setup.plugAps) {
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(enabled = joining == null) { vm.joinPlug(ap.ssid) }) {
                    ListItem(headlineContent = { Text(ap.ssid) }, supportingContent = { Text("Signal ${ap.level} dBm") })
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        OutlinedButton(onClick = { vm.joinPlug(null) }, enabled = joining == null, modifier = Modifier.fillMaxWidth()) {
            Text("Let Android find the plug")
        }
        Text(
            "Android shows the plug networks it can see and joins the one you pick.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = vm::useJoinedPlugNetwork, enabled = joining == null, modifier = Modifier.fillMaxWidth()) {
            Text("Use the plug network I'm on")
        }
        Text(
            "If you joined the plug's Wi-Fi in Android's settings.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
        setup.error?.let { error ->
            Spacer(Modifier.height(16.dp))
            Card(Modifier.fillMaxWidth()) {
                Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Spacer(Modifier.height(16.dp))
        Diagnostics(expandedAtStart = setup.error != null)
    }
}

/** The step-by-step log of setup and discovery, to copy into a bug report. */
@Composable
fun Diagnostics(expandedAtStart: Boolean = false) {
    val lines by com.jjrpf.tendril.net.Diag.lines.collectAsStateWithLifecycle()
    var expanded by rememberSaveable(expandedAtStart) { mutableStateOf(expandedAtStart) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide details" else "Show details (${lines.size})") }
            Spacer(Modifier.weight(1f))
            if (expanded) {
                TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(lines.joinToString("\n"))) }) { Text("Copy") }
            }
        }
        if (expanded) {
            Card(Modifier.fillMaxWidth()) {
                Text(
                    lines.joinToString("\n").ifEmpty { "Nothing logged yet." },
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                )
            }
        }
    }
}

// 3. Choose a network from the plug's own list

@Composable
private fun ChooseNetworkScreen(setup: SetupState, onRefresh: () -> Unit, onChoose: (AccessPoint) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (setup.loadingNetworks) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Connected to ${setup.plugName ?: "the plug"}. Pick the Wi-Fi network it should join: these are the networks the plug itself can see.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRefresh, enabled = !setup.loadingNetworks) { Icon(Icons.Filled.Refresh, contentDescription = "Scan again") }
        }
        if (!setup.loadingNetworks && setup.networks.isEmpty()) {
            Text("The plug sees no networks. Scan again in a moment.", Modifier.padding(16.dp))
        }
        LazyColumn {
            item { Box(Modifier.padding(horizontal = 16.dp)) { Diagnostics() } }
            items(setup.networks, key = { it.ssid }) { ap ->
                ListItem(
                    modifier = Modifier.clickable(enabled = ap.isSupported) { onChoose(ap) },
                    headlineContent = { Text(ap.ssid) },
                    supportingContent = {
                        Text(
                            when {
                                !ap.isSupported && ap.authString == "Unknown" -> "Security the plug cannot use (perhaps WPA3)"
                                !ap.isSupported -> "${ap.encryption} encryption is not supported"
                                ap.isOpen -> "Open network, channel ${ap.channel}"
                                else -> "${ap.authMode}, channel ${ap.channel}"
                            },
                        )
                    },
                    leadingContent = { if (!ap.isOpen) Icon(Icons.Filled.Lock, contentDescription = "Secured") },
                    trailingContent = { ap.signal?.let { Text("$it%") } },
                )
                HorizontalDivider()
            }
        }
    }
}

// 4. Password, then the live status

@Composable
private fun PasswordScreen(ap: AccessPoint, onConnect: (String) -> Unit) {
    var password by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf(false) }
    val valid = password.length >= 8
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("The Wi-Fi password for ${ap.ssid}. It is encrypted for this plug and sent only to the plug.", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            singleLine = true,
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { if (valid) onConnect(password) }),
            supportingText = { if (password.isNotEmpty() && !valid) Text("Wemo needs at least 8 characters") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { show = !show }) {
            androidx.compose.material3.Checkbox(checked = show, onCheckedChange = { show = it })
            Text("Show password")
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = { onConnect(password) }, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text("Connect the plug") }
    }
}

@Composable
private fun ConnectingScreen(setup: SetupState, onTryAgain: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (setup.connecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Text("This takes up to a minute. Keep the plug powered and the phone nearby.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
        }
        for (line in setup.log) {
            Text("• $line", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp))
        }
        when (val o = setup.outcome) {
            is SetupOutcome.Failed -> {
                Spacer(Modifier.height(16.dp))
                Text(if (o.badPassword) "Wrong password" else "Setup did not finish", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(4.dp))
                Text(o.message, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onTryAgain, modifier = Modifier.fillMaxWidth()) { Text("Try again") }
                TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel setup") }
                Diagnostics(expandedAtStart = true)
            }
            else -> Unit
        }
    }
}

// 5. Find the plug again on the home network

@Composable
private fun FindAgainScreen(setup: SetupState, onOpen: () -> Unit, onRetry: () -> Unit, onDone: () -> Unit) {
    val connected = setup.outcome as? SetupOutcome.Connected
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            if (connected != null) "The plug joined ${connected.ssid}." else "The plug was set up.",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        when {
            setup.found -> {
                Text("Found it on your network.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onOpen, modifier = Modifier.fillMaxWidth()) { Text("Open the plug") }
            }
            setup.finding -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Back on your Wi-Fi, looking for the plug. It can take a minute to come online.")
                }
            }
            else -> {
                Text(
                    "Not found yet. Make sure the phone is back on the same Wi-Fi network; the plug's light stops blinking once it is connected.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("Look again") }
            }
        }
        TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Done") }
    }
}

// 6. Device detail: toggle, rename, reset

@Composable
private fun DetailScreen(
    plug: PlugState,
    onToggle: (Boolean) -> Unit,
    onRename: (String) -> Unit,
    onReset: (ResetKind) -> Unit,
    onForget: () -> Unit,
) {
    var renaming by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        when (plug.on) {
                            true -> "On"
                            false -> "Off"
                            null -> "Unknown"
                        },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (!plug.reachable) Text("Not reachable", style = MaterialTheme.typography.bodySmall)
                }
                if (plug.busy) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                } else {
                    Switch(checked = plug.on == true, enabled = plug.reachable && plug.on != null, onCheckedChange = onToggle)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Info("Model", plug.model.ifEmpty { "—" })
        Info("Address", "${plug.host}:${plug.port}")
        Info("ID", plug.udn)
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = { renaming = true }, enabled = plug.reachable, modifier = Modifier.fillMaxWidth()) { Text("Rename") }
        OutlinedButton(onClick = { resetting = true }, enabled = plug.reachable, modifier = Modifier.fillMaxWidth()) { Text("Reset…") }
        TextButton(onClick = onForget, modifier = Modifier.fillMaxWidth()) { Text("Forget this plug") }
    }

    if (renaming) {
        var name by rememberSaveable { mutableStateOf(plug.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(32) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                TextButton(onClick = { onRename(name); renaming = false }, enabled = name.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (resetting) {
        var kind by remember { mutableStateOf(ResetKind.WIFI) }
        AlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text("Reset ${plug.name}") },
            text = {
                Column {
                    ResetOption(kind, ResetKind.DATA, "Clear name, icon and rules") { kind = it }
                    ResetOption(kind, ResetKind.WIFI, "Clear Wi-Fi: the plug leaves this network and opens its setup network") { kind = it }
                    ResetOption(kind, ResetKind.FACTORY, "Factory reset: both") { kind = it }
                }
            },
            confirmButton = { TextButton(onClick = { onReset(kind); resetting = false }) { Text("Reset") } },
            dismissButton = { TextButton(onClick = { resetting = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ResetOption(selected: ResetKind, kind: ResetKind, label: String, onSelect: (ResetKind) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onSelect(kind) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected == kind, onClick = { onSelect(kind) })
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Info(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(88.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Notice(text: String) {
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
