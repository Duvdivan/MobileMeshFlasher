package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshtastic.MeshtasticNode
import org.mobilemeshflasher.core.meshtastic.MeshtasticSettings
import org.mobilemeshflasher.core.meshtastic.PbMessage
import org.mobilemeshflasher.core.meshtastic.Reporting
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The settings and the expected messages are built by Meshtastic's own Python library (tools/make_meshtastic_goldens.py). */
class MeshtasticReportingTest {
    private val wantConfig = golden("meshtastic_want_config.bin")

    private fun node(reply: ByteArray) = FakeLink { written -> if (written.contentEquals(wantConfig)) reply else ByteArray(0) }
    private fun settings(): MeshtasticSettings = assertNotNull(MeshtasticNode(node(golden("meshtastic_reply_settings.bin")), FakeClock()).read())
    private val wanted get() = settings().reporting.let { r ->
        r.copy(wifi = true, network = "Barn", networkPassword = "correct horse", on = true, server = " mqtt.example.org ", user = "hill", password = "s3cret", root = "msh/US/CO", onMap = true,
            channels = r.channels.map { if (it.primary) it.copy(uplink = true) else it })
    }

    @Test fun `a node's settings are read, and no more channels than it uses`() {
        val s = settings()
        assertEquals(0xA1B2C3D4, s.number); assertEquals("heltec-v3", s.info.pioEnv); assertEquals("Test Node One", s.info.longName); assertEquals("2.7.26.abc1234", s.info.firmwareVersion)
        assertTrue(s.hasWifi && !s.hasEthernet && !s.managed && s.hasNetworkPassword && s.hasPassword)
        val r = s.reporting
        assertEquals("Old net" to false, r.network to r.wifi); assertTrue(!r.on && !r.ownServer && !r.onMap && !r.throughPhone); assertEquals("msh/US", r.root)
        assertEquals(listOf("Primary channel" to false, "hills" to false), r.channels.map { it.title to it.uplink })
        assertNull(r.networkPassword); assertNull(r.password)
    }

    @Test fun `what is sent to have it report is what the official library would send`() {
        val s = settings()
        val link = FakeLink()
        MeshtasticNode(link, FakeClock(), firstPacket = 1000).send(s.number, s.messages(wanted))
        // among it the time server, the fixed address, how exact the place is and the channel's own settings, untouched
        assertContentEquals(golden("meshtastic_set_reporting.bin"), link.written.toByteArray())
    }

    @Test fun `only what changes is sent, and nothing when nothing does`() {
        val s = settings()
        assertTrue(s.messages(s.reporting).isEmpty() && s.changes(s.reporting).isEmpty())
        assertTrue(s.messages(s.reporting.copy(networkPassword = "old secret", password = "large4cats")).isEmpty(), "the passwords it has already")
        val one = s.messages(s.reporting.copy(channels = s.reporting.channels.map { it.copy(uplink = !it.primary) }))
        assertEquals(listOf(true, false, true), listOf(one.first().flag(64), one[1].has(34) || one[1].has(35), one.last().flag(65))); assertEquals(3, one.size)
        val channel = one[1].message(33)!!
        assertEquals(1, channel.number(1)); assertTrue(channel.message(2)!!.flag(5) && channel.message(2)!!.flag(6)); assertEquals("hills", channel.message(2)!!.text(3))
        assertContentEquals(ByteArray(32) { it.toByte() }, channel.message(2)!!.bytes(2), "its key is left alone")
    }

    @Test fun `the changes are put in words, without the passwords`() {
        val words = settings().changes(wanted).associate { it.label to (it.from to it.to) }
        assertEquals("Off" to "On", words["Wi-Fi"]); assertEquals("Old net" to "Barn", words["Wi-Fi name"]); assertEquals(null to "Will be changed", words["Wi-Fi password"])
        assertEquals("mqtt.meshtastic.org" to "mqtt.example.org", words["Server"]); assertEquals("Off" to "On", words["Report Primary channel"]); assertEquals("Off" to "On", words["On the map"])
        assertTrue(words.values.none { "horse" in it.second || "s3cret" in it.second })
    }

