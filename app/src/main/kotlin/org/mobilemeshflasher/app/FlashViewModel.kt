package org.mobilemeshflasher.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.FileAccess
import org.mobilemeshflasher.core.Firmware
import org.mobilemeshflasher.core.FirmwareBundle
import org.mobilemeshflasher.core.ZipArchive
import org.mobilemeshflasher.core.FlashException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UiState(
    val busy: Boolean = false,
    val progress: Int = 0,
    val status: String = "Idle",
    val log: String = "",
    val firmware: Firmware? = null,
    /** ESP32 full installs only: files written alongside the firmware (Meshtastic's update helper and filesystem image). */
    val extras: List<Firmware> = emptyList(),
    /**
     * Set while a release zip for many boards is open and waiting for the user to say which board:
     * each board's name inside the zip, and how to show it.
     */
    val bundleTargets: List<Pair<String, String>>? = null,
    val bundleName: String = "",
)

/** Holds the screen's state and runs flashing off the main thread, surviving screen rotation. */
class FlashViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state
    val usb = UsbAccess(app)
    private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(message: String) {
        val line = clockFormat.format(Date()) + "  " + message
        _state.update { s -> s.copy(log = (s.log.lines().filter { it.isNotEmpty() } + line).takeLast(400).joinToString("\n")) }
    }

    private fun status(message: String, progress: Int?) {
        _state.update { it.copy(status = message, progress = progress ?: it.progress) }
    }

    fun loadFirmware(uri: Uri) {
        viewModelScope.launch {
            try {
                // null means a release zip for many boards was opened, and the screen now asks which board
                val firmware = withContext(Dispatchers.IO) { openPicked(uri) } ?: return@launch
                _state.update { it.copy(firmware = firmware, extras = emptyList()) }
                log("Loaded %s (%,d bytes): %s".format(firmware.name, firmware.bytes.size, firmware.kind.label))
            } catch (e: Exception) {
                closeBundle()
                log("Could not read the file: ${e.message}")
                status("Could not read the file: ${e.message}", null)
            }
        }
    }

    // ---- a release zip holding firmware for many boards ------------------------------------------

    private var bundle: FirmwareBundle? = null
    private var bundleFile: java.io.File? = null
    private var bundleHandle: java.io.RandomAccessFile? = null

    private fun closeBundle() {
        try { bundleHandle?.close() } catch (_: Exception) {}
        bundleFile?.delete()
        bundle = null; bundleFile = null; bundleHandle = null
        _state.update { it.copy(bundleTargets = null) }
    }

    /**
     * Reads the picked file. A .zip is copied into the app's own cache first, so that a release zip of
     * 160 MB can be read by its table of contents without ever being held in memory. If it is such a
     * release, the screen is told to ask which board; any other zip is handled as before.
     */
    private fun openPicked(uri: Uri): Firmware? {
        val name = displayName(uri)
        if (!name.lowercase().endsWith(".zip")) return read(uri)
        closeBundle()
        val resolver = getApplication<Application>().contentResolver
        val total = resolver.query(uri, null, null, null, null)?.use { c ->
            val column = c.getColumnIndex(OpenableColumns.SIZE)
            if (column >= 0 && c.moveToFirst() && !c.isNull(column)) c.getLong(column) else -1L
        } ?: -1L
        val file = java.io.File(getApplication<Application>().cacheDir, "picked.zip")
        var copied = 0L
        (resolver.openInputStream(uri) ?: throw FlashException("the file could not be opened")).use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    copied += n
                    if (copied > MAX_ZIP_BYTES) { file.delete(); throw FlashException("the zip is over 1 GB, larger than any firmware release") }
                    if (total > 0 && copied % (4L shl 20) < n) status("Reading $name… ${copied * 100 / total}%", (copied * 100 / total).toInt())
                }
            }
        }
        val handle = java.io.RandomAccessFile(file, "r")
        val opened = try { FirmwareBundle.open(ZipArchive(FileAccess(handle)), name) } catch (e: FlashException) { null }
        if (opened == null) {
            // not a release for many boards: an nRF52 update package, or nothing this app knows
            handle.close()
            try {
                if (file.length() > MAX_FILE_BYTES) throw FlashException("this zip does not hold firmware this app recognises")
                return Firmware(name, file.readBytes())
            } finally { file.delete() }
        }
        bundle = opened; bundleFile = file; bundleHandle = handle
        log("Opened %s: Meshtastic %s for %d boards.".format(name, opened.version, opened.targets.size))
        status("Choose the board this firmware is for.", 0)
        _state.update { s -> s.copy(bundleName = name, bundleTargets = opened.targets.map { it to opened.labelFor(it) }.sortedBy { it.second.lowercase() }) }
        return null
    }

    /** Takes the files for [target] out of the open release zip and loads them as if they had been picked by hand. */
    fun chooseBundleTarget(target: String) {
        val opened = bundle ?: return
        // The question is answered: stop asking at once, before the files are taken out, or the screen
        // would put the question up again while that is still happening.
        _state.update { it.copy(bundleTargets = null) }
        viewModelScope.launch {
            var outcome = "No board chosen from the zip."
            try {
                val pick = withContext(Dispatchers.IO) { opened.select(target) }
                _state.update { it.copy(firmware = pick.main, extras = pick.extras) }
                log("From %s, for %s: %s (%,d bytes): %s".format(opened.name, target, pick.main.name, pick.main.bytes.size, pick.main.kind.label))
                for (extra in pick.extras) log("  and %s (%,d bytes)".format(extra.name, extra.bytes.size))
                for (note in pick.notes) log("  Note: $note")
                outcome = if (pick.notes.isEmpty()) "Files for $target loaded from the zip." else "Files for $target loaded from the zip, with a note: see the log."
            } catch (e: Exception) {
                log("Could not take $target from the zip: ${e.message}")
                outcome = "Could not take $target from the zip: ${e.message}"
            } finally {
                withContext(Dispatchers.IO) { closeBundle() }
                status(outcome, 0)
            }
        }
    }

    fun cancelBundle() {
        closeBundle()
        status("No board chosen from the zip.", 0)
    }

    override fun onCleared() = closeBundle()

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "firmware"
        getApplication<Application>().contentResolver.query(uri, null, null, null, null)?.use { c ->
            val column = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && c.moveToFirst()) c.getString(column)?.let { name = it }
        }
        return name
    }

    fun addExtra(uri: Uri) {
        viewModelScope.launch {
            try {
                val extra = withContext(Dispatchers.IO) { read(uri) }
                _state.update { it.copy(extras = it.extras.filter { e -> e.name != extra.name } + extra) }
                log("Added extra file %s (%,d bytes)".format(extra.name, extra.bytes.size))
            } catch (e: Exception) {
                log("Could not read the file: ${e.message}")
            }
        }
    }

    fun clearExtras() = _state.update { it.copy(extras = emptyList()) }

    private fun read(uri: Uri): Firmware {
        val resolver = getApplication<Application>().contentResolver
        var name = uri.lastPathSegment ?: "firmware"
        resolver.query(uri, null, null, null, null)?.use { c ->
            val column = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && c.moveToFirst()) c.getString(column)?.let { name = it }
        }
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_FILE_BYTES) throw FlashException("the file is larger than any firmware for these boards (over 32 MB)")
            }
            out.toByteArray()
        } ?: throw FlashException("the file could not be opened")
        return Firmware(name, bytes)
    }

    fun flash(board: Board, options: EspOptions) {
        val firmware = _state.value.firmware ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, progress = 0, status = "Starting…") }
        log("---- Flashing ${firmware.name} to ${board.label} ----")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                FlashJob(usb, ::log, ::status).run(board, firmware, options, _state.value.extras)
            } catch (e: FlashException) {
                log("FAILED: ${e.message}")
                status("Failed: ${e.message}", null)
            } catch (e: Exception) {
                val why = e.message ?: e.javaClass.simpleName
                log("FAILED: $why")
                status("Failed: $why. If the cable came loose, replug it and try again.", null)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** What the bootloader drive at [tree] says about itself, or null if that folder is not one. Call off the main thread. */
    fun readDriveInfo(tree: Uri): String? = DriveCopier(getApplication<Application>().contentResolver).readInfo(tree)

    /** Copies the chosen file onto the board's bootloader drive and reports whether the board took it. */
    fun copyToDrive(board: Board, tree: Uri) {
        val firmware = _state.value.firmware ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, progress = 0, status = "Copying to the board's drive…") }
        log("---- Copying ${firmware.name} to the drive of ${board.label} ----")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val copier = DriveCopier(getApplication<Application>().contentResolver)
                val written = copier.write(tree, firmware.name, firmware.bytes) { status("Copying… $it%", it) }
                log("Handed %,d of %,d bytes to the drive.".format(written, firmware.bytes.size))
                status("Waiting for the board to restart…", null)
                var gone = false
                repeat(40) { if (!gone) { if (copier.stillThere(tree)) kotlinx.coroutines.delay(300) else gone = true } }
                when {
                    gone -> {
                        // A board only restarts once it has every block of the file, so this is its "accepted".
                        log("The drive went away: the board took the file and restarted.")
                        log("SUCCESS")
                        val after = if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) " If the board has firmware it starts it. If it has none, an OTAFIX bootloader waits for a Bluetooth update and stays off USB: double-tap RESET to bring it back, then flash firmware." else ""
                        status("Done: the board accepted the file and restarted.$after Android may say the drive was removed unexpectedly; that is normal here.", 100)
                    }
                    written < firmware.bytes.size -> {
                        log("FAILED: the copy stopped part-way and the drive is still there.")
                        status("Failed: only part of the file could be copied and the board is still in its bootloader. Check the drive has room and try again.", null)
                    }
                    else -> {
                        log("The file was copied but the board did not restart.")
                        status("Copied, but the board is still in its bootloader, which means it did not accept the file. It is probably for a different chip or board.", 100)
                    }
                }
            } catch (e: Exception) {
                log("FAILED: ${e.message ?: e.javaClass.simpleName}")
                status("Failed: ${e.message ?: "could not copy to that drive"}.", null)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    companion object {
        private const val MAX_FILE_BYTES = 32 * 1024 * 1024
        private const val MAX_ZIP_BYTES = 1L shl 30
    }
}
