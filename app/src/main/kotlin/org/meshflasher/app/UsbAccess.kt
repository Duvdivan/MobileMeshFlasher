package org.meshflasher.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.meshflasher.core.Boards
import org.meshflasher.core.ChipFamily
import org.meshflasher.core.FlashException
import kotlin.coroutines.resume

/** Finds boards on the phone's USB port, asks the user for access, and opens their serial ports. */
class UsbAccess(private val context: Context) {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private val knownBoards = UsbSerialProber(ProbeTable().apply {
        addProduct(ESPRESSIF, USB_JTAG_PID, CdcAcmSerialDriver::class.java)      // ESP32-S3/C3/C6 built-in USB-serial
        addProduct(ESPRESSIF, 0x0002, CdcAcmSerialDriver::class.java)            // ESP32-S2/S3 ROM bootloader over USB-OTG
        for (pid in intArrayOf(0x0029, 0x002A, 0x8029, 0x802A)) {                 // the commonest nRF52 ids
            addProduct(ADAFRUIT, pid, CdcAcmSerialDriver::class.java)
        }
    })

    fun devices(): List<UsbDevice> = manager.deviceList.values.toList()

    fun find(family: ChipFamily): UsbDevice? = devices().firstOrNull { familyOf(it) == family }

    /** Which kind of board a USB device is, judged by who made its USB interface. */
    fun familyOf(device: UsbDevice): ChipFamily? = when (device.vendorId) {
        ESPRESSIF, SILABS, WCH, FTDI -> ChipFamily.ESP32
        ADAFRUIT, SEEED, NORDIC -> ChipFamily.NRF52840
        RASPBERRY_PI -> ChipFamily.RP2
        else -> null
    }

    /** True for an ESP32-family chip's own USB-serial port, which resets and behaves differently from a bridge chip. */
    fun isEspNativeUsb(device: UsbDevice): Boolean = device.vendorId == ESPRESSIF && device.productId == USB_JTAG_PID

    /**
     * True when an nRF52 board is known to be sitting in its bootloader: its USB id is one a catalogued
     * bootloader uses, or it also presents the bootloader's USB drive. False means "running firmware, or
     * a bootloader this app has no id for"; the flashing code copes with both.
     */
    fun isNrfBootloader(device: UsbDevice): Boolean {
        if (familyOf(device) != ChipFamily.NRF52840) return false
        val id = (device.vendorId.toLong() shl 16) or device.productId.toLong()
        if (id in Boards.bootloaderUsbIds) return true
        return (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }
    }

    fun describe(device: UsbDevice): String {
        val what = when {
            isEspNativeUsb(device) -> "ESP32-family board (built-in USB)"
            familyOf(device) == ChipFamily.ESP32 -> "ESP32-family board (USB-serial bridge)"
            isNrfBootloader(device) -> "nRF52 board, in bootloader"
            familyOf(device) == ChipFamily.NRF52840 -> "nRF52 board"
            familyOf(device) == ChipFamily.RP2 -> "Raspberry Pi Pico"
            else -> "Unknown device"
        }
        val name = device.productName?.takeIf { it.isNotBlank() }?.let { " “$it”" } ?: ""
        return "%s%s (%04X:%04X)".format(what, name, device.vendorId, device.productId)
    }

    private fun driverFor(device: UsbDevice): UsbSerialDriver {
        knownBoards.probeDevice(device)?.let { return it }
        UsbSerialProber.getDefaultProber().probeDevice(device)?.let { return it }
        val hasCdc = (0 until device.interfaceCount).any {
            device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA
        }
        if (hasCdc) return CdcAcmSerialDriver(device)
        throw FlashException("The board on USB has no serial port this app can use.")
    }

    /** Shows Android's "allow access to this USB device?" prompt if needed. */
    suspend fun requestPermission(device: UsbDevice): Boolean {
        if (manager.hasPermission(device)) return true
        return suspendCancellableCoroutine { cont ->
            val action = context.packageName + ".USB_PERMISSION"
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    try { context.unregisterReceiver(this) } catch (_: Exception) {}
                    if (cont.isActive) cont.resume(manager.hasPermission(device))
                }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), flags)
            manager.requestPermission(device, pending)
            cont.invokeOnCancellation { try { context.unregisterReceiver(receiver) } catch (_: Exception) {} }
        }
    }

    suspend fun open(device: UsbDevice): UsbSerialLink {
        if (!requestPermission(device)) throw FlashException("USB access was not allowed, so nothing was written.")
        val port = driverFor(device).ports.first()
        val connection = manager.openDevice(device)
            ?: throw FlashException("Could not open the USB device. Unplug it, plug it back in and try again.")
        try {
            port.open(connection)
        } catch (e: Exception) {
            connection.close()
            throw FlashException("Could not open the board's serial port: ${e.message}")
        }
        return UsbSerialLink(port)
    }

    /**
     * Opens the board's serial port for talking to running firmware (console and node settings).
     * Returns the link and a description of the board.
     */
    suspend fun openForText(): Pair<UsbSerialLink, String> {
        val known = devices().filter { familyOf(it) != null }
        val device = known.firstOrNull { !isNrfBootloader(it) }
            ?: throw FlashException(
                if (known.isNotEmpty()) "The board is in its bootloader, where there is no command line. Press RESET once so its firmware starts, then connect."
                else "No board found on USB. Check the cable and adapter."
            )
        val link = open(device)
        link.setBaudRate(115200)
        if (familyOf(device) == ChipFamily.NRF52840) {
            link.setDtr(true)          // nRF52 firmware only talks once the host raises DTR
        } else {
            link.setDtr(false)         // on ESP32 boards these two lines are wired to reset and boot-mode: leave them idle
            link.setRts(false)
        }
        return link to describe(device)
    }

    /** Waits for a device matching [wanted] to appear, e.g. a board coming back in its bootloader. */
    suspend fun awaitDevice(timeoutMs: Long, wanted: (UsbDevice) -> Boolean): UsbDevice? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            devices().firstOrNull(wanted)?.let { return it }
            delay(250)
        }
        return null
    }

    companion object {
        const val ESPRESSIF = 0x303A
        const val USB_JTAG_PID = 0x1001
        const val SILABS = 0x10C4      // CP210x bridges
        const val WCH = 0x1A86         // CH34x / CH910x bridges
        const val FTDI = 0x0403
        const val ADAFRUIT = 0x239A    // most nRF52 boards, including RAK, Heltec and LilyGo
        const val SEEED = 0x2886       // Seeed's nRF52 boards
        const val NORDIC = 0x1915
        const val RASPBERRY_PI = 0x2E8A
    }
}
