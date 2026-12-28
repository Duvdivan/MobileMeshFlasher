package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspChip
import org.mobilemeshflasher.core.esp.EspProtocol
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Inflater

/**
 * Stands in for an ESP32-family ROM bootloader: decodes each command frame, checks it the way the ROM
 * does for the given [chip], and keeps a model of the flash so a test can see what really ended up in it.
 */
class FakeEspRom(flashSize: Int, val chip: EspChip = EspChip.ESP32_S3, var jedecId: Long = 0x00184068) {
    val flash = ByteArray(flashSize) { 0x55 }       // deliberately not blank, so missing erases show
    /** Every register access, as esptool's own recordings are written: ["r", addr] or ["w", addr, value]. */
    val regOps = mutableListOf<List<Any>>()
    val regWrites: List<Pair<Long, Long>> get() = regOps.filter { it[0] == "w" }.map { it[1] as Long to it[2] as Long }
    val regs = mutableMapOf<Long, Long>()
    /** Writes to part of a register: [address, value, mask]. */
    val maskedWrites = mutableListOf<List<Long>>()
    val ops = mutableListOf<Int>()
    var answersToSync = true
    var failOp: Int? = null                          // answer this command with an error status
    var damagedBlocks = 0                            // this many blocks arrive garbled before one gets through
    var corruptAfterWrite = false                    // flip a flash byte after the data arrives
    var secureDownload = false
    var paramsSize = -1L

    private var inflater: Inflater? = null
    private var writeAt = 0
    private var eraseEnd = 0
    private var expectedBlocks = 0
    private var nextSeq = 0

    val link = FakeLink { bytes -> handle(bytes) }

    private fun unslip(frame: ByteArray): ByteArray {
        require(frame.first() == 0xC0.toByte() && frame.last() == 0xC0.toByte()) { "frame not delimited" }
        val out = ByteArrayOutputStream()
        var i = 1
        while (i < frame.size - 1) {
            val b = frame[i].toInt() and 0xFF
            if (b == 0xDB) {
                val n = frame[++i].toInt() and 0xFF
                out.write(if (n == 0xDC) 0xC0 else if (n == 0xDD) 0xDB else error("bad escape"))
            } else {
                require(b != 0xC0) { "unescaped 0xC0 inside frame" }
                out.write(b)
            }
            i++
        }
        return out.toByteArray()
    }

    private fun reply(op: Int, value: Long = 0, body: ByteArray = ByteArray(0), error: Int = 0): ByteArray {
        val data = body + byteArrayOf(if (error != 0) 1 else 0, error.toByte(), 0, 0)
        val packet = byteArrayOf(1, op.toByte(), data.size.toByte(), (data.size shr 8).toByte()) + le32(value) + data
        val out = ByteArrayOutputStream(); out.write(0xC0)
        for (b in packet) when (b.toInt() and 0xFF) {
            0xC0 -> { out.write(0xDB); out.write(0xDC) }
            0xDB -> { out.write(0xDB); out.write(0xDD) }
            else -> out.write(b.toInt())
        }
        out.write(0xC0)
        return out.toByteArray()
    }

