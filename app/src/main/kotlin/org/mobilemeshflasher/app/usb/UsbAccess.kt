package org.mobilemeshflasher.app.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.EspPort
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.UsbBoard
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** The person said no to Android's question about using the board, or left it unanswered. */
class NoAccessException(message: String) : FlashException(message)

/** Finds boards on the phone's USB port, gets the user's permission to use them, and opens their serial ports. */
class UsbAccess(private val context: Context, private val foreground: Foreground) {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    val memory = BoardMemory(context)

    private val _awaitingAnswer = MutableStateFlow(false)
    /** True while Android has yet to be told whether the app may use a board. */
    val awaitingAnswer: StateFlow<Boolean> = _awaitingAnswer

    private fun describe(device: UsbDevice) = UsbBoard(
        device.deviceName, device.vendorId, device.productId, device.productName,
        (0 until device.interfaceCount).map { device.getInterface(it).interfaceClass },
    )

    /** When each device now on USB was first noticed, by its path. */
    private val noticed = ConcurrentHashMap<String, Long>()

    /** When a board, by its path, was last restarted from here. */
    private val restarts = ConcurrentHashMap<String, Long>()

    /** To be told whenever the board at [path] has been made to restart; see [openForText]. */
    fun restarted(path: String) { restarts[path] = SystemClock.elapsedRealtime() }

    /** Until when the board at [path] may still be starting. */
    fun startingUntil(path: String): Long = (listOfNotNull(restarts[path], noticed[path]).maxOrNull() ?: 0L) + START_MS

    /** Every plugged-in device that is, or could be, a board. */
    fun boards(): List<UsbBoard> {
        val devices = manager.deviceList
        noticed.keys.retainAll(devices.keys); restarts.keys.retainAll(devices.keys)
        for (path in devices.keys) noticed.putIfAbsent(path, SystemClock.elapsedRealtime())
        return devices.values.map(::describe).filter { it.isBoard }.sortedBy { it.path }
    }

    /** Where everything on USB is plugged in now, so that a board that restarts can be told from one that was there all along. */
    fun paths(): Set<String> = manager.deviceList.keys.toSet()

    /** Whether [board] can be used without Android asking first. */
    fun mayUse(board: UsbBoard): Boolean = manager.deviceList[board.path]?.let(manager::hasPermission) == true

    /** The serial number [board] gives on USB; null if it has none, or Android has yet to give access to it. */
    fun serialOf(board: UsbBoard): String? = try { manager.deviceList[board.path]?.serialNumber?.trim()?.ifEmpty { null } } catch (_: SecurityException) { null }

    fun isPresent(board: UsbBoard): Boolean = manager.deviceList.containsKey(board.path)

    /** The one board on the cable that could be of [family], or null if there is none. */
    fun find(family: ChipFamily): UsbBoard? {
        val found = UsbBoard.candidates(boards(), family)
        if (found.size > 1) throw FlashException("${found.size} boards are plugged in that this could go to. Unplug all but the one to flash.")
        return found.firstOrNull()
    }

