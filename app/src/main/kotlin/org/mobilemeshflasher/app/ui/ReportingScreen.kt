package org.mobilemeshflasher.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.node.ReportingState
import org.mobilemeshflasher.app.node.ReportingViewModel
import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware
import org.mobilemeshflasher.core.meshtastic.MeshtasticSettings
import org.mobilemeshflasher.core.meshtastic.Reporting

/** Has a Meshtastic node send what it hears to an MQTT server, from which maps and dashboards take it. */
@Composable
fun ReportingScreen(s: ReportingState, vm: ReportingViewModel, log: List<String>, onCopyLog: () -> Unit, onShareLog: () -> Unit, onBack: () -> Unit) {
    var writing by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val changes = s.changes
    val leave = { if (changes.isNotEmpty()) leaving = true else onBack() }
    BackHandler(onBack = leave)
    Column(Modifier.fillMaxSize().background(Ink.Bottom).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Report to a map", leave, "For a node that runs Meshtastic") { if (s.connected) IconTap(Icon.Refresh, "Read the settings again", Ink.White, !s.busy, onClick = vm::connect) }
        if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), Ink.Blue, Ink.Raised)
        // under the title, so that it is in view however far the page is scrolled
        if (s.busy || s.status.isNotEmpty() && s.status != "Connected") Box(Modifier.page.padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (s.busy) Row(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), Ink.Blue, 2.4.dp); Body(s.status, modifier = Modifier.tag("status")) }
            else Note(s.status, if (s.failed) NoteKind.FAULT else NoteKind.GOOD, Modifier.tag("status"))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).page.padding(horizontal = 16.dp, vertical = 14.dp), Arrangement.spacedBy(14.dp)) {
            val node = s.node
            if (node == null) { if (!s.busy) Before(vm::connect) } else {
                Summary(node)
                if (!s.connected && !s.busy) MainButton("Connect", Modifier.fillMaxWidth().tag("connect"), Icon.Plug, onClick = vm::connect)
                if (s.connected) Connection(s, node, vm::check)
                if (node.managed) Note("Whoever manages this node has switched off changing its settings over USB.", NoteKind.WARNING, title = "Managed node")
                Form(s, node, vm)
            }
            if (log.isNotEmpty()) Log(log, onCopyLog, onShareLog)
            if (changes.isEmpty()) Spacer(Modifier.navigationBarsPadding())
        }
        AnimatedVisibility(changes.isNotEmpty() && s.connected, enter = expandVertically(), exit = shrinkVertically()) {
            Row(Modifier.fillMaxWidth().background(Ink.Card).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                SideButton("Undo", Modifier.weight(0.6f), enabled = !s.busy, onClick = vm::undo)
                MainButton("Review ${changes.size} change${if (changes.size == 1) "" else "s"}", Modifier.weight(1f).tag("review"), Icon.Check, !s.busy) { writing = true }
            }
        }
    }
    if (writing) Review(s, { writing = false; vm.write() }) { writing = false }
    if (leaving) Sheet("Leave without writing?", { leaving = false }, Icon.Warning, Ink.Amber,
        buttons = { SideButton("Leave", Modifier.weight(1f)) { leaving = false; onBack() }; MainButton("Stay", Modifier.weight(1f)) { leaving = false } }) {
        Body("${changes.size} change${if (changes.size == 1) " has" else "s have"} not been written to the node, and will be lost.")
    }
}

