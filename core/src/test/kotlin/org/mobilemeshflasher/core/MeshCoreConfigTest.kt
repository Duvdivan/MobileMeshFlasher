package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.mobilemeshflasher.core.meshcore.ConfigFile
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.PathHash
import org.mobilemeshflasher.core.meshcore.PowerFields
import org.mobilemeshflasher.core.meshcore.Reading
import org.mobilemeshflasher.core.meshcore.Role

class MeshCoreConfigTest {
    private fun cli(node: FakeMeshNode) = MeshCli(node.link, FakeClock())
    private val fields = MeshCoreFields.forRole(Role.REPEATER)

    // ---- the command line itself ----

    @Test fun `a reply is separated from the echoed command`() {
        val r = cli(FakeMeshNode()).send("ver")
        assertEquals(MeshCli.Reply.Text("v1.14.1 (Build: 01-Dec-2026)"), r)
    }

    @Test fun `a multi-line reply arrives whole`() {
        val r = cli(FakeMeshNode()).send("neighbors", singleLine = false) as MeshCli.Reply.Text
        assertEquals("AABBCCDD:120:44\n11223344:300:-12", r.text)
    }

    @Test fun `log lines printed by a busy node do not become the reply`() {
        val node = FakeMeshNode().apply { noise = "12:00:01 RX, len=42 (type=4, route=F) SNR=9\r\n" }
        assertEquals(MeshCli.Setting.Value("22"), cli(node).get("tx"))
    }

    @Test fun `a command with no reply returns promptly as no answer`() {
        val clock = FakeClock()
        assertIs<MeshCli.Reply.None>(MeshCli(FakeMeshNode().link, clock).send("reboot", timeoutMs = 800))
    }

    @Test fun `a setting the firmware lacks is reported as unsupported, not as a value`() {
        assertEquals(MeshCli.Setting.Unsupported, cli(FakeMeshNode()).get("ro.password"))
    }

    @Test fun `a blank setting reads as blank`() {
        assertEquals(MeshCli.Setting.Value(""), cli(FakeMeshNode()).get("guest.password"))
    }

    @Test fun `something that is not a MeshCore command line is detected`() {
        assertFalse(cli(FakeMeshNode().apply { silent = true }).isPresent())
        assertTrue(cli(FakeMeshNode()).isPresent())
    }

    // ---- reading ----

    @Test fun `node details are read`() {
        val info = NodeConfig(cli(FakeMeshNode())).info()
        assertEquals("v1.14.1 (Build: 01-Dec-2026)", info.firmware)
        assertEquals("RAK 4631", info.board)
        assertEquals(Role.REPEATER, info.role)
        assertEquals("0.9.2-OTAFIX2.2", info.bootloader)
        assertEquals(64, info.publicKey!!.length)
        assertEquals(Role.ROOM_SERVER, NodeConfig(cli(FakeMeshNode("room_server"))).info().role)
    }

    @Test fun `all settings are read, with the radio tidied and the password never asked for`() {
        val node = FakeMeshNode()
        val read = NodeConfig(cli(node)).readAll(fields)
        assertEquals(Reading.Value("910.525,62.5,7,5"), read["radio"])
        assertEquals(Reading.Value("RAK4631 Repeater"), read["name"])
        assertEquals(Reading.Value("off"), read["powersaving"])
        assertEquals(Reading.Unsupported, read["ro.password"])
        assertEquals(Reading.Unknown, read["password"])
        assertTrue(node.commands.none { it.startsWith("get password") || it.contains("prv.key") })
    }

    // ---- writing ----

    @Test fun `only settings that differ are written`() {
        val node = FakeMeshNode()
        val config = NodeConfig(cli(node))
        val current = config.readAll(fields)
        val wanted = current.filterValues { it is Reading.Value }.mapValues { (it.value as Reading.Value).value }.toMutableMap()
        wanted["name"] = "Ridge Repeater"
        wanted["tx"] = "20"
        wanted["lat"] = "39.25"
        node.commands.clear()
        val results = config.write(config.changes(wanted, current, fields))
        assertEquals(listOf("set name Ridge Repeater", "set lat 39.25", "set tx 20"), node.commands)
        assertTrue(results.all { it.ok })
        assertEquals("Ridge Repeater", node.settings["name"])
    }

    @Test fun `an unchanged radio is not rewritten just because the node reports it imprecisely`() {
        val config = NodeConfig(cli(FakeMeshNode()))
        val current = config.readAll(fields)
        assertTrue(config.changes(mapOf("radio" to "910.525,62.5,7,5"), current, fields).isEmpty())
        assertEquals(1, config.changes(mapOf("radio" to "910.525,62.5,8,5"), current, fields).size)
    }

