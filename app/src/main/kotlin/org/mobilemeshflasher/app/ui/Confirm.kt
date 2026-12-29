package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.mobilemeshflasher.app.flash.Drive
import org.mobilemeshflasher.app.flash.Drives
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.BoardSource
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.DriveInfo
import org.mobilemeshflasher.core.FirmwareRole
import org.mobilemeshflasher.core.Firmware

/** What the file's name says it is for, set beside what is known of the board: the two things to compare. */
@Composable
private fun Comparison(a: Assessment, board: String) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val name = a.name!!
    Fact("File", a.setup.firmware!!.name)
    if (!a.isBootloaderUpdate) Fact("Made for", listOfNotNull(name.boardWords ?: "its name does not say", listOfNotNull(name.project, "observer".takeIf { name.isObserver }, name.role?.label?.lowercase(), name.version).joinToString(" ").ifEmpty { null }).joinToString("\n"))
    else Fact("Made for", a.board!!.label)
    Fact("Your board", board)
}

private fun boardInWords(a: Assessment): String = when (a.source) {
    BoardSource.FAMILY_ONLY -> if (a.board!!.family == ChipFamily.ESP32) "An ESP32 board; USB does not say which" else a.board!!.label
    BoardSource.BOOTLOADER_FILE -> a.devices.firstOrNull()?.let { it.productName ?: it.kind } ?: "not plugged in"
    else -> a.board!!.label
}

/** The question asked before every flash. */
@Composable
fun ConfirmFlash(a: Assessment, onYes: () -> Unit, onNo: () -> Unit) {
    val boot = a.isBootloaderUpdate
    Sheet(if (boot) "Are you sure you have the right bootloader?" else "Are you sure you have the right firmware?", onNo, Icon.Warning, Ink.Amber,
        buttons = { SideButton("Cancel", Modifier.weight(0.75f), onClick = onNo); MainButton(if (boot) "Yes, update it" else "Yes, flash it", Modifier.weight(1f).tag("confirm"), onClick = onYes) }) {
        if (a.name?.role == FirmwareRole.CONDUIT) Note("A Conduit starts transmitting, at low power, as soon as it is installed. Transmitting without an antenna can damage the board.", NoteKind.WARNING, title = "Put the antenna on first")
        Comparison(a, boardInWords(a))
        for (w in a.warnings) Note(w, NoteKind.WARNING, title = "Check this")
        if (boot) {
            if (a.source == BoardSource.ANSWER) a.devices.firstOrNull()?.let { d ->
                if (d.nrfState == BootState.BOOTLOADER) Body("The board calls itself “${d.productName}” because it carries the other board's bootloader. That is expected, and is what this update replaces.")
                else Body("The board calls itself “${d.productName}”. That is the name of the firmware on it, which may have been made for the other board.")
            }
            Body("•  A bootloader for the wrong board, or a cable pulled at the wrong moment, can leave the board needing a debug probe to recover.")
            Body("•  Use a good cable, keep the board powered, and do not touch it until the app says it is done.")
            Body("•  The board's firmware is erased by this update, so flash firmware afterwards. Saved settings are normally kept.")
            Body("•  An OTAFIX bootloader then stays off USB. The app will ask you to double-tap RESET.")
        } else {
            if (a.source == BoardSource.FAMILY_ONLY && a.board!!.family == ChipFamily.ESP32) Body("The app checks the chip, not the board, so firmware for another board with the same chip would be written too.")
            if (a.name?.isObserver == true && !a.erases) Body("Observer firmware arranges the board's storage in its own way. A board that ran other firmware can lose its settings and identity key, so save those first if you want them back.")
            if (a.erases) Note(
                if (a.board!!.family == ChipFamily.ESP32) "Every setting, identity and contact on the board is lost."
                else "Every setting, identity and contact on the chip is lost. The board goes off USB for about 20 seconds while it erases. A separate flash chip, where a few boards keep a companion's contacts, is not reached.",
                NoteKind.WARNING, title = "Everything is erased first")
        }
        a.setup.firmware?.notice?.let { Note(it, NoteKind.INFO, title = "From ${if (a.name?.role == FirmwareRole.CONDUIT) "MeshOMatic" else "its publisher"}") }
        Small("Use at your own risk.")
    }
}

