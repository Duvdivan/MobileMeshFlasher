package org.mobilemeshflasher.core.esp

import org.mobilemeshflasher.core.u16
import org.mobilemeshflasher.core.u32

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
    val hasPartitionTable: Boolean = PartitionTable.startsAt(data, PartitionTable.ADDRESS)

    /**
     * True for a full image, which holds everything a blank board needs to start. Told by its layout, or by
     * a name that says so: images built on Zephyr have no partition table at the usual place.
     */
    val looksMerged: Boolean = headerAt == 0x1000 || hasPartitionTable ||
        fileName.lowercase().let { "merged" in it || "factory" in it }

    /** The partition table inside a full image; empty for an app-only file. */
    val partitions: List<Partition> = if (hasPartitionTable) PartitionTable.read(data, PartitionTable.ADDRESS) else emptyList()

    /** The project name an application image carries in its description block, or null if it has none. */
    val projectName: String? = run {
        val at = headerAt + 32                                   // 24-byte image header, 8-byte segment header
        if (headerAt < 0 || looksMergedByLayout() || data.size < at + 80 || data.u32(at) != APP_DESCRIPTION_MAGIC) null
        else String(data, at + 48, 32, Charsets.ISO_8859_1).substringBefore('\u0000')
    }

    private fun looksMergedByLayout(): Boolean = headerAt == 0x1000 || hasPartitionTable

    /**
     * True for Meshtastic's update helper (bleota*.bin, mt-*-ota.bin): a small program that belongs in the
     * second application slot. Written where firmware goes, it would replace the firmware.
     */
    val isUpdateHelper: Boolean = projectName?.replace("-", "")?.contains("MeshtasticOTA", ignoreCase = true) == true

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
        private const val APP_DESCRIPTION_MAGIC = 0xABCD5432L

        fun looksLikeEspImage(data: ByteArray): Boolean = EspImage(data, "").isEspImage
    }
}
