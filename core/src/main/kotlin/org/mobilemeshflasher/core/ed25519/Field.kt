package org.mobilemeshflasher.core.ed25519

import java.math.BigInteger

/**
 * Whole numbers modulo 2^255 - 19, the arithmetic Ed25519 keys are made of, written for speed: a search for a key
 * does several of these multiplications for every key it looks at.
 *
 * A number is ten limbs of 26 and 25 bits by turns, the layout of the reference implementation (ref10), whose
 * multiplication and carry this follows. Numbers sit in flat arrays, each at its own offset, so that working
 * through thousands of them allocates nothing.
 */
internal object Field {
    const val LIMBS = 10
    val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)

    private fun bitsBefore(limb: Int) = (limb * 51 + 1) / 2

    fun put(value: BigInteger, o: LongArray, at: Int) {
        val v = value.mod(P)
        for (i in 0 until LIMBS) o[at + i] = v.shiftRight(bitsBefore(i)).toLong() and if (i % 2 == 0) 0x3FFFFFF else 0x1FFFFFF
    }

    fun get(a: LongArray, at: Int): BigInteger {
        var v = BigInteger.ZERO
        for (i in 0 until LIMBS) v += BigInteger.valueOf(a[at + i]).shiftLeft(bitsBefore(i))
        return v.mod(P)
    }

    /** o = a * b. The result may be written over either. Each input may be the sum or difference of two results. */
    fun multiply(o: LongArray, at: Int, a: LongArray, ai: Int, b: LongArray, bi: Int) {
        val f0 = a[ai]; val f1 = a[ai + 1]; val f2 = a[ai + 2]; val f3 = a[ai + 3]; val f4 = a[ai + 4]
        val f5 = a[ai + 5]; val f6 = a[ai + 6]; val f7 = a[ai + 7]; val f8 = a[ai + 8]; val f9 = a[ai + 9]
        val g0 = b[bi]; val g1 = b[bi + 1]; val g2 = b[bi + 2]; val g3 = b[bi + 3]; val g4 = b[bi + 4]
        val g5 = b[bi + 5]; val g6 = b[bi + 6]; val g7 = b[bi + 7]; val g8 = b[bi + 8]; val g9 = b[bi + 9]
        // a product past the top comes round again times 19, and two odd limbs meet half a bit out, hence times 2
        val m1 = 19 * g1; val m2 = 19 * g2; val m3 = 19 * g3; val m4 = 19 * g4; val m5 = 19 * g5
        val m6 = 19 * g6; val m7 = 19 * g7; val m8 = 19 * g8; val m9 = 19 * g9
        val d1 = 2 * f1; val d3 = 2 * f3; val d5 = 2 * f5; val d7 = 2 * f7; val d9 = 2 * f9
        carry(
            o, at,
            f0 * g0 + d1 * m9 + f2 * m8 + d3 * m7 + f4 * m6 + d5 * m5 + f6 * m4 + d7 * m3 + f8 * m2 + d9 * m1,
            f0 * g1 + f1 * g0 + f2 * m9 + f3 * m8 + f4 * m7 + f5 * m6 + f6 * m5 + f7 * m4 + f8 * m3 + f9 * m2,
            f0 * g2 + d1 * g1 + f2 * g0 + d3 * m9 + f4 * m8 + d5 * m7 + f6 * m6 + d7 * m5 + f8 * m4 + d9 * m3,
            f0 * g3 + f1 * g2 + f2 * g1 + f3 * g0 + f4 * m9 + f5 * m8 + f6 * m7 + f7 * m6 + f8 * m5 + f9 * m4,
            f0 * g4 + d1 * g3 + f2 * g2 + d3 * g1 + f4 * g0 + d5 * m9 + f6 * m8 + d7 * m7 + f8 * m6 + d9 * m5,
            f0 * g5 + f1 * g4 + f2 * g3 + f3 * g2 + f4 * g1 + f5 * g0 + f6 * m9 + f7 * m8 + f8 * m7 + f9 * m6,
            f0 * g6 + d1 * g5 + f2 * g4 + d3 * g3 + f4 * g2 + d5 * g1 + f6 * g0 + d7 * m9 + f8 * m8 + d9 * m7,
            f0 * g7 + f1 * g6 + f2 * g5 + f3 * g4 + f4 * g3 + f5 * g2 + f6 * g1 + f7 * g0 + f8 * m9 + f9 * m8,
            f0 * g8 + d1 * g7 + f2 * g6 + d3 * g5 + f4 * g4 + d5 * g3 + f6 * g2 + d7 * g1 + f8 * g0 + d9 * m9,
            f0 * g9 + f1 * g8 + f2 * g7 + f3 * g6 + f4 * g5 + f5 * g4 + f6 * g3 + f7 * g2 + f8 * g1 + f9 * g0,
        )
    }

    /** o = a * a, for about two thirds of the work. */
    fun square(o: LongArray, at: Int, a: LongArray, ai: Int) {
        val f0 = a[ai]; val f1 = a[ai + 1]; val f2 = a[ai + 2]; val f3 = a[ai + 3]; val f4 = a[ai + 4]
        val f5 = a[ai + 5]; val f6 = a[ai + 6]; val f7 = a[ai + 7]; val f8 = a[ai + 8]; val f9 = a[ai + 9]
        val d0 = 2 * f0; val d1 = 2 * f1; val d2 = 2 * f2; val d3 = 2 * f3; val d4 = 2 * f4; val d5 = 2 * f5; val d6 = 2 * f6; val d7 = 2 * f7
        val s5 = 38 * f5; val n6 = 19 * f6; val s7 = 38 * f7; val n8 = 19 * f8; val s9 = 38 * f9
        carry(
            o, at,
            f0 * f0 + d1 * s9 + d2 * n8 + d3 * s7 + d4 * n6 + f5 * s5,
            d0 * f1 + f2 * s9 + d3 * n8 + f4 * s7 + d5 * n6,
            d0 * f2 + d1 * f1 + d3 * s9 + d4 * n8 + d5 * s7 + f6 * n6,
            d0 * f3 + d1 * f2 + f4 * s9 + d5 * n8 + f6 * s7,
            d0 * f4 + d1 * d3 + f2 * f2 + d5 * s9 + d6 * n8 + f7 * s7,
            d0 * f5 + d1 * f4 + d2 * f3 + f6 * s9 + d7 * n8,
            d0 * f6 + d1 * d5 + d2 * f4 + d3 * f3 + d7 * s9 + f8 * n8,
            d0 * f7 + d1 * f6 + d2 * f5 + d3 * f4 + f8 * s9,
            d0 * f8 + d1 * d7 + d2 * f6 + d3 * d5 + f4 * f4 + f9 * s9,
            d0 * f9 + d1 * f8 + d2 * f7 + d3 * f6 + d4 * f5,
        )
    }

    @Suppress("LongParameterList")
    private fun carry(o: LongArray, at: Int, a0: Long, a1: Long, a2: Long, a3: Long, a4: Long, a5: Long, a6: Long, a7: Long, a8: Long, a9: Long) {
        var h0 = a0; var h1 = a1; var h2 = a2; var h3 = a3; var h4 = a4; var h5 = a5; var h6 = a6; var h7 = a7; var h8 = a8; var h9 = a9
        var c = (h0 + HALF26) shr 26; h1 += c; h0 -= c shl 26
        c = (h4 + HALF26) shr 26; h5 += c; h4 -= c shl 26
        c = (h1 + HALF25) shr 25; h2 += c; h1 -= c shl 25
        c = (h5 + HALF25) shr 25; h6 += c; h5 -= c shl 25
        c = (h2 + HALF26) shr 26; h3 += c; h2 -= c shl 26
        c = (h6 + HALF26) shr 26; h7 += c; h6 -= c shl 26
        c = (h3 + HALF25) shr 25; h4 += c; h3 -= c shl 25
        c = (h7 + HALF25) shr 25; h8 += c; h7 -= c shl 25
        c = (h4 + HALF26) shr 26; h5 += c; h4 -= c shl 26
        c = (h8 + HALF26) shr 26; h9 += c; h8 -= c shl 26
        c = (h9 + HALF25) shr 25; h0 += c * 19; h9 -= c shl 25
        c = (h0 + HALF26) shr 26; h1 += c; h0 -= c shl 26
        o[at] = h0; o[at + 1] = h1; o[at + 2] = h2; o[at + 3] = h3; o[at + 4] = h4
        o[at + 5] = h5; o[at + 6] = h6; o[at + 7] = h7; o[at + 8] = h8; o[at + 9] = h9
    }

    /**
     * The first eight bytes of a number as a key is written, lowest first, in the low byte of the answer. A limb may
     * be negative and the number a little over the modulus, so the carry through all ten is worked out first.
     */
    fun firstBytes(a: LongArray, at: Int): Long {
        val h0 = a[at]; val h1 = a[at + 1]; val h2 = a[at + 2]
        var q = (19 * a[at + 9] + HALF25) shr 25
        q = (h0 + q) shr 26
        q = (h1 + q) shr 25
        q = (h2 + q) shr 26
        q = (a[at + 3] + q) shr 25
        q = (a[at + 4] + q) shr 26
        q = (a[at + 5] + q) shr 25
        q = (a[at + 6] + q) shr 26
        q = (a[at + 7] + q) shr 25
        q = (a[at + 8] + q) shr 26
        q = (a[at + 9] + q) shr 25
        val l0 = h0 + 19 * q
        val l1 = h1 + (l0 shr 26)
        val l2 = h2 + (l1 shr 25)
        return (l0 and 0x3FFFFFF) or ((l1 and 0x1FFFFFF) shl 26) or (l2 shl 51)
    }

    /** o = 1 / a, as a to the power of the modulus less two. */
    fun invert(o: LongArray, at: Int, a: LongArray, ai: Int) {
        val t = LongArray(4 * LIMBS)
        val t0 = 0; val t1 = LIMBS; val t2 = 2 * LIMBS; val t3 = 3 * LIMBS
        fun squares(to: Int, from: Int, times: Int) { square(t, to, t, from); repeat(times - 1) { square(t, to, t, to) } }
        square(t, t0, a, ai)
        squares(t1, t0, 2); multiply(t, t1, a, ai, t, t1)
        multiply(t, t0, t, t0, t, t1)
        square(t, t2, t, t0); multiply(t, t1, t, t1, t, t2)              // 2^5 - 1
        squares(t2, t1, 5); multiply(t, t1, t, t2, t, t1)                // 2^10 - 1
        squares(t2, t1, 10); multiply(t, t2, t, t2, t, t1)               // 2^20 - 1
        squares(t3, t2, 20); multiply(t, t2, t, t3, t, t2)               // 2^40 - 1
        squares(t2, t2, 10); multiply(t, t1, t, t2, t, t1)               // 2^50 - 1
        squares(t2, t1, 50); multiply(t, t2, t, t2, t, t1)               // 2^100 - 1
        squares(t3, t2, 100); multiply(t, t2, t, t3, t, t2)              // 2^200 - 1
        squares(t2, t2, 50); multiply(t, t1, t, t2, t, t1)               // 2^250 - 1
        squares(t1, t1, 5); multiply(o, at, t, t1, t, t0)                // 2^255 - 21
    }

    private const val HALF26 = 1L shl 25
    private const val HALF25 = 1L shl 24
}
