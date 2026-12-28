package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspImage
import org.mobilemeshflasher.core.esp.EspPlan
import org.mobilemeshflasher.core.esp.EspUpdate
import org.mobilemeshflasher.core.esp.Partition
import org.mobilemeshflasher.core.esp.PartitionTable
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An app-only file is written into what a board already holds, so the board is looked at first. */
class EspUpdateTest {
    private fun entry(name: String, type: Int, subtype: Int, offset: Long, size: Long): ByteArray =
        byteArrayOf(0xAA.toByte(), 0x50, type.toByte(), subtype.toByte()) + le32(offset, size) + name.toByteArray().copyOf(16) + ByteArray(4)

    private val usual = entry("nvs", 1, 2, 0x9000, 0x5000) + entry("otadata", 1, 0, 0xE000, 0x2000) +
        entry("app0", 0, 0x10, 0x10000, 0x1E0000) + entry("app1", 0, 0x11, 0x1F0000, 0x1E0000) + entry("spiffs", 1, 0x82, 0x3D0000, 0x20000)
    private val withFactory = entry("otadata", 1, 0, 0xE000, 0x2000) + entry("factory", 0, 0, 0x10000, 0x100000) +
        entry("app0", 0, 0x10, 0x110000, 0x100000) + entry("app1", 0, 0x11, 0x210000, 0x100000)

    private fun table(entries: ByteArray) = entries.copyOf(PartitionTable.SIZE).also { for (i in entries.size until it.size) it[i] = 0xFF.toByte() }

    /**
     * One of the two notes saying which slot to start. The checksums are the ones Espressif's own files
     * carry: boot_app0.bin, which every Arduino build writes, is number 1 with 9A 98 43 47.
     */
    private fun note(number: Long, crc: Long, state: Long = 0xFFFFFFFF) = le32(number) + ByteArray(20) { 0xFF.toByte() } + le32(state, crc)
    private val blank = ByteArray(32) { 0xFF.toByte() }
    private val one = note(1, 0x4743989A)
    private val two = note(2, 0x55F63774)
    private val three = note(3, 0xED4A5011)

    private fun check(entries: ByteArray, size: Int = 1_200_000, offset: Long = 0x10000, first: ByteArray = one, second: ByteArray = blank) =
        EspUpdate.check(table(entries), size, offset) { p, n -> (if (p.offset == 0xE000L) first else second).copyOf(n) }

    @Test fun `an ordinary update goes straight on`() {
        for ((a, b) in listOf(one to blank, blank to blank, blank to one)) {
            val v = check(usual, first = a, second = b)
            assertNull(v.problem); assertNull(v.forget); assertNull(v.note)
        }
    }

    @Test fun `a board with nothing on it cannot take an update`() {
        for (blankBoard in listOf(ByteArray(PartitionTable.SIZE) { 0xFF.toByte() }, ByteArray(PartitionTable.SIZE))) {
            val why = assertNotNull(EspUpdate.check(blankBoard, 1000, 0x10000) { _, _ -> error("nothing else to read") }.problem)
            assertTrue("partition table" in why && "-merged.bin" in why && "Nothing was written" in why)
        }
    }

    @Test fun `firmware that does not fit its slot is refused before it runs into the next one`() {
        assertNull(check(usual, size = 0x1E0000).problem)
        assertTrue("does not fit" in assertNotNull(check(usual, size = 0x1E0001).problem))
    }

    @Test fun `a board laid out with firmware elsewhere is not written at the usual address`() {
        val elsewhere = entry("app0", 0, 0x10, 0x20000, 0x100000)
        assertTrue("0x20000" in assertNotNull(check(elsewhere).problem))
    }

    @Test fun `a board last updated over Wi-Fi is switched back to the slot being written`() {
        val v = check(usual, first = one, second = two)                  // number 2 starts the second slot
        assertNull(v.problem)
        assertEquals(0xE000L, v.forget?.offset)
        assertTrue("app1" in v.note!! && "app0" in v.note!!)
        assertNull(check(usual, first = three, second = two).forget)     // number 3 is back round to the first
    }

    @Test fun `a damaged or failed note does not count`() {
        assertNull(check(usual, first = one, second = note(2, 0x12345678)).forget)          // wrong checksum
        assertNull(check(usual, first = one, second = note(2, 0x55F63774, state = 4)).forget)   // marked as having failed to start
    }

    @Test fun `with a factory slot the note is what sends a board elsewhere`() {
        assertNull(check(withFactory, size = 0x80000, first = blank).forget)                // blank: starts the factory slot, where this goes
        assertEquals(0xE000L, check(withFactory, size = 0x80000, first = one).forget?.offset)
    }

    @Test fun `the notes read as the bootloader reads them`() {
        val slots = PartitionTable.read(table(usual), 0)
        assertEquals("app0", EspUpdate.startedSlot(slots, blank, blank)?.name)
        assertEquals("app0", EspUpdate.startedSlot(slots, one, blank)?.name)
        assertEquals("app1", EspUpdate.startedSlot(slots, one, two)?.name)
        assertEquals("app0", EspUpdate.startedSlot(slots, three, two)?.name)
        assertEquals(listOf("nvs", "otadata", "app0", "app1", "spiffs"), slots.map(Partition::name))
    }

    @Test fun `erasing first is refused for a file that leans on what the erase removes`() {
        val app = ByteArray(4096).also { it[0] = 0xE9.toByte(); it[12] = 9 }
        assertTrue("would not start" in assertNotNull(EspPlan.eraseProblem(EspImage(app, "heltec_v4_repeater-v1.19.0-a292187.bin"))))
        assertNull(EspPlan.eraseProblem(EspImage(app, "heltec_v4_repeater-v1.19.0-a292187-merged.bin")))
    }

    @Test fun `an address that does not suit the file is pointed out`() {
        val app = EspImage(ByteArray(4096).also { it[0] = 0xE9.toByte(); it[12] = 9 }, "app.bin")
        val full = EspImage(ByteArray(0x9000).also { it[0] = 0xE9.toByte(); it[12] = 9; usual.copyInto(it, 0x8000) }, "full.bin")
        assertNull(EspPlan.addressWarning(app, null)); assertNull(EspPlan.addressWarning(app, 0x10000)); assertNull(EspPlan.addressWarning(full, 0))
        assertTrue("replaces the board's bootloader" in assertNotNull(EspPlan.addressWarning(app, 0)))
        assertTrue("belongs at 0x0" in assertNotNull(EspPlan.addressWarning(full, 0x10000)))
    }

    /** Set MOBILEMESHFLASHER_REAL_FIRMWARE to a folder of real MeshCore .bin files: the layout each full image installs must take its own update. */
    @Test fun `real MeshCore images install a layout that takes MeshCore updates`() {
        val folder = System.getenv("MOBILEMESHFLASHER_REAL_FIRMWARE") ?: return
        val images = File(folder).listFiles()!!.filter { it.name.endsWith("-merged.bin") }
        assertTrue(images.isNotEmpty())
        for (f in images) {
            val b = f.readBytes()
            val v = EspUpdate.check(b.copyOfRange(0x8000, 0x8C00), b.size - 0x10000, 0x10000) { p, n -> b.copyOfRange(p.offset.toInt(), p.offset.toInt() + n) }
            assertNull(v.problem, f.name); assertNull(v.forget, "${f.name} starts its first slot")
        }
    }
}