/** How to get a board's drive to show up, watching for it to do so, before Android's folder chooser opens. */
@Composable
fun DriveHowTo(a: Assessment, onRestartPico: () -> Unit, onGo: (Drive?) -> Unit, onNo: () -> Unit) {
    val context = LocalContext.current
    val before = remember { Drives.ready(context).map { it.name }.toSet() }
    val ready by produceState(emptyList<Drive>()) { while (true) { value = withContext(Dispatchers.IO) { Drives.ready(context) }; delay(600) } }
    // One that has just appeared is the board's. One that was there already may be a memory card, unless the board is showing its drive.
    val found = ready.firstOrNull { it.name !in before } ?: ready.singleOrNull().takeIf { a.setup.cable.any { it.showsDrive } }
    Sheet("Copy to the board's drive", onNo, Icon.Drive, buttons = {
        SideButton("Cancel", Modifier.weight(0.75f), onClick = onNo)
        MainButton(if (found == null) "Choose the drive" else "Open ${found.name}", Modifier.weight(1f).tag("openDrive")) { onGo(found) }
    }) {
        if (a.board?.family == ChipFamily.RP2) {
            val pico = a.setup.cable.firstOrNull { it.family == ChipFamily.RP2 }
            when {
                pico == null -> Instruction(1, "Unplug the Pico. Hold its BOOTSEL button and plug it into the phone.")
                pico.showsDrive -> Instruction(1, "The Pico is in its bootloader. Nothing to do here.")
                else -> {
                    Instruction(1, "The Pico is running firmware. Have the app restart it into its bootloader, or unplug it, hold its BOOTSEL button and plug it back in.")
                    SideButton("Restart it into its bootloader", Modifier.fillMaxWidth(), Icon.Power, onClick = onRestartPico)
                }
            }
            Instruction(2, "Android finds a drive called RPI-RP2 or RP2350. That can take a few seconds.")
        } else {
            Instruction(1, "With the board plugged in, tap its RESET button twice, quickly.")
            Instruction(2, "Android finds a drive named after the board. That can take a few seconds.")
        }
        Instruction(3, if (found?.start != null) "On the next screen tap “Use this folder”, then “Allow”." else "On the next screen open that drive, tap “Use this folder”, then “Allow”.")
        if (found != null) Note("Android has found the drive “${found.name}”.", NoteKind.GOOD, Modifier.tag("driveFound"))
        else Row(horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), Ink.Blue, 2.2.dp); Small("Watching for the drive…") }
        Small("The app checks that the drive belongs to the right board before copying anything.")
    }
}

/** The same question as [ConfirmFlash], for a drive that has been checked. */
@Composable
fun ConfirmDrive(a: Assessment, info: DriveInfo, warning: String?, onYes: () -> Unit, onNo: () -> Unit) {
    val boot = a.setup.firmware?.kind == Firmware.Kind.NRF_BOOTLOADER
    Sheet(if (boot) "Are you sure you have the right bootloader?" else "Are you sure you have the right firmware?", onNo, Icon.Warning, Ink.Amber,
        buttons = { SideButton("Cancel", Modifier.weight(0.75f), onClick = onNo); MainButton("Yes, copy it", Modifier.weight(1f).tag("confirm"), onClick = onYes) }) {
        Comparison(a, info.model ?: info.boardId ?: "not stated")
        Fact("Bootloader", info.bootloader ?: "not stated")
        for (w in listOfNotNull(warning) + a.warnings) Note(w, NoteKind.WARNING, title = "Check this")
        if (boot) Body("This replaces the board's bootloader. Keep it powered and the cable still until the app says it is done. The board's firmware is normally kept.")
        Small("Use at your own risk.")
    }
}

private val RISKS = listOf(
    "Firmware made for a different board can leave yours not working, or driving its radio wrongly, until the right firmware is flashed.",
    "A bootloader for the wrong board, or a cable pulled during a bootloader update, can leave a board that only a debug probe can recover.",
    "The app checks what it can: the chip, the flash size, and the board where USB reveals it. It often cannot tell exactly which board you have, and it cannot know whether a file is right for it.",
    "Erasing a board removes its settings, identity and contacts for good.",
)

/** The full notice: shown the first three times the app is opened, and whenever the amber strip is tapped. */
@Composable
fun RiskNotice(firstRuns: Boolean, onClose: () -> Unit) =
    Sheet("Use at your own risk", onClose, Icon.Warning, Ink.Amber, mustAnswer = firstRuns, buttons = { MainButton("I understand", Modifier.weight(1f), onClick = onClose) }) {
        Body("This app writes firmware and bootloaders to radio boards. That can go wrong, and when it does the app cannot always put it right.")
        for (r in RISKS) Body("•  $r")
        Body("You are responsible for choosing the right file for your exact board. The app is free, open-source software provided as it is, with no warranty of any kind; its authors are not liable for damaged boards or lost data.")
        if (firstRuns) Small("This notice is shown the first three times the app is opened. It stays one tap away, in the amber box on the main screen.")
    }
