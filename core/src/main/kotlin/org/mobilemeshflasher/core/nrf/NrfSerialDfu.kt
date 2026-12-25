package org.mobilemeshflasher.core.nrf

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.LinkReader
import org.mobilemeshflasher.core.SerialLink
import org.mobilemeshflasher.core.le32
import java.io.ByteArrayOutputStream

/**
 * Sends application firmware, or a replacement bootloader, to an nRF52 bootloader over USB serial (Nordic's legacy "HCI" DFU, the
 * protocol `adafruit-nrfutil dfu serial` speaks). Packet layout, order and pauses follow that tool;
 * the tests compare the bytes sent with what it sends.
 *
 * The board must already be in its bootloader. See [touchIntoBootloader] for getting it there.
 */
/** Nothing answered the first packet: whatever is on the other end is not a bootloader waiting for an update. */
class NotABootloaderException(message: String) : FlashException(message)

class NrfSerialDfu(
    private val link: SerialLink,
    private val log: (String) -> Unit,
    private val clock: Clock = Clock.System,
) {
    private val reader = LinkReader(link, clock)
    private var sequence = 0
    private var anyAcknowledged = false

    /** One reliable packet: 4-byte header, payload, CRC-16, SLIP-escaped between 0xC0 marks. */
    internal fun packet(payload: ByteArray): ByteArray {
        sequence = (sequence + 1) % 8
        val len = payload.size
        val h0 = sequence or (((sequence + 1) % 8) shl 3) or (1 shl 6) or (1 shl 7)   // seq, next, integrity, reliable
        val h1 = PACKET_TYPE or ((len and 0x000F) shl 4)
        val h2 = (len and 0x0FF0) shr 4
        val h3 = (h0 + h1 + h2).inv() + 1 and 0xFF
        val body = byteArrayOf(h0.toByte(), h1.toByte(), h2.toByte(), h3.toByte()) + payload
        val crc = Crc16.compute(body)
        val out = ByteArrayOutputStream(body.size + 16)
        out.write(0xC0)
        for (b in body + byteArrayOf(crc.toByte(), (crc shr 8).toByte())) when (b.toInt() and 0xFF) {
            0xC0 -> { out.write(0xDB); out.write(0xDC) }
            0xDB -> { out.write(0xDB); out.write(0xDD) }
            else -> out.write(b.toInt())
        }
        out.write(0xC0)
        return out.toByteArray()
    }

    /** Waits for the bootloader's acknowledgement frame. Returns false if none arrives in time. */
    private fun awaitAck(): Boolean {
        val deadline = clock.now() + ACK_TIMEOUT_MS
        var marks = 0
        while (marks < 2) {
            val b = reader.readByte(deadline)
            if (b < 0) return false
            if (b == 0xC0) marks++
        }
        return true
    }

    private fun send(payload: ByteArray, what: String) {
        val bytes = packet(payload)
        repeat(3) { attempt ->
            link.write(bytes)
            if (awaitAck()) { anyAcknowledged = true; return }
            if (attempt < 2) log("No acknowledgement for $what; sending it again.")
        }
        if (!anyAcknowledged) {
            throw NotABootloaderException("The board did not answer as a bootloader, so nothing was written. Double-tap its RESET button to put it in its bootloader (the LED usually pulses slowly), then try again.")
        }
        throw FlashException("The board stopped acknowledging ($what). It is still in its bootloader: unplug, replug, double-tap RESET and try again.")
    }

    /** Runs the whole update. [progress] gets 0..100 while the firmware is sent. */
    fun update(image: DfuImage, progress: (Int) -> Unit) {
        val size = image.firmware.size
        reader.clear()

        log("Starting update (%,d bytes)…".format(size))
        // Sizes go in three slots: SoftDevice, bootloader, application. Exactly one is used.
        val sizes = if (image.target == DfuImage.Target.BOOTLOADER) le32(0, size.toLong(), 0) else le32(0, 0, size.toLong())
        send(le32(DFU_START_PACKET, image.target.mode) + sizes, "the start packet")
        // The bootloader now erases room for the firmware and answers nothing until it is done.
        val eraseMs = maxOf(500L, ((size / PAGE_SIZE) + 1) * PAGE_ERASE_MS_X10 / 10)
        log("Board is erasing (%.0f s)…".format(eraseMs / 1000.0))
        clock.sleep(eraseMs)

        send(le32(DFU_INIT_PACKET) + image.initPacket + byteArrayOf(0, 0), "the init packet")

        val total = (size + DATA_SIZE - 1) / DATA_SIZE
        for (i in 0 until total) {
            val chunk = image.firmware.copyOfRange(i * DATA_SIZE, minOf((i + 1) * DATA_SIZE, size))
            send(le32(DFU_DATA_PACKET) + chunk, "data packet ${i + 1} of $total")
            if (i % 8 == 0) clock.sleep(PAGE_WRITE_MS)      // give the board time to write a flash page
            progress((i + 1) * 100 / total)
        }
        clock.sleep(PAGE_WRITE_MS)
        send(le32(DFU_STOP_DATA_PACKET), "the stop packet")
        log(if (image.target == DfuImage.Target.BOOTLOADER) "Bootloader sent. The board checks it, swaps it in and restarts."
            else "Firmware sent. The board checks it and restarts by itself.")
    }

    companion object {
        private const val PACKET_TYPE = 14
        private const val DFU_INIT_PACKET = 1L
        private const val DFU_START_PACKET = 3L
        private const val DFU_DATA_PACKET = 4L
        private const val DFU_STOP_DATA_PACKET = 5L
        private const val DATA_SIZE = 512
        private const val PAGE_SIZE = 4096
        private const val PAGE_ERASE_MS_X10 = 897L         // 89.7 ms per flash page
        private const val PAGE_WRITE_MS = 103L             // 102.4 ms, rounded up
        private const val ACK_TIMEOUT_MS = 1000L

        /**
         * Asks running firmware to restart into its bootloader: open the port at 1200 baud, then drop DTR.
         * Firmware built on the Adafruit nRF52 core (MeshCore, Meshtastic) honours this. The board then
         * disconnects and comes back as a different USB device.
         */
        fun touchIntoBootloader(link: SerialLink, clock: Clock = Clock.System) {
            link.setBaudRate(1200)
            link.setDtr(true)
            clock.sleep(100)
            // The board restarts the instant DTR drops, often before it has acknowledged the request, so
            // an error here is the board leaving USB as asked, not a failure.
            try {
                link.setDtr(false)
            } catch (e: Exception) {
                return
            }
            clock.sleep(100)
        }
    }
}
