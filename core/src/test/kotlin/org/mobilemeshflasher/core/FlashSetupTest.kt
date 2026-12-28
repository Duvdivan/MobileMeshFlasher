package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the flash screen says before anything is written. */
class FlashSetupTest {
    private fun usb(id: Long, name: String?, interfaces: List<Int> = listOf(2, 10)) = UsbBoard("/dev/$id/$name", (id shr 16).toInt(), (id and 0xFFFF).toInt(), name, interfaces)
    private val heltecV4 = usb(0x303A1001, "USB JTAG/serial debug unit", listOf(2, 10, 255))
    private val stationG2 = usb(0x303A1001, "BQ Station G2")
    private val rak = usb(0x239A8029, "WisCore RAK4631 Board")
    private val rakBoot = usb(0x239A002A, "WisBlock RAK4631")
    private val t114 = usb(0x239A8071, "HT-n5262")

    private fun esp(name: String, full: Boolean = true): Firmware {
        val b = ByteArray(0x9000); b[0] = 0xE9.toByte(); b[12] = 9
        if (full) { b[0x8000] = 0xAA.toByte(); b[0x8001] = 0x50 }
        return Firmware(name, b)
    }
    private val v3Full = esp("Heltec_v3_repeater-v1.19.0-a292187-merged.bin")
    private val v4App = esp("heltec_v4_repeater-v1.19.0-a292187.bin", full = false)
    private fun nrf(name: String) = Firmware(name, golden("app.zip"))
    private fun board(id: String) = Boards.byId(id)!!

    @Test fun `with nothing set up it says what is missing`() {
        val a = Assessment(FlashSetup())
        assertNull(a.board); assertFalse(a.isReady); assertEquals("Plug in your board and choose a firmware file", a.missing)
        assertEquals("Choose a firmware file", Assessment(FlashSetup(listOf(heltecV4))).missing)
        assertEquals("Plug in your board", Assessment(FlashSetup(firmware = v3Full)).missing)
    }

    @Test fun `a board and a file that suits it are ready`() {
        val a = Assessment(FlashSetup(listOf(heltecV4), v3Full))
        assertTrue(a.isReady, "${a.problem} ${a.missing}")
        assertEquals(BoardSource.FAMILY_ONLY, a.source); assertEquals("heltec-v3", a.name?.board?.id)
        assertEquals(listOf(0L), a.plan?.map { it.offset })
        assertTrue(a.warnings.isEmpty(), "an ESP32 board that cannot be named is not evidence against the file: ${a.warnings}")
    }

    @Test fun `the board on the cable decides, not a file left over from the last one`() {
        val a = Assessment(FlashSetup(listOf(heltecV4), nrf("RAK_4631_repeater-v1.19.0-a292187.zip")))
        assertEquals(ChipFamily.ESP32, a.board?.family)
        assertTrue("different kind of chip" in assertNotNull(a.problem))
        assertFalse(a.isReady)
    }

    @Test fun `a board whose firmware names it is recognised, and a file for another board is questioned`() {
        val a = Assessment(FlashSetup(listOf(stationG2), v3Full))
        assertEquals("uniteng-station-g2", a.board?.id); assertEquals(BoardSource.USB_NAME, a.source)
        assertTrue("Heltec v3" in a.warnings.single() && "Station G2" in a.warnings.single())
        assertTrue(a.isReady, "it is the person's call")
        assertTrue(Assessment(FlashSetup(listOf(stationG2), esp("Station_G2_repeater-v1.19.0-a292187-merged.bin"))).warnings.isEmpty())
    }

    @Test fun `nRF52 firmware named for another board is questioned, in firmware and in the bootloader`() {
        for (device in listOf(rak, rakBoot)) {
            val w = Assessment(FlashSetup(listOf(device), nrf("Heltec_t114_repeater-v1.19.0-a292187.zip"))).warnings
            assertTrue("Heltec T114" in w.single() && device.productName!! in w.single(), "$w")
        }
        // the right one, a board built on it, and a file that names nothing are not
        for (name in listOf("RAK_4631_repeater-v1.19.0-a292187.zip", "GAT562_30S_Mesh_Kit_repeater-v1.19.0-a292187.zip", "firmware.zip"))
            for (device in listOf(rak, rakBoot)) assertTrue(Assessment(FlashSetup(listOf(device), nrf(name))).warnings.isEmpty(), "$name on $device")
        assertTrue(Assessment(FlashSetup(listOf(t114), nrf("Heltec_t114_repeater-v1.19.0-a292187.zip"))).warnings.isEmpty())
    }

    @Test fun `no published nRF52 board is told its own firmware is wrong`() {
        for (b in Boards.all.filter { it.family == ChipFamily.NRF52840 }) {
            val file = generatedMeshCoreBuilds.entries.firstOrNull { it.value == b.id }?.let { "${it.key}_repeater-v1.0.0-abcdef0.zip" }
                ?: generatedMeshtasticTargets.firstOrNull { it.boardId == b.id }?.let { "firmware-${it.target}-2.7.26.54e0d8d-ota.zip" } ?: continue
            for (name in b.usbNames + b.bootloaders.map { it.model }.filter { it.isNotEmpty() }) {
                assertTrue(Assessment(FlashSetup(listOf(usb(0x239A8029, name)), nrf(file))).warnings.isEmpty(), "${b.label} announcing “$name” with $file")
            }
        }
    }

