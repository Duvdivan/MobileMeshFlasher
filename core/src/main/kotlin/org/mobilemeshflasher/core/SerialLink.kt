package org.mobilemeshflasher.core

/** The serial connection a flashing engine talks through. Android supplies a USB one; tests supply fakes. */
interface SerialLink {
    fun write(data: ByteArray)

    /** Reads up to [buffer].size bytes. Returns the count, or 0 if nothing arrived within [timeoutMs]. */
    fun read(buffer: ByteArray, timeoutMs: Int): Int

    fun setBaudRate(baud: Int)
    fun setDtr(on: Boolean)
    fun setRts(on: Boolean)

    /** Drops anything already received but not yet read. */
    fun discardInput()
}

/** A flashing step failed. The message is written to be shown to the person holding the phone. */
open class FlashException(message: String) : Exception(message)

/** Time source, so tests run without real delays. */
interface Clock {
    fun now(): Long
    fun sleep(ms: Long)

    object System : Clock {
        override fun now(): Long = java.lang.System.nanoTime() / 1_000_000
        override fun sleep(ms: Long) { if (ms > 0) Thread.sleep(ms) }
    }
}

/** Buffered single-byte reads with a deadline, over a [SerialLink]. */
class LinkReader(private val link: SerialLink, private val clock: Clock) {
    private val buffer = ByteArray(4096)
    private var pos = 0
    private var len = 0

    /** Next byte as 0..255, or -1 once [deadline] (a [Clock.now] value) has passed. */
    fun readByte(deadline: Long): Int {
        while (pos >= len) {
            val remaining = deadline - clock.now()
            if (remaining <= 0) return -1
            // Android drops data that arrives at the instant a read times out, so a long wait is made of a few
            // long reads, not many short ones. A read returns as soon as anything arrives.
            len = link.read(buffer, remaining.coerceIn(1, 2000).toInt()).coerceAtLeast(0)
            pos = 0
        }
        return buffer[pos++].toInt() and 0xFF
    }

    fun clear() {
        pos = 0
        len = 0
        link.discardInput()
    }
}

internal fun le32(vararg words: Long): ByteArray {
    val out = ByteArray(words.size * 4)
    words.forEachIndexed { i, w ->
        for (b in 0 until 4) out[i * 4 + b] = (w shr (8 * b)).toByte()
    }
    return out
}

internal fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

internal fun ByteArray.u32(at: Int): Long =
    (u16(at).toLong()) or (u16(at + 2).toLong() shl 16)

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
