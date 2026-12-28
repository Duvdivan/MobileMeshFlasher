package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.SerialLink
import java.io.ByteArrayOutputStream

/**
 * Talks to the text command line that MeshCore repeater, room server and sensor firmware offers on USB
 * serial. A command is a line ending in carriage return; the node echoes it, then prints its answer on
 * a line that starts with two spaces and "-> ". Some commands print nothing at all.
 */
class MeshCli(private val link: SerialLink, private val clock: Clock = Clock.System) {
    private val buffer = ByteArray(4096)

    /** What came back from one command. */
    sealed class Reply {
        /** The node answered; [text] is everything after the "-> " marker. */
        data class Text(val text: String) : Reply()
        /** Nothing recognisable arrived before the timeout. */
        object None : Reply()
    }

    /**
     * Sends [command] and waits for the answer. With [singleLine] the wait ends at the first complete
     * answer line; otherwise it ends once the node has been quiet for a moment, so multi-line answers
     * (neighbour lists, statistics) arrive whole.
     */
    fun send(command: String, timeoutMs: Long = 2500, singleLine: Boolean = true): Reply {
        link.write((command + "\r").toByteArray(Charsets.UTF_8))
        val received = ByteArrayOutputStream()
        val deadline = clock.now() + timeoutMs
        var quietSince = -1L
        while (clock.now() < deadline) {
            val n = link.read(buffer, 100)
            if (n > 0) {
                received.write(buffer, 0, n)
                quietSince = -1
                if (singleLine && answerOf(received.toByteArray(), requireCompleteLine = true) != null) break
            } else if (answerOf(received.toByteArray(), requireCompleteLine = false) != null) {
                if (quietSince < 0) quietSince = clock.now()
                if (clock.now() - quietSince >= QUIET_MS) break
            }
        }
        val text = answerOf(received.toByteArray(), requireCompleteLine = false) ?: return Reply.None
        return Reply.Text(text)
    }

    /** Sends a command that the node does not answer (for example `reboot`). */
    fun sendBlind(command: String) = link.write((command + "\r").toByteArray(Charsets.UTF_8))

    private fun answerOf(bytes: ByteArray, requireCompleteLine: Boolean): String? {
        val text = String(bytes, Charsets.UTF_8)
        val at = text.lastIndexOf(MARKER)
        if (at < 0) return null
        val rest = text.substring(at + MARKER.length)
        if (requireCompleteLine && !rest.contains('\n')) return null
        return rest.replace("\r", "").trimEnd('\n', ' ')
    }

    /** Reads one setting. */
    fun get(key: String): Setting = when (val r = send("get $key")) {
        is Reply.None -> Setting.NoAnswer
        is Reply.Text -> when {
            r.text.startsWith("> ") -> Setting.Value(r.text.removePrefix("> "))
            r.text == ">" -> Setting.Value("")
            r.text.startsWith("unknown config") || r.text.startsWith("??") -> Setting.Unsupported
            else -> Setting.Problem(r.text)
        }
    }

    sealed class Setting {
        data class Value(val value: String) : Setting()
        /** This firmware does not have the setting. */
        object Unsupported : Setting()
        data class Problem(val message: String) : Setting()
        object NoAnswer : Setting()
    }

    /**
     * True when something that speaks this command line is on the other end. It is asked [attempts] times,
     * 1.5 s apart, because a board that restarted when the port opened is deaf for its first few seconds.
     * [afterOthers] is for when other questions have been put to it first: if it was only slow to start, those are
     * still on its line, half typed, and have to be got out of the way.
     */
    fun isPresent(attempts: Int = 2, afterOthers: Boolean = false): Boolean {
        link.discardInput()
        if (afterOthers) { link.write("\r".toByteArray()); clock.sleep(300); link.discardInput() }
        repeat(attempts) { if (send("ver", timeoutMs = 1500) is Reply.Text) return true }
        return false
    }

    companion object {
        private const val MARKER = "  -> "
        private const val QUIET_MS = 250L
    }
}
