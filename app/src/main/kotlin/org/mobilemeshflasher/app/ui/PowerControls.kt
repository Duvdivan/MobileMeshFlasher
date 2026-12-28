package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.node.NodeState
import org.mobilemeshflasher.app.node.NodeViewModel
import org.mobilemeshflasher.core.meshcore.ConfigField
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.PowerFields
import org.mobilemeshflasher.core.meshcore.PowerFields.Receiver

/** What the node says about how [f] is working out, as long as it is about the value on the screen. */
@Composable
fun NowLine(s: NodeState, f: ConfigField) {
    if (f.key !in s.edits) s.now(f)?.let { Small("Now: $it", Ink.Green, Modifier.tag("now.${f.key}")) }
}

/** The power section in a line, for when it is folded away. */
fun powerSummary(s: NodeState): String? {
    val shown = s.shownFields.filter { it.section == PowerFields.SECTION }.associateBy { it.key }
    val sleep = shown[PowerFields.MCU]?.let { s.held(it) } ?: return null
    val asleep = shown[PowerFields.RECEIVER]?.let { s.now(it) }?.let { Regex("""asleep (\d+)%""").find(it)?.groupValues?.get(1) }
    val battery = shown[PowerFields.BATTERY]?.let { s.now(it) }?.let { Regex("""at ([\d.]+ V)""").find(it)?.groupValues?.get(1) }
    return listOfNotNull(if (sleep == "on") "Sleeps between packets" else "Always awake", asleep?.let { "receiver asleep $it%" }, battery?.let { "battery $it" }).joinToString("  ·  ")
}

private const val BY_LEVEL = "level"
private const val BY_TIMES = "times"

/** How the receiver sleeps: one of the firmware's named settings, a level, or exact times. */
@Composable
fun ReceiverField(s: NodeState, f: ConfigField, vm: NodeViewModel) {
    val value = s.shown(f)
    val marked = s.changes.any { it.first === f }
    val r = Receiver.parse(value)
    val way = when (r) { is Receiver.Mode -> r.name; is Receiver.Level -> BY_LEVEL; is Receiver.Times -> BY_TIMES; null -> value }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column {
            Choice(f.label, (PowerFields.receiverModes.keys + BY_LEVEL + BY_TIMES + way).distinct(), way, { w -> PowerFields.receiverModes[w] ?: when (w) { BY_LEVEL -> "By level…"; BY_TIMES -> "Exact times…"; else -> w.ifEmpty { "Not read from the node" } } }, Modifier.tag(f.key),
                when (way) {
                    BY_LEVEL -> "1 sleeps the least and 8 the most. 9 and 10 go past the radio chip's timing rules, and 10 loses some packets."
                    BY_TIMES -> "The receiver listens, then sleeps, over and over. A packet whose preamble falls within one sleep is missed."
                    else -> PowerFields.aboutReceiverMode(way).ifEmpty { null }
                }, if (way == "overdrive" || way == "riskyWorkingMax" || way == BY_TIMES) Ink.Amber else Ink.Muted, marked, !s.busy) { w ->
                vm.edit(f, when (w) { BY_LEVEL -> Receiver.Level(6, 16).command(); BY_TIMES -> Receiver.Times(65_625, 60_000).command(); else -> w })
            }
            NowLine(s, f)
        }
        if (r is Receiver.Level) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Choice("Level", PowerFields.levels.toList(), r.level, { "$it" }, Modifier.weight(0.6f), marked = marked, enabled = !s.busy) { vm.edit(f, r.copy(level = it).command()) }
            Choice("Catches preambles of", listOf(16, 32, null), r.preamble, { it?.let { n -> "$n symbols" } ?: "Automatic" }, Modifier.weight(1f), marked = marked, enabled = !s.busy) { vm.edit(f, r.copy(preamble = it).command()) }
        }
        if (r is Receiver.Level) Small(when (r.preamble) {
            16 -> "16 symbols hears every MeshCore node."
            32 -> "32 symbols sleeps longer, but misses nodes that send the shorter preamble: those on older firmware, or on spreading factors above 8."
            else -> "Automatic goes by the spreading factor: 32 symbols up to SF8, else 16. At 32 it sleeps longer, but misses nodes on older firmware."
        })
        if (r is Receiver.Times) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Millis("Listens for (ms)", r.listenUs, marked, !s.busy, Modifier.weight(1f).tag("rx.listen")) { vm.edit(f, r.copy(listenUs = it).command()) }
                Millis("Sleeps for (ms)", r.sleepUs, marked, !s.busy, Modifier.weight(1f).tag("rx.sleep")) { vm.edit(f, r.copy(sleepUs = it).command()) }
            }
        }
        if (marked) NodeConfig.problemIn(listOf(f to f.normalise(value)))?.let { Small(it, Ink.Red) }
    }
}

/** A number typed in thousandths of what is kept: milliseconds for microseconds, volts for millivolts. What is typed stays as it is until it is a different number. */
@Composable
private fun Thousandths(name: String, kept: Long, marked: Boolean, enabled: Boolean, modifier: Modifier, decimals: Int, onChange: (Long) -> Unit) {
    fun read(t: String) = t.replace(',', '.').trim().toDoubleOrNull()?.let { Math.round(it * 1000) } ?: 0
    fun show(v: Long) = if (v == 0L) "" else if (decimals == 2 && v % 10 == 0L) "%.2f".format(java.util.Locale.US, v / 1000.0) else "%.3f".format(java.util.Locale.US, v / 1000.0).trimEnd('0').trimEnd('.')
    var typed by remember { mutableStateOf(show(kept)) }
    if (read(typed) != kept) typed = show(kept)
    Entry(typed, { typed = it; onChange(read(it)) }, modifier, name, marked = marked, enabled = enabled, keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
private fun Millis(name: String, us: Long, marked: Boolean, enabled: Boolean, modifier: Modifier, onChange: (Long) -> Unit) = Thousandths(name, us, marked, enabled, modifier, 3, onChange)

/** When a node on a low battery stops repeating, and when it starts again. */
@Composable
fun BatteryField(s: NodeState, f: ConfigField, vm: NodeViewModel) {
    val value = s.shown(f)
    val marked = s.changes.any { it.first === f }
    val on = value != "off" && value.isNotEmpty()
    val (low, high) = value.split(' ').map { it.toLongOrNull() ?: 0 }.let { (it.getOrNull(0) ?: 0) to (it.getOrNull(1) ?: 0) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            ToggleRow("Stop repeating on a low battery", if (marked) "Changed" else "Saves what is left. Its adverts and remote settings keep working.", on, Modifier.tag(f.key), enabled = !s.busy) { vm.edit(f, if (it) s.held(f)?.takeIf { h -> h != "off" } ?: "3300 3500" else "off") }
            NowLine(s, f)
        }
        if (on) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Thousandths("Stops below (V)", low, marked, !s.busy, Modifier.weight(1f).tag("battery.low"), 2) { vm.edit(f, "$it $high") }
                Thousandths("Starts again at (V)", high, marked, !s.busy, Modifier.weight(1f).tag("battery.high"), 2) { vm.edit(f, "$low $it") }
            }
            val problem = if (marked) NodeConfig.problemIn(listOf(f to f.normalise(value))) else null
            Small(problem ?: "EasySkyMesh suggests 3.30 and 3.50 for a Li-ion or LiPo cell. Other batteries need other values.", if (problem != null) Ink.Red else Ink.Muted)
        }
    }
}