    @Test fun `a blank admin password is left alone and a typed one is sent`() {
        val node = FakeMeshNode()
        val config = NodeConfig(cli(node))
        val current = config.readAll(fields)
        assertTrue(config.changes(mapOf("password" to ""), current, fields).isEmpty())
        val results = config.write(config.changes(mapOf("password" to "s3cret"), current, fields))
        assertTrue(results.single().ok)
        assertEquals("s3cret", node.password)
    }

    @Test fun `clearing a text setting keeps the space the firmware looks for`() {
        val node = FakeMeshNode().apply { settings["guest.password"] = "hello" }
        val config = NodeConfig(cli(node))
        val current = config.readAll(fields)
        node.commands.clear()
        val results = config.write(config.changes(mapOf("guest.password" to ""), current, fields))
        assertEquals(listOf("set guest.password "), node.commands)
        assertTrue(results.single().ok, results.single().message)
        assertEquals("", node.settings["guest.password"])
    }

    @Test fun `an invalid value stops the whole write before anything is sent`() {
        val node = FakeMeshNode()
        val config = NodeConfig(cli(node))
        val current = config.readAll(fields)
        node.commands.clear()
        val results = config.write(config.changes(mapOf("name" to "New Name", "radio" to "910.525,62.5,13,5"), current, fields))
        assertTrue(node.commands.isEmpty())
        assertFalse(results.single().ok)
        assertTrue("Spreading factor" in results.single().message)
    }

    @Test fun `a refusal from the node is reported as a failure`() {
        val node = FakeMeshNode()
        val config = NodeConfig(cli(node))
        node.settings.remove("cad")
        val results = config.write(listOf(MeshCoreFields.byKey("cad")!! to "on"))
        assertFalse(results.single().ok)
        assertTrue("unknown config" in results.single().message)
    }

    @Test fun `settings the firmware lacks are skipped when a saved file is applied`() {
        val config = NodeConfig(cli(FakeMeshNode()))
        val current = config.readAll(fields)
        assertTrue(config.changes(mapOf("ro.password" to "x"), current, fields).isEmpty())
    }

    @Test fun `power saving uses its own command`() {
        val node = FakeMeshNode()
        val config = NodeConfig(cli(node))
        val current = config.readAll(fields)
        node.commands.clear()
        val results = config.write(config.changes(mapOf("powersaving" to "on"), current, fields))
        assertEquals(listOf("powersaving on"), node.commands)
        assertTrue(results.single().ok)
    }

    @Test fun `clock and reboot`() {
        val node = FakeMeshNode()
        val config = NodeConfig(cli(node))
        assertNotNull(config.setClock(1798150000))
        assertEquals(1798150000, node.clock)
        config.reboot()
        assertTrue(node.rebooted)
    }

    // ---- validation ----

    @Test fun `field rules`() {
        fun problem(key: String, value: String) = MeshCoreFields.byKey(key)!!.problemWith(value)
        assertNull(problem("radio", "910.525,62.5,7,5"))
        assertNotNull(problem("radio", "910.525,62.5,7"))
        assertNotNull(problem("radio", "910.525,60,7,5"))
        assertNotNull(problem("radio", "9105.25,62.5,7,5"))
        assertNotNull(problem("tx", "23"))
        assertNull(problem("tx", "22"))
        assertNotNull(problem("lat", "91"))
        assertNotNull(problem("repeat", "yes"))
        assertNotNull(problem("name", "x".repeat(32)))
        assertNotNull(problem("name", "🍒".repeat(8)))              // 32 bytes
        assertNull(problem("name", "Hilltop Relay 1W🍒"))
        assertNotNull(problem("owner.info", "two\nlines"))
        assertNotNull(problem("password", "sixteen-chars-xx"))
    }

    @Test fun `room servers and repeaters get their own fields`() {
        val repeater = MeshCoreFields.forRole(Role.REPEATER).map { it.key }
        val room = MeshCoreFields.forRole(Role.ROOM_SERVER).map { it.key }
        assertTrue("ro.password" in repeater && "ro.password" !in room)
        assertTrue("allow.read.only" in room && "allow.read.only" !in repeater)
        assertTrue("name" in repeater && "name" in room)
    }

    // ---- saved files ----

