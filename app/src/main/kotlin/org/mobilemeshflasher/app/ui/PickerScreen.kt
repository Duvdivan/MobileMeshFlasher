package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.flash.BundleState
import org.mobilemeshflasher.app.identify.IdentifyState
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardSource
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.RadioPreset

/** One line of a list to pick from. [words] is what the search box looks through. */
internal class Pick(val title: String, val about: String?, val words: String, val chosen: Boolean, val enabled: Boolean = true, val onPick: () -> Unit)

/** A chip that filters a list. */
@Composable
fun Filter(text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) =
    FilterChip(on, onClick, { Text(text, style = MaterialTheme.typography.labelMedium) }, modifier, shape = RoundedCornerShape(10.dp),
        colors = FilterChipDefaults.filterChipColors(containerColor = Ink.Raised, labelColor = Ink.Text, selectedContainerColor = Ink.Blue, selectedLabelColor = Ink.Bottom),
        border = FilterChipDefaults.filterChipBorder(true, on, borderColor = Ink.LineStrong, selectedBorderColor = Ink.Blue))

/** A list to search and pick from, with [first] above the rest. [instead], if given, takes the list's place. */
@Composable
internal fun PickList(title: String, about: String, hint: String, first: Pair<String, List<Pick>>?, rest: List<Pick>, onBack: () -> Unit, filters: (@Composable () -> Unit)? = null, instead: (@Composable ColumnScope.() -> Unit)? = null) {
    var typed by rememberSaveable { mutableStateOf("") }
    val words = typed.lowercase().split(' ').filter { it.isNotBlank() }
    fun List<Pick>.found() = filter { r -> words.all { it in r.words } }
    val top = first?.second.orEmpty().found()
    val more = rest.found()
    Column(Modifier.fillMaxSize().background(Ink.Bottom).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar(title, onBack, about)
        Box(Modifier.fillMaxWidth().background(Ink.Top), Alignment.Center) {
            Column(Modifier.page.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
                Entry(typed, { typed = it }, Modifier.tag("search"), hint = hint, keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    leading = { Glyph(Icon.Search, Ink.Muted, 19.dp) }, trailing = if (typed.isNotEmpty()) { { IconTap(Icon.Close, "Clear the search") { typed = "" } } } else null)
                if (filters != null) filters()
            }
        }
        if (instead != null) Column(Modifier.page.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(14.dp), content = instead)
        else LazyColumn(Modifier.page.weight(1f), contentPadding = PaddingValues(bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
            if (top.isNotEmpty()) {
                if (first!!.first.isNotEmpty()) item { Heading(first.first) }
                items(top) { Line(it) }
                if (more.isNotEmpty() && first.first.isNotEmpty()) item { Heading("All of them") }
            }
            items(more) { Line(it) }
            if (top.isEmpty() && more.isEmpty()) item { Body("Nothing here matches “$typed”.", Ink.Muted, Modifier.padding(24.dp)) }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp), color = Ink.Blue, style = MaterialTheme.typography.labelMedium)

@Composable
private fun Line(r: Pick) = Column(Modifier.fillMaxWidth().clickable(r.enabled, role = Role.Button, onClick = r.onPick)) {
    Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(r.title, color = if (r.chosen) Ink.Blue else if (r.enabled) Ink.White else Ink.Muted, style = MaterialTheme.typography.titleSmall)
            if (r.about != null) Small(r.about, modifier = Modifier.padding(top = 1.dp))
        }
        if (r.chosen) Glyph(Icon.Check, Ink.Blue)
    }
    HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Ink.Line)
}

private fun family(f: ChipFamily) = when (f) { ChipFamily.ESP32 -> "ESP32"; ChipFamily.NRF52840 -> "nRF52"; ChipFamily.RP2 -> "Pico" }