    @Test fun `a board named by the person is held against the file`() {
        val chosen = BoardChoice(board("heltec-v4"))
        assertTrue("you said this board is a Heltec v4" in Assessment(FlashSetup(listOf(heltecV4), v3Full, choice = chosen)).warnings.single())
        assertTrue(Assessment(FlashSetup(listOf(heltecV4), v4App, choice = chosen)).warnings.isEmpty())
        assertTrue(Assessment(FlashSetup(listOf(heltecV4), v3Full, choice = BoardChoice(Boards.otherEsp32))).warnings.isEmpty(), "“any ESP32” names no board")
    }

    @Test fun `the answer to which RAK it is changes the board and is held against the file`() {
        val q = Lookalikes.questionFor(rak.productName)!!
        val is3401 = Assessment(FlashSetup(listOf(rak), nrf("RAK_4631_repeater-v1.19.0-a292187.zip"), answer = Lookalikes.Answer(q, q.choices[1])))
        assertEquals(BoardSource.ANSWER, is3401.source); assertTrue("3401" in is3401.board!!.label)
        assertEquals(1, is3401.warnings.size)
        val is4631 = Assessment(FlashSetup(listOf(rak), nrf("RAK_3401_repeater-v1.19.0-a292187.zip"), answer = Lookalikes.Answer(q, q.choices[0])))
        assertEquals(BoardSource.USB_NAME, is4631.source)
        assertTrue("3401" in is4631.warnings.single())
        assertTrue(Assessment(FlashSetup(listOf(rak), nrf("RAK_4631_repeater-v1.19.0-a292187.zip"), answer = Lookalikes.Answer(q, q.choices[0]))).warnings.isEmpty())
    }

    @Test fun `erasing is refused where the board would not start afterwards`() {
        val erase = FlashOptions(eraseFirst = true)
        assertNull(Assessment(FlashSetup(listOf(heltecV4), v3Full, options = erase)).problem)
        assertTrue("app-only" in assertNotNull(Assessment(FlashSetup(listOf(heltecV4), v4App, options = erase)).problem))
        val unknown = usb(0x239A8029, "a board nobody published")
        assertNull(Assessment(FlashSetup(listOf(unknown), nrf("x.zip"))).problem)
        assertTrue("model" in assertNotNull(Assessment(FlashSetup(listOf(unknown), nrf("x.zip"), options = erase)).problem))
        assertTrue(Assessment(FlashSetup(listOf(rak), nrf("x.zip"), options = erase)).erases)
    }

    @Test fun `an address chosen by hand that does not suit the file is questioned`() {
        assertTrue(Assessment(FlashSetup(listOf(heltecV4), v3Full, options = FlashOptions(offset = 0x10000))).warnings.any { "full image" in it })
        assertTrue(Assessment(FlashSetup(listOf(heltecV4), v4App, options = FlashOptions(offset = 0))).warnings.any { "bootloader" in it })
    }

    @Test fun `two boards that could take the file stop the flash`() {
        val a = Assessment(FlashSetup(listOf(rak, t114), nrf("x.zip"), choice = BoardChoice(board("heltec-t114"))))
        assertTrue("2 boards" in assertNotNull(a.problem))
        assertNull(Assessment(FlashSetup(listOf(rak, heltecV4), nrf("x.zip"), choice = BoardChoice(board("rak-wisblock-wismesh-rak-4631")))).problem, "a board of another kind is no risk")
    }

    @Test fun `a choice that cannot be the board on the cable is refused`() {
        assertTrue("not a Heltec T114" in assertNotNull(Assessment(FlashSetup(listOf(heltecV4), nrf("x.zip"), choice = BoardChoice(board("heltec-t114")))).problem))
        assertNull(Assessment(FlashSetup(emptyList(), nrf("x.zip"), choice = BoardChoice(board("heltec-t114")))).problem)
    }

    @Test fun `a bootloader file names its board, and the wrong board on the cable is pointed out`() {
        val file = Firmware("update.uf2", golden("bootloader_rak3401_otafix2.3.uf2"))
        val a = Assessment(FlashSetup(listOf(rak), file))
        assertTrue(a.isBootloaderUpdate); assertEquals(BoardSource.BOOTLOADER_FILE, a.source); assertFalse(a.canErase)
        assertTrue("WisBlock-RAK3401-Board" in a.warnings.single() && "WisCore RAK4631 Board" in a.warnings.single())
        assertTrue(a.canUseDrive)
        // the person has said it is a RAK3401 carrying the other bootloader: that is what the update is for
        val q = Lookalikes.questionFor(rak.productName)!!
        assertTrue(Assessment(FlashSetup(listOf(rak), file, answer = Lookalikes.Answer(q, q.choices[1]))).warnings.isEmpty())
    }

    @Test fun `a file this app does not know is refused with or without a board`() {
        val junk = Firmware("holiday.jpg", ByteArray(100))
        assertNotNull(Assessment(FlashSetup(firmware = junk)).problem)
        assertNotNull(Assessment(FlashSetup(listOf(rak), junk)).problem)
    }
}
