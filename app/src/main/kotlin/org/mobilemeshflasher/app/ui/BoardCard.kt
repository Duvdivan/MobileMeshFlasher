package org.mobilemeshflasher.app.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardSource
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.Lookalikes

/** Step 1: what is on the cable, and what the app takes it to be. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoardCard(a: Assessment, onIdentify: () -> Unit, onChoose: () -> Unit, onConfirm: (Board) -> Unit, onForget: () -> Unit, onLook: () -> Unit) {
    val device = a.devices.firstOrNull() ?: a.setup.cable.firstOrNull()
    val present = device != null
    Panel(border = if (present && a.devices.isNotEmpty()) Ink.Green.copy(alpha = 0.35f) else Ink.Line) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (present) Badge(Icon.Chip, Ink.Green) else Waiting()
            Column(Modifier.weight(1f)) {
                Text("STEP 1  ·  BOARD", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                Text(title(a, present), Modifier.tag("boardTitle"), color = Ink.White, style = MaterialTheme.typography.titleMedium)
                if (device != null) Small(device.identity)
            }
            IconTap(Icon.Refresh, "Look for the board again", onClick = onLook)
        }
        if (!present && a.source != BoardSource.CHOICE) NotShowing()
        else {
            Spacer(Modifier.height(12.dp))
            val state = a.devices.singleOrNull()?.takeIf { it.family == ChipFamily.NRF52840 }?.nrfState
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (a.source != BoardSource.FAMILY_ONLY) when (a.board?.family) { ChipFamily.ESP32 -> Tag(a.board!!.chip?.label ?: "ESP32"); ChipFamily.NRF52840 -> Tag("nRF52840"); ChipFamily.RP2 -> Tag("Pico"); null -> {} }
                if (state == BootState.BOOTLOADER) Tag("In its bootloader", Ink.Blue, true)
                if (state == BootState.FIRMWARE) Tag("Running firmware")
                when (a.source) {
                    BoardSource.CHOICE -> Tag(when { a.setup.choice?.fromGuide == true -> "From the guide"; a.setup.choice?.fromFirmware == true -> "You confirmed this"; else -> "You chose this" }, Ink.Blue, true)
                    BoardSource.ANSWER -> when (a.setup.answer?.by) {
                        Lookalikes.By.BOOTLOADER -> Tag("Known from its bootloader", Ink.Green, true)
                        Lookalikes.By.MEMORY -> Tag("You confirmed this before", Ink.Blue, true)
                        else -> Tag("You confirmed this", Ink.Blue, true)
                    }
                    BoardSource.USB_NAME -> Tag("Recognised from USB", Ink.Green, true)
                    else -> {}
                }
            }
            explain(a)?.let { Body(it, Ink.Muted, Modifier.padding(top = if (a.source == BoardSource.FAMILY_ONLY && state == null) 0.dp else 10.dp)) }
        }
        // the firmware on the board has named it: that is worth a tap, but not taken for granted
        val said = a.setup.said?.takeIf { present && a.source == BoardSource.FAMILY_ONLY && it.boards.size == 1 }
        if (said != null) SideButton("It is a ${said.boards.single().label}", Modifier.fillMaxWidth().padding(top = 10.dp).tag("confirmBoard"), Icon.Check, tint = Ink.Green) { onConfirm(said.boards.single()) }
        Spacer(Modifier.height(10.dp))
        val settled = a.source == BoardSource.USB_NAME || a.source == BoardSource.ANSWER
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            if (a.setup.choice != null) SideButton("Detect it instead", Modifier.weight(1f), onClick = onForget)
            else SideButton(if (settled) "Not right?" else "Identify it", Modifier.weight(1f), Icon.Search, onClick = onIdentify)
            SideButton("Pick from list", Modifier.weight(1f), onClick = onChoose)
        }
    }
}

private fun title(a: Assessment, present: Boolean): String = when {
    a.source == BoardSource.CHOICE || a.source == BoardSource.ANSWER || a.source == BoardSource.USB_NAME -> a.board!!.label
    !present -> "Plug in your board"
    a.source == BoardSource.BOOTLOADER_FILE -> "nRF52 board"
    a.board === Boards.otherEsp32 -> "ESP32 board"
    a.board === Boards.otherNrf52 -> "nRF52 board"
    a.board === Boards.anyPico -> "Raspberry Pi Pico board"
    else -> "USB serial device"
}

/** One or two sentences on what is not known, and why it matters. */
private fun explain(a: Assessment): String? = when {
    a.source == BoardSource.CHOICE && a.setup.cable.isEmpty() -> "Not plugged in yet."
    a.source == BoardSource.ANSWER && a.devices.singleOrNull()?.let { it.nrfState == BootState.FIRMWARE && Lookalikes.questionFor(it.productName) != null } == true ->
        "The RAK4631 name above comes from the firmware that is on it now, not from the board."
    a.source == BoardSource.BOOTLOADER_FILE -> "The bootloader file you chose is for: ${a.board!!.label}."
    a.source != BoardSource.FAMILY_ONLY -> null
    a.setup.said != null -> "The firmware on it was built for “${a.setup.said!!.words}”. If that is your board, confirm it."
    a.board === Boards.otherEsp32 -> "USB does not say which ESP32 board this is. Check that your file is for your exact board; the chip and flash size are checked for you."
    a.board === Boards.otherNrf52 -> "This model is not in the app's list. Update packages (.zip) work as they are. To use a .uf2 or the erase option, pick the board from the list."
    a.board === Boards.anyPico -> "A Pico is flashed through its USB drive, which says which chip it has."
    else -> null
}

@Composable
private fun Waiting() {
    val pulse by rememberInfiniteTransition(label = "waiting").animateFloat(0.45f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulse")
    androidx.compose.foundation.layout.Box(Modifier.alpha(pulse)) { Badge(Icon.Plug, Ink.Blue) }
}

@Composable
private fun NotShowing() {
    var open by rememberSaveable { mutableStateOf(false) }
    Body("Use a USB-C data cable or an OTG adapter.", Ink.Muted, Modifier.padding(top = 12.dp))
    Fold("It is plugged in but not showing", open, { open = !open }) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Instruction(1, "Try another cable. Many only charge and carry no data.")
            Instruction(2, "ESP32 boards: hold BOOT, tap RESET, let go of BOOT.")
            Instruction(3, "nRF52 boards (RAK, T114, T-Echo and others): tap RESET twice, quickly.")
            Instruction(4, "Some phones need “OTG” switched on in their settings.")
        }
    }
}
