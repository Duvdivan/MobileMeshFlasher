package org.mobilemeshflasher.core.nrf

import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.u16
import org.mobilemeshflasher.core.u32

/**
 * An application firmware ready to send to an nRF52 bootloader: the raw program plus the short
 * "init packet" the bootloader checks before accepting it.
 */
class DfuImage(
    val firmware: ByteArray,
    val initPacket: ByteArray,
    val source: String,
    val target: Target = Target.APPLICATION,
    /** Bootloaders only: the version text found inside the image, for showing to the user. */
    val version: String? = null,
) {
    /** What the image replaces. [mode] is the value the DFU start packet carries for it. */
    enum class Target(val mode: Long) { BOOTLOADER(2), APPLICATION(4) }
}

/**
 * The init packet of Nordic's legacy DFU, as Adafruit-style bootloaders (including RAK's) expect it:
 * device type, device revision, application version, a list of accepted SoftDevices, then the
 * firmware's CRC-16. All little-endian.
 */
object InitPacket {
    /** The only device type these bootloaders accept. */
    const val DEVICE_TYPE = 0x0052
    private const val ANY_SOFTDEVICE = 0xFFFE

    /** Device revision the bootloader demands for a bootloader update on an nRF52840. */
    const val REVISION_NRF52840 = 52840

    /** [deviceRevision] is only checked by the board for bootloader updates; applications pass "any". */
    fun build(firmware: ByteArray, deviceRevision: Int = 0xFFFF): ByteArray {
        val crc = Crc16.compute(firmware)
        return byteArrayOf(
            DEVICE_TYPE.toByte(), (DEVICE_TYPE shr 8).toByte(),
            deviceRevision.toByte(), (deviceRevision shr 8).toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),     // application version: any
            0x01, 0x00,                                                     // one SoftDevice entry
            ANY_SOFTDEVICE.toByte(), (ANY_SOFTDEVICE shr 8).toByte(),
            crc.toByte(), (crc shr 8).toByte(),
        )
    }

    /** Checks an init packet taken from a package against its firmware. Throws if the bootloader would reject it. */
    fun check(initPacket: ByteArray, firmware: ByteArray) {
        if (initPacket.size < 12) throw FlashException("The package's init packet is too short to be valid.")
        val type = initPacket.u16(0)
        if (type != DEVICE_TYPE) {
            throw FlashException("This package was built for device type 0x%04X; RAK's bootloader only accepts 0x%04X.".format(type, DEVICE_TYPE))
        }
        val count = initPacket.u16(8)
        val crcAt = 10 + count * 2
        if (initPacket.size < crcAt + 2) throw FlashException("The package's init packet is cut short.")
        if (initPacket.size == crcAt + 2) {
            val want = initPacket.u16(crcAt)
            val have = Crc16.compute(firmware)
            if (want != have) {
                throw FlashException("The package is damaged: its firmware checksum is 0x%04X but the package says 0x%04X.".format(have, want))
            }
        }
        // A longer tail means a signed or hashed package; the bootloader will judge that itself.
    }
}

/** Reads a `.uf2` file and turns its application into a [DfuImage]. */
object Uf2 {
    private const val MAGIC_START0 = 0x0A324655L
    private const val MAGIC_START1 = 0x9E5D5157L
    private const val MAGIC_END = 0x0AB16F30L
    private const val FLAG_NOT_MAIN_FLASH = 0x1L
    private const val FLAG_FAMILY_PRESENT = 0x2000L

    /** UF2 family for application firmware on any nRF52840 board. */
    const val FAMILY_NRF52840 = 0xADA52840L

    /** Every UF2 family a Raspberry Pi RP2040 or RP2350 boot ROM can be given. */
    val RP2040_FAMILIES = setOf(0xE48BFF56L)
    val RP2350_FAMILIES = setOf(0xE48BFF57L, 0xE48BFF59L, 0xE48BFF5AL, 0xE48BFF5BL)
    val RP2_FAMILIES = setOf(0xE48BFF56L, 0xE48BFF57L, 0xE48BFF58L, 0xE48BFF59L, 0xE48BFF5AL, 0xE48BFF5BL)

    fun looksLikeUf2(data: ByteArray): Boolean =
        data.size >= 512 && data.u32(0) == MAGIC_START0 && data.u32(4) == MAGIC_START1

