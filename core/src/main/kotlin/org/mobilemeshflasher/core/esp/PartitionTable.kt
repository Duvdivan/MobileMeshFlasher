package org.mobilemeshflasher.core.esp

import org.mobilemeshflasher.core.u32

/** One entry of an ESP32 board's partition table: a named region of its flash. */
class Partition(val name: String, val type: Int, val subtype: Int, val offset: Long, val size: Long) {
    val isApp: Boolean get() = type == 0
    /** The firmware slot a board falls back to when nothing tells it otherwise. */
    val isFactory: Boolean get() = type == 0 && subtype == 0
    /** For a slot that over-the-air updates use, its number: 0, 1, …; else -1. */
    val otaSlot: Int get() = if (type == 0 && subtype in 0x10..0x1F) subtype - 0x10 else -1
    /** The second application slot, where an over-the-air update (or its helper program) lives. */
    val isSecondApp: Boolean get() = otaSlot == 1
    /** Where the board notes which slot to start. */
    val isOtaData: Boolean get() = type == 1 && subtype == 0
    /** A data partition holding a SPIFFS or LittleFS filesystem. */
    val isFilesystem: Boolean get() = type == 1 && (subtype == 0x82 || subtype == 0x83)
}

/** Reads the table ESP-IDF keeps at 0x8000: 32-byte entries, each opening with AA 50. */
object PartitionTable {
    const val ADDRESS = 0x8000
    const val SIZE = 0xC00

    fun startsAt(data: ByteArray, at: Int): Boolean =
        data.size > at + 2 && (data[at].toInt() and 0xFF) == 0xAA && (data[at + 1].toInt() and 0xFF) == 0x50

    /** The entries from [start] on, or an empty list if there is no table there. */
    fun read(data: ByteArray, start: Int): List<Partition> = buildList {
        var at = start
        while (at + 32 <= data.size && at < start + SIZE && startsAt(data, at)) {
            val name = String(data, at + 12, 16, Charsets.ISO_8859_1).substringBefore('\u0000')
            add(Partition(name, data[at + 2].toInt() and 0xFF, data[at + 3].toInt() and 0xFF, data.u32(at + 4), data.u32(at + 8)))
            at += 32
        }
    }
}
