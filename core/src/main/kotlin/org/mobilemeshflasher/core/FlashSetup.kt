package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspImage
import org.mobilemeshflasher.core.esp.EspPlan
import org.mobilemeshflasher.core.esp.EspWrite
import org.mobilemeshflasher.core.nrf.BootloaderUf2
import org.mobilemeshflasher.core.nrf.NrfEraser

/**
 * The choices for one run. [offset], [baud] and [flashSize] apply to ESP32 boards only: [offset] null means
 * "decide from the file", [flashSize] null means "ask the chip". [eraseFirst] wipes the chip before writing,
 * on ESP32 and nRF52 alike.
 */
data class FlashOptions(val eraseFirst: Boolean = false, val offset: Long? = null, val baud: Int = 921600, val flashSize: Long? = null)

/** A board the person named: picked from the list, settled on in the identification guide, or confirmed after its firmware named it. */
class BoardChoice(val board: Board, val fromGuide: Boolean = false, val fromFirmware: Boolean = false)

/** What the firmware on the cable's board says it was built for: its [words], and the boards in this app's list that fit them. */
class Said(val words: String, val boards: List<Board>)

/** What says which board this is. */
enum class BoardSource { NOTHING, CHOICE, ANSWER, USB_NAME, BOOTLOADER_FILE, FAMILY_ONLY }

/** Everything the person has set up for a flash: what is plugged in, the files, and the choices made. */
class FlashSetup(
    val cable: List<UsbBoard> = emptyList(),
    val firmware: Firmware? = null,
    val extras: List<Firmware> = emptyList(),
    val choice: BoardChoice? = null,
    /** The answer to "which of these two boards is it?", when the board on the cable needed asking about. */
    val answer: Lookalikes.Answer? = null,
    val options: FlashOptions = FlashOptions(),
    /** What the firmware on the board said when it was last asked. It settles nothing by itself: the wrong firmware may be on it. */
    val said: Said? = null,
) {
    fun with(
        cable: List<UsbBoard> = this.cable, firmware: Firmware? = this.firmware, extras: List<Firmware> = this.extras,
        choice: BoardChoice? = this.choice, answer: Lookalikes.Answer? = this.answer, options: FlashOptions = this.options, said: Said? = this.said,
    ) = FlashSetup(cable, firmware, extras, choice, answer, options, said)
}

/**
 * What can be said about a [FlashSetup] before anything is written: which board is in play, whether the
 * file can go on it, what to warn about, and what is still missing.
 */
class Assessment(val setup: FlashSetup) {
    private val firmware = setup.firmware
    private val bootloaderId: String? =
        if (firmware?.kind == Firmware.Kind.NRF_BOOTLOADER) try { BootloaderUf2.read(firmware.bytes).boardId } catch (e: FlashException) { null } else null

    /** What the file's name says it is; null without a file. */
    val name: FirmwareName? = firmware?.let { FirmwareName.parse(it.name) }

    /** The board in play and what says so. Null when nothing is plugged in and no file is chosen. */
    val board: Board?
    val source: BoardSource

    init {
        val cable = setup.cable
        // The board on the cable comes before the file: a file left over from the last board must not decide
        // what this one is. The file decides only when nothing is plugged in, or the board's USB id is one
        // that ESP32 and nRF52 boards share.
        val family = cable.mapNotNull { it.certainFamily }.distinct().singleOrNull()
            ?: firmware?.kind?.family
            ?: cable.mapNotNull { it.family }.distinct().singleOrNull()
        val found: Pair<Board?, BoardSource> = when {
            setup.choice != null -> setup.choice.board to BoardSource.CHOICE
            setup.answer?.choice?.board != null -> setup.answer.choice.board to BoardSource.ANSWER
            family == null -> null to BoardSource.NOTHING
            family == ChipFamily.RP2 -> Boards.anyPico to BoardSource.FAMILY_ONLY
            family == ChipFamily.ESP32 -> cable.firstNotNullOfOrNull { Boards.detectEsp32(it.productName).singleOrNull() }?.let { it to BoardSource.USB_NAME }
                ?: (Boards.otherEsp32 to BoardSource.FAMILY_ONLY)
            else -> Boards.forBootloaderId(bootloaderId)?.let { it to BoardSource.BOOTLOADER_FILE }
                ?: cable.firstOrNull { it.family == ChipFamily.NRF52840 }?.let { Boards.detectNrf52(it.productName) }?.let { it to BoardSource.USB_NAME }
                ?: (Boards.otherNrf52 to BoardSource.FAMILY_ONLY)
        }
        board = found.first
        source = found.second
    }

    /** The plugged-in devices that could be the board in play. */
    val devices: List<UsbBoard> = board?.let { UsbBoard.candidates(setup.cable, it.family) }.orEmpty()

    val isBootloaderUpdate: Boolean get() = firmware?.kind == Firmware.Kind.NRF_BOOTLOADER
    val usesDrive: Boolean get() = board?.family == ChipFamily.RP2
    val canErase: Boolean get() = board?.family == ChipFamily.ESP32 || (board?.family == ChipFamily.NRF52840 && !isBootloaderUpdate)
    val erases: Boolean get() = canErase && setup.options.eraseFirst

