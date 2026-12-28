package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware
import org.mobilemeshflasher.core.meshtastic.MeshtasticInfo
import org.mobilemeshflasher.core.meshtastic.MeshtasticSerial
import org.mobilemeshflasher.core.meshtastic.Protobuf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The golden files are built by Meshtastic's own Python library (tools/make_meshtastic_goldens.py). */
class MeshtasticTest {
    private val wantConfig = golden("meshtastic_want_config.bin")
    private val disconnect = golden("meshtastic_disconnect.bin")
    private val wake = ByteArray(32) { 0xC3.toByte() }

    /** A node that answers the configuration request with [reply] and says nothing to anything else. */
    private fun node(reply: ByteArray) = FakeLink { written -> if (written.contentEquals(wantConfig)) reply else ByteArray(0) }

    @Test fun `the request and the goodbye are the frames the official library sends`() {
        assertContentEquals(wantConfig, MeshtasticSerial.frame(Protobuf.varintField(3, MeshtasticSerial.NONCE)))
        assertContentEquals(disconnect, MeshtasticSerial.frame(Protobuf.varintField(4, 1)))
    }

    @Test fun `a current node names its build, model and version`() {
        val link = node(golden("meshtastic_reply_new.bin"))
        val info = assertNotNull(MeshtasticSerial(link, FakeClock()).ask())
        assertEquals("heltec-v3", info.pioEnv)
        assertEquals(43, info.hwModel)
        assertEquals("2.7.26.abc1234", info.firmwareVersion)
        assertEquals("Test Node One", info.longName)
        // only the wake-up bytes, the request and the goodbye were ever sent: nothing that changes a setting
        assertContentEquals(wake + wantConfig + disconnect, link.written.toByteArray())
    }

    @Test fun `old firmware gives its model from its own node entry, not a neighbour's`() {
        val info = assertNotNull(MeshtasticSerial(node(golden("meshtastic_reply_old.bin")), FakeClock()).ask())
        assertNull(info.pioEnv)
        assertEquals(4, info.hwModel)                 // TBEAM, not the RAK4631 listed after it
        assertEquals("Old Beam", info.longName)
        assertNull(info.firmwareVersion)
    }

    @Test fun `a board that says nothing, or only text, is not Meshtastic`() {
        val silent = FakeLink()
        assertNull(MeshtasticSerial(silent, FakeClock()).ask())
        assertContentEquals(wake + wantConfig + wake + wantConfig, silent.written.toByteArray(), "asked twice, and no goodbye to a board that never answered")
        val text = FakeLink { "  -> Unknown command\r\n".toByteArray() }
        assertNull(MeshtasticSerial(text, FakeClock()).ask())
    }

    @Test fun `a command line that gives the question back is not Meshtastic`() {
        // a MeshCore node that was still starting when it was asked, and then echoed everything it had been sent
        val echo = object : FakeLink({ written -> written }) {}
        assertNull(MeshtasticSerial(echo, FakeClock()).ask(attempts = 1))
        assertContentEquals(wake + wantConfig, echo.written.toByteArray(), "and it is not sent a goodbye")
        assertNull(MeshtasticSerial(FakeLink { written -> "Repeater ID: A1\r\nver\r\n".toByteArray() + written + "\r\n  -> Unknown command\r\n".toByteArray() }, FakeClock()).ask())
    }

    @Test fun `an answer arriving a byte at a time, or cut short, is still read`() {
        val reply = golden("meshtastic_reply_new.bin")
        var pending = ByteArray(0)
        val dribble = object : FakeLink() {
            override fun write(data: ByteArray) { super.write(data); if (data.contentEquals(wantConfig)) pending += reply }
            override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                if (pending.isEmpty()) return 0
                buffer[0] = pending[0]; pending = pending.copyOfRange(1, pending.size); return 1
            }
            override fun discardInput() { pending = ByteArray(0) }
        }
        assertEquals("heltec-v3", MeshtasticSerial(dribble, FakeClock()).ask()?.pioEnv)

        // cut off before the end: the build name had already arrived, so it is still reported
        val cut = reply.copyOf(reply.size - 60)
        val info = assertNotNull(MeshtasticSerial(node(cut), FakeClock()).ask())
        assertEquals("heltec-v3", info.pioEnv)
    }

    @Test fun `malformed protobuf is refused, not misread`() {
        assertFailsWith<IllegalArgumentException> { Protobuf.read(byteArrayOf(0x1A, 0x05, 0x01)) }       // says 5 bytes, has 1
        assertFailsWith<IllegalArgumentException> { Protobuf.read(byteArrayOf(0x08, 0x80.toByte())) }     // number never ends
        assertEquals(emptyList(), Protobuf.read(ByteArray(0)))
    }

    @Test fun `a build name finds its one board`() {
        val found = MeshtasticHardware.find(MeshtasticInfo("heltec-v3", 43, null, null))
        assertTrue(found.exact)
        assertEquals(listOf("Heltec v3"), found.boards.map { it.label })
        // a build for another screen interface is the same board
        val deck = MeshtasticHardware.find(MeshtasticInfo("t-deck-tft", null, null, null))
        assertTrue(deck.exact)
        assertEquals(listOf("LilyGo T-Deck"), deck.boards.map { it.label })
        assertTrue("built for the Heltec V3" in MeshtasticHardware.describe(MeshtasticInfo("heltec-v3", 43, "2.7.26", null)))
    }

    @Test fun `without a build name the model number is used, and says so when boards share it`() {
        val beam = MeshtasticHardware.find(MeshtasticInfo(null, 4, null, null))
        assertTrue(!beam.exact && beam.boards.any { it.label == "LILYGO T-Beam" }, beam.boards.toString())
        // an unknown build name falls back to the number
        assertEquals(beam.boards.map { it.id }, MeshtasticHardware.find(MeshtasticInfo("somebodys-own-build", 4, null, null)).boards.map { it.id })
        // "not set" and "private hardware" name nothing
        for (model in listOf(0, 255, null)) assertEquals(emptyList(), MeshtasticHardware.find(MeshtasticInfo(null, model, null, null)).boards)
        assertTrue("did not say which board" in MeshtasticHardware.describe(MeshtasticInfo(null, 255, null, null)))
        val shared = MeshtasticHardware.targets.groupBy { it.hwModel }.values.filter { g -> g.mapNotNull { it.boardId }.distinct().size > 1 }
        println("Meshtastic targets: ${MeshtasticHardware.targets.size}; model numbers shared by more than one board in the list: ${shared.size} " +
            shared.map { g -> g.map { it.name }.distinct() })
    }

    @Test fun `the device list's model numbers are the protocol's, and every target has its board`() {
        val official = String(golden("meshtastic_hw_models.txt")).lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=').toInt() }
        assertTrue(official.size > 100)
        var checked = 0
        for (t in MeshtasticHardware.targets) {
            official[t.slug]?.let { assertEquals(it, t.hwModel, "${t.target} (${t.slug})"); checked++ }
            if (t.boardId != null) assertNotNull(Boards.byId(t.boardId!!), "${t.target} points at a board that is not in the list")
        }
        val flashed = MeshtasticHardware.targets.count { it.boardId != null }
        assertTrue(checked > 100 && flashed > 110, "checked $checked, flashed $flashed")
        println("Meshtastic model numbers checked against the protocol: $checked of ${MeshtasticHardware.targets.size}")
    }
}
