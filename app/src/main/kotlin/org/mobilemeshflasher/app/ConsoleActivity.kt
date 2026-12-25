package org.mobilemeshflasher.app

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import com.google.android.material.button.MaterialButton
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.databinding.ActivityConsoleBinding
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

data class ConsoleState(val connected: Boolean = false, val status: String = "Not connected", val output: String = "")

/** Owns the serial connection of the console, so it survives screen rotation. */
class ConsoleViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(ConsoleState())
    val state: StateFlow<ConsoleState> = _state
    private val usb = UsbAccess(app)
    private var link: TextLink? = null

    /** Debug builds only: talk to a pretend repeater instead of a board on USB. */
    var simulate = false
    private var reader: Job? = null

    private fun append(text: String) = _state.update { it.copy(output = (it.output + text).takeLast(MAX_CHARS)) }

    fun clear() = _state.update { it.copy(output = "") }

    fun toggle() = if (link == null) connect() else disconnect("Disconnected")

    private fun connect() {
        _state.update { it.copy(status = "Connecting…") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (opened, description) = if (simulate) SimulatedTextLink() to "simulated repeater (no board involved)" else usb.openForText()
                link = opened
                _state.update { it.copy(connected = true, status = "Connected: $description, 115200 baud") }
                reader = launch { readLoop(opened) }
            } catch (e: Exception) {
                _state.update { it.copy(connected = false, status = e.message ?: "Could not connect") }
            }
        }
    }

    /** Everything the board prints is shown as it arrives; partial UTF-8 characters wait for their remaining bytes. */
    private fun readLoop(opened: TextLink) {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
        val bytes = ByteBuffer.allocate(8192)
        val chars = CharBuffer.allocate(8192)
        val chunk = ByteArray(4096)
        try {
            while (viewModelScope.isActive && link === opened) {
                val n = opened.read(chunk, 200)
                if (n <= 0) continue
                bytes.put(chunk, 0, n)
                bytes.flip()
                decoder.decode(bytes, chars, false)
                bytes.compact()
                chars.flip()
                if (chars.hasRemaining()) append(chars.toString().replace("\r", ""))
                chars.clear()
            }
        } catch (e: Exception) {
            if (link === opened) disconnect("Connection lost: ${e.message ?: "the board went away"}")
        }
    }

    fun send(line: String) {
        val opened = link ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                opened.write((line + "\r\n").toByteArray(Charsets.UTF_8))
            } catch (e: Exception) {
                disconnect("Connection lost: ${e.message ?: "the board went away"}")
            }
        }
    }

    private fun disconnect(why: String) {
        val opened = link
        link = null
        reader?.cancel()
        opened?.close()
        _state.update { it.copy(connected = false, status = why) }
    }

    override fun onCleared() = disconnect("Disconnected")

    companion object {
        private const val MAX_CHARS = 60_000
    }
}

/** A plain serial terminal: what you type is sent as a line, what the board prints is shown. */
class ConsoleActivity : AppCompatActivity() {
    private lateinit var b: ActivityConsoleBinding
    private val vm: ConsoleViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityConsoleBinding.inflate(layoutInflater)
        setContentView(b.root)
        vm.simulate = BuildConfig.DEBUG && intent.getBooleanExtra("simulate", false)

        b.consoleConnect.setOnClickListener { vm.toggle() }
        b.consoleClear.setOnClickListener { vm.clear() }
        b.consoleCopy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Mobile Mesh Flasher console", vm.state.value.output))
            Toast.makeText(this, "Console copied", Toast.LENGTH_SHORT).show()
        }
        b.consoleSend.setOnClickListener { sendTyped() }
        b.consoleInput.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) { sendTyped(); true } else false
        }
        for (command in QUICK) {
            val button = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = command
                isAllCaps = false
                setOnClickListener { vm.send(command) }
            }
            val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            params.marginEnd = (8 * resources.displayMetrics.density).toInt()
            b.quickCommands.addView(button, params)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { s ->
                    b.consoleStatus.text = s.status
                    b.consoleConnect.text = if (s.connected) "Disconnect" else "Connect"
                    b.consoleSend.isEnabled = s.connected
                    b.quickCommands.alpha = if (s.connected) 1f else 0.4f
                    if (b.consoleOutput.text.toString() != s.output) {
                        b.consoleOutput.text = s.output
                        b.consoleScroll.post { b.consoleScroll.fullScroll(android.view.View.FOCUS_DOWN) }
                    }
                }
            }
        }
    }

    private fun sendTyped() {
        val line = b.consoleInput.text.toString()
        if (!vm.state.value.connected) return
        vm.send(line)
        b.consoleInput.setText("")
    }

    companion object {
        /** Read-only MeshCore commands worth one tap; anything else is typed. */
        private val QUICK = listOf("ver", "board", "get role", "get name", "get radio", "get tx", "neighbors", "stats-core", "stats-radio", "stats-packets", "clock", "get bootloader.ver")
    }
}
