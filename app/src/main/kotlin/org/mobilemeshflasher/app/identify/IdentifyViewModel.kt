package org.mobilemeshflasher.app.identify

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.App
import org.mobilemeshflasher.app.flash.EspConnector
import org.mobilemeshflasher.app.usb.FirmwareTalk
import org.mobilemeshflasher.app.usb.Running
import org.mobilemeshflasher.app.usb.asLost
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardGuide
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.UsbBoard
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.esp.EspChip
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware

/** What the firmware on the board said it is. */
class FirmwareAnswer(val text: String, /** Its own word for the board. */ val name: String?, /** The boards it names, when its words match any. */ val boards: List<Board>)

data class IdentifyState(
    val busy: String? = null,
    val trouble: String? = null,
    val devices: List<UsbBoard> = emptyList(),
    /** What the chip turned out to be, in words; null until it has been read or picked. */
    val chip: String? = null,
    val chipPicked: EspChip? = null,
    val candidates: List<BoardGuide.Candidate> = emptyList(),
    val firmware: FirmwareAnswer? = null,
    // what the person has answered
    val maker: String? = null,
    val seen: BoardGuide.Seen = BoardGuide.Seen(),
) {
    val family: ChipFamily? get() = if (chip != null) ChipFamily.ESP32 else devices.mapNotNull { it.certainFamily }.distinct().singleOrNull()
    /** The boards that announce the name this one does: all nRF52 boards do, and a few ESP32 ones. */
    val sameName: List<Board> get() = when (family) {
        ChipFamily.NRF52840 -> Boards.sharingNameWith(devices.firstOrNull { it.family == ChipFamily.NRF52840 }?.productName)
        else -> devices.flatMap { Boards.detectEsp32(it.productName) }.distinct()
    }
}

/** Finds out what can be found out about the board on the cable, without writing to it. */
class IdentifyViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = (app as App).usb
    private val flasher = (app as App).flasher
    private val _state = MutableStateFlow(IdentifyState())
    val state: StateFlow<IdentifyState> = _state

    init {
        viewModelScope.launch {
            flasher.cable.collect { boards ->
                _state.update { s ->
                    if (s.busy != null) return@update s.copy(devices = boards)
                    // a different board on the cable is a new question; the same one restarting is not
                    val same = boards.isEmpty() || s.devices.isEmpty() || boards.any { b -> s.devices.any { it.usbId == b.usbId } }
                    if (same) s.copy(devices = boards) else IdentifyState(devices = boards)
                }
            }
        }
    }

    fun answer(change: (IdentifyState) -> IdentifyState) = _state.update(change)

    fun startAgain() = _state.update { IdentifyState(devices = it.devices) }

    private fun run(what: String, body: suspend () -> Unit) {
        if (_state.value.busy != null || flasher.isRunning) return
        _state.update { it.copy(busy = what, trouble = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                body()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(trouble = if (e is FlashException) e.message else "The connection was lost: ${e.asLost()}. Try again.") }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    /** Shows the boards that fit a chip the person names, for when the board is not to hand or will not answer. */
    fun pickChip(chip: EspChip?) = _state.update {
        if (chip == null) it.copy(chip = null, chipPicked = null, candidates = emptyList())
        else it.copy(chip = "Boards with an ${chip.label}", chipPicked = chip, candidates = BoardGuide.espCandidates(chip, null, null), trouble = null)
    }

    /** Puts an ESP32 board in its ROM bootloader, reads the chip and flash size, and restarts it. Nothing is written. */
    fun readChip() = run("Reading the chip…") {
        EspConnector(usb) {}.connect().use { session ->
            val id = session.loader.identify()
            usb.restarted(session.board.path)
            val flashMb = id.flashBytes?.let { (it shr 20).toInt() }
            // a board that had to restart into its bootloader shows the chip's port now, not the one it is known by
            val usbId = session.board.usbId
            _state.update {
                it.copy(chip = "${id.chip.label}, ${flashMb?.let { mb -> "$mb MB of flash" } ?: "flash size not recognised"}, on ${BoardGuide.usbKind(usbId)}",
                    chipPicked = null, candidates = BoardGuide.espCandidates(id.chip, flashMb, usbId))
            }
        }
    }

    /** Asks the firmware on the board what it was built for. Nothing on the node changes. */
    fun askFirmware() = run("Asking the firmware…") {
        val (link, board) = usb.openForText()
        val said = link.use {
            when (val running = FirmwareTalk.identifyOrWake(usb, it, board, restarted = false) {}) {
                is Running.CommandLine -> {
                    val builtFor = (running.cli.send("board") as? MeshCli.Reply.Text)?.text
                    val version = (running.cli.send("ver") as? MeshCli.Reply.Text)?.text
                    meshCore("MeshCore", builtFor, version)
                }
                is Running.Companion -> meshCore("MeshCore companion firmware", running.info.board, running.info.version)
                is Running.Meshtastic -> MeshtasticHardware.find(running.info).boards.let { FirmwareAnswer(MeshtasticHardware.describe(running.info), it.firstOrNull()?.label, it) }
                is Running.Conduit -> (running.cli.send("board") as? MeshCli.Reply.Text)?.text.let { words -> FirmwareAnswer("The board is a MeshOMatic Conduit, built for “${running.hardware}”.", words, Boards.named(words)) }
                Running.Silent -> null
            }
        }
        if (said != null) flasher.boardSaid(said.name, said.boards)
        _state.update {
            if (said != null) it.copy(firmware = said)
            else it.copy(firmware = null, trouble = "The firmware did not answer. MeshCore companions built for Bluetooth or Wi-Fi do not listen on USB, and a board that has only just restarted needs a few seconds: try once more.")
        }
    }

    private fun meshCore(what: String, board: String?, version: String?) = FirmwareAnswer(
        "The board is running $what${version?.let { " $it" } ?: ""}, built for “${board ?: "an unnamed board"}”.", board, Boards.named(board),
    )
}
