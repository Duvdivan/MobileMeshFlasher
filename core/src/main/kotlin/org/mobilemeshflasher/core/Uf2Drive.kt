package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.nrf.Uf2

/**
 * What a board's bootloader says about itself in the INFO_UF2.TXT file on its USB drive. Pico boot ROMs and
 * Adafruit-style nRF52 bootloaders all write the same three lines: a version, "Model:" and "Board-ID:".
 */
class DriveInfo(val bootloader: String?, val model: String?, val boardId: String?) {
    companion object {
        fun parse(text: String): DriveInfo {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            fun field(name: String) = lines.firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()
            val first = lines.firstOrNull { it.startsWith("UF2 Bootloader", ignoreCase = true) }
            return DriveInfo(first?.substringAfter("UF2 Bootloader")?.trim(), field("Model"), field("Board-ID"))
        }
    }
}

/** Decides whether a drive the user picked is the right place to copy a firmware file for a board. */
object Uf2Drive {
    /** [refusal] non-null means do not copy; [warning] non-null means ask the user before copying. */
    class Verdict(val refusal: String? = null, val warning: String? = null)

    /** [infoText] is the content of INFO_UF2.TXT in the chosen folder, or null if it has no such file. */
    fun check(infoText: String?, board: Board, firmware: Firmware): Verdict {
        if (infoText == null) {
            return Verdict(refusal = "That folder is not a board's bootloader drive: it has no INFO_UF2.TXT. Put the board in its bootloader, then choose the drive that appears.")
        }
        val info = DriveInfo.parse(infoText)
        val names = listOfNotNull(info.model, info.boardId).joinToString(" ")
        if (names.isEmpty()) return Verdict(refusal = "That drive's INFO_UF2.TXT does not say what board it is, so nothing was copied.")
        val isPico = Regex("RP2\\d*|RPI-RP2", RegexOption.IGNORE_CASE).containsMatchIn(names)
        val called = "“${info.model ?: info.boardId}”"

        return when (board.family) {
            ChipFamily.RP2 -> {
                // The drive says which Pico chip it is; a file tagged for the other one would be ignored.
                val accepts = if (Regex("RP2350", RegexOption.IGNORE_CASE).containsMatchIn(names)) Uf2.RP2350_FAMILIES else Uf2.RP2040_FAMILIES
                val families = Uf2.blocks(firmware.bytes).map { it.family }.toSet()
                when {
                    !isPico -> Verdict(refusal = "That drive belongs to $called, not a Raspberry Pi Pico. Nothing was copied.")
                    families.any { it == null || it !in accepts } -> Verdict(refusal = "This .uf2 was built for a different Pico chip than the one on that drive ($called). The board would ignore it, so nothing was copied.")
                    else -> Verdict()
                }
            }
            ChipFamily.NRF52840 -> when {
                isPico -> Verdict(refusal = "That drive belongs to a Raspberry Pi Pico ($called), not ${board.label}. Nothing was copied.")
                board.bootloaders.isEmpty() -> Verdict()
                board.bootloaders.any { it.boardId == info.boardId } -> Verdict()
                else -> {
                    val expected = board.bootloaders.joinToString(" or ") { "“${it.boardId}”" }
                    val stakes = if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) "A bootloader for the wrong board can leave it unusable." else "Firmware for the wrong board will not work on it."
                    Verdict(warning = "The board on this drive identifies itself as “${info.boardId ?: "unknown"}”, but ${board.label} normally shows $expected. This can be right if the board came with another model's bootloader. $stakes Continue only if you are sure which board this is.")
                }
            }
            ChipFamily.ESP32 -> Verdict(refusal = "ESP32 boards have no bootloader drive.")
        }
    }
}
