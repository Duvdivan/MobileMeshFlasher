package org.mobilemeshflasher.app.flash

import kotlinx.coroutines.delay
import org.mobilemeshflasher.app.usb.UsbAccess
import org.mobilemeshflasher.app.usb.UsbSerialLink
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.EspPort
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.UsbBoard
import org.mobilemeshflasher.core.UsbTouch
import org.mobilemeshflasher.core.conduit.ConduitNode
import org.mobilemeshflasher.core.esp.EspRomLoader

/** An ESP32 board waiting in its ROM bootloader, with the link to it open. */
class EspSession(val board: UsbBoard, val link: UsbSerialLink, val loader: EspRomLoader) : AutoCloseable by link

/** Gets the ESP32 board on the cable into its ROM bootloader, however its USB port works. */
class EspConnector(private val usb: UsbAccess, private val log: (String) -> Unit) {

    suspend fun connect(): EspSession {
        val found = usb.find(ChipFamily.ESP32)
            ?: throw FlashException("No ESP32 board found on USB. Check the cable and adapter. If it is plugged in, put it in download mode: hold BOOT, tap RESET, let go of BOOT.")
        log("Board: $found")
        if (found.certainFamily == null) log("This USB id does not say what chip the board has. The chip is identified before anything is written.")
        val board = if (found.espPort == EspPort.FIRMWARE) askForBootloader(found) ?: return waiting(found) else found
        val before = usb.paths()
        return try {
            open(board)
        } catch (e: FlashException) {
            throw e
        } catch (e: Exception) {
            // Some boards leave USB when reset and come back as a new device. If one does, use it.
            val back = usb.await(4000) { it.path !in before && it.couldBe(ChipFamily.ESP32) } ?: throw e
            log("The board came back on USB as a new device: $back")
            delay(400)
            open(back)
        }
    }

    private suspend fun open(board: UsbBoard): EspSession {
        val link = usb.open(board)
        try {
            link.setBaudRate(115200)
            val loader = EspRomLoader(link, nativeUsb = board.espPort == EspPort.CHIP, log = log)
            loader.connect()
            return EspSession(board, link, loader)
        } catch (e: Throwable) {
            link.close()
            throw e
        }
    }

    /** A board whose bootloader is answering as it is, with no reset. */
    private suspend fun waiting(board: UsbBoard): EspSession {
        val link = usb.open(board)
        link.setBaudRate(115200)
        return EspSession(board, link, EspRomLoader(link, nativeUsb = false, log = log))
    }

    /**
     * For a board whose firmware runs the USB port: the reset lines a flasher normally pulls do not exist,
     * so the firmware is asked to restart into the bootloader, which appears as a new USB device. Returns
     * that device, or the same one if nothing happened, or null if a bootloader was answering there already.
     */
    private suspend fun askForBootloader(board: UsbBoard): UsbBoard? {
        val before = usb.paths()
        usb.open(board).use { link ->
            link.setBaudRate(115200)
            if (EspRomLoader(link, nativeUsb = false, log = log).isWaiting()) return null
            // MeshOMatic found that this request leaves a Conduit's USB port stuck until its RESET is pressed
            if (ConduitNode(link).await(0) != null) throw FlashException("This board is running as a Conduit, which cannot be restarted into its bootloader over USB. Do it by hand: hold BOOT (PRG on a Heltec), tap RESET (RST), let go of BOOT. Then try again. Nothing was written.")
            log("This board's firmware runs its USB port, so it is asked to restart into the bootloader.")
            UsbTouch.send(link)
        }
        val back = usb.await(8000) { it.path !in before }
        if (back == null) {
            log("The board did not restart. Trying the usual reset.")
            return board
        }
        if (!back.couldBe(ChipFamily.ESP32) || back.certainFamily == ChipFamily.NRF52840) {
            throw FlashException("The board that came back on USB is not an ESP32 board ($back). Nothing was written. Press RESET once to return it to its firmware.")
        }
        log("Board is in its bootloader: $back")
        delay(400)       // let the new device settle
        return back
    }
}