    /** The file as an ESP32 image, if it is one. */
    val image: EspImage? = firmware?.takeIf { it.kind == Firmware.Kind.ESP_IMAGE }?.let { EspImage(it.bytes, it.name) }

    /** What an ESP32 run will write, in order; null if these files cannot be written together. */
    val plan: List<EspWrite>?

    /** Why the file cannot go on this board as things are set, or null. */
    val problem: String?

    init {
        var writes: List<EspWrite>? = null
        var why = when {
            firmware == null -> null
            board == null -> firmware.problemFor(Boards.otherEsp32)                 // a file of no kind this app knows
            else -> firmware.problemFor(board)
        }
        if (why == null && image != null && board?.family == ChipFamily.ESP32) {
            try {
                writes = EspPlan.build(image, setup.options.offset, setup.extras.map { it.name to it.bytes })
                if (setup.options.eraseFirst) why = EspPlan.eraseProblem(image)
            } catch (e: FlashException) {
                why = e.message
            }
        }
        if (why == null && board?.family == ChipFamily.NRF52840 && erases && board.appStart !in NrfEraser.worksAt) {
            why = "Erasing needs to know the board's model, and it could not be recognised from USB. Choose the board from the list, or turn the erase off."
        }
        if (why == null && firmware != null && devices.size > 1 && board?.family != ChipFamily.RP2) {
            why = "${devices.size} boards are plugged in that this could go to. Unplug all but the one to flash."
        }
        if (why == null && board != null && setup.cable.any { it.isBoard } && devices.isEmpty() && !usesDrive) {
            why = "The board on the cable is not ${article(board.label)} ${board.label}. Check the choice, or the cable."
        }
        plan = writes
        problem = why
    }

    /** Whether the file could also be copied onto the drive the board's bootloader shows. */
    val canUseDrive: Boolean = board?.family == ChipFamily.NRF52840 && problem == null && firmware != null && firmware.canCopyToDrive(board)

    /** Things that look wrong but are the person's to judge. Each is one sentence or two. */
    val warnings: List<String> = buildList {
        if (name?.role == FirmwareRole.CONDUIT && !erases) add("MeshOMatic installs a Conduit on an erased board. Without that, settings left by the firmware before can get in its way.")
        clash()?.let { add(it) }
        if (setup.answer != null && firmware != null) Lookalikes.fileNameConflict(firmware.name, setup.answer)?.let { if (isEmpty()) add(it) }
        if (image != null && board?.family == ChipFamily.ESP32) EspPlan.addressWarning(image, setup.options.offset)?.let { add(it) }
        // Running firmware says which board it is; if that board does not take this bootloader, say so.
        if (isBootloaderUpdate && source != BoardSource.ANSWER) {
            val device = devices.singleOrNull()
            val seen = device?.let { Boards.detectNrf52(it.productName) }
            if (seen != null && seen.bootloaders.isNotEmpty() && seen.bootloaders.none { it.boardId == bootloaderId }) {
                add("The board on the cable calls itself “${device.productName}”, which takes the bootloader ${seen.bootloaders.joinToString(" or ") { it.boardId }}. This file is for $bootloaderId.")
            }
        }
    }

    /** A sentence if the file's name points to a different board than the one in play. */
    private fun clash(): String? {
        val named = name?.board ?: return null
        val device = devices.singleOrNull()
        if (board == null || named.family != board.family) return null            // refused already, with its own reason
        if (source == BoardSource.CHOICE || source == BoardSource.ANSWER) {
            if (named.id == board.id || board.source.isEmpty()) return null         // the catch-all entries name no board
            return "The file is named for the ${named.label}, but you said this board is ${article(board.label)} ${board.label}."
        }
        if (board.family == ChipFamily.ESP32) {
            return if (source == BoardSource.USB_NAME && named.id != board.id) "The file is named for the ${named.label}, but the board's own firmware says it is ${article(board.label)} ${board.label}." else null
        }
        val announced = device?.productName ?: return null
        val fits = Boards.sharingNameWith(announced)
        if (fits.isEmpty() || (named.usbNames.isEmpty() && named.bootloaders.isEmpty()) || fits.any { it.id == named.id }) return null
        return "The file is named for the ${named.label}, but the board on the cable says it is “$announced”."
    }

    private fun article(label: String): String = if (label.firstOrNull()?.lowercaseChar() in setOf('a', 'e', 'i', 'o', 'u')) "an" else "a"

    /** What the person still has to do before flashing can start, or null if nothing. */
    val missing: String? = when {
        firmware == null && setup.cable.none { it.isBoard } -> "Plug in your board and choose a firmware file"
        firmware == null -> "Choose a firmware file"
        problem != null -> null
        usesDrive -> null
        devices.isEmpty() -> "Plug in your board"
        else -> null
    }

    val isReady: Boolean get() = firmware != null && board != null && problem == null && missing == null
}
