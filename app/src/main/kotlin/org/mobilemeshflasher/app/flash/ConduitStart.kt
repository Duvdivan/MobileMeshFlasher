package org.mobilemeshflasher.app.flash

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.mobilemeshflasher.app.node.NodeMemory
import org.mobilemeshflasher.app.usb.NoAccessException
import org.mobilemeshflasher.app.usb.UsbAccess
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.conduit.ConduitInfo
import org.mobilemeshflasher.core.conduit.ConduitNode

/**
 * A Conduit's first start after it was installed. It prints the code to claim it with then, once, and cannot be asked for it
 * later; not every board has a screen to read it from. So this is on the line for it. It also shows that the firmware runs.
 */
class ConduitStart(private val usb: UsbAccess, private val run: RunTracker, private val memory: NodeMemory) {
    /** Returns what to say about it. The installation itself has succeeded by now, whatever happens here. */
    suspend fun listen(): String {
        run.begin(TITLE, "it sets up its storage, up to a minute")
        val deadline = SystemClock.elapsedRealtime() + PATIENCE_MS
        var trouble: String? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            delay(2000)                                                // it leaves USB when it restarts, and comes back as something else
            try {
                usb.await(15_000) { it.nrfState != BootState.BOOTLOADER && !it.showsDrive } ?: continue
                usb.openForText().first.use { link ->
                    val node = ConduitNode(link)
                    val info = node.awaitFirstStart(deadline - SystemClock.elapsedRealtime()) ?: return@use
                    return started(node, info)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is NoAccessException || e.message == trouble) { trouble = e.message; break }        // twice the same is not about to change, and nobody is asked twice
                trouble = e.message
            }
        }
        run.log("It has not answered yet${trouble?.let { " ($it)" } ?: ""}.")
        run.done("no answer yet")
        return "Written, and checked against the file. It has not answered since, which can mean it is still busy with its first start. If its screen stays dark, press its RESET button once."
    }

    private fun started(node: ConduitNode, info: ConduitInfo): String {
        node.code?.let { code -> node.publicKey()?.let { memory.pairingCode(it, code) } }
        run.log("It started, as Conduit ${info.version}${if (node.code != null) ", and said its pairing code" else ""}.")       // the code itself is not for a log: it would let anyone claim the board
        info.fault?.let { run.log("It reports: $it") }
        run.done("it is running")
        return info.fault?.let { "It is written, but the board reports a fault. $it" } ?: "Written, checked, and running. Set it up next."
    }

    companion object {
        const val TITLE = "Start it for the first time"
        val STEP = FlashStep(TITLE, 25f)
        private const val PATIENCE_MS = 90_000L
    }
}
