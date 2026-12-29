package org.mobilemeshflasher.app.flash

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.usb.FirmwareTalk
import org.mobilemeshflasher.app.usb.Running
import org.mobilemeshflasher.app.usb.UsbAccess
import org.mobilemeshflasher.app.usb.UsbSerialLink
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.Lookalikes
import org.mobilemeshflasher.core.UsbBoard
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware

/** A board on the cable whose name two different boards share, and that nothing the app knows can tell apart. */
data class Unsure(
    val path: String,
    val question: Lookalikes.Question,
    /** Whether the board's serial number could be read. Without it the app cannot recognise the board. */
    val recognisable: Boolean,
    /** The firmware on the board is being asked what it was built for. */
    val checking: Boolean = false,
    val checked: Boolean = false,
    /** What the firmware's answer proves. */
    val proved: Lookalikes.Choice? = null,
)

/**
 * Settles which board is on the cable when its USB name is one two boards share. First from what the app remembers
 * of that very board; failing that by asking the person, and the firmware on the board while they think.
 */
class WhichBoard(private val usb: UsbAccess, private val scope: CoroutineScope, private val settled: (Lookalikes.Answer, UsbBoard) -> Unit) {
    private val _unsure = MutableStateFlow<Unsure?>(null)
    val unsure: StateFlow<Unsure?> = _unsure

    private var considering: Job? = null
    private var considered: String? = null
    private var asking: Job? = null
    @Volatile private var link: UsbSerialLink? = null

    /** Works out what can be said about [board], which nobody has answered for yet; null if there is no such board. */
    @Synchronized
    fun consider(board: UsbBoard?) {
        val question = board?.let { Lookalikes.questionFor(it.productName) }
        if (question == null) { considering?.cancel(); considered = null; _unsure.value = null; return }
        // the same board again: only worth another look if Android has given access to it since
        if (considered == board.path && (considering?.isActive == true || _unsure.value?.recognisable != false || !usb.mayUse(board))) return
        considered = board.path
        considering?.cancel()
        considering = scope.launch(Dispatchers.IO) {
            usb.settle(board)                                       // Android's own question comes first, and brings the access
            val serial = usb.serialOf(board)
            val known = serial?.let { recall(it, question) }
            if (known != null) { _unsure.value = null; settled(known, board) } else _unsure.value = Unsure(board.path, question, serial != null)
        }
    }

    /** Puts the question at once, without waiting for Android's own, because the person wants to flash. */
    @Synchronized
    fun askNow(board: UsbBoard) {
        val question = Lookalikes.questionFor(board.productName) ?: return
        if (_unsure.value?.path == board.path) return
        considering?.cancel()
        considered = board.path
        val serial = usb.serialOf(board)
        val known = serial?.let { recall(it, question) }
        if (known != null) settled(known, board) else _unsure.value = Unsure(board.path, question, serial != null)
    }

    private fun recall(serial: String, q: Lookalikes.Question): Lookalikes.Answer? {
        Lookalikes.settledBy(q, usb.memory.bootloader(serial))?.let { return Lookalikes.Answer(q, it, Lookalikes.By.BOOTLOADER) }
        val word = usb.memory.answer(serial) ?: return null
        return q.choices.firstOrNull { it.fileWord == word }?.let { Lookalikes.Answer(q, it, Lookalikes.By.MEMORY) }
    }

    /** Notes the name a board gives in its bootloader, for when it comes back running firmware. */
    fun learn(boards: List<UsbBoard>) {
        for (b in boards) if (b.nrfState == BootState.BOOTLOADER) b.productName?.let { name -> usb.serialOf(b)?.let { usb.memory.sawBootloader(it, name) } }
    }

    /** Keeps what the person said about [board], or with null forgets it. */
    fun remember(board: UsbBoard?, choice: Lookalikes.Choice?) { board?.let(usb::serialOf)?.let { usb.memory.answered(it, choice?.fileWord) } }

    /** Asks the firmware on the board what it was built for. Only while the question is on the screen, so that nothing else wants the port. */
    @Synchronized
    fun askFirmware(cable: List<UsbBoard>) {
        val u = _unsure.value ?: return
        val board = cable.firstOrNull { it.path == u.path } ?: return
        if (u.checked || u.checking || board.nrfState != BootState.FIRMWARE || !usb.mayUse(board)) return
        _unsure.value = u.copy(checking = true)
        asking = scope.launch(Dispatchers.IO) {
            val hardware = try {
                usb.open(board).use { opened ->
                    link = opened
                    opened.setBaudRate(115200)
                    opened.setDtr(true)
                    when (val running = FirmwareTalk.identify(opened)) {
                        is Running.Conduit -> null
                        is Running.CommandLine -> (running.cli.send("board") as? MeshCli.Reply.Text)?.text
                        is Running.Companion -> running.info.board
                        is Running.Meshtastic -> MeshtasticHardware.modelOf(running.info)
                        Running.Silent -> null
                    }
                }
            } catch (_: Exception) {
                null                                                // answered, unplugged, or not talkative: the person decides
            } finally {
                link = null
            }
            _unsure.update { if (it?.path == u.path) it.copy(checking = false, checked = true, proved = Lookalikes.settledByFirmware(u.question, hardware)) else it }
        }
    }

    /** Stops asking the firmware and lets go of the port. */
    fun stopAsking() { try { link?.close() } catch (_: Exception) {} }

    /** Returns once nothing here is using the port. */
    suspend fun letGo() { stopAsking(); asking?.join() }
}
