package org.mobilemeshflasher.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.meshcore.ConfigField
import org.mobilemeshflasher.core.meshcore.FieldKind
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.NodeInfo
import org.mobilemeshflasher.core.meshcore.Reading
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ConfigState(
    val connected: Boolean = false,
    val busy: Boolean = false,
    val progress: Int = 0,
    val status: String = "Not connected",
    val info: NodeInfo? = null,
    val fields: List<ConfigField> = emptyList(),
    val readings: Map<String, Reading> = emptyMap(),
    /** Goes up each time the settings are read afresh, telling the screen to rebuild its form. */
    val generation: Int = 0,
    val log: String = "",
    /** The node's private key, held only while the screen shows it; never logged or saved. */
    val revealedKey: String? = null,
    /** The public key a node reported after its key was changed, until the screen has shown it. */
    val newPublicKey: String? = null,
)

/** Owns the connection to a MeshCore node's command line and everything read from it. */
class ConfigViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(ConfigState())
    val state: StateFlow<ConfigState> = _state
    private val usb = UsbAccess(app)
    private var link: TextLink? = null

    /** Debug builds only: talk to a pretend repeater instead of a board on USB. */
    var simulate = false
    private var config: NodeConfig? = null
    private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(message: String) {
        val line = clockFormat.format(Date()) + "  " + message
        _state.update { s -> s.copy(log = (s.log.lines().filter { it.isNotEmpty() } + line).takeLast(300).joinToString("\n")) }
    }

    private fun status(message: String) = _state.update { it.copy(status = message) }

    /** Runs [work] off the main thread, one piece at a time, turning any failure into a status line. */
    private fun run(what: String, work: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, progress = 0, status = what) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                work()
            } catch (e: FlashException) {
                log("FAILED: ${e.message}")
                status(e.message ?: "Failed")
            } catch (e: Exception) {
                log("FAILED: ${e.message ?: e.javaClass.simpleName}")
                closeLink()
                status("Connection lost (${e.message ?: "the board went away"}). Reconnect to continue.")
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun closeLink() {
        link?.close()
        link = null
        config = null
        _state.update { it.copy(connected = false) }
    }

    fun connect() = run("Connecting…") {
        closeLink()
        val (opened, description) = if (simulate) SimulatedTextLink() to "simulated repeater (no board involved)" else usb.openForText()
        link = opened
        log("Board: $description")
        val cli = MeshCli(opened)
        if (!cli.isPresent()) {
            closeLink()
            throw FlashException("The board is connected but no MeshCore command line answered. Companion firmware has none over USB; repeater, room server and sensor firmware do. If the board has just restarted, wait a few seconds and try again.")
        }
        val node = NodeConfig(cli)
        config = node
        status("Reading settings…")
        val info = node.info()
        val fields = MeshCoreFields.forRole(info.role)
        val readings = node.readAll(fields) { p -> _state.update { it.copy(progress = p) } }
        _state.update { it.copy(connected = true, info = info, fields = fields, readings = readings, generation = it.generation + 1) }
        log("Read ${readings.count { it.value is Reading.Value }} settings from ${info.roleText ?: "node"} ${info.firmware ?: ""}".trim())
        status("Connected. Settings read from the node.")
    }

    fun write(changes: List<Pair<ConfigField, String>>, restart: Boolean) = run("Writing ${changes.size} setting(s)…") {
        val node = config ?: throw FlashException("Not connected.")
        val results = node.write(changes) { p -> _state.update { it.copy(progress = p) } }
        for (r in results) {
            val shown = if (r.field.kind == FieldKind.SECRET) "(hidden)" else "“${r.value}”"
            log("${if (r.ok) "✓" else "✗"} ${r.field.label} = $shown: ${if (r.field.kind == FieldKind.SECRET && r.ok) "accepted" else r.message}")
        }
        val failed = results.count { !it.ok }
        val needsRestart = results.any { it.ok && it.field.rebootToApply }
        if (restart && failed == 0) {
            node.reboot()
            log("Node restarting.")
            closeLink()
            status("Written. The node is restarting; wait about 5 seconds, then connect again to check.")
            return@run
        }
        val fields = _state.value.fields
        val readings = node.readAll(fields) { p -> _state.update { it.copy(progress = p) } }
        _state.update { it.copy(readings = readings, generation = it.generation + 1) }
        status(when {
            failed > 0 -> "$failed setting(s) were refused by the node; see the log. The form shows what the node now holds."
            needsRestart -> "Written. The radio change takes effect after the node restarts."
            else -> "Written and read back."
        })
    }

    fun setClock() = run("Setting the node's clock…") {
        val node = config ?: throw FlashException("Not connected.")
        val answer = node.setClock(System.currentTimeMillis() / 1000)
        log("Clock: ${answer ?: "no answer"}")
        status(answer ?: "The node did not answer.")
    }

    fun advert() = run("Sending an advert…") {
        val node = config ?: throw FlashException("Not connected.")
        val answer = node.advert()
        log("Advert: ${answer ?: "no answer"}")
        status(answer ?: "The node did not answer.")
    }

    /** Gives the node the private key [key]. The key itself never reaches the log. */
    fun setIdentityKey(key: String) = run("Changing the node's identity key…") {
        val node = config ?: throw FlashException("Not connected.")
        val public = node.setPrivateKey(key)
        log("Identity key changed. New public key: $public (takes effect when the node restarts)")
        _state.update { it.copy(newPublicKey = public) }
        status("Identity key changed. Restart the node for it to take effect.")
    }

    fun revealIdentityKey() = run("Reading the node's identity key…") {
        val node = config ?: throw FlashException("Not connected.")
        val key = node.privateKey() ?: throw FlashException("The node did not give its private key. Older firmware cannot.")
        log("Identity key read and shown on screen (not written here).")
        _state.update { it.copy(revealedKey = key) }
        status("Identity key shown.")
    }

    /** Called once the screen has shown a key or a new public key, so neither lingers. */
    fun keyShown() = _state.update { it.copy(revealedKey = null, newPublicKey = null) }

    fun restart() = run("Restarting the node…") {
        val node = config ?: throw FlashException("Not connected.")
        node.reboot()
        delay(300)
        log("Node restarting.")
        closeLink()
        status("The node is restarting; wait about 5 seconds, then connect again.")
    }

    override fun onCleared() = closeLink()
}
