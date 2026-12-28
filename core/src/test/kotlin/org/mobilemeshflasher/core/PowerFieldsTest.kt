package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.PowerFields
import org.mobilemeshflasher.core.meshcore.PowerFields.Receiver
import org.mobilemeshflasher.core.meshcore.Reading
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PowerFieldsTest {
    private class Session(role: String = "repeater", setUp: (FakeMeshNode) -> FakePowerSaver?) {
        val node = FakeMeshNode(role)
        val saver = setUp(node)
        val config = NodeConfig(MeshCli(node.link, FakeClock()))
        val fields = MeshCoreFields.forRole(config.info().role)
        fun read() = config.readAll(fields)
        fun value(key: String) = (read()[key] as? Reading.Value)?.value
        fun now(key: String) = (read()[key] as? Reading.Value)?.now
        /** Writes [wanted] and returns the commands that sent. */
        fun write(vararg wanted: Pair<String, String>): List<String> {
            val changes = config.changes(mapOf(*wanted), read(), fields)
            assertNull(NodeConfig.problemIn(changes))
            node.commands.clear()
            val results = config.write(changes)
            assertTrue(results.all { it.ok }, results.joinToString { "${it.field.key}: ${it.message}" })
            return node.commands.toList()
        }
    }

    private val keys = PowerFields.all.map { it.key }

    @Test fun `every power setting of a PowerSaving 19 build is read, with how it is doing`() {
        val s = Session { FakePowerSaver(it).apply { gps = "on"; femGain = "on"; battery = 3300 to 3500 } }
        val read = s.read()
        assertEquals(mapOf("powersaving" to "on", "radio.rxps" to "balanced", "radio.fem.rxgain" to "on", "radio.fem.rxps" to "on", "gps" to "on", "gps.period" to "86400",
            "gps.firstfix" to "3600", "batcontrol" to "3300 3500", "reboot.interval" to "0"), keys.associateWith { (read[it] as? Reading.Value)?.value })
        assertEquals("asleep 73% of the time: listens 34 ms, sleeps 96 ms", s.now("radio.rxps"))
        assertEquals("asleep; last position 40m ago, from 9 satellites; wakes in 23h 10m", s.now("gps"))
        assertEquals("it has rested 412 times since the last start", s.now("radio.fem.rxps"))
        assertEquals("the battery is at 4.01 V, and it is repeating", s.now("batcontrol"))
        s.saver!!.femGain = "off"
        assertEquals("not doing anything, because the amplifier is off", s.now("radio.fem.rxps"))
        assertEquals(Reading.Value("off"), read["cad"])                                   // answered as "off; channel busy: 5"
    }

    @Test fun `each power setting is written the way the firmware takes it`() {
        val s = Session { FakePowerSaver(it) }
        assertEquals(listOf("set radio.rxps max"), s.write("radio.rxps" to "max")); assertEquals("max", s.value("radio.rxps"))
        assertEquals(listOf("set radio.rxps off"), s.write("radio.rxps" to "off")); assertEquals("off", s.value("radio.rxps"))
        assertEquals(listOf("set radio.rxps level 5 preamble 32"), s.write("radio.rxps" to "level 5 preamble 32")); assertEquals("level 5 preamble 32", s.value("radio.rxps"))
        assertEquals(listOf("set radio.rxps level 7"), s.write("radio.rxps" to "level 7")); assertEquals("level 7", s.value("radio.rxps"))
        assertEquals(listOf("set radio.rxps 40000 120000"), s.write("radio.rxps" to "40000 120000")); assertEquals("40000 120000", s.value("radio.rxps"))
        assertEquals(listOf("set radio.rxps riskyWorkingMax"), s.write("radio.rxps" to "riskyWorkingMax")); assertEquals("riskyWorkingMax", s.value("radio.rxps"))
        assertEquals(listOf("gps on", "gps period 21600"), s.write("gps" to "on", "gps.period" to "21600")); assertEquals("21600", s.value("gps.period"))
        assertEquals(listOf("gps firstfix 600"), s.write("gps.firstfix" to "600"))
        assertEquals(listOf("batcontrol 3300 3500"), s.write("batcontrol" to "3300 3500")); assertEquals(3300 to 3500, s.saver!!.battery)
        assertEquals(listOf("batcontrol off"), s.write("batcontrol" to "off")); assertEquals("off", s.value("batcontrol"))
        assertEquals(listOf("set reboot.interval 24"), s.write("reboot.interval" to "24")); assertEquals("24", s.value("reboot.interval"))
        assertEquals(listOf("set reboot.interval 0"), s.write("reboot.interval" to "0"))         // answered "reboot.interval disabled", which is a yes
        assertEquals(listOf("set radio.fem.rxgain on"), s.write("radio.fem.rxgain" to "on"))
        assertEquals(listOf("powersaving off"), s.write("powersaving" to "off")); assertEquals("off", s.value("powersaving"))
    }

    @Test fun `setting the GPS timer never switches on a GPS that is to be off`() {
        // the firmware turns the GPS on whenever its period is set
        val s = Session { FakePowerSaver(it) }
        assertEquals(emptyList(), s.write("gps.period" to "3600"))
        assertEquals("off", s.saver!!.gps)
        s.write("gps" to "on")
        assertEquals(listOf("gps off"), s.write("gps" to "off", "gps.period" to "3600"))
        assertEquals("off", s.saver.gps)
    }

    @Test fun `plain MeshCore is not credited with settings it does not have`() {
        val s = Session { null }
        val read = s.read()
        assertEquals("off", (read["powersaving"] as Reading.Value).value)
        for (key in keys - "powersaving") assertEquals(Reading.Unsupported, read[key], key)
        // before 1.19 a name that begins with "radio" was answered as if it were "radio" itself
        val old = Session { n -> n.extra = { c -> if (c.startsWith("get radio")) "> 910.525,62.5,7,5" else null }; null }.read()
        for (key in listOf("radio.rxps", "radio.fem.rxgain", "radio.fem.rxps", "radio.rxgain")) assertEquals(Reading.Unsupported, old[key], key)
        assertEquals(Reading.Value("910.525,62.5,7,5"), old["radio"])
    }

    @Test fun `room servers sleep only in the PowerSaving builds`() {
        assertEquals(Reading.Unsupported, Session("room_server") { null }.read()["powersaving"])
        assertEquals("on", Session("room_server") { FakePowerSaver(it) }.value("powersaving"))
        assertEquals("on", Session("sensor") { FakePowerSaver(it, radioSleeps = false) }.value("powersaving"))
    }

    @Test fun `older PowerSaving releases are read in their own words`() {
        val v16 = Session { FakePowerSaver(it, release = 16).apply { gps = "on" } }
        assertEquals("33600 94900", v16.value("radio.rxps"))
        assertEquals("asleep 73% of the time: listens 34 ms, sleeps 95 ms", v16.now("radio.rxps"))
        assertEquals("on", v16.value("gps"))
        // that release answers any command starting "gps" with the GPS's state: not a period
        assertNull(v16.value("gps.period")); assertNull(v16.value("gps.firstfix")); assertNull(v16.value("batcontrol"))
        assertTrue("wake in 23h 10m" in v16.now("gps")!!)
        assertEquals("3300 3500", Session { FakePowerSaver(it, release = 18).apply { battery = 3300 to 3500 } }.value("batcontrol"))
    }

    @Test fun `parts a board does not have are left out`() {
        val read = Session { FakePowerSaver(it, hasGps = false, hasFem = false, radioSleeps = false) }.read()
        for (key in listOf("radio.rxps", "radio.fem.rxgain", "radio.fem.rxps", "gps", "gps.period", "gps.firstfix")) assertEquals(Reading.Unsupported, read[key], key)
        for (key in listOf("powersaving", "batcontrol", "reboot.interval")) assertTrue(read[key] is Reading.Value, key)
    }

    @Test fun `nonsense is caught before it is sent`() {
        fun problem(key: String, value: String) = MeshCoreFields.byKey(key)!!.problemWith(value)
        for (good in listOf("off", "balanced", "level 1", "level 10 preamble 32", "33600 94900")) assertNull(problem("radio.rxps", good), good)
        for (bad in listOf("level 11", "level 0", "level 3 preamble 8", "500 94900", "33600", "fast", "")) assertNotNull(problem("radio.rxps", bad), bad)
        for (good in listOf("off", "3300 3500")) assertNull(problem("batcontrol", good), good)
        for (bad in listOf("3500 3300", "3300 3300", "3300", "3300 x", "900 3500", "3300 30001")) assertNotNull(problem("batcontrol", bad), bad)
        assertNull(problem("reboot.interval", "24")); assertNotNull(problem("reboot.interval", "256")); assertNotNull(problem("reboot.interval", "1.5"))
    }

    @Test fun `values are put in words`() {
        fun words(key: String, value: String) = MeshCoreFields.byKey(key)!!.inWords(value)
        assertEquals("Every day", words("gps.period", "86400")); assertEquals("Every hour", words("gps.period", "3600")); assertEquals("Every 15 min", words("gps.period", "900"))
        assertEquals("Every 1 h 30 min", words("gps.period", "5400")); assertEquals("Always on", words("gps.period", "0"))
        assertEquals("1 h", words("gps.firstfix", "3600")); assertEquals("Never", words("gps.firstfix", "0"))
        assertEquals("Stops repeating below 3.30 V, starts again at 3.50 V", words("batcontrol", "3300 3500")); assertEquals("Off", words("batcontrol", "off"))
        assertEquals("Balanced (recommended)", words("radio.rxps", "balanced"))
        assertEquals("Level 5, for a 32-symbol preamble", words("radio.rxps", "level 5 preamble 32"))
        assertEquals("Listens 33.6 ms, sleeps 94.9 ms", words("radio.rxps", "33600 94900"))
        for (text in listOf("max", "level 4", "level 4 preamble 16", "33600 94900")) assertEquals(text, Receiver.parse(text)!!.command())
    }

    @Test fun `a board whose USB port will fall asleep says so`() {
        assertTrue("within 5 minutes" in PowerFields.remark("powersaving", "on - After 5 minutes. Serial console will be off.")!!)
        assertTrue("within 2 minutes" in PowerFields.remark("powersaving", "on - After 2 minutes")!!)
        assertNull(PowerFields.remark("powersaving", "on - Immediate effect"))
        assertNull(PowerFields.remark("powersaving", "off"))
        assertNull(PowerFields.remark("tx", "OK"))
    }
}
