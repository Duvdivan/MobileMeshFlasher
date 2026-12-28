package org.mobilemeshflasher.core.esp

import org.mobilemeshflasher.core.le32

/**
 * Builds the commands understood by the ROM bootloader built into every ESP32-family chip.
 * Layouts follow Espressif's serial protocol as implemented by esptool; the tests compare
 * each one byte for byte with what esptool itself sends.
 */
object EspProtocol {
    const val FLASH_BEGIN = 0x02
    const val SYNC = 0x08
    const val WRITE_REG = 0x09
    const val READ_REG = 0x0A
    const val SPI_SET_PARAMS = 0x0B
    const val SPI_ATTACH = 0x0D
    const val READ_FLASH_SLOW = 0x0E
    const val CHANGE_BAUDRATE = 0x0F
    const val FLASH_DEFL_BEGIN = 0x10
    const val FLASH_DEFL_DATA = 0x11
    const val SPI_FLASH_MD5 = 0x13
    const val GET_SECURITY_INFO = 0x14

    /** The ROM loader takes compressed data in blocks of this size. */
    const val BLOCK = 0x400

    /** The most flash the ROM loader will read back in one command. */
    const val READ_BLOCK = 64

    /** A word in every chip's ROM that tells the oldest chips apart. */
    const val CHIP_MAGIC_REG = 0x40001000L

    // Bits of the SPI controller used to send one command to the flash chip and read its answer.
    const val SPI_USR_COMMAND = 1L shl 31
    const val SPI_USR_MISO = 1L shl 28
    const val SPI_CMD_USR = 1L shl 18
    const val FLASH_READ_ID = 0x9FL

    class Command(val op: Int, val data: ByteArray, val checksum: Long = 0)

    fun sync() = Command(SYNC, byteArrayOf(0x07, 0x07, 0x12, 0x20) + ByteArray(32) { 0x55 })

    fun readReg(address: Long) = Command(READ_REG, le32(address))

    /** Sets the bits of a register that [mask] selects. */
    fun writeReg(address: Long, value: Long, mask: Long = 0xFFFFFFFFL) = Command(WRITE_REG, le32(address, value, mask, 0))

    fun spiAttach() = Command(SPI_ATTACH, ByteArray(8))

    fun setFlashParams(flashSize: Long) =
        Command(SPI_SET_PARAMS, le32(0, flashSize, 64 * 1024, 4 * 1024, 256, 0xFFFF))

    fun readFlash(offset: Long, size: Int) = Command(READ_FLASH_SLOW, le32(offset, size.toLong()))

    fun changeBaud(baud: Int) = Command(CHANGE_BAUDRATE, le32(baud.toLong(), 0))

    fun securityInfo() = Command(GET_SECURITY_INFO, ByteArray(0))

    /**
     * Starts a compressed write; the ROM erases the whole target region before replying.
     * [words] is 4 for the original ESP32 and 5 (a trailing "encrypted" flag, always 0 here) for later chips.
     */
    fun deflBegin(uncompressedSize: Int, compressedSize: Int, offset: Long, words: Int = 5): Command {
        val blocks = (compressedSize + BLOCK - 1) / BLOCK
        val eraseSize = ((uncompressedSize + BLOCK - 1) / BLOCK).toLong() * BLOCK
        val four = le32(eraseSize, blocks.toLong(), BLOCK.toLong(), offset)
        return Command(FLASH_DEFL_BEGIN, if (words == 4) four else four + le32(0))
    }

    fun deflData(block: ByteArray, sequence: Int) =
        Command(FLASH_DEFL_DATA, le32(block.size.toLong(), sequence.toLong(), 0, 0) + block, checksum(block))

    fun md5(offset: Long, size: Int) = Command(SPI_FLASH_MD5, le32(offset, size.toLong(), 0, 0))

    fun checksum(data: ByteArray): Long {
        var c = 0xEF
        for (b in data) c = c xor (b.toInt() and 0xFF)
        return c.toLong()
    }

    /** The command as it goes on the wire: an 8-byte header, the data, SLIP-escaped between 0xC0 marks. */
    fun frame(command: Command): ByteArray {
        val packet = byteArrayOf(0, command.op.toByte()) +
            byteArrayOf(command.data.size.toByte(), (command.data.size shr 8).toByte()) +
            le32(command.checksum) + command.data
        val out = java.io.ByteArrayOutputStream(packet.size + 16)
        out.write(0xC0)
        for (b in packet) when (b.toInt() and 0xFF) {
            0xC0 -> { out.write(0xDB); out.write(0xDC) }
            0xDB -> { out.write(0xDB); out.write(0xDD) }
            else -> out.write(b.toInt())
        }
        out.write(0xC0)
        return out.toByteArray()
    }
}
