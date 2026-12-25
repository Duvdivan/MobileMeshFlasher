package org.mobilemeshflasher.app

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
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.FlashException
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

    private fun hasInterface(device: UsbDevice, usbClass: Int) =
        (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == usbClass }

    /**
     * True for a serial device whose USB id does not settle what chip it has. Seeed uses one vendor id,
     * and in Meshtastic's board files even one product id, for both ESP32-S3 and nRF52 boards; and a few
     * boards (unPhone) carry a vendor id this app has no entry for. A device showing a drive is a
     * bootloader, which is never in doubt.
     */
    fun isAmbiguous(device: UsbDevice): Boolean {
        if (hasInterface(device, UsbConstants.USB_CLASS_MASS_STORAGE)) return false
        return device.vendorId == SEEED || (familyOf(device) == null && hasInterface(device, UsbConstants.USB_CLASS_CDC_DATA))
    }

    /**
     * The chip family of [device] when its USB identity leaves no doubt, else null. Seeed's vendor id is
     * shared by ESP32 and nRF52 boards, so for those the product name must be one an nRF52 board is known
     * to announce, or the board must be showing a bootloader drive.
     */
    fun certainFamily(device: UsbDevice): ChipFamily? = when {
        !isAmbiguous(device) -> familyOf(device)
        device.vendorId == SEEED && (Boards.detectNrf52(device.productName) != null || nrfState(device) != BootState.UNKNOWN) -> ChipFamily.NRF52840
        else -> null
    }

    /** True when [device] can be the board the user chose: its id says so, or its id says nothing either way. */
    fun couldBe(device: UsbDevice, family: ChipFamily): Boolean =
        familyOf(device) == family || (family == ChipFamily.ESP32 && isAmbiguous(device))

    /** Every plugged-in device that is, or could be, a board. */
    fun boards(): List<UsbDevice> = devices().filter { familyOf(it) != null || isAmbiguous(it) }

    /**
     * The device to flash as an ESP32 board: one whose id says ESP32, else the only plugged-in device
     * whose id leaves the question open. The chip itself is asked what it is before anything is written.
     */
    fun findEsp(): UsbDevice? = find(ChipFamily.ESP32) ?: devices().filter { isAmbiguous(it) }.singleOrNull()

    /** True for an ESP32-family chip's own USB-serial port, which resets and behaves differently from a bridge chip. */
    fun isEspNativeUsb(device: UsbDevice): Boolean = device.vendorId == ESPRESSIF && device.productId == USB_JTAG_PID

    /**
     * True when an nRF52 board is known to be sitting in its bootloader. False means "running firmware, or
     * cannot tell"; the flashing code copes with both.
     */
    fun isNrfBootloader(device: UsbDevice): Boolean = nrfState(device) == BootState.BOOTLOADER

    /** Bootloader, running firmware, or cannot tell: see [Boards.bootState] for how each is recognised. */
    fun nrfState(device: UsbDevice): BootState {
        if (familyOf(device) != ChipFamily.NRF52840) return BootState.UNKNOWN
        val id = (device.vendorId.toLong() shl 16) or device.productId.toLong()
        return Boards.bootState(id, device.productName, hasInterface(device, UsbConstants.USB_CLASS_MASS_STORAGE))
    }

    fun describe(device: UsbDevice): String {
        val what = when {
            isEspNativeUsb(device) -> "ESP32-family board (built-in USB)"
            familyOf(device) == ChipFamily.ESP32 -> "ESP32-family board (USB-serial bridge)"
            isNrfBootloader(device) -> "nRF52 board, in bootloader"
            nrfState(device) == BootState.FIRMWARE -> "nRF52 board, running firmware"
            familyOf(device) == ChipFamily.NRF52840 -> "nRF52 board"
            familyOf(device) == ChipFamily.RP2 -> "Raspberry Pi Pico"
            isAmbiguous(device) -> "USB serial device"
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
        val known = boards()
        val device = known.firstOrNull { !isNrfBootloader(it) }
            ?: throw FlashException(
                if (known.isNotEmpty()) "The board is in its bootloader, where there is no command line. Press RESET once so its firmware starts, then connect."
                else "No board found on USB. Check the cable and adapter."
            )
        val link = open(device)
        link.setBaudRate(115200)
        if (familyOf(device) != ChipFamily.ESP32) {
            link.setDtr(true)          // firmware on a chip's own USB port only talks once the host raises DTR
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
