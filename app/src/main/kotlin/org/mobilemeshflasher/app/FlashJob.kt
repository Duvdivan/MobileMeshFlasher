package org.mobilemeshflasher.app

import kotlinx.coroutines.delay
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.Firmware
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.esp.EspPlan
import org.mobilemeshflasher.core.esp.EspRomLoader
import org.mobilemeshflasher.core.nrf.DfuImage
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.nrf.BootloaderUf2
import org.mobilemeshflasher.core.nrf.NotABootloaderException
import org.mobilemeshflasher.core.nrf.NrfEraser
import org.mobilemeshflasher.core.nrf.NrfSerialDfu
import android.hardware.usb.UsbDevice

/**
 * The choices for one run. [offset], [baud] and [flashSize] apply to ESP32 boards only: [offset] null means
 * "decide from the file", [flashSize] null means "ask the chip". [eraseFirst] wipes the chip before
 * writing, on ESP32 and nRF52 alike. [boardChosenByHand] is false when the app worked the board out itself.
 */
class EspOptions(val offset: Long?, val eraseFirst: Boolean, val baud: Int, val flashSize: Long? = null, val boardChosenByHand: Boolean = false)

/** One flashing run from start to finish, for either chip family. */
class FlashJob(
    private val usb: UsbAccess,
    private val log: (String) -> Unit,
    private val status: (String, Int?) -> Unit,
) {
    suspend fun run(board: Board, firmware: Firmware, options: EspOptions, extras: List<Firmware> = emptyList()) {
        firmware.problemFor(board)?.let { throw FlashException(it) }
        when (board.family) {
            ChipFamily.ESP32 -> flashEsp(firmware, options, extras)
            ChipFamily.NRF52840 -> flashNrf(board, firmware, options)
            ChipFamily.RP2 -> throw FlashException("A Pico is flashed by copying the file onto its drive: use “Copy to the board's drive”.")
        }
    }

    private suspend fun flashEsp(firmware: Firmware, options: EspOptions, extras: List<Firmware>) {
        val image = firmware.espImage()
        val plan = EspPlan.build(image, options.offset, extras.map { it.name to it.bytes })
        val device = usb.findEsp()
            ?: throw FlashException("No ESP32 board found on USB. Check the cable and adapter, then tap “Look again”. If it is plugged in, put it in download mode: hold BOOT, tap RESET.")
        log("Board: ${usb.describe(device)}")
        if (usb.familyOf(device) != ChipFamily.ESP32) {
            log("This USB id does not say what chip the board has, so it is treated as the ESP32 board chosen. The chip is identified before anything is written.")
        }
        status("Connecting…", 0)
        usb.open(device).use { link ->
            link.setBaudRate(115200)
            val loader = EspRomLoader(link, nativeUsb = usb.isEspNativeUsb(device), log = log)
            loader.connect()
            val chip = loader.detectChip()
            log("Chip: ${chip.label}")
            // The decisive check: firmware for one chip must never go on another, whatever board was chosen.
            if (image.chip != chip) {
                throw FlashException("This firmware was built for ${image.chip?.label ?: "another chip"}, but the board on USB has an ${chip.label}. It is the wrong file for this board. Nothing was written.")
            }
            val flashSize = loader.prepare(options.baud, options.flashSize)
            val megabytes = flashSize / (1024 * 1024)
            image.declaredFlashSize?.let { declared ->
                if (declared > flashSize) {
                    throw FlashException("This firmware was built for a board with ${declared / (1024 * 1024)} MB of flash, but this board has $megabytes MB. It is probably for a different board. Nothing was written.")
                }
            }
            for (write in plan) {
                if (write.offset + write.data.size > flashSize) {
                    throw FlashException("“${write.label}” (%,d bytes at 0x%X) does not fit in this board's %d MB flash. Nothing was written.".format(write.data.size, write.offset, megabytes))
                }
            }
            if (options.eraseFirst) {
                loader.eraseAll(flashSize.toInt()) { status("Erasing… $it%", it) }
            }
            plan.forEachIndexed { i, write ->
                val step = if (plan.size > 1) "File ${i + 1} of ${plan.size}: " else ""
                if (plan.size > 1) log("$step${write.label}")
                loader.write(write.data, write.offset) { status("${step}writing… $it%", it) }
            }
            loader.reset()
        }
        log("SUCCESS")
        status("Done: flashed and verified. If the board does not restart by itself, press its reset button.", 100)
    }

    private suspend fun flashNrf(board: Board, firmware: Firmware, options: EspOptions) {
        val image = firmware.dfuImage(board)
        val bootloader = image.target == DfuImage.Target.BOOTLOADER
        val erase = options.eraseFirst && !bootloader
        if (erase && board.appStart !in NrfEraser.worksAt) {
            throw FlashException("The erase step needs to know the board's layout, and this board's model was not identified. Choose the board by hand, or flash without erasing. Nothing was written.")
        }
        var device = usb.find(ChipFamily.NRF52840)
            ?: throw FlashException("No nRF52 board found on USB. Check the cable and adapter, then tap “Look again”.")
        log("Board: ${usb.describe(device)}")

        // A board that is certainly in its bootloader is used as it is. Anything else is asked to restart
        // into it first; a bootloader ignores that request, so asking is harmless when it was not needed.
        var asked = false
        if (usb.nrfState(device) != BootState.BOOTLOADER) {
            device = askForBootloader(device)
            asked = true
        }

        val fileBoardId = if (bootloader) BootloaderUf2.read(firmware.bytes).boardId else null
        if (bootloader) {
            log("Bootloader in the file: ${image.version ?: "version not stated"}")
            // Now that the board is in its bootloader, its USB name is the installed bootloader's own.
            val mismatch = Boards.bootloaderMismatch(fileBoardId, device.productName)
            if (mismatch != null && !options.boardChosenByHand) {
                throw FlashException("$mismatch Nothing was sent. If you are sure it is the right file, choose the board by hand and try again. The board is now waiting in its bootloader: press RESET once to return to its firmware.")
            }
            if (mismatch != null) log("Note: $mismatch The board was chosen by hand, so the file is sent.")
        }

        if (erase) {
            status("Sending the erase program…", 0)
            device = sendUpdate(device, NrfEraser.image(), asked) { status("Sending the erase program… $it%", it) }
            asked = true
            val sentTo = device.deviceName
            log("Erase program sent. The board runs it with USB off (about 20 seconds), then returns in its bootloader.")
            status("Erasing everything on the chip… the board is off USB for about 20 seconds. Do not unplug.", null)
            val back = usb.awaitDevice(NrfEraser.RUN_TIME_MS + 30_000) { usb.familyOf(it) == ChipFamily.NRF52840 && it.deviceName != sentTo }
                ?: throw FlashException("The erase program was sent, but the board has not come back on USB. Double-tap RESET to put it in its bootloader, then flash again with the erase option off: the erasing has most likely been done.")
            if (usb.nrfState(back) == BootState.FIRMWARE) {
                throw FlashException("The board restarted into firmware (${usb.describe(back)}) instead of running the erase program, so nothing was erased. Its bootloader may place firmware somewhere this app does not expect. The firmware was not replaced.")
            }
            log("Erased. Board is back in its bootloader: ${usb.describe(back)}")
            device = back
            delay(700)   // let the bootloader's USB settle
        }

        status("Connecting to the bootloader…", 0)
        val nameBefore = device.productName
        device = sendUpdate(device, image, asked) { status("Sending… $it%", it) }
        if (bootloader) finishBootloader(device.deviceName, nameBefore, Boards.bootloaderModel(fileBoardId)) else finishFirmware(device.deviceName)
    }

    /**
     * Asks running firmware to restart into its bootloader and returns the device to talk to next.
     * Firmware built on the Adafruit core obeys and comes back as a new USB device. A board already in
     * its bootloader stays put, which is fine: the update then talks to it as it is.
     */
    private suspend fun askForBootloader(device: UsbDevice): UsbDevice {
        status("Asking the board to enter its bootloader…", 0)
        val before = device.deviceName
        try {
            usb.open(device).use { NrfSerialDfu.touchIntoBootloader(it) }
        } catch (e: FlashException) {
            throw e
        } catch (e: Exception) {
            // the board left USB while being asked, which is what was asked of it
        }
        val back = usb.awaitDevice(8_000) { usb.familyOf(it) == ChipFamily.NRF52840 && it.deviceName != before }
        if (back != null) {
            log("Board restarted into its bootloader: ${usb.describe(back)}")
            delay(500)   // let the bootloader's USB settle
            return back
        }
        val same = usb.find(ChipFamily.NRF52840)
            ?: throw FlashException("The board left USB and did not come back. Unplug it, plug it in again, double-tap RESET and try again. Nothing was written.")
        log("The board did not restart, so it is either already in its bootloader or its firmware ignored the request.")
        return same
    }

    /**
     * Sends one update to the bootloader and returns the device it went to. If nothing answers as a
     * bootloader and the board has not been asked to enter it yet, it was running firmware after all
     * (some boards look the same on USB either way): ask, and try once more.
     */
    private suspend fun sendUpdate(device: UsbDevice, image: DfuImage, alreadyAsked: Boolean, progress: (Int) -> Unit): UsbDevice {
        suspend fun send(to: UsbDevice) = usb.open(to).use { link ->
            link.setBaudRate(115200)
            link.setDtr(true)      // the bootloader only sends replies once the host raises DTR
            delay(150)
            NrfSerialDfu(link, log).update(image, progress)
        }
        try {
            send(device)
            return device
        } catch (e: NotABootloaderException) {
            if (alreadyAsked) throw e
            log("Nothing answered as a bootloader, so the board is probably running firmware.")
            val next = askForBootloader(device)
            send(next)
            return next
        }
    }

    /**
     * The bootloader does not report its verdict over serial. A board that accepted the firmware
     * restarts and reappears on USB as running firmware; one that rejected it stays in the bootloader.
     */
    private suspend fun finishFirmware(sentTo: String) {
        status("Finishing… the board is checking the firmware", 100)
        val back = usb.awaitDevice(20_000) { usb.familyOf(it) == ChipFamily.NRF52840 && it.deviceName != sentTo }
        when {
            back == null -> {
                log("Firmware was sent, but the board has not restarted on USB.")
                status("Sent, but not confirmed: the board has not reappeared on USB. Firmware that keeps USB off (some low-power builds) cannot be confirmed this way. If the board's LED is pulsing it is still in its bootloader and rejected the firmware: try again.", 100)
            }
            usb.nrfState(back) == BootState.BOOTLOADER -> {
                log("Board restarted but is back in its bootloader: ${usb.describe(back)}")
                status("The board restarted into its bootloader, not the new firmware, which means it rejected the file. Check it is the right firmware for this board and try again.", 100)
            }
            else -> {
                log("Board restarted: ${usb.describe(back)}")
                log("SUCCESS")
                status("Done: the board accepted the firmware and restarted into it.", 100)
            }
        }
    }

    /**
     * After a bootloader update the board checks the new bootloader, copies it into place and restarts.
     *
     * The update erases the firmware, and what a bootloader does with no firmware differs. A stock
     * Adafruit bootloader shows up on USB. An OTAFIX bootloader waits for a Bluetooth update and stays off
     * USB until RESET is double-tapped (its main.c: with no valid application and no explicit request it
     * defaults to OTA). So a board that leaves USB and stays away has most likely done exactly what it
     * should, and the user is asked for the double-tap while the app watches for the board.
     */
    private suspend fun finishBootloader(sentTo: String, nameBefore: String?, expectedName: String?) {
        status("Do not unplug: the board is swapping in the new bootloader…", 100)
        // A restarted board gets a new USB address, so "an nRF52 device under a different name" means it rebooted.
        var back = usb.awaitDevice(20_000) { usb.familyOf(it) == ChipFamily.NRF52840 && it.deviceName != sentTo }
        if (back == null && usb.devices().any { it.deviceName == sentTo }) {
            log("Bootloader was sent, but the board never restarted.")
            status("Sent, but the board did not restart, which suggests it rejected the update and kept its old bootloader. Double-tap RESET and read INFO_UF2.TXT on its USB drive to see the version it has.", 100)
            return
        }
        if (back == null) {
            log("The board left USB to swap in the bootloader and is staying off it. That is expected: the update erased its firmware, and an OTAFIX bootloader with no firmware waits for a Bluetooth update instead of appearing on USB.")
            log("Waiting for a double-tap of RESET…")
            status("Bootloader sent. Now double-tap the board's RESET button (two quick presses). With no firmware on it, the new bootloader waits for a Bluetooth update and stays off USB until you do. Watching for the board…", null)
            back = usb.awaitDevice(180_000) { usb.familyOf(it) == ChipFamily.NRF52840 }
            if (back == null) {
                log("The board was not seen on USB in 3 minutes.")
                status("The bootloader was sent, but the board has not been seen on USB since. Double-tap RESET: it should appear in its bootloader, and then firmware can be flashed. If it never appears after a double-tap, the update failed and the board needs a debug probe to recover.", 100)
                return
            }
        }
        if (usb.nrfState(back) == BootState.FIRMWARE) {
            log("Board restarted into its existing firmware: ${usb.describe(back)}")
            log("BOOTLOADER SENT")
            status("Done: the board restarted into its existing firmware. To confirm the new bootloader version, double-tap RESET and read INFO_UF2.TXT on the board's USB drive.", 100)
            return
        }
        log("Board is back: ${usb.describe(back)}")
        val verdict = Boards.bootloaderUpdateVerdict(expectedName, nameBefore, back.productName)
        log(verdict)
        log("BOOTLOADER SENT")
        status("$verdict The update erased the board's firmware, so flash firmware now. Afterwards, Node settings shows the bootloader version (repeater and room server firmware).", 100)
    }
}