    @Test fun `a Conduit's settings as a repeater leave out what is not its to set here`() {
        val fields = MeshCoreFields.conduit; val keys = fields.map { it.key }
        assertEquals(keys.size, keys.toSet().size); assertTrue(listOf("repeat", "flood.max", "txdelay", "advert.interval", "guest.password", "loop.detect", "radio", "tx", "name").all { it in keys }, "$keys")
        assertTrue(keys.none { it.startsWith("mqtt") || it.startsWith("wifi") || it in PowerFields.all.map { p -> p.key } })
        fun field(key: String) = fields.first { it.key == key }
        assertNull(field("tx").problemWith("-7")); assertNotNull(field("tx").problemWith("-10")); assertNotNull(MeshCoreFields.byKey("tx")!!.problemWith("-7"), "other nodes keep their own range")
        assertNotNull(field("advert.loc").problemWith("share")); assertTrue(!field("radio").rebootToApply)
        // its own choice of path hash counts for nothing while the site chooses
        assertTrue(!MeshCoreFields.matters(PathHash.KEY) { if (it == MeshCoreFields.PATH_HASH_AUTO) "on" else null }); assertTrue(MeshCoreFields.matters(PathHash.KEY) { if (it == MeshCoreFields.PATH_HASH_AUTO) "off" else null }); assertTrue(MeshCoreFields.matters(PathHash.KEY) { null })
        assertNotNull(MeshCoreFields.byKey(MeshCoreFields.PATH_HASH_AUTO), "so that a saved file with it is understood")
    }

    @Test fun `a saved configuration survives a round trip, awkward characters included`() {
        val settings = linkedMapOf("name" to "Ridge \"1W\" 🍒 \\ test", "radio" to "910.525,62.5,7,5", "owner.info" to "a|b", "guest.password" to "")
        val file = ConfigFile(settings, role = "repeater", firmware = "v1.14.1", savedAt = "2026-12-24T12:00:00Z", note = "tab\there")
        val back = ConfigFile.parse(file.toJson())
        assertEquals(settings, back.settings)
        assertEquals("repeater", back.role)
        assertEquals("tab\there", back.note)
    }

    @Test fun `a saved file never contains an identity`() {
        val node = FakeMeshNode()
        val read = NodeConfig(cli(node)).readAll(fields)
        val json = ConfigFile(read.filterValues { it is Reading.Value }.mapValues { (it.value as Reading.Value).value }).toJson()
        assertFalse("prv" in json || "public.key" in json || node.settings.getValue("public.key") in json)
    }

    @Test fun `files that are not configurations are refused, and unknown settings ignored`() {
        assertFailsWith<FlashException> { ConfigFile.parse("hello") }
        assertFailsWith<FlashException> { ConfigFile.parse("""{"format":"something-else","settings":{}}""") }
        assertFailsWith<FlashException> { ConfigFile.parse("""{"format":"mobilemeshflasher-node-config","version":99,"settings":{}}""") }
        val f = ConfigFile.parse("""{"format":"mobilemeshflasher-node-config","version":1,"settings":{"name":"x","prv.key":"00","erase":"1"}}""")
        assertEquals(mapOf("name" to "x"), f.settings)
    }

    @Test fun `a file loaded onto a fresh node writes exactly the differences`() {
        val donor = FakeMeshNode().apply { settings["name"] = "Hill 1"; settings["radio"] = "910.525,62.5,7,5"; settings["tx"] = "20"; settings["flood.max"] = "32" }
        val saved = NodeConfig(cli(donor)).readAll(fields).filterValues { it is Reading.Value }.mapValues { (it.value as Reading.Value).value }
        val file = ConfigFile.parse(ConfigFile(saved).toJson())
        val fresh = FakeMeshNode().apply { settings["radio"] = "869.618,62.5,8,5" }
        val config = NodeConfig(cli(fresh))
        val current = config.readAll(fields)
        fresh.commands.clear()
        val results = config.write(config.changes(file.settings, current, fields))
        assertTrue(results.all { it.ok })
        assertEquals(setOf("set name Hill 1", "set radio 910.525,62.5,7,5", "set tx 20", "set flood.max 32"), fresh.commands.toSet())
    }

    @Test fun `what says where a node is, or who runs it, stays out of the log`() {
        fun log(key: String, value: String) = MeshCoreFields.byKey(key)!!.forLog(value)
        for (key in listOf("lat", "lon", "owner.info", "wifi.ssid", "mqtt.iata", "mqtt3.iata", "mqtt.email", "mqtt.owner", "mqtt2.username")) assertEquals("(left out of the log)", log(key, "48.858"), key)
        for (key in listOf("password", "wifi.pwd", "mqtt1.password", "mqtt1.token")) assertEquals("(hidden)", log(key, "x"), key)
        assertEquals("“3 bytes”", log("path.hash.mode", "2")); assertEquals("“MeshOMatic”", log("mqtt3.preset", "meshomatic")); assertEquals("“22”", log("tx", "22"))
    }

