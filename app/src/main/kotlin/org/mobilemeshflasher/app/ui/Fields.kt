package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

private val fieldShape = RoundedCornerShape(12.dp)

/** The name over a field; [marked] shows that it has been changed, and [wanted] that it should be. */
@Composable
private fun Name(text: String, marked: Boolean, wanted: Boolean = false) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(text, color = if (marked) Ink.Blue else if (wanted) Ink.Amber else Ink.Muted, style = MaterialTheme.typography.labelMedium)
    if (marked) Text("  changed", color = Ink.Blue, style = MaterialTheme.typography.labelSmall)
}

/** A drop-down list of [options]. */
@Composable
fun <T> Choice(name: String, options: List<T>, value: T, label: (T) -> String, modifier: Modifier = Modifier, about: String? = null, aboutTint: Color = Ink.Muted, marked: Boolean = false, enabled: Boolean = true, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Name(name, marked)
        Box(Modifier.padding(top = 5.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(fieldShape).background(Ink.Raised).border(BorderStroke(1.dp, if (open || marked) Ink.Blue.copy(alpha = 0.6f) else Ink.Line), fieldShape)
                    .clickable(enabled, role = Role.DropdownList) { open = true }.semantics { contentDescription = "$name: ${label(value)}" }.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label(value), Modifier.weight(1f), color = if (enabled) Ink.White else Ink.Muted, style = MaterialTheme.typography.bodyLarge)
                Glyph(Icon.Down, Ink.Muted, 18.dp)
            }
            DropdownMenu(open, { open = false }, containerColor = Color(0xFF1B2639), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Ink.LineStrong)) {
                for (o in options) DropdownMenuItem(
                    { Text(label(o), color = if (o == value) Ink.Blue else Ink.White, style = MaterialTheme.typography.bodyLarge) },
                    { open = false; if (o != value) onPick(o) },
                    trailingIcon = if (o == value) { { Glyph(Icon.Check, Ink.Blue, 18.dp) } } else null,
                )
            }
        }
        if (about != null) Small(about, aboutTint, Modifier.padding(top = 5.dp))
    }
}

/** A box to type in. */
@Composable
fun Entry(
    value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, name: String? = null, hint: String = "", about: String? = null, problem: String? = null, marked: Boolean = false,
    enabled: Boolean = true, single: Boolean = true, style: TextStyle = MaterialTheme.typography.bodyLarge, keyboard: KeyboardOptions = KeyboardOptions.Default, actions: KeyboardActions = KeyboardActions.Default,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, /** Edged and explained in amber: it ought to be filled in. */ wanted: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier) {
        if (name != null) Name(name, marked, wanted)
        val edge = when { problem != null -> Ink.Red; focused || marked -> Ink.Blue.copy(alpha = if (focused) 0.9f else 0.6f); wanted -> Ink.Amber; else -> Ink.Line }
        BasicTextField(
            value, onChange, Modifier.fillMaxWidth().padding(top = if (name != null) 5.dp else 0.dp).onFocusChanged { focused = it.isFocused }.then(if (name != null) Modifier.semantics { contentDescription = name } else Modifier),
            enabled, textStyle = style.copy(color = if (enabled) Ink.White else Ink.Muted), singleLine = single, keyboardOptions = keyboard, keyboardActions = actions, cursorBrush = SolidColor(Ink.Blue),
            minLines = if (single) 1 else 4,
        ) { inner ->
            Row(Modifier.clip(fieldShape).background(if (wanted && !marked) Ink.Amber.copy(alpha = 0.10f) else Ink.Raised).border(BorderStroke(1.dp, edge), fieldShape).heightIn(min = 48.dp).padding(start = 14.dp, end = if (trailing != null) 4.dp else 14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (leading != null) Box(Modifier.padding(end = 10.dp)) { leading() }
                Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                    if (value.isEmpty() && hint.isNotEmpty()) Text(hint, color = Ink.Muted.copy(alpha = 0.75f), style = style, maxLines = if (single) 1 else 4)
                    inner()
                }
                trailing?.invoke()
            }
        }
        (problem ?: about)?.let { Small(it, if (problem != null) Ink.Red else if (wanted && !marked) Ink.Amber else Ink.Muted, Modifier.padding(top = 5.dp)) }
    }
}
