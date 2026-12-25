package org.mobilemeshflasher.app

import kotlinx.coroutines.delay
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.Firmware
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.esp.EspPlan
import org.mobilemeshflasher.core.esp.EspRomLoader
import org.mobilemeshflasher.core.nrf.DfuImage
import org.mobilemeshflasher.core.nrf.NrfSerialDfu

/** Choices that only apply to ESP32 boards. [offset] null means "decide from the file"; [flashSize] null means "ask the chip". */
class EspOptions(val offset: Long?, val eraseFirst: Boolean, val baud: Int, val flashSize: Long? = null)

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
            ChipFamily.NRF52840 -> flashNrf(board, firmware)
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

    private suspend fun flashNrf(board: Board, firmware: Firmware) {
        val image = firmware.dfuImage(board)
        var device = usb.find(ChipFamily.NRF52840)
            ?: throw FlashException("No nRF52 board found on USB. Check the cable and adapter, then tap “Look again”.")
        log("Board: ${usb.describe(device)}")

        if (!usb.isNrfBootloader(device)) {
            // Running firmware built on the Adafruit core restarts into its bootloader when asked this way,
            // and comes back as a new USB device. A board already in a bootloader this app has no id for
            // simply stays put, which is fine: the update below then talks to it as it is.
            status("Asking the board to enter its bootloader…", 0)
            val before = device.deviceName
            usb.open(device).use { NrfSerialDfu.touchIntoBootloader(it) }
            val back = usb.awaitDevice(8_000) { usb.familyOf(it) == ChipFamily.NRF52840 && it.deviceName != before }
            if (back != null) {
                device = back
                log("Board restarted into its bootloader: ${usb.describe(device)}")
                delay(500)   // let the bootloader's USB settle
            } else {
                device = usb.find(ChipFamily.NRF52840)
                    ?: throw FlashException("The board left USB and did not come back. Unplug it, plug it in again, double-tap RESET and try again. Nothing was written.")
                log("The board did not restart, so it is either already in its bootloader or its firmware ignored the request.")
            }
        }

        val bootloader = image.target == DfuImage.Target.BOOTLOADER
        if (bootloader) log("Bootloader in the file: ${image.version ?: "version not stated"}")
        status("Connecting to the bootloader…", 0)
        usb.open(device).use { link ->
            link.setBaudRate(115200)
            link.setDtr(true)      // the bootloader only sends replies once the host raises DTR
            delay(150)
            NrfSerialDfu(link, log).update(image) { status("Sending… $it%", it) }
        }
        if (bootloader) finishBootloader(device.deviceName) else finishFirmware(device.deviceName)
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
            usb.isNrfBootloader(back) -> {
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
     * It cannot say over USB which version it is now running, so this only reports that it came back.
     */
    private suspend fun finishBootloader(sentTo: String) {
        status("Do not unplug: the board is swapping in the new bootloader…", 100)
        // A restarted board gets a new USB address, so "a RAK device under a different name" means it rebooted.
        val back = usb.awaitDevice(45_000) { usb.familyOf(it) == ChipFamily.NRF52840 && it.deviceName != sentTo }
        val stillOld = usb.devices().any { it.deviceName == sentTo }
        when {
            back == null && stillOld -> {
                log("Bootloader was sent, but the board never restarted.")
                status("Sent, but the board did not restart, which suggests it rejected the update and kept its old bootloader. Double-tap RESET and read INFO_UF2.TXT on its USB drive to see the version it has.", 100)
            }
            back == null -> {
                log("Bootloader was sent; the board left USB and has not come back after 45 s.")
                status("Sent, but the board has not come back on USB. Leave it powered for a minute, then press RESET once. If it then shows up, check its version; if it never does, it needs a debug probe to recover.", 100)
            }
            usb.isNrfBootloader(back) -> {
                log("Board restarted and is in its bootloader: ${usb.describe(back)}")
                log("BOOTLOADER SENT")
                status("Done: the board restarted into its bootloader. Its old firmware was erased by the update, so flash firmware now. Afterwards, Node settings shows the bootloader version (repeater and room server firmware), or read INFO_UF2.TXT on the board's USB drive.", 100)
            }
            else -> {
                log("Board restarted into its existing firmware: ${usb.describe(back)}")
                log("BOOTLOADER SENT")
                status("Done: the board restarted into its existing firmware. To confirm the new bootloader version, double-tap RESET and read INFO_UF2.TXT on the board's USB drive.", 100)
            }
        }
    }
}
