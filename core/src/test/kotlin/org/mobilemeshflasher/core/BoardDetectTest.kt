package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshtastic.MeshtasticHardware
import org.mobilemeshflasher.core.meshtastic.MeshtasticInfo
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

    @Test fun `a Board-ID with a space in it is read whole`() {
        // The real OTAFIX bootloader for the Wio Tracker L1 names its board "TRACKER L1". Reading only
        // "TRACKER" made the app refuse the right file for the right board.
        val file = Firmware("wio_tracker_l1_bootloader-0.9.2-OTAFIX2.2.uf2", golden("bootloader_wio_tracker_l1_otafix2.2.uf2"))
        assertEquals(Firmware.Kind.NRF_BOOTLOADER, file.kind)
        val info = org.mobilemeshflasher.core.nrf.BootloaderUf2.read(file.bytes)
        assertEquals("TRACKER L1", info.boardId)
        assertEquals(0x28861667L, info.usbId)
        val named = assertNotNull(Boards.forBootloaderId(info.boardId))               // with no board chosen
        assertNull(file.problemFor(named))
        val detected = assertNotNull(Boards.detectNrf52("Seeed Wio Tracker L1"))      // as the board on the cable
        assertNull(file.problemFor(detected))
        assertEquals(org.mobilemeshflasher.core.nrf.DfuImage.Target.BOOTLOADER, file.dfuImage(detected).target)
        assertNull(Boards.bootloaderMismatch(info.boardId, "Wio Tracker L1"))         // what its bootloader calls itself
        assertNotNull(file.problemFor(Boards.detectNrf52("WisCore RAK4631 Board")!!)) // and still refused for a RAK
        // the two RAK files, whose names have no space, read as before
        assertEquals("WisBlock-RAK4631-Board", org.mobilemeshflasher.core.nrf.BootloaderUf2.read(golden("bootloader_rak4631_otafix2.2.uf2")).boardId)
    }

    @Test fun `a bootloader file for another board is caught by the installed bootloader's name`() {
        assertNull(Boards.bootloaderMismatch("WisBlock-RAK4631-Board", "WisBlock RAK4631"))
        val why = assertNotNull(Boards.bootloaderMismatch("WisBlock-RAK3401-Board", "WisBlock RAK4631"))
        assertTrue("WisBlock-RAK4631-Board" in why && "WisBlock-RAK3401-Board" in why)
        assertNull(Boards.bootloaderMismatch("WisBlock-RAK4631-Board", "a bootloader nobody published"))   // proves nothing
        assertNull(Boards.bootloaderMismatch("WisBlock-RAK4631-Board", null))
    }

    @Test fun `a RAK3401 bootloader or firmware settles which board it is, and a RAK4631's does not`() {
        // As it happened: a RAK3401 with its own bootloader, running firmware that calls it a RAK4631.
        for (name in listOf("WisCore RAK4631 Board", "WisBlock RAK4631")) {
            val q = Lookalikes.questionFor(name)!!
            val (is4631, is3401) = q.choices
            assertEquals(is3401, Lookalikes.settledBy(q, "WisBlock RAK3401"))
            assertNull(Lookalikes.settledBy(q, "WisBlock RAK4631")); assertNull(Lookalikes.settledBy(q, null)); assertNull(Lookalikes.settledBy(q, ""))
            assertEquals(is3401, Lookalikes.settledByFirmware(q, "RAK 3401"))
            assertNull(Lookalikes.settledByFirmware(q, "RAK 4631")); assertNull(Lookalikes.settledByFirmware(q, null)); assertNull(Lookalikes.settledByFirmware(q, "RAK3401 on a RAK4631 base"))
            // Meshtastic's firmware for it uses the RAK4631's USB name, but reports hardware model 117
            val meshtastic = MeshtasticInfo(null, 117, null, null)
            assertEquals(is3401, Lookalikes.settledByFirmware(q, MeshtasticHardware.modelOf(meshtastic)))
            assertNull(Lookalikes.settledByFirmware(q, MeshtasticHardware.modelOf(MeshtasticInfo("rak4631", 9, null, null))))
            // an answer the bootloader contradicts stops the flash; one it bears out, or says nothing about, does not
            val why = assertNotNull(Lookalikes.contradiction(Lookalikes.Answer(q, is4631), "WisBlock RAK3401"))
            assertTrue("Nothing was sent" in why && "RAK3401" in why, why)
            assertNull(Lookalikes.contradiction(Lookalikes.Answer(q, is3401), "WisBlock RAK3401"))
            assertNull(Lookalikes.contradiction(Lookalikes.Answer(q, is3401), "WisBlock RAK4631"))
        }
        assertTrue("firmware on this board calls it" in Lookalikes.questionFor("WisCore RAK4631 Board")!!.text)
        assertTrue("bootloader calls it" in Lookalikes.questionFor("WisBlock RAK4631")!!.text)
    }

    @Test fun `a board saying it is a RAK4631 may be a RAK3401, so the user is asked`() {
        // A new RAK3401 arrived carrying the RAK4631's bootloader; Meshtastic's RAK3401 firmware uses the RAK4631's name too.
        for (name in listOf("WisCore RAK4631 Board", "WisBlock RAK4631", " wisblock rak4631 ")) {
            val q = assertNotNull(Lookalikes.questionFor(name), name)
            assertEquals(listOf("4631", "3401"), q.choices.map { it.fileWord })
            assertNull(q.choices[0].board)                                        // keep what the name gave
            val rak3401 = assertNotNull(q.choices[1].board)
            assertEquals(listOf("WisBlock-RAK3401-Board"), rak3401.bootloaders.map { it.boardId })
            // the real RAK3401 bootloader file is then accepted, and the RAK4631 one refused
            assertNull(Firmware("b.uf2", golden("bootloader_rak3401_otafix2.3.uf2")).problemFor(rak3401))
            assertNotNull(Firmware("b.uf2", golden("bootloader_rak4631_otafix2.2.uf2")).problemFor(rak3401))
        }
        assertTrue(Boards.all.any { "3401" in it.label && "WisCore RAK4631 Board" in it.usbNames }, "published data shows a 3401 using the 4631's name")
        // a board that says what it is gets no question
        for (name in listOf("WisCore RAK3401 Board", "WisBlock RAK3401", "Seeed Wio Tracker L1", null, "")) assertNull(Lookalikes.questionFor(name))
    }

    @Test fun `a file named for the other board of the pair is pointed out`() {
        val q = Lookalikes.questionFor("WisCore RAK4631 Board")!!
        val (is4631, is3401) = q.choices.map { Lookalikes.Answer(q, it) }
        assertNotNull(Lookalikes.fileNameConflict("RAK_4631_repeater-v1.19.0.zip", is3401))
        assertNotNull(Lookalikes.fileNameConflict("RAK_3401_repeater-v1.19.0.zip", is4631))
        assertNull(Lookalikes.fileNameConflict("RAK_3401_repeater-v1.19.0.zip", is3401))
        assertNull(Lookalikes.fileNameConflict("RAK_4631_repeater-v1.19.0.zip", is4631))
        assertNull(Lookalikes.fileNameConflict("firmware.zip", is3401))            // a name that says nothing
        assertNull(Lookalikes.fileNameConflict("rak3401_for_4631_carrier.zip", is3401))   // names both: no claim either way
    }

    @Test fun `after a bootloader update the board's name says whether the new one is running`() {
        // As it happened: a RAK3401 carrying the RAK4631's bootloader was given the RAK3401's.
        val expected = assertNotNull(Boards.bootloaderModel("WisBlock-RAK3401-Board"))
        assertEquals("WisBlock RAK3401", expected)
        assertTrue(Boards.bootloaderUpdateVerdict(expected, "WisBlock RAK4631", "WisBlock RAK3401").startsWith("Confirmed"))
        // the old bootloader is still there
        assertTrue("does not seem" in Boards.bootloaderUpdateVerdict(expected, "WisBlock RAK4631", "WisBlock RAK4631"))
        // same board, newer version: the name cannot tell
        assertTrue("cannot be confirmed" in Boards.bootloaderUpdateVerdict(expected, "WisBlock RAK3401", "WisBlock RAK3401"))
        // nothing to compare with
        assertTrue("does not say" in Boards.bootloaderUpdateVerdict(null, "x", "y"))
        assertTrue("does not say" in Boards.bootloaderUpdateVerdict(expected, "WisBlock RAK4631", null))
        assertTrue("does not know" in Boards.bootloaderUpdateVerdict(expected, "WisBlock RAK4631", "Some Other Bootloader"))
        assertNull(Boards.bootloaderModel("No-Such-Board"))
        assertEquals("Wio Tracker L1", Boards.bootloaderModel("TRACKER L1"))
    }

    @Test fun `asking for the bootloader survives the board leaving USB mid-request`() {
        // A RAK4631 restarted the instant DTR dropped, and the phone reported "controlTransfer failed".
        val link = object : FakeLink() {
            override fun setDtr(on: Boolean) { if (!on) throw java.io.IOException("controlTransfer failed") else super.setDtr(on) }
        }
        UsbTouch.send(link, FakeClock())
        assertTrue(link.events.any { "1200" in it }, link.events.toString())
    }
}
