package org.mobilemeshflasher.core.meshtastic

import java.io.ByteArrayOutputStream

/** One field of a protobuf message: its number, and its value as a number or as the bytes it carries. */
internal class PbField(val number: Int, val varint: Long?, val bytes: ByteArray?) {
    val text: String? get() = bytes?.toString(Charsets.UTF_8)
}

/**
 * Just enough of the protobuf wire format to send Meshtastic a request and read its answer: the fields of
 * a message in order, without knowing their meaning. Nested messages arrive as bytes and are read again.
 */
internal object Protobuf {
    /** The fields of [message]. Throws [IllegalArgumentException] if the bytes are not a whole message. */
    fun read(message: ByteArray): List<PbField> {
        val out = mutableListOf<PbField>()
        var at = 0
        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                require(at < message.size && shift < 64) { "protobuf: a number runs past the end" }
                val b = message[at++].toInt() and 0xFF
                value = value or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return value
                shift += 7
            }
        }
        while (at < message.size) {
            val tag = varint()
            val number = (tag ushr 3).toInt()
            require(number > 0) { "protobuf: field number 0" }
            when ((tag and 7).toInt()) {
                0 -> out += PbField(number, varint(), null)
                1 -> { require(at + 8 <= message.size) { "protobuf: cut short" }; at += 8 }
                5 -> { require(at + 4 <= message.size) { "protobuf: cut short" }; at += 4 }
                2 -> {
                    val length = varint()
                    require(length >= 0 && at + length <= message.size) { "protobuf: a field runs past the end" }
                    out += PbField(number, null, message.copyOfRange(at, at + length.toInt()))
                    at += length.toInt()
                }
                else -> throw IllegalArgumentException("protobuf: wire type ${tag and 7} is not used by Meshtastic")
            }
        }
        return out
    }

    /** A message with the one field [number] set to the whole number [value]. */
    fun varintField(number: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        fun put(v: Long) {
            var rest = v
            while (rest and 0x7FL.inv() != 0L) { out.write(((rest and 0x7F) or 0x80).toInt()); rest = rest ushr 7 }
            out.write(rest.toInt())
        }
        put((number.toLong() shl 3) or 0)
        put(value)
        return out.toByteArray()
    }
}
