package org.mobilemeshflasher.app.ui

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon as M3Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

private val cardShape = RoundedCornerShape(20.dp)
private val buttonShape = RoundedCornerShape(14.dp)

/** A drawing from [Icon], coloured. Purely decorative unless [says] describes it. */
@Composable
fun Glyph(image: ImageVector, tint: Color = Ink.Muted, size: Dp = 20.dp, modifier: Modifier = Modifier, says: String? = null) =
    M3Icon(image, says, modifier.size(size), tint)

@Composable
fun IconTap(image: ImageVector, says: String, tint: Color = Ink.Muted, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) =
    IconButton(onClick, modifier, enabled) { Glyph(image, if (enabled) tint else tint.copy(alpha = 0.35f), 21.dp, says = says) }

/** The panel every part of a screen sits in. */
@Composable
fun Panel(modifier: Modifier = Modifier, border: Color = Ink.Line, padding: PaddingValues = PaddingValues(18.dp), content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), cardShape, color = Ink.Card, border = BorderStroke(1.dp, border)) {
        Column(Modifier.animateContentSize().padding(padding), content = content)
    }

/** A square with an icon in it, tinted to say how things stand. */
@Composable
fun Badge(image: ImageVector, tint: Color, size: Dp = 44.dp) =
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(tint.copy(alpha = 0.13f)), Alignment.Center) { Glyph(image, tint, size * 0.52f) }

/** A short label in a rounded box. */
@Composable
fun Tag(text: String, tint: Color = Ink.Muted, filled: Boolean = false) =
    Text(text, Modifier.clip(RoundedCornerShape(8.dp)).background(if (filled) tint.copy(alpha = 0.16f) else Ink.Raised).padding(horizontal = 9.dp, vertical = 5.dp),
        color = if (filled) tint else Ink.Text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)

enum class NoteKind(val tint: Color, val image: ImageVector) { INFO(Ink.Blue, Icon.Info), WARNING(Ink.Amber, Icon.Warning), FAULT(Ink.Red, Icon.Fault), GOOD(Ink.Green, Icon.CheckRing) }

/** A remark set apart from the text around it. */
@Composable
fun Note(text: String, kind: NoteKind, modifier: Modifier = Modifier, title: String? = null, onClick: (() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null) =
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(kind.tint.copy(alpha = 0.10f)).border(1.dp, kind.tint.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(13.dp),
        Arrangement.spacedBy(11.dp),
    ) {
        Glyph(kind.image, kind.tint, 20.dp)
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, color = kind.tint, style = MaterialTheme.typography.titleSmall)
            Text(text, color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
        }
        trailing?.invoke(this)
    }

// ---- buttons --------------------------------------------------------------------------------------------

/** The least a button's words are shrunk to, before they take two lines instead. */
private const val SMALLEST = 0.8f

/** A button's words: on one line, a little smaller if that is what it takes. */
@Composable
private fun Label(text: String) {
    val style = MaterialTheme.typography.labelLarge
    var size by remember(text, LocalConfiguration.current.screenWidthDp) { mutableFloatStateOf(1f) }
    Text(text, style = style.copy(fontSize = style.fontSize * size, lineHeight = style.lineHeight * size), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        onTextLayout = { if (it.lineCount > 1 && size > SMALLEST) size *= 0.94f })
}

/** The one thing to do next on a screen: white, as meshcore.io's are. */
@Composable
fun MainButton(text: String, modifier: Modifier = Modifier, image: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 54.dp), enabled, buttonShape,
        ButtonDefaults.buttonColors(Ink.White, Ink.Bottom, Ink.Raised, Ink.Muted.copy(alpha = 0.7f)), contentPadding = PaddingValues(horizontal = 16.dp)) {
        if (image != null) { M3Icon(image, null, Modifier.size(20.dp)); Spacer(Modifier.width(9.dp)) }
        Label(text)
    }

