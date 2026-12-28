package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.node.NodeState
import org.mobilemeshflasher.app.node.NodeViewModel
import org.mobilemeshflasher.core.meshcore.Broker
import org.mobilemeshflasher.core.meshcore.Brokers
import org.mobilemeshflasher.core.meshcore.ConfigField
import org.mobilemeshflasher.core.meshcore.ObserverFields
import org.mobilemeshflasher.core.meshcore.ObserverStatus

/** The parts of a broker's settings that few people need, folded away. */
private val seldom = setOf("iata", "topic")

/**
 * One of an observer's brokers: which it is, whether reports are getting through, what the firmware has set for it, and
 * a way to change any of that. [fields] are the settings of this slot that matter as things stand.
 */
@Composable
fun BrokerBox(s: NodeState, slot: Int, fields: List<ConfigField>, vm: NodeViewModel, onChoose: () -> Unit) {
    val preset = fields.first { it.key.endsWith(".preset") }
    val name = s.shown(preset).ifEmpty { ObserverFields.NONE }
    val changed = fields.any { f -> s.changes.any { it.first === f } }
    val used = name != ObserverFields.NONE
    val known = Brokers.named(name)
    // what the node says is about the broker it has, not about one that has only been picked here
    val status = s.observer?.brokers?.firstOrNull { it.slot == slot }?.takeIf { s.held(preset) == name }
    Surface(shape = RoundedCornerShape(14.dp), color = Ink.Raised.copy(alpha = 0.45f), border = BorderStroke(1.dp, if (changed) Ink.Blue.copy(alpha = 0.6f) else Ink.Line)) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().clickable(!s.busy, "Choose a broker", Role.Button, onChoose).tag(preset.key).heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (changed) "Broker $slot  changed" else "Broker $slot", color = if (changed) Ink.Blue else Ink.Muted, style = MaterialTheme.typography.labelMedium)
                    Text(if (used) preset.inWords(name) else "None. Tap to choose one", color = if (used) Ink.White else Ink.Muted, style = MaterialTheme.typography.titleSmall)
                    known?.let { Small(it.host) }
                }
                status?.let { b -> stateTag(b, s.observer.online)?.let { (word, tint) -> Tag(word, tint, true) } }
                Glyph(Icon.Right, Ink.Muted, 18.dp)
            }
            if (used) Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp)) {
                for (f in fields) if (f !== preset && f.key.substringAfter('.') !in seldom) SettingField(s, f, vm)
                BrokerDetails(s, slot, name, known, fields.filter { it.key.substringAfter('.') in seldom }, vm, status)
            }
        }
    }
}

private fun stateTag(b: ObserverStatus.Broker, online: Boolean) = when (b.state) {
    ObserverStatus.State.CONNECTED -> "Connected" to Ink.Green
    ObserverStatus.State.CONNECTING -> if (online) "Connecting" to Ink.Amber else null
    ObserverStatus.State.FAILING -> "Not connected" to Ink.Amber
    ObserverStatus.State.WAITING -> "Incomplete" to Ink.Amber
    ObserverStatus.State.LEFT_OUT -> "Not used" to Ink.Amber
    null -> null
}

/** What the firmware has set for a broker, and the ways to depart from that. */
@Composable
private fun BrokerDetails(s: NodeState, slot: Int, name: String, known: Broker?, extra: List<ConfigField>, vm: NodeViewModel, status: ObserverStatus.Broker?) {
    var open by rememberSaveable(slot, name) { mutableStateOf(false) }
    val other = Brokers.otherAddress(name)
    status?.why?.let { Small(it, Ink.Amber) }
    val stuck = status != null && status.state != ObserverStatus.State.CONNECTED && s.observer?.online == true
    if (other != null && stuck) UseOther(s, slot, other, vm)
    Fold("Details", open, { open = !open }, Modifier.tag("details$slot")) {
        Column(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(12.dp)) {
            if (known != null) {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Fact("Address", known.address)
                    Fact("Login", known.login.words)
                    known.audience?.let { Fact("Audience", it) }
                    if (!known.encrypted) Small("The connection to this broker is not encrypted.", Ink.Amber)
                }
                SideButton("Change these details", Modifier.fillMaxWidth().tag("customise$slot"), Icon.Sliders, !s.busy) { vm.fillIn(known.asCustom(slot)) }
                Small("That makes it a broker of your own, filled in as above. To go back, choose ${known.title} from the list again.")
                if (other != null && !stuck) UseOther(s, slot, other, vm)
            } else if (name != ObserverFields.CUSTOM) Small("The firmware knows this broker, but it is newer than this app, so its details are not shown here.")
            for (f in extra) SettingField(s, f, vm)
        }
    }
}

@Composable
private fun UseOther(s: NodeState, slot: Int, other: Broker, vm: NodeViewModel) = Column {
    SideButton("Use its other address", Modifier.fillMaxWidth(), Icon.Refresh, !s.busy) { vm.fillIn(other.asCustom(slot)) }
    Small("${other.address}, which ${other.title} gives for when the first does not connect.", modifier = Modifier.padding(top = 5.dp))
}

/** Every broker the node's firmware knows, with where it is; one that is in use in another slot cannot be picked twice. */
@Composable
fun BrokerPicker(s: NodeState, slot: Int, onPick: (ConfigField, String) -> Unit, onBack: () -> Unit) {
    val field = s.fields.firstOrNull { it.key == "mqtt$slot.preset" }
    if (field == null) { LaunchedEffect(Unit) { onBack() }; return }          // the app was closed meanwhile, and the node has to be read again
    val now = s.shown(field)
    val elsewhere = s.fields.mapNotNull { f -> ObserverFields.slotOf(f.key)?.takeIf { (n, part) -> part == "preset" && n != slot }?.let { s.shown(f) to it.first } }.toMap()
    fun row(name: String): Pick {
        val b = Brokers.named(name)
        val taken = elsewhere[name].takeIf { name != ObserverFields.NONE && name != ObserverFields.CUSTOM }
        val about = when {
            taken != null -> "Already your broker $taken"
            name == ObserverFields.NONE -> "Leave this place empty"
            name == ObserverFields.CUSTOM -> "Fill in the address and login yourself"
            else -> b?.address
        }
        return Pick(field.inWords(name), about, "$name ${field.inWords(name)} ${b?.address.orEmpty()}".lowercase(), name == now, taken == null) { onPick(field, name) }
    }
    val (own, listed) = field.choices.partition { it == ObserverFields.NONE || it == ObserverFields.CUSTOM }
    PickList("Broker $slot", "The brokers this node's firmware knows", "Search by name or address", "" to own.map(::row), listed.map(::row).sortedBy { it.title.lowercase() }, onBack)
}
