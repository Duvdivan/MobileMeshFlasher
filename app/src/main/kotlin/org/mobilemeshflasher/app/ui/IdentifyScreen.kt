package org.mobilemeshflasher.app.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.identify.IdentifyState
import org.mobilemeshflasher.app.identify.IdentifyViewModel
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardGuide
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.Screen
import org.mobilemeshflasher.core.esp.EspChip

/** One board still in the running, and why it is. */
private class Contender(val board: Board, val why: String, val against: List<String>, val named: Boolean)

private fun makerOf(b: Board) = b.maker.trim().split(' ').firstOrNull().orEmpty().ifEmpty { "Other" }

private fun words(kind: Screen) = when (kind) { Screen.NONE -> "None"; Screen.MONO -> "Small, black and white"; Screen.COLOUR -> "Colour"; Screen.EPAPER -> "E-paper" }

/**
 * A guide to working out which board is on the cable. It asks the board what it can, narrows the two
 * projects' lists to the boards that fit, and then goes by what the person can see on it. It never writes to
 * the board, and it never hides one: boards that do not fit are listed last, with the reason.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdentifyScreen(s: IdentifyState, vm: IdentifyViewModel, onPictures: (Board) -> Unit, onChoose: (Board) -> Unit, onBack: () -> Unit) {
    val fromChip = s.candidates.map { it.board to (if (it.strength == BoardGuide.Strength.MATCHES) "Fits: " else "Possible: ") + it.notes.joinToString("; ") }
    val fromName = s.sameName.map { it to "" }
    val fromFirmware = s.firmware?.boards.orEmpty().map { it to "" }
    val pool = fromChip.ifEmpty { fromName.ifEmpty { fromFirmware } }
    val named = s.firmware?.boards.orEmpty().map { it.id }.toSet()
    val makers = pool.groupingBy { makerOf(it.first) }.eachCount().toSortedMap()
    val maker = s.maker?.takeIf { it in makers }
    val byMaker = pool.filter { maker == null || makerOf(it.first) == maker }
    val boards = byMaker.map { it.first }
    val screens = BoardGuide.screenChoices(boards)
    val radios = BoardGuide.radioChoices(boards)
    val askGps = BoardGuide.gpsWorthAsking(boards)
    // an answer that no longer applies to this list is set aside, so that it cannot rule boards out unseen
    val seen = s.seen.copy(screen = s.seen.screen?.takeIf { it in screens }, radio = s.seen.radio?.takeIf { it in radios }, gpsBuiltIn = s.seen.gpsBuiltIn && askGps)
    val (fit, unfit) = byMaker.map { (b, why) -> Contender(b, why, BoardGuide.objections(b, seen), b.id in named) }.partition { it.against.isEmpty() }
    var more by rememberSaveable { mutableStateOf(false) }
    val clash = fromChip.isNotEmpty() && named.isNotEmpty() && fromChip.none { it.first.id in named }
    val count = if (fit.size == 1) "One board fits" else "${fit.size} boards fit"
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // what the firmware says is put first, to confirm with one tap; not if the chip contradicts it
    val said = s.firmware?.boards.orEmpty().takeIf { it.size in 1..4 && !clash }.orEmpty()
    val fitsAt = 2 + (if (clash) 1 else 0) + (if (said.isNotEmpty()) 1 else 0)          // where in the list the boards that fit begin
    val higherUp by remember(fitsAt) {
        derivedStateOf {
            // a heading that only just shows at the bottom edge has not been reached yet
            val reached = list.layoutInfo.visibleItemsInfo.lastOrNull { it.offset < list.layoutInfo.viewportEndOffset * 0.85f }
            reached != null && reached.index < fitsAt
        }
    }

    Column(Modifier.fillMaxSize().background(Ink.Bottom), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Identify my board", onBack, "Nothing here writes to the board") { if (s.chip != null || s.firmware != null || maker != null || !seen.isEmpty) LinkButton("Start again", onClick = vm::startAgain) }
        Box(Modifier.page.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), list, contentPadding = PaddingValues(top = 14.dp, bottom = 20.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item(key = "ask") { AskTheBoard(s, vm) }
                if (said.isNotEmpty()) item(key = "said") { SaidCard(s.firmware!!.name, said, onPictures, onChoose) }
                if (clash) item(key = "clash") {
                    Note("The firmware names ${s.firmware!!.boards.joinToString(" / ") { it.label }}, which does not fit the chip. Either the wrong firmware was flashed before, or the published data for that board is wrong. Settle it by looking at the board.", NoteKind.WARNING, title = "The firmware and the chip disagree")
                }
                if (pool.isEmpty()) {
                    if (s.chip != null) item(key = "none") { Note("No board in the lists has that chip with that much flash or less. It may be a board neither project lists.", NoteKind.WARNING, title = "No board fits") }
                } else {
                    item(key = "look") {
                        Panel {
                            Text("What can you see on it?", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleMedium)
                            Small("Tap what you are sure of and leave the rest. Each answer is compared with what the firmware for each board is built to drive.", modifier = Modifier.padding(top = 3.dp))
                            Question("Who made it?", "The name or logo is nearly always printed on the board or its metal shield.") {
                                for ((m, n) in makers) Filter("$m ($n)", maker == m) { vm.answer { it.copy(maker = if (maker == m) null else m) } }
                            }
                            if (screens.isNotEmpty()) Question("What kind of screen?", "Black and white glows on black. Colour is lit from behind. E-paper looks printed, and keeps its picture with the power off. The first two look alike when off.") {
                                for (k in screens) Filter(words(k), seen.screen == k) { vm.answer { it.copy(seen = seen.copy(screen = if (seen.screen == k) null else k)) } }
                            }
                            if (askGps) Question("Is a GPS built in?", "Look for a part marked GPS or GNSS, often with a small square ceramic antenna. One you plugged in yourself does not count.") {
                                Filter("Yes, built in", seen.gpsBuiltIn) { vm.answer { it.copy(seen = seen.copy(gpsBuiltIn = !seen.gpsBuiltIn)) } }
                            }
                            if (radios.isNotEmpty()) Question("Which radio chip?", "Often on a sticker, the box or the seller's page; the chip itself is usually under a shield.") {
                                for (r in radios) Filter(BoardGuide.radioLabel(r), seen.radio == r) { vm.answer { it.copy(seen = seen.copy(radio = if (seen.radio == r) null else r)) } }
                            }
                        }
                    }
                    item(key = "fits") {
                        Column(Modifier.padding(horizontal = 4.dp)) {
                            Text(count, Modifier.semantics { heading() }.tag("fits"), color = Ink.White, style = MaterialTheme.typography.titleMedium)
                            Small(if (fit.isEmpty()) "No board fits every answer. Undo one of them." else "Compare the pictures with your board, then pick it.")
                        }
                    }
                    items(fit.sortedByDescending { it.named }, key = { it.board.id }) { BoardEntry(it, s.family, onPictures, onChoose) }
                    if (unfit.isNotEmpty()) {
                        item(key = "more") {
                            Fold("${unfit.size} that do not fit", more, { more = !more }, Modifier.padding(horizontal = 4.dp), "Kept in view in case an answer was wrong") {}
                        }
                        if (more) items(unfit, key = { "x" + it.board.id }) { BoardEntry(it, s.family, onPictures, onChoose) }
                    }
                    val unplaced = if (fromChip.isEmpty()) emptyList() else BoardGuide.espBoardsWithoutChip.filter { maker == null || makerOf(it) == maker }
                    if (unplaced.isNotEmpty()) item(key = "unplaced") { Small("Not placed, because their chip is not published: ${unplaced.joinToString(", ") { it.label }}.", modifier = Modifier.padding(horizontal = 4.dp)) }
                }
                item(key = "sure") {
                    Panel {
                        Text("How to be sure", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleMedium)
                        Column(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp)) { BoardGuide.checklist.forEachIndexed { i, line -> Instruction(i + 1, line) } }
                        Small("This guide shortens the list from published data, which has gaps. It cannot confirm a board: that is for you to do before flashing.", modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
            // the count changes with every answer, but the boards themselves are further down the page
            androidx.compose.animation.AnimatedVisibility(pool.isNotEmpty() && higherUp, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp), fadeIn(), fadeOut()) {
                MainButton(count, Modifier.tag("seeFits"), Icon.Down) { scope.launch { list.animateScrollToItem(fitsAt) } }
            }
        }
    }
}

/** The board the firmware names, to confirm or not. */
@Composable
private fun SaidCard(name: String?, boards: List<Board>, onPictures: (Board) -> Unit, onChoose: (Board) -> Unit) = Panel(Modifier.tag("said"), Ink.Green.copy(alpha = 0.5f)) {
    Text(if (boards.size == 1) "Is it this one?" else "Is it one of these?", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleMedium)
    Small("The firmware on it was built for “${name ?: boards.first().label}”.${if (boards.size > 1) " That name stands for more than one board." else ""}", modifier = Modifier.padding(top = 3.dp))
    for (b in boards) Column(Modifier.padding(top = 14.dp)) {
        Text(b.label, color = Ink.White, style = MaterialTheme.typography.titleSmall)
        BoardGuide.features(b).takeIf { it.isNotEmpty() }?.let { Small(it, Ink.Text, Modifier.padding(top = 2.dp)) }
        Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
            SideButton("Pictures", Modifier.weight(0.7f).heightIn(min = 54.dp), Icon.Picture) { onPictures(b) }
            MainButton("Yes, it is", Modifier.weight(1f).tag("yes.${b.id}"), Icon.Check) { onChoose(b) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Question(text: String, help: String, answers: @Composable () -> Unit) {
    Text(text, Modifier.padding(top = 16.dp), color = Ink.White, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { answers() }
    Small(help)
}

@Composable
private fun AskTheBoard(s: IdentifyState, vm: IdentifyViewModel) = Panel {
    val device = s.devices.firstOrNull()
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(if (device == null) Icon.Plug else Icon.Chip, if (device == null) Ink.Blue else Ink.Green)
        Column(Modifier.weight(1f)) {
            Text(if (device == null) "No board on the cable" else "Ask the board", Modifier.semantics { heading() }, color = Ink.White, style = MaterialTheme.typography.titleMedium)
            Small(device?.identity ?: "Plug it in, or pick its chip below")
        }
    }
    Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(10.dp)) {
        when (s.family) {
            ChipFamily.NRF52840 -> Body(if (s.sameName.isEmpty()) "It announces itself as “${device?.productName ?: "nothing"}”, a name no board in the lists uses."
                else "It announces itself as “${device?.productName}”, as ${if (s.sameName.size == 1) "one board does" else "${s.sameName.size} boards do"}. They are flashed the same way but take different firmware, so which one it is still matters.", Ink.Muted)
            ChipFamily.RP2 -> Body("A Pico-family board. Its drive says which chip it has when you copy a file to it.", Ink.Muted)
            else -> if (s.sameName.isNotEmpty()) Body("Its firmware announces it as “${device?.productName}”.", Ink.Muted)
                else Body("An ESP32 board only announces its USB chip. Reading its own chip and flash size rules out every board built on something else. The board restarts once.", Ink.Muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.family != ChipFamily.NRF52840 && s.family != ChipFamily.RP2) SideButton("Read the chip", Modifier.weight(1f), Icon.Chip, device != null && s.busy == null, onClick = vm::readChip)
            SideButton("Ask firmware", Modifier.weight(1f), Icon.Question, device != null && s.busy == null, onClick = vm::askFirmware)
        }
        if (s.busy != null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), Ink.Blue, 2.2.dp); Body(s.busy, Ink.Muted) }
        s.trouble?.let { Note(it, NoteKind.FAULT) }
        s.chip?.let { Note(it, NoteKind.GOOD, Modifier.tag("chip")) }
        s.firmware?.let { Note(it.text, NoteKind.GOOD, Modifier.tag("said")) ; Small("That is what was installed on it, which is right unless someone flashed the wrong firmware before.") }
        if (s.family != ChipFamily.NRF52840 && s.family != ChipFamily.RP2 && (device == null || s.trouble != null || s.chipPicked != null)) {
            Choice("Or say which chip it has, if you know", listOf<EspChip?>(null) + EspChip.entries, s.chipPicked, { it?.label ?: "Not sure" }, onPick = vm::pickChip)
        }
    }
}

