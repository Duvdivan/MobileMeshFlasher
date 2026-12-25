package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.nrf.BootloaderUf2
import org.mobilemeshflasher.core.nrf.DfuImage
import org.mobilemeshflasher.core.nrf.NrfSerialDfu
import org.mobilemeshflasher.core.nrf.Uf2
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Uses the two real OTAFIX release files, and the bootloaders from the same releases' serial packages. */
class BootloaderUpdateTest {
    private val rak4631 = "bootloader_rak4631_otafix2.2.uf2"
    private val rak3401 = "bootloader_rak3401_otafix2.3.uf2"
    private val ack = hex("c000000000c0")

    /** Rewrites one 32-bit word of the file's payload at a flash [address]. */
    private fun patched(name: String, address: Long, value: Long): ByteArray {
        val f = golden(name)
        for (at in f.indices step 512) {
            val start = f.u32(at + 12)
            if (address >= start && address < start + f.u32(at + 16)) {
                le32(value).copyInto(f, at + 32 + (address - start).toInt())
                return f
            }
        }
        error("address not in file")
    }

    private fun cases() = listOf(Triple(rak4631, TestBoards.rak4631, "rak4631"), Triple(rak3401, TestBoards.rak3401, "rak3401"))

    @Test fun `real release files are recognised as bootloader updates`() {
        for ((file, _, _) in cases()) assertEquals(Firmware.Kind.NRF_BOOTLOADER, Firmware(file, golden(file)).kind)
        assertEquals(Firmware.Kind.NRF_UF2, Firmware("app.uf2", golden("app.uf2")).kind)
    }

    @Test fun `version and board are read out of the bootloader itself`() {
        val a = BootloaderUf2.read(golden(rak4631))
        assertEquals("0.9.2-OTAFIX2.2-BP1.3", a.version)
        assertEquals("WisBlock-RAK4631-Board", a.boardId)
        val b = BootloaderUf2.read(golden(rak3401))
        assertEquals("0.9.2-OTAFIX2.3-BP1.4", b.version)
        assertEquals("WisBlock-RAK3401-Board", b.boardId)
    }

    @Test fun `extracted bootloader is the official one apart from blank padding`() {
        for ((file, board, tag) in cases()) {
            val mine = BootloaderUf2.toDfuImage(golden(file), board, file).firmware
            val official = golden("bootloader_${tag}_official.bin")
            assertEquals(39168, mine.size)
            assertEquals(0, mine.size % 4)
            var differing = 0
            for (i in official.indices) if (mine[i] != official[i]) {
                // the only differences allowed: a UF2 pads its last block with zeros where the build left flash blank
                assertEquals(0, mine[i].toInt(), "offset $i")
                assertEquals(0xFF.toByte(), official[i], "offset $i")
                differing++
            }
            assertTrue(differing < 256, "$differing bytes differ")
            assertTrue(mine.drop(official.size).all { it.toInt() == 0 })
        }
    }

    @Test fun `init packet is what adafruit-nrfutil builds, and matches the official header`() {
        for ((file, board, tag) in cases()) {
            val image = BootloaderUf2.toDfuImage(golden(file), board, file)
            assertContentEquals(golden("bootloader_${tag}_expected.dat"), image.initPacket)
            // same device type, revision and SoftDevice rule as the release's own package; only the checksum differs
            assertContentEquals(golden("bootloader_${tag}_official.dat").copyOf(12), image.initPacket.copyOf(12))
            assertEquals(DfuImage.Target.BOOTLOADER, image.target)
        }
    }

    @Test fun `sends exactly the bytes adafruit-nrfutil sends for a bootloader update`() {
        for ((file, board, tag) in cases()) {
            val link = FakeLink { ack }
            NrfSerialDfu(link, {}, FakeClock()).update(BootloaderUf2.toDfuImage(golden(file), board, file)) {}
            assertContentEquals(golden("bootloader_${tag}_serial_stream.bin"), link.written.toByteArray(), tag)
        }
    }

