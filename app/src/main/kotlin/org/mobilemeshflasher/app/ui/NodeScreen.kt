package org.mobilemeshflasher.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.mobilemeshflasher.app.node.NodeState
import org.mobilemeshflasher.app.node.NodeViewModel
import org.mobilemeshflasher.core.meshcore.Brokers
import org.mobilemeshflasher.core.meshcore.NewNode
import org.mobilemeshflasher.core.meshcore.ObserverFields
import org.mobilemeshflasher.core.meshcore.ObserverStatus
import org.mobilemeshflasher.core.meshcore.PowerFields
import org.mobilemeshflasher.core.meshcore.Reading
import org.mobilemeshflasher.core.meshcore.Role

/** What the screen needs from outside: Android's file choosers and the clipboard. */
class NodeActions(val load: () -> Unit, val save: () -> Unit, val copy: (label: String, text: String, secret: Boolean) -> Unit, val presets: () -> Unit, val map: () -> Unit, val broker: (slot: Int) -> Unit, val observer: () -> Unit, val reporting: () -> Unit, val conduit: () -> Unit, val console: () -> Unit, val copyLog: () -> Unit, val shareLog: () -> Unit, /** For a Conduit's log, which MeshOMatic takes. */ val sendLog: (() -> Unit)?)

private val sectionIcons = mapOf("Identity and location" to Icon.Pin, "Radio" to Icon.Waves, ObserverFields.WIFI to Icon.Wifi, ObserverFields.REPORTS to Icon.Cloud, "Access" to Icon.Lock, "Routing" to Icon.Mesh, "Adverts" to Icon.Send, PowerFields.SECTION to Icon.Battery)

/** The settings of a MeshCore repeater, room server or sensor, built from what the node itself reports. */
@Composable
fun NodeScreen(s: NodeState, vm: NodeViewModel, log: List<String>, act: NodeActions, onBack: () -> Unit) {
    var writing by rememberSaveable { mutableStateOf(false) }
    var keys by rememberSaveable { mutableStateOf(false) }
    var restarting by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val changes = s.changes
    /** Goes up each time the page is to be brought to the admin password. */
    var toPassword by remember { mutableIntStateOf(0) }
    val leave = { if (changes.isNotEmpty()) leaving = true else onBack() }
    androidx.activity.compose.BackHandler(onBack = leave)

    Column(Modifier.fillMaxSize().background(Ink.Bottom).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Node settings", leave, if (s.connected) s.info?.board else "MeshCore repeaters, room servers and sensors") {
            if (s.connected) IconTap(Icon.Refresh, "Read the settings again", Ink.White, !s.busy) { vm.connect() }
        }
        if (s.progress != null) LinearProgressIndicator({ s.progress }, Modifier.fillMaxWidth(), Ink.Blue, Ink.Raised)
        else if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), Ink.Blue, Ink.Raised)
        Status(s)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).page.padding(horizontal = 16.dp, vertical = 14.dp), Arrangement.spacedBy(14.dp)) {
            if (s.connected) {
                Summary(s, act)
                if (s.isConduit) OfAConduit(!s.busy && changes.isEmpty(), act.conduit)
                if (s.firstPassword && changes.none { it.first.key == NewNode.PASSWORD }) PasswordNote { toPassword++ }
                s.observer?.let { ObserverCard(it, s.readings[ObserverFields.PROBE] == Reading.Value(""), s.busy, vm::checkObserver) }
                Actions(s, vm, act, { restarting = true }, { keys = true })
                Form(s, vm, act, toPassword)
                if (!s.isConduit && s.observer == null && (s.info?.role == Role.REPEATER || s.info?.role == Role.ROOM_SERVER)) {
                    val wifi = s.info.bootloader == null                           // only nRF52 boards, which have no Wi-Fi, report one
                    ObserverInvite("An observer also reports what it hears to MQTT brokers over Wi-Fi. This node's firmware cannot. " +
                        if (wifi) "With observer firmware on it, its Wi-Fi and broker settings appear on this screen." else "It takes observer firmware and a board with Wi-Fi, which means an ESP32 one.", act.observer.takeIf { wifi })
                }
            } else if (!s.busy) Welcome(s, vm, act) { keys = true }
            if (log.isNotEmpty()) LogFold(log, act)
            if (changes.isEmpty()) Spacer(Modifier.navigationBarsPadding())
        }
        AnimatedVisibility(changes.isNotEmpty() && s.connected, enter = expandVertically(), exit = shrinkVertically()) {
            Row(Modifier.fillMaxWidth().background(Ink.Card).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                SideButton("Undo", Modifier.weight(0.6f), enabled = !s.busy, onClick = vm::undoEdits)
                MainButton("Review ${changes.size} change${if (changes.size == 1) "" else "s"}", Modifier.weight(1f).tag("review"), Icon.Check, !s.busy) { writing = true }
            }
        }
    }

    if (writing) ReviewChanges(s, changes, { restart -> writing = false; vm.write(restart) }, { writing = false })
    if (keys) IdentityKeys(vm, act, s.connected, s.isConduit) { keys = false }
    if (restarting) Sheet("Restart the node?", { restarting = false }, Icon.Power,
        buttons = { SideButton("Cancel", Modifier.weight(1f)) { restarting = false }; MainButton("Restart", Modifier.weight(1f)) { restarting = false; vm.restart() } }) {
        Body(if (changes.isEmpty()) "It is off the air for a few seconds, and is then read again." else "It is off the air for a few seconds, and is then read again. Your ${changes.size} unwritten change${if (changes.size == 1) " stays" else "s stay"} in the form.")
    }
    if (leaving) Sheet("Leave without writing?", { leaving = false }, Icon.Warning, Ink.Amber,
        buttons = { SideButton("Leave", Modifier.weight(1f)) { leaving = false; onBack() }; MainButton("Stay", Modifier.weight(1f)) { leaving = false } }) {
        Body("${changes.size} change${if (changes.size == 1) " has" else "s have"} not been written to the node, and will be lost.")
    }
    s.notice?.let { Message(it.title, it.text, vm::closeNotice, Icon.Info) }
    if (s.askPreset) PresetAdvice(s, vm, act.presets)
    else if (s.advisePathHash && !writing) PathHashAdvice(vm)
    KeyResults(s, vm, act)
}

