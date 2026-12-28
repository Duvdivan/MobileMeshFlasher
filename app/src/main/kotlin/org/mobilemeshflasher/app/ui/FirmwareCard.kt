package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.flash.BundleState
import org.mobilemeshflasher.app.flash.EspJob
import org.mobilemeshflasher.app.flash.Reading
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.Firmware
import org.mobilemeshflasher.core.FlashOptions
import org.mobilemeshflasher.core.nrf.BootloaderUf2

class FirmwareActions(
    val pick: () -> Unit, val download: () -> Unit, val stopLoading: () -> Unit, val sources: () -> Unit, val otherBoard: () -> Unit, val addExtra: () -> Unit, val clearExtras: () -> Unit,
    val options: ((FlashOptions) -> FlashOptions) -> Unit, val useDrive: () -> Unit,
)

/** Step 2: the firmware file, what it is, and how it will be written. */
@Composable
fun FirmwareCard(a: Assessment, reading: Reading?, bundle: BundleState?, act: FirmwareActions) {
    val firmware = a.setup.firmware
    Panel(border = when { a.problem != null -> Ink.Red.copy(alpha = 0.45f); firmware != null -> Ink.Green.copy(alpha = 0.35f); else -> Ink.Line }) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(if (bundle?.target != null) Icon.Zip else Icon.File, when { firmware == null -> Ink.Blue; a.problem != null -> Ink.Red; else -> Ink.Green })
            Column(Modifier.weight(1f)) {
                Text("STEP 2  ·  FIRMWARE", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                Text(if (firmware == null) "Choose a firmware file" else headline(a), Modifier.tag("fileTitle"), color = Ink.White, style = MaterialTheme.typography.titleMedium)
            }
            if (firmware != null && reading == null) Change(act)
        }
        Spacer(Modifier.height(12.dp))
        when {
            reading != null -> ReadingFile(reading, act.stopLoading)
            firmware == null -> Empty(act)
            else -> Loaded(a, firmware, bundle, act)
        }
    }
}

/** What the file is, in a few words: "Heltec v3 repeater" if its name says so. */
private fun headline(a: Assessment): String {
    val name = a.name!!
    val plain = name.role?.label?.replaceFirstChar { it.lowercase() }?.replace("bluetooth", "Bluetooth")?.replace("uSB", "USB")?.replace("wi-Fi", "Wi-Fi")?.replace("kISS", "KISS")
    val role = if (name.isObserver) "observer ($plain)" else plain
    return when {
        a.isBootloaderUpdate -> "Bootloader update"
        name.boardWords != null && role != null -> "${name.boardWords} $role"
        name.boardWords != null -> name.boardWords!!
        name.project != null && role != null -> "${name.project} $role"
        else -> a.setup.firmware!!.name
    }
}

/** Another file: from the phone, or a fresh download. */
@Composable
private fun Change(act: FirmwareActions) = Box {
    var open by remember { mutableStateOf(false) }
    LinkButton("Change") { open = true }
    DropdownMenu(open, { open = false }, containerColor = Ink.Raised, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Ink.LineStrong)) {
        for ((text, image, go) in listOf(Triple("Browse files", Icon.Folder, act.pick), Triple("Download the latest", Icon.Save, act.download)))
            DropdownMenuItem({ Text(text, color = Ink.White, style = MaterialTheme.typography.bodyLarge) }, { open = false; go() }, leadingIcon = { Glyph(image, Ink.Blue) })
    }
}

@Composable
private fun ReadingFile(r: Reading, onStop: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), Ink.Blue, 2.4.dp)
        Body(if (r.downloaded == null) "Reading ${r.name}${r.percent?.let { "  $it%" } ?: "…"}" else "Downloading ${r.name}${if (r.downloaded > 0) ", %.1f MB".format(r.downloaded / 1048576f) else "…"}", Ink.Muted, Modifier.weight(1f))
        if (r.downloaded != null) LinkButton("Cancel", onClick = onStop)
    }
    if (r.percent != null) LinearProgressIndicator({ r.percent / 100f }, Modifier.fillMaxWidth().padding(top = 10.dp), Ink.Blue, Ink.Raised)
}

