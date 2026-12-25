package org.meshflasher.core.esp

import org.meshflasher.core.u16

/**
 * What a firmware file for an ESP32-family chip says about itself.
 *
 * A file is either a single image (an application, starting with the image header) or a "merged" /
 * "factory" file holding bootloader, partition table and application, laid out as they sit in flash.
 * On the original ESP32 and the S2 the bootloader lives at 0x1000, so a merged file for those starts
 * with 0x1000 bytes of padding before the first header.
 */
class EspImage(val data: ByteArray, val fileName: String) {
    /** Offset of the first image header in the file: 0, or 0x1000 behind blank padding; -1 if there is none. */
    val headerAt: Int = when {
        isHeader(0) -> 0
        data.size > 0x1010 && isHeader(0x1000) && (0 until 0x1000).all { data[it] == 0xFF.toByte() } -> 0x1000
        else -> -1
    }

    private fun isHeader(at: Int): Boolean = data.size > at + 16 && (data[at].toInt() and 0xFF) == 0xE9

    val isEspImage: Boolean = headerAt >= 0

    /** Chip the image was built for, from its header; null if the file is not an image. */
    val chip: EspChip? = if (headerAt >= 0) EspChip.byImageChipId(data.u16(headerAt + 12)) else null

    /** The raw chip id in the header, for naming a chip this app does not know. */
    val chipId: Int? = if (headerAt >= 0) data.u16(headerAt + 12) else null

    /** A full image carries a partition table at 0x8000. */
    val hasPartitionTable: Boolean =
        data.size > 0x8002 && (data[0x8000].toInt() and 0xFF) == 0xAA && (data[0x8001].toInt() and 0xFF) == 0x50

    val looksMerged: Boolean = headerAt == 0x1000 || hasPartitionTable ||
        fileName.lowercase().let { "merged" in it || "factory" in it }

    /**
     * Flash size a full image was built for, from its bootloader's header; null for an app-only file,
     * whose header does not carry a meaningful one.
     */
    val declaredFlashSize: Long? = if (headerAt >= 0 && looksMerged && hasPartitionTable) {
        val code = (data[headerAt + 3].toInt() and 0xF0) shr 4
        if (code in 0..7) (1L shl code) * 1024 * 1024 else null
    } else null

    /** Where the file should be written when the user leaves the address on automatic. */
    val autoOffset: Long = if (looksMerged) 0x0 else 0x10000

    companion object {
        fun looksLikeEspImage(data: ByteArray): Boolean = EspImage(data, "").isEspImage
    }
}
