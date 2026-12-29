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
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.GeoSpot
import org.mobilemeshflasher.core.conduit.ConduitBoard
import org.mobilemeshflasher.core.conduit.ConduitInfo
import org.mobilemeshflasher.core.conduit.ConduitNode
import org.mobilemeshflasher.core.conduit.ConduitPreset
import org.mobilemeshflasher.core.conduit.ConduitSetup
import org.mobilemeshflasher.core.conduit.ConduitWifi
import org.mobilemeshflasher.core.meshcore.MeshCoreFields

data class ConduitState(
    val busy: Boolean = false,
    val status: String = "",
    val failed: Boolean = false,
    val connected: Boolean = false,
    val info: ConduitInfo? = null,
    val publicKey: String? = null,
    /** What MeshOMatic says of the board; null offline, or for a board not in its list. */
    val board: ConduitBoard? = null,
    val presets: List<ConduitPreset> = emptyList(),
    /** Nobody has set it up: it has no region yet. */
    val isNew: Boolean = false,
    /** As it was read, and as the form has it. */
    val held: ConduitSetup = ConduitSetup(),
    val form: ConduitSetup = ConduitSetup(),
    /** It had been set up before this app did, so it may have been claimed as well. */
    val setUpBefore: Boolean = false,
    /** The code to claim it with, once the board has told it. */
    val code: String? = null,
    /** Its address on the Wi-Fi, once it has been seen there. */
    val address: String? = null,
    /** It is set up and online: what is left is to claim it on the site. */
    val ready: Boolean = false,
) {
    val changed: Boolean get() = form != held
    val place: GeoSpot? get() { return GeoSpot.of(form.latitude.toDoubleOrNull() ?: return null, form.longitude.toDoubleOrNull() ?: return null) }
}

/** Sets up a MeshOMatic Conduit over USB, up to where its owner claims it on the site. */
class ConduitViewModel(app: Application) : AndroidViewModel(app) {
    private val app = app as App
    private val usb = this.app.usb
    private val flasher = this.app.flasher
    private val memory = NodeMemory(app)
    private val _state = MutableStateFlow(ConduitState())
    val state: StateFlow<ConduitState> = _state
    val log = LogBook(200)

    private var link: UsbSerialLink? = null
    private var path: String? = null
    private var talk: ConduitNode? = null
    private var work: Job? = null

    init {
        viewModelScope.launch {
            flasher.cable.collect { boards -> if (path != null && !_state.value.busy && boards.none { it.path == path }) { close(); if (!_state.value.ready) status("The board was unplugged.", failed = true) } }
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
                log.add("FAILED: ${e.message ?: e.javaClass.simpleName}")
                if (e !is FlashException) close()
                status(if (e is FlashException) e.message!! else "The connection was lost (${e.message ?: "the board went away"}). Connect again to continue.", failed = true)
            } finally {
                keepCode()
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Shows the code the board has said, now or in the past hour, and remembers it: it says it only once. */
    private fun keepCode() {
        val key = _state.value.publicKey
        val said = talk?.code
        if (said != null && key != null) memory.pairingCode(key, said)
        _state.update { it.copy(code = said ?: key?.let(memory::pairingCode)) }
    }

    private fun close() { link?.close(); link = null; talk = null; path = null; _state.update { it.copy(connected = false) } }

    /** Lets go of the board and forgets it, for when the screen is left. */
    fun release() { if (_state.value.busy) work?.cancel(); close(); _state.value = ConduitState() }

    fun edit(change: (ConduitSetup) -> ConduitSetup) = _state.update { it.copy(form = change(it.form)) }
    fun setPlace(spot: GeoSpot) = edit { it.copy(latitude = spot.latText, longitude = spot.lonText) }

    /** Takes a preset, with the share of the time the region allows a node to transmit. */
    fun choose(p: ConduitPreset) = edit { it.copy(radio = MeshCoreFields.normaliseRadio(p.radio), dutyPercent = p.dutyPercent) }

    fun connect() = run("Connecting…") { open("Waiting for the Conduit. One that was just installed takes up to a minute to start…"); look() }

    private suspend fun open(waiting: String): ConduitInfo {
        close()
        usb.await(15_000) { it.nrfState != BootState.BOOTLOADER && !it.showsDrive }
        val (opened, board) = usb.openForText()
        link = opened; path = board.path
        val node = ConduitNode(opened)
        status(waiting)
        val info = node.await(75_000)
        if (info == null) { close(); throw FlashException("No Conduit answered. If the board shows something on its screen, tap Connect to try again. If its screen stays dark, press its RESET button once.") }
        talk = node
        _state.update { it.copy(connected = true, info = info) }
        info.fault?.let { log.add("It reports: $it") }
        return info
    }

    /** Reads what it holds, and what the site says about its board. */
    private fun look() {
        val node = talk!!
        status("Reading its settings…")
        val held = node.read()
        val known = try { app.downloads.conduits().ofHardware(_state.value.info?.hardware) } catch (_: Exception) { null }         // offline: it can be set up without
        val presets = try { app.downloads.conduitPresets() } catch (_: Exception) { emptyList() }
        val isNew = held.region.isEmpty()
        // a new one starts from what MeshOMatic suggests for its board, and is asked for a preset: the one it has means nothing yet
        val form = if (isNew) held.copy(radio = "", power = known?.startPower ?: held.power) else held
        _state.update { it.copy(held = held, form = form, isNew = isNew, setUpBefore = !isNew, board = known, presets = presets, publicKey = node.publicKey()) }
        keepCode()
        log.add("Conduit ${_state.value.info?.version}, built for ${_state.value.info?.hardware}. ${if (isNew) "It has not been set up yet." else "It has been set up before."}")
        status("Connected")
    }

    fun write() = run("Writing…") {
        val s = _state.value
        val node = talk ?: throw FlashException("Not connected.")
        s.form.problem(s.board)?.let { throw FlashException(it) }
        node.write(s.form, System.currentTimeMillis() / 1000) { status("$it…") }
        log.add("Settings written and read back.")
        status("Joining the Wi-Fi. That can take it a minute…")
        node.join(s.form)
        when (val w = node.awaitWifi()) {
            is ConduitWifi.Refused -> throw FlashException("${w.why} Everything else is written: correct it below and write again.")
            ConduitWifi.Trying -> throw FlashException("It has not joined the Wi-Fi within 45 seconds. Everything else is written. Check the name and the password, and that the network is a 2.4\u00A0GHz one; then write again.")
            is ConduitWifi.Joined -> log.add("Joined the Wi-Fi.")
        }
        keepCode()
        // a fresh start, so that everything comes up together with the settings it now has
        status("Restarting it…")
        node.restart()
        delay(1500)
        open("Restarting it…")
        status("Waiting for it to be back on the Wi-Fi…")
        val back = talk!!.awaitWifi(60_000) as? ConduitWifi.Joined ?: throw FlashException("It joined the Wi-Fi before, but has not come back to it after the restart. Give it a minute, then tap Connect.")
        val held = talk!!.read()
        keepCode()
        _state.value.let { now -> if (now.publicKey != null && now.code != null) memory.pairingCode(now.publicKey, now.code) }      // the hour starts again when it does
        _state.update { it.copy(held = held, form = held, isNew = false, address = back.address, ready = true) }
        log.add("Set up, restarted, and back on the Wi-Fi.")
        status("Set up and online")
    }

    /** Back to the settings, from the page about claiming. */
    fun again() = _state.update { it.copy(ready = false) }

    override fun onCleared() = close()
}