    class Parsed(val startAddress: Long, val data: ByteArray, val families: Set<Long>)

    /** One 512-byte UF2 block: where its payload goes, and the family it is tagged with (null if untagged). */
    class Block(val address: Long, val data: ByteArray, val family: Long?)

    fun blocks(file: ByteArray): List<Block> {
        if (!looksLikeUf2(file)) throw FlashException("This is not a UF2 file.")
        if (file.size % 512 != 0) throw FlashException("The UF2 file is cut short (its size is not a multiple of 512 bytes).")
        val out = mutableListOf<Block>()
        for (at in file.indices step 512) {
            if (file.u32(at) != MAGIC_START0 || file.u32(at + 4) != MAGIC_START1 || file.u32(at + 508) != MAGIC_END) {
                throw FlashException("The UF2 file is damaged at block ${at / 512}.")
            }
            val flags = file.u32(at + 8)
            if (flags and FLAG_NOT_MAIN_FLASH != 0L) continue
            val size = file.u32(at + 16).toInt()
            if (size <= 0 || size > 476) throw FlashException("The UF2 file is damaged at block ${at / 512}.")
            val family = if (flags and FLAG_FAMILY_PRESENT != 0L) file.u32(at + 28) else null
            out += Block(file.u32(at + 12), file.copyOfRange(at + 32, at + 32 + size), family)
        }
        return out
    }

    /** The family of the file's first block; enough to tell a bootloader update from application firmware. */
    fun firstFamily(file: ByteArray): Long? =
        if (looksLikeUf2(file) && file.u32(8) and FLAG_FAMILY_PRESENT != 0L) file.u32(28) else null

    fun parse(file: ByteArray): Parsed {
        val chunks = sortedMapOf<Long, ByteArray>()
        val families = mutableSetOf<Long>()
        for (b in blocks(file)) {
            b.family?.let { families += it }
            chunks[b.address] = b.data
        }
        if (chunks.isEmpty()) throw FlashException("The UF2 file holds no firmware.")
        val start = chunks.firstKey()
        val end = chunks.lastKey() + chunks.getValue(chunks.lastKey()).size
        if (end - start > 2L * 1024 * 1024) throw FlashException("The UF2 file spans more memory than any supported board has.")
        // Gaps stay erased (0xFF). The bootloader writes whole 4-byte words, so round the length up as nrfutil does.
        val image = ByteArray(((end - start).toInt() + 3) / 4 * 4) { 0xFF.toByte() }
        for ((address, bytes) in chunks) bytes.copyInto(image, (address - start).toInt())
        return Parsed(start, image, families)
    }

    /** Where application firmware begins after SoftDevice S140 version 6 and version 7. */
    private val knownAppStarts = setOf(0x26000L, 0x27000L)

    /**
     * Converts a UF2 for a board whose application begins at [appStart].
     * Serial DFU cannot say where to put the firmware: the bootloader puts it where the board's own
     * application begins. So a UF2 aimed anywhere else is refused. With [appStart] 0 (a board whose
     * layout is not known) the file's own address is accepted if it is one of the two real layouts.
     */
    fun toDfuImage(file: ByteArray, appStart: Long, maxSize: Int, name: String): DfuImage {
        val p = parse(file)
        if (p.families.isNotEmpty() && p.families.none { it == FAMILY_NRF52840 || (it shr 16) == 0x239AL }) {
            throw FlashException("This UF2 is not for an nRF52840 board (family %s).".format(p.families.joinToString { "0x%08X".format(it) }))
        }
        if (appStart == 0L && p.startAddress !in knownAppStarts) {
            throw FlashException("This UF2 starts at 0x%X, which is not where application firmware starts on an nRF52840 board. It may be a bootloader update. Nothing was written.".format(p.startAddress))
        }
        if (appStart != 0L && p.startAddress != appStart) {
            throw FlashException("This UF2 starts at 0x%X, but this board's firmware must start at 0x%X. It may be a bootloader update or built for a different board. Nothing was written.".format(p.startAddress, appStart))
        }
        if (p.data.size > maxSize) throw FlashException("The firmware (%,d bytes) is larger than this board can hold (%,d).".format(p.data.size, maxSize))
        return DfuImage(p.data, InitPacket.build(p.data), name)
    }
}
