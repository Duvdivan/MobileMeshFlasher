package org.mobilemeshflasher.core.nrf

import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.u32

/**
 * Reads the bootloader update files published for Adafruit-style nRF52840 bootloaders (the
 * `update-…_nosd.uf2` files, including the OTAFIX builds) and prepares the bootloader inside for serial DFU.
 * Which boards may take which bootloader comes from the board catalogue.
 *
 * A wrong or damaged bootloader can leave a board that only a debug probe can revive, so this is
 * deliberately strict: anything it does not fully recognise is refused, and nothing is sent.
 * The checks on the settings block and on the two UICR words are the ones the bootloader itself
 * applies when the same file is copied onto its USB drive.
 */
object BootloaderUf2 {
    /** UF2 family that marks a block as part of a bootloader update. */
    const val FAMILY = 0xD663823CL

    // nRF52840 memory map as these bootloaders are built.
    private const val REGION_START = 0xF4000L          // bootloader code begins here
    private const val REGION_END = 0xFE000L            // and must end before the MBR parameter page
    private const val MBR_END = 0x1000L
    private const val UICR_START = 0x10001000L
    private const val UICR_END = 0x10002000L
    private const val RAM_START = 0x20000000L
    private const val RAM_END = 0x20040000L

    // "CF2" settings block every UF2 bootloader carries.
    private const val CFG_MAGIC0 = 0x1E9E10F1L
    private const val CFG_MAGIC1 = 0x20227A79L
    private const val CFG_BOARD_USB_ID = 0xD0L

    fun isBootloaderUf2(file: ByteArray): Boolean = Uf2.firstFamily(file) == FAMILY

    /** [usbId] is the USB vendor:product id the bootloader will use, from its own settings block. */
    class Info(val image: ByteArray, val version: String?, val boardId: String?, val usbId: Long?)

    fun read(file: ByteArray): Info {
        val blocks = Uf2.blocks(file)
        if (blocks.isEmpty()) throw FlashException("The bootloader file is empty.")
        if (blocks.any { it.family != FAMILY }) {
            throw FlashException("This file mixes a bootloader update with something else. It will not be sent.")
        }
        val code = sortedMapOf<Long, ByteArray>()
        val uicr = sortedMapOf<Long, ByteArray>()
        for (b in blocks) {
            val end = b.address + b.data.size
            when {
                end <= MBR_END -> {}                                   // a copy of the MBR; the board ignores it too
                b.address >= REGION_START && end <= REGION_END -> code[b.address] = b.data
                b.address >= UICR_START && end <= UICR_END -> uicr[b.address] = b.data
                else -> throw FlashException("This bootloader file writes to 0x%X, outside the bootloader's own area. It may include a SoftDevice or be for a different chip. It will not be sent.".format(b.address))
            }
        }
        if (code.isEmpty() || code.firstKey() != REGION_START) {
            throw FlashException("This file's bootloader does not start at 0x%X, where an nRF52840 bootloader must. It will not be sent.".format(REGION_START))
        }
        val end = code.lastKey() + code.getValue(code.lastKey()).size
        val image = ByteArray(((end - REGION_START).toInt() + 3) / 4 * 4) { 0xFF.toByte() }
        for ((address, bytes) in code) bytes.copyInto(image, (address - REGION_START).toInt())

        // The image must open with a plausible start-up table: a stack pointer in RAM, a start address inside itself.
        val stack = image.u32(0)
        val reset = image.u32(4)
        if (stack <= RAM_START || stack > RAM_END || reset and 1L == 0L || reset < REGION_START || reset >= end) {
            throw FlashException("The bootloader in this file does not look like runnable nRF52840 code. It will not be sent.")
        }

        // UICR words 0x14 and 0x18 name where the bootloader and the MBR parameter page live. They must not move.
        fun uicrWord(address: Long): Long? {
            val entry = uicr.entries.firstOrNull { address >= it.key && address + 4 <= it.key + it.value.size } ?: return null
            return entry.value.u32((address - entry.key).toInt())
        }
        val bootAddress = uicrWord(UICR_START + 0x14)
        val paramPage = uicrWord(UICR_START + 0x18)
        if ((bootAddress != null && bootAddress != REGION_START) || (paramPage != null && paramPage != REGION_END)) {
            throw FlashException("This bootloader file expects a different memory layout from the one nRF52840 boards with this kind of bootloader have. It will not be sent.")
        }

        val settingsAt = findSettings(image)
            ?: throw FlashException("This bootloader file has no settings block, so it cannot be checked against the board. It will not be sent.")
        val usbId = setting(image, settingsAt, CFG_BOARD_USB_ID)

        val text = String(image, Charsets.ISO_8859_1)
        // Each is one line of the bootloader's INFO_UF2.TXT. A Board-ID may contain spaces ("TRACKER L1"),
        // so it runs to the end of its line, not to the first space.
        val boardId = Regex("Board-ID: ([ -~]+)").find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        val version = Regex("UF2 Bootloader ([!-~]+)").find(text)?.groupValues?.get(1)
        return Info(image, version, boardId, usbId)
    }

    private fun findSettings(image: ByteArray): Int? {
        var at = 0
        while (at + 16 <= image.size) {
            if (image.u32(at) == CFG_MAGIC0 && image.u32(at + 4) == CFG_MAGIC1) return at
            at += 4
        }
        return null
    }

    /** Settings are a count followed by key/value pairs of 32-bit words, after a 16-byte header. */
    private fun setting(image: ByteArray, at: Int, key: Long): Long? {
        val count = image.u32(at + 8).toInt()
        if (count < 0 || count > 256) return null
        for (i in 0 until count) {
            val pair = at + 16 + i * 8
            if (pair + 8 > image.size) return null
            if (image.u32(pair) == key) return image.u32(pair + 4)
        }
        return null
    }

    fun toDfuImage(file: ByteArray, board: Board, name: String): DfuImage {
        if (board.bootloaders.isEmpty()) {
            throw FlashException("Bootloader updates are not offered for ${board.label}: there is no published bootloader identity to check a file against. It will not be sent.")
        }
        val info = read(file)
        val match = board.bootloaders.firstOrNull { it.boardId == info.boardId }
            ?: throw FlashException("This bootloader is for “${info.boardId ?: "an unnamed board"}”, but the board is ${board.label}, which takes ${board.bootloaders.joinToString(" or ") { "“${it.boardId}”" }}. A bootloader for the wrong board can leave it unusable, so this app will not send it.")
        if (info.usbId != match.usbId) {
            throw FlashException("This bootloader names ${board.label}'s board but a different USB id (%s), so it is not the published build for it. It will not be sent.".format(info.usbId?.let { "%04X:%04X".format(it shr 16, it and 0xFFFF) } ?: "none"))
        }
        return DfuImage(
            info.image,
            InitPacket.build(info.image, InitPacket.REVISION_NRF52840),
            name,
            DfuImage.Target.BOOTLOADER,
            info.version,
        )
    }
}
