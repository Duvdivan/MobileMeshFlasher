package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.ed25519.KeyWalk
import org.mobilemeshflasher.core.ed25519.Point
import java.math.BigInteger
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.pow

/** A new identity whose public key begins with the characters that were asked for, both in hex as MeshCore writes them. */
class VanityKey(val privateKey: String, val publicKey: String)

/** The start a public key is wanted to have, and what looking for it takes. */
object VanityPrefix {
    /** Ten characters take days on a phone; the search looks at the first sixteen at most. */
    const val LONGEST = 10

    fun clean(text: String): String = text.filterNot { it.isWhitespace() || it == ':' || it == '-' }.uppercase()

    /** Why no key can be looked for that starts with [text], or null. */
    fun problemWith(text: String): String? {
        val prefix = clean(text)
        val odd = prefix.filter { it !in '0'..'9' && it !in 'A'..'F' }.toList().distinct()
        return when {
            prefix.isEmpty() -> "Type what the key should start with."
            odd.isNotEmpty() -> "Keys are written in hex, so only 0-9 and A-F can appear in one, not ${odd.joinToString(", ")}.${likeness(odd)}"
            prefix.startsWith("00") || prefix.startsWith("FF") -> "MeshCore keeps keys starting 00 and FF for itself, and nodes refuse them."
            prefix.length > LONGEST -> "At most $LONGEST characters: each further one takes 16 times as long, and ${LONGEST + 1} would keep a phone busy for weeks."
            else -> null
        }
    }

    private val lookalikes = mapOf('O' to '0', 'I' to '1', 'L' to '1', 'S' to '5', 'Z' to '2', 'G' to '6', 'T' to '7')

    private fun likeness(odd: List<Char>): String =
        odd.filter { it in lookalikes }.take(3).ifEmpty { return "" }.joinToString(", ", " You could use ", ".") { "${lookalikes[it]} for $it" }

    /** How many keys have to be looked at for one starting with [prefix], on average. */
    fun tries(prefix: String): Double = 16.0.pow(clean(prefix).length)

    /** The chance that one would have turned up by now, after looking at [tried]. */
    fun chance(prefix: String, tried: Long): Double = 1 - Math.exp(-tried / tries(prefix))
}

/**
 * Looks for a key starting with [prefix] on [threads] threads until it finds one or is stopped. Each thread begins
 * at a private key of its own, picked at random as any new key is, and goes on from there; see [KeyWalk]. What is
 * found is worked out again from the private key alone, the slow way, before it is handed over.
 */
class VanitySearch(prefix: String, private val threads: Int, private val random: SecureRandom = SecureRandom(), private val found: (VanityKey) -> Unit) {
    val prefix: String = VanityPrefix.clean(prefix)
    private val count = AtomicLong()
    /** How many keys have been looked at. */
    val tried: Long get() = count.get()

    @Volatile private var running = false

    init { VanityPrefix.problemWith(prefix)?.let { throw IllegalArgumentException(it) } }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        repeat(threads) { n -> Thread({ look() }, "vanity-$n").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }.start() }
    }

    fun stop() { running = false }

    private fun look() {
        val (mask, want) = pattern(prefix)
        while (running) {
            val walk = KeyWalk(newScalar(random))
            var blocks = 0
            while (running && blocks < BLOCKS_PER_WALK) {
                val scalar = walk.next(mask, want)
                count.addAndGet(KeyWalk.BLOCK.toLong())
                if (scalar != null) keyOf(scalar)?.let { deliver(it) }
                blocks++
            }
        }
    }

    /** Hands over the first key found and ends the search. */
    private fun deliver(key: VanityKey) {
        synchronized(this) { if (!running) return; running = false }
        found(key)
    }

    private fun keyOf(scalar: BigInteger): VanityKey? {
        val public = hex((Point.BASE * scalar).encoded())
        // a private key is the number itself and 32 random bytes that signatures are mixed with
        val private = hex(Point.littleEndian(scalar) + ByteArray(32).also(random::nextBytes))
        return if (public.startsWith(prefix) && wellFormed(scalar)) VanityKey(private, public) else null
    }

    companion object {
        /** A thread starts afresh now and then, so that no two keys found are ever a short walk apart. */
        private const val BLOCKS_PER_WALK = 4_000_000

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

        /** A random private number of the form MeshCore's are: a multiple of 8, with bit 254 the highest set. */
        internal fun newScalar(random: SecureRandom): BigInteger = BigInteger(256, random).clearBit(255).setBit(254).clearBit(0).clearBit(1).clearBit(2)

        internal fun wellFormed(scalar: BigInteger): Boolean = scalar.bitLength() == 255 && !scalar.testBit(0) && !scalar.testBit(1) && !scalar.testBit(2)

        /** The bits of a public key's first eight bytes that [prefix] settles, and what they must be. */
        internal fun pattern(prefix: String): Pair<Long, Long> {
            var mask = 0L
            var want = 0L
            for ((i, c) in prefix.withIndex()) {
                val bit = i / 2 * 8 + if (i % 2 == 0) 4 else 0             // the first character of a pair is the upper half of its byte
                mask = mask or (0xFL shl bit)
                want = want or (c.digitToInt(16).toLong() shl bit)
            }
            return mask to want
        }
    }
}