    @Test fun `a bootloader for the other RAK board is refused`() {
        val e = assertFailsWith<FlashException> { BootloaderUf2.toDfuImage(golden(rak3401), TestBoards.rak4631, "x") }
        assertTrue("WisBlock-RAK3401-Board" in e.message!! && "RAK 4631" in e.message!!)
        assertFailsWith<FlashException> { BootloaderUf2.toDfuImage(golden(rak4631), TestBoards.rak3401, "x") }
        assertNotNull(Firmware("x", golden(rak3401)).problemFor(TestBoards.rak4631))
        assertNull(Firmware("x", golden(rak3401)).problemFor(TestBoards.rak3401))
        assertNull(Firmware("x", golden(rak4631)).problemFor(TestBoards.rak4631))
    }

    @Test fun `a bootloader never fits a Heltec`() {
        assertNotNull(Firmware("x", golden(rak4631)).problemFor(TestBoards.heltecV4))
    }

    @Test fun `a bootloader file is not accepted as application firmware`() {
        assertFailsWith<FlashException> { Uf2.toDfuImage(golden(rak4631), 0x26000, TestBoards.rak4631.maxAppSize, "x") }
    }

    @Test fun `a file that writes outside the bootloader area is refused`() {
        val f = golden(rak4631)
        le32(0x26000).copyInto(f, 512 * 20 + 12)                      // retarget one block into the firmware area
        val e = assertFailsWith<FlashException> { BootloaderUf2.read(f) }
        assertTrue("outside" in e.message!!)
    }

    @Test fun `a file with blocks for something else mixed in is refused`() {
        val f = golden(rak4631)
        le32(Uf2.FAMILY_NRF52840).copyInto(f, 512 * 30 + 28)
        assertFailsWith<FlashException> { BootloaderUf2.read(f) }
    }

    @Test fun `a bootloader that moves the memory layout is refused`() {
        assertFailsWith<FlashException> { BootloaderUf2.read(patched(rak4631, 0x10001014, 0xF0000)) }
        assertFailsWith<FlashException> { BootloaderUf2.read(patched(rak4631, 0x10001018, 0xFF000)) }
    }

    @Test fun `a bootloader built for another vendor's board is refused`() {
        // 0xFD800 header, then key/value pairs; the USB id is the third pair
        val e = assertFailsWith<FlashException> { BootloaderUf2.toDfuImage(patched(rak4631, 0xFD800 + 16 + 2 * 8 + 4, 0x239A0045), TestBoards.rak4631, "x") }
        assertTrue("239A:0045" in e.message!!)
    }

    @Test fun `code that cannot be a bootloader is refused`() {
        assertFailsWith<FlashException> { BootloaderUf2.read(patched(rak4631, 0xF4000, 0x00001000)) }   // stack pointer not in RAM
        assertFailsWith<FlashException> { BootloaderUf2.read(patched(rak4631, 0xF4004, 0x00026001)) }   // starts outside itself
        assertFailsWith<FlashException> { BootloaderUf2.read(patched(rak4631, 0xFD800, 0)) }            // settings block gone
    }

    @Test fun `a truncated bootloader file is refused`() {
        assertFailsWith<FlashException> { BootloaderUf2.read(golden(rak4631).copyOf(512 * 40 + 100)) }
        // whole blocks missing from the front: the code no longer starts where it must
        assertFailsWith<FlashException> { BootloaderUf2.read(golden(rak4631).copyOfRange(512 * 12, 512 * 145)) }
    }

    @Test fun `bootloader start packet uses the bootloader size slot`() {
        val link = FakeLink { ack }
        val image = BootloaderUf2.toDfuImage(golden(rak4631), TestBoards.rak4631, "x")
        NrfSerialDfu(link, {}, FakeClock()).update(image) {}
        val first = link.writes.first()
        // after the mark and 4 header bytes: packet type 3, mode 2, then sizes SD=0, BL=39168, APP=0
        assertContentEquals(le32(3, 2, 0, 39168, 0), first.copyOfRange(5, 25))
    }
}
