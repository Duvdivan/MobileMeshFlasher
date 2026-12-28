package org.mobilemeshflasher.app.flash

import kotlinx.coroutines.delay
import org.mobilemeshflasher.app.usb.UsbAccess
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.BoardSource
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.Lookalikes
import org.mobilemeshflasher.core.UsbBoard
import org.mobilemeshflasher.core.UsbTouch
import org.mobilemeshflasher.core.nrf.BootloaderUf2
import org.mobilemeshflasher.core.nrf.DfuImage
import org.mobilemeshflasher.core.nrf.NotABootloaderException
import org.mobilemeshflasher.core.nrf.NrfEraser
import org.mobilemeshflasher.core.nrf.NrfSerialDfu

/** Sends firmware, or a bootloader update, to an nRF52 board's bootloader. */
class NrfJob(private val usb: UsbAccess, private val run: RunTracker) {

    suspend fun flash(a: Assessment): Pair<Outcome, String> {
        val board = a.board!!
        val firmware = a.setup.firmware!!
        val image = firmware.dfuImage(board)
        val bootloader = image.target == DfuImage.Target.BOOTLOADER
        val sending = 1f + image.firmware.size / 4096 * 0.0897f + image.firmware.size / 512 * 0.023f
        run.plan(buildList {
            add(FlashStep(ENTER, 4f))
            if (a.erases) add(FlashStep(ERASE, 24f))
            add(FlashStep(if (bootloader) SEND_BOOTLOADER else SEND, sending))
            add(FlashStep(if (bootloader) SWAP else START, if (bootloader) 8f else 3f))
        })
        run.begin(ENTER)
        var device = usb.find(ChipFamily.NRF52840)
            ?: throw FlashException("No nRF52 board found on USB. Check the cable and adapter. If it is plugged in, double-tap RESET to put it in its bootloader.")
        run.log("Board: $device")

        // A board that is certainly in its bootloader is used as it is. Anything else is asked to restart into
        // it first; a bootloader ignores that request, so asking is harmless when it was not needed.
        var asked = false
        if (device.nrfState != BootState.BOOTLOADER) {
            device = askForBootloader(device)
            asked = true
        }

        // The firmware may have carried another board's name; the bootloader's is the board's own.
        a.setup.answer?.let { answer ->
            Lookalikes.contradiction(answer, device.productName)?.let { throw FlashException(it) }
            if (Lookalikes.settledBy(answer.question, device.productName) != null) run.log("Its bootloader says so too: it is a ${answer.short}.")
        }

        val fileBoardId = if (bootloader) BootloaderUf2.read(firmware.bytes).boardId else null
        if (bootloader) {
            run.log("Bootloader in the file: ${image.version ?: "version not stated"}")
            // Now that the board is in its bootloader, its USB name is the installed bootloader's own.
            val mismatch = Boards.bootloaderMismatch(fileBoardId, device.productName)
            val named = a.source == BoardSource.CHOICE || a.source == BoardSource.ANSWER
            if (mismatch != null && !named) {
                throw FlashException("$mismatch Nothing was sent. If you are sure it is the right file, choose the board from the list and try again. The board is waiting in its bootloader: press RESET once to return to its firmware.")
            }
            if (mismatch != null) run.log("Note: $mismatch You said which board it is, so the file is sent.")
        }
        run.done()

        if (a.erases) {
            device = erase(device, asked)
            asked = true
        }

        run.begin(if (bootloader) SEND_BOOTLOADER else SEND, fraction = 0f)
        if (bootloader) run.pastStopping()
        val nameBefore = device.productName
        device = sendUpdate(device, image, asked) { run.progress(it / 100f) }
        run.done()
        return if (bootloader) finishBootloader(device.path, nameBefore, Boards.bootloaderModel(fileBoardId)) else finishFirmware(device.path)
    }

