package org.mobilemeshflasher.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon as M3Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.mobilemeshflasher.app.node.ConduitState
import org.mobilemeshflasher.app.node.ConduitViewModel
import org.mobilemeshflasher.core.conduit.ConduitClaim
import org.mobilemeshflasher.core.conduit.ConduitFeed
import org.mobilemeshflasher.core.conduit.ConduitPreset
import org.mobilemeshflasher.core.conduit.ConduitSetup
import org.mobilemeshflasher.core.meshcore.MeshCoreFields

/** What the screen needs from outside. */
class ConduitActions(val map: () -> Unit, /** Its settings as a repeater, on the screen for those. */ val repeater: () -> Unit, val open: (String) -> Unit, val copy: (label: String, text: String) -> Unit, /** Has the site asked about the Conduit, once the app may go online. */ val askSite: () -> Unit, val copyLog: () -> Unit, val shareLog: () -> Unit)

/** Sets up a MeshOMatic Conduit: its radio, its name, its Wi-Fi, and then how to claim it on the site. */
@Composable
fun ConduitScreen(s: ConduitState, vm: ConduitViewModel, log: List<String>, act: ConduitActions, onBack: () -> Unit) {
    var leaving by rememberSaveable { mutableStateOf(false) }
    var complaint by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = rememberSaveable(s.ready, saver = ScrollState.Saver) { ScrollState(0) }          // the last page starts at its top
    val leave = { if (s.connected && !s.ready && s.form != s.held && !s.isNew) leaving = true else onBack() }
    BackHandler(onBack = leave)
    val owner = LocalLifecycleOwner.current
    // the person goes to the site and comes back: it is asked again then, and not while the app is out of sight
    LaunchedEffect(s.ready, s.asking, owner) { if (s.ready && s.asking) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.watchClaim() } }
    Column(Modifier.fillMaxSize().background(Ink.Bottom).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Set up a Conduit", leave, "For the MeshOMatic site")
        if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), Ink.Blue, Ink.Raised)
        if (s.busy || s.failed) Box(Modifier.page.padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (s.busy) Row(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), Ink.Blue, 2.4.dp); Body(s.status, modifier = Modifier.tag("status")) }
            else Note(s.status, NoteKind.FAULT, Modifier.tag("status"))
        }
        Column(Modifier.weight(1f).verticalScroll(scroll).page.padding(horizontal = 16.dp, vertical = 14.dp), Arrangement.spacedBy(14.dp)) {
            when {
                s.ready -> Claim(s, act, vm::again)
                s.info == null -> if (!s.busy) Before(vm::connect)
                else -> {
                    About(s)
                    if (!s.connected && !s.busy) MainButton("Connect", Modifier.fillMaxWidth().tag("connect"), Icon.Plug, onClick = vm::connect)
                    // while it is still being read there is nothing to fill in yet
                    if (s.publicKey != null || s.held.radio.isNotEmpty()) Form(s, vm, act)
                    if (s.connected && !s.isNew && s.held.radio.isNotEmpty()) AsRepeater(!s.busy && !s.changed, act.repeater)
                }
            }
            if (log.isNotEmpty()) LogFold(log, act)
        }
        if (s.connected && !s.ready && s.held.radio.isNotEmpty()) Row(Modifier.fillMaxWidth().background(Ink.Card).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 11.dp)) {
            MainButton("Write it and go online", Modifier.weight(1f).tag("write"), Icon.Check, !s.busy) { complaint = s.form.problem(s.board); if (complaint == null) vm.write() }
        }
    }
    complaint?.let { Message("Something needs filling in", it, { complaint = null }, Icon.Info, Ink.Amber, "Back to the form") }
    if (leaving) Sheet("Leave without writing?", { leaving = false }, Icon.Warning, Ink.Amber,
        buttons = { SideButton("Leave", Modifier.weight(1f)) { leaving = false; onBack() }; MainButton("Stay", Modifier.weight(1f)) { leaving = false } }) { Body("What you changed has not been written to the Conduit, and will be lost.") }
}

@Composable
private fun Before(onConnect: () -> Unit) = Panel {
    Badge(Icon.Mesh, Ink.Blue, 52.dp)
    Text("Set up a Conduit", Modifier.padding(top = 14.dp).semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleLarge)
    Body("Plug in a board with MeshOMatic's Conduit firmware on it. You need the name and password of a 2.4\u00A0GHz Wi-Fi network, and a free account at map.meshomatic.net to claim it with afterwards.", Ink.Muted, Modifier.padding(top = 6.dp))
    MainButton("Connect", Modifier.fillMaxWidth().padding(top = 18.dp).tag("connect"), Icon.Plug, onClick = onConnect)
}

