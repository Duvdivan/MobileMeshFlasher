package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.SerialLink
import java.io.ByteArrayOutputStream

/**
 * Talks to the text command line that MeshCore repeater, room server and sensor firmware offers on USB
 * serial. A command is a line ending in carriage return; the node echoes it, then prints its answer on
 * a line that starts with two spaces and "-> ". Some commands print nothing at all.
 */
class MeshCli(private val link: SerialLink, private val clock: Clock = Clock.System, /** Gets everything the node prints, answers and all. */ private val onText: ((String) -> Unit)? = null) {
    private val buffer = ByteArray(4096)
    /** This node repeats what it is sent, as MeshCore's firmware does. Known once it has been seen. */
    private var echoes = false
    /** Commands whose answers have not come, oldest first. A node that was busy still gives them, in order, and later than it was waited for. */
    private val owed = ArrayDeque<String>()
    private var misses = 0

    /** What came back from one command. */
    sealed class Reply {
        /** The node answered; [text] is everything after the "-> " marker. */
        data class Text(val text: String) : Reply()
        /** Nothing recognisable arrived before the timeout. */
        object None : Reply()
    }

    /** An answer in what has arrived. It is [certain] if it follows the node's repeat of the very command that was sent. */
    private class Answer(val text: String, val certain: Boolean, val complete: Boolean)

    /**
     * Sends [command] and waits for its answer. With [singleLine] the wait ends at the first complete answer line;
     * otherwise it ends once the node has been quiet for a moment, so multi-line answers (neighbour lists,
     * statistics) arrive whole. Without a [timeoutMs], a node that has been answering is given time to finish
     * something else first, such as looking for a Wi-Fi network.
     */
    fun send(command: String, timeoutMs: Long? = null, singleLine: Boolean = true): Reply {
        if (owed.isNotEmpty()) takeLateAnswers()
        owed += command
        link.write((command + "\r").toByteArray(Charsets.UTF_8))
        val received = ByteArrayOutputStream()
        val deadline = clock.now() + (timeoutMs ?: if (echoes && misses < 2) PATIENT_MS else USUAL_MS)
        var answer: Answer? = null
        var quietSince = -1L
        while (clock.now() < deadline) {
            val n = link.read(buffer, 100)
            if (n > 0) {
                received.write(buffer, 0, n)
                onText?.invoke(String(buffer, 0, n, Charsets.UTF_8))
                quietSince = -1
                answer = answerIn(String(received.toByteArray(), Charsets.UTF_8), command, singleLine)
                if (answer != null && singleLine && answer.certain && answer.complete) break
            } else if (answer != null) {
                if (quietSince < 0) quietSince = clock.now()
                // an answer without the repeat before it is most likely right, if this node repeats nothing; or else the repeat may be still to come
                if (clock.now() - quietSince >= if (answer.certain || !echoes) QUIET_MS else UNSURE_MS) break
            }
        }
        if (answer == null) { misses++; return Reply.None }
        misses = 0
        if (answer.certain) while (owed.removeFirst() != command) Unit else owed.clear()       // they come in order: whatever was sent before this one has had its answer
        return Reply.Text(answer.text)
    }

    /** Clears the line of answers that came after they were given up on. */
    private fun takeLateAnswers() {
        val until = clock.now() + LATE_MS
        while (clock.now() < until) { val n = link.read(buffer, 50); if (n <= 0) break; onText?.invoke(String(buffer, 0, n, Charsets.UTF_8)) }
        if (!echoes) owed.clear()                                                              // nothing to tell them apart by, should there be more
    }

    /** Sends a command that the node does not answer (for example `reboot`). */
    fun sendBlind(command: String) = link.write((command + "\r").toByteArray(Charsets.UTF_8))

    private fun answerIn(text: String, command: String, singleLine: Boolean): Answer? {
        val after = afterRepeat(text, command)
        if (after >= 0) echoes = true
        else if (owed.size > 1) return null                                                   // it could be the answer to an earlier one
        val at = if (after >= 0) text.indexOf(MARKER, after) else text.lastIndexOf(MARKER)
        if (at < 0) return null
        val rest = text.substring(at + MARKER.length)
        val end = rest.indexOf('\n')
        return Answer((if (singleLine && end >= 0) rest.substring(0, end) else rest).replace("\r", "").trimEnd('\n', ' '), after >= 0, end >= 0)
    }

    /** Where the node's repeat of [command] ends in [text], or -1. It fills a line of its own: "ver" is not looked for in "set name Denver". */
    private fun afterRepeat(text: String, command: String): Int {
        val wanted = command + "\r"
        var at = text.indexOf(wanted)
        while (at > 0 && text[at - 1] != '\n' && text[at - 1] != '\r') at = text.indexOf(wanted, at + 1)
        return if (at < 0) -1 else at + wanted.length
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
        private const val UNSURE_MS = 1000L
        private const val USUAL_MS = 2500L
        private const val PATIENT_MS = 8000L
        private const val LATE_MS = 1500L
    }
}