    /** Sends the erase program as if it were firmware, waits while it runs, and returns the board back in its bootloader. */
    private suspend fun erase(from: UsbBoard, asked: Boolean): UsbBoard {
        run.begin(ERASE, "sending the erase program", 0f)
        val device = sendUpdate(from, NrfEraser.image(), asked) { run.progress(it / 100f * 0.1f) }
        run.log("Erase program sent. The board runs it with USB off (about 20 seconds), then returns in its bootloader.")
        run.detail("the board is off USB while it erases")
        run.hint("The board is off USB for about 20 seconds while it erases itself. That is expected: leave the cable in.")
        val started = System.currentTimeMillis()
        var back: UsbBoard? = null
        while (back == null && System.currentTimeMillis() - started < NrfEraser.RUN_TIME_MS + 30_000) {
            back = usb.await(500) { it.family == ChipFamily.NRF52840 && it.path != device.path }
            run.progress(0.1f + 0.88f * ((System.currentTimeMillis() - started) / 20_000f).coerceAtMost(1f))
        }
        if (back == null) throw FlashException("The erase program was sent, but the board has not come back on USB. Double-tap RESET to put it in its bootloader, then flash again with the erase turned off: the erasing has most likely been done.")
        if (back.nrfState == BootState.FIRMWARE) {
            throw FlashException("The board restarted into firmware ($back) instead of running the erase program, so nothing was erased. Its bootloader may place firmware somewhere this app does not expect. The firmware was not replaced.")
        }
        run.log("Erased. Board is back in its bootloader: $back")
        run.hint(null)
        delay(700)   // let the bootloader's USB settle
        run.done("erased")
        return back
    }

    /**
     * Asks running firmware to restart into its bootloader and returns the device to talk to next. Firmware
     * built on the Adafruit core obeys and comes back as a new USB device. A board already in its bootloader
     * stays put, which is fine: the update then talks to it as it is.
     */
    private suspend fun askForBootloader(device: UsbBoard): UsbBoard {
        run.detail("asking the firmware to restart into it")
        val serial = usb.open(device).use { link -> usb.serialOf(device).also { UsbTouch.send(link) } }
        val back = usb.await(8_000) { it.family == ChipFamily.NRF52840 && it.path != device.path }
        if (back != null) {
            if (serial != null && back.nrfState == BootState.BOOTLOADER) back.productName?.let { usb.memory.sawBootloader(serial, it) }
            run.log("Board restarted into its bootloader: $back")
            delay(500)   // let the bootloader's USB settle
            return back
        }
        if (!usb.isPresent(device)) throw FlashException("The board left USB and did not come back. Unplug it, plug it in again, double-tap RESET and try again. Nothing was written.")
        run.log("The board did not restart, so it is either already in its bootloader or its firmware ignored the request.")
        return device
    }

    /**
     * Sends one update to the bootloader and returns the device it went to. If nothing answers as a
     * bootloader and the board has not been asked to enter it yet, it was running firmware after all (some
     * boards look the same on USB either way): ask, and try once more.
     */
    private suspend fun sendUpdate(device: UsbBoard, image: DfuImage, alreadyAsked: Boolean, progress: (Int) -> Unit): UsbBoard {
        suspend fun send(to: UsbBoard) = usb.open(to).use { link ->
            link.setBaudRate(115200)
            link.setDtr(true)      // the bootloader only sends replies once the phone raises DTR
            delay(150)
            NrfSerialDfu(link, run::log).update(image) { run.hasWritten = true; progress(it) }
        }
        try {
            send(device)
            return device
        } catch (e: NotABootloaderException) {
            if (alreadyAsked) throw e
            run.log("Nothing answered as a bootloader, so the board is probably running firmware.")
            val next = askForBootloader(device)
            send(next)
            return next
        }
    }

