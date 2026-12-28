package org.mobilemeshflasher.core.ed25519

import java.math.BigInteger

/**
 * Looks at the public keys of a run of private keys, each 8 more than the last, far faster than working each out
 * by itself. Adding 8 to a private key adds one fixed point to its public key, so nothing is ever multiplied out;
 * the two neighbours at the same distance either side of a point share most of the work; and the one costly step,
 * a division, is done once for a whole [BLOCK]. That comes to about six multiplications a key instead of some
 * three thousand. Steps of 8 keep the low three bits clear, as MeshCore's keys must have them.
 */
internal class KeyWalk(private val start: BigInteger) {
    private val at = LongArray(2 * L)                    // the point in the middle of the block: x, y
    private val product = LongArray(L)                   // x times y of it
    private val a = LongArray((REACH + 1) * L)
    private val b = LongArray((REACH + 1) * L)
    private val c = LongArray((REACH + 1) * L)
    private val below = LongArray((REACH + 1) * L)
    private val running = LongArray((REACH + 1) * L)
    private val t = LongArray(4 * L)
    private var blocks = 0L

    init {
        val p = Point.BASE * start
        Field.put(p.x, at, 0)
        Field.put(p.y, at, L)
    }

    /**
     * Looks at the next [BLOCK] keys. Returns the private key of one whose public key has the bits [want] where
     * [mask] is set in its first eight bytes, or null. Never one starting 00 or FF: MeshCore keeps those for itself.
     */
    fun next(mask: Long, want: Long): BigInteger? {
        val s = Steps
        var hit = NONE
        if (fits(Field.firstBytes(at, L), mask, want)) hit = 0
        Field.multiply(product, 0, at, 0, at, L)
        for (i in 0..REACH) {
            val o = i * L
            Field.multiply(a, o, at, 0, s.x, o)
            Field.multiply(b, o, at, L, s.y, o)
            Field.multiply(c, o, product, 0, s.dxy, o)
            Field.square(t, 0, c, o)
            for (k in 0 until L) below[o + k] = -t[k]
            below[o] += 1
            if (i == 0) System.arraycopy(below, 0, running, 0, L) else Field.multiply(running, o, running, o - L, below, o)
        }
        val inverse = 3 * L
        Field.invert(t, inverse, running, REACH * L)
        for (i in REACH downTo 0) {
            val o = i * L
            // t[0] = 1 / ((1 - c)(1 + c)) for this step alone
            if (i == 0) System.arraycopy(t, inverse, t, 0, L) else Field.multiply(t, 0, t, inverse, running, o - L)
            Field.multiply(t, inverse, t, inverse, below, o)
            if (i == REACH) { stride(o); continue }
            for (k in 0 until L) { t[L + k] = b[o + k] + a[o + k]; t[2 * L + k] = c[o + k] }
            t[2 * L] += 1
            Field.multiply(t, L, t, L, t, 2 * L)
            Field.multiply(t, L, t, L, t, 0)
            if (fits(Field.firstBytes(t, L), mask, want)) hit = i + 1
            for (k in 0 until L) { t[L + k] = b[o + k] - a[o + k]; t[2 * L + k] = -c[o + k] }
            t[2 * L] += 1
            Field.multiply(t, L, t, L, t, 2 * L)
            Field.multiply(t, L, t, L, t, 0)
            if (fits(Field.firstBytes(t, L), mask, want)) hit = -(i + 1)
        }
        // the middle of the next block, worked out by [stride] while its share of the division was at hand
        System.arraycopy(a, REACH * L, at, 0, L)
        System.arraycopy(b, REACH * L, at, L, L)
        val middle = blocks++ * BLOCK
        return if (hit == NONE) null else start + BigInteger.valueOf(middle + hit) * EIGHT
    }

    /** Adds the last entry of the table, a whole block, to the point in the middle. The sum is left in [a] and [b]. */
    private fun stride(o: Int) {
        val s = Steps
        Field.multiply(t, L, at, 0, s.y, o)
        Field.multiply(t, 2 * L, at, L, s.x, o)
        for (k in 0 until L) { val x = t[L + k] + t[2 * L + k]; val y = b[o + k] + a[o + k]; t[L + k] = x; t[2 * L + k] = y }
        for (k in 0 until L) { a[o + k] = -c[o + k]; b[o + k] = c[o + k] }
        a[o] += 1; b[o] += 1                                             // 1 - c, which the sum's x is short of, and 1 + c, its y
        Field.multiply(a, o, a, o, t, L)
        Field.multiply(a, o, a, o, t, 0)
        Field.multiply(b, o, b, o, t, 2 * L)
        Field.multiply(b, o, b, o, t, 0)
    }

    private fun fits(first: Long, mask: Long, want: Long): Boolean {
        if ((first xor want) and mask != 0L) return false
        val lead = first and 0xFF
        return lead != 0L && lead != 0xFFL
    }

    /** What is added to the middle of a block: 8 times the base point once, twice, and so on, and at the end a whole block's worth. */
    private object Steps {
        val x = LongArray((REACH + 1) * L)
        val y = LongArray((REACH + 1) * L)
        /** x times y times the curve's constant. */
        val dxy = LongArray((REACH + 1) * L)

        init {
            val one = Point.BASE * EIGHT
            var p = one
            for (i in 0 until REACH) { put(i, p); p += one }
            put(REACH, one * BigInteger.valueOf(BLOCK.toLong()))
        }

        private fun put(i: Int, p: Point) {
            Field.put(p.x, x, i * L)
            Field.put(p.y, y, i * L)
            Field.put(p.x * p.y % Field.P * Point.D, dxy, i * L)
        }
    }

    companion object {
        private const val L = Field.LIMBS
        private const val REACH = 256
        /** How many keys one call of [next] looks at: the middle one and [REACH] either side. */
        const val BLOCK = 2 * REACH + 1
        private const val NONE = Int.MIN_VALUE
        val EIGHT: BigInteger = BigInteger.valueOf(8)
    }
}