    /** Waits for a board matching [wanted] to appear, such as one coming back in its bootloader. */
    suspend fun await(timeoutMs: Long, wanted: (UsbBoard) -> Boolean): UsbBoard? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            boards().firstOrNull(wanted)?.let { return it }
            delay(150)
        }
        return null
    }

    // ---- permission -----------------------------------------------------------------------------------

    /**
     * Gets access to [device]. Android asks for each new connection, and a board that restarts makes a new
     * one, so a single flash can need this three times over.
     *
     * When a board this app knows appears, Android puts up its own question ("Open Mobile Mesh Flasher to
     * handle …?"), and a yes there gives access too. Asking as well would stack a second question on the
     * first. So this waits for Android's to come and go, which shows as the app's screen being covered, and
     * only asks if access is still missing. A board that has been there a while has had its question. Ticking
     * "Always open" in either makes Android stop asking for that board.
     */
    private suspend fun obtain(device: UsbDevice): Boolean {
        if (manager.hasPermission(device)) return true
        _awaitingAnswer.value = true
        try { return ask(device) } finally { _awaitingAnswer.value = false }
    }

    private suspend fun ask(device: UsbDevice): Boolean {
        systemQuestion(device)?.let { return it }
        return withTimeoutOrNull(ANSWER_MS) { request(device) }
            ?: throw NoAccessException("Android's question about using the board was not answered, so nothing was done.")
    }

    /** Waits for Android's own question about [device] to come and go. True if access was given, false if the board left, null if it has still to be asked for. */
    private suspend fun systemQuestion(device: UsbDevice): Boolean? {
        val began = SystemClock.elapsedRealtime()
        val appeared = noticed[device.deviceName] ?: began
        while (true) {
            if (manager.hasPermission(device)) return true
            if (!manager.deviceList.containsKey(device.deviceName)) return false
            val inFront = foreground.since
            val now = SystemClock.elapsedRealtime()
            if (inFront != null) {
                val answered = foreground.coveredAt > appeared && now - inFront > SETTLE_MS
                if (answered || now - appeared > SYSTEM_QUESTION_MS) return null
            }
            if (now - began > ANSWER_MS) throw NoAccessException("Android's question about using the board was not answered, so nothing was done.")
            delay(100)
        }
    }

    /** Waits until it is clear whether Android gives access to [board] of its own accord, without asking for it. */
    suspend fun settle(board: UsbBoard): Boolean = try { manager.deviceList[board.path]?.let { systemQuestion(it) } == true } catch (_: FlashException) { false }

    /** Shows Android's "allow access to this USB device?" and waits for the answer. */
    private suspend fun request(device: UsbDevice): Boolean = suspendCancellableCoroutine { cont ->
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

    // ---- opening --------------------------------------------------------------------------------------

    private fun driverFor(device: UsbDevice): UsbSerialDriver {
        UsbSerialProber.getDefaultProber().probeDevice(device)?.let { return it }
        val hasSerial = (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }
        if (hasSerial) return CdcAcmSerialDriver(device)
        throw FlashException("The board on USB has no serial port this app can use.")
    }

    suspend fun open(board: UsbBoard): UsbSerialLink {
        val device = manager.deviceList[board.path] ?: throw FlashException("The board left USB. Check the cable, then try again.")
        if (!obtain(device)) {
            throw if (isPresent(board)) NoAccessException("Android was not allowed to use the board, so nothing was done.") else FlashException("The board left USB. Check the cable, then try again.")
        }
        // the one name of a board that no firmware can have changed
        if (board.nrfState == BootState.BOOTLOADER && board.productName != null) serialOf(board)?.let { memory.sawBootloader(it, board.productName!!) }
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
     * Opens the board's serial port for talking to running firmware (console, node settings, and asking the
     * firmware what it is). Returns the link and the board it goes to.
     *
     * On the chip's own port nothing is sent until a board that has just been plugged in or restarted has had time to start.
     * ZephCore up to 1.19.1 goes deaf there for good if it is sent anything before (its pull request 136 has the reason), as it did
     * on a real board that was asked about its settings two seconds after it was flashed.
     */
    suspend fun openForText(): Pair<UsbSerialLink, UsbBoard> {
        val known = boards()
        val board = known.firstOrNull { it.nrfState != BootState.BOOTLOADER && it.certainFamily != null && !it.showsDrive }
            ?: known.firstOrNull { it.nrfState != BootState.BOOTLOADER && !it.showsDrive }
            ?: throw FlashException(
                if (known.isNotEmpty()) "The board is in its bootloader, where no firmware is running to talk to. Press RESET once so its firmware starts, then connect."
                else "No board found on USB. Check the cable and adapter."
            )
        val link = open(board)
        try {
            link.setBaudRate(115200)
            if (board.certainFamily == ChipFamily.ESP32 && board.espPort != EspPort.FIRMWARE) {
                link.setDtr(false)         // here these two lines are wired to reset and boot mode: leave them idle
                link.setRts(false)
                if (board.espPort == EspPort.CHIP) link.quietUntil(startingUntil(board.path))
            } else {
                link.setDtr(true)          // firmware that runs its own USB port only talks once the phone raises DTR
            }
        } catch (e: Exception) {
            link.close()
            throw e
        }
        return link to board
    }

    private companion object {
        /** How long after a board appears Android's own question may take to come up. A busy phone needs a while. */
        const val SYSTEM_QUESTION_MS = 3500L
        /** How long after an answer the access it gave may take to arrive. */
        const val SETTLE_MS = 400L
        /** How long a board is taken to need from its reset until it listens. */
        const val START_MS = 8000L
        /** How long the person gets to answer. */
        const val ANSWER_MS = 120_000L
    }
}