    @Test fun `leaving the map takes back the consent as well`() {
        val on = PbMessage().set(1, true).set(10, true).set(11, PbMessage().set(2, 13L).set(3, true))
        val s = MeshtasticSettings(1, settings().info, true, false, false, PbMessage(), on, emptyList())
        assertTrue(s.reporting.onMap)
        val m = s.messages(s.reporting.copy(onMap = false))[1].message(35)!!.message(1)!!
        assertTrue(!m.flag(10) && !m.message(11)!!.flag(3)); assertEquals(13, m.message(11)!!.number(2))
    }

    @Test fun `what the firmware would drop or do nothing with is refused`() {
        val good = Reporting(wifi = true, network = "Barn", on = true, channels = wanted.channels)
        assertNull(good.problem()); assertNull(Reporting().problem()); assertNull(good.withPublicServer().problem())
        for (bad in listOf(good.copy(network = ""), good.copy(network = "x".repeat(33)), good.copy(networkPassword = "x".repeat(65)), good.copy(server = "x".repeat(64)), good.copy(password = "x".repeat(32)), good.copy(root = "x".repeat(32)),
            good.copy(server = "mqtt://host"), good.copy(server = "my host"), good.copy(server = "mqtt.meshtastic.org:1884"), good.copy(channels = emptyList()), good.withOwnServer(), Reporting(onMap = true))) assertNotNull(bad.problem(), bad.toString())
        assertNull(good.copy(channels = emptyList(), onMap = true).problem()); assertNull(good.copy(server = "mqtt.example.org:1884").problem())
    }

    @Test fun `its connection is read out of whatever else it is saying`() {
        val link = FakeLink { golden("meshtastic_connection.bin") }
        val c = assertNotNull(MeshtasticNode(link, FakeClock(), firstPacket = 1000).connection(0xA1B2C3D4))
        assertTrue(c.network && c.server); assertEquals("Barn", c.wifi); assertEquals("192.168.1.23", c.address); assertEquals(-61, c.signal)
        assertNull(MeshtasticNode(FakeLink(), FakeClock()).connection(1))
    }

    @Test fun `a node that cannot do this is told apart from one that says nothing`() {
        assertNull(MeshtasticNode(FakeLink(), FakeClock()).read())
        assertNull(MeshtasticNode(FakeLink { it }, FakeClock()).read(), "a MeshCore command line gives the question back")
        assertFailsWith<FlashException> { MeshtasticNode(node(golden("meshtastic_reply_old.bin")), FakeClock()).read() }
        assertTrue("without MQTT" in assertFailsWith<FlashException> { MeshtasticNode(node(golden("meshtastic_reply_new.bin")), FakeClock()).read() }.message!!)
    }

    @Test fun `a message survives being read and written, and a damaged one is not read`() {
        val m = PbMessage().set(1, 300L).set(3, "abc").setFixed32(6, 0xFFFFFFFF).set(2000, true)
        assertContentEquals(m.toByteArray(), PbMessage.read(m.toByteArray())!!.toByteArray()); assertEquals(0xFFFFFFFF, m.fixed32(6)); assertEquals(300, m.number(1))
        for (n in 1 until m.toByteArray().size) PbMessage.read(m.toByteArray().copyOf(n))                     // cut anywhere, it may be null but must not throw
        assertNull(PbMessage.read(byteArrayOf(0x0A, 0x05, 1))); assertNull(PbMessage.read(byteArrayOf(0x08))); assertNull(PbMessage.read(byteArrayOf(0x0B)))
        assertNull(PbMessage.read(byteArrayOf(0x0A) + ByteArray(9) { 0xFF.toByte() } + byteArrayOf(1)))
    }
}
