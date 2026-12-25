package org.mobilemeshflasher.app

import com.hoho.android.usbserial.driver.UsbSerialPort
import org.mobilemeshflasher.core.SerialLink
import org.mobilemeshflasher.core.meshcore.SimulatedNode
import java.io.Closeable

/** A serial connection the console and settings screens can hold open and close. */
interface TextLink : SerialLink, Closeable

/**
 * A pretend repeater instead of a USB board. Only reachable in debug builds (see ConfigActivity),
 * so the settings screen and console can be tried, and tested, with no hardware attached.
 */
class SimulatedTextLink : SimulatedNode(), TextLink {
    init { realTime = true }
    override fun close() {}
}

/** A board's USB serial port, in the shape the flashing engines expect. */
class UsbSerialLink(private val port: UsbSerialPort) : TextLink {
    override fun write(data: ByteArray) = port.write(data, 5000)

    // The USB serial library reports lost data and crashes on some phones with read timeouts under 200 ms.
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
}
