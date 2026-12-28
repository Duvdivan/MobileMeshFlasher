package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.console.ConsoleState
import org.mobilemeshflasher.app.console.ConsoleViewModel

/** Read-only MeshCore commands worth one tap; anything else is typed. */
private val quick = listOf("ver", "board", "get role", "get name", "get radio", "get tx", "neighbors", "stats-core", "stats-radio", "stats-packets", "clock", "get bootloader.ver")

/** A plain serial terminal: what is typed is sent as a line, what the board prints is shown. */
@Composable
fun ConsoleScreen(s: ConsoleState, vm: ConsoleViewModel, onCopy: () -> Unit, onShare: () -> Unit, onBack: () -> Unit) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable { mutableStateOf("") }
    var recalled by rememberSaveable { mutableIntStateOf(-1) }
    // new lines pull the view along only while it is already at the end, so that earlier ones can be read
    val atEnd by remember { derivedStateOf { list.layoutInfo.let { i -> i.totalItemsCount == 0 || (i.visibleItemsInfo.lastOrNull()?.index ?: 0) >= i.totalItemsCount - 3 } } }
    LaunchedEffect(s.lines.size, s.lines.lastOrNull()) { if (atEnd && s.lines.isNotEmpty()) list.scrollToItem(s.lines.lastIndex) }
    fun send(line: String) { vm.send(line); recalled = -1; scope.launch { if (s.lines.isNotEmpty()) list.scrollToItem(s.lines.lastIndex) } }

    Column(Modifier.fillMaxSize().background(Ink.Bottom).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Console", onBack, if (s.connected) s.status else "115,200 baud serial terminal") {
            if (s.lines.isNotEmpty()) {
                IconTap(Icon.Copy, "Copy everything shown", onClick = onCopy)
                IconTap(Icon.Share, "Share everything shown", onClick = onShare)
                IconTap(Icon.Bin, "Clear the screen") { vm.clear() }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp).clip(RoundedCornerShape(16.dp)).background(androidx.compose.ui.graphics.Color(0xFF04070D)).border(1.dp, Ink.Line, RoundedCornerShape(16.dp))) {
            if (s.lines.isEmpty()) Column(Modifier.align(Alignment.Center).padding(28.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                when {
                    s.connecting -> CircularProgressIndicator(Modifier.size(28.dp), Ink.Blue, 2.6.dp)
                    else -> Glyph(Icon.Terminal, if (s.connected) Ink.Green else Ink.LineStrong, 44.dp)
                }
                Body(when { s.connected -> "Connected. What the board prints appears here."; s.connecting -> s.status; s.failed -> s.status; else -> "Connect to a board to see what it prints, and to type commands to it." }, if (s.failed) Ink.Red else Ink.Muted)
            } else SelectionContainer {
                LazyColumn(Modifier.fillMaxSize().tag("terminal"), list, PaddingValues(13.dp)) {
                    items(s.lines) { line -> Text(line, color = if (line.startsWith("  -> ")) Ink.White else Ink.Muted, style = Mono) }
                }
            }
            if (!atEnd) SideButton("Latest", Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).clip(RoundedCornerShape(14.dp)).background(Ink.Raised), Icon.Down) { scope.launch { list.scrollToItem(s.lines.lastIndex.coerceAtLeast(0)) } }
        }
        Column(Modifier.page.navigationBarsPadding().padding(bottom = 10.dp), Arrangement.spacedBy(8.dp)) {
            if (!s.connected) {
                if (s.failed && s.lines.isNotEmpty()) Small(s.status, Ink.Red, Modifier.padding(horizontal = 16.dp))
                MainButton(if (s.connecting) "Connecting…" else "Connect", Modifier.fillMaxWidth().padding(horizontal = 16.dp).tag("connect"), Icon.Plug, !s.connecting, vm::connect)
            } else {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) { for (c in quick) Filter(c, false) { send(c) } }
                Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Entry(typed, { typed = it; recalled = -1 }, Modifier.weight(1f).tag("command"), hint = "Type a command", style = Mono.copy(fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp)),
                        keyboard = KeyboardOptions(KeyboardCapitalization.None, false, imeAction = ImeAction.Send), actions = KeyboardActions(onSend = { send(typed); typed = "" }),
                        trailing = if (s.history.isNotEmpty()) { { IconTap(Icon.Clock, "The command sent before") {
                            recalled = (recalled + 1).coerceAtMost(s.history.lastIndex); typed = s.history[s.history.lastIndex - recalled]
                        } } } else null)
                    Box(Modifier.size(48.dp).clip(CircleShape).background(Ink.White), Alignment.Center) { IconTap(Icon.Send, "Send", Ink.Bottom) { send(typed); typed = "" } }
                }
                LinkButton("Disconnect", Modifier.align(Alignment.CenterHorizontally)) { vm.disconnect() }
            }
        }
    }
}
