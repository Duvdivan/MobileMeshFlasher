package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspChip
import org.mobilemeshflasher.core.esp.EspProtocol
import org.mobilemeshflasher.core.esp.EspRomLoader
import org.mobilemeshflasher.core.nrf.MiniJson
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EspRomLoaderTest {
    private val image = Random(43).nextBytes(70_001).also { it[0] = 0xE9.toByte() }

    private fun loader(rom: FakeEspRom, nativeUsb: Boolean) = EspRomLoader(rom.link, nativeUsb, {}, FakeClock())

    /** Connects, identifies the chip and prepares it, as a flash run does. */
    private fun ready(rom: FakeEspRom, nativeUsb: Boolean, baud: Int = 115200) =
        loader(rom, nativeUsb).apply { connect(); detectChip(); prepare(baud) }

    @Suppress("UNCHECKED_CAST")
    private fun json(name: String) = MiniJson.parse(golden(name).toString(Charsets.UTF_8)) as Map<String, Any?>

    // ---- agreement with esptool ----

    @Suppress("UNCHECKED_CAST")
    @Test fun `every command matches what esptool sends`() {
        val root = json("esp_commands.json")
        val block = hex(root["block_hex"] as String)
        val ours = mapOf(
            "sync" to listOf(EspProtocol.sync()),
            "read_reg" to listOf(EspProtocol.readReg(0x40001000)),
            "write_reg" to listOf(EspProtocol.writeReg(0x600080B0, 0x50D83AA1)),
            "spi_attach" to listOf(EspProtocol.spiAttach()),
            "set_params_16mb" to listOf(EspProtocol.setFlashParams(16L * 1024 * 1024)),
            "defl_begin" to listOf(EspProtocol.deflBegin(1651278, 912345, 0x10000)),
            "defl_block" to listOf(EspProtocol.deflData(block, 7)),
            "md5" to listOf(EspProtocol.md5(0x10000, 1651278)),
            "read_flash" to listOf(EspProtocol.readFlash(0x8000, 64), EspProtocol.readFlash(0x8040, 36)),
            "change_baud" to listOf(EspProtocol.changeBaud(921600)),
        )
        val cases = root["cases"] as List<Map<String, Any?>>
        assertEquals(ours.keys, cases.map { it["name"] as String }.toSet())
        for (case in cases) {
            val name = case["name"] as String
            val theirs = case["commands"] as List<Map<String, Any?>>
            val mine = ours.getValue(name)
            assertEquals(theirs.size, mine.size, name)
            theirs.zip(mine).forEach { (t, m) ->
                assertEquals((t["op"] as Double).toInt(), m.op, "$name op")
                assertEquals(t["data"] as String, m.data.toHex(), "$name data")
                assertEquals((t["chk"] as Double).toLong(), m.checksum, "$name checksum")
                assertEquals(t["frame"] as String, EspProtocol.frame(m).toHex(), "$name frame")
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun sequence(raw: Any?): List<List<Any>> =
        (raw as List<List<Any?>>).map { op -> listOf(op[0] as String) + op.drop(1).map { (it as Double).toLong() } }

    @Suppress("UNCHECKED_CAST")
    @Test fun `every chip's layout and register conversations are esptool's`() {
        val chips = json("esp_chips.json")["chips"] as Map<String, Map<String, Any?>>
        assertEquals(EspChip.entries.map { it.label }.toSet(), chips.keys)
        for (chip in EspChip.entries) {
            val g = chips.getValue(chip.label)
            fun n(k: String) = (g.getValue(k) as Double).toLong()
            assertEquals(n("IMAGE_CHIP_ID"), chip.imageChipId.toLong(), "${chip.label} image chip id")
            assertEquals(n("BOOTLOADER_FLASH_OFFSET"), chip.bootloaderOffset.toLong(), "${chip.label} bootloader offset")
            assertEquals(n("SPI_REG_BASE"), chip.spiBase, "${chip.label} SPI base")
            assertEquals(n("SPI_USR_OFFS"), chip.spiUsr.toLong()); assertEquals(n("SPI_USR2_OFFS"), chip.spiUsr2.toLong())
            assertEquals(n("SPI_MISO_DLEN_OFFS"), chip.spiMisoDlen.toLong()); assertEquals(n("SPI_W0_OFFS"), chip.spiW0.toLong())
            assertEquals(g["defl_begin"], EspProtocol.deflBegin(4096, 1024, 0x10000, chip.deflBeginWords).data.toHex(), "${chip.label} compressed-write start")

            // Over the chip's own USB: watchdogs off (where the chip has that port), then the flash id read.
            val rom = FakeEspRom(1 shl 20, chip)
            val l = loader(rom, nativeUsb = true).apply { connect(); assertEquals(chip, detectChip()) }
            rom.regOps.clear()
            l.prepare(115200)
            val watchdogs = g["watchdog_sequence"]?.let { sequence(it) } ?: emptyList()
            assertEquals(watchdogs.isEmpty(), chip.watchdogs == null, "${chip.label} has watchdog handling exactly when esptool does")
            assertEquals(watchdogs + sequence(g["flash_id_sequence"]), rom.regOps, "${chip.label} register conversation")
            assertEquals(n("flash_id"), l.readFlashId(), "${chip.label} flash id")

            // Before the reset line is pulled: the bit that would keep an S3 in its bootloader is cleared, and nothing else.
            rom.maskedWrites.clear(); rom.regOps.clear()
            l.reset()
            assertEquals((g["before_reset"] as List<List<Any?>>).map { w -> w.map { (it as Double).toLong() } }, rom.maskedWrites, "${chip.label} before a reset")
            assertTrue(rom.regOps.isEmpty(), "${chip.label}: nothing else is touched before a reset")
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun `flash sizes are read from the id as esptool reads them`() {
        val sizes = json("esp_chips.json")["flash_sizes"] as Map<String, String>
        for ((code, text) in sizes) {
            val bytes = text.dropLast(2).toLong() * (if (text.endsWith("KB")) 1024 else 1024 * 1024)
            assertEquals(bytes, EspChip.flashSizeFromId(code.toLong() shl 16), "capacity code $code")
        }
        assertNull(EspChip.flashSizeFromId(0xFFFFFF))
        assertNull(EspChip.flashSizeFromId(0))
    }

    // ---- identifying the chip ----

    @Test fun `each kind of chip is identified, old and new`() {
        for (chip in EspChip.entries) {
            val l = loader(FakeEspRom(1 shl 16, chip), nativeUsb = false).apply { connect() }
            assertEquals(chip, l.detectChip(), chip.label)
        }
    }

    @Test fun `an unknown Espressif chip is refused`() {
        // the original ESP32's ROM path (no chip id report), but with an identification word nothing matches
        val rom = FakeEspRom(1 shl 16, EspChip.ESP32)
        val l = EspRomLoader(MagicOverride(rom, 0x0BAD1DEA), false, {}, FakeClock()).apply { connect() }
        val e = assertFailsWith<FlashException> { l.detectChip() }
        assertTrue("0BAD1DEA" in e.message!!.uppercase(), e.message)
    }

    @Test fun `a chip locked to signed firmware is refused`() {
        val rom = FakeEspRom(1 shl 16, EspChip.ESP32_S3).apply { secureDownload = true }
        val l = loader(rom, nativeUsb = true).apply { connect() }
        val e = assertFailsWith<FlashException> { l.detectChip() }
        assertTrue("secure download" in e.message!!)
    }

    // ---- flash size ----

    @Test fun `the flash size comes from the flash chip, not from the board name`() {
        val rom = FakeEspRom(1 shl 20, jedecId = 0x1740C8)                 // an 8 MB part
        val size = loader(rom, nativeUsb = true).apply { connect(); detectChip() }.prepare(115200)
        assertEquals(8L * 1024 * 1024, size)
        assertEquals(8L * 1024 * 1024, rom.paramsSize)
    }

    @Test fun `an unreadable flash id falls back to the user's choice, or stops`() {
        val rom = FakeEspRom(1 shl 20, jedecId = 0xFFFFFF)
        val l = loader(rom, nativeUsb = true).apply { connect(); detectChip() }
        assertEquals(4L * 1024 * 1024, l.prepare(115200, flashSizeOverride = 4L * 1024 * 1024))
        val e = assertFailsWith<FlashException> { loader(FakeEspRom(1 shl 20, jedecId = 0xFFFFFF), true).apply { connect(); detectChip() }.prepare(115200) }
        assertTrue("by hand" in e.message!!)
    }

    // ---- writing ----

    @Test fun `image lands in flash at the offset and verifies, on every chip`() {
        for (chip in EspChip.entries) {
            val rom = FakeEspRom(1 shl 20, chip)
            val l = ready(rom, nativeUsb = chip.watchdogs != null)
            val percents = mutableListOf<Int>()
            l.write(image, 0x10000) { percents += it }
            assertContentEquals(image, rom.flash.copyOfRange(0x10000, 0x10000 + image.size), chip.label)
            assertEquals(0x55, rom.flash[0x10000 - 1].toInt())                   // below the image: untouched
            assertEquals(0x55, rom.flash[0x10000 + 70_656].toInt())              // above the erased kilobyte: untouched
            assertEquals(100, percents.last())
        }
    }

    @Test fun `native USB boards get the watchdogs turned off and no speed change`() {
        val rom = FakeEspRom(1 shl 20)
        ready(rom, nativeUsb = true, baud = 921600)
        assertEquals(
            listOf(0x600080B0L to 0x50D83AA1L, 0x60008098L to 0L, 0x600080B0L to 0L,
                   0x600080B8L to 0x8F1D312AL, 0x600080B4L to 0x80000000L, 0x600080B8L to 0L),
            rom.regWrites.take(6),
        )
        assertFalse(EspProtocol.CHANGE_BAUDRATE in rom.ops)
    }

    @Test fun `bridge boards change speed and leave the watchdogs alone`() {
        val rom = FakeEspRom(1 shl 20, EspChip.ESP32)
        ready(rom, nativeUsb = false, baud = 921600)
        assertTrue(rom.regWrites.none { it.first in 0x60008000L..0x600B2000L })
        assertTrue(EspProtocol.CHANGE_BAUDRATE in rom.ops)
        assertTrue("baud=921600" in rom.link.events)
    }

    @Test fun `erase-all leaves the whole chip blank`() {
        val rom = FakeEspRom(1 shl 18)
        ready(rom, nativeUsb = true).eraseAll(1 shl 18) {}
        assertTrue(rom.flash.all { it == 0xFF.toByte() })
    }

    @Test fun `a flash that does not match the file fails verification`() {
        val rom = FakeEspRom(1 shl 20).apply { corruptAfterWrite = true }
        val e = assertFailsWith<FlashException> { ready(rom, nativeUsb = true).write(image, 0) {} }
        assertTrue("FAILED" in e.message!!)
    }

    @Test fun `an error from the board stops the flash`() {
        val rom = FakeEspRom(1 shl 20)
        val l = ready(rom, nativeUsb = true)
        rom.failOp = EspProtocol.FLASH_DEFL_DATA
        assertFailsWith<FlashException> { l.write(image, 0) {} }
    }

    @Test fun `a block that arrives damaged is sent again`() {
        val rom = FakeEspRom(1 shl 20).apply { damagedBlocks = 2 }
        ready(rom, nativeUsb = true).write(image, 0) {}
        assertTrue(image.contentEquals(rom.flash.copyOf(image.size)))
    }

    @Test fun `a block that keeps arriving damaged ends the flash`() {
        val rom = FakeEspRom(1 shl 20).apply { damagedBlocks = 3 }
        val e = assertFailsWith<FlashException> { ready(rom, nativeUsb = true).write(image, 0) {} }
        assertTrue("write block 1 of" in e.message!!)
    }

    @Test fun `looking at a board restarts it, even if it could not be made out`() {
        val rom = FakeEspRom(1 shl 16, EspChip.ESP32_S3).apply { secureDownload = true }
        val l = loader(rom, nativeUsb = true).apply { connect() }
        val before = rom.link.events.size
        assertFailsWith<FlashException> { l.identify() }
        assertTrue(rom.link.events.size > before, "the reset line was pulled")
    }

    @Test fun `a board that never answers gives up with instructions`() {
        val rom = FakeEspRom(1 shl 16).apply { answersToSync = false }
        val e = assertFailsWith<FlashException> { loader(rom, nativeUsb = true).connect() }
        assertTrue("hold BOOT" in e.message!!)
        assertFalse(loader(rom, nativeUsb = true).isWaiting())
    }

    @Test fun `a bootloader that is already waiting is found without a reset`() {
        val rom = FakeEspRom(1 shl 16)
        assertTrue(loader(rom, nativeUsb = false).isWaiting())
        assertTrue(rom.link.events.isEmpty(), "no line was touched: ${rom.link.events}")
    }

    @Test fun `flash is read back whole, and a region can be blanked without touching its neighbours`() {
        val rom = FakeEspRom(1 shl 18)
        Random(7).nextBytes(rom.flash)
        val before = rom.flash.copyOf()
        val l = ready(rom, nativeUsb = true)
        assertContentEquals(before.copyOfRange(0x8000, 0x8C00), l.readFlash(0x8000, 0xC00))
        assertContentEquals(before.copyOfRange(0x123, 0x123 + 100), l.readFlash(0x123, 100))
        l.blank(0xE000, 0x2000)
        assertTrue((0xE000 until 0x10000).all { rom.flash[it] == 0xFF.toByte() })
        assertContentEquals(before.copyOfRange(0, 0xE000), rom.flash.copyOfRange(0, 0xE000))
        assertContentEquals(before.copyOfRange(0x10000, before.size), rom.flash.copyOfRange(0x10000, before.size))
    }

    @Test fun `a board that goes quiet is reported, not waited on forever`() {
        val quiet = EspRomLoader(FakeLink(), true, {}, FakeClock())
        assertFailsWith<FlashException> { quiet.detectChip() }
    }
}

/** A ROM whose identification word is forced to [magic] (which must hold no 0xC0 or 0xDB byte), for the "unknown chip" case. */
private class MagicOverride(private val rom: FakeEspRom, private val magic: Long) : SerialLink by rom.link {
    private var pending = ByteArray(0)
    override fun write(data: ByteArray) {
        // a READ_REG of the identification word: answer it ourselves
        val isMagicRead = data.size >= 14 && data[2].toInt() == EspProtocol.READ_REG && data.copyOfRange(9, 13).u32(0) == EspProtocol.CHIP_MAGIC_REG
        if (!isMagicRead) { rom.link.write(data); return }
        val packet = byteArrayOf(1, EspProtocol.READ_REG.toByte(), 4, 0) + le32(magic) + byteArrayOf(0, 0, 0, 0)
        pending += byteArrayOf(0xC0.toByte()) + packet + byteArrayOf(0xC0.toByte())
    }
    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        if (pending.isEmpty()) return rom.link.read(buffer, timeoutMs)
        val n = minOf(buffer.size, pending.size)
        pending.copyInto(buffer, 0, 0, n); pending = pending.copyOfRange(n, pending.size)
        return n
    }
}
