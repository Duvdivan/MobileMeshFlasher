package org.mobilemeshflasher.app.usb

import android.os.SystemClock
import com.hoho.android.usbserial.driver.CommonUsbSerialPort
import com.hoho.android.usbserial.driver.SerialTimeoutException
import com.hoho.android.usbserial.driver.UsbSerialPort
import org.mobilemeshflasher.core.SerialLink
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A board's USB serial port, in the shape the flashing engines expect. Must be opened already. */
class UsbSerialLink(private val port: UsbSerialPort) : SerialLink, Closeable {
    init {
        // The library hands Android one 64-byte USB packet at a time, so that a timed-out write can say
        // exactly how far it got. Nothing here uses that figure, and a flashing block is a kilobyte: letting
        // Android split a whole block into packets itself saves sixteen round trips a block.
        (port as? CommonUsbSerialPort)?.setWriteBufferSize(WRITE_CHUNK)
    }

    private val reading = ReentrantLock()
    @Volatile private var quietUntil = 0L
    /** What the board said while nothing was to be said to it, for whoever reads next. */
    private val kept = ByteArrayOutputStream()

    /** Holds back what is to be sent until [moment] on the phone's running clock. What the board says meanwhile is not lost. */
    fun quietUntil(moment: Long) { quietUntil = moment }

    private fun waitOutTheQuiet() {
        val buffer = ByteArray(4096)
        while (SystemClock.elapsedRealtime() < quietUntil) {
            if (!reading.tryLock()) { Thread.sleep(50); continue }                          // somebody else is listening
            try { val n = port.read(buffer, 200); if (n > 0) kept.write(buffer, 0, n) } finally { reading.unlock() }
        }
    }

    override fun write(data: ByteArray) {
        if (quietUntil != 0L) { waitOutTheQuiet(); quietUntil = 0 }
        port.write(data, 5000)
    }

    // The library reports lost data and crashes on some phones with read timeouts under 200 ms.
    override fun read(buffer: ByteArray, timeoutMs: Int): Int = reading.withLock {
        if (kept.size() > 0) {
            val all = kept.toByteArray(); val n = minOf(all.size, buffer.size)
            all.copyInto(buffer, 0, 0, n); kept.reset(); kept.write(all, n, all.size - n)
            return n
        }
        port.read(buffer, maxOf(timeoutMs, 200))
    }

    override fun setBaudRate(baud: Int) =
        port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)

    override fun setDtr(on: Boolean) { port.dtr = on }
    override fun setRts(on: Boolean) { port.rts = on }

    override fun discardInput(): Unit = reading.withLock {
        kept.reset()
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

/** How the USB library words it when the board is not there any more. */
private val LEFT = listOf("get_status", "Connection closed", "Error writing")

/** What became of a connection, in words. The USB library's own are for the log: "USB get_status request failed". */
fun Throwable.asLost(): String = when {
    this is SerialTimeoutException -> "the board took in nothing that was sent"
    message == null || LEFT.any { it in message!! } -> "the board left USB, or restarted"
    else -> message!!
}

/** As [asLost], with the library's own words for whoever reads the log. */
fun Throwable.forLog(): String = asLost().let { words -> if (message == null || message == words) words else "$words ($message)" }.replaceFirstChar { it.uppercase() }
