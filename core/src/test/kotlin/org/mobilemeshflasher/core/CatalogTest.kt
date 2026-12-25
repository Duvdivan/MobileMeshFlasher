package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Guards the generated board list against a generator or input change that would quietly make it wrong. */
class CatalogTest {
    private val meshCore = Boards.all.filter { it.source == "MeshCore" }
    private val meshtastic = Boards.all.filter { it.source == "Meshtastic" }

    @Test fun `the catalogue covers MeshCore's flasher list`() {
        assertEquals(71, meshCore.size)
        assertEquals(Boards.all.size, Boards.all.map { it.id }.toSet().size, "ids are unique")
        assertEquals(39, meshCore.count { it.family == ChipFamily.ESP32 })
        assertEquals(30, meshCore.count { it.family == ChipFamily.NRF52840 })
        assertEquals(2, meshCore.count { it.family == ChipFamily.RP2 })
        assertEquals(71 + 122 + 2, Boards.all.size)
        for (name in listOf("Heltec v3", "Heltec v4", "LilyGo T-Beam (SX1262)", "Seeed Studio Xiao C3", "Seeed Studio Xiao S3 WIO",
            "Seeed Studio Wio Tracker L1 Pro", "Seeed Studio SenseCAP T1000-E", "Heltec T114", "LilyGo T-Echo", "RAK WisMesh Tag")) {
            assertNotNull(Boards.all.firstOrNull { it.label == name }, name)
        }
    }

    @Test fun `the catalogue covers Meshtastic's device list, bar the two Linux devices`() {
        assertEquals(122, meshtastic.size)
        assertEquals(75, meshtastic.count { it.family == ChipFamily.ESP32 })
        assertEquals(43, meshtastic.count { it.family == ChipFamily.NRF52840 })
        assertEquals(4, meshtastic.count { it.family == ChipFamily.RP2 })
        for (name in listOf("Heltec V3", "Heltec V4", "LILYGO T-Beam", "LILYGO T-Deck", "RAK WisBlock 4631", "Seeed Card Tracker T1000-E",
            "Heltec Mesh Node T114", "LilyGo T-Lora C6", "Heltec HT62", "Raspberry Pi Pico W", "RAK WisBlock 11310")) {
            assertNotNull(meshtastic.firstOrNull { it.label == name }, name)
        }
        assertTrue(meshtastic.none { "Hat+" in it.label || "Meshstick" in it.label })
        assertTrue(meshtastic.all { it.bootloaders.isEmpty() })
    }

    @Test fun `the two projects agree about hardware they both list`() {
        fun start(source: List<Board>, label: String) = source.first { it.label == label }.appStart
        assertEquals(start(meshCore, "RAK WisBlock / WisMesh (RAK 4631)"), start(meshtastic, "RAK WisBlock 4631"))
        assertEquals(start(meshCore, "Seeed Studio SenseCAP T1000-E"), start(meshtastic, "Seeed Card Tracker T1000-E"))
        assertEquals(start(meshCore, "Heltec T114"), start(meshtastic, "Heltec Mesh Node T114"))
        assertEquals(start(meshCore, "Seeed Studio Xiao nRF52 WIO"), start(meshtastic, "Seeed Xiao NRF52840 Kit"))
        assertEquals(start(meshCore, "LilyGo T-Echo"), start(meshtastic, "LILYGO T-Echo"))
    }

    /** Optional: with MOBILEMESHFLASHER_MESHTASTIC_FILES set, real Meshtastic nRF52 and Pico files must be accepted for their boards. */
    @Test fun `real Meshtastic nRF52 and Pico files are accepted for their boards`() {
        val dir = System.getenv("MOBILEMESHFLASHER_MESHTASTIC_FILES")?.let { java.io.File(it) } ?: return
        fun only(pattern: String) = dir.listFiles { f -> Regex(pattern).matches(f.name) }.orEmpty().single()
        val rak = Boards.byId("meshtastic-rak4631")!!
        val uf2 = only("firmware-rak4631-.*\\.uf2").let { Firmware(it.name, it.readBytes()) }
        val zip = only("firmware-rak4631-.*-ota\\.zip").let { Firmware(it.name, it.readBytes()) }
        kotlin.test.assertNull(uf2.problemFor(rak)); kotlin.test.assertNull(zip.problemFor(rak))
        assertEquals(Firmware.Kind.NRF_UF2, uf2.kind); assertEquals(Firmware.Kind.NRF_PACKAGE, zip.kind)
        // the same firmware, whichever file it came in: the .uf2 is only padded to whole 256-byte blocks
        val fromZip = zip.dfuImage(rak).firmware
        assertTrue(uf2.dfuImage(rak).firmware.copyOf(fromZip.size).contentEquals(fromZip))
        assertTrue(uf2.canCopyToDrive(rak))
        val pico = only("firmware-pico-.*\\.uf2").let { Firmware(it.name, it.readBytes()) }
        kotlin.test.assertNull(pico.problemFor(Boards.byId("meshtastic-pico")!!))
        assertNotNull(pico.problemFor(rak))
        println("real Meshtastic nRF52/Pico files ok: ${uf2.name}, ${zip.name}, ${pico.name}")
    }

