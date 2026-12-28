package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspChip

enum class ChipFamily {
    /** Any Espressif chip with the ROM serial bootloader: ESP32, S2, S3, C3, C6 and relatives. */
    ESP32,
    /** nRF52840 with an Adafruit-style UF2 bootloader. */
    NRF52840,
    /** Raspberry Pi RP2040 / RP2350: flashed only by copying a .uf2 onto the USB drive its boot ROM presents. */
    RP2,
}

/**
 * How a bootloader built for a board identifies itself: the Board-ID text inside it and the USB
 * vendor:product id it uses (vendor in the high 16 bits). [cdcOnlyPid] is the product id the same
 * bootloader shows when entered from running firmware, or 0 if not known. [model] is the product name
 * it announces on USB, or "" if not known.
 */
class BootloaderIdentity(val boardId: String, val usbId: Long, val cdcOnlyPid: Int = 0, val model: String = "")

/** One board the app knows. Everything about an ESP32 board's chip is read from the chip itself at flash time. */
class Board(
    val id: String,
    val label: String,
    val maker: String,
    val family: ChipFamily,
    /** nRF52: address where application firmware begins, or 0 if the board's SoftDevice version is not known. */
    val appStart: Long = 0,
    /** nRF52: largest application the board can hold. */
    val maxAppSize: Int = 0,
    /** nRF52: the bootloaders that may be installed on this board; empty means bootloader updates are not offered. */
    val bootloaders: List<BootloaderIdentity> = emptyList(),
    /** RP2: the UF2 family ids this board's boot ROM accepts. */
    val uf2Families: List<Long> = emptyList(),
    /** Which projects' device lists name this board: "MeshCore", "Meshtastic", both, or "" for the catch-alls. */
    val source: String = "",
    /** Other names the same board goes by, usually the other project's name for it. */
    val aliases: List<String> = emptyList(),
    /**
     * The product names this board's running firmware announces on USB. Nearly every nRF52 board has one; of
     * the ESP32 boards only the few whose firmware runs the USB port itself (see [EspPort.FIRMWARE]).
     */
    val usbNames: List<String> = emptyList(),
    /** ESP32: the chip the board carries, or null if the published data does not say. */
    val chip: EspChip? = null,
    /** ESP32: the flash size, in megabytes, the board's firmware is laid out for; 0 if not published. */
    val flashMb: Int = 0,
    /** ESP32: the USB vendor:product ids its board definition lists (vendor in the high 16 bits). */
    val usbIds: List<Long> = emptyList(),
    /** File names of Meshtastic's own illustrations of this board, on its flasher site. */
    val pictures: List<String> = emptyList(),
    /**
     * The kinds of screen the board's firmware drives; several where the two projects or their builds
     * differ, [Screen.MONO] with [Screen.NONE] where the firmware looks for a small screen that may not
     * be fitted, and empty where the source does not say.
     */
    val screens: List<Screen> = emptyList(),
    /** The radio chips the board's firmware is built for; several where it tries each. Empty if not stated. */
    val radios: List<String> = emptyList(),
    /**
     * False if the board's firmware has no GPS at all, true if it expects one could be there (built in
     * or on a socket: the source does not tell those apart), null if nothing is stated.
     */
    val gps: Boolean? = null,
) {
    /** [aliases] without those that differ from the label only in capitals: "Heltec V3" for "Heltec v3". */
    val otherNames: List<String> get() = aliases.filter { !it.equals(label, ignoreCase = true) }

    override fun toString(): String = label
}

/** A kind of screen a board can carry, as far as the firmware written for it shows. */
enum class Screen(val words: String) {
    NONE("no screen"),
    MONO("a small black-and-white screen"),
    COLOUR("a colour screen"),
    EPAPER("an e-paper screen"),
}

/**
 * One firmware target in Meshtastic's device list: [hwModel] is the hardware model number firmware built
 * for it reports, [slug] that number's name, and [boardId] the entry in this app's list (null for devices
 * that are not flashed, such as Linux ones).
 */
class MeshtasticTarget(val target: String, val hwModel: Int, val slug: String, val name: String, val boardId: String?)

/** Whether an nRF52 board on USB is sitting in its bootloader or running firmware. */
enum class BootState { BOOTLOADER, FIRMWARE, UNKNOWN }

object Boards {
    /** Any ESP32-family board. Nothing about the model matters: the chip is identified before anything is written. */
    val otherEsp32 = Board("other-esp32", "ESP32-family board", "", ChipFamily.ESP32)

    /**
     * An nRF52840 board with a UF2 bootloader whose model is not known. A .uf2 is placed where the file
     * itself says, so it must have been built for the board's SoftDevice.
     */
    val otherNrf52 = Board("other-nrf52840", "nRF52840 board (model not identified)", "", ChipFamily.NRF52840, maxAppSize = 0xED000 - 0x26000)

    /** Any Pico-family board. Its drive says which chip it has, and the file is checked against that. */
    val anyPico = Board("any-pico", "Raspberry Pi Pico family board", "", ChipFamily.RP2,
        uf2Families = listOf(0xE48BFF56, 0xE48BFF59, 0xE48BFF5A, 0xE48BFF5B, 0xE48BFF57))

