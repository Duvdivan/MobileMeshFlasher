package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.node.NodeState
import org.mobilemeshflasher.app.node.NodeViewModel
import org.mobilemeshflasher.core.meshcore.ConfigField
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NewNode
import org.mobilemeshflasher.core.meshcore.NodeConfig

// What a node nobody has set up yet needs, in this order: its radio settings, its path hash, and an admin password.

/** The first question about a new node. */
@Composable
fun PresetAdvice(s: NodeState, vm: NodeViewModel, onPresets: () -> Unit) {
    val radio = MeshCoreFields.byKey("radio")?.let(s::shown)
    Sheet(NewNode.PRESET_TITLE, vm::presetAnswered, Icon.Waves, buttons = {
        SideButton("Keep these", Modifier.weight(0.8f), onClick = vm::presetAnswered)
        MainButton("Choose a preset", Modifier.weight(1f).tag("choosePreset")) { vm.presetAnswered(); onPresets() }
    }) { Body(NewNode.presetAdvice(radio)) }
}

/** Says near the top of the page that the admin password is still to be set, and leads to it. */
@Composable
fun PasswordNote(onGo: () -> Unit) =
    Note("New nodes all start with the same one. Tap to set yours.", NoteKind.WARNING, Modifier.tag("passwordNote"), "No admin password set yet", onGo) { Glyph(Icon.Down, Ink.Amber, 18.dp, Modifier.align(Alignment.CenterVertically)) }

/** The admin password: a plain field once one has been set, and an amber one until then. */
@Composable
fun PasswordField(s: NodeState, f: ConfigField, vm: NodeViewModel) {
    if (!s.firstPassword) { SettingField(s, f, vm); return }
    val value = s.shown(f)
    val marked = s.changes.any { it.first === f }
    Column {
        Entry(value, { vm.edit(f, it) }, Modifier.tag(f.key), f.label, hint = "Not set yet", about = NewNode.PASSWORD_ADVICE.takeIf { !marked }, wanted = true,
            problem = if (marked) NodeConfig.problemIn(listOf(f to f.normalise(value))) else null, marked = marked, enabled = !s.busy,
            keyboard = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Text))
        if (!marked) LinkButton("It has one already", Modifier.padding(top = 2.dp), Icon.Check, onClick = vm::passwordIsSet)
    }
}