@Composable
private fun BoardEntry(e: Contender, family: ChipFamily?, onPictures: (Board) -> Unit, onChoose: (Board) -> Unit) =
    Panel(border = if (e.named) Ink.Green.copy(alpha = 0.5f) else Ink.Line, padding = PaddingValues(start = 18.dp, end = 12.dp, top = 14.dp, bottom = 8.dp)) {
        Text(e.board.label, color = if (e.against.isEmpty()) Ink.White else Ink.Muted, style = MaterialTheme.typography.titleSmall)
        e.board.otherNames.takeIf { it.isNotEmpty() }?.let { Small("Also called ${it.joinToString(", ")}") }
        if (e.named) Small("The firmware on the board names this one", Ink.Green, Modifier.padding(top = 3.dp))
        if (e.against.isNotEmpty()) Small("Set aside: ${e.against.joinToString("; ")}.", Ink.Amber, Modifier.padding(top = 3.dp))
        BoardGuide.features(e.board).takeIf { it.isNotEmpty() }?.let { Small(it, Ink.Text, Modifier.padding(top = 3.dp)) }
        if (e.why.isNotEmpty() && family == ChipFamily.ESP32) Small(e.why, modifier = Modifier.padding(top = 2.dp))
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), Arrangement.SpaceBetween) {
            LinkButton("Pictures", image = Icon.Picture) { onPictures(e.board) }
            LinkButton("This is my board", image = Icon.Check) { onChoose(e.board) }
        }
    }
