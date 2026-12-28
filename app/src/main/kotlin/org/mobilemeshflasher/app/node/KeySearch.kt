package org.mobilemeshflasher.app.node

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mobilemeshflasher.core.meshcore.VanityKey
import org.mobilemeshflasher.core.meshcore.VanityPrefix
import org.mobilemeshflasher.core.meshcore.VanitySearch

data class KeySearchState(
    /** What is being looked for; null when nothing is. */
    val prefix: String? = null,
    val tried: Long = 0,
    /** Keys a second, once it has been measured on this phone. */
    val speed: Double? = null,
    val seconds: Long = 0,
    /** What was found. Held only while the screen shows it; never logged or saved. */
    val found: VanityKey? = null,
) {
    /** How long a search for [text] takes on average, in seconds; null until the phone's speed is known. */
    fun average(text: String): Double? = speed?.let { VanityPrefix.tries(text) / it }
}

/** Runs the search for a key that starts as the person wants, on all but one of the phone's processor cores. */
class KeySearch(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(KeySearchState())
    val state: StateFlow<KeySearchState> = _state
    private var search: VanitySearch? = null
    private var watch: Job? = null
    private val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 15)

    /** Measures how fast this phone is, for the estimate shown before a search starts. Takes a second. */
    fun measure() {
        if (_state.value.speed != null || search != null) return
        scope.launch(Dispatchers.Default) {
            val s = VanitySearch("123456789A", threads) {}               // as good as impossible to find
            s.start()
            delay(500)                                                   // until Android has compiled the inner loop
            val from = s.tried
            val began = SystemClock.elapsedRealtime()
            delay(500)
            val speed = (s.tried - from) * 1000.0 / (SystemClock.elapsedRealtime() - began)
            s.stop()
            _state.update { it.copy(speed = it.speed ?: speed) }
        }
    }

    fun start(prefix: String) {
        stop()
        val s = VanitySearch(prefix, threads) { key -> _state.update { it.copy(prefix = null, found = key) } }
        search = s
        _state.update { it.copy(prefix = s.prefix, tried = 0, seconds = 0, found = null) }
        s.start()
        watch = scope.launch(Dispatchers.Default) {
            val began = SystemClock.elapsedRealtime()
            while (_state.value.prefix != null) {
                delay(250)
                val took = SystemClock.elapsedRealtime() - began
                _state.update { if (it.prefix == null) it.copy(tried = s.tried) else it.copy(tried = s.tried, seconds = took / 1000, speed = if (took > 1500) s.tried * 1000.0 / took else it.speed) }
            }
        }
    }

    /** Ends the search. Nothing is lost by it: the next key is as likely to be the one whether or not many were tried before. */
    fun stop() {
        search?.stop(); search = null
        watch?.cancel()
        _state.update { it.copy(prefix = null) }
    }

    /** Lets go of a key that was found. */
    fun forget() = _state.update { it.copy(found = null) }
}