    /** Every board: the two projects' lists merged, then the catch-alls. */
    val all: List<Board> = generatedBoards + listOf(otherEsp32, otherNrf52, anyPico)

    fun byId(id: String): Board? = all.firstOrNull { it.id == id }

    /** Every bootloader USB id in the catalogue, for recognising a board that is sitting in its bootloader. */
    val bootloaderUsbIds: Set<Long> = all.flatMap { b ->
        b.bootloaders.flatMap { i -> listOfNotNull(i.usbId, if (i.cdcOnlyPid != 0) (i.usbId and 0xFFFF0000L) or i.cdcOnlyPid.toLong() else null) }
    }.toSet()

    private fun norm(name: String?): String = name?.trim()?.lowercase().orEmpty()

    private val nrf = generatedBoards.filter { it.family == ChipFamily.NRF52840 }
    private val byFirmwareName: Map<String, List<Board>> =
        nrf.flatMap { b -> b.usbNames.map { norm(it) to b } }.filter { it.first.isNotEmpty() }.groupBy({ it.first }, { it.second })
    private val byBootloaderName: Map<String, List<Board>> =
        nrf.flatMap { b -> b.bootloaders.map { norm(it.model) to b } }.filter { it.first.isNotEmpty() }.groupBy({ it.first }, { it.second })

    /**
     * Whether an nRF52 board is in its bootloader, from what it shows on USB. A bootloader started by
     * double-tapping RESET shows a drive, which firmware never does. Otherwise the product name decides,
     * when it is one this catalogue knows as only a bootloader's or only a firmware's (two names,
     * "HT-n5262" and "XIAO nRF52840", are used by both). Last comes the id: applications set the top bit
     * of the product id, and without it only Adafruit's ids are trusted to mean a bootloader, because
     * Seeed's Wio Tracker L1 uses one id for its bootloader and its firmware.
     */
    fun bootState(usbId: Long, productName: String?, showsDrive: Boolean): BootState {
        if (showsDrive) return BootState.BOOTLOADER
        val name = norm(productName)
        val bootloader = name in byBootloaderName
        val firmware = name in byFirmwareName
        if (bootloader != firmware) return if (bootloader) BootState.BOOTLOADER else BootState.FIRMWARE
        if ((usbId and 0x8000L) != 0L) return BootState.FIRMWARE
        if ((usbId shr 16) == 0x239AL && usbId in bootloaderUsbIds) return BootState.BOOTLOADER
        return BootState.UNKNOWN
    }

    /** Every nRF52 board that announces itself on USB as [productName], running firmware or in its bootloader. */
    fun announcing(productName: String?): List<Board> {
        val name = norm(productName)
        return (byBootloaderName[name].orEmpty() + byFirmwareName[name].orEmpty()).distinct()
    }

    /**
     * Every nRF52 board that could be the one announcing [productName], generously: the boards known to say
     * it, and the boards whose firmware shares a name with any of those. A bootloader's name is published
     * for fewer boards than carry it, so the first list alone would leave real owners of it out.
     */
    fun sharingNameWith(productName: String?): List<Board> {
        val known = announcing(productName)
        val names = known.flatMap { it.usbNames }.map { norm(it) }.toSet()
        return (known + names.flatMap { byFirmwareName[it].orEmpty() }).distinct()
    }

    /** One stand-in for several boards the app treats alike, or null if they differ in layout. */
    private fun group(id: String, members: List<Board>, bootloaders: List<BootloaderIdentity>, hint: String): Board? {
        val layout = members.map { it.appStart to it.maxAppSize }.distinct().singleOrNull() ?: return null
        // Name the stand-in after the member the USB name or Board-ID is plainly about: "WisCore RAK4631
        // Board" should read as the RAK 4631, not as whichever RAK-based board sorts first.
        val words = Regex("[a-z0-9]+").findAll(hint.lowercase()).map { it.value }.filter { it.length >= 3 }.toList()
        fun likeness(b: Board): Int { val flat = b.label.lowercase().filter { it.isLetterOrDigit() }; return words.count { it in flat } }
        val names = members.sortedByDescending { likeness(it) }.map { it.label }.distinct()
        val label = if (names.size <= 2) names.joinToString(" / ") else "${names[0]} and ${names.size - 1} boards like it"
        return Board(id, label, "", ChipFamily.NRF52840, layout.first, layout.second, bootloaders.distinctBy { it.boardId },
            aliases = names.drop(1), usbNames = members.flatMap { it.usbNames }.distinct())
    }

    /**
     * The nRF52 board a USB product name points to, or null when the name is unknown or the boards that
     * use it are laid out differently. Related boards often share a name (every RAK4631-based board says
     * "WisCore RAK4631 Board"), so the answer may stand for several boards that are flashed the same way.
     */
    fun detectNrf52(productName: String?): Board? {
        val name = norm(productName)
        if (name.isEmpty()) return null
        val asBootloader = byBootloaderName[name].orEmpty()
        val asFirmware = byFirmwareName[name].orEmpty()
        if (asFirmware.isEmpty()) {
            // only a bootloader says this, so it names exactly the bootloader that is installed
            return group("detected", asBootloader, asBootloader.flatMap { it.bootloaders }.filter { norm(it.model) == name }, name)
        }
        val members = (asBootloader + asFirmware).distinct()
        return group("detected", members, members.flatMap { it.bootloaders }, name)
    }