/** Every board the app knows. It opens on the kind that is plugged in. */
@Composable
fun BoardPicker(a: Assessment, asking: IdentifyState, onAsk: () -> Unit, onPick: (Board) -> Unit, onBack: () -> Unit) {
    var shown by rememberSaveable { mutableStateOf(a.devices.firstOrNull()?.certainFamily ?: a.board?.family) }
    fun row(b: Board) = Pick(b.label, listOfNotNull((b.otherNames + Boards.saidNames(b)).takeIf { it.isNotEmpty() }?.let { "also ${it.joinToString(", ")}" }, b.chip?.label ?: family(b.family)).joinToString("  ·  "),
        (listOf(b.label, b.maker, family(b.family), b.chip?.label.orEmpty()) + b.aliases + Boards.saidNames(b)).joinToString(" ").lowercase(), a.setup.choice?.board?.id == b.id) { onPick(b) }
    val rows = remember(shown) {
        val other = listOf(Boards.otherEsp32 to "Another ESP32 board", Boards.otherNrf52 to "Another nRF52 board", Boards.anyPico to "Another Pico board")
            .filter { shown == null || it.first.family == shown }.map { (b, t) -> Pick(t, "Not in this list", "$t other another".lowercase(), a.setup.choice?.board === b) { onPick(b) } }
        Boards.all.filter { it.source.isNotEmpty() && (shown == null || it.family == shown) }.map(::row) + other
    }
    val likely = likelyBoards(a)
    val top = likely.filter { it.source.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { l -> (if (a.setup.said != null) "The firmware on it says ${a.setup.said!!.words}" else "Matches the board on the cable") to l.map(::row) }
    PickList("Pick your board", "Go by the name printed on it", "Heltec V3, T-Beam, RAK4631…", top, if (top == null) rows else rows.filter { r -> top.second.none { it.title == r.title } }, onBack, filters = {
        AskFirmwareRow(a, asking, onAsk)
        Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp)) {
            Filter("All", shown == null) { shown = null }
            for (f in ChipFamily.entries) Filter(family(f), shown == f) { shown = f }
        }
    })
}

/** Offers to ask the firmware on the board what it was built for, when nothing else says which board it is. */
@Composable
fun AskFirmwareRow(a: Assessment, asking: IdentifyState, onAsk: () -> Unit) {
    if (a.devices.isEmpty() || a.setup.said != null || a.source != BoardSource.FAMILY_ONLY) return
    Column(Modifier.padding(top = 8.dp)) {
        SideButton(asking.busy ?: "Ask the board's firmware which it is", Modifier.fillMaxWidth().tag("askFirmware"), Icon.Question, asking.busy == null, onClick = onAsk)
        asking.trouble?.let { Small(it, Ink.Amber, Modifier.padding(top = 5.dp)) }
        asking.firmware?.let { Small(it.text, modifier = Modifier.padding(top = 5.dp)) }
    }
}

/** The community's radio presets, each with its settings under its name. */
@Composable
fun PresetPicker(current: String, onPick: (RadioPreset) -> Unit, onBack: () -> Unit) =
    PickList("Radio presets", "What local communities have agreed on", "Country or region", null, MeshCoreFields.presets.map { p ->
        val f = p.radio.split(',')
        Pick(p.title, "${f[0]} MHz  ·  ${f[1]} kHz  ·  SF${f[2]}  ·  CR${f[3]}", "${p.title} ${p.radio}".lowercase(), p.radio == current) { onPick(p) }
    }, onBack)

/** The boards inside a release zip, the one on the cable first when it is known. */
@Composable
fun BundlePicker(state: BundleState, a: Assessment, onPick: (String) -> Unit, onBack: () -> Unit) {
    val bundle = state.open.bundle
    val likely = remember(bundle, a) {
        val ids = likelyBoards(a).map { it.id }.toSet()
        bundle.targets.filter { bundle.boardFor(it)?.id in ids }.toSet()
    }
    fun row(target: String): Pick {
        val name = bundle.nameFor(target)
        return Pick(name ?: target, target.takeIf { name != null }, "$name $target".lowercase(), state.target == target) { onPick(target) }
    }
    val all = remember(bundle) { bundle.targets.sortedBy { (bundle.nameFor(it) ?: it).lowercase() } }
    PickList("Which board is it for?", "Meshtastic ${bundle.version.substringBeforeLast('.')}, ${bundle.targets.size} boards in this zip", "Search the boards in this zip",
        likely.takeIf { it.isNotEmpty() }?.let { l -> "Matches the board on the cable" to all.filter { it in l }.map(::row) }, all.filter { it !in likely }.map(::row), onBack)
}
