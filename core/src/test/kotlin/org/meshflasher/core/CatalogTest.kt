package org.meshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Guards the generated board list against a generator or input change that would quietly make it wrong. */
class CatalogTest {
    @Test fun `the catalogue covers MeshCore's flasher list`() {
        assertEquals(71 + 2, Boards.all.size)
        assertEquals(Boards.all.size, Boards.all.map { it.id }.toSet().size, "ids are unique")
        assertEquals(39 + 1, Boards.all.count { it.family == ChipFamily.ESP32 })
        assertEquals(30 + 1, Boards.all.count { it.family == ChipFamily.NRF52840 })
        assertEquals(2, Boards.all.count { it.family == ChipFamily.RP2 })
        for (name in listOf("Heltec v3", "Heltec v4", "LilyGo T-Beam (SX1262)", "Seeed Studio Xiao C3", "Seeed Studio Xiao S3 WIO",
            "Seeed Studio Wio Tracker L1 Pro", "Seeed Studio SenseCAP T1000-E", "Heltec T114", "LilyGo T-Echo", "RAK WisMesh Tag")) {
            assertNotNull(Boards.all.firstOrNull { it.label == name }, name)
        }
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
