package org.mobilemeshflasher.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardGuide
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.esp.EspChip
import org.mobilemeshflasher.core.esp.EspRomLoader
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware
import org.mobilemeshflasher.core.meshtastic.MeshtasticInfo
import org.mobilemeshflasher.core.meshtastic.MeshtasticSerial

data class IdentifyState(
    val busy: Boolean = false,
    val status: String = "",
    /** What is on the cable, one line per device. */
    val devices: List<String> = emptyList(),
    val family: ChipFamily? = null,
    /** What reading the chip found, in words; null until it has been read. */
    val chipFound: String? = null,
    val candidates: List<BoardGuide.Candidate> = emptyList(),
    /** nRF52: the boards that announce the name this one does. */
    val sameName: List<Board> = emptyList(),
    val usbName: String? = null,
    /** What the firmware on the board says it is, if it was asked and answered. */
    val firmwareSays: String? = null,
    /** The boards Meshtastic firmware on the board named, if it did; MeshCore's answer is a name in words only. */
    val firmwareBoards: List<Board> = emptyList(),
)

/** Finds out what can be found out about the board on the cable, without writing to it. */
class IdentifyViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(IdentifyState())
    val state: StateFlow<IdentifyState> = _state
    private val usb = UsbAccess(app)

    fun look() {
        val boards = usb.boards()
        val family = boards.mapNotNull { usb.certainFamily(it) }.distinct().singleOrNull()
        val nrf = boards.firstOrNull { usb.familyOf(it) == ChipFamily.NRF52840 }
        _state.update {
            it.copy(
                devices = boards.map { d -> usb.describe(d) }, family = family,
                usbName = nrf?.productName, sameName = if (family == ChipFamily.NRF52840) Boards.announcing(nrf?.productName) else emptyList(),
            )
        }
    }

    private fun run(what: String, work: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, status = what) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                work()
            } catch (e: Exception) {
                _state.update { it.copy(status = "Could not do that: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Shows the boards that fit a chip the user names, or one a debug build pretends to have read. */
    fun showFor(chip: EspChip, flashMb: Int?, usbId: Long?, readFromBoard: Boolean) {
        val flash = flashMb?.let { "$it MB of flash" } ?: "a flash size that was not read"
        val port = if (usbId != null) ", on ${BoardGuide.usbKind(usbId)}" else ""
        _state.update {
            it.copy(
                chipFound = (if (readFromBoard) "The board has " else "Showing boards with ") + "an ${chip.label} and $flash$port.",
                candidates = BoardGuide.espCandidates(chip, flashMb, usbId), family = ChipFamily.ESP32,
            )
        }
    }

    /** Puts an ESP32 board in its ROM bootloader, reads the chip and flash size, and restarts it. Nothing is written. */
    fun readChip() = run("Reading the chip…") {
        val device = usb.findEsp() ?: throw FlashException("no ESP32 board found on USB. If it is plugged in, hold BOOT and tap RESET, then try again")
        val id = usb.open(device).use { link ->
            link.setBaudRate(115200)
            EspRomLoader(link, nativeUsb = usb.isEspNativeUsb(device), log = {}).identify()
        }
        val usbId = (device.vendorId.toLong() shl 16) or device.productId.toLong()
        showFor(id.chip, id.flashBytes?.let { (it shr 20).toInt() }, usbId, readFromBoard = true)
        _state.update { it.copy(status = "Read. The board has restarted into its firmware.") }
    }

    /**
     * Asks the firmware on the board what it was built for: first a MeshCore command line, and if there is
     * none, Meshtastic. Neither request changes anything on the node. Meshtastic is only tried when no
     * command line answered, because its request would be left sitting in a command line's input.
     */
    fun askFirmware() = run("Asking the firmware…") {
        val (link, _) = usb.openForText()
        var meshtastic: MeshtasticInfo? = null
        val answer = link.use {
            val cli = MeshCli(it)
            if (cli.isPresent()) listOfNotNull((cli.send("board") as? MeshCli.Reply.Text)?.text, (cli.send("ver") as? MeshCli.Reply.Text)?.text)
            else { meshtastic = MeshtasticSerial(it).ask(); null }
        }
        val told = meshtastic
        when {
            told != null -> showMeshtastic(told)
            answer.isNullOrEmpty() -> _state.update {
                it.copy(firmwareSays = null, firmwareBoards = emptyList(), status = "The firmware did not answer. MeshCore companion firmware has nothing to ask on USB, and a board that has just restarted needs a few seconds: try once more.")
            }
            else -> _state.update {
                it.copy(firmwareSays = "The firmware says it was built for “${answer.first()}”" + (answer.getOrNull(1)?.let { v -> " ($v)" } ?: "") + ". That is what was installed on the board, which is right unless someone flashed the wrong firmware before.",
                    firmwareBoards = emptyList(), status = "The firmware answered.")
            }
        }
    }

    /** Shows what Meshtastic firmware reported; also how a debug build pretends a node answered. */
    fun showMeshtastic(told: MeshtasticInfo) {
        _state.update { it.copy(firmwareSays = MeshtasticHardware.describe(told), firmwareBoards = MeshtasticHardware.find(told).boards, status = "The firmware answered.") }
    }
}
