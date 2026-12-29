package org.mobilemeshflasher.app.node

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.App
import org.mobilemeshflasher.app.flash.LogBook
import org.mobilemeshflasher.app.usb.UsbSerialLink
import org.mobilemeshflasher.app.usb.asLost
import org.mobilemeshflasher.app.usb.forLog
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.meshtastic.MeshtasticConnection
import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware
import org.mobilemeshflasher.core.meshtastic.MeshtasticNode
import org.mobilemeshflasher.core.meshtastic.MeshtasticSettings
import org.mobilemeshflasher.core.meshtastic.Reporting
import org.mobilemeshflasher.core.meshtastic.ReportingChange

data class ReportingState(
    val busy: Boolean = false,
    val status: String = "",
    val failed: Boolean = false,
    /** The node as it was last read; null before that. */
    val node: MeshtasticSettings? = null,
    val connected: Boolean = false,
    val connection: MeshtasticConnection? = null,
    /** The form: what the node holds, with whatever has been changed in it. */
    val form: Reporting = Reporting(),
) {
    val changes: List<ReportingChange> get() = node?.changes(form).orEmpty()
}

/** Has a Meshtastic node pass on what it hears to an MQTT server: owns the connection to it and the form. */
class ReportingViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = (app as App).usb
    private val flasher = (app as App).flasher
    private val _state = MutableStateFlow(ReportingState())
    val state: StateFlow<ReportingState> = _state
    val log = LogBook(200)

    private var link: UsbSerialLink? = null
    private var path: String? = null
    private var talk: MeshtasticNode? = null
    private var work: Job? = null

    init {
        viewModelScope.launch {
            flasher.cable.collect { boards -> if (path != null && !_state.value.busy && boards.none { it.path == path }) { close(); status("The board was unplugged.", failed = true) } }
        }
    }

    private fun status(text: String, failed: Boolean = false) = _state.update { it.copy(status = text, failed = failed) }

    private fun run(what: String, body: suspend () -> Unit) {
        if (_state.value.busy || flasher.isRunning) return
        _state.update { it.copy(busy = true, status = what, failed = false) }
        work = viewModelScope.launch(Dispatchers.IO) {
            try {
                body()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                log.add("FAILED: ${if (e is FlashException) e.message else e.forLog()}")
                if (e !is FlashException) close()
                status(if (e is FlashException) e.message!! else "The connection was lost: ${e.asLost()}. Connect again to continue.", failed = true)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun close() { talk?.goodbye(); link?.close(); link = null; talk = null; path = null; _state.update { it.copy(connected = false, connection = null) } }

    /** Lets go of the board and forgets it, for when the screen is left. */
    fun release() { if (_state.value.busy) work?.cancel(); close(); _state.value = ReportingState() }

    fun edit(change: (Reporting) -> Reporting) = _state.update { it.copy(form = change(it.form)) }
    fun undo() = _state.update { s -> s.node?.let { s.copy(form = it.reporting) } ?: s }

    fun connect() = run("Connecting…") { read(tries = 2); status("Connected") }

    /** Reads the node, asking [tries] times: one that is starting takes no notice at first. */
    private suspend fun read(tries: Int) {
        close()
        usb.await(10_000) { it.nrfState != BootState.BOOTLOADER && !it.showsDrive }
        val (opened, board) = usb.openForText()
        link = opened; path = board.path
        log.add("Board: $board")
        val node = MeshtasticNode(opened)
        status("Reading its settings…")
        var got: MeshtasticSettings? = null
        for (i in 1..tries) { got = node.read(); if (got != null) break }
        if (got == null) { close(); throw FlashException("No Meshtastic firmware answered. If the board has only just started, wait a few seconds and try again. This screen is for boards that run Meshtastic.") }
        talk = node
        flasher.boardSaid(MeshtasticHardware.find(got.info).boards.firstOrNull()?.label, MeshtasticHardware.find(got.info).boards)
        val connection = if (got.hasInternet) node.connection(got.number) else null
        // a node without a connection of its own can only report through a phone, so that is what the form starts from
        _state.update { it.copy(connected = true, node = got, form = got.reporting, connection = connection) }
        log.add("Read a Meshtastic ${got.info.firmwareVersion} node. Reporting is ${if (got.reporting.on) "on" else "off"}.")
    }

    /** Asks again how its connection is doing: joining the Wi-Fi and the server takes a node a little while. */
    fun check() = run("Asking about its connection…") {
        val n = _state.value.node ?: throw FlashException("Not connected.")
        val now = talk?.connection(n.number) ?: throw FlashException("The node did not say how its connection is doing.")
        _state.update { it.copy(connection = now) }
        status("Connected")
    }

    fun write() = run("Writing…") {
        val s = _state.value
        val node = s.node ?: throw FlashException("Not connected.")
        val t = talk ?: throw FlashException("Not connected.")
        val wanted = s.form
        wanted.problem()?.let { throw FlashException(it) }
        if (node.managed) throw FlashException("This node is managed: whoever runs it has switched off changing its settings over USB.")
        val changes = node.changes(wanted)
        t.send(node.number, node.messages(wanted))
        // names of networks and servers say where a node is, so the log only says what was changed
        log.add("Sent: ${changes.joinToString(", ") { it.label }}.")
        status("Saved. The node is restarting, which takes it about half a minute…")
        delay(RESTART_MS)
        try {
            read(tries = 5)
        } catch (e: FlashException) {
            throw FlashException("The settings were sent, but the node could not be read again: ${e.message}")
        }
        val left = _state.value.node!!.missing(wanted)
        if (left.isNotEmpty()) {
            _state.update { it.copy(form = wanted) }
            throw FlashException("The node did not take all of it. Still as before: ${left.joinToString(", ") { it.label.lowercase() }}.")
        }
        log.add("Read back: the node has all of it.")
        status("Written and read back")
    }

    override fun onCleared() = close()

    private companion object {
        /** A node restarts seven seconds after it has saved (DEFAULT_REBOOT_SECONDS in its source); reading it before that would tell nothing. */
        const val RESTART_MS = 10_000L
    }
}
