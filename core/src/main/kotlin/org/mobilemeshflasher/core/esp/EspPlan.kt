package org.mobilemeshflasher.core.esp

import org.mobilemeshflasher.core.FlashException

/** One file to write to an ESP32 board's flash, and where. */
class EspWrite(val label: String, val data: ByteArray, val offset: Long)

/**
 * Works out everything a flash run will write. Usually that is one file. A full install of Meshtastic
 * also writes an update helper into the second application slot and a filesystem image into the
 * filesystem partition; where those are differs from board to board, so the addresses are read from the
 * partition table inside the main firmware image, the same table the board will use.
 */
object EspPlan {
    private const val LITTLEFS_MAGIC = "littlefs"

    /** The size a littlefs image says its filesystem has (block size × block count), or null if it does not say. */
    internal fun littlefsSize(bytes: ByteArray): Long? {
        if (bytes.size < 32 || String(bytes, 8, 8, Charsets.ISO_8859_1) != LITTLEFS_MAGIC) return null
        fun word(at: Int) = (0..3).fold(0L) { v, i -> v or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }
        val blockSize = word(24); val blockCount = word(28)
        if (blockSize !in 128..65536 || blockSize.countOneBits() != 1 || blockCount !in 1..0xFFFFF) return null
        return blockSize * blockCount
    }

    /** Why [main] cannot follow a full erase, or null if it can. */
    fun eraseProblem(main: EspImage): String? =
        if (main.looksMerged) null
        else "This file is an app-only update. Erasing the board first would also remove the bootloader and partition table it relies on, and the board would not start. Turn the erase off, or choose the full image: its name ends in -merged.bin (MeshCore) or .factory.bin (Meshtastic)."

    /** What is likely wrong with writing [main] at an address chosen by hand, or null. */
    fun addressWarning(main: EspImage, offsetOverride: Long?): String? = when {
        offsetOverride == null || offsetOverride == main.autoOffset -> null
        main.looksMerged -> "This is a full image, which belongs at 0x0. Written at 0x%X the board will not start it.".format(offsetOverride)
        else -> "This looks like an app-only update, which belongs at 0x10000. Written at 0x%X it replaces the board's bootloader, and the board will not start.".format(offsetOverride)
    }

    /** [offsetOverride] null means "decide from the file". [extras] are (file name, bytes) pairs. */
    fun build(main: EspImage, offsetOverride: Long?, extras: List<Pair<String, ByteArray>> = emptyList()): List<EspWrite> {
        val mainOffset = offsetOverride ?: main.autoOffset
        val writes = mutableListOf(EspWrite(main.fileName, main.data, mainOffset))
        if (extras.isEmpty()) return writes
        if (main.partitions.isEmpty() || mainOffset != 0L) {
            throw FlashException("Extra files can only go with a full firmware image (a .factory.bin or merged .bin written at 0x0), because their places are read from it.")
        }
        val used = mutableSetOf<String>()
        for ((name, bytes) in extras) {
            val extra = EspImage(bytes, name)
            val partition = if (extra.isEspImage) {
                if (!extra.isUpdateHelper) {
                    throw FlashException("“$name” is firmware, not an update helper or filesystem image, so it cannot be an extra file.")
                }
                if (extra.chip != main.chip) {
                    throw FlashException("“$name” is an update helper for ${extra.chip?.label ?: "another chip"}, but the firmware is for ${main.chip?.label}.")
                }
                main.partitions.firstOrNull { it.isSecondApp }
                    ?: throw FlashException("This firmware's layout has no second application slot, so there is nowhere for “$name” to go.")
            } else {
                val looksLikeFilesystem = (bytes.size > 16 && String(bytes, 8, 8, Charsets.ISO_8859_1) == LITTLEFS_MAGIC) ||
                    name.lowercase().let { "littlefs" in it || "spiffs" in it }
                if (!looksLikeFilesystem) {
                    throw FlashException("“$name” is not an update helper or a filesystem image, so this app does not know where it belongs.")
                }
                main.partitions.firstOrNull { it.isFilesystem }
                    ?: throw FlashException("This firmware's layout has no filesystem partition, so there is nowhere for “$name” to go.")
            }
            // A littlefs image is built for one exact partition size and says so in its superblock. One built
            // for another board would still fit a larger partition, and the board would then find a filesystem
            // of the wrong size, so it is refused here.
            littlefsSize(bytes)?.let { declared ->
                if (declared != partition.size) {
                    throw FlashException("“$name” is a filesystem image of %,d bytes, but this firmware's “${partition.name}” partition is %,d bytes. It was built for a different board.".format(declared, partition.size))
                }
            }
            if (!used.add(partition.name)) throw FlashException("Two of the extra files belong in the same place (“${partition.name}”). Keep one.")
            if (bytes.size > partition.size) {
                throw FlashException("“$name” (%,d bytes) is too big for the “${partition.name}” partition (%,d bytes) in this firmware's layout.".format(bytes.size, partition.size))
            }
            writes += EspWrite("$name → ${partition.name}", bytes, partition.offset)
        }
        // Nothing may land on top of anything else.
        val sorted = writes.sortedBy { it.offset }
        for (i in 1 until sorted.size) {
            if (sorted[i - 1].offset + sorted[i - 1].data.size > sorted[i].offset) {
                throw FlashException("“${sorted[i - 1].label}” would run into “${sorted[i].label}”. These files do not belong together.")
            }
        }
        return writes
    }
}