@Composable
private fun Before(onConnect: () -> Unit) {
    Panel {
        Badge(Icon.Cloud, Ink.Blue, 52.dp)
        Text("Pass on what a node hears", Modifier.padding(top = 14.dp).semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleLarge)
        Body("A Meshtastic node with Wi-Fi can send what it hears to an MQTT server. That is how Meshtastic's own map and many local maps and dashboards get their data; some call such a node an ingestor. It needs no special firmware.", Ink.Muted, Modifier.padding(top = 6.dp))
        MainButton("Connect", Modifier.fillMaxWidth().padding(top = 18.dp).tag("connect"), Icon.Plug, onClick = onConnect)
    }
    Panel {
        Text("Feeding PotatoMesh?", color = Ink.White, style = MaterialTheme.typography.titleSmall)
        Body("It works the other way round: a program of its own, on a computer, reads the node over Wi-Fi, Bluetooth or USB. For that, only switch on Wi-Fi here.", Ink.Muted, Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Summary(n: MeshtasticSettings) = Panel(border = Ink.Green.copy(alpha = 0.35f)) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(Icon.Mesh, Ink.Green)
        Column(Modifier.weight(1f)) {
            Text(n.info.longName?.ifBlank { null } ?: "Unnamed node", Modifier.tag("nodeName"), color = Ink.White, style = MaterialTheme.typography.titleMedium)
            Small(listOfNotNull("Meshtastic ${n.info.firmwareVersion.orEmpty()}".trim(), MeshtasticHardware.find(n.info).targets.map { it.name }.distinct().singleOrNull()).joinToString("  ·  "))
        }
    }
}

/** Whether the reports are getting out, as the node itself sees it. */
@Composable
private fun Connection(s: ReportingState, n: MeshtasticSettings, onCheck: () -> Unit) {
    val now = n.reporting
    if (!now.on && !now.wifi) return
    val c = s.connection
    val good = c != null && c.network && (c.server || !now.on)
    Panel(border = if (good) Ink.Green.copy(alpha = 0.35f) else Ink.Amber.copy(alpha = 0.4f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(Icon.Cloud, if (good) Ink.Green else Ink.Amber)
            Column(Modifier.weight(1f)) {
                Text("Connection", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleMedium)
                Small(when {
                    now.on && now.throughPhone -> "It reports through the Meshtastic app on a phone, while that is connected"
                    good -> if (now.on) "Its reports are getting out" else "On Wi-Fi"
                    c == null -> "The node does not say"
                    c.network -> "On its network, but the server has not let it in yet"
                    else -> "Not on its network"
                }, modifier = Modifier.tag("connection"))
            }
            IconTap(Icon.Refresh, "Check its connection again", enabled = !s.busy, onClick = onCheck)
        }
        if (c != null && !now.throughPhone) Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(7.dp)) {
            Fact(if (c.wifi != null) "Wi-Fi" else "Network", listOfNotNull(if (c.network) "connected" else "not connected", c.address, c.signal?.takeIf { c.network }?.let { "$it dBm" }).joinToString(", "))
            if (now.on) Fact("Server", if (c.server) "connected" else "not connected")
            if (!good) Small("After a change or a restart this takes it up to a minute. Then check again.")
        }
    }
}

