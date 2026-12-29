package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.conduit.ConduitClaim
import org.mobilemeshflasher.core.conduit.ConduitFeed
import org.mobilemeshflasher.core.conduit.ConduitNode
import org.mobilemeshflasher.core.conduit.ConduitSetup
import org.mobilemeshflasher.core.conduit.ConduitWifi
import org.mobilemeshflasher.core.esp.EspImage
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A pretend Conduit: MeshCore's command line, with what MeshOMatic's firmware adds to it. The lists are made up, in the shape of the site's. */
class ConduitTest {
    private class FakeConduit(private val clock: FakeClock, private val networks: Map<String, String> = mapOf("Barn" to "correct horse"), /** Seconds until it answers. */ private val slow: Long = 0) {
        val node = FakeMeshNode()
        val held get() = node.settings
        var wifiPassword = ""
        var wifi = "> disconnected (code: 6)"
        val link = object : SerialLink by node {
            private var greeted = false
            override fun write(data: ByteArray) { if (clock.now() >= slow * 1000) node.write(data) }
            override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                if (!greeted && clock.now() >= slow * 1000) { greeted = true; val hello = "[FS] formatted\r\n[claim] new pairing code: K7Q2ZP\r\n".toByteArray(); hello.copyInto(buffer); return hello.size }
                val n = node.read(buffer, timeoutMs); if (n == 0) clock.sleep(timeoutMs.toLong()); return n
            }
            override fun discardInput() {}
        }
        init {
            held["name"] = "MeshOMatic Conduit"; held["radio"] = "869.6179810,62.5,8,8"; held["tx"] = "-7"; held["mqtt.iata"] = "XXX"; held["wifi.ssid"] = ""; held["mqtt.tx"] = "advert"; held["dutycycle"] = "10.0%"
            node.password = "changeme"
            node.extra = { c -> when {
                c == "info" -> { node.noise = "{\"hw_tag\":\"heltec-v4-s3\",\"mac\":\"020000000001\",\"fw_version\":\"2026-12-26.abc\",\"fw_channel\":\"conduit-heltec-v4\",\"radio_range_mhz\":[150.0,960.0]}\r\n"; "(OK - info)" }
                c == "get wifi.status" -> wifi
                c == "wifi.reconnect" -> { wifi = if (held["wifi.ssid"] !in networks) "> no_ssid: SSID not found (reason: 201)" else if (networks[held["wifi.ssid"]] != wifiPassword) "> disconnected: auth failed (check password) (reason: 202)" else "> connected, IP: 192.168.1.57, RSSI: -61 dBm, uptime: 3s"; "OK - WiFi.begin() called with SSID '${held["wifi.ssid"]}' (watch wifi.status)" }
                c.startsWith("set wifi.pwd ") -> { wifiPassword = c.removePrefix("set wifi.pwd "); "OK" }
                c.startsWith("set dutycycle ") -> { held["dutycycle"] = c.substringAfterLast(' ') + ".0%"; "OK - ${held["dutycycle"]}" }
                c.startsWith("set tx ") -> { held["tx"] = c.substringAfterLast(' '); "OK" }
                c.startsWith("time ") -> "(ERR: clock cannot go backwards)"
                else -> { node.noise = ""; null }
            } }
        }
    }

    private val wanted = ConduitSetup(name = "Garage Conduit", region = "DEN", radio = "910.525,62.5,7,5", dutyPercent = 50, power = -7, network = "Barn", networkPassword = "correct horse", password = "hill7top", latitude = "48.8584", longitude = "2.2945")

    @Test fun `a new Conduit is waited for, and its code is caught while it starts`() {
        val clock = FakeClock(); val c = FakeConduit(clock, slow = 12); val node = ConduitNode(c.link, clock)
        val info = assertNotNull(node.await(60_000))
        assertEquals("heltec-v4-s3", info.hardware); assertEquals("2026-12-26.abc", info.version); assertEquals("K7Q2ZP", node.code)
        val now = node.read()
        assertEquals(listOf("MeshOMatic Conduit", "", "869.618,62.5,8,8", "", ""), listOf(now.name, now.region, now.radio, now.network, now.latitude)); assertEquals(-7, now.power)
    }

    @Test fun `it is set up and joins the Wi-Fi`() {
        val clock = FakeClock(); val c = FakeConduit(clock); val node = ConduitNode(c.link, clock); node.await(5000)
        val steps = mutableListOf<String>(); node.write(wanted, 1_800_000_000, step = { steps += it }); node.join(wanted)
        assertEquals("192.168.1.57", (node.awaitWifi() as ConduitWifi.Joined).address)
        assertEquals(listOf("Garage Conduit", "DEN", "910.525,62.5,7,5", "50.0%", "-7", "on", "48.8584", "2.2945", "Barn"), listOf("name", "mqtt.iata", "radio", "dutycycle", "tx", "mqtt.tx", "lat", "lon", "wifi.ssid").map { c.held[it] })
        assertEquals("hill7top" to "correct horse", c.node.password to c.wifiPassword)
        assertTrue(c.node.commands.none { it.startsWith("get wifi.pwd") || "prv.key" in it || "tx.unlock" in it }, "no secret is asked for, and no limit lifted")
        assertTrue(steps.size >= 3)
    }

    /** On a real board that was online, sending everything again and having it rejoin was followed by the board leaving USB. */
    @Test fun `of one that is set up already only what differs is sent, and it is not made to rejoin as it runs`() {
        val clock = FakeClock(); val c = FakeConduit(clock); val node = ConduitNode(c.link, clock); node.await(5000); node.write(wanted, 1); node.join(wanted)
        fun sent(w: ConduitSetup): List<String> { val from = c.node.commands.size; node.write(w, 1, node.read()); return c.node.commands.drop(from).filter { it.startsWith("set ") || it.startsWith("password ") } }
        val same = node.read()
        assertEquals(emptyList(), sent(same)); assertEquals(listOf("set name Barn Conduit"), sent(same.copy(name = "Barn Conduit")))
        assertEquals(listOf("set mqtt.iata TX-EAST", "set tx -5"), sent(node.read().copy(region = "TX-EAST", power = -5)))
        assertEquals(listOf("set lat 48.9", "set lon 2.2945"), sent(node.read().copy(latitude = "48.9"))); assertEquals(listOf("password hill8top"), sent(node.read().copy(password = "hill8top")))
        // for the log: what was written by name, never by value
        assertEquals(emptyList(), node.write(node.read(), 1, node.read())); assertEquals(listOf("transmit power", "name"), node.write(node.read().copy(name = "Shed Conduit", power = 3), 1, node.read()))
        c.node.commands.clear(); node.giveWifi(wanted.copy(network = "Shed", networkPassword = "another one")); assertTrue("wifi.reconnect" !in c.node.commands); assertEquals("Shed" to "another one", c.held["wifi.ssid"] to c.wifiPassword)
    }

    @Test fun `it says why it started, and whether it has been set up`() {
        val clock = FakeClock(); val c = FakeConduit(clock); val node = ConduitNode(c.link, clock); node.await(5000)
        assertNull(node.whyStarted()); c.held["pwrmgt.bootreason"] = "Reset: Brownout; Shutdown: Unknown"; assertEquals("Reset: Brownout; Shutdown: Unknown", node.whyStarted())
        assertEquals(listOf("", "", "", "", "DEN", "TX-EAST"), listOf(null, "", "XXX", "(not set)", "DEN", " TX-EAST ").map(ConduitNode::regionIn))
    }

    @Test fun `the site is understood on whose a Conduit is`() {
        assertEquals("https://map.meshomatic.net/api/conduit/claim-status?pubkey=ABCD", ConduitFeed.claimUrl("abcd"))
        assertEquals(ConduitClaim.CODE_NOT_THERE, ConduitFeed.claim("""{"claimed":false,"user":null,"pairing_code_received":false,"retry_after_s":10}"""))
        assertEquals(ConduitClaim.CODE_THERE, ConduitFeed.claim("""{"claimed":false,"user":null,"pairing_code_received":true}"""))
        assertEquals(ConduitClaim.CLAIMED, ConduitFeed.claim("""{"claimed":true,"user":"u-1","pairing_code_received":true,"iata":"DEN"}"""))
        assertNull(ConduitFeed.claim("""{"detail":"Not Found"}""")); assertNull(ConduitFeed.claim("[]")); assertFailsWith<FlashException> { ConduitFeed.claim("<html>") }
    }

    @Test fun `a wrong password and an unknown network are told apart`() {
        fun outcome(w: ConduitSetup): String { val clock = FakeClock(); val node = ConduitNode(FakeConduit(clock).link, clock); node.await(5000); node.join(w); return (node.awaitWifi() as ConduitWifi.Refused).why }
        assertTrue("password" in outcome(wanted.copy(networkPassword = "wrong horse"))); assertTrue("cannot find" in outcome(wanted.copy(network = "Shed")))
    }

    /** What happened on the first real board: it was busy for some seconds after its clock was set, and from then on nothing seemed to be accepted. */
    @Test fun `one that answers late is still understood, and a mistyped network is put right without connecting again`() {
        for (stall in listOf(5_000L, 12_000L, 30_000L)) {
            val clock = FakeClock(); val c = FakeConduit(clock); val node = ConduitNode(LateLink(c.link, clock, mutableMapOf("time " to stall, "wifi.reconnect" to 6_000L)), clock); node.await(5000)
            fun setUp(w: ConduitSetup): ConduitWifi { node.write(w, 1_800_000_000); node.join(w); return node.awaitWifi() }
            val mistyped = wanted.copy(network = "Bran")
            var first: ConduitWifi? = null
            // after half a minute of nothing it may say so, but never that the settings were refused, and the next go works
            try { first = setUp(mistyped) } catch (e: FlashException) { assertTrue(stall > 12_000, e.message); assertTrue("not take" !in e.message!!, e.message); clock.sleep(stall); first = setUp(mistyped) }
            assertTrue("cannot find" in (first as ConduitWifi.Refused).why, "$stall"); assertEquals("DEN", c.held["mqtt.iata"])
            assertIs<ConduitWifi.Joined>(setUp(wanted), "$stall"); val now = node.read(); assertEquals(listOf("Garage Conduit", "DEN", "Barn"), listOf(now.name, now.region, now.network))
        }
    }

    @Test fun `what it answers is not repeated where it would give away a place or a name`() {
        for ((command, answer) in listOf("set mqtt.iata" to "> 48.8584", "set lat" to "Error: 48.8584 is too far", "set name" to "Err - Garage Conduit", "set tx" to "> 48.8584", "set radio" to "Barn")) {
            val clock = FakeClock(); val c = FakeConduit(clock); val node = ConduitNode(c.link, clock); node.await(5000); val before = c.node.extra
            c.node.extra = { if (it.startsWith(command)) answer else before?.invoke(it) }
            val said = assertFailsWith<FlashException> { node.write(wanted, 1) }.message!!; assertTrue("did not take" in said && listOf("48.8", "Garage", "Barn").none { it in said }, said)
        }
        val clock = FakeClock(); val c = FakeConduit(clock); val node = ConduitNode(c.link, clock); node.await(5000); val before = c.node.extra
        c.node.extra = { if (it.startsWith("set tx")) "Error, must be -9 to 22" else before?.invoke(it) }; assertTrue("must be -9 to 22" in assertFailsWith<FlashException> { node.write(wanted, 1) }.message!!, "a reason that is safe to tell is told")
    }

    @Test fun `its code is waited for on its first start, whichever comes first`() {
        val clock = FakeClock(); val c = FakeConduit(clock, slow = 25); val node = ConduitNode(c.link, clock); assertNotNull(node.awaitFirstStart(75_000)); assertEquals("K7Q2ZP", node.code)
        val late = FakeClock(); val d = FakeMeshNode(); var said = false; var asked = false
        d.extra = { if (it == "info") { asked = true; d.noise = "{\"hw_tag\":\"heltec-v4-s3\",\"fw_version\":\"1\",\"fw_channel\":\"c\",\"fs\":\"ok\"}\r\n"; "(OK - info)" } else null }
        val link = object : SerialLink by d { override fun read(buffer: ByteArray, timeoutMs: Int): Int {
            if (asked && !said && late.now() > 6000) { said = true; val b = "[claim] new pairing code: ABC234\r\n".toByteArray(); b.copyInto(buffer); return b.size }
            val n = d.read(buffer, timeoutMs); if (n == 0) late.sleep(timeoutMs.toLong()); return n
        } }
        val second = ConduitNode(link, late); assertNull(assertNotNull(second.awaitFirstStart(75_000)).fault); assertEquals("ABC234", second.code)
        val none = FakeClock(); assertNull(ConduitNode(FakeLink(), none).awaitFirstStart(5000))
    }

    @Test fun `a board whose storage or radio failed is told of`() {
        fun fault(more: String): String? { val clock = FakeClock(); val d = FakeMeshNode(); d.extra = { d.noise = "{\"hw_tag\":\"x\",\"fw_version\":\"1\",\"fw_channel\":\"c\"$more}\r\n"; "(OK - info)" }; return ConduitNode(d.link, clock).await(3000)!!.fault }
        assertNull(fault("")); assertNull(fault(",\"radio_ok\":true,\"fs\":\"ok\"")); assertTrue("storage" in fault(",\"fs\":\"failed\"")!!); assertTrue("radio" in fault(",\"radio_ok\":false,\"radio_err\":-2")!!)
    }

    @Test fun `what it does not take is said, and never with a password in it`() {
        val clock = FakeClock(); val c = FakeConduit(clock); val node = ConduitNode(c.link, clock); node.await(5000); val before = c.node.extra
        c.node.extra = { if (it.startsWith("password ")) "Error: $it" else before?.invoke(it) }
        val e = assertFailsWith<FlashException> { node.write(wanted, 1) }; assertTrue("admin password" in e.message!! && "hill7top" !in e.message!!)
        c.held["radio"] = "869.618,62.5,8,8"
        c.node.extra = { if (it.startsWith("set radio ")) "OK - applying now" else before?.invoke(it) }                       // says so, and does nothing
        assertTrue("radio settings" in assertFailsWith<FlashException> { node.write(wanted, 1) }.message!!)
    }

    @Test fun `another MeshCore node is not taken for a Conduit`() {
        val clock = FakeClock(); assertNull(ConduitNode(FakeMeshNode().link, clock).await(3000)); assertNull(ConduitNode(FakeLink { clock.sleep(1); it }, clock).await(3000), "nor is an echo")
    }

    @Test fun `what the firmware would cut short or refuse is not sent`() {
        val board = ConduitFeed.catalog(catalog()).boards.first()
        assertNull(wanted.problem(board)); assertNull(wanted.copy(networkPassword = "", latitude = "", longitude = "", power = null, password = null).problem(board)); assertNull(wanted.copy(region = "CO-DEN").problem(null))
        for (bad in listOf(wanted.copy(name = ""), wanted.copy(name = "x".repeat(32)), wanted.copy(region = ""), wanted.copy(region = "de"), wanted.copy(network = ""), wanted.copy(network = "x".repeat(32)), wanted.copy(networkPassword = "short"),
            wanted.copy(networkPassword = "x".repeat(64)), wanted.copy(password = "x".repeat(16)), wanted.copy(password = "changeme"), wanted.copy(power = 23), wanted.copy(power = -10), wanted.copy(radio = "910.525,62.5,7"), wanted.copy(latitude = ""), wanted.copy(latitude = "91")))
            assertNotNull(bad.problem(board), bad.toString())
    }

    // ---- the site's lists ----

    private fun board(id: String, tier: String, extra: String = "", images: String = """{"channel":"conduit-$id","version":"2026-12-26.abc","hw_tag":"$id-s3","default":true,"fresh_install":true,"features":{"tx_optin":false}}""") =
        """{"board":"$id","display_name":"Board $id","firmware_type":"conduit","support_tier":"$tier","tx_floor_dbm":-9,"tx_locked_max_dbm":22,"tx_start_dbm":-7,"pa_gain_db_est":12$extra,"images":[$images]}"""
    private fun catalog() = """{"boards":[${board("heltec_v4", "tested")},${board("heltec_v3", "tested", images = """{"channel":"beta","version":"1","hw_tag":"x","default":false,"fresh_install":true,"features":{}},{"channel":"conduit-heltec-v3","version":"2","hw_tag":"heltec-v3-s3","default":true,"fresh_install":true,"features":{}}""")},
        ${board("t3_s3_v1_x", "experimental")},${board("station_g2", "experimental")},${board("station_g3", "experimental", ""","has_tx_optin_build":true""")},${board("brand_new", "experimental")}],
        "pre_flash_checks":{"station_g2":{}},"flash_notice":{"title":"Before","body":["Your own choice.","Ask us."]}}"""

    @Test fun `the boards offered are those that need nothing this app does not do`() {
        val c = ConduitFeed.catalog(catalog())
        assertEquals(listOf("heltec_v4", "heltec_v3", "t3_s3_v1_x", "brand_new"), c.boards.map { it.id }); assertEquals("Your own choice.\n\nAsk us.", c.notice)
        assertEquals(listOf("heltec-v4", "heltec-v3", "lilygo-t3-s3-sx126x", null), c.boards.map { it.board?.id }, "each under its name here")
        assertEquals("conduit-heltec-v3" to "2", c.boards[1].let { it.channel to it.version }, "the usual image, not the test one"); assertTrue(c.boards[0].tested && !c.boards[2].tested)
        assertEquals(5, c.boards[0].atAntenna(c.boards[0].startPower)); assertEquals("heltec_v3", c.ofHardware("heltec-v3-s3")?.id)
        assertFailsWith<FlashException> { ConduitFeed.catalog("{}") }; assertFailsWith<FlashException> { ConduitFeed.catalog("<html>") }
    }

    private fun sum(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun parts(vararg p: Triple<Int, ByteArray, String>, erase: Boolean = true) =
        """{"parts":[${p.joinToString(",") { (at, b, url) -> """{"name":"p$at","offset":$at,"size":${b.size},"sha256":"${sum(b)}","url":"$url"}""" }}],"erase_all":$erase}"""

    @Test fun `the pieces become one image, each checked`() {
        val head = ByteArray(65536) { 1 }; val app = ByteArray(1000) { 2 }
        val listed = ConduitFeed.parts(parts(Triple(65536, app, "/api/app.bin"), Triple(0, head, "/api/head.bin")))
        assertEquals(listOf("https://map.meshomatic.net/api/head.bin", "https://map.meshomatic.net/api/app.bin"), listed.map { it.url })
        assertContentEquals(head + app, ConduitFeed.join(listed, listOf(head, app)))
        assertFailsWith<FlashException> { ConduitFeed.join(listed, listOf(head, app.copyOf().also { it[5] = 9 })) }; assertFailsWith<FlashException> { ConduitFeed.join(listed, listOf(head, app.copyOf(999))) }
        for (bad in listOf(parts(Triple(65536, app, "/a")), parts(Triple(0, head, "/a"), Triple(65000, app, "/b")), parts(Triple(0, head, "https://elsewhere.example/a")), parts(Triple(0, head, "/a"), erase = false), "{}"))
            assertFailsWith<FlashException> { ConduitFeed.parts(bad) }
    }

    /** With MOBILEMESHFLASHER_CONDUIT naming a folder of what the site really gives: catalog.json, presets.json, and parts.json with the files head.bin and app.bin. */
    @Test fun `the site's real lists and files are understood`() {
        val dir = System.getenv("MOBILEMESHFLASHER_CONDUIT")?.let(::File) ?: return
        val c = ConduitFeed.catalog(File(dir, "catalog.json").readText())
        for (b in c.boards) println("${b.id} | ${b.name} | ${b.board?.label} | tested=${b.tested} | ${b.channel} ${b.version} | ${b.power} start ${b.startPower} (+${b.amplifier})")
        assertTrue(c.boards.all { it.board != null }, "every board has its place in this app's list"); assertTrue(c.notice.length > 50)
        val presets = ConduitFeed.presets(File(dir, "presets.json").readText()); assertTrue(presets.size > 5); println(presets.joinToString { "${it.label} ${it.radio} ${it.dutyPercent}%" })
        for (p in presets) assertNull(wanted.copy(radio = p.radio).problem(null), p.label)
        val image = EspImage(ConduitFeed.join(ConduitFeed.parts(File(dir, "parts.json").readText()), listOf("head.bin", "app.bin").map { File(dir, it).readBytes() }), "conduit-merged.bin")
        assertTrue(image.isEspImage && image.looksMerged, "together they are an ordinary full image"); println("${image.chip} partitions ${image.partitions.map { "${it.name}@%x+%x".format(it.offset, it.size) }}")
    }
}
