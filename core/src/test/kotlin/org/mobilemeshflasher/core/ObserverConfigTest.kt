package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshcore.Brokers
import org.mobilemeshflasher.core.meshcore.ConfigFile
import org.mobilemeshflasher.core.meshcore.Login
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.ObserverFields
import org.mobilemeshflasher.core.meshcore.ObserverStatus
import org.mobilemeshflasher.core.meshcore.Reading
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ObserverConfigTest {
    private val observer = FakeObserver()
    private val node = FakeMeshNode().apply { extra = observer::reply }
    private val config = NodeConfig(MeshCli(node.link, FakeClock()))

    private fun set(vararg wanted: Pair<String, String>): List<String> {
        val fields = config.observerFields()
        val current = config.readAll(fields)
        node.commands.clear()
        val results = config.write(config.changes(mapOf(*wanted), current, fields))
        assertTrue(results.all { it.ok }, results.joinToString { "${it.field.key}: ${it.message}" })
        return node.commands.toList()
    }

    @Test fun `an ordinary repeater is asked one question about it and gets none of these settings`() {
        val plain = FakeMeshNode()
        assertTrue(NodeConfig(MeshCli(plain.link, FakeClock())).observerFields().isEmpty())
        assertEquals(listOf("get wifi.ssid"), plain.commands)
    }

    @Test fun `the brokers offered are the ones the node lists, however many pages that takes`() {
        val broker = config.observerFields().first { it.key == "mqtt1.preset" }
        assertEquals(listOf("none", "analyzer-us", "analyzer-eu", "meshmapper", "meshrank", "inwmesh", "waev", "custom"), broker.choices)
        assertEquals("None", broker.inWords("none"))
    }

    @Test fun `a build that will not list its brokers is offered the ones known here`() {
        observer.listsBrokers = false
        val broker = config.observerFields().first { it.key == "mqtt1.preset" }
        assertTrue("letsmesh" !in broker.choices && "analyzer-us" in broker.choices && "waev" in broker.choices)
    }

    @Test fun `passwords and tokens are never asked for`() {
        observer.settings["mqtt3.preset"] = "custom"
        val read = config.readAll(config.observerFields())
        assertEquals(Reading.Unknown, read["wifi.pwd"])
        assertTrue(node.commands.none { "pwd" in it || "password" in it || "token" in it }, node.commands.toString())
        assertEquals(Reading.Value(""), read["mqtt3.port"], "an unset port is blank, not 0")
        assertEquals(Reading.Value(""), read["mqtt.owner"], "and so is what the node calls (not set)")
    }

    @Test fun `a login is only asked about for a broker that wants one`() {
        observer.settings["mqtt3.preset"] = "inwmesh"
        config.readAll(config.observerFields())
        assertEquals(listOf("get mqtt3.username"), node.commands.filter { Regex("""get mqtt\d\.(username|server|port)""").matches(it) })
    }

    @Test fun `setting up an observer from scratch`() {
        val sent = set("wifi.ssid" to "Barn 2.4 GHz", "wifi.pwd" to "correct horse ", "mqtt.iata" to "den", "mqtt3.preset" to "meshrank", "mqtt3.token" to "abc123")
        assertEquals(listOf("set wifi.ssid Barn 2.4 GHz", "set wifi.pwd correct horse ", "set mqtt.iata DEN", "set mqtt3.token abc123", "set mqtt3.preset meshrank"), sent)
    }

    @Test fun `a broker can move to another slot in one go`() {
        assertEquals(listOf("set mqtt2.preset none", "set mqtt1.preset analyzer-eu"), set("mqtt1.preset" to "analyzer-eu", "mqtt2.preset" to "none"))
    }

    @Test fun `a broker's details can be made one's own and changed`() {
        val mine = Brokers.named("meshomatic")!!.asCustom(3)
        assertEquals(mapOf("mqtt3.preset" to "custom", "mqtt3.server" to "wss://us-east.meshomatic.net:443/mqtt", "mqtt3.audience" to "us-east.meshomatic.net"), mine)
        val sent = set(*(mine + ("mqtt3.audience" to "map.meshomatic.net") + ("mqtt3.topic" to "meshcore/{iata}/{device}/{type}") + ("mqtt3.iata" to "rdu")).toList().toTypedArray())
        assertEquals(setOf("set mqtt3.server wss://us-east.meshomatic.net:443/mqtt", "set mqtt3.audience map.meshomatic.net", "set mqtt3.iata RDU"), sent.take(3).toSet())
        assertEquals(listOf("set mqtt3.preset custom", "set mqtt3.topic meshcore/{iata}/{device}/{type}"), sent.drop(3), "a topic is only taken by a slot that is a custom one already")
    }

    @Test fun `a broker of one's own is asked for what its kind of login needs`() {
        fun shown(vararg set: Pair<String, String>) = ObserverFields.all.mapNotNull { f -> ObserverFields.slotOf(f.key)?.takeIf { it.first == 2 }?.second?.takeIf { ObserverFields.matters(f.key) { mapOf("mqtt2.preset" to "custom", *set)[it] } } }
        assertEquals(listOf("preset", "server", "port", "audience", "username", "password", "iata", "topic"), shown())
        assertEquals(listOf("preset", "server", "audience", "iata", "topic"), shown("mqtt2.server" to "wss://host/", "mqtt2.audience" to "host"))
    }

    @Test fun `what the node says for a blank is a blank`() {
        observer.settings["mqtt3.preset"] = "custom"
        val read = config.readAll(config.observerFields())
        for (key in listOf("audience", "topic", "iata", "username")) assertEquals(Reading.Value(""), read["mqtt3.$key"], key)
    }

    @Test fun `every broker on the firmware's list is known here, and none twice`() {
        assertEquals(45, Brokers.all.size); assertEquals(45, Brokers.all.map { it.name }.toSet().size)
        val m = Brokers.named("meshomatic")!!
        assertEquals("MeshOMatic", m.title); assertEquals("wss://us-east.meshomatic.net:443/mqtt", m.address); assertEquals(Login.OWN_KEY, m.login); assertTrue(m.encrypted)
        assertTrue(Brokers.all.all { (it.login == Login.OWN_KEY) == (it.audience != null) }, "a token is made out to somebody, and only a token is")
        assertEquals(listOf(Login.TOKEN, Login.NAME_AND_PASSWORD, Login.PASSWORD, Login.NONE, Login.BUILT_IN), listOf("meshrank", "inwmesh", "mesh-chaun14", "virginiamesh", "marwoj").map { Brokers.named(it)!!.login })
        assertTrue(Brokers.all.all { it.address.length < 64 && (it.audience ?: "").length < 64 }, "so any of them fits the node's own fields")
        assertNull(Brokers.named("custom")); assertNull(Brokers.named("newer-than-this"))
        val other = Brokers.otherAddress("meshomatic")!!.asCustom(1)
        assertEquals("wss://mqtt.meshomatic.net:443/" to "map.meshomatic.net", other["mqtt1.server"] to other["mqtt1.audience"])
    }

    @Test fun `why a broker is not connected is asked of the node, and only then`() {
        observer.link = "> wifi: connected, IP: 192.168.1.23"
        observer.diagnosis = "> mqtt2: disc, dc:4, first_disc:120s, refused: not authorized (5), 12s ago, cf:3"
        node.commands.clear()
        val s = config.observerStatus()!!
        assertEquals(listOf("get mqtt2.diag"), node.commands.filter { "diag" in it })
        assertEquals(listOf(null, "The broker answered and refused: not authorized (5), 12s ago."), s.brokers.map { it.why })
        observer.link = "> wifi: disconnected"; node.commands.clear(); config.observerStatus()
        assertTrue(node.commands.none { "diag" in it }, "without Wi-Fi there is nothing to ask")
    }

    @Test fun `a diagnosis is put in words without guessing`() {
        fun why(s: String) = ObserverStatus.reason(s)
        assertEquals("Last fault: DNS failed (0x8001), 3m ago.", why("> mqtt3: disc, dc:9, first_disc:400s, DNS failed (0x8001), sock:113, 3m ago, cf:9"))
        assertEquals("Last fault: tls:0x801B, 5s ago.", why("> mqtt3: fail, tls:0x801B, mbedtls:-0x2700, 5s ago"))
        assertEquals("The broker lets it in and cuts it off again: 6 times so far. Some do that when they do not know the region code.", why("> mqtt3: disc, dc:7, first_disc:400s, no error info, cf:1"))
        assertNull(why("> mqtt3: disc, dc:7, first_disc:400s, no error info, cf:7"), "it never got in")
        assertNull(why("> mqtt3: disc, no error info")); assertNull(why("> mqtt3: bridge not running")); assertNull(why("> mqtt3: disc, dc:1, no error info, filter:2,4"))
    }

    @Test fun `a login typed for a broker that is then not used is not sent`() {
        assertEquals(listOf("set mqtt3.preset meshmapper"), set("mqtt3.preset" to "meshmapper", "mqtt3.token" to "left over"))
    }

    @Test fun `only one empty broker is shown at a time`() {
        fun shown(vararg used: Pair<String, String>) = (1..6).filter { n -> ObserverFields.matters("mqtt$n.preset") { mapOf(*used)[it] } }
        assertEquals(listOf(1), shown())
        assertEquals(listOf(1, 2, 3), shown("mqtt1.preset" to "analyzer-us", "mqtt2.preset" to "analyzer-eu"))
        assertEquals(listOf(1, 2, 3, 4, 5), shown("mqtt4.preset" to "waev"))
        assertEquals((1..6).toList(), shown("mqtt6.preset" to "waev"))
    }

    @Test fun `the rules are the firmware's`() {
        fun problem(key: String, value: String) = MeshCoreFields.byKey(key)!!.let { it.problemWith(it.normalise(value)) }
        assertNull(problem("mqtt.iata", "den")); for (own in listOf("TX-EAST", "DEN1", "XYZ")) assertNull(problem("mqtt.iata", own), "an area can have a code that is no airport's"); for (bad in listOf("DE", "DENVERCO", "123", "D N", "DÉN")) assertNotNull(problem("mqtt.iata", bad), bad)
        assertNull(problem("wifi.ssid", "x".repeat(31))); assertNotNull(problem("wifi.ssid", "x".repeat(32)))
        assertNull(problem("wifi.pwd", "x".repeat(63))); assertNotNull(problem("wifi.pwd", "x".repeat(64)))
        assertNull(problem("mqtt.owner", "aB".repeat(32))); assertNotNull(problem("mqtt.owner", "aB".repeat(16)))
        assertNotNull(problem("mqtt1.port", "70000")); assertNull(problem("mqtt1.port", "8883"))
    }

    @Test fun `an observer's settings go into a saved file and come out of it`() {
        val back = ConfigFile.parse(ConfigFile(mapOf("wifi.ssid" to "Barn", "mqtt2.preset" to "waev", "nonsense" to "x")).toJson())
        assertEquals(mapOf("wifi.ssid" to "Barn", "mqtt2.preset" to "waev"), back.settings)
    }

    @Test fun `the connection status is read`() {
        observer.link = "> wifi: connected, IP: 192.168.1.23, RSSI: -57 dBm, uptime: 1m 12s"
        val s = config.observerStatus()!!
        assertTrue(s.online); assertEquals("connected, IP: 192.168.1.23, RSSI: -57 dBm, uptime: 1m 12s", s.network)
        assertEquals(listOf("analyzer-us" to ObserverStatus.State.CONNECTED, "analyzer-eu" to ObserverStatus.State.CONNECTING), s.brokers.map { it.name to it.state })
        val stopped = ObserverStatus.parse("> wifi: Auth failed (reason: 202)", "> msgs: on (bridge not running)")
        assertTrue(!stopped.online && stopped.brokers.isEmpty()); assertEquals("The part that reports to brokers is not running.", stopped.trouble)
        assertEquals("custom" to "napping", ObserverStatus.parse("", "> msgs: on, 3: custom (napping), q:0").brokers.single().let { it.name to it.text })
    }
}