    @Test fun `a node that was slow to start is found with other questions still on its line`() {
        val node = FakeMeshNode()
        node.write("ver\r".toByteArray()); node.write(byteArrayOf(0x94.toByte(), 0xC3.toByte(), 0, 4, 0x18)); node.commands.clear()
        assertTrue(MeshCli(node.link, FakeClock()).isPresent(attempts = 1, afterOthers = true))
        assertEquals("ver", node.commands.last())
    }

    /** Seen on a real board: one late answer, and every one after it was taken for the answer to the next question. */
    @Test fun `an answer that comes late is never taken for that to another question`() {
        for (stall in listOf(2_000L, 6_000L, 20_000L, 60_000L)) {
            val node = FakeMeshNode().apply { settings["lat"] = "48.85"; settings["lon"] = "2.29" }; val clock = FakeClock()
            val cli = MeshCli(LateLink(node, clock, mutableMapOf("get name" to stall)), clock); cli.send("ver")
            val right = mapOf("name" to "RAK4631 Repeater", "lat" to "48.85", "lon" to "2.29", "tx" to "22", "repeat" to "on", "flood.max" to "64", "role" to "repeater")
            for ((key, value) in right) when (val r = cli.get(key)) {
                is MeshCli.Setting.Value -> assertEquals(value, r.value, "$key after $stall ms")
                MeshCli.Setting.NoAnswer -> assertTrue(stall > 8000, "$key: it waits for a node that has been answering")
                else -> throw AssertionError("$key: $r")
            }
            clock.sleep(stall)
            for ((key, value) in right) assertEquals(value, (cli.get(key) as MeshCli.Setting.Value).value, "$key, once it has caught up")
        }
    }

    @Test fun `a command inside another is not taken for its repeat, nor is what is printed next for part of the answer`() {
        val node = FakeMeshNode(); val clock = FakeClock(); val cli = MeshCli(LateLink(node, clock, mutableMapOf("set name" to 20_000L)), clock); cli.send("ver")
        assertIs<MeshCli.Reply.None>(cli.send("set name Fever")); assertEquals("v1.14.1 (Build: 01-Dec-2026)", (cli.send("ver", 30_000) as MeshCli.Reply.Text).text)
        val busy = FakeLink { sent -> ("noise\r\n" + String(sent).trimEnd() + "\r\n12:00 U: RX, len=54\r\n  -> > 22\r\n12:01 U: RX, len=20\r\n").toByteArray() }
        assertEquals("22", (MeshCli(busy, FakeClock()).get("tx") as MeshCli.Setting.Value).value)
    }

    @Test fun `a node that does not repeat what it is sent is understood as well`() {
        val quiet = FakeLink { sent -> "  -> > ${String(sent).trim().substringAfter(' ')}\r\n".toByteArray() }; val cli = MeshCli(quiet, FakeClock())
        for (key in listOf("name", "tx", "lat")) assertEquals(key, (cli.get(key) as MeshCli.Setting.Value).value)
    }

    /** Reported by a user on a mesh that runs SF10: up to 2.1.1 the app read that as 1, and would not write it either. */
    @Test fun `every spreading factor, coding rate and bandwidth is read as it is`() {
        val radio = MeshCoreFields.byKey("radio")!!
        for (sf in 5..12) for (cr in 5..8) for (bw in MeshCoreFields.bandwidths) {
            val read = radio.normalise("910.5250244,$bw,$sf,$cr")
            assertEquals("910.525,$bw,$sf,$cr", read); assertNull(radio.problemWith(read))
        }
        assertEquals("920,250,10,5", radio.normalise("920.0000000,250.00,10,5"))
        for (p in MeshCoreFields.presets) { assertEquals(p.radio, radio.normalise(p.radio), p.title); assertNull(radio.problemWith(p.radio), p.title) }
    }

    @Test fun `a node on SF10 is read, left alone, and can be set to SF10`() {
        val node = FakeMeshNode(); node.settings["radio"] = "915.7999878,250.0,10,5"
        val config = NodeConfig(MeshCli(node.link, FakeClock())); val radio = listOf(MeshCoreFields.byKey("radio")!!)
        val read = config.readAll(radio)
        assertEquals(Reading.Value("915.8,250,10,5"), read["radio"])
        assertTrue(config.changes(mapOf("radio" to "915.8,250,10,5"), read, radio).isEmpty(), "nothing to write")
        node.settings["radio"] = "910.525,62.5,7,5"; node.commands.clear()
        assertTrue(config.write(config.changes(mapOf("radio" to "915.8,250,10,5"), config.readAll(radio), radio)).single().ok)
        assertEquals("set radio 915.8,250,10,5", node.commands.last())
    }
}
