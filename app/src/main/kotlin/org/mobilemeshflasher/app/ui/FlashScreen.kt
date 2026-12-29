package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.mobilemeshflasher.app.BuildConfig
import org.mobilemeshflasher.app.R
import org.mobilemeshflasher.app.flash.BundleState
import org.mobilemeshflasher.app.flash.Reading
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.Board

/** Where the main screen can lead. */
class FlashScreenActions(
    val settings: () -> Unit, val console: () -> Unit, val identify: () -> Unit, val chooseBoard: () -> Unit, val confirmBoard: (Board) -> Unit, val forgetBoard: () -> Unit, val look: () -> Unit,
    val risk: () -> Unit, val repo: () -> Unit, val flash: () -> Unit, val copyLog: () -> Unit, val shareLog: () -> Unit, /** For a Conduit's log, which MeshOMatic takes. */ val sendLog: (() -> Unit)?, val online: (Boolean) -> Unit, val firmware: FirmwareActions,
)

/** The main screen: which board, which file, and the button that flashes it. */
@Composable
fun FlashScreen(a: Assessment, reading: Reading?, bundle: BundleState?, log: List<String>, online: Boolean, act: FlashScreenActions) {
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            Header(act.repo)
            Column(Modifier.page.padding(horizontal = 16.dp), Arrangement.spacedBy(14.dp)) {
                RiskStrip(act.risk)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Tool("Node settings", Icon.Sliders, Modifier.weight(1f), act.settings)
                    Tool("Console", Icon.Terminal, Modifier.weight(1f), act.console)
                }
                BoardCard(a, act.identify, act.chooseBoard, act.confirmBoard, act.forgetBoard, act.look)
                FirmwareCard(a, reading, bundle, act.firmware)
                LogPanel(log, act.copyLog, act.shareLog, act.sendLog)
                Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
                    ToggleRow("Use the internet", if (online) "For firmware, the map, and what you ask or send MeshOMatic about a Conduit" else "Off. Only firmware downloads, the map, and asking or sending MeshOMatic something about a Conduit need it", online, Modifier.tag("online"), Icon.Cloud, onChange = act.online)
                }
                About(act.repo)
            }
            Spacer(Modifier.navigationBarsPadding().height(if (a.missing != null) 124.dp else 100.dp))
        }
        FlashBar(a, reading != null, act.flash, Modifier.align(Alignment.BottomCenter))
        // the page runs up behind the clock, so once it is scrolled the clock gets a ground of its own
        Box(Modifier.fillMaxWidth().graphicsLayer { alpha = (scroll.value / 160f).coerceAtMost(1f) }.background(Ink.Top.copy(alpha = 0.96f)).windowInsetsTopHeight(WindowInsets.statusBars))
    }
}

@Composable
private fun Header(onCherry: () -> Unit) {
    Box(Modifier.fillMaxWidth()) {
        MeshBackdrop(Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Ink.Top.copy(alpha = 0f), Ink.Top.copy(alpha = 0.85f)))))
        Column(Modifier.page.align(Alignment.Center).statusBarsPadding().padding(start = 18.dp, end = 10.dp, top = 18.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Wordmark(Modifier.weight(1f))
                Box(Modifier.size(52.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Open this app's GitHub page", onClick = onCherry), Alignment.Center) {
                    Image(painterResource(R.drawable.ic_cherry), "Open this app's GitHub page", Modifier.size(38.dp).alpha(0.55f))
                }
            }
            Text("Flash and set up mesh radios over USB with an Android phone. No computer required!", Modifier.padding(top = 4.dp, end = 12.dp), color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** "Mobile" quieter, "Mesh Flasher" in white with the last word in the accent colour; it shrinks to fit a narrow phone. */
@Composable
private fun Wordmark(modifier: Modifier) {
    var size by remember { mutableFloatStateOf(32f) }
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(Ink.Muted)) { append("Mobile ") }
            withStyle(SpanStyle(Ink.White)) { append("Mesh ") }
            withStyle(SpanStyle(Ink.Blue)) { append("Flasher") }
        },
        modifier.semantics { heading() }, fontFamily = Oxanium, fontSize = size.sp, lineHeight = (size * 1.2f).sp, maxLines = 1, softWrap = false,
        onTextLayout = { if (it.hasVisualOverflow && size > 18f) size *= 0.95f },
    )
}

