package org.mobilemeshflasher.app.usb

import org.mobilemeshflasher.core.SerialLink
import org.mobilemeshflasher.core.meshcore.CompanionInfo
import org.mobilemeshflasher.core.meshcore.CompanionSerial
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshtastic.MeshtasticInfo
import org.mobilemeshflasher.core.meshtastic.MeshtasticSerial

/** What firmware turned out to be on the other end of a serial link. */
sealed class Running {
    /** MeshCore repeater, room server or sensor firmware, which has a text command line. */
    class CommandLine(val cli: MeshCli) : Running()
    class Companion(val info: CompanionInfo) : Running()
    class Meshtastic(val info: MeshtasticInfo) : Running()
    /** Nothing answered in any way this app knows. */
    object Silent : Running()
}

object FirmwareTalk {
    /**
     * Finds out what is running, by asking each kind of firmware in its own way. None of the questions
     * changes anything on the node. The order matters: a command line would keep the other two questions as
     * half-typed text, so they are only asked once it is clear there is none.
     */
    fun identify(link: SerialLink): Running {
        val cli = MeshCli(link)
        if (cli.isPresent(attempts = 3)) return Running.CommandLine(cli)
        CompanionSerial(link).ask()?.let { return Running.Companion(it) }
        // by now a board that restarted when the port opened has had six seconds, so once is enough
        MeshtasticSerial(link).ask(attempts = 1, waitMs = 4000)?.let { return Running.Meshtastic(it) }
        return Running.Silent
    }
}
