package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.nrf.Crc16
import org.mobilemeshflasher.core.nrf.DfuPackage
import org.mobilemeshflasher.core.nrf.InitPacket
import org.mobilemeshflasher.core.nrf.NotABootloaderException
import org.mobilemeshflasher.core.nrf.NrfSerialDfu
import org.mobilemeshflasher.core.nrf.Uf2
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NrfDfuTest {
    private val ack = hex("c000000000c0")
    private val max = TestBoards.rak4631.maxAppSize

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return out.toByteArray()
    }

    @Test fun `sends exactly the bytes adafruit-nrfutil sends`() {
        val image = DfuPackage.read(golden("app.zip"), max, "app.zip")
        val link = FakeLink { ack }
        val percents = mutableListOf<Int>()
        NrfSerialDfu(link, {}, FakeClock()).update(image) { percents += it }
        assertContentEquals(golden("nrf_serial_stream.bin"), link.written.toByteArray())
        assertEquals(100, percents.last())
        assertEquals(percents.sorted(), percents)
    }

    @Test fun `package firmware and init packet are the files in the zip`() {
        val image = DfuPackage.read(golden("app.zip"), max, "app.zip")
        assertContentEquals(golden("app_packaged.bin"), image.firmware)
        assertContentEquals(golden("app.dat"), image.initPacket)
    }

    @Test fun `builds the same init packet as adafruit-nrfutil`() {
        assertContentEquals(golden("app.dat"), InitPacket.build(golden("app_packaged.bin")))
    }

    @Test fun `crc matches the value nrfutil stored`() {
        val dat = golden("app.dat")
        assertEquals(dat.u16(dat.size - 2), Crc16.compute(golden("app_packaged.bin")))
    }

    @Test fun `uf2 becomes the same firmware and init packet`() {
        val app = golden("app.bin")
        val image = Uf2.toDfuImage(golden("app.uf2"), 0x26000, max, "app.uf2")
        assertContentEquals(app, image.firmware.copyOf(app.size))
        assertEquals((app.size + 255) / 256 * 256, image.firmware.size)
        assertContentEquals(golden("app_uf2_expected.dat"), image.initPacket)
    }

    @Test fun `uf2 aimed at another address is refused`() {
        val e = assertFailsWith<FlashException> { Uf2.toDfuImage(golden("app.uf2"), 0x27000, max, "x") }
        assertTrue("0x26000" in e.message!!)
    }

    @Test fun `uf2 for another chip family is refused`() {
        val uf2 = golden("app.uf2")
        for (at in uf2.indices step 512) le32(0xE48BFF56L).copyInto(uf2, at + 28)   // RP2040's family
        assertFailsWith<FlashException> { Uf2.toDfuImage(uf2, 0x26000, max, "x") }
    }

    @Test fun `damaged uf2 is refused`() {
        val uf2 = golden("app.uf2")
        uf2[512 * 3 + 508] = 0
        assertFailsWith<FlashException> { Uf2.parse(uf2) }
        assertFailsWith<FlashException> { Uf2.parse(golden("app.uf2").copyOf(700)) }
    }

    @Test fun `oversized firmware is refused`() {
        assertFailsWith<FlashException> { DfuPackage.read(golden("app.zip"), 1000, "x") }
        assertFailsWith<FlashException> { Uf2.toDfuImage(golden("app.uf2"), 0x26000, 1000, "x") }
    }

    @Test fun `package that replaces the bootloader is refused`() {
        val manifest = """{"manifest":{"bootloader":{"bin_file":"b.bin","dat_file":"b.dat"},"dfu_version":0.5}}"""
        val e = assertFailsWith<FlashException> {
            DfuPackage.read(zip("manifest.json" to manifest.toByteArray(), "b.bin" to ByteArray(8), "b.dat" to ByteArray(14)), max, "x")
        }
        assertTrue("bootloader" in e.message!!)
    }

    @Test fun `package whose firmware does not match its checksum is refused`() {
        val bin = golden("app_packaged.bin").also { it[100] = (it[100] + 1).toByte() }
        val manifest = """{"manifest":{"application":{"bin_file":"app.bin","dat_file":"app.dat"}}}"""
        val e = assertFailsWith<FlashException> {
            DfuPackage.read(zip("manifest.json" to manifest.toByteArray(), "app.bin" to bin, "app.dat" to golden("app.dat")), max, "x")
        }
        assertTrue("damaged" in e.message!!)
    }

    @Test fun `package for another device type is refused`() {
        val dat = golden("app.dat").also { it[0] = 0x51 }
        val manifest = """{"manifest":{"application":{"bin_file":"app.bin","dat_file":"app.dat"}}}"""
        assertFailsWith<FlashException> {
            DfuPackage.read(zip("manifest.json" to manifest.toByteArray(), "app.bin" to golden("app_packaged.bin"), "app.dat" to dat), max, "x")
        }
    }

    @Test fun `ordinary zip is refused`() {
        assertFailsWith<FlashException> { DfuPackage.read(zip("readme.txt" to "hi".toByteArray()), max, "x") }
    }

    @Test fun `a silent board fails after three tries instead of hanging`() {
        val link = FakeLink()
        val image = DfuPackage.read(golden("app.zip"), max, "app.zip")
        val e = assertFailsWith<FlashException> { NrfSerialDfu(link, {}, FakeClock()).update(image) {} }
        assertEquals(3, link.writes.size)
        assertTrue("bootloader" in e.message!!)
    }

    @Test fun `firmware that gives back what it is sent is not taken for a bootloader`() {
        val echo = FakeLink { it }
        val e = assertFailsWith<NotABootloaderException> { NrfSerialDfu(echo, {}, FakeClock()).update(DfuPackage.read(golden("app.zip"), max, "app.zip")) {} }
        assertTrue("nothing was written" in e.message!!)
        assertEquals(3, echo.writes.size, "only the first packet was ever sent, three times")
    }

    @Test fun `a lost acknowledgement is retried with the same packet`() {
        var n = 0
        val link = FakeLink { if (++n == 2) ByteArray(0) else ack }   // drop the ack for the 2nd write
        val image = DfuPackage.read(golden("app.zip"), max, "app.zip")
        NrfSerialDfu(link, {}, FakeClock()).update(image) {}
        assertContentEquals(link.writes[1], link.writes[2])
        val expected = golden("nrf_serial_stream.bin")
        assertEquals(expected.size + link.writes[1].size, link.written.size())
    }

    @Test fun `waits for the erase before sending more`() {
        val clock = FakeClock()
        val image = DfuPackage.read(golden("app.zip"), max, "app.zip")
        NrfSerialDfu(FakeLink { ack }, {}, clock).update(image) {}
        assertTrue(clock.slept >= 500, "slept ${clock.slept} ms")
    }

    @Test fun `bootloader touch is 1200 baud then DTR dropped`() {
        val link = FakeLink()
        UsbTouch.send(link, FakeClock())
        assertEquals(listOf("baud=1200", "dtr=true", "dtr=false"), link.events)
    }
}