@Composable
private fun Form(s: ReportingState, n: MeshtasticSettings, vm: ReportingViewModel) {
    val f = s.form
    val on = !s.busy && s.connected && !n.managed
    val plain = KeyboardOptions(KeyboardCapitalization.None, false)
    fun marked(what: (Reporting) -> Any?) = what(f) != what(n.reporting)
    if (n.hasWifi) Section("Wi-Fi", Icon.Wifi) {
        ToggleRow("Use Wi-Fi", "While it is on, the node's Bluetooth is off. The Meshtastic app then reaches it over the same Wi-Fi, or USB.", f.wifi, Modifier.tag("wifi"), enabled = on) { v -> vm.edit { it.copy(wifi = v) } }
        if (f.wifi) {
            Entry(f.network, { v -> vm.edit { it.copy(network = v) } }, Modifier.tag("ssid"), "Wi-Fi name", about = "A 2.4\u00A0GHz network; most of these boards cannot use 5\u00A0GHz", marked = marked { it.network }, enabled = on, keyboard = plain)
            Entry(f.networkPassword.orEmpty(), { v -> vm.edit { it.copy(networkPassword = v.ifEmpty { null }) } }, Modifier.tag("psk"), "Wi-Fi password", if (n.hasNetworkPassword) "Leave empty to keep the current one" else "", marked = f.networkPassword != null, enabled = on, keyboard = plain)
        }
    }
    Section("Reports", Icon.Cloud) {
        if (!n.hasInternet) Small("This board has no Wi-Fi. It can report through a phone that runs the Meshtastic app and stays connected to it.", Ink.Amber)
        // a board that cannot go online by itself is set to use a phone along with the rest
        ToggleRow("Report to an MQTT server", "Sends on what the node hears on the channels chosen below", f.on, Modifier.tag("mqtt"), enabled = on) { v -> vm.edit { it.copy(on = v, throughPhone = if (v && !n.hasInternet) true else it.throughPhone, onMap = it.onMap && v) } }
        if (f.on) {
            Choice("Server", listOf(false, true), f.ownServer, { if (it) "Another server" else "Meshtastic's public server" }, Modifier.tag("server"), if (f.ownServer) "Whoever runs the map gives you its address and login" else "Feeds Meshtastic's own map. Its login is the same for everybody and is filled in.",
                marked = marked { it.ownServer }, enabled = on) { own -> vm.edit { if (own) it.withOwnServer() else it.withPublicServer() } }
            if (f.ownServer) {
                val keeps = n.hasPassword && n.reporting.ownServer
                Entry(f.server, { v -> vm.edit { it.copy(server = v) } }, Modifier.tag("address"), "Address", "mqtt.example.org", marked = marked { it.server }, enabled = on, keyboard = plain)
                Entry(f.user, { v -> vm.edit { it.copy(user = v) } }, Modifier.tag("user"), "User name", marked = marked { it.user }, enabled = on, keyboard = plain)
                Entry(f.password.orEmpty(), { v -> vm.edit { it.copy(password = if (v.isEmpty() && keeps) null else v) } }, Modifier.tag("password"), "Password", if (keeps && f.password == null) "Leave empty to keep the current one" else "", marked = !f.password.isNullOrEmpty(), enabled = on, keyboard = plain)
                ToggleRow("Encrypted connection (TLS)", "Only if the server offers it", f.tls, Modifier.tag("tls"), enabled = on) { v -> vm.edit { it.copy(tls = v) } }
            }
            Entry(f.root, { v -> vm.edit { it.copy(root = v) } }, Modifier.tag("root"), "Root topic", "msh", "Where on the server the reports go, usually msh/ and the region, such as msh/US. Local maps often ask for one of their own", marked = marked { it.root }, enabled = on, keyboard = plain)
            if (n.hasInternet && (f.throughPhone || n.reporting.throughPhone)) ToggleRow("Through a phone", "Uses the Meshtastic app's connection instead of the node's own", f.throughPhone, Modifier.tag("proxy"), enabled = on) { v -> vm.edit { it.copy(throughPhone = v) } }
        }
    }
    if (f.on) Section("What it reports", Icon.Mesh) {
        for (c in f.channels) ToggleRow(c.title, if (c.primary) "The channel positions and most messages are on" else null, c.uplink, Modifier.tag("channel${c.index}"), enabled = on) { v -> vm.edit { r -> r.copy(channels = r.channels.map { if (it.index == c.index) it.copy(uplink = v) else it }) } }
        Small("The server gets everything heard on a channel, other people's messages and positions among it. Anyone who has the channel's key can read them, and the default channel's key is public.")
        ToggleRow("Show this node on the map", "Sends its name and a rough position to the server for anyone to see. It needs a position: from a GPS, or set in the Meshtastic app", f.onMap, Modifier.tag("onMap"), enabled = on) { v -> vm.edit { it.copy(onMap = v) } }
    }
}

@Composable
private fun Section(title: String, image: androidx.compose.ui.graphics.vector.ImageVector, content: @Composable ColumnScope.() -> Unit) = Panel(padding = PaddingValues(18.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(image, Ink.Blue, 22.dp)
        Text(title, Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleSmall)
    }
    Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(14.dp), content = content)
}

/** Every change, with what it replaces, before anything is sent. */
@Composable
private fun Review(s: ReportingState, onWrite: () -> Unit, onNo: () -> Unit) {
    val problem = s.form.problem()
    Sheet(if (problem != null) "Something needs fixing first" else "Write to the node?", onNo, if (problem != null) Icon.Fault else Icon.Sliders, if (problem != null) Ink.Red else Ink.Blue, buttons = {
        SideButton(if (problem != null) "Back to the form" else "Cancel", Modifier.weight(if (problem != null) 1f else 0.7f), onClick = onNo)
        if (problem == null) MainButton("Write", Modifier.weight(1f).tag("write"), Icon.Check, onClick = onWrite)
    }) {
        if (problem != null) { Body(problem); return@Sheet }
        for (c in s.changes) Column {
            Text(c.label, color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
            c.from?.let { Small("was $it") }
            Body(c.to, Ink.White)
        }
        if (s.form.wifi && s.node?.reporting?.wifi == false) Note("Its Bluetooth goes off. To get it back, switch Wi-Fi off here.", NoteKind.WARNING)
        Small("The node restarts to take this up, and is then read again to check.")
    }
}

@Composable
private fun Log(log: List<String>, onCopy: () -> Unit, onShare: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        Fold("Log", open, { open = !open }, about = if (open) null else log.last(), image = Icon.Terminal) {
            LogText(log.takeLast(100))
            Row { LinkButton("Copy", image = Icon.Copy, onClick = onCopy); LinkButton("Share", image = Icon.Share, onClick = onShare) }
        }
    }
}
