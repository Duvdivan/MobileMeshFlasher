package org.mobilemeshflasher.core.ed25519

import java.math.BigInteger

/** A point on the Ed25519 curve. Plain and slow: for setting a search up and for checking what it finds. */
internal class Point(val x: BigInteger, val y: BigInteger) {
    operator fun plus(o: Point): Point {
        val a = x * o.x % P
        val b = y * o.y % P
        val c = D * a % P * b % P
        return Point((x * o.y + y * o.x) * (ONE + c).modInverse(P) % P, (b + a) * (ONE - c).mod(P).modInverse(P) % P)
    }

    /** This point [scalar] times over. */
    operator fun times(scalar: BigInteger): Point {
        var sum = NOTHING
        for (bit in scalar.bitLength() - 1 downTo 0) {
            sum += sum
            if (scalar.testBit(bit)) sum += this
        }
        return sum
    }

    /** The 32 bytes a public key is written as: y lowest byte first, with the last bit of x on top. */
    fun encoded(): ByteArray = littleEndian(if (x.testBit(0)) y.setBit(255) else y)

    companion object {
        private val ONE = BigInteger.ONE
        private val P = Field.P
        val D: BigInteger = BigInteger.valueOf(-121665).mod(P) * BigInteger.valueOf(121666).modInverse(P) % P
        private val NOTHING = Point(BigInteger.ZERO, ONE)

        /** The point every key is a multiple of. */
        val BASE = Point(
            BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
            BigInteger.valueOf(4) * BigInteger.valueOf(5).modInverse(P) % P,
        )

        fun littleEndian(value: BigInteger): ByteArray = ByteArray(32) { value.shiftRight(8 * it).toInt().toByte() }
    }
}