/** What is going on, or how the last thing went: under the title, so that it is in view however far the page is scrolled. */
@Composable
private fun Status(s: NodeState) {
    // good news goes away by itself; a fault stays until something else is done
    var seen by remember { mutableStateOf("") }
    LaunchedEffect(s.status, s.busy) { seen = ""; if (!s.busy && !s.failed) { delay(6000); seen = s.status } }
    AnimatedVisibility(s.status.isNotEmpty() && (s.busy || s.failed || s.status != "Connected" && s.status != seen), enter = expandVertically(), exit = shrinkVertically()) {
        Box(Modifier.page.padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (s.busy) Row(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), Ink.Blue, 2.4.dp); Body(s.status, modifier = Modifier.tag("status")) }
            else Note(s.status, if (s.failed) NoteKind.FAULT else NoteKind.GOOD, Modifier.tag("status"))
        }
    }
}

@Composable
private fun Welcome(s: NodeState, vm: NodeViewModel, act: NodeActions, onKeys: () -> Unit) {
    if (s.isConduit) MainButton("Set up this Conduit", Modifier.fillMaxWidth().tag("setUpConduit"), Icon.Sliders, onClick = act.conduit)
    if (s.isMeshtastic) MainButton("Have it report to a map", Modifier.fillMaxWidth().tag("reportThis"), Icon.Cloud, onClick = act.reporting)
    Panel {
        Badge(Icon.Sliders, Ink.Blue, 52.dp)
        Text("Connect to a node", Modifier.padding(top = 14.dp).semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleLarge)
        Body("Plug in a board running MeshCore repeater, room server or sensor firmware. Its settings are read over the cable, and nothing changes until you say so.", Ink.Muted, Modifier.padding(top = 6.dp))
        MainButton("Connect", Modifier.fillMaxWidth().padding(top = 18.dp).tag("connect"), Icon.Plug, onClick = vm::connect)
    }
    ObserverInvite("An observer is a repeater or room server that also reports what it hears to MQTT brokers over Wi-Fi. Flash observer firmware on an ESP32 board, then connect here: its Wi-Fi and brokers are among its settings.", act.observer)
    Panel {
        Text("Not one of those?", color = Ink.White, style = MaterialTheme.typography.titleSmall)
        Body("Companion radios are set up from the MeshCore app, and Meshtastic nodes from the Meshtastic app. What this app can do for a Meshtastic node is have it report to a map.", Ink.Muted, Modifier.padding(top = 4.dp))
        LinkButton("Meshtastic node to a map", Modifier.tag("reporting"), Icon.Cloud, onClick = act.reporting)
        LinkButton("Open the console instead", image = Icon.Terminal, onClick = act.console)
        Text("Want a key that starts with something of yours?", Modifier.padding(top = 10.dp), color = Ink.White, style = MaterialTheme.typography.titleSmall)
        Body("A public key such as C0FFEE… can be made here without a node, to use later or in a companion.", Ink.Muted, Modifier.padding(top = 4.dp))
        LinkButton("Make a key", image = Icon.Key, onClick = onKeys)
    }
}

