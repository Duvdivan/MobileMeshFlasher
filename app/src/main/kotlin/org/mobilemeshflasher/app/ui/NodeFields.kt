package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.node.NodeState
import org.mobilemeshflasher.app.node.NodeViewModel
import org.mobilemeshflasher.core.meshcore.ConfigField
import org.mobilemeshflasher.core.meshcore.FieldKind
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NewNode
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.PathHash

private const val NOT_READ = "\u0000"

/** One setting of a node, in the kind of input that suits it, and what the node says about how it is working out. */
@Composable
fun SettingField(s: NodeState, f: ConfigField, vm: NodeViewModel) = Column {
    SettingInput(s, f, vm)
    NowLine(s, f)
}

@Composable
private fun SettingInput(s: NodeState, f: ConfigField, vm: NodeViewModel) {
    val held = s.held(f)
    val value = s.shown(f)
    val marked = s.changes.any { it.first === f }
    val amber = f.key == PathHash.KEY && value == "0"
    val about = f.hint.replaceFirstChar { it.uppercase() }.ifEmpty { null }
    when {
        f.isSwitch && (held == "on" || held == "off" || marked) ->
            ToggleRow(f.label, if (marked) "Changed" else about, value == "on", Modifier.tag(f.key), enabled = !s.busy) { vm.edit(f, if (it) "on" else "off") }
        f.kind == FieldKind.CHOICE -> {
            // a value the node holds that is not in the usual list is kept as an option, never silently replaced
            val options = buildList { if (held == null && !marked) add(NOT_READ); addAll(f.choices); if (value.isNotEmpty() && value !in f.choices) add(value) }
            Choice(f.label, options, value.ifEmpty { NOT_READ }, { if (it == NOT_READ) "Not read from the node" else f.inWords(it) }, Modifier.tag(f.key), about,
                if (amber) Ink.Amber else Ink.Muted, marked, !s.busy) { if (it != NOT_READ) vm.edit(f, it) }
        }
        else -> Entry(
            value, { vm.edit(f, it) }, Modifier.tag(f.key), f.label,
            hint = when { f.kind == FieldKind.SECRET -> "Leave empty to keep the current one"; held == null && !f.key.startsWith("mqtt") -> "Not read from the node"; else -> "" },
            about = about.takeIf { f.kind != FieldKind.SECRET },
            problem = if (marked) NodeConfig.problemIn(listOf(f to f.normalise(value))) else null, marked = marked, enabled = !s.busy,
            keyboard = KeyboardOptions(KeyboardCapitalization.None, false, if (f.kind == FieldKind.NUMBER) KeyboardType.Decimal else KeyboardType.Text),
        )
    }
}

/**
 * The radio settings, which a node keeps as one line ("910.525,62.5,7,5"), as four fields. Anything the four
 * cannot show is left as one line to edit.
 */
