package org.mobilemeshflasher.app.usb

import com.hoho.android.usbserial.driver.CommonUsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialPort
import org.mobilemeshflasher.core.SerialLink
import java.io.Closeable

/** A board's USB serial port, in the shape the flashing engines expect. Must be opened already. */
class UsbSerialLink(private val port: UsbSerialPort) : SerialLink, Closeable {
    init {
        // The library hands Android one 64-byte USB packet at a time, so that a timed-out write can say
        // exactly how far it got. Nothing here uses that figure, and a flashing block is a kilobyte: letting
        // Android split a whole block into packets itself saves sixteen round trips a block.
        (port as? CommonUsbSerialPort)?.setWriteBufferSize(WRITE_CHUNK)
    }

    override fun write(data: ByteArray) = port.write(data, 5000)

    // The library reports lost data and crashes on some phones with read timeouts under 200 ms.
    override fun read(buffer: ByteArray, timeoutMs: Int): Int = port.read(buffer, maxOf(timeoutMs, 200))

    override fun setBaudRate(baud: Int) =
        port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)

    override fun setDtr(on: Boolean) { port.dtr = on }
    override fun setRts(on: Boolean) { port.rts = on }

    override fun discardInput() {
        try {
            port.purgeHwBuffers(true, true)
        } catch (_: Exception) {
            // not every USB serial chip supports purging; draining below covers it
        }
        val scratch = ByteArray(4096)
        repeat(5) { if (port.read(scratch, 200) <= 0) return }
    }

    override fun close() {
        try { port.close() } catch (_: Exception) {}
    }

    private companion object {
        const val WRITE_CHUNK = 4096
    }
}
