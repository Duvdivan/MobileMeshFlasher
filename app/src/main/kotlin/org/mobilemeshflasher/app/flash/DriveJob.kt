package org.mobilemeshflasher.app.flash

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.delay
import org.mobilemeshflasher.core.Firmware

/** Copies a .uf2 onto the drive a board's bootloader shows, and works out whether the board took it. */
class DriveJob(resolver: ContentResolver, private val run: RunTracker) {
    private val copier = DriveCopier(resolver)

    suspend fun copy(firmware: Firmware, tree: Uri): Pair<Outcome, String> {
        run.plan(listOf(FlashStep(COPY, 2f + firmware.bytes.size / 200_000f), FlashStep(ACCEPT, 3f)))
        run.begin(COPY, fraction = 0f)
        if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) run.pastStopping()
        val written = copier.write(tree, firmware.name, firmware.bytes) { run.hasWritten = true; run.progress(it / 100f) }
        run.log("Handed %,d of %,d bytes to the drive.".format(written, firmware.bytes.size))
        run.begin(ACCEPT, "waiting for it to restart")
        var gone = false
        repeat(40) { if (!gone) { if (copier.stillThere(tree)) delay(300) else gone = true } }
        return when {
            // A board only restarts once it has every block of the file, so this is its "accepted".
            gone -> {
                run.log("The drive went away: the board took the file and restarted.")
                run.log("SUCCESS")
                Outcome.SUCCESS to "The board took the file and restarted." +
                    (if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) " If it has firmware it starts it. If it has none, an OTAFIX bootloader stays off USB: double-tap RESET to bring it back, then flash firmware." else "") +
                    " Android may say the drive was removed unexpectedly; that is normal here."
            }
            written < firmware.bytes.size -> {
                run.log("The copy stopped part-way and the drive is still there.")
                Outcome.FAILED to "Only part of the file could be copied, and the board is still in its bootloader. Check that the drive has room and try again."
            }
            else -> {
                run.log("The file was copied but the board did not restart.")
                Outcome.FAILED to "The file was copied, but the board is still in its bootloader, which means it did not accept it. It is probably for a different chip or board."
            }
        }
    }

    companion object {
        const val COPY = "Copy the file to the drive"
        const val ACCEPT = "The board takes it"
    }
}
