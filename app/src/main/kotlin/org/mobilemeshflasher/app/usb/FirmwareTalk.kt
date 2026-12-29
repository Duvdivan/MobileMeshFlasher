package org.mobilemeshflasher.app.usb

import com.hoho.android.usbserial.driver.SerialTimeoutException
import org.mobilemeshflasher.core.EspPort
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.SerialLink
import org.mobilemeshflasher.core.UsbBoard
import org.mobilemeshflasher.core.conduit.ConduitNode
import org.mobilemeshflasher.core.esp.EspRomLoader
import org.mobilemeshflasher.core.meshcore.CompanionInfo
import org.mobilemeshflasher.core.meshcore.CompanionSerial
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshtastic.MeshtasticInfo
import org.mobilemeshflasher.core.meshtastic.MeshtasticSerial

/** What firmware turned out to be on the other end of a serial link. */
sealed class Running {
    /** MeshCore repeater, room server or sensor firmware, which has a text command line. */
    class CommandLine(val cli: MeshCli) : Running()
    /** A MeshOMatic Conduit, which has the same command line and a setup of its own. */
    class Conduit(val cli: MeshCli, val hardware: String) : Running()
    class Companion(val info: CompanionInfo) : Running()
    class Meshtastic(val info: MeshtasticInfo) : Running()
    /** Nothing answered in any way this app knows. */
    object Silent : Running()
}

object FirmwareTalk {
    /**
     * Finds out what is running, by asking each kind of firmware in its own way. None of the questions
     * changes anything on the node. The order matters: a command line would keep the other two questions as
     * half-typed text, so they are only asked once it is clear there is none. An observer can take over ten seconds to
     * start, though, and keeps what it is sent until then; so the command line is asked for once more at the end.
     * With [restarted] a node that has a command line has just been told to restart, so nothing else is asked.
     */
    fun identify(link: SerialLink, restarted: Boolean = false): Running {
        val cli = MeshCli(link)
        if (cli.isPresent(attempts = if (restarted) 25 else 3)) return if (restarted) Running.CommandLine(cli) else which(link, cli)
        if (restarted) return Running.Silent
        CompanionSerial(link).ask()?.let { return Running.Companion(it) }
        // by now a board that restarted when the port opened has had six seconds, so once is enough
        MeshtasticSerial(link).ask(attempts = 1, waitMs = 4000)?.let { return Running.Meshtastic(it) }
        if (cli.isPresent(attempts = 2, afterOthers = true)) return which(link, cli)
        return Running.Silent
    }

    /**
     * As [identify], for a board that may take in nothing at all: ZephCore up to 1.19.1 is so once it was sent something while it
     * started, and stays so through a restart. What cures it is a visit to the chip's bootloader, which empties the port. Nothing
     * is written there, and the board's firmware starts again afterwards.
     */
    fun identifyOrWake(usb: UsbAccess, link: UsbSerialLink, board: UsbBoard, restarted: Boolean, log: (String) -> Unit): Running {
        try {
            return identify(link, restarted)
        } catch (e: SerialTimeoutException) {
            log(e.forLog())
            if (board.espPort != EspPort.CHIP) throw FlashException(DEAF)
        }
        log("Restarting it by way of its bootloader, which clears its USB port.")
        EspRomLoader(link, nativeUsb = true, log = log).run { connect(attempts = 2); identify() }
        usb.restarted(board.path)
        link.quietUntil(usb.startingUntil(board.path))
        return try { identify(link) } catch (e: SerialTimeoutException) { throw FlashException(DEAF) }
    }

    private const val DEAF = "The board is on USB, but takes in nothing that is sent to it. Unplug it, plug it back in, give it ten seconds to start, then connect again. If it still does not listen, its firmware may have stopped, or may not be for this board."

    /** A Conduit is told from MeshCore's own firmware by a command only it has. */
    private fun which(link: SerialLink, cli: MeshCli): Running = ConduitNode(link).await(0)?.let { Running.Conduit(cli, it.hardware) } ?: Running.CommandLine(cli)
}
