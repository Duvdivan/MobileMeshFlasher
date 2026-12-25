package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Copying a .uf2 onto a board's bootloader drive: which files, which boards, and which drives. */
class Uf2DriveTest {
    private val pico = Boards.byId("rpi-pico-w-rp2040-waveshare-sx1262")!!
    private val pico2 = Boards.byId("rpi-pico-w-rp2350-waveshare-sx1262")!!

    /** The test firmware re-tagged as Pico firmware for [family], at the address Pico flash starts. */
    private fun picoUf2(family: Long): ByteArray {
        val f = golden("app.uf2")
        for (at in f.indices step 512) {
            le32(f.u32(at + 12) - 0x26000 + 0x10000000).copyInto(f, at + 12)
            le32(family).copyInto(f, at + 28)
        }
        return f
    }
    private val rp2040Fw = Firmware("PicoW_repeater.uf2", picoUf2(0xE48BFF56))
    private val rp2350Fw = Firmware("Pico2W_repeater.uf2", picoUf2(0xE48BFF59))
    private val rakFw = Firmware("rak.uf2", golden("app.uf2"))
    private val rakBootloader = Firmware("bl.uf2", golden("bootloader_rak4631_otafix2.2.uf2"))

    private val picoDrive = "UF2 Bootloader v3.0\r\nModel: Raspberry Pi RP2\r\nBoard-ID: RPI-RP2\r\n"
    private val pico2Drive = "UF2 Bootloader v1.0\r\nModel: Raspberry Pi RP2350\r\nBoard-ID: RP2350\r\n"
    private val rak4631Drive = "UF2 Bootloader 0.9.2-OTAFIX2.2-BP1.3 lib/nrfx (v2.0.0)\r\nModel: WisBlock RAK4631 Board\r\nBoard-ID: WisBlock-RAK4631-Board\r\nDate: Apr 13 2026\r\n"

    @Test fun `Pico firmware is recognised and tied to its chip`() {
        assertEquals(Firmware.Kind.RP2_UF2, rp2040Fw.kind)
        assertEquals(Firmware.Kind.RP2_UF2, rp2350Fw.kind)
        assertNull(rp2040Fw.problemFor(pico))
        assertNull(rp2350Fw.problemFor(pico2))
        assertNotNull(rp2040Fw.problemFor(pico2))                 // an RP2350's boot ROM ignores RP2040 firmware
        assertNotNull(rp2350Fw.problemFor(pico))
        assertNotNull(rp2040Fw.problemFor(TestBoards.rak4631))
        assertNotNull(rp2040Fw.problemFor(TestBoards.heltecV4))
    }

    @Test fun `only files a bootloader drive understands can be copied to one`() {
        assertTrue(rp2040Fw.canCopyToDrive(pico))
        assertFalse(rp2040Fw.canCopyToDrive(pico2))
        assertTrue(rakFw.canCopyToDrive(TestBoards.rak4631))
        assertTrue(rakBootloader.canCopyToDrive(TestBoards.rak4631))
        assertFalse(rakBootloader.canCopyToDrive(TestBoards.rak3401))            // wrong board's bootloader
        assertFalse(Firmware("fw.zip", golden("app.zip")).canCopyToDrive(TestBoards.rak4631))   // packages go over serial
        assertFalse(rakFw.canCopyToDrive(TestBoards.heltecV4))
    }

    @Test fun `the drive's own description is read`() {
        val info = DriveInfo.parse(rak4631Drive)
        assertEquals("0.9.2-OTAFIX2.2-BP1.3 lib/nrfx (v2.0.0)", info.bootloader)
        assertEquals("WisBlock RAK4631 Board", info.model)
        assertEquals("WisBlock-RAK4631-Board", info.boardId)
        assertEquals("RPI-RP2", DriveInfo.parse(picoDrive).boardId)
    }

    @Test fun `a folder that is not a bootloader drive is refused`() {
        assertNotNull(Uf2Drive.check(null, pico, rp2040Fw).refusal)
        assertNotNull(Uf2Drive.check("just a text file", pico, rp2040Fw).refusal)
    }

    @Test fun `a Pico's drive is accepted for a Pico and refused for anything else`() {
        for ((board, fw, drive) in listOf(Triple(pico, rp2040Fw, picoDrive), Triple(pico2, rp2350Fw, pico2Drive))) {
            val v = Uf2Drive.check(drive, board, fw)
            assertNull(v.refusal); assertNull(v.warning)
        }
        assertNotNull(Uf2Drive.check(picoDrive, TestBoards.rak4631, rakFw).refusal)
        assertNotNull(Uf2Drive.check(rak4631Drive, pico, rp2040Fw).refusal)
    }

    @Test fun `the right nRF52 drive is accepted without fuss`() {
        val v = Uf2Drive.check(rak4631Drive, TestBoards.rak4631, rakBootloader)
        assertNull(v.refusal); assertNull(v.warning)
    }

    @Test fun `a drive naming another board asks before copying, and says what is at stake`() {
        // a RAK 3401 that shipped with the 4631's bootloader: legitimate, but the user must confirm
        val bl3401 = Firmware("bl.uf2", golden("bootloader_rak3401_otafix2.3.uf2"))
        val v = Uf2Drive.check(rak4631Drive, TestBoards.rak3401, bl3401)
        assertNull(v.refusal)
        assertTrue(v.warning != null && "WisBlock-RAK4631-Board" in v.warning!! && "unusable" in v.warning!!)
        val firmwareOnly = Uf2Drive.check(rak4631Drive, TestBoards.rak3401, rakFw)
        assertTrue(firmwareOnly.warning != null && "unusable" !in firmwareOnly.warning!!)
    }

    @Test fun `a board with no published bootloader identity relies on the drive check alone`() {
        val techo = Boards.all.first { it.label == "LilyGo T-Echo Lite" }
        val drive = "UF2 Bootloader 0.6.1\r\nModel: LilyGo T-Echo\r\nBoard-ID: nRF52840-TEcho-v1\r\n"
        val v = Uf2Drive.check(drive, techo, rakFw)
        assertNull(v.refusal); assertNull(v.warning)
    }
}