@Composable
private fun Empty(act: FirmwareActions) {
    Surface(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = act.pick).tag("pickFile"), RoundedCornerShape(16.dp), Ink.Raised.copy(alpha = 0.55f), border = BorderStroke(1.dp, Ink.LineStrong)) {
        Column(Modifier.padding(vertical = 20.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Glyph(Icon.Folder, Ink.Blue, 28.dp)
            Text("Browse files", Modifier.padding(top = 8.dp), color = Ink.White, style = MaterialTheme.typography.labelLarge)
            Small("A .bin, .uf2 or .zip, or a whole Meshtastic release zip", modifier = Modifier.padding(top = 3.dp))
        }
    }
    SideButton("Download the latest", Modifier.fillMaxWidth().padding(top = 10.dp).tag("download"), Icon.Save, onClick = act.download)
    LinkButton("Where to get firmware", Modifier.padding(top = 2.dp), Icon.Outside, onClick = act.sources)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Loaded(a: Assessment, firmware: Firmware, bundle: BundleState?, act: FirmwareActions) {
    val name = a.name!!
    val image = a.image
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        name.project?.let { Tag(it, Ink.Blue, true) }
        val version = if (a.isBootloaderUpdate) try { BootloaderUf2.read(firmware.bytes).version } catch (e: Exception) { null } else name.version?.let { "v$it" }
        version?.let { Tag(it) }
        image?.chip?.let { Tag(it.label) }
        if (firmware.kind.family == ChipFamily.NRF52840) Tag("nRF52")
        if (firmware.kind.family == ChipFamily.RP2) Tag("Pico")
        if (image != null) Tag(if (image.looksMerged) "Full image" else "App-only update")
        Tag(if (firmware.bytes.size >= 1 shl 20) "%.2f MB".format(firmware.bytes.size / 1048576f) else "%d KB".format(firmware.bytes.size / 1024))
    }
    Small(firmware.name, modifier = Modifier.padding(top = 10.dp))
    val extras = a.plan.orEmpty().drop(1)
    for (e in extras) Row(Modifier.padding(top = 5.dp), Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
        Glyph(Icon.Plus, Ink.Green, 14.dp); Small(e.label.replace(" → ", ", for the partition "))
    }
    if (bundle?.target != null) {
        for (note in bundle.notes) Small(note, Ink.Amber, Modifier.padding(top = 5.dp))
        LinkButton("Pick another board from this zip", Modifier.padding(top = 2.dp), Icon.Zip, onClick = act.otherBoard)
    }

    a.problem?.let { Note(it, NoteKind.FAULT, Modifier.padding(top = 12.dp).tag("problem")) }
    for (w in a.warnings) Note(w, NoteKind.WARNING, Modifier.padding(top = 12.dp).tag("warning"), title = "Check this")

    if (a.canErase) {
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Ink.Line)
        ToggleRow("Erase everything first", "A fresh install: wipes settings, identity and contacts", a.setup.options.eraseFirst, Modifier.tag("erase"), Icon.Eraser, Ink.Amber) { on -> act.options { it.copy(eraseFirst = on) } }
    }
    if (a.board?.family == ChipFamily.ESP32 && image != null) Advanced(a, act)
    if (a.canUseDrive) LinkButton("Use the board's USB drive instead", Modifier.padding(top = 4.dp), Icon.Drive, onClick = act.useDrive)
}

@Composable
private fun Advanced(a: Assessment, act: FirmwareActions) {
    val o = a.setup.options
    val set = listOf(o.offset != null, o.baud != 921600, o.flashSize != null).count { it }
    var open by rememberSaveable { mutableStateOf(false) }
    Fold("Advanced", open, { open = !open }, Modifier.padding(top = 4.dp), if (set > 0) "$set changed" else null) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice("Write address", listOf(null, 0x0L, 0x10000L), o.offset, {
                when (it) { null -> "Automatic (0x%X)".format(a.image!!.autoOffset); 0L -> "0x0, a full image"; else -> "0x10000, an app-only update" }
            }) { v -> act.options { it.copy(offset = v) } }
            Choice("Speed, for boards with a USB-serial chip", EspJob.SPEEDS, o.baud, { "%,d baud".format(it) }) { v -> act.options { it.copy(baud = v) } }
            Choice("Flash size, if the chip cannot say", listOf(null, 4L shl 20, 8L shl 20, 16L shl 20, 32L shl 20), o.flashSize, { if (it == null) "Read it from the chip" else "${it shr 20} MB" }) { v -> act.options { it.copy(flashSize = v) } }
            if (a.image!!.partitions.isNotEmpty()) Column {
                Text("Extra files for a full Meshtastic install", color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
                Small("The update helper (mt-…-ota.bin or bleota….bin) and the web files (littlefs-….bin). A release zip brings them along by itself; here they can be added one at a time.", modifier = Modifier.padding(top = 3.dp))
                Row {
                    LinkButton("Add a file", image = Icon.Plus, onClick = act.addExtra)
                    if (a.setup.extras.isNotEmpty()) LinkButton("Remove extras", image = Icon.Bin, onClick = act.clearExtras)
                }
            }
        }
    }
}