@Composable
private fun Summary(s: NodeState, act: NodeActions) = Panel(border = Ink.Green.copy(alpha = 0.35f)) {
    val info = s.info ?: return@Panel
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(Icon.Mesh, Ink.Green)
        Column(Modifier.weight(1f)) {
            Text((s.readings["name"] as? Reading.Value)?.value?.ifEmpty { null } ?: "Unnamed node", Modifier.tag("nodeName"), color = Ink.White, style = MaterialTheme.typography.titleMedium)
            Small(if (s.isConduit) "MeshOMatic Conduit" else info.roleText?.replace('_', ' ')?.replaceFirstChar { it.uppercase() } ?: "Role not stated")
        }
    }
    Column(Modifier.padding(top = 14.dp), Arrangement.spacedBy(7.dp)) {
        Fact("Firmware", info.firmware ?: "not stated")
        Fact("Board", info.board ?: "not stated")
        info.bootloader?.let { Fact("Bootloader", it) }
        info.publicKey?.let { key ->
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Copy the public key") { act.copy("Public key", key, false) }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Fact("Public key", key, mono = true) }
                Glyph(Icon.Copy, Ink.Muted, 18.dp)
            }
        }
    }
}

/** What of a Conduit is not on this screen, and the way there. */
@Composable
private fun OfAConduit(enabled: Boolean, onOpen: () -> Unit) = Panel {
    Body("These are its settings as a repeater. Its region, its Wi-Fi and claiming it on MeshOMatic are in its own setup.", Ink.Muted)
    SideButton("Conduit setup", Modifier.fillMaxWidth().padding(top = 12.dp).tag("setUpConduit"), Icon.Cloud, enabled, onClick = onOpen)
    if (!enabled) Small("Write or undo your changes first.", modifier = Modifier.padding(top = 6.dp))
}

/** Whether an observer's reports are getting out: its Wi-Fi, and each broker it reports to. */
@Composable
private fun ObserverCard(o: ObserverStatus, noNetwork: Boolean, busy: Boolean, onCheck: () -> Unit) = Panel(border = if (o.working) Ink.Green.copy(alpha = 0.35f) else Ink.Amber.copy(alpha = 0.4f)) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(Icon.Cloud, if (o.working) Ink.Green else Ink.Amber)
        Column(Modifier.weight(1f)) {
            Text("Observer", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleMedium)
            Small(when { o.working -> "Its reports are getting out"; o.online -> "On Wi-Fi, but no broker has answered yet"; else -> "Not on Wi-Fi" }, modifier = Modifier.tag("observer"))
        }
        IconTap(Icon.Refresh, "Check its connections again", enabled = !busy, onClick = onCheck)
    }
    Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(7.dp)) {
        Fact("Wi-Fi", o.network)
        for (b in o.brokers) Fact(Brokers.named(b.name)?.title ?: b.name, if (!o.online && b.state == ObserverStatus.State.CONNECTING) "waiting for Wi-Fi" else b.text)
        o.trouble?.let { Small(it, Ink.Amber) }
        if (!o.working) Small(if (noNetwork) "It has not been given a Wi-Fi network. Fill one in below." else "After a change or a restart this takes it up to a minute. Then check again.")
    }
}

