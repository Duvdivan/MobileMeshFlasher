package org.mobilemeshflasher.app.node

import android.app.Application
import android.net.Uri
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
import org.mobilemeshflasher.app.usb.FirmwareTalk
import org.mobilemeshflasher.app.usb.Running
import org.mobilemeshflasher.app.usb.UsbSerialLink
import org.mobilemeshflasher.app.usb.asLost
import org.mobilemeshflasher.app.usb.forLog
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.GeoSpot
import org.mobilemeshflasher.core.conduit.ConduitNode
import org.mobilemeshflasher.core.meshcore.ConfigField
import org.mobilemeshflasher.core.meshcore.ConfigFile
import org.mobilemeshflasher.core.meshcore.FieldKind
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NewNode
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.NodeInfo
import org.mobilemeshflasher.core.meshcore.ObserverFields
import org.mobilemeshflasher.core.meshcore.ObserverStatus
import org.mobilemeshflasher.core.meshcore.PathHash
import org.mobilemeshflasher.core.meshcore.PowerFields
import org.mobilemeshflasher.core.meshcore.Reading
import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Something to put in front of the person once, with a title. */
class Notice(val title: String, val text: String)

data class NodeState(
    val connected: Boolean = false,
    val busy: Boolean = false,
    /** What is going on, or how the last thing went. */
    val status: String = "",
    val failed: Boolean = false,
    /** 0 to 1 while settings are read or written, else null. */
    val progress: Float? = null,
    val info: NodeInfo? = null,
    val fields: List<ConfigField> = emptyList(),
    val readings: Map<String, Reading> = emptyMap(),
    /** How its Wi-Fi and brokers are doing, for observer firmware; null for any other. */
    val observer: ObserverStatus? = null,
    /** What has been typed or loaded and not yet written, by setting. Kept here so that turning the phone loses nothing. */
    val edits: Map<String, String> = emptyMap(),
    val advisePathHash: Boolean = false,
    /** Nobody has set this node up yet: it still has the name it started with. */
    val isNew: Boolean = false,
    /** Whether to ask a new node's owner about its radio settings, which comes before anything else. */
    val askPreset: Boolean = false,
    /** The admin password is still the one every node starts with, as far as the app knows. */
    val firstPassword: Boolean = false,
    val notice: Notice? = null,
    /** The node's private key, held only while the screen shows it; never logged or saved. */
    val revealedKey: String? = null,
    /** What answered is a Meshtastic node, for which there is a screen of its own. */
    val isMeshtastic: Boolean = false,
    /** What answered is a MeshOMatic Conduit. This screen has its settings as a repeater; the rest of it has a screen of its own, which comes first. */
    val isConduit: Boolean = false,
    /** The public key a node reported after its key was changed, until the screen has shown it. */
    val newPublicKey: String? = null,
) {
    /** The value a setting shows: what was typed, else what the node holds. */
    fun shown(field: ConfigField): String = edits[field.key] ?: held(field).orEmpty()
    fun held(field: ConfigField): String? = (readings[field.key] as? Reading.Value)?.value
    /** What the node adds about how the setting is working out at the moment. */
    fun now(field: ConfigField): String? = (readings[field.key] as? Reading.Value)?.now
    /** Where the node is set to be; null if it has been given no place. */
    val place: GeoSpot? get() {
        val (lat, lon) = listOf("lat", "lon").map { (edits[it] ?: (readings[it] as? Reading.Value)?.value)?.toDoubleOrNull() ?: return null }
        return if (lat == 0.0 && lon == 0.0) null else GeoSpot.of(lat, lon)
    }
    /** The settings worth showing: those this firmware has, less the ones that do nothing as things are set. */
    val shownFields: List<ConfigField> get() = fields.filter { f -> readings[f.key] != Reading.Unsupported && MeshCoreFields.matters(f.key) { edits[it] ?: (readings[it] as? Reading.Value)?.value } }
    val changes: List<Pair<ConfigField, String>> get() = NodeConfig.changesBetween(edits, readings, fields)
}