    /**
     * The bootloader does not report its verdict over serial. A board that accepted the firmware restarts
     * and reappears on USB as running firmware; one that turned it down stays in the bootloader, and so keeps
     * the USB address it had.
     */
    private suspend fun finishFirmware(sentTo: String): Pair<Outcome, String> {
        run.begin(START, "the board is checking it")
        val back = usb.await(20_000) { it.family == ChipFamily.NRF52840 && it.path != sentTo }
        return when {
            back == null && usb.boards().any { it.path == sentTo } -> {
                run.log("The board never restarted: it is still in its bootloader.")
                Outcome.FAILED to "The board checked the firmware and turned it down. It is still in its bootloader, so it can be flashed again: check that this is the right firmware for this board, then try again."
            }
            back == null -> {
                run.log("Firmware was sent and the board restarted, but it has not come back on USB.")
                Outcome.UNSURE to "Everything was sent and the board restarted, but it has not reappeared on USB, so it cannot be confirmed. Some low-power firmware keeps USB off. If the board shows no sign of life, press RESET twice, quickly, and flash it again."
            }
            back.nrfState == BootState.BOOTLOADER -> {
                run.log("Board restarted but is back in its bootloader: $back")
                Outcome.FAILED to "The board went back into its bootloader instead of starting the new firmware, which means it turned the file down. Check that it is the right firmware for this board, then try again."
            }
            else -> {
                run.log("Board restarted: $back")
                run.log("SUCCESS")
                Outcome.SUCCESS to "The board accepted the firmware and restarted into it."
            }
        }
    }

    /**
     * After a bootloader update the board checks the new bootloader, copies it into place and restarts.
     *
     * The update erases the firmware, and what a bootloader does with no firmware differs. A stock Adafruit
     * bootloader shows up on USB. An OTAFIX bootloader waits for a Bluetooth update and stays off USB until
     * RESET is double-tapped (its main.c: with no valid application and no explicit request it defaults to
     * OTA). So a board that leaves USB and stays away has most likely done exactly what it should, and the
     * person is asked for the double-tap while the app watches for the board.
     */
    private suspend fun finishBootloader(sentTo: String, nameBefore: String?, expectedName: String?): Pair<Outcome, String> {
        run.begin(SWAP, "the board is swapping it in")
        run.hint("Do not unplug: the board is putting its new bootloader in place.")
        // A restarted board gets a new USB address, so an nRF52 device under a different one means it rebooted.
        var back = usb.await(20_000) { it.family == ChipFamily.NRF52840 && it.path != sentTo }
        if (back == null && usb.boards().any { it.path == sentTo }) {
            run.log("Bootloader was sent, but the board never restarted.")
            return Outcome.FAILED to "The board did not restart, which suggests it turned the update down and kept its old bootloader. Double-tap RESET and read INFO_UF2.TXT on its USB drive to see the version it has."
        }
        if (back == null) {
            run.log("The board left USB to swap in the bootloader and is staying off it. That is expected: the update erased its firmware, and an OTAFIX bootloader with no firmware waits for a Bluetooth update instead of appearing on USB.")
            run.log("Waiting for a double-tap of RESET…")
            run.detail("waiting for you")
            run.hint("Now tap the board's RESET button twice, quickly. With no firmware on it, the new bootloader stays off USB until you do.", request = true)
            back = usb.await(180_000) { it.family == ChipFamily.NRF52840 }
            if (back == null) {
                run.log("The board was not seen on USB in 3 minutes.")
                return Outcome.UNSURE to "The bootloader was sent, but the board has not been seen on USB since. Double-tap RESET: it should appear in its bootloader, and then firmware can be flashed. If it never appears after a double-tap, the update failed and the board needs a debug probe to recover."
            }
        }
        if (back.nrfState == BootState.FIRMWARE) {
            run.log("Board restarted into its existing firmware: $back")
            run.log("BOOTLOADER SENT")
            return Outcome.SUCCESS to "The board restarted into its existing firmware. To confirm the new bootloader's version, double-tap RESET and read INFO_UF2.TXT on the board's USB drive."
        }
        run.log("Board is back: $back")
        val verdict = Boards.bootloaderUpdateVerdict(expectedName, nameBefore, back.productName)
        run.log(verdict)
        run.log("BOOTLOADER SENT")
        val failed = "does not seem to have been installed" in verdict
        return (if (failed) Outcome.FAILED else Outcome.SUCCESS) to "$verdict The update erased the board's firmware, so flash firmware now."
    }

    companion object {
        const val ENTER = "Enter the bootloader"
        const val ERASE = "Erase everything"
        const val SEND = "Send the firmware"
        const val START = "Start the new firmware"
        const val SEND_BOOTLOADER = "Send the new bootloader"
        const val SWAP = "Swap it in"
    }
}
