package org.mobilemeshflasher.app.online

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mobilemeshflasher.app.App
import org.mobilemeshflasher.app.BuildConfig
import org.mobilemeshflasher.core.conduit.LogUpload
import java.io.IOException

/** A log the person may send to MeshOMatic. */
data class LogToSend(
    /** What it is the log of: "the flashing". */
    val of: String,
    val text: String,
    /** The site's name for the kind of board, and the Conduit's public key, where they are known. */
    val board: String? = null,
    val publicKey: String? = null,
    val code: String = "",
    val busy: Boolean = false,
    val problem: String? = null,
    /** It has arrived: what the site said. */
    val sent: String? = null,
)

/** Sends a log to MeshOMatic, with the code the person has made in their account there. Nothing is sent before they tap Send. */
class SendLogViewModel(app: Application) : AndroidViewModel(app) {
    private val web = (app as App).web
    private val _log = MutableStateFlow<LogToSend?>(null)
    val log: StateFlow<LogToSend?> = _log
    /** A code is good for five logs, so it is kept for the next one, until the site refuses it or the app is closed. */
    private var lastCode = ""

    fun offer(of: String, text: String, board: String? = null, publicKey: String? = null) { _log.value = LogToSend(of, text, board, publicKey, lastCode) }

    fun close() { if (_log.value?.busy != true) _log.value = null }

    fun type(code: String) = _log.update { it?.copy(code = code.take(20), problem = null) }

    /** What was copied on the site; anything that is not a code stays out of the box. */
    fun paste(copied: String?) = _log.update { it?.let { l -> LogUpload.code(copied.orEmpty())?.let { c -> l.copy(code = c, problem = null) } ?: l.copy(problem = "What was copied last is not an upload code. Copy the code on the site, or type it.") } }

    fun send() {
        val l = _log.value ?: return
        if (l.busy || l.sent != null) return
        val code = LogUpload.code(l.code) ?: return _log.update { it?.copy(problem = if (l.code.isBlank()) "Fill in the upload code from the site." else "An upload code has eight letters and digits, like K7QX-2PMD. The Conduit's own pairing code is another one.") }
        _log.update { it?.copy(busy = true, problem = null) }
        viewModelScope.launch {
            val answer = withContext(Dispatchers.IO) {
                try { web.post(LogUpload.url(BuildConfig.VERSION_NAME, l.board, l.publicKey), LogUpload.body(l.text), mapOf(LogUpload.CODE_HEADER to code)).let { (status, said) -> LogUpload.answer(status, said) } }
                catch (_: IOException) { null }
            }
            lastCode = if (answer?.needsCode == true) "" else code
            _log.update {
                when {
                    answer == null -> it?.copy(busy = false, problem = "MeshOMatic could not be reached, so it is not certain that the log arrived. Check the phone's internet connection, then try again.")
                    answer.sent -> it?.copy(busy = false, sent = answer.says)
                    else -> it?.copy(busy = false, problem = answer.says, code = if (answer.needsCode) "" else it.code)
                }
            }
        }
    }
}