@Composable
private fun About(s: ConduitState) = Panel(border = Ink.Green.copy(alpha = 0.35f)) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(Icon.Mesh, Ink.Green)
        Column(Modifier.weight(1f)) {
            Text(s.board?.name ?: s.info!!.hardware, Modifier.tag("conduit"), color = Ink.White, style = MaterialTheme.typography.titleMedium)
            Small("Conduit firmware ${s.info!!.version}")
        }
    }
    if (s.isNew) Small("New: fill in what is below, and it goes online.", modifier = Modifier.padding(top = 10.dp))
    s.info!!.fault?.let { Note(it, NoteKind.FAULT, Modifier.padding(top = 10.dp).tag("fault")) }
    if (s.board?.tested == false) Small("MeshOMatic has not tried its firmware on this board yet, and calls it experimental.", Ink.Amber, Modifier.padding(top = 6.dp))
}

@Composable
private fun Section(title: String, image: ImageVector, content: @Composable ColumnScope.() -> Unit) = Panel(padding = PaddingValues(18.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(image, Ink.Blue, 22.dp)
        Text(title, Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleSmall)
    }
    Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(14.dp), content = content)
}

private val plain = KeyboardOptions(KeyboardCapitalization.None, false)

@Composable
private fun Form(s: ConduitState, vm: ConduitViewModel, act: ConduitActions) {
    val f = s.form
    val on = s.connected && !s.busy
    Section("Radio", Icon.Waves) {
        // without the site's list, the app's own does; that has no time limits, so the firmware's stays
        val presets = s.presets.ifEmpty { MeshCoreFields.presets.map { ConduitPreset(it.title, it.radio, null) } }
        val chosen = presets.firstOrNull { MeshCoreFields.normaliseRadio(it.radio) == f.radio }
        val other = f.radio.takeIf { it.isNotEmpty() && chosen == null }?.let { ConduitPreset(it, it, null) }
        Choice("Radio preset", listOfNotNull(other) + presets, other ?: chosen, { it?.label ?: "Choose what your local mesh uses" }, Modifier.tag("preset"),
            if (chosen != null || other != null) chosenRadio(f) else "Nodes only hear each other on the same settings", if (f.radio.isEmpty()) Ink.Amber else Ink.Muted, marked = f.radio != s.held.radio && f.radio.isNotEmpty(), enabled = on) { it?.let(vm::choose) }
        Entry(f.region, { v -> vm.edit { it.copy(region = v.trim().uppercase()) } }, Modifier.tag("region"), "Region code", "DEN", "The nearest airport's three letters, or your area's own code. It decides which area's maps your reports go to; the site only takes codes it knows", marked = f.region != s.held.region, enabled = on,
            keyboard = KeyboardOptions(KeyboardCapitalization.Characters, false))
        val board = s.board
        if (board != null) Choice("Transmit power", board.power.toList(), f.power ?: board.startPower, { "$it dBm" + if (board.amplifier > 0) ", about ${board.atAntenna(it)} at the antenna" else "" }, Modifier.tag("power"),
            "The radio chip's setting. MeshOMatic suggests starting at ${board.startPower}${if (board.amplifier > 0) "; this board's amplifier adds about ${board.amplifier} dB" else ""}. Keep to what your country allows", marked = f.power != s.held.power, enabled = on) { v -> vm.edit { it.copy(power = v) } }
    }
    Section("Name and place", Icon.Pin) {
        Entry(f.name, { v -> vm.edit { it.copy(name = v) } }, Modifier.tag("name"), "Name", marked = f.name != s.held.name, enabled = on, keyboard = KeyboardOptions(KeyboardCapitalization.Words, false))
        Entry(f.password.orEmpty(), { v -> vm.edit { it.copy(password = v.ifEmpty { null }) } }, Modifier.tag("password"), "Admin password", if (s.isNew) "Not set yet" else "Leave empty to keep the current one",
            if (s.isNew) "Every new Conduit has “${ConduitSetup.FIRST_PASSWORD}”. Anyone on the mesh can log in with that, so give it your own" else "Up to 15 characters", marked = f.password != null, enabled = on, keyboard = plain, wanted = s.isNew && f.password == null)
        Small("Its place is optional, and public: other people's maps show it. A spot nearby keeps your home private and still helps the mesh.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Entry(f.latitude, { v -> vm.edit { it.copy(latitude = v) } }, Modifier.weight(1f).tag("lat"), "Latitude", marked = f.latitude != s.held.latitude, enabled = on, keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            Entry(f.longitude, { v -> vm.edit { it.copy(longitude = v) } }, Modifier.weight(1f).tag("lon"), "Longitude", marked = f.longitude != s.held.longitude, enabled = on, keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        SideButton("Pick it on a map", Modifier.fillMaxWidth().tag("pickOnMap"), Icon.Pin, on, onClick = act.map)
    }
    Section("Wi-Fi", Icon.Wifi) {
        Entry(f.network, { v -> vm.edit { it.copy(network = v) } }, Modifier.tag("ssid"), "Wi-Fi name", about = "A 2.4\u00A0GHz network without a sign-in page", marked = f.network != s.held.network, enabled = on, keyboard = plain)
        Entry(f.networkPassword.orEmpty(), { v -> vm.edit { it.copy(networkPassword = v.ifEmpty { null }) } }, Modifier.tag("psk"), "Wi-Fi password", if (s.isNew) "Empty for an open network" else "Leave empty to keep the current one", marked = f.networkPassword != null, enabled = on, keyboard = plain)
    }
}

private fun chosenRadio(f: ConduitSetup): String = f.radio.split(',').let { r -> "${r[0]} MHz, ${r[1]} kHz, SF${r[2]}, CR${r[3]}" } + f.dutyPercent?.let { ". It transmits at most $it% of the time" }.orEmpty()

/** The way to what a Conduit has in common with any other repeater. */
@Composable
private fun AsRepeater(enabled: Boolean, onOpen: () -> Unit) = Panel {
    Text("It is a repeater as well", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleSmall)
    Body("Whether it repeats, how far floods go, its adverts, delays and guest password are with the settings of any other node.", Ink.Muted, Modifier.padding(top = 4.dp))
    SideButton("Repeater settings", Modifier.fillMaxWidth().padding(top = 12.dp).tag("asRepeater"), Icon.Sliders, enabled, onClick = onOpen)
    if (!enabled) Small("Write what you changed above first.", modifier = Modifier.padding(top = 6.dp))
}

/** The last step, which is the site's: only a signed-in person can say whose a Conduit is. */
@Composable
private fun Claim(s: ConduitState, act: ConduitActions, onSettings: () -> Unit) {
    Panel(border = Ink.Green.copy(alpha = 0.45f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(Icon.CheckRing, Ink.Green)
            Column(Modifier.weight(1f)) {
                Text("${s.held.name} is online", Modifier.tag("online").semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleMedium)
                Small(listOfNotNull(s.board?.name, s.address).joinToString("  ·  "))
            }
        }
    }
    if (s.claim == ConduitClaim.CLAIMED) Claimed(s, act) else ToClaim(s, act)
    Panel {
        Text("Good to know", color = Ink.White, style = MaterialTheme.typography.titleSmall)
        Body("It can be unplugged from the phone now and put where it is to stay, within reach of the same Wi-Fi. It updates its own firmware; you can switch that off on the site.", Ink.Muted, Modifier.padding(top = 4.dp))
        if (s.connected) {
            LinkButton("Back to its settings", image = Icon.Sliders, onClick = onSettings)
            LinkButton("Repeater settings", Modifier.tag("asRepeater"), Icon.Mesh, onClick = act.repeater)
        }
    }
}

@Composable
private fun Claimed(s: ConduitState, act: ConduitActions) = Panel(border = Ink.Green.copy(alpha = 0.45f)) {
    Text("It has been claimed", Modifier.tag("claimed").semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleLarge)
    Body("MeshOMatic says this Conduit belongs to an account. If that is yours, there is nothing more to do, and no code to enter: it is in your list on the site.", modifier = Modifier.padding(top = 10.dp))
    Small("You did not claim it just now? The site knows a board again after a fresh installation, and gives it back to the account it was on.", modifier = Modifier.padding(top = 8.dp))
    Small("If it is not in your list, it is on somebody else's account. They can release it on the site.", modifier = Modifier.padding(top = 6.dp))
    SideButton("See it on MeshOMatic", Modifier.fillMaxWidth().padding(top = 14.dp).tag("openSite"), Icon.Outside) { act.open(ConduitFeed.MINE) }
    if (s.address != null) LinkButton("Open the Conduit's own page", Modifier.tag("ownPage"), Icon.Outside) { act.open("http://${s.address}/") }
}

@Composable
private fun ToClaim(s: ConduitState, act: ConduitActions) = Panel {
    Text("Last step: make it yours", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleLarge)
    if (s.code != null) {
        Code(s.code) { act.copy("Code", s.code) }
        Small("Its code: tap it to copy it. A board with a screen shows it too, and so does the Conduit's own page. It changes every hour: if this one is not accepted, look there.", modifier = Modifier.padding(top = 8.dp))
    } else {
        Body("Its code has six characters. A board with a screen shows it, and so does the Conduit's own page, which the phone can open on the same Wi-Fi.", modifier = Modifier.padding(top = 10.dp).tag("noCode"))
    }
    if (s.address != null) LinkButton("Open the Conduit's own page", Modifier.tag("ownPage"), Icon.Outside) { act.open("http://${s.address}/") }
    if (s.claim == ConduitClaim.CODE_THERE) Note("MeshOMatic has the code. It can be entered now.", NoteKind.GOOD, Modifier.padding(top = 8.dp).tag("claimState"))
    else if (s.claim == ConduitClaim.CODE_NOT_THERE) {
        if (!s.overdue) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), Ink.Blue, 2.2.dp); Small("MeshOMatic does not have the code yet. That takes up to a minute; wait for it before you enter the code.", Ink.White, Modifier.tag("claimState")) }
        else Note("MeshOMatic has still not heard from it. Its region code is “${s.held.region}”: the site only takes reports under an airport's code, or one of an area it covers. Check that, and that the Wi-Fi reaches the internet.", NoteKind.WARNING, Modifier.padding(top = 8.dp).tag("claimState"))
    } else {
        Small("Has this board been on your account before? Then the site usually gives it back to you by itself, even after a fresh installation, and does not want a code. Ask it first.", Ink.White, Modifier.padding(top = 10.dp).tag("claimedBefore"))
        SideButton("Ask the site how it stands", Modifier.fillMaxWidth().padding(top = 10.dp).tag("askSite"), Icon.Cloud, onClick = act.askSite)
        Small("The app then shows when the code can be entered, and when the site has taken it. For that it sends the Conduit's public key, which the site gets from the Conduit as well.", modifier = Modifier.padding(top = 6.dp))
    }
    Column(Modifier.padding(top = 14.dp), Arrangement.spacedBy(10.dp)) {
        Instruction(1, "Keep the phone on the same Wi-Fi as the Conduit, and tap the button below. " + (if (s.code != null) "It copies the code and opens" else "It opens") + " the site at your own Conduits. Sign in there, or make a free account.")
        Instruction(2, "Tap “+ Add Conduit (pairing code)”.")
        Instruction(3, (if (s.code != null) "Hold your finger on the box and paste the code" else "Enter the code") + ", then tap “Claim”, once.")
    }
    MainButton(if (s.code != null) "Copy the code and open the site" else "Open MeshOMatic", Modifier.fillMaxWidth().padding(top = 16.dp).tag("openSite"), Icon.Outside) { s.code?.let { act.copy("Code", it) }; act.open(ConduitFeed.MINE) }
    Small("This page stays as it is while you are there. Should the site open somewhere else, look for “Conduits & Observers” in its menu, and in there for “My Conduits & Observers”.", modifier = Modifier.padding(top = 8.dp))
    Small("“Code not recognised”? See whether the Conduit is in your list all the same: a code is of no use once the board has an owner. If it is not there, wait half a minute and try again.", modifier = Modifier.padding(top = 8.dp))
    Small("The app has no part in your account there.", modifier = Modifier.padding(top = 8.dp))
}

/** The pairing code, which is copied by tapping it. */
@Composable
private fun Code(code: String, onCopy: () -> Unit) = Row(
    Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.Blue.copy(alpha = 0.10f)).border(1.dp, Ink.Blue.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
        .clickable(onClickLabel = "Copy the code", role = Role.Button, onClick = onCopy).tag("code").padding(horizontal = 16.dp, vertical = 10.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Text(code.chunked(3).joinToString(" "), Modifier.weight(1f), color = Ink.Blue, fontFamily = Oxanium, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = 3.sp)
    M3Icon(Icon.Copy, null, Modifier.size(20.dp), Ink.Blue)
    Text("Copy", color = Ink.Blue, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun LogFold(log: List<String>, act: ConduitActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        Fold("Log", open, { open = !open }, about = if (open) null else log.last(), image = Icon.Terminal) {
            LogText(log.takeLast(100))
            Row { LinkButton("Copy", image = Icon.Copy, onClick = act.copyLog); LinkButton("Share", image = Icon.Share, onClick = act.shareLog) }
        }
    }
}