    private val byEspName: Map<String, List<Board>> = generatedBoards.filter { it.family == ChipFamily.ESP32 }
        .flatMap { b -> b.usbNames.map { norm(it) to b } }.filter { it.first.isNotEmpty() }.groupBy({ it.first }, { it.second })

    /**
     * The ESP32 boards whose firmware announces itself as [productName]. Empty for almost all of them: the
     * chip's own port and the bridge chips say the same thing on every board.
     */
    fun detectEsp32(productName: String?): List<Board> = byEspName[norm(productName)].orEmpty()

    private fun flat(name: String) = name.lowercase().filter { it.isLetterOrDigit() }
    private val bySaid: Map<String, List<Board>> by lazy { generatedMeshCoreNames.entries.associate { (said, ids) -> flat(said) to ids.mapNotNull(::byId) } }

    /**
     * The boards that firmware built for [name] can be on: those listed under it, or under a name that differs only in
     * case, spaces and punctuation, and those MeshCore's source gives that name to ("Heltec V4.3 OLED" is the Heltec v4's).
     * A name newer than the list is tried without its screen and its minor revision. Empty if nothing fits.
     */
    fun named(name: String?): List<Board> {
        fun exactly(n: String): List<Board> = flat(n).let { key -> if (key.isEmpty()) emptyList() else (generatedBoards.filter { b -> (listOf(b.label) + b.aliases).any { flat(it) == key } } + bySaid[key].orEmpty()).distinct() }
        val full = name.orEmpty().trim()
        val noScreen = full.replace(Regex("""\s+(OLED|TFT)$""", RegexOption.IGNORE_CASE), "")
        return sequenceOf(full, noScreen, noScreen.replace(Regex("""(\bV\d+)\.\d+\b""", RegexOption.IGNORE_CASE), "$1")).map(::exactly).firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    /** What MeshCore's firmware may call [board], beyond the names it is listed under. */
    fun saidNames(board: Board): List<String> = generatedMeshCoreNames.filter { (said, ids) -> board.id in ids && (listOf(board.label) + board.aliases).none { flat(it) == flat(said) } }.keys.toList()

    /** The boards a bootloader file's Board-ID belongs to, as one stand-in, or null if no board here carries it. */
    fun forBootloaderId(boardId: String?): Board? {
        if (boardId.isNullOrEmpty()) return null
        val members = nrf.filter { b -> b.bootloaders.any { it.boardId == boardId } }
        return group("bootloader-file", members, members.flatMap { it.bootloaders }.filter { it.boardId == boardId }, boardId)
    }

    /** The USB product name the bootloader with [boardId] announces, or null if it is not known. */
    fun bootloaderModel(boardId: String?): String? =
        nrf.flatMap { it.bootloaders }.firstOrNull { it.boardId == boardId && it.model.isNotEmpty() }?.model

    /**
     * What a board's USB name says about a bootloader update that was just sent. [expected] is the name
     * the new bootloader announces, [before] the name the old one announced, [now] what the board says
     * since coming back. A name only proves something when the update changes it.
     */
    fun bootloaderUpdateVerdict(expected: String?, before: String?, now: String?): String {
        val same = { a: String?, b: String? -> norm(a).isNotEmpty() && norm(a) == norm(b) }
        return when {
            expected == null || norm(now).isEmpty() -> "The board is back in a bootloader. Its USB name does not say which version."
            same(now, expected) && !same(before, expected) -> "Confirmed: the bootloader now calls itself “${now?.trim()}”, the name of the one in the file."
            same(now, expected) -> "The bootloader calls itself “${now?.trim()}”, as it did before: the name is the same for every version, so the version cannot be confirmed from USB."
            norm(now) in byBootloaderName -> "The board still calls itself “${now?.trim()}”, not “$expected”: the new bootloader does not seem to have been installed."
            else -> "The board is back in a bootloader calling itself “${now?.trim()}”, which this app does not know. The file's bootloader would say “$expected”."
        }
    }

    /**
     * Why a bootloader file with [fileBoardId] should not go on a board whose installed bootloader calls
     * itself [productName], or null. Only a name this catalogue knows, belonging to other boards, counts:
     * an unknown name proves nothing.
     */
    fun bootloaderMismatch(fileBoardId: String?, productName: String?): String? {
        val installed = byBootloaderName[norm(productName)] ?: return null
        val ids = installed.flatMap { it.bootloaders }.filter { norm(it.model) == norm(productName) }.map { it.boardId }.distinct()
        if (fileBoardId in ids) return null
        return "The board's bootloader calls itself “${productName?.trim()}” (${ids.joinToString(" / ")}), but this file is a bootloader for $fileBoardId."
    }
}
