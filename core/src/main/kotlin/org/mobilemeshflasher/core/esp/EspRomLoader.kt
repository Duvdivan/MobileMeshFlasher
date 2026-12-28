package org.mobilemeshflasher.core.esp

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.LinkReader
import org.mobilemeshflasher.core.SerialLink
import org.mobilemeshflasher.core.toHex
import org.mobilemeshflasher.core.u32
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Writes firmware to an ESP32-family chip through its built-in ROM bootloader. Which chip it is, and how
 * big its flash is, are read from the hardware and not assumed.
 *
 * [nativeUsb] is true for boards wired straight to the chip's own USB-serial port (Heltec V4, most
 * ESP32-S3 and C3 boards) and false for boards with a USB-to-serial bridge chip (Heltec V3, classic
 * ESP32 boards); the two are reset into the bootloader differently. A board whose firmware runs the USB
 * port has to be asked to restart first (see [org.mobilemeshflasher.core.UsbTouch]).
 */
class EspRomLoader(
    private val link: SerialLink,
    private val nativeUsb: Boolean,
    private val log: (String) -> Unit,
    private val clock: Clock = Clock.System,
) {
    private val reader = LinkReader(link, clock)

    /** Set by [detectChip]. */
    lateinit var chip: EspChip
        private set

    private class Reply(val value: Long, val data: ByteArray)
    private class Timeout : Exception()

    /** The board answered a command with an error. */
    private class Refused(val code: Int, message: String) : FlashException(message)

    // ---- framing ---------------------------------------------------------------------------------

    private fun readFrame(timeoutMs: Long): ByteArray {
        val deadline = clock.now() + timeoutMs
        while (true) {
            var b = reader.readByte(deadline)
            while (b != 0xC0) {
                if (b < 0) throw Timeout()
                b = reader.readByte(deadline)
            }
            val out = ByteArrayOutputStream()
            var escaped = false
            while (true) {
                b = reader.readByte(deadline)
                if (b < 0) throw Timeout()
                if (escaped) {
                    out.write(if (b == 0xDC) 0xC0 else if (b == 0xDD) 0xDB else b)
                    escaped = false
                } else if (b == 0xDB) {
                    escaped = true
                } else if (b == 0xC0) {
                    break
                } else {
                    out.write(b)
                }
            }
            if (out.size() > 0) return out.toByteArray()   // an empty frame is two marks back to back
        }
    }

    private fun command(c: EspProtocol.Command, timeoutMs: Long = 3000, what: String = ""): Reply {
        link.write(EspProtocol.frame(c))
        try {
            repeat(100) {
                val f = readFrame(timeoutMs)
                if (f.size >= 8 && f[0].toInt() == 1 && (f[1].toInt() and 0xFF) == c.op) {
                    val data = f.copyOfRange(8, f.size)
                    // The ROM ends every reply with four status bytes: failed flag, error code, 0, 0.
                    if (data.size >= 4 && data[data.size - 4].toInt() != 0) {
                        val code = data[data.size - 3].toInt() and 0xFF
                        throw Refused(code, "The board refused to ${what.ifEmpty { "run command 0x%02X".format(c.op) }} (error 0x%02X).".format(code))
                    }
                    return Reply(f.u32(4), data)
                }
            }
        } catch (t: Timeout) {
            throw FlashException("The board stopped answering while trying to ${what.ifEmpty { "run command 0x%02X".format(c.op) }}.")
        }
        throw FlashException("No valid answer from the board to command 0x%02X.".format(c.op))
    }

    // ---- getting into the bootloader -------------------------------------------------------------

    /** Reset sequence for a USB-to-serial bridge: RTS pulls reset, DTR holds the boot pin. */
    private fun classicReset() {
        link.setDtr(false); link.setRts(true)
        clock.sleep(100)
        link.setDtr(true); link.setRts(false)
        clock.sleep(50)
        link.setDtr(false)
    }

    /** Reset sequence for the chip's own USB port (same steps esptool uses). */
    private fun nativeUsbReset() {
        link.setRts(false); link.setDtr(false)
        clock.sleep(100)
        link.setDtr(true); link.setRts(false)
        clock.sleep(100)
        link.setRts(true); link.setDtr(false); link.setRts(true)
        clock.sleep(100)
        link.setDtr(false); link.setRts(false)
    }

    private fun trySync(tries: Int = 5): Boolean {
        repeat(tries) {
            try {
                link.write(EspProtocol.frame(EspProtocol.sync()))
                val f = readFrame(150)
                if (f.size >= 8 && f[0].toInt() == 1 && (f[1].toInt() and 0xFF) == EspProtocol.SYNC) {
                    // The ROM answers a sync eight times; swallow the rest.
                    repeat(8) { try { readFrame(50) } catch (_: Timeout) {} }
                    return true
                }
            } catch (_: Timeout) {
            }
        }
        return false
    }

    /** True if a bootloader answers as things are, with no reset. Harmless to firmware, which ignores the request. */
    fun isWaiting(): Boolean {
        reader.clear()
        return trySync(tries = 2).also { if (it) log("Bootloader is answering.") }
    }

    fun connect(attempts: Int = 6) {
        for (i in 0 until attempts) {
            val native = if (i % 2 == 0) nativeUsb else !nativeUsb
            log("Connecting (attempt ${i + 1}/$attempts)…")
            try {
                if (native) nativeUsbReset() else classicReset()
            } catch (e: Exception) {
                log("Reset signal failed: ${e.message}")
            }
            clock.sleep(50)
            reader.clear()
            if (trySync()) {
                log("Bootloader is answering.")
                return
            }
        }
        throw FlashException("Could not reach the board's bootloader. Put it there by hand: hold BOOT (or PRG), tap RESET, let go of BOOT, then try again.")
    }

    // ---- setup -----------------------------------------------------------------------------------

    fun readReg(address: Long): Long = command(EspProtocol.readReg(address), what = "read a register").value

    private fun writeReg(address: Long, value: Long, mask: Long = 0xFFFFFFFFL) {
        command(EspProtocol.writeReg(address, value, mask), what = "set a register")
    }

    /**
     * Works out which chip is on the other end. Newer chips report an id directly; the original ESP32
     * and the S2 are told apart by a word in their ROM.
     */
    fun detectChip(): EspChip {
        val info = try {
            command(EspProtocol.securityInfo(), timeoutMs = 1500, what = "report its chip id").data
        } catch (e: FlashException) {
            null                                    // the oldest ROMs do not have this command
        }
        if (info != null && info.size >= 8 && info.u32(0) and SECURE_DOWNLOAD != 0L) {
            throw FlashException("This chip is locked in secure download mode, which only allows signed firmware through its maker's tools. Nothing was written.")
        }
        val reported = if (info != null && info.size >= 20 + 4) EspChip.byImageChipId(info.u32(12).toInt()) else null
        val found = reported ?: run {
            val magic = readReg(EspProtocol.CHIP_MAGIC_REG)
            EspChip.byMagic(magic) ?: throw FlashException("The chip on USB is an Espressif chip this app does not know (identification 0x%08X). Nothing was written.".format(magic))
        }
        chip = found
        return found
    }

    /**
     * Over the chip's own USB port nothing feeds the watchdog timers while the bootloader works, so a long
     * erase can end in a surprise reset. esptool turns them off first; these are the same register writes.
     */
    private fun disableWatchdogs(w: EspWatchdogs) {
        writeReg(w.wdtProtect, EspWatchdogs.WDT_KEY)
        writeReg(w.wdtConfig0, 0)
        writeReg(w.wdtProtect, 0)
        writeReg(w.swdProtect, w.swdKey)
        val conf = readReg(w.swdConfig)
        writeReg(w.swdConfig, conf or w.swdAutoFeed)
        writeReg(w.swdProtect, 0)
    }

    /** Asks the flash chip for its JEDEC id by driving the SPI controller directly, as esptool does. */
    fun readFlashId(): Long {
        val usr = chip.spiBase + chip.spiUsr
        val usr2 = chip.spiBase + chip.spiUsr2
        val oldUsr = readReg(usr)
        val oldUsr2 = readReg(usr2)
        writeReg(chip.spiBase + chip.spiMisoDlen, 24 - 1)                           // read back 24 bits
        writeReg(usr, EspProtocol.SPI_USR_COMMAND or EspProtocol.SPI_USR_MISO)
        writeReg(usr2, (7L shl 28) or EspProtocol.FLASH_READ_ID)                    // an 8-bit command
        writeReg(chip.spiBase + chip.spiW0, 0)
        writeReg(chip.spiBase, EspProtocol.SPI_CMD_USR)                             // go
        var done = false
        repeat(10) { if (!done && readReg(chip.spiBase) and EspProtocol.SPI_CMD_USR == 0L) done = true }
        if (!done) throw FlashException("The flash chip did not answer when asked for its size.")
        val id = readReg(chip.spiBase + chip.spiW0)
        writeReg(usr, oldUsr)
        writeReg(usr2, oldUsr2)
        return id
    }

    /** What a board is, as far as the board itself can say. [flashBytes] is null if the flash chip's answer is not understood. */
    class Identity(val chip: EspChip, val flashId: Long, val flashBytes: Long?)

    /**
     * Reads the chip and the size of its flash from a board that is connected, then restarts it into its
     * firmware. Nothing is written to flash: this is for finding out what a board is, not for changing it.
     */
    fun identify(): Identity = try {
        val found = detectChip()
        command(EspProtocol.spiAttach(), what = "attach the flash chip")
        val id = readFlashId()
        Identity(found, id, EspChip.flashSizeFromId(id))
    } finally {
        reset()                                   // whatever came of it, nothing was written, so its firmware can run on
    }

    /**
     * Gets the chip ready to be written and returns the size of its flash in bytes.
     * [flashSizeOverride] is used only if the flash chip's own answer cannot be understood.
     */
    fun prepare(baud: Int, flashSizeOverride: Long? = null): Long {
        if (nativeUsb) chip.watchdogs?.let { disableWatchdogs(it) }
        command(EspProtocol.spiAttach(), what = "attach the flash chip")
        val id = readFlashId()
        val detected = EspChip.flashSizeFromId(id)
        val size = detected ?: flashSizeOverride
            ?: throw FlashException("Could not tell how big this board's flash is (its chip answered 0x%06X). Choose the flash size by hand and try again. Nothing was written.".format(id))
        log(if (detected != null) "Flash: ${size / (1024 * 1024)} MB (id %06X)".format(id) else "Flash size not recognised (id %06X); using your choice of ${size / (1024 * 1024)} MB.".format(id))
        command(EspProtocol.setFlashParams(size), what = "set the flash size")
        if (!nativeUsb && baud != 115200) {
            command(EspProtocol.changeBaud(baud), what = "change speed")
            link.setBaudRate(baud)
            clock.sleep(50)
            reader.clear()
            log("Speed changed to $baud baud.")
        }
        return size
    }

    // ---- writing ---------------------------------------------------------------------------------

    private fun writeCompressed(compressed: ByteArray, uncompressedSize: Int, offset: Long, progress: (Int) -> Unit) {
        // The ROM erases the whole region before answering, so allow 30 s per megabyte (esptool's figure).
        val eraseTimeout = maxOf(10_000L, 30_000L * uncompressedSize / (1024 * 1024) + 5000)
        command(EspProtocol.deflBegin(uncompressedSize, compressed.size, offset, chip.deflBeginWords), eraseTimeout, "erase the flash")
        val blocks = (compressed.size + EspProtocol.BLOCK - 1) / EspProtocol.BLOCK
        val inflater = Inflater()
        val scratch = ByteArray(65536)
        for (i in 0 until blocks) {
            val from = i * EspProtocol.BLOCK
            val block = compressed.copyOfRange(from, minOf(from + EspProtocol.BLOCK, compressed.size))
            // The board answers once it has written what the block unpacks to: a few kilobytes, or for blank
            // data a megabyte. Allowing for exactly that tells a slow block from one that got lost.
            var unpacked = 0L
            inflater.setInput(block)
            while (!inflater.needsInput() && !inflater.finished()) unpacked += inflater.inflate(scratch)
            sendBlock(block, i, blocks, maxOf(8_000L, 60_000L * unpacked / (1024 * 1024)))
            progress((i + 1) * 100 / blocks)
        }
        inflater.end()
    }

    /** Sends one block, and sends it again if the board says it arrived damaged, as esptool does. */
    private fun sendBlock(block: ByteArray, number: Int, blocks: Int, timeoutMs: Long) {
        for (attempt in 1..BLOCK_ATTEMPTS) try {
            command(EspProtocol.deflData(block, number), timeoutMs, "write block ${number + 1} of $blocks")
            return
        } catch (e: Refused) {
            if (e.code !in DAMAGED || attempt == BLOCK_ATTEMPTS) throw e
            log("Block ${number + 1} of $blocks arrived damaged. Sending it again.")
        }
    }

    /** Erases the entire chip, the only way the ROM offers: write blank data over all of it. */
    fun eraseAll(flashSize: Int, progress: (Int) -> Unit) {
        log("Erasing all ${flashSize / (1024 * 1024)} MB…")
        writeCompressed(deflateBlank(flashSize), flashSize, 0, progress)
        log("Erase finished.")
    }

    /** Writes [image] at [offset], then has the chip checksum what it holds and compares. */
    fun write(image: ByteArray, offset: Long, progress: (Int) -> Unit) {
        val padded = if (image.size % 4 == 0) image else image + ByteArray(4 - image.size % 4) { 0xFF.toByte() }
        val compressed = deflate(padded)
        log("Writing %,d bytes at 0x%X…".format(padded.size, offset))
        val started = clock.now()
        writeCompressed(compressed, padded.size, offset, progress)
        log("Written in %.1f s. Checking…".format((clock.now() - started) / 1000.0))

        val expected = MessageDigest.getInstance("MD5").digest(padded).toHex()
        val timeout = maxOf(5000L, 8000L * padded.size / (1024 * 1024) + 3000)
        val reply = command(EspProtocol.md5(offset, padded.size), timeout, "checksum the flash").data
        val body = reply.copyOfRange(0, reply.size - 4)
        val actual = when (body.size) {
            32 -> String(body, Charsets.US_ASCII).lowercase()   // the ROM answers in hex text
            16 -> body.toHex()
            else -> throw FlashException("Unexpected checksum reply from the board (${body.size} bytes).")
        }
        if (actual != expected) {
            throw FlashException("Verification FAILED: the board holds $actual but the file is $expected. Do not rely on this flash; try again.")
        }
        log("Verified: the board's flash matches the file.")
    }

    /** Reads [size] bytes of flash from [offset]. The ROM gives 64 bytes at a time, so this is for small regions. */
    fun readFlash(offset: Long, size: Int): ByteArray {
        val out = ByteArrayOutputStream(size)
        while (out.size() < size) {
            val n = minOf(EspProtocol.READ_BLOCK, size - out.size())
            val data = command(EspProtocol.readFlash(offset + out.size(), n), what = "read its flash").data
            if (data.size < n + 4) throw FlashException("The board sent back less of its flash than was asked for.")
            out.write(data, 0, n)                     // the reply is always 64 bytes and four of status
        }
        return out.toByteArray()
    }

    /** Blanks [size] bytes of flash from [offset]; both must be whole 4096-byte sectors. */
    fun blank(offset: Long, size: Int) = writeCompressed(deflateBlank(size), size, offset) {}

    /** Restarts the board into the firmware just written. */
    fun reset() {
        // A board asked for its bootloader by its own firmware stays there through a reset until this is
        // cleared. esptool clears it before every reset of these chips, whatever the port.
        if (::chip.isInitialized) chip.stayInBootloader?.let { register ->
            try { writeReg(register, 0, mask = 1) } catch (_: Exception) {}
        }
        try {
            link.setDtr(false); link.setRts(true)
            clock.sleep(if (nativeUsb) 200 else 100)
            link.setRts(false)
            clock.sleep(200)
        } catch (_: Exception) {
        }
    }

    companion object {
        /** Flag in the ROM's security report: only signed firmware may be written. */
        private const val SECURE_DOWNLOAD = 1L shl 2

        /** The ROM's errors for a message that did not arrive as it was sent: a bad length, a bad checksum. */
        private val DAMAGED = setOf(0x05, 0x07)
        private const val BLOCK_ATTEMPTS = 3

        fun deflate(data: ByteArray): ByteArray {
            val d = Deflater(9)
            d.setInput(data)
            d.finish()
            val out = ByteArrayOutputStream(data.size / 2 + 64)
            val buf = ByteArray(65536)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            return out.toByteArray()
        }

        /** Compressed form of [size] bytes of 0xFF, built without holding them all in memory. */
        fun deflateBlank(size: Int): ByteArray {
            val d = Deflater(9)
            val chunk = ByteArray(65536) { 0xFF.toByte() }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(65536)
            var done = 0
            while (done < size) {
                val n = minOf(chunk.size, size - done)
                d.setInput(chunk, 0, n)
                done += n
                while (!d.needsInput()) out.write(buf, 0, d.deflate(buf))
            }
            d.finish()
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            return out.toByteArray()
        }
    }
}
