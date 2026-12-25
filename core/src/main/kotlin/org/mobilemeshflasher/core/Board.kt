package org.mobilemeshflasher.core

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
 * bootloader shows when entered from running firmware, or 0 if not known.
 */
class BootloaderIdentity(val boardId: String, val usbId: Long, val cdcOnlyPid: Int = 0)

/** One board the app offers. Everything about an ESP32 board's chip is read from the chip itself at flash time. */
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
    /** Which project's device list this entry and its name come from: "MeshCore", "Meshtastic", or "" for the catch-alls. */
    val source: String = "",
) {
    override fun toString(): String = label
}

object Boards {
    /** For boards that are not in the list. The chip is still identified before anything is written. */
    val otherEsp32 = Board("other-esp32", "Other ESP32 board", "", ChipFamily.ESP32)

    /**
     * For nRF52840 boards with a UF2 bootloader that are not in the list. A .uf2 is placed where the file
     * itself says, so it must have been built for the board's SoftDevice.
     */
    val otherNrf52 = Board("other-nrf52840", "Other nRF52840 board (UF2 bootloader)", "", ChipFamily.NRF52840, maxAppSize = 0xED000 - 0x26000)

    /** Every board: MeshCore's flasher list, then Meshtastic's device list, then the two catch-alls. */
    val all: List<Board> = generatedBoards + listOf(otherEsp32, otherNrf52)

    fun byId(id: String): Board? = all.firstOrNull { it.id == id }

    /** Every bootloader USB id in the catalogue, for recognising a board that is sitting in its bootloader. */
    val bootloaderUsbIds: Set<Long> = all.flatMap { b ->
        b.bootloaders.flatMap { i -> listOfNotNull(i.usbId, if (i.cdcOnlyPid != 0) (i.usbId and 0xFFFF0000L) or i.cdcOnlyPid.toLong() else null) }
    }.toSet()
}