@Composable
fun RadioField(s: NodeState, f: ConfigField, vm: NodeViewModel, onPresets: () -> Unit) {
    val value = f.normalise(s.shown(f))
    val marked = s.changes.any { it.first === f }
    val parts = value.split(',')
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (parts.size != 4) { SettingField(s, f, vm) } else {
            fun put(at: Int, text: String) = vm.edit(f, parts.toMutableList().also { it[at] = text }.joinToString(","))
            // the frequency is typed, so what is typed is kept as it is until it is a different number
            var typed by remember(parts[0].toDoubleOrNull()) { mutableStateOf(parts[0]) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                Entry(typed, { typed = it; put(0, it.replace(',', '.').trim()) }, Modifier.weight(1f).tag("radio.freq"), "Frequency (MHz)", marked = marked, enabled = !s.busy, keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Choice("Bandwidth (kHz)", (MeshCoreFields.bandwidths + parts[1]).distinct(), parts[1], { it }, Modifier.weight(1f), marked = marked, enabled = !s.busy) { put(1, it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Choice("Spreading factor", ((5..12).map { "$it" } + parts[2]).distinct(), parts[2], { "SF$it" }, Modifier.weight(1f), marked = marked, enabled = !s.busy) { put(2, it) }
                Choice("Coding rate", ((5..8).map { "$it" } + parts[3]).distinct(), parts[3], { "4/$it" }, Modifier.weight(1f), marked = marked, enabled = !s.busy) { put(3, it) }
            }
            if (marked) NodeConfig.problemIn(listOf(f to value))?.let { Small(it, Ink.Red) }
        }
        SideButton("Choose a regional preset", Modifier.fillMaxWidth(), Icon.Waves, !s.busy, onClick = onPresets)
    }
}

/** Every change, with what it replaces, before anything is sent. */
@Composable
fun ReviewChanges(s: NodeState, changes: List<Pair<ConfigField, String>>, onWrite: (restart: Boolean) -> Unit, onNo: () -> Unit) {
    val problem = NodeConfig.problemIn(changes)
    var restart by rememberSaveable { mutableStateOf(changes.any { it.first.rebootToApply }) }
    Sheet(if (problem != null) "Something needs fixing first" else "Write to the node?", onNo, if (problem != null) Icon.Fault else Icon.Sliders, if (problem != null) Ink.Red else Ink.Blue,
        buttons = {
            SideButton(if (problem != null) "Back to the form" else "Cancel", Modifier.weight(if (problem != null) 1f else 0.7f), onClick = onNo)
            if (problem == null) MainButton("Write", Modifier.weight(1f).tag("write"), Icon.Check) { onWrite(restart) }
        }) {
        if (problem != null) { Body(problem); return@Sheet }
        for ((f, value) in changes) Column {
            Text(f.label, color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
            if (f.kind == FieldKind.SECRET) Body("will be changed", Ink.White)
            else {
                s.held(f)?.let { if (it.isNotEmpty()) Small("was ${f.inWords(it)}") }
                Body(if (value.isEmpty()) "cleared" else f.inWords(value), Ink.White)
            }
        }
        if (s.firstPassword && changes.none { it.first.key == NewNode.PASSWORD }) Small("The admin password is still the one every new node starts with.", Ink.Amber)
        ToggleRow("Restart the node afterwards", if (changes.any { it.first.rebootToApply }) "Something you changed needs it" else "Not needed for these changes", restart) { restart = it }
    }
}

/** A node still on MeshCore's default 1-byte path hash gets a strong nudge towards 2 or 3 bytes. */
@Composable
fun PathHashAdvice(vm: NodeViewModel) =
    Sheet(PathHash.TITLE, vm::closePathHashAdvice, Icon.Mesh, Ink.Amber, buttons = {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { for ((value, text) in PathHash.better) MainButton(text, Modifier.weight(1f)) { vm.usePathHash(value) } }
            LinkButton("Keep 1 byte", Modifier.fillMaxWidth(), onClick = vm::closePathHashAdvice)
        }
    }) { for (p in PathHash.ADVICE.split("\n\n")) Body(p) }

/** A key the node has just given, or the public key that follows from one it has just been given. */
@Composable
fun KeyResults(s: NodeState, vm: NodeViewModel, act: NodeActions) {
    s.revealedKey?.let { key ->
        Sheet("This node's private key", vm::keyShown, Icon.Key, Ink.Amber, buttons = {
            SideButton("Close", Modifier.weight(1f), onClick = vm::keyShown)
            MainButton("Copy", Modifier.weight(1f), Icon.Copy) { act.copy("MeshCore private key", key, true); vm.keyShown() }
        }) {
            SelectionContainer { Text(key.chunked(32).joinToString("\n"), color = Ink.White, style = Mono) }
            Small("Keep it somewhere safe. If you copy it, clear the clipboard afterwards.")
        }
    }
    s.newPublicKey?.let { public ->
        Sheet("Identity key changed", vm::keyShown, Icon.CheckRing, Ink.Green, buttons = {
            SideButton("Later", Modifier.weight(0.7f), onClick = vm::keyShown)
            MainButton("Restart now", Modifier.weight(1f), Icon.Power) { vm.keyShown(); vm.restart() }
        }) {
            Body("The node accepted the key. Its new public key:")
            SelectionContainer { Text(public.chunked(32).joinToString("\n"), color = Ink.White, style = Mono) }
            Body("It takes effect when the node restarts. Other nodes and apps will then see a new node: anything that knew the old public key (contacts, saved logins, neighbour lists) has to learn this one.", modifier = Modifier.padding(top = 2.dp))
        }
    }
}