@Composable
private fun Actions(s: NodeState, vm: NodeViewModel, act: NodeActions, onRestart: () -> Unit, onKeys: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SideButton("Load a file", Modifier.weight(1f), Icon.Folder, !s.busy, onClick = act.load)
        SideButton("Save to a file", Modifier.weight(1f), Icon.Save, !s.busy, onClick = act.save)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SideButton("Set clock", Modifier.weight(1f), Icon.Clock, !s.busy, onClick = vm::setClock)
        SideButton("Send advert", Modifier.weight(1f), Icon.Waves, !s.busy, onClick = vm::advert)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SideButton("Restart", Modifier.weight(1f), Icon.Power, !s.busy, onClick = onRestart)
        SideButton("Identity key", Modifier.weight(1f), Icon.Key, !s.busy, onClick = onKeys)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.Form(s: NodeState, vm: NodeViewModel, act: NodeActions, toPassword: Int) {
    val password = remember { BringIntoViewRequester() }
    val missing = s.fields.filter { s.readings[it.key] == Reading.Unsupported }
    for ((section, fields) in s.shownFields.groupBy { it.section }) {
        // the everyday sections start open, the finer points of routing and timing folded away
        var open by rememberSaveable(section) { mutableStateOf(section in setOf("Identity and location", "Radio", "Access", ObserverFields.WIFI, ObserverFields.REPORTS)) }
        if (toPassword > 0 && fields.any { it.key == NewNode.PASSWORD }) LaunchedEffect(toPassword) {
            if (!open) { open = true; delay(400) }                            // it can only be gone to once it is there
            password.bringIntoView()
        }
        val changed = fields.count { f -> s.changes.any { it.first === f } }
        val wanted = s.firstPassword && fields.any { it.key == NewNode.PASSWORD } && s.changes.none { it.first.key == NewNode.PASSWORD }
        Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
            Fold(section, open, { open = !open }, about = if (section == PowerFields.SECTION && !open) powerSummary(s) else null, image = sectionIcons[section], badge = if (changed > 0) { { Tag("$changed changed", Ink.Blue, true) } } else if (wanted) { { Tag("Password not set", Ink.Amber, true) } } else null) {
                Column(Modifier.padding(top = 4.dp, bottom = 10.dp), Arrangement.spacedBy(16.dp)) {
                    for (f in fields) if (ObserverFields.slotOf(f.key) != null) {
                        // a broker's settings are drawn together, where its first one is
                        val (slot, part) = ObserverFields.slotOf(f.key)!!
                        if (part == "preset") BrokerBox(s, slot, fields.filter { ObserverFields.slotOf(it.key)?.first == slot }, vm) { act.broker(slot) }
                    } else when (f.key) {
                        NewNode.PASSWORD -> Box(Modifier.bringIntoViewRequester(password)) { PasswordField(s, f, vm) }
                        "radio" -> RadioField(s, f, vm, act.presets)
                        PowerFields.RECEIVER -> ReceiverField(s, f, vm)
                        PowerFields.BATTERY -> BatteryField(s, f, vm)
                        "lon" -> { SettingField(s, f, vm); SideButton("Pick it on a map", Modifier.fillMaxWidth().tag("pickOnMap"), Icon.Pin, !s.busy, onClick = act.map) }
                        else -> SettingField(s, f, vm)
                    }
                }
            }
        }
    }
    if (missing.isNotEmpty()) Small("Not offered by this firmware: ${missing.joinToString(", ") { it.label }}.", modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun LogFold(log: List<String>, act: NodeActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        Fold("Log", open, { open = !open }, about = if (open) null else log.last(), image = Icon.Terminal) {
            LogText(log.takeLast(150))
            LogButtons(act.copyLog, act.shareLog, onSend = act.sendLog)
        }
    }
}
