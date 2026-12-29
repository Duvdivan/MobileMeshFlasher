package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspChip
import org.mobilemeshflasher.core.esp.EspImage
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirmwareTest {
    /** An application image for [chipId]; with [bootloaderAt] 0x1000 it is laid out as a merged file for an original ESP32. */
    private fun espImage(chipId: Int, size: Int = 0x9000, partitionTable: Boolean = false, bootloaderAt: Int = 0): ByteArray {
        val b = ByteArray(size)
        if (bootloaderAt > 0) b.fill(0xFF.toByte(), 0, bootloaderAt)
        b[bootloaderAt] = 0xE9.toByte(); b[bootloaderAt + 12] = chipId.toByte()
        if (partitionTable) { b[0x8000] = 0xAA.toByte(); b[0x8001] = 0x50 }
        return b
    }

    @Test fun `files are identified by content`() {
        assertEquals(Firmware.Kind.NRF_PACKAGE, Firmware("a.bin", golden("app.zip")).kind)
        assertEquals(Firmware.Kind.NRF_UF2, Firmware("a.bin", golden("app.uf2")).kind)
        assertEquals(Firmware.Kind.ESP_IMAGE, Firmware("a.zip", espImage(9)).kind)
        assertEquals(Firmware.Kind.ESP_IMAGE, Firmware("a.bin", espImage(0, partitionTable = true, bootloaderAt = 0x1000)).kind)
        assertEquals(Firmware.Kind.UNKNOWN, Firmware("a.bin", "hello".toByteArray()).kind)
        assertEquals(Firmware.Kind.UNKNOWN, Firmware("a.bin", ByteArray(0)).kind)
        assertEquals(Firmware.Kind.UNKNOWN, Firmware("a.bin", ByteArray(0x9000) { 0xFF.toByte() }).kind)
    }

    @Test fun `firmware only fits its own chip family`() {
        val nrf = Firmware("fw.zip", golden("app.zip"))
        val esp = Firmware("fw.bin", espImage(9))
        assertNull(nrf.problemFor(TestBoards.rak4631))
        assertNull(nrf.problemFor(TestBoards.rak3401))
        assertNull(nrf.problemFor(Boards.otherNrf52))
        assertNotNull(nrf.problemFor(TestBoards.heltecV4))
        assertNull(esp.problemFor(TestBoards.heltecV3))
        assertNull(esp.problemFor(TestBoards.heltecV4))
        assertNull(esp.problemFor(Boards.otherEsp32))
        assertNotNull(esp.problemFor(TestBoards.rak4631))
        assertNotNull(Firmware("x", ByteArray(10)).problemFor(TestBoards.rak4631))
    }

    @Test fun `each chip's image is recognised from its header`() {
        for (chip in EspChip.entries) {
            val image = Firmware("fw.bin", espImage(chip.imageChipId)).espImage()
            assertEquals(chip, image.chip)
        }
        assertEquals(EspChip.ESP32, Firmware("fw.bin", espImage(0, partitionTable = true, bootloaderAt = 0x1000)).espImage().chip)
    }

    @Test fun `an image for a chip this app does not know is refused`() {
        assertNotNull(Firmware("fw.bin", espImage(77)).problemFor(TestBoards.heltecV4))
        assertFailsWith<FlashException> { Firmware("fw.bin", espImage(77)).espImage() }
    }

    @Test fun `write address follows what the file is`() {
        assertEquals(0x0L, Firmware("fw.bin", espImage(9, partitionTable = true)).espImage().autoOffset)
        assertEquals(0x10000L, Firmware("fw.bin", espImage(9)).espImage().autoOffset)
        assertEquals(0x0L, Firmware("fw-merged.bin", espImage(9)).espImage().autoOffset)
        // an original-ESP32 merged file starts with 0x1000 of padding and still goes to 0x0, padding included
        assertEquals(0x0L, Firmware("fw.bin", espImage(0, partitionTable = true, bootloaderAt = 0x1000)).espImage().autoOffset)
    }

    @Test fun `a Pico takes only Pico firmware`() {
        val pico = Boards.all.first { it.family == ChipFamily.RP2 }
        assertNotNull(Firmware("fw.bin", espImage(9)).problemFor(pico))
        assertNotNull(Firmware("fw.uf2", golden("app.uf2")).problemFor(pico))
    }

    /**
     * Optional check against real release files: set MOBILEMESHFLASHER_REAL_FIRMWARE to a folder of MeshCore
     * `.bin` files named `<chip>__<anything>.bin` (chip as in EspChip.label, e.g. `ESP32-C3__xiao.bin`).
     */
    @Test fun `real release files are read as the chips they were built for`() {
        val dir = System.getenv("MOBILEMESHFLASHER_REAL_FIRMWARE")?.let { File(it) } ?: return
        val files = dir.listFiles { f -> f.name.endsWith(".bin") && "__" in f.name }.orEmpty()
        assertTrue(files.isNotEmpty(), "no files in $dir")
        for (f in files) {
            val image = EspImage(f.readBytes(), f.name)
            assertTrue(image.isEspImage, f.name)
            assertEquals(f.name.substringBefore("__"), image.chip?.label, f.name)
            if ("merged" in f.name) {
                assertEquals(image.chip!!.bootloaderOffset, image.headerAt, "${f.name}: first header")
                assertTrue(image.hasPartitionTable, "${f.name}: partition table")
                assertEquals(0L, image.autoOffset)
            } else {
                assertEquals(0x10000L, image.autoOffset, f.name)
            }
            println("real file ok: ${f.name} -> ${image.chip?.label}, header at 0x%X, write at 0x%X".format(image.headerAt, image.autoOffset))
        }
    }

    @Test fun `every firmware source has a name, a description and a secure address`() {
        val sources = FirmwareSources.all
        assertTrue(sources.size >= 5)
        assertEquals(sources.size, sources.map { it.url }.toSet().size)
        for (s in sources) {
            assertTrue(s.name.isNotBlank() && s.about.endsWith("."), s.name)
            assertTrue(Regex("https://[a-z0-9.-]+(/[A-Za-z0-9_./-]*)?").matches(s.url), s.url)
        }
        assertTrue(sources.take(3).all { "MeshCore" in it.name || "Meshtastic" in it.name }, "the projects themselves come first")
    }

    /**
     * Optional: set MOBILEMESHFLASHER_COMMUNITY_FIRMWARE to a folder of nRF52 files from the community
     * projects listed in [FirmwareSources] (named rak4631-… or wio_tracker_l1-…). Each must be accepted
     * for the board it names, as that board is recognised on USB.
     */
    @Test fun `community firmware files are in a form this app takes`() {
        val dir = System.getenv("MOBILEMESHFLASHER_COMMUNITY_FIRMWARE")?.let { java.io.File(it) } ?: return
        val usbNames = mapOf("rak4631" to "WisCore RAK4631 Board", "wio_tracker_l1" to "Seeed Wio Tracker L1")
        var checked = 0
        for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
            val usb = usbNames.entries.firstOrNull { f.name.startsWith(it.key + "-") }?.value ?: continue
            val board = Boards.detectNrf52(usb)!!
            val firmware = Firmware(f.name, f.readBytes())
            assertTrue(firmware.kind == Firmware.Kind.NRF_UF2 || firmware.kind == Firmware.Kind.NRF_PACKAGE, "${f.name}: ${firmware.kind}")
            assertNull(firmware.problemFor(board), f.name)
            assertTrue(firmware.dfuImage(board).firmware.size > 100_000, f.name)
            checked++
        }
        assertTrue(checked > 0, "no files checked in $dir")
        println("community firmware accepted: $checked files")
    }

    @Test fun `a Conduit's file is known by its name`() {
        val n = FirmwareName.parse("heltec_v4_conduit-2026-12-26.6967d397-merged.bin")
        assertEquals(FirmwareRole.CONDUIT, n.role); assertEquals("heltec-v4", n.board?.id); assertTrue(!n.role!!.hasCommandLine, "it has a setup of its own")
        assertEquals("heltec-v3", FirmwareName.parse("heltec_v3_conduit-2026-11-28.ff37c9da-merged.bin").board?.id)
    }
}