@Composable
fun SideButton(text: String, modifier: Modifier = Modifier, image: ImageVector? = null, enabled: Boolean = true, tint: Color = Ink.Text, onClick: () -> Unit) =
    OutlinedButton(onClick, modifier.heightIn(min = 46.dp), enabled, buttonShape,
        ButtonDefaults.outlinedButtonColors(contentColor = tint, disabledContentColor = tint.copy(alpha = 0.35f)),
        border = BorderStroke(1.dp, if (enabled) Ink.LineStrong else Ink.Line), contentPadding = PaddingValues(horizontal = 12.dp)) {
        if (image != null) { M3Icon(image, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Label(text)
    }

@Composable
fun LinkButton(text: String, modifier: Modifier = Modifier, image: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) =
    TextButton(onClick, modifier.heightIn(min = 46.dp), enabled, buttonShape, contentPadding = PaddingValues(horizontal = 10.dp)) {
        if (image != null) { M3Icon(image, null, Modifier.size(18.dp)); Spacer(Modifier.width(7.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }

/** A choice between a few things that divide the whole page. */
@Composable
fun <T> Tabs(options: List<T>, value: T, label: (T) -> String, modifier: Modifier = Modifier, tag: (T) -> String, onPick: (T) -> Unit) =
    Row(modifier.fillMaxWidth().clip(buttonShape).background(Ink.Card).border(1.dp, Ink.LineStrong, buttonShape).padding(4.dp), Arrangement.spacedBy(4.dp)) {
        for (o in options) Box(
            Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (o == value) Ink.Blue else Color.Transparent).selectable(o == value, role = Role.Tab) { onPick(o) }.tag(tag(o)).heightIn(min = 44.dp).padding(horizontal = 6.dp),
            Alignment.Center,
        ) { Text(label(o), color = if (o == value) Ink.Bottom else Ink.Text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }

/** A setting that is on or off, with a line saying what that means. The whole row can be tapped. */
@Composable
fun ToggleRow(title: String, about: String?, on: Boolean, modifier: Modifier = Modifier, image: ImageVector? = null, tint: Color = Ink.Blue, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).toggleable(on, enabled, Role.Switch, onChange).padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (image != null) Glyph(image, if (on) tint else Ink.Muted, 22.dp)
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink.White, style = MaterialTheme.typography.titleSmall)
            if (about != null) Text(about, color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, null, enabled = enabled, colors = SwitchDefaults.colors(checkedThumbColor = Ink.White, checkedTrackColor = tint, checkedBorderColor = tint,
            uncheckedThumbColor = Ink.Muted, uncheckedTrackColor = Ink.Raised, uncheckedBorderColor = Ink.LineStrong))
    }

/** A heading that folds what is under it away. */
@Composable
fun Fold(title: String, open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, about: String? = null, image: ImageVector? = null, badge: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "turn")
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClickLabel = if (open) "Fold away" else "Show", onClick = onToggle).padding(vertical = 8.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (image != null) Glyph(image, Ink.Blue, 22.dp)
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleSmall)
                if (about != null) Text(about, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            badge?.invoke()
            Glyph(Icon.Down, Ink.Muted, 20.dp, Modifier.rotate(turn))
        }
        AnimatedVisibility(open) { Column(Modifier.padding(top = 4.dp), content = content) }
    }
}

// ---- screens and dialogs --------------------------------------------------------------------------------

/** The bar at the top of every screen but the first. */
@Composable
fun TopBar(title: String, onBack: () -> Unit, about: String? = null, actions: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().background(Ink.Top).statusBarsPadding().padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTap(Icon.Back, "Back", Ink.White, onClick = onBack)
        Column(Modifier.weight(1f).padding(start = 2.dp)) {
            Text(title, Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleLarge)
            if (about != null) Text(about, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }

/** Keeps a column of panels readable on a tablet or a phone held sideways. */
val Modifier.page: Modifier get() = this.widthIn(max = 640.dp).fillMaxWidth()

/** A question or a message in front of the screen. [content] scrolls if it is long; the buttons do not. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Sheet(title: String, onClose: () -> Unit, image: ImageVector? = null, tint: Color = Ink.Blue, mustAnswer: Boolean = false, buttons: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) =
    // From Android 15 on, Compose gives a dialog the height of the whole screen while Android starts it below the
    // status bar, so a tall one runs off the bottom. There the window is made to start at the top as well, and the
    // sheet keeps clear of the bars and the keyboard by itself.
    Dialog(onClose, DialogProperties(dismissOnBackPress = !mustAnswer, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = Build.VERSION.SDK_INT < 35)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        if (Build.VERSION.SDK_INT >= 35) SideEffect {
            window?.run { attributes = attributes.apply { fitInsetsTypes = 0; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS } }
        }
        BoxWithConstraints(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.safeDrawingPadding().padding(horizontal = 20.dp, vertical = 12.dp), Alignment.Center) {
            // with the keyboard up on a phone held sideways there is no room for anything to stay put
            val cramped = maxHeight < 260.dp
            Surface(Modifier.widthIn(max = 480.dp).fillMaxWidth(), RoundedCornerShape(24.dp), color = Color(0xFF162033), border = BorderStroke(1.dp, Ink.LineStrong)) {
                Column((if (cramped) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(if (cramped) 14.dp else 22.dp)) {
                    if (!cramped) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (image != null) { Badge(image, tint, 40.dp); Spacer(Modifier.width(13.dp)) }
                        Text(title, Modifier.weight(1f).semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleLarge)
                    }
                    Column(if (cramped) Modifier else Modifier.weight(1f, fill = false).padding(top = 14.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp), content = content)
                    Row(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically, content = buttons)
                }
            }
        }
    }

/** A [Sheet] holding plain text and one button. */
@Composable
fun Message(title: String, text: String, onClose: () -> Unit, image: ImageVector? = null, tint: Color = Ink.Blue, button: String = "OK") =
    Sheet(title, onClose, image, tint, buttons = { MainButton(button, Modifier.weight(1f), onClick = onClose) }) { Body(text) }

@Composable
fun Body(text: String, color: Color = Ink.Text, modifier: Modifier = Modifier) = Text(text, modifier, color = color, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Small(text: String, color: Color = Ink.Muted, modifier: Modifier = Modifier) = Text(text, modifier, color = color, style = MaterialTheme.typography.bodySmall)

/** A name and its value on one line. */
@Composable
fun Fact(name: String, value: String, mono: Boolean = false) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp)) {
        Text(name, Modifier.widthIn(min = 84.dp), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.weight(1f), color = Ink.White, style = if (mono) Mono else MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
    }

/** A numbered instruction. */
@Composable
fun Instruction(number: Int, text: String) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(11.dp)) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(Ink.Blue.copy(alpha = 0.18f)), Alignment.Center) { Text("$number", color = Ink.Blue, style = MaterialTheme.typography.labelMedium) }
        Body(text, modifier = Modifier.weight(1f))
    }

fun Modifier.tag(name: String) = this.testTag(name)

/** A line that leads out of the app. */
@Composable
fun LinkRow(title: String, about: String, address: String?, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink.White, style = MaterialTheme.typography.titleSmall)
            Small(about, modifier = Modifier.padding(top = 1.dp))
            if (address != null) Small(address, Ink.Blue, Modifier.padding(top = 1.dp))
        }
        Glyph(Icon.Outside, Ink.Blue, 18.dp)
    }