@Composable
private fun RiskStrip(onClick: () -> Unit) =
    Note("The wrong file can leave a board unusable. Check that yours is for your exact board.",
        NoteKind.WARNING, Modifier.tag("risk"), "Use at your own risk", onClick) { Glyph(Icon.Right, Ink.Amber, 18.dp, Modifier.align(Alignment.CenterVertically), "Read more") }

@Composable
private fun Tool(name: String, image: ImageVector, modifier: Modifier, onClick: () -> Unit) =
    Surface(onClick, modifier.heightIn(min = 56.dp), shape = RoundedCornerShape(16.dp), color = Ink.Card, border = androidx.compose.foundation.BorderStroke(1.dp, Ink.LineStrong)) {
        Row(Modifier.padding(PaddingValues(horizontal = 14.dp, vertical = 10.dp)), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
            Glyph(image, Ink.Blue, 22.dp)
            Text(name, color = Ink.White, style = MaterialTheme.typography.titleSmall)
        }
    }

@Composable
private fun LogPanel(lines: List<String>, onCopy: () -> Unit, onShare: () -> Unit, onSend: (() -> Unit)?) {
    if (lines.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        Fold("Log", open, { open = !open }, about = if (open) null else lines.last(), image = Icon.Terminal) {
            LogText(lines.takeLast(200))
            LogButtons(onCopy, onShare, onSend = onSend)
        }
    }
}

/** Log lines, each with its time set back a little. */
@Composable
fun LogText(lines: List<String>) = SelectionContainer {
    Text(buildAnnotatedString {
        lines.forEachIndexed { i, line ->
            if (i > 0) append("\n")
            withStyle(SpanStyle(Ink.Muted.copy(alpha = 0.7f))) { append(line.take(10)) }
            val rest = line.drop(10)
            val tint = when { rest.startsWith("FAILED") || rest.startsWith("✗") -> Ink.Red; rest == "SUCCESS" || rest == "BOOTLOADER SENT" || rest.startsWith("✓") -> Ink.Green; rest.startsWith("----") -> Ink.Blue; else -> Ink.Text }
            withStyle(SpanStyle(tint)) { append(rest) }
        }
    }, style = Mono)
}

@Composable
private fun About(onRepo: () -> Unit) = Column(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
    Text("About", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleSmall)
    Small("Mobile Mesh Flasher ${BuildConfig.VERSION_NAME}. It flashes MeshCore and Meshtastic firmware, and bootloaders, onto ESP32, nRF52 and Pico mesh radios over USB, and sets up MeshCore repeaters, room servers and sensors. It has no access to your files, goes online only if you let it, and asks where you are only when you tap that button on the map.", modifier = Modifier.padding(top = 5.dp))
    LinkButton("github.com/Duvdivan/MobileMeshFlasher", image = Icon.Outside, onClick = onRepo)
    Small("Independent and open source (MIT). Not affiliated with the MeshCore or Meshtastic projects.")
}

/** The flash button, always in reach, with what is still missing above it. The page fades out behind it. */
@Composable
private fun FlashBar(a: Assessment, reading: Boolean, onFlash: () -> Unit, modifier: Modifier) = Column(modifier.fillMaxWidth()) {
    Box(Modifier.fillMaxWidth().height(28.dp).background(Brush.verticalGradient(listOf(Ink.Bottom.copy(alpha = 0f), Ink.Bottom))))
    Column(Modifier.fillMaxWidth().background(Ink.Bottom).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        a.missing?.let { Text(it, Modifier.padding(bottom = 9.dp), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        MainButton(when { a.usesDrive -> "Copy to the board's drive"; a.isBootloaderUpdate -> "Update bootloader"; else -> "Flash" }, Modifier.page.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).tag("flash"),
            if (a.usesDrive) Icon.Drive else Icon.Bolt, a.isReady && !reading, onFlash)
    }
}
