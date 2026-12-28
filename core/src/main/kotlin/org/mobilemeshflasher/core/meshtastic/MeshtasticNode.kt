package org.mobilemeshflasher.core.meshtastic

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.SerialLink

/** How a node's own connection is doing, in what it reports of it. */
class MeshtasticConnection(val network: Boolean, val server: Boolean, /** The name of the Wi-Fi network; null for one on a network cable. */ val wifi: String?, val address: String?, val signal: Int?)

/**
 * Reads and changes a Meshtastic node's settings over its USB serial port, with the messages the project's own apps
 * use: the node sends all its settings when it is asked for its configuration, and takes new ones as admin messages
 * addressed to itself. Over USB those need no key, unless the node is managed by somebody.
 */
class MeshtasticNode(private val link: SerialLink, private val clock: Clock = Clock.System, firstPacket: Long = (System.nanoTime() ushr 8) and 0x3FFFFFFF) {
    private val serial = MeshtasticSerial(link, clock)
    private var packetId = firstPacket

    /** Asks for the settings; null if the node does not speak Meshtastic, or not within [waitMs]. */
    fun read(waitMs: Long = 8000): MeshtasticSettings? {
        serial.reader.clear()
        link.write(ByteArray(32) { MeshtasticSerial.START2.toByte() })
        clock.sleep(100)
        link.write(MeshtasticSerial.frame(PbMessage().set(3, MeshtasticSerial.NONCE).toByteArray()))
        var number = 0L
        var env: String? = null; var model: Int? = null; var version: String? = null; var name: String? = null
        var wifi = false; var ethernet = false; var managed = false
        var network: PbMessage? = null; var mqtt: PbMessage? = null
        val channels = mutableListOf<PbMessage>()
        val deadline = clock.now() + waitMs
        while (true) {
            val m = PbMessage.read(serial.nextFrame(deadline) ?: break) ?: continue
            m.message(3)?.let { number = it.number(1); env = it.text(13).ifBlank { null } }
            m.message(4)?.let { n -> if (n.number(1) == number) n.message(2)?.let { name = it.text(2); if (model == null) model = it.number(5).toInt() } }
            m.message(13)?.let { version = it.text(1); wifi = it.flag(4); ethernet = it.flag(6); model = it.number(9).toInt() }
            m.message(5)?.let { c -> c.message(4)?.let { network = it }; c.message(8)?.let { managed = it.flag(4) } }
            m.message(9)?.message(1)?.let { mqtt = it }
            m.message(10)?.let { channels += it }
            if (m.number(7) == MeshtasticSerial.NONCE) {
                if (number == 0L || version == null) throw FlashException("This node's firmware is too old for this. Update it, or set it up in the Meshtastic app.")
                // settings that are all at their defaults arrive as empty messages, and are there all the same
                return MeshtasticSettings(number, MeshtasticInfo(env, model, version, name), wifi, ethernet, managed,
                    network ?: PbMessage(), mqtt ?: throw FlashException("This node's firmware was built without MQTT, so it cannot report to a server."), channels.sortedBy { it.number(1) })
            }
        }
        return null
    }

    /** ToRadio with [admin] as a packet from this end of the cable to node [to]. */
    internal fun packet(to: Long, admin: PbMessage, wantResponse: Boolean = false): ByteArray {
        packetId = (packetId + 1) and 0x7FFFFFFF
        val data = PbMessage().set(1, ADMIN_APP).set(2, admin).set(3, wantResponse)
        return MeshtasticSerial.frame(PbMessage().set(1, PbMessage().setFixed32(2, to).set(4, data).setFixed32(6, packetId).set(10, true)).toByteArray())
    }

    /**
     * Sends [messages] one after another, each once the node has said it has the one before, or after a second. The node
     * saves them when the last one, which ends the transaction, arrives, and restarts some seconds later.
     */
    fun send(to: Long, messages: List<PbMessage>, progress: (Int) -> Unit = {}) {
        messages.forEachIndexed { i, admin ->
            link.write(packet(to, admin))
            val deadline = clock.now() + 1000
            while (true) {
                val m = PbMessage.read(serial.nextFrame(deadline) ?: break) ?: continue
                if (m.message(11)?.number(4) == packetId) break                       // QueueStatus for this packet
            }
            clock.sleep(60)
            progress((i + 1) * 100 / messages.size)
        }
    }

    /** Asks how the node's own Wi-Fi or network cable, and its connection to the server, are doing; null if it does not say. */
    fun connection(to: Long, waitMs: Long = 3000): MeshtasticConnection? {
        link.write(packet(to, PbMessage().set(MeshtasticSettings.GET_CONNECTION_STATUS, true), wantResponse = true))
        val deadline = clock.now() + waitMs
        while (true) {
            val data = PbMessage.read(serial.nextFrame(deadline) ?: return null)?.message(2)?.message(4) ?: continue
            if (data.number(1) != ADMIN_APP) continue
            val said = data.message(2)?.message(MeshtasticSettings.CONNECTION_STATUS) ?: continue
            val wifi = said.message(1)
            val s = (wifi ?: said.message(2))?.message(1) ?: return MeshtasticConnection(false, false, wifi?.text(2), null, null)
            val ip = s.fixed32(1)
            return MeshtasticConnection(s.flag(2), s.flag(3), wifi?.text(2), if (ip == 0L) null else (0 until 4).joinToString(".") { ((ip shr (8 * it)) and 0xFF).toString() }, wifi?.number(3)?.toInt()?.takeIf { it != 0 })
        }
    }

    /** Tells the node this client has gone, so that it stops queueing messages for it. */
    fun goodbye() { runCatching { link.write(MeshtasticSerial.frame(PbMessage().set(4, true).toByteArray())) } }

    private companion object { const val ADMIN_APP = 6L }
}
