package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.nrf.NrfSerialDfu
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Working a board out from what it shows on USB. The names and ids here are the ones two real boards
 * reported in a flashing log: a Seeed Wio Tracker L1 Pro and a RAK4631.
 */
class BoardDetectTest {
    private val wioId = 0x28861667L           // the Wio Tracker L1 uses this one id for bootloader and firmware alike

    @Test fun `the Wio Tracker L1 is told apart by name, because its id is the same either way`() {
        assertEquals(BootState.FIRMWARE, Boards.bootState(wioId, "Seeed Wio Tracker L1", showsDrive = false))
        assertEquals(BootState.BOOTLOADER, Boards.bootState(wioId, "Wio Tracker L1", showsDrive = false))
        assertEquals(BootState.FIRMWARE, Boards.bootState(wioId, "TRACKER L1", showsDrive = false))       // Meshtastic's name for it
        // a name nobody published, on an id that proves nothing: say so and let the flashing code try both ways
        assertEquals(BootState.UNKNOWN, Boards.bootState(wioId, "My own build", showsDrive = false))
        assertEquals(BootState.UNKNOWN, Boards.bootState(wioId, null, showsDrive = false))
    }

    @Test fun `a board showing a drive is in its bootloader whatever it calls itself`() {
        assertEquals(BootState.BOOTLOADER, Boards.bootState(wioId, "Seeed Wio Tracker L1", showsDrive = true))
        assertEquals(BootState.BOOTLOADER, Boards.bootState(0x12345678L, "anything", showsDrive = true))
    }

    @Test fun `the RAK4631 is recognised in firmware and in its bootloader`() {
        assertEquals(BootState.FIRMWARE, Boards.bootState(0x239A8029L, "WisCore RAK4631 Board", showsDrive = false))
        assertEquals(BootState.BOOTLOADER, Boards.bootState(0x239A002AL, "WisBlock RAK4631", showsDrive = false))
        // Adafruit's ids alone: applications set the top bit of the product id
        assertEquals(BootState.FIRMWARE, Boards.bootState(0x239A8029L, "some other firmware", showsDrive = false))
        assertEquals(BootState.BOOTLOADER, Boards.bootState(0x239A002AL, null, showsDrive = false))
    }

    @Test fun `a name that both a bootloader and firmware use decides nothing by itself`() {
        val nrf = Boards.all.filter { it.family == ChipFamily.NRF52840 }
        val firmware = nrf.flatMap { it.usbNames }.map { it.trim().lowercase() }.toSet()
        val bootloader = nrf.flatMap { b -> b.bootloaders.map { it.model.trim().lowercase() } }.filter { it.isNotEmpty() }.toSet()
        val shared = firmware intersect bootloader
        assertEquals(setOf("ht-n5262", "xiao nrf52840"), shared)          // Heltec's nRF52 boards and the Xiao nRF52840
        for (name in shared) {
            assertEquals(BootState.UNKNOWN, Boards.bootState(0x28861667L, name, showsDrive = false), name)
            assertEquals(BootState.BOOTLOADER, Boards.bootState(0x28861667L, name, showsDrive = true), name)
            assertNotNull(Boards.detectNrf52(name), name)                 // the layout is still known
        }
        // their ids still settle it: applications set the top bit of the product id
        assertEquals(BootState.FIRMWARE, Boards.bootState(0x28868044L, "XIAO nRF52840", showsDrive = false))
        assertEquals(BootState.UNKNOWN, Boards.bootState(0x28860044L, "XIAO nRF52840", showsDrive = false))
        assertEquals(BootState.BOOTLOADER, Boards.bootState(0x239A0029L, "HT-n5262", showsDrive = false))
    }