/** Owns the connection to a MeshCore node's command line and everything read from it. */
class NodeViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = (app as App).usb
    private val flasher = (app as App).flasher
    private val memory = NodeMemory(app)
    private val _state = MutableStateFlow(NodeState())
    val state: StateFlow<NodeState> = _state
    val log = LogBook(300)
    /** The search for a key with a start the person chose. It needs no node. */
    val keys = KeySearch(viewModelScope)

    private var link: UsbSerialLink? = null
    private var path: String? = null
    private var config: NodeConfig? = null
    private var work: Job? = null
    /** The nodes already advised about their path hash, so each is asked about once and not after every write. */
    private val advised = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            flasher.cable.collect { boards ->
                if (path != null && !_state.value.busy && boards.none { it.path == path }) {
                    disconnect(if (_state.value.changes.isEmpty()) "The board was unplugged." else "The board was unplugged. What you typed is kept: plug it back in and connect.", failed = true)
                }
            }
        }
    }

    private fun status(text: String, failed: Boolean = false) = _state.update { it.copy(status = text, failed = failed) }
    private fun progress(percent: Int) = _state.update { it.copy(progress = percent / 100f) }

    /** Runs [body] off the main thread, one piece at a time, turning any failure into a status line. */
    private fun run(what: String, body: suspend () -> Unit) {
        if (_state.value.busy || flasher.isRunning) return
        _state.update { it.copy(busy = true, progress = null, status = what, failed = false) }
        work = viewModelScope.launch(Dispatchers.IO) {
            try {
                body()
            } catch (e: CancellationException) {
                throw e
            } catch (e: FlashException) {
                ensureActive()
                log.add("FAILED: ${e.message}")
                status(e.message ?: "It did not work.", failed = true)
            } catch (e: Exception) {
                ensureActive()                 // the port was closed because the screen was left: nothing to report
                log.add("FAILED: ${e.forLog()}")
                closeLink()
                status("The connection was lost: ${e.asLost()}. Connect again to continue.", failed = true)
            } finally {
                _state.update { it.copy(busy = false, progress = null) }
            }
        }
    }

    private fun closeLink() {
        link?.close()
        link = null; path = null; config = null
        _state.update { it.copy(connected = false) }
    }

    private fun disconnect(why: String, failed: Boolean = false) {
        closeLink()
        status(why, failed)
    }

    /** Lets go of the board and forgets it, for when the screen is left. */
    fun release() {
        keys.stop(); keys.forget()
        if (_state.value.busy) work?.cancel()
        closeLink()
        _state.update { NodeState() }
    }

    // ---- connecting and reading --------------------------------------------------------------------------

    fun connect() = run("Connecting…") { read(keepEdits = false) }

    /** [restarted]: the node was just told to restart, so it is known to be a MeshCore one and is given time. */
    private suspend fun read(keepEdits: Boolean, restarted: Boolean = false) {
        closeLink()
        if (usb.boards().none { it.nrfState != BootState.BOOTLOADER }) {
            status("Waiting for the board…")
            usb.await(10_000) { it.nrfState != BootState.BOOTLOADER && !it.showsDrive }?.let { delay(1500) }
        }
        val (opened, board) = usb.openForText()
        link = opened
        path = board.path
        log.add("Board: $board")
        status(if (restarted) "The node is starting. That can take it half a minute…" else "Waiting for the node to answer…")
        val running = FirmwareTalk.identifyOrWake(usb, opened, board, restarted, log::add)
        val isConduit = running is Running.Conduit || restarted && _state.value.isConduit             // after a restart it is known already, and not asked again
        val cli = when (running) {
            is Running.CommandLine -> running.cli
            is Running.Conduit -> running.cli.takeIf { ConduitNode.regionIn((it.get("mqtt.iata") as? MeshCli.Setting.Value)?.value).isNotEmpty() }
            else -> null
        }
        if (cli == null) {
            closeLink()
            _state.update { it.copy(isMeshtastic = running is Running.Meshtastic, isConduit = running is Running.Conduit) }
            throw FlashException(when (running) {
                is Running.Companion -> "This board is running MeshCore companion firmware (${listOfNotNull(running.info.board, running.info.version).joinToString(", ")}). Companions are set up from the MeshCore app; this screen is for repeaters, room servers and sensors."
                is Running.Conduit -> "This board is a MeshOMatic Conduit that has yet to be set up. That comes first: its region, its name and its Wi-Fi. Its settings as a repeater are here afterwards."
                is Running.Meshtastic -> "${MeshtasticHardware.describe(running.info)} This screen is for MeshCore repeaters, room servers and sensors. A Meshtastic node is set up from the Meshtastic app, except that this app can have it report to a map."
                else -> if (restarted) "The board is back on the cable, but its command line has not answered yet. Some nodes take a while to start: tap Connect in a moment." else "The board is connected, but no MeshCore command line answered. Repeater, room server and sensor firmware have one. A Bluetooth companion does not: set it up from the MeshCore app. If the board has only just restarted, wait a few seconds and try again. If its firmware saves power, its USB port may be asleep: press RESET and connect within two minutes."
            })
        }
        val node = NodeConfig(cli)
        config = node
        _state.update { it.copy(isMeshtastic = false, isConduit = isConduit) }
        status("Reading its settings…")
        val info = node.info()
        val fields = if (isConduit) MeshCoreFields.conduit else MeshCoreFields.forNode(info.role, node.observerFields())
        val readings = node.readAll(fields, ::progress)
        val observer = if (fields.any { it.key == ObserverFields.PROBE }) node.observerStatus() else null
        val id = info.publicKey?.uppercase() ?: "unknown"
        // the same node again, after a loose cable or a tap on refresh: what was typed for it still stands
        val sameNode = info.publicKey != null && info.publicKey == _state.value.info?.publicKey
        val advise = !isConduit && fields.any { it.key == PathHash.KEY } && PathHash.isOneByte(readings[PathHash.KEY]) && advised.add(id)
        val isNew = !isConduit && NewNode.looksNew(readings)
        if (isNew && info.publicKey != null && memory.firstPassword(id) == null) memory.firstPassword(id, true)
        _state.update { it.copy(connected = true, info = info, fields = fields, readings = readings, observer = observer, advisePathHash = advise, isNew = isNew,
            askPreset = isNew && readings["radio"] is Reading.Value && !memory.presetAsked(id), firstPassword = memory.firstPassword(id) == true, edits = if (keepEdits || sameNode) it.edits else emptyMap()) }
        flasher.boardSaid(info.board)
        log.add("Read ${readings.count { it.value is Reading.Value }} settings from ${if (isConduit) "a Conduit" else info.roleText ?: "node"} ${info.firmware ?: ""}".trim())
        status("Connected")
    }

    // ---- editing and writing -----------------------------------------------------------------------------

    fun edit(field: ConfigField, value: String) = _state.update { s ->
        val same = s.held(field)?.let { it == field.normalise(value) } ?: value.isEmpty()
        // text that only differs in ways the node does not see is kept while typing, but is not a change
        s.copy(edits = if (same && value == s.held(field).orEmpty()) s.edits - field.key else s.edits + (field.key to value))
    }

    /** Fills several settings in at once: [values] is by key. */
    fun fillIn(values: Map<String, String>) { for (f in _state.value.fields) values[f.key]?.let { edit(f, it) } }

    /** Puts the place picked on the map in the form. */
    fun setPlace(spot: GeoSpot) {
        MeshCoreFields.byKey("lat")?.let { edit(it, spot.latText) }
        MeshCoreFields.byKey("lon")?.let { edit(it, spot.lonText) }
    }

    fun undoEdits() = _state.update { it.copy(edits = emptyMap()) }

    fun write(restart: Boolean) {
        val changes = _state.value.changes
        if (changes.isEmpty()) { if (restart) restart(); return }
        run("Writing ${changes.size} setting${if (changes.size == 1) "" else "s"}…") { send(changes, restart) }
    }

    private suspend fun send(changes: List<Pair<ConfigField, String>>, restart: Boolean) {
        val node = config ?: throw FlashException("Not connected.")
        val results = node.write(changes, ::progress)
        for (r in results) {
            // some answers repeat the value ("OK - slot 2 IATA: DEN"), so for one that is left out the answer is too
            log.add("${if (r.ok) "✓" else "✗"} ${r.field.label} = ${r.field.forLog(r.value)}: ${if (r.ok && (r.field.kind == FieldKind.SECRET || r.field.personal)) "accepted" else r.message}")
        }
        val refused = results.filter { !it.ok }
        val done = results.filter { it.ok }.map { it.field.key }.toSet()
        _state.update { it.copy(edits = it.edits - done) }
        if (results.any { it.ok && it.field.key == NewNode.PASSWORD && it.value != NewNode.FIRST_PASSWORD }) passwordIsSet()
        // "OK - slot 3 preset: meshrank (won't connect: 2-slot limit on this hardware)": accepted, but not the whole story
        val remarks = results.filter { it.ok }.mapNotNull { r ->
            if (r.field.key.endsWith(".preset") && '(' in r.message) "${r.field.label}, ${r.value}: ${r.message.substringAfter('(').removeSuffix(")")}." else PowerFields.remark(r.field.key, r.message)
        }
        if (remarks.isNotEmpty()) _state.update { it.copy(notice = Notice("Written. Worth knowing", remarks.joinToString("\n\n"))) }
        if (refused.isEmpty() && restart) { restartAndRead("Written. "); return }
        status("Reading them back…")
        val readings = node.readAll(_state.value.fields, ::progress)
        val observer = if (_state.value.observer != null) node.observerStatus() else null
        _state.update { it.copy(readings = readings, observer = observer, isNew = !it.isConduit && NewNode.looksNew(readings)) }
        when {
            refused.isNotEmpty() -> {
                status("${refused.size} of ${results.size} settings were refused by the node.", failed = true)
                _state.update { it.copy(notice = Notice("Some settings were refused", refused.joinToString("\n\n") { r -> "${r.field.label}\n${r.message}" } + "\n\nThey are still in the form, marked as not written.")) }
            }
            results.any { it.field.rebootToApply } -> status("Written. Restart the node for all of it to take effect.")
            else -> status("Written and read back")
        }
    }

    /** The question about a new node's radio settings has been answered, one way or the other. */
    fun presetAnswered() {
        _state.value.info?.publicKey?.let(memory::askedPreset)
        _state.update { it.copy(askPreset = false) }
    }

    /** The admin password is not the first one any more: it was changed here, or the person says so. */
    fun passwordIsSet() {
        _state.value.info?.publicKey?.let { memory.firstPassword(it, false) }
        _state.update { it.copy(firstPassword = false) }
    }

    /** Switches the node off the 1-byte path hash, as the advice offers. On a new node that joins the other changes about to be written. */
    fun usePathHash(value: String) {
        val field = MeshCoreFields.byKey(PathHash.KEY) ?: return
        closePathHashAdvice()
        if (_state.value.isNew) { edit(field, value); return }
        run("Changing the path hash…") { send(listOf(field to value), restart = false) }
    }

    fun closePathHashAdvice() = _state.update { it.copy(advisePathHash = false) }
    fun closeNotice() = _state.update { it.copy(notice = null) }

    // ---- actions -----------------------------------------------------------------------------------------

    fun setClock() = run("Setting the node's clock…") {
        val answer = (config ?: throw FlashException("Not connected.")).setClock(System.currentTimeMillis() / 1000)
        log.add("Clock: ${answer ?: "no answer"}")
        // a clock that runs a little ahead of the phone's is not turned back; an observer sets its own over the internet
        if (answer != null && "cannot go backwards" in answer) status("Its clock is already set, and is level with this phone's or ahead of it. It never goes back, so nothing was changed.")
        else status(answer?.let { "Clock: $it" } ?: "The node did not answer.", failed = answer == null)
    }

    /** Asks an observer again how its connections are doing: joining Wi-Fi and the brokers takes it a little while. */
    fun checkObserver() = run("Asking about its connections…") {
        val now = (config ?: throw FlashException("Not connected.")).observerStatus() ?: throw FlashException("The node did not say how its connections are doing.")
        _state.update { it.copy(observer = now) }
        status("Connected")
    }

    fun advert() = run("Sending an advert…") {
        val answer = (config ?: throw FlashException("Not connected.")).advert()
        log.add("Advert: ${answer ?: "no answer"}")
        status(answer?.let { "Advert: $it" } ?: "The node did not answer.", failed = answer == null)
    }

    fun restart() = run("Restarting the node…") { restartAndRead("") }

    /** Restarts the node, waits for it, and reads it again, so what the form shows is what it is running with. */
    private suspend fun restartAndRead(before: String) {
        (config ?: throw FlashException("Not connected.")).reboot()
        log.add("Node restarting.")
        path?.let(usb::restarted)
        delay(300)
        closeLink()
        status("${before}The node is restarting…")
        delay(3000)
        try {
            read(keepEdits = true, restarted = true)
            status("${before}Restarted and read back")
        } catch (e: FlashException) {
            throw FlashException("${before}The node was told to restart, but could not be read again: ${e.message}")
        }
    }

    /** Gives the node the private key [key]. The key itself never reaches the log. */
    fun setIdentityKey(key: String) = run("Changing the node's identity key…") {
        val public = (config ?: throw FlashException("Not connected.")).setPrivateKey(key)
        log.add("Identity key changed. New public key: $public (takes effect when the node restarts)")
        _state.value.info?.publicKey?.let { old ->                                                      // still the same node to the person
            if (old.uppercase() in advised) advised.add(public.uppercase())
            memory.renamed(old, public)
        }
        _state.update { it.copy(newPublicKey = public) }
        status("Identity key changed. Restart the node for it to take effect.")
    }

    fun revealIdentityKey() = run("Reading the node's identity key…") {
        val key = (config ?: throw FlashException("Not connected.")).privateKey() ?: throw FlashException("The node did not give its private key. Older firmware cannot.")
        log.add("Identity key read and shown on screen (not written here).")
        _state.update { it.copy(revealedKey = key) }
        status("Connected")
    }

    /** Called once the screen has shown a key or a new public key, so neither lingers. */
    fun keyShown() = _state.update { it.copy(revealedKey = null, newPublicKey = null) }

    // ---- files -------------------------------------------------------------------------------------------

    /** The passwords and tokens that have been typed and not yet written, by name. */
    val typedSecrets: List<String> get() = _state.value.let { s -> s.shownFields.filter { it.kind == FieldKind.SECRET && s.edits[it.key].orEmpty().isNotEmpty() }.map { it.label } }

    fun fileName(): String = _state.value.let { s -> MeshCoreFields.byKey("name")?.let { s.shown(it) } }.orEmpty()
        .replace(Regex("[^A-Za-z0-9._ -]"), "").trim().ifEmpty { "node" } + ".meshconfig.json"

    /** Saves the form as it stands, typed changes included, to the file at [uri]. */
    fun save(uri: Uri, includeSecrets: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        val s = _state.value
        val values = linkedMapOf<String, String>()
        for (f in s.shownFields) {
            if (f.kind == FieldKind.SECRET && !(includeSecrets && s.edits[f.key].orEmpty().isNotEmpty())) continue
            val value = s.edits[f.key] ?: s.held(f) ?: continue
            values[f.key] = value
        }
        val json = ConfigFile(values, s.info?.roleText, s.info?.firmware, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()).toJson()
        try {
            (getApplication<Application>().contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Android would not open it")).use { it.write(json.toByteArray()) }
            log.add("Saved the settings on screen to a file.")
            status("Saved to a file")
        } catch (e: Exception) {
            _state.update { it.copy(notice = Notice("Not saved", "The file could not be written: ${e.message}")) }
        }
    }

    /** Fills the form in from a saved file. Nothing is written to the node. */
    fun load(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        val file = try {
            val bytes = (getApplication<Application>().contentResolver.openInputStream(uri) ?: throw FlashException("The file could not be opened."))
                .use { it.readNBytesCompat(MAX_CONFIG_BYTES + 1) }
            if (bytes.size > MAX_CONFIG_BYTES) throw FlashException("The file is too large to be saved settings.")
            ConfigFile.parse(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            _state.update { it.copy(notice = Notice("Not loaded", e.message ?: "The file could not be read.")) }
            return@launch
        }
        val s = _state.value
        val offered = s.fields.filter { s.readings[it.key] != Reading.Unsupported }.map { it.key }.toSet()
        val (use, skip) = file.settings.entries.partition { it.key in offered }
        val edits = s.edits + use.associate { it.key to it.value }
        val changes = NodeConfig.changesBetween(edits, s.readings, s.fields)
        _state.update { it.copy(edits = changes.associate { (f, v) -> f.key to v }) }
        val text = StringBuilder(if (changes.isEmpty()) "This node already holds everything in the file." else "${changes.size} setting${if (changes.size == 1) " differs" else "s differ"} from this node and ${if (changes.size == 1) "is" else "are"} marked in the form. Nothing is written until you say so.")
        if (skip.isNotEmpty()) text.append("\n\nLeft out, because this node's firmware does not have them: ${skip.joinToString(", ") { MeshCoreFields.byKey(it.key)?.label ?: it.key }}.")
        val role = s.info?.roleText
        if (file.role != null && role != null && file.role != role) text.append("\n\nThe file was saved from a ${file.role}; this node is a $role.")
        if (changes.any { it.first.key == "name" }) text.append("\n\nThe name came from the file too. Change it if this is a different node.")
        if (changes.any { it.first.key == "lat" || it.first.key == "lon" }) text.append("\n\nSo did the location.")
        log.add("Loaded a settings file: ${use.size} filled in, ${changes.size} differ from the node.")
        _state.update { it.copy(notice = Notice("Settings loaded", text.toString())) }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    override fun onCleared() = closeLink()

    private companion object {
        const val MAX_CONFIG_BYTES = 1024 * 1024
    }
}
