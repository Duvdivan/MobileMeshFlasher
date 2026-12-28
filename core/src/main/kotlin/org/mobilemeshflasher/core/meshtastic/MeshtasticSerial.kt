package org.mobilemeshflasher.core.meshtastic

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.LinkReader
import org.mobilemeshflasher.core.SerialLink

/**
 * What Meshtastic firmware says about the board it runs on. [pioEnv] is the name of the firmware build
 * (one per board model), [hwModel] the hardware model number. Either can be missing: older firmware does
 * not send the build name.
 */
class MeshtasticInfo(val pioEnv: String?, val hwModel: Int?, val firmwareVersion: String?, val longName: String?)

/**
 * Asks Meshtastic firmware what it is, over its USB serial port, and changes nothing on the node.
 *
 * This is the request every Meshtastic app makes when it connects ("send me your configuration"),
 * as defined in the project's mesh.proto. Messages travel in frames: 0x94, 0xC3, the length as two
 * bytes (high first), then a protobuf message of at most 512 bytes. The node prints log text on the same
 * port until it sees a frame, so the reader looks for frames in whatever arrives.
 *
 * Field numbers used, all from mesh.proto:
 *   ToRadio     3 want_config_id, 4 disconnect
 *   FromRadio   3 my_info, 4 node_info, 7 config_complete_id, 13 metadata
 *   MyNodeInfo  1 my_node_num, 13 pio_env
 *   NodeInfo    1 num, 2 user;  User  2 long_name, 5 hw_model
 *   DeviceMetadata  1 firmware_version, 9 hw_model
 */
class MeshtasticSerial(private val link: SerialLink, private val clock: Clock = Clock.System) {
    internal val reader = LinkReader(link, clock)

    /**
     * Returns what the firmware reported, or null if no Meshtastic frame arrived. The request is sent
     * [attempts] times, [waitMs] apart, because a board that restarted when the port opened is deaf for
     * its first few seconds.
     */
    fun ask(attempts: Int = 2, waitMs: Long = 5000): MeshtasticInfo? {
        var env: String? = null
        var model: Int? = null
        var version: String? = null
        var name: String? = null
        var myNumber: Long? = null
        var heard = false
        try {
            repeat(attempts) {
                reader.clear()
                link.write(ByteArray(32) { START2.toByte() })          // wakes a sleeping node; not a frame, so ignored
                clock.sleep(100)
                link.write(frame(Protobuf.varintField(3, NONCE)))
                val deadline = clock.now() + waitMs
                while (true) {
                    val message = nextFrame(deadline) ?: break
                    val fields = try { Protobuf.read(message) } catch (e: IllegalArgumentException) { continue }
                    // Everything Meshtastic says is one of its messages inside another. A bare number is this app's own request,
                    // given back by a MeshCore command line, which echoes what it is sent.
                    if (fields.none { it.bytes != null && it.number in 2..LAST_KIND } && fields.none { it.number == 7 && it.varint == NONCE }) continue
                    heard = true
                    for (f in fields) when (f.number) {
                        3 -> f.bytes?.let { info ->
                            for (g in readOrEmpty(info)) when (g.number) {
                                1 -> myNumber = g.varint
                                13 -> env = g.text?.takeIf { it.isNotBlank() }
                            }
                        }
                        4 -> f.bytes?.let { node ->
                            val parts = readOrEmpty(node)
                            // the node sends itself first; later ones are other nodes it has heard
                            val number = parts.firstOrNull { it.number == 1 }?.varint
                            if (name == null && (myNumber == null || number == myNumber)) {
                                val user = parts.firstOrNull { it.number == 2 }?.bytes?.let { readOrEmpty(it) }.orEmpty()
                                name = user.firstOrNull { it.number == 2 }?.text
                                if (model == null) model = user.firstOrNull { it.number == 5 }?.varint?.toInt()
                            }
                        }
                        13 -> f.bytes?.let { meta ->
                            for (g in readOrEmpty(meta)) when (g.number) {
                                1 -> version = g.text
                                9 -> model = g.varint?.toInt()
                            }
                            // the node sends its own details first, ending with this; the rest is settings
                            return MeshtasticInfo(env, model, version, name)
                        }
                        7 -> if (f.varint == NONCE) return MeshtasticInfo(env, model, version, name)
                    }
                }
                if (heard) return MeshtasticInfo(env, model, version, name)
            }
            return null
        } finally {
            // tell the node this client has gone, so it stops queueing messages for it
            if (heard) runCatching { link.write(frame(Protobuf.varintField(4, 1))) }
        }
    }

    private fun readOrEmpty(bytes: ByteArray): List<PbField> =
        try { Protobuf.read(bytes) } catch (e: IllegalArgumentException) { emptyList() }

    /** The next frame's message, skipping anything that is not a frame; null once [deadline] passes. */
    internal fun nextFrame(deadline: Long): ByteArray? {
        while (true) {
            var b = reader.readByte(deadline)
            while (b != START1) { if (b < 0) return null; b = reader.readByte(deadline) }
            if (reader.readByte(deadline).also { if (it < 0) return null } != START2) continue
            val high = reader.readByte(deadline).also { if (it < 0) return null }
            val low = reader.readByte(deadline).also { if (it < 0) return null }
            val length = (high shl 8) or low
            if (length > MAX_MESSAGE) continue                      // log text that happened to hold the two marker bytes
            val message = ByteArray(length)
            for (i in 0 until length) message[i] = reader.readByte(deadline).also { if (it < 0) return null }.toByte()
            return message
        }
    }

    companion object {
        const val START1 = 0x94
        const val START2 = 0xC3
        const val MAX_MESSAGE = 512
        /** The highest field number of FromRadio in mesh.proto, with some to spare. */
        private const val LAST_KIND = 31
        /** The request id that asks for the node's own configuration without its list of other nodes. */
        const val NONCE = 69420L

        fun frame(message: ByteArray): ByteArray =
            byteArrayOf(START1.toByte(), START2.toByte(), (message.size shr 8).toByte(), message.size.toByte()) + message
    }
}
