package org.mobilemeshflasher.core.esp

import org.mobilemeshflasher.core.u32

/**
 * Checks an app-only file against the board it is about to go on.
 *
 * A full image brings its own bootloader and partition table; an app-only file relies on the ones already
 * on the board. If they are missing, or give firmware less room than the file needs, the board would not
 * start afterwards although every byte was written and verified. And a board that has taken an update over
 * Wi-Fi starts from its second slot, so new firmware in the first one would never run. All three can be seen
 * by reading a few kilobytes of the board's flash first.
 */
object EspUpdate {
    /**
     * [problem] non-null means do not write. [forget] is the region to blank so that the board starts the
     * slot being written, or null if it already will. [note] is for the log.
     */
    class Verdict(val problem: String? = null, val forget: Partition? = null, val note: String? = null)

    private const val FULL_IMAGE = "Use the full image instead: its name ends in -merged.bin (MeshCore) or .factory.bin (Meshtastic)."

    /**
     * [table] is what the board holds at [PartitionTable.ADDRESS]; [read] fetches the start of a partition,
     * given it and a length.
     */
    fun check(table: ByteArray, size: Int, offset: Long, read: (Partition, Int) -> ByteArray): Verdict {
        val partitions = PartitionTable.read(table, 0)
        if (partitions.isEmpty()) {
            return Verdict("This file is an app-only update, and this board has nothing for it to update: its flash holds no partition table. It was probably erased, or has never been flashed. $FULL_IMAGE Nothing was written.")
        }
        val target = partitions.firstOrNull { it.isApp && it.offset == offset }
            ?: return Verdict("This file is an app-only update for 0x%X, but on this board firmware starts at %s. It was laid out for different firmware. $FULL_IMAGE Nothing was written."
                .format(offset, partitions.filter { it.isApp }.joinToString(" or ") { "0x%X".format(it.offset) }.ifEmpty { "no address at all" }))
        if (size > target.size) {
            return Verdict("This firmware (%,d bytes) does not fit the space this board's current layout gives it (%,d bytes), so it would not start. $FULL_IMAGE Nothing was written.".format(size, target.size))
        }
        val otaData = partitions.firstOrNull { it.isOtaData } ?: return Verdict()
        val starts = startedSlot(partitions, read(otaData, 0x20), read(Partition(otaData.name, 1, 0, otaData.offset + 0x1000, 0x1000), 0x20))
        // With its note blank, a board starts its factory slot if it has one, else its first.
        val fallback = partitions.firstOrNull { it.isFactory } ?: partitions.firstOrNull { it.otaSlot == 0 }
        return when {
            starts == null || starts.offset == target.offset -> Verdict()
            fallback?.offset == target.offset -> Verdict(forget = otaData,
                note = "This board was last updated over Wi-Fi and starts from its second slot (“${starts.name}”). It is being switched back to “${target.name}”, where this file goes.")
            else -> Verdict(note = "This board starts “${starts.name}”, not “${target.name}”, where this file goes. It may keep running its old firmware.")
        }
    }

    /**
     * The slot the board starts, as ESP-IDF's bootloader decides it: of the two notes (one per sector) the
     * valid one with the higher number wins, and that number, counted from 1, picks the slot in turn.
     */
    internal fun startedSlot(partitions: List<Partition>, first: ByteArray, second: ByteArray): Partition? {
        val slots = partitions.filter { it.otaSlot >= 0 }.sortedBy { it.otaSlot }
        val number = listOf(first, second).mapNotNull { sequence(it) }.maxOrNull()
        if (number == null) return partitions.firstOrNull { it.isFactory } ?: slots.firstOrNull()
        return if (slots.isEmpty()) null else slots[((number - 1) % slots.size).toInt()]
    }

    /** The number in one note, or null if the note is blank, damaged, or marks firmware that failed to start. */
    private fun sequence(note: ByteArray): Long? {
        if (note.size < 32) return null
        val number = note.u32(0)
        val state = note.u32(24)
        if (number == 0xFFFFFFFFL || number == 0L || state == 3L || state == 4L || note.u32(28) != crc(note, 4)) return null
        return number
    }

    /** CRC-32 as the ESP32's ROM computes it when started from 0xFFFFFFFF, which is how these notes are sealed. */
    private fun crc(data: ByteArray, length: Int): Long {
        var c = 0
        for (i in 0 until length) {
            c = c xor (data[i].toInt() and 0xFF)
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
        }
        return c.inv().toLong() and 0xFFFFFFFFL
    }
}
