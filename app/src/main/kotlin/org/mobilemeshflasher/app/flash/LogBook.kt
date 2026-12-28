package org.mobilemeshflasher.app.flash

import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.mobilemeshflasher.app.BuildConfig
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** A running log. Lines can be added from any thread. */
class LogBook(private val limit: Int = 500) {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun add(message: String) {
        val line = LocalTime.now().format(clock) + "  " + message
        _lines.update { (it + line).takeLast(limit) }
    }

    /** Puts back lines from before the app was closed. */
    fun restore(earlier: List<String>) = _lines.update { (earlier + it).takeLast(limit) }

    /** The log as text to send to someone, opening with what they would ask first: which app version, on what phone. */
    fun toShare(): String =
        "Mobile Mesh Flasher ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n\n" + lines.value.joinToString("\n")
}