    @Test fun `every listed nRF52 board has a real firmware start and a size that fits below the bootloader`() {
        for (b in Boards.all.filter { it.family == ChipFamily.NRF52840 && it !== Boards.otherNrf52 }) {
            assertTrue(b.appStart == 0x26000L || b.appStart == 0x27000L, "${b.label}: 0x%X".format(b.appStart))
            assertTrue(b.maxAppSize in 1..(0xED000 - b.appStart).toInt(), "${b.label}: ${b.maxAppSize}")
        }
        assertEquals(0L, Boards.otherNrf52.appStart)
    }

    @Test fun `the two RAK boards are as the hand-checked files say`() {
        for ((board, id) in listOf(TestBoards.rak4631 to "WisBlock-RAK4631-Board", TestBoards.rak3401 to "WisBlock-RAK3401-Board")) {
            assertEquals(0x26000L, board.appStart)
            assertEquals(815104, board.maxAppSize)
            assertEquals(listOf(id), board.bootloaders.map { it.boardId })
            assertEquals(0x239A0029L, board.bootloaders.single().usbId)
            assertEquals(0x002A, board.bootloaders.single().cdcOnlyPid)
        }
    }

    @Test fun `SoftDevice 7 boards start one page later`() {
        assertEquals(0x27000L, Boards.all.first { it.label == "Seeed Studio Xiao nRF52 WIO" }.appStart)
        assertEquals(0x27000L, Boards.all.first { it.label == "Seeed Studio SenseCAP T1000-E" }.appStart)
        assertEquals(0x26000L, Boards.all.first { it.label == "Heltec T114" }.appStart)
    }

    @Test fun `bootloader identities are complete where offered and absent elsewhere`() {
        val offered = Boards.all.filter { it.bootloaders.isNotEmpty() }
        assertEquals(21, offered.size)
        for (b in offered) for (i in b.bootloaders) {
            assertTrue(i.boardId.isNotBlank() && (i.usbId shr 16) in setOf(0x239AL, 0x2886L), "${b.label}: ${i.boardId} %08X".format(i.usbId))
        }
        assertTrue(Boards.all.filter { it.family != ChipFamily.NRF52840 }.all { it.bootloaders.isEmpty() })
        assertTrue(0x239A0029L in Boards.bootloaderUsbIds && 0x239A002AL in Boards.bootloaderUsbIds)
    }

    @Test fun `a uf2 for a board with an unknown layout goes where the file says, if that is a real layout`() {
        val image = Firmware("app.uf2", golden("app.uf2")).dfuImage(Boards.otherNrf52)       // built at 0x26000
        assertEquals(5120, image.firmware.size)
        val moved = golden("app.uf2")
        for (at in moved.indices step 512) le32(moved.u32(at + 12) - 0x26000 + 0x1000).copyInto(moved, at + 12)
        assertNotNull(Firmware("x.uf2", moved).problemFor(Boards.otherNrf52))
    }

    @Test fun `a SoftDevice 6 uf2 is refused on a SoftDevice 7 board`() {
        val xiao = Boards.all.first { it.label == "Seeed Studio Xiao nRF52 WIO" }
        val why = Firmware("app.uf2", golden("app.uf2")).problemFor(xiao)
        assertTrue(why != null && "0x27000" in why)
    }

    @Test fun `bootloader updates are refused for boards with no published identity`() {
        val techoLite = Boards.all.first { it.label == "LilyGo T-Echo Lite" }
        val why = Firmware("bl.uf2", golden("bootloader_rak4631_otafix2.2.uf2")).problemFor(techoLite)
        assertTrue(why != null && "not offered" in why)
    }

    @Test fun `boards that share RAK's bootloader accept it, as MeshCore's flasher offers`() {
        val gat = Boards.all.first { it.label == "GAT-IoT GAT562 30s" }
        kotlin.test.assertNull(Firmware("bl.uf2", golden("bootloader_rak4631_otafix2.2.uf2")).problemFor(gat))
        assertNotNull(Firmware("bl.uf2", golden("bootloader_rak3401_otafix2.3.uf2")).problemFor(gat))
    }
}
