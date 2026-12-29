package org.mobilemeshflasher.app.flash

import org.mobilemeshflasher.app.usb.UsbAccess
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.EspPort
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.esp.EspImage
import org.mobilemeshflasher.core.esp.EspUpdate
import org.mobilemeshflasher.core.esp.EspWrite
import org.mobilemeshflasher.core.esp.Partition
import org.mobilemeshflasher.core.esp.PartitionTable
import org.mobilemeshflasher.core.esp.EspRomLoader

/** Writes firmware to an ESP32 board through its ROM bootloader, checking first and verifying after. */
class EspJob(private val usb: UsbAccess, private val run: RunTracker, /** Steps that come after this job's own. */ private val then: List<FlashStep> = emptyList()) {

    /** A step's name for one of the files: the main one, or Meshtastic's two extras by what they are. */
    private fun titleOf(write: EspWrite, first: Boolean): String = when {
        first -> "Write the firmware"
        "littlefs" in write.label.lowercase() || "spiffs" in write.label.lowercase() -> "Write the web files"
        else -> "Write the update helper"
    }

    private fun plan(a: Assessment, flashMb: Int): List<FlashStep> = buildList {
        add(FlashStep(CONNECT, 2f)); add(FlashStep(IDENTIFY, 1f))
        if (a.erases) add(FlashStep(ERASE, 3f * flashMb))
        a.plan!!.forEachIndexed { i, w -> add(FlashStep(titleOf(w, i == 0), 1f + w.data.size / 115_000f)) }
        add(FlashStep(RESTART, 1f))
        addAll(then)
    }

    suspend fun flash(a: Assessment) {
        val image = a.image ?: throw FlashException("This is not ESP32 firmware.")
        val writes = a.plan ?: throw FlashException(a.problem ?: "These files cannot be flashed together.")
        run.plan(plan(a, 8))
        var baud = a.setup.options.baud
        var lastFault: String? = null
        while (true) {
            var bridge = false
            try {
                run.begin(CONNECT)
                EspConnector(usb, run::log).connect().use { session ->
                    bridge = session.board.espPort == EspPort.BRIDGE
                    try {
                        write(session.loader, a, image, writes, baud)
                        usb.restarted(session.board.path)
                    } catch (e: Exception) {
                        if (!run.hasWritten) session.loader.reset()          // the firmware it came with still works: let it run
                        throw e
                    }
                }
                break
            } catch (e: FlashException) {
                // A bridge chip, an adapter or a long cable can garble data at full speed. The same fault twice over
                // is not that, and neither is anything on a board that needs no bridge, where speed means nothing.
                val slower = SPEEDS.firstOrNull { it < baud }
                if (e is StoppedException || !bridge || !run.hasWritten || slower == null || e.message == lastFault) throw e
                lastFault = e.message
                run.log("${e.message}")
                run.log("Trying again from the start at a lower speed: %,d baud.".format(slower))
                baud = slower
            }
            run.again("The data did not get through at full speed, so it is being sent again, slower.")
        }
        run.log("SUCCESS")
    }

    private fun write(loader: EspRomLoader, a: Assessment, image: EspImage, writes: List<EspWrite>, baud: Int) {
        run.begin(IDENTIFY)
        val chip = loader.detectChip()
        run.log("Chip: ${chip.label}")
        // The decisive check: firmware for one chip must never go on another, whatever board was chosen.
        if (image.chip != chip) {
            throw FlashException("This firmware was built for ${image.chip?.label ?: "another chip"}, but the board on USB has an ${chip.label}. It is the wrong file for this board. Nothing was written.")
        }
        val flashSize = loader.prepare(baud, a.setup.options.flashSize)
        val megabytes = (flashSize shr 20).toInt()
        image.declaredFlashSize?.let { declared ->
            if (declared > flashSize) {
                throw FlashException("This firmware was built for a board with ${declared shr 20} MB of flash, but this board has $megabytes MB. It is probably for a different board. Nothing was written.")
            }
        }
        for (w in writes) if (w.offset + w.data.size > flashSize) {
            throw FlashException("“${w.label}” (%,d bytes at 0x%X) does not fit in this board's %d MB flash. Nothing was written.".format(w.data.size, w.offset, megabytes))
        }
        val forget = if (!image.looksMerged && writes.first().offset == image.autoOffset) checkLayout(loader, writes.first()) else null
        run.done("${chip.label}, $megabytes MB")

        if (a.erases) {
            // now that the size of the chip is known, so is how long erasing it takes
            run.resize(ERASE, plan(a, megabytes).first { it.title == ERASE }.seconds)
            run.begin(ERASE, "$megabytes MB", 0f)
            run.hasWritten = true
            loader.eraseAll(flashSize.toInt()) { run.progress(it / 100f) }
            run.done()
        }
        writes.forEachIndexed { i, w ->
            val title = titleOf(w, i == 0)
            run.begin(title, "writing", 0f)
            if (writes.size > 1) run.log("File ${i + 1} of ${writes.size}: ${w.label}")
            run.hasWritten = true
            loader.write(w.data, w.offset) { percent ->
                // the last stretch is the chip's own checksum of what it now holds
                run.progress(percent / 100f * WRITING, if (percent < 100) "writing" else "checking")
            }
            run.done("written and verified")
        }
        run.pastStopping()                       // everything is written and verified: there is nothing left to stop
        // Last, so that a run cut short leaves the board starting the firmware it had.
        forget?.let { loader.blank(it.offset, it.size.toInt()); run.log("Switched the board back to its first firmware slot.") }
        run.begin(RESTART)
        loader.reset()
    }

    /** For an app-only file: whether what the board holds will start it. Returns the note to blank afterwards, if any. */
    private fun checkLayout(loader: EspRomLoader, write: EspWrite): Partition? {
        val verdict = try {
            val table = loader.readFlash(PartitionTable.ADDRESS.toLong(), PartitionTable.SIZE)
            EspUpdate.check(table, write.data.size, write.offset) { p, n -> loader.readFlash(p.offset, n) }
        } catch (e: StoppedException) {
            throw e
        } catch (e: FlashException) {
            run.log("The board's current layout could not be read (${e.message}) Carrying on without checking the update against it.")
            return null
        }
        verdict.problem?.let { throw FlashException(it) }
        verdict.note?.let { run.log(it) }
        return verdict.forget
    }

    companion object {
        const val CONNECT = "Connect to the board"
        const val IDENTIFY = "Check the chip"
        const val ERASE = "Erase everything"
        const val RESTART = "Restart the board"
        /** The speeds offered, fastest first; each is what is tried when the one before does not work. */
        val SPEEDS = listOf(921600, 460800, 115200)
        /** The share of a file's step spent writing; the rest is the chip checking what it holds. */
        private const val WRITING = 0.85f
    }
}