    private fun handle(frame: ByteArray): ByteArray {
        val p = unslip(frame)
        require(p[0].toInt() == 0) { "not a request" }
        val op = p[1].toInt() and 0xFF
        val len = p.u16(2)
        val chk = p.u32(4)
        val data = p.copyOfRange(8, p.size)
        require(data.size == len) { "length field $len but ${data.size} bytes of data" }
        ops += op
        if (op == failOp) return reply(op, error = 0x05)
        return when (op) {
            EspProtocol.SYNC -> if (answersToSync) (1..8).fold(ByteArray(0)) { acc, _ -> acc + reply(op) } else ByteArray(0)
            EspProtocol.GET_SECURITY_INFO -> {
                require(len == 0)
                val flags = le32(if (secureDownload) 4 else 0)
                when (chip) {
                    EspChip.ESP32 -> reply(op, error = 0xFF)                               // its ROM has no such command
                    EspChip.ESP32_S2 -> reply(op, body = flags + ByteArray(8))             // answers, but without a chip id
                    else -> reply(op, body = flags + ByteArray(8) + le32(chip.imageChipId.toLong()) + le32(0))
                }
            }
            EspProtocol.READ_REG -> {
                require(len == 4)
                val addr = data.u32(0)
                regOps += listOf("r", addr)
                reply(op, value = when (addr) {
                    EspProtocol.CHIP_MAGIC_REG -> chip.magic ?: 0x12345678
                    else -> regs[addr] ?: 0
                })
            }
            EspProtocol.WRITE_REG -> {
                require(len == 16)
                val addr = data.u32(0); val value = data.u32(4); val mask = data.u32(8)
                require(data.u32(12) == 0L) { "delay" }
                if (mask != 0xFFFFFFFFL) maskedWrites += listOf(addr, value, mask) else regOps += listOf("w", addr, value)
                regs[addr] = ((regs[addr] ?: 0) and mask.inv() and 0xFFFFFFFFL) or (value and mask)
                // Starting a user command on the SPI controller: the "flash chip" answers into W0 and the bit self-clears.
                if (addr == chip.spiBase && value and EspProtocol.SPI_CMD_USR != 0L) {
                    val usr2 = regs[chip.spiBase + chip.spiUsr2] ?: 0
                    if (usr2 and 0xFF == EspProtocol.FLASH_READ_ID) regs[chip.spiBase + chip.spiW0] = jedecId
                    regs[addr] = 0
                }
                reply(op)
            }
            EspProtocol.SPI_ATTACH -> { require(len == 8); reply(op) }
            EspProtocol.SPI_SET_PARAMS -> { require(len == 24); paramsSize = data.u32(4); reply(op) }
            EspProtocol.READ_FLASH_SLOW -> {
                require(len == 8)
                val at = data.u32(0).toInt(); val n = data.u32(4).toInt()
                require(n in 1..64) { "the ROM reads at most 64 bytes" }
                reply(op, body = flash.copyOfRange(at, at + n).copyOf(64))
            }
            EspProtocol.CHANGE_BAUDRATE -> { require(len == 8); reply(op) }
            EspProtocol.FLASH_DEFL_BEGIN -> {
                require(len == chip.deflBeginWords * 4) { "${chip.label} expects ${chip.deflBeginWords} words, got $len bytes" }
                val eraseSize = data.u32(0).toInt(); expectedBlocks = data.u32(4).toInt()
                require(data.u32(8) == 0x400L) { "block size" }
                writeAt = data.u32(12).toInt()
                require(eraseSize % 0x400 == 0 && writeAt + eraseSize <= flash.size + 0x400) { "erase out of range" }
                eraseEnd = minOf(writeAt + eraseSize, flash.size)
                flash.fill(0xFF.toByte(), writeAt, eraseEnd)
                inflater = Inflater(); nextSeq = 0
                reply(op)
            }
            EspProtocol.FLASH_DEFL_DATA -> {
                val n = data.u32(0).toInt(); val seq = data.u32(4).toInt()
                require(data.size == 16 + n && n <= 0x400) { "block length" }
                if (damagedBlocks > 0) { damagedBlocks--; return reply(op, error = 0x07) }
                require(seq == nextSeq++ && seq < expectedBlocks) { "block out of order: $seq" }
                val block = data.copyOfRange(16, data.size)
                if (chk != EspProtocol.checksum(block)) return reply(op, error = 0x07)
                val inf = inflater ?: error("data before begin")
                inf.setInput(block)
                val buf = ByteArray(65536)
                while (true) {
                    val got = inf.inflate(buf)
                    if (got == 0) break
                    require(writeAt + got <= eraseEnd) { "write past the erased region" }
                    buf.copyInto(flash, writeAt, 0, got); writeAt += got
                }
                if (corruptAfterWrite && inf.finished()) flash[writeAt - 1] = (flash[writeAt - 1] + 1).toByte()
                reply(op)
            }
            EspProtocol.SPI_FLASH_MD5 -> {
                require(len == 16)
                val at = data.u32(0).toInt(); val size = data.u32(4).toInt()
                val md5 = MessageDigest.getInstance("MD5").digest(flash.copyOfRange(at, at + size)).toHex()
                reply(op, body = md5.toByteArray(Charsets.US_ASCII))
            }
            else -> reply(op, error = 0xFF)
        }
    }
}
