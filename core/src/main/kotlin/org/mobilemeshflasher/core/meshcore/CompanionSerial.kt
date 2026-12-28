package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.LinkReader
import org.mobilemeshflasher.core.SerialLink

/** What MeshCore companion firmware says about the board it runs on. */
class CompanionInfo(val board: String?, val version: String?)

/**
 * Asks MeshCore's USB companion firmware what it is. That firmware has no text command line; it takes the
 * frames the MeshCore apps send (examples/companion_radio/MyMesh.cpp and ArduinoSerialInterface.cpp):
 *
 *   to the radio    '<', length as two bytes (low first), then the message
 *   from the radio  '>', length, message
 *
 * The one message sent is the apps' own opening question, "device query" (22), followed by the protocol
 * version the asker understands. The answer (13) carries the board's name and the firmware version. Nothing
 * stored on the radio changes. Companion firmware built for Bluetooth or Wi-Fi does not listen on USB and
 * stays silent.
 */
class CompanionSerial(private val link: SerialLink, clock: Clock = Clock.System) {
    private val reader = LinkReader(link, clock)
    private val now = clock::now

    fun ask(waitMs: Long = 1500): CompanionInfo? {
        reader.clear()
        link.write(frame(byteArrayOf(DEVICE_QUERY, PROTOCOL)))
        val deadline = now() + waitMs
        while (true) {
            val message = nextFrame(deadline) ?: return null
            if (message.isEmpty() || message[0] != DEVICE_INFO) continue
            // code, protocol version, contacts, channels, PIN (4), build date (12), board (40), version (20)
            return CompanionInfo(text(message, 20, 40), text(message, 60, 20))
        }
    }

    private fun text(message: ByteArray, at: Int, length: Int): String? {
        if (message.size <= at) return null
        val raw = message.copyOfRange(at, minOf(message.size, at + length))
        return String(raw, Charsets.UTF_8).substringBefore('\u0000').trim().takeIf { it.isNotEmpty() }
    }

    private fun nextFrame(deadline: Long): ByteArray? {
        while (true) {
            var b = reader.readByte(deadline)
            while (b != '>'.code) { if (b < 0) return null; b = reader.readByte(deadline) }
            val low = reader.readByte(deadline).also { if (it < 0) return null }
            val high = reader.readByte(deadline).also { if (it < 0) return null }
            val length = low or (high shl 8)
            if (length == 0 || length > MAX_MESSAGE) continue            // a '>' in log text, not a frame
            val message = ByteArray(length)
            for (i in 0 until length) message[i] = reader.readByte(deadline).also { if (it < 0) return null }.toByte()
            return message
        }
    }

    companion object {
        const val DEVICE_QUERY: Byte = 22
        const val DEVICE_INFO: Byte = 13
        private const val PROTOCOL: Byte = 3
        private const val MAX_MESSAGE = 512

        fun frame(message: ByteArray): ByteArray =
            byteArrayOf('<'.code.toByte(), message.size.toByte(), (message.size shr 8).toByte()) + message
    }
}
