package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspImage
import org.mobilemeshflasher.core.nrf.DfuImage
import org.mobilemeshflasher.core.nrf.BootloaderUf2
import org.mobilemeshflasher.core.nrf.DfuPackage
import org.mobilemeshflasher.core.nrf.Uf2

/** A firmware file the user picked, identified by its contents and not by its name. */
class Firmware(val name: String, val bytes: ByteArray, /** What its publisher wants read before it is flashed, or null. */ val notice: String? = null) {
    enum class Kind(val family: ChipFamily?, val label: String) {
        ESP_IMAGE(ChipFamily.ESP32, "ESP32-family firmware image (.bin)"),
        NRF_PACKAGE(ChipFamily.NRF52840, "nRF52 update package (.zip)"),
        NRF_UF2(ChipFamily.NRF52840, "nRF52 firmware (.uf2)"),
        NRF_BOOTLOADER(ChipFamily.NRF52840, "nRF52 bootloader update (.uf2)"),
        RP2_UF2(ChipFamily.RP2, "Raspberry Pi Pico firmware (.uf2)"),
        UNKNOWN(null, "not a firmware file this app recognises"),
    }

    val kind: Kind = when {
        BootloaderUf2.isBootloaderUf2(bytes) -> Kind.NRF_BOOTLOADER
        Uf2.firstFamily(bytes) in Uf2.RP2_FAMILIES -> Kind.RP2_UF2
        Uf2.looksLikeUf2(bytes) -> Kind.NRF_UF2
        DfuPackage.looksLikeZip(bytes) -> Kind.NRF_PACKAGE
        EspImage.looksLikeEspImage(bytes) -> Kind.ESP_IMAGE
        else -> Kind.UNKNOWN
    }

    /** Why this file cannot go on [board], or null if it can. */
    fun problemFor(board: Board): String? = try {
        when {
            kind == Kind.UNKNOWN -> "This is ${kind.label}. ESP32 boards take a .bin; nRF52 boards take a .zip update package or a .uf2; Pico boards take a .uf2."
            kind.family != board.family -> "This file is ${kind.label}, which is for a different kind of chip than this board (${board.label}). Choose a file made for this board."
            board.family == ChipFamily.ESP32 -> { espImage(); null }
            board.family == ChipFamily.RP2 -> { picoUf2(board); null }
            else -> { dfuImage(board); null }
        }
    } catch (e: FlashException) {
        e.message
    }

    /** The file as an ESP32-family image. Which chip it is for is checked against the real chip at flash time. */
    fun espImage(): EspImage {
        val image = EspImage(bytes, name)
        if (!image.isEspImage) throw FlashException("This file is not an ESP32-family firmware image.")
        if (image.chip == null) {
            throw FlashException("This firmware was built for an Espressif chip this app does not know (chip id ${image.chipId}).")
        }
        if (image.isUpdateHelper) {
            throw FlashException("This is Meshtastic's update helper, not firmware. Written on its own it would replace the board's firmware. Choose the .factory.bin as the file, then add this one as an extra file.")
        }
        return image
    }

    /** The file as Pico firmware for [board]: every block must be tagged for a chip that board's boot ROM accepts. */
    fun picoUf2(board: Board): ByteArray {
        val families = Uf2.blocks(bytes).map { it.family }.toSet()
        val wrong = families.filter { it == null || it !in board.uf2Families }
        if (wrong.isNotEmpty()) {
            throw FlashException("This .uf2 was built for a different chip than the one on ${board.label} (%s). The board would ignore it.".format(wrong.joinToString { f -> f?.let { "family 0x%08X".format(it) } ?: "untagged" }))
        }
        return bytes
    }

    /**
     * Whether this file can be put on [board] by copying it onto the board's bootloader drive.
     * A Pico can only be flashed that way; for an nRF52 board it is an alternative for .uf2 files.
     */
    fun canCopyToDrive(board: Board): Boolean = problemFor(board) == null && when (board.family) {
        ChipFamily.RP2 -> true
        ChipFamily.NRF52840 -> kind == Kind.NRF_UF2 || kind == Kind.NRF_BOOTLOADER
        ChipFamily.ESP32 -> false
    }

    fun dfuImage(board: Board): DfuImage = when (kind) {
        Kind.NRF_PACKAGE -> DfuPackage.read(bytes, board.maxAppSize, name)
        Kind.NRF_UF2 -> Uf2.toDfuImage(bytes, board.appStart, board.maxAppSize, name)
        Kind.NRF_BOOTLOADER -> BootloaderUf2.toDfuImage(bytes, board, name)
        else -> throw FlashException("This file is not nRF52 firmware.")
    }
}
