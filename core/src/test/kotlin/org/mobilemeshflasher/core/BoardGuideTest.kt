package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspChip
import org.mobilemeshflasher.core.esp.EspRomLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BoardGuideTest {
    private fun names(list: List<BoardGuide.Candidate>) = list.map { it.board.label }

    @Test fun `a Heltec V3 is among the boards its chip, flash and USB chip leave`() {
        // As a tester's board: ESP32-S3, 8 MB, behind a CP2102 (10C4:EA60).
        val all = BoardGuide.espCandidates(EspChip.ESP32_S3, 8, 0x10C4EA60L)
        val v3 = assertNotNull(all.firstOrNull { it.board.label == "Heltec v3" }, names(all).toString())
        assertEquals(BoardGuide.Strength.MATCHES, v3.strength)
        assertTrue(all.none { it.board.label == "Heltec v4" }, "the V4's firmware is laid out for 16 MB, more than this board has")
        assertTrue(all.all { it.board.chip == EspChip.ESP32_S3 })
        assertTrue(all.all { it.board.flashMb <= 8 })
        // the strong matches come first
        val firstPossible = all.indexOfFirst { it.strength == BoardGuide.Strength.POSSIBLE }
        if (firstPossible >= 0) assertTrue(all.drop(firstPossible).none { it.strength == BoardGuide.Strength.MATCHES && it.notes.contains("same USB id") })
        println("Heltec V3 (S3, 8 MB, CP2102): ${all.size} candidates, ${all.count { it.strength == BoardGuide.Strength.MATCHES }} strong; first: ${names(all).take(8)}")
    }

    @Test fun `a Heltec V4 is found by its own USB port and 16 MB`() {
        val all = BoardGuide.espCandidates(EspChip.ESP32_S3, 16, 0x303A1001L)
        val v4 = assertNotNull(all.firstOrNull { it.board.label == "Heltec v4" })
        assertEquals(BoardGuide.Strength.MATCHES, v4.strength)
        assertTrue("same USB id" in v4.notes)
        assertNotNull(all.firstOrNull { it.board.label == "Heltec v3" }, "an 8 MB layout would fit, so it stays, lower down")
        assertEquals(BoardGuide.Strength.POSSIBLE, all.first { it.board.label == "Heltec v3" }.strength)
        assertTrue(all.indexOfFirst { it.board.label == "Heltec v4" } < all.indexOfFirst { it.board.label == "Heltec v3" })
        println("Heltec V4 (S3, 16 MB, native USB): ${all.size} candidates, ${all.count { it.strength == BoardGuide.Strength.MATCHES }} strong; first: ${names(all).take(8)}")
    }

    @Test fun `a different chip rules a board out, and nothing softer does`() {
        val c3 = BoardGuide.espCandidates(EspChip.ESP32_C3, 4, 0x303A1001L)
        assertTrue(c3.isNotEmpty() && c3.all { it.board.chip == EspChip.ESP32_C3 })
        // a board whose definition lists another USB chip is kept, marked, and moved down
        val v4OnBridge = BoardGuide.espCandidates(EspChip.ESP32_S3, 16, 0x10C4EA60L).first { it.board.label == "Heltec v4" }
        assertEquals(BoardGuide.Strength.POSSIBLE, v4OnBridge.strength)
        assertTrue(v4OnBridge.notes.any { "not yours" in it })
        // with the flash size unread, nothing is ruled out by it
        val unread = BoardGuide.espCandidates(EspChip.ESP32_S3, null, null)
        assertTrue(unread.size > BoardGuide.espCandidates(EspChip.ESP32_S3, 4, null).size)
        assertTrue(unread.all { it.strength == BoardGuide.Strength.POSSIBLE })
    }

    @Test fun `boards with no published chip are named, not hidden`() {
        val unplaced = BoardGuide.espBoardsWithoutChip
        assertTrue(unplaced.size in 1..15, unplaced.size.toString())
        val placed = EspChip.entries.flatMap { BoardGuide.espCandidates(it, null, null) }.map { it.board }
        val everyEsp = Boards.all.filter { it.family == ChipFamily.ESP32 && it.source.isNotEmpty() }
        assertEquals(everyEsp.size, placed.size + unplaced.size, "every listed ESP32 board is either a candidate for its chip or listed as unplaced")
    }

    @Test fun `nRF52 boards sharing a USB name are all listed`() {
        val rak = Boards.announcing("WisCore RAK4631 Board").map { it.label }
        assertTrue(rak.size >= 10 && "RAK WisBlock / WisMesh (RAK 4631)" in rak && "RAK WisMesh Tag" in rak, rak.toString())
        assertEquals(emptyList(), Boards.announcing("nothing announces this"))
    }

    @Test fun `picture links are well formed`() {
        val v3 = Boards.all.first { it.label == "Heltec v3" }
        assertTrue(v3.pictures.isNotEmpty())
        assertEquals("https://flasher.meshtastic.org/img/devices/heltec-v3.svg", BoardGuide.pictureUrl(v3.pictures.first()))
        assertTrue(BoardGuide.pictureSearchUrl(v3).startsWith("https://duckduckgo.com/?") && "Heltec+v3" in BoardGuide.pictureSearchUrl(v3))
        assertTrue(Boards.all.flatMap { it.pictures }.all { Regex("[A-Za-z0-9_.-]+\\.(svg|png|jpg|webp)").matches(it) })
        assertTrue(BoardGuide.checklist.size >= 4)
    }

    @Test fun `identifying a board reads its chip and flash and writes nothing`() {
        for (chip in listOf(EspChip.ESP32_S3, EspChip.ESP32, EspChip.ESP32_C3)) {
            val rom = FakeEspRom(1 shl 20, chip, jedecId = 0x1740C8)                 // an 8 MB part
            val before = rom.flash.copyOf()
            val id = EspRomLoader(rom.link, chip.watchdogs != null, {}, FakeClock()).identify()
            assertEquals(chip, id.chip)
            assertEquals(8L shl 20, id.flashBytes)
            assertTrue(rom.flash.contentEquals(before), "flash must be untouched")
        }
    }
}