    @Test fun `a USB name gives the layout, for the board or for the family that shares the name`() {
        val wio = assertNotNull(Boards.detectNrf52("Seeed Wio Tracker L1"))
        assertEquals(0x27000L, wio.appStart)
        assertTrue("Wio Tracker L1" in wio.label)
        assertEquals(listOf("TRACKER L1"), wio.bootloaders.map { it.boardId })

        val rak = assertNotNull(Boards.detectNrf52(" wiscore rak4631 board "))            // case and spacing do not matter
        assertEquals(0x26000L, rak.appStart)
        assertEquals(815104, rak.maxAppSize)
        assertTrue(rak.label.startsWith("RAK WisBlock / WisMesh (RAK 4631) and "), rak.label)   // named after the RAK, though many boards share the name
        assertTrue("WisBlock-RAK4631-Board" in rak.bootloaders.map { it.boardId })

        // in its bootloader the board names exactly one bootloader
        val inBootloader = assertNotNull(Boards.detectNrf52("WisBlock RAK4631"))
        assertEquals(listOf("WisBlock-RAK4631-Board"), inBootloader.bootloaders.map { it.boardId })
        assertEquals(0x26000L, inBootloader.appStart)

        assertNull(Boards.detectNrf52("A name nobody published"))
        assertNull(Boards.detectNrf52(null))
        assertNull(Boards.detectNrf52("  "))
    }

    @Test fun `every published USB name maps to one layout or to none`() {
        val nrf = Boards.all.filter { it.family == ChipFamily.NRF52840 }
        var agreed = 0
        for (name in nrf.flatMap { it.usbNames }.distinct()) {
            val users = nrf.filter { b -> b.usbNames.any { it.equals(name, ignoreCase = true) } }
            val detected = Boards.detectNrf52(name)
            if (users.map { it.appStart to it.maxAppSize }.distinct().size == 1) {
                assertEquals(users.first().appStart, assertNotNull(detected, name).appStart, name); agreed++
            } else assertNull(detected, "$name is used by boards with different layouts, so it must not decide")
        }
        assertTrue(agreed > 20, "only $agreed names agreed")
    }

    @Test fun `a bootloader file names its own board`() {
        val rak = assertNotNull(Boards.forBootloaderId("WisBlock-RAK4631-Board"))
        assertEquals(0x26000L, rak.appStart)
        assertEquals(listOf("WisBlock-RAK4631-Board"), rak.bootloaders.map { it.boardId })
        assertTrue(rak.label.startsWith("RAK WisBlock / WisMesh (RAK 4631)"), rak.label)
        assertNull(Boards.forBootloaderId("No-Such-Board"))
        assertNull(Boards.forBootloaderId(null))
        // the real OTAFIX file for the RAK4631 is accepted for the board it names, with no board chosen
        val file = Firmware("rak4631.uf2", golden("bootloader_rak4631_otafix2.2.uf2"))
        assertNull(file.problemFor(rak))
        assertNotNull(file.problemFor(Boards.forBootloaderId("WisBlock-RAK3401-Board")!!))
    }

    @Test fun `a bootloader file for another board is caught by the installed bootloader's name`() {
        assertNull(Boards.bootloaderMismatch("WisBlock-RAK4631-Board", "WisBlock RAK4631"))
        val why = assertNotNull(Boards.bootloaderMismatch("WisBlock-RAK3401-Board", "WisBlock RAK4631"))
        assertTrue("WisBlock-RAK4631-Board" in why && "WisBlock-RAK3401-Board" in why)
        assertNull(Boards.bootloaderMismatch("WisBlock-RAK4631-Board", "a bootloader nobody published"))   // proves nothing
        assertNull(Boards.bootloaderMismatch("WisBlock-RAK4631-Board", null))
    }

    @Test fun `asking for the bootloader survives the board leaving USB mid-request`() {
        // A RAK4631 restarted the instant DTR dropped, and the phone reported "controlTransfer failed".
        val link = object : FakeLink() {
            override fun setDtr(on: Boolean) { if (!on) throw java.io.IOException("controlTransfer failed") else super.setDtr(on) }
        }
        NrfSerialDfu.touchIntoBootloader(link, FakeClock())
        assertTrue(link.events.any { "1200" in it }, link.events.toString())
    }
}
