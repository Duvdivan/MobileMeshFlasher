package org.mobilemeshflasher.core.meshtastic

import java.io.ByteArrayOutputStream

/**
 * A protobuf message of which some fields can be changed and all others stay byte for byte as they were, those this app
 * does not know among them. A node's settings are written back whole, so nothing in them may get lost on the way.
 */
class PbMessage private constructor(private val fields: MutableList<Field>) {
    /** [value] is what follows the tag; for a field of bytes, without their length. */
    private class Field(val number: Int, val wire: Int, val value: ByteArray)

    constructor() : this(mutableListOf())

    private fun last(number: Int, wire: Int) = fields.lastOrNull { it.number == number && it.wire == wire }?.value

    fun bytes(number: Int): ByteArray? = last(number, BYTES)
    fun text(number: Int): String = bytes(number)?.toString(Charsets.UTF_8).orEmpty()
    fun number(number: Int): Long = last(number, VARINT)?.let { varint(it, 0).first } ?: 0
    fun flag(number: Int): Boolean = number(number) != 0L
    fun fixed32(number: Int): Long = last(number, FIXED32)?.let { b -> (0 until 4).sumOf { (b[it].toLong() and 0xFF) shl (8 * it) } } ?: 0
    fun has(number: Int): Boolean = fields.any { it.number == number }
    /** The message in field [number], or null if there is none or it is damaged. */
    fun message(number: Int): PbMessage? = bytes(number)?.let(::read)

    /** Puts [value] in its place by number, as every protobuf writer does; so is leaving out a default value, which is null here. */
    private fun put(number: Int, wire: Int, value: ByteArray?) {
        fields.removeAll { it.number == number }
        if (value != null) fields.add(fields.indexOfFirst { it.number > number }.let { if (it < 0) fields.size else it }, Field(number, wire, value))
    }

    fun set(number: Int, value: Long) = apply { put(number, VARINT, if (value == 0L) null else varint(value)) }
    fun set(number: Int, value: Boolean) = set(number, if (value) 1L else 0L)
    fun set(number: Int, value: String) = apply { put(number, BYTES, value.toByteArray(Charsets.UTF_8).takeIf { it.isNotEmpty() }) }
    fun setFixed32(number: Int, value: Long) = apply { put(number, FIXED32, ByteArray(4) { (value shr (8 * it)).toByte() }) }
    /** A message is written even if it is empty: that it is there can mean something. */
    fun set(number: Int, value: PbMessage) = apply { put(number, BYTES, value.toByteArray()) }

    fun copy() = PbMessage(fields.toMutableList())

    fun toByteArray(): ByteArray {
        val out = ByteArrayOutputStream()
        for (f in fields) {
            out.write(varint((f.number.toLong() shl 3) or f.wire.toLong()))
            if (f.wire == BYTES) out.write(varint(f.value.size.toLong()))
            out.write(f.value)
        }
        return out.toByteArray()
    }

    companion object {
        private const val VARINT = 0
        private const val FIXED64 = 1
        private const val BYTES = 2
        private const val FIXED32 = 5

        private fun varint(value: Long): ByteArray {
            val out = ByteArrayOutputStream()
            var rest = value
            while (rest and 0x7FL.inv() != 0L) { out.write(((rest and 0x7F) or 0x80).toInt()); rest = rest ushr 7 }
            out.write(rest.toInt())
            return out.toByteArray()
        }

        /** The number at [from] and where it ends; the end is -1 if it has none. */
        private fun varint(b: ByteArray, from: Int): Pair<Long, Int> {
            var value = 0L
            var shift = 0
            var at = from
            while (at < b.size && shift < 64) {
                val x = b[at++].toInt()
                value = value or ((x and 0x7F).toLong() shl shift)
                if (x and 0x80 == 0) return value to at
                shift += 7
            }
            return 0L to -1
        }

        /** Null if [data] is not a whole message. */
        fun read(data: ByteArray): PbMessage? {
            val fields = mutableListOf<Field>()
            var at = 0
            while (at < data.size) {
                val (tag, body) = varint(data, at)
                val number = (tag ushr 3).toInt()
                if (body < 0 || number <= 0) return null
                val wire = (tag and 7).toInt()
                var from = body
                val end = when (wire) {
                    VARINT -> varint(data, body).second
                    FIXED64 -> body + 8
                    FIXED32 -> body + 4
                    BYTES -> { val (length, start) = varint(data, body); if (start < 0 || length !in 0..data.size) return null; from = start; start + length.toInt() }
                    else -> return null
                }
                if (end < 0 || end > data.size) return null
                fields += Field(number, wire, data.copyOfRange(from, end))
                at = end
            }
            return PbMessage(fields)
        }
    }
}
