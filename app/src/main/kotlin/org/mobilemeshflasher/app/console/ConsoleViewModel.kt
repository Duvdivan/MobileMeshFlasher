package org.mobilemeshflasher.app.console

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.App
import org.mobilemeshflasher.app.usb.UsbSerialLink
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

data class ConsoleState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val status: String = "Not connected",
    val failed: Boolean = false,
    val lines: List<String> = emptyList(),
    /** What has been sent, oldest first, for sending again. */
    val history: List<String> = emptyList(),
)

/** Owns the serial connection of the console. Everything the board prints is shown as it arrives. */
class ConsoleViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = (app as App).usb
    private val flasher = (app as App).flasher
    private val _state = MutableStateFlow(ConsoleState())
    val state: StateFlow<ConsoleState> = _state
    private var link: UsbSerialLink? = null
    private var reader: Job? = null

    fun connect() {
        if (_state.value.connected || _state.value.connecting || flasher.isRunning) return
        _state.update { it.copy(connecting = true, status = "Connecting…", failed = false) }
        reader = viewModelScope.launch(Dispatchers.IO) {
            try {
                val (opened, board) = usb.openForText()
                link = opened
                _state.update { it.copy(connected = true, connecting = false, status = board.productName ?: board.kind) }
                read(opened) { isActive && link === opened }
            } catch (e: Exception) {
                if (link != null) disconnect("The connection was lost: ${e.message ?: "the board went away"}", failed = true)
                else _state.update { it.copy(connecting = false, status = e.message ?: "Could not connect", failed = true) }
            }
        }
    }

    /** Partial UTF-8 characters wait for their remaining bytes. */
    private fun read(from: UsbSerialLink, going: () -> Boolean) {
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
        val bytes = ByteBuffer.allocate(8192)
        val chars = CharBuffer.allocate(8192)
        val chunk = ByteArray(4096)
        while (going()) {
            val n = from.read(chunk, 1000)            // long, because Android drops what arrives as a read times out
            if (n <= 0) continue
            bytes.put(chunk, 0, n); bytes.flip()
            decoder.decode(bytes, chars, false)
            bytes.compact(); chars.flip()
            if (chars.hasRemaining()) append(chars.toString())
            chars.clear()
        }
    }

    /** Adds text to the end of the last line, starting new lines where it says to. Colour codes are left out. */
    private fun append(text: String) {
        val parts = COLOUR.replace(text, "").replace("\r", "").split('\n')
        _state.update { s ->
            val lines = s.lines.toMutableList()
            if (lines.isEmpty()) lines += ""
            lines[lines.lastIndex] = lines.last() + parts.first()
            lines += parts.drop(1)
            s.copy(lines = if (lines.size > MAX_LINES) lines.takeLast(MAX_LINES) else lines)
        }
    }

    fun send(line: String) {
        val opened = link ?: return
        if (line.isNotBlank()) _state.update { it.copy(history = (it.history - line + line).takeLast(50)) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                opened.write((line + "\r\n").toByteArray(Charsets.UTF_8))
            } catch (e: Exception) {
                disconnect("The connection was lost: ${e.message ?: "the board went away"}", failed = true)
            }
        }
    }

    fun disconnect(why: String = "Not connected", failed: Boolean = false) {
        val opened = link
        link = null
        reader?.cancel()
        opened?.close()
        _state.update { it.copy(connected = false, connecting = false, status = why, failed = failed) }
    }

    fun clear() = _state.update { it.copy(lines = emptyList()) }

    override fun onCleared() = disconnect()

    private companion object {
        const val MAX_LINES = 3000
        /** Terminal colour and cursor codes, which Meshtastic's log is full of. */
        val COLOUR = Regex("\u001B\\[[0-9;?]*[A-Za-z]")
    }
}
