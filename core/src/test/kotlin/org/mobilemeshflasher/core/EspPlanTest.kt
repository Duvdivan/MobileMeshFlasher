package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspImage
import org.mobilemeshflasher.core.esp.EspPlan
import org.mobilemeshflasher.core.nrf.MiniJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A full install that writes more than one file, as Meshtastic's does. */
class EspPlanTest {
    private fun partition(name: String, type: Int, subtype: Int, offset: Long, size: Long): ByteArray =
        byteArrayOf(0xAA.toByte(), 0x50, type.toByte(), subtype.toByte()) + le32(offset, size) + name.toByteArray().copyOf(16) + ByteArray(4)

    /** A full image for [chipId] with Meshtastic's 8 MB layout: two app slots and a filesystem partition. */
    private fun fullImage(chipId: Int = 9, withSecondApp: Boolean = true): ByteArray {
        val b = ByteArray(0x20000)
        b[0] = 0xE9.toByte(); b[12] = chipId.toByte()
        val table = listOfNotNull(
            partition("nvs", 1, 0x02, 0x9000, 0x5000),
            partition("app0", 0, 0x10, 0x10000, 0x330000),
            if (withSecondApp) partition("app1", 0, 0x11, 0x340000, 0x330000) else null,
            partition("spiffs", 1, 0x82, 0x670000, 0x180000),
        )
        table.fold(0x8000) { at, entry -> entry.copyInto(b, at); at + 32 }
        return b
    }

    /** An application image whose description block names [project]. */
    private fun app(project: String, chipId: Int = 9, size: Int = 4096): ByteArray {
        val b = ByteArray(size)
        b[0] = 0xE9.toByte(); b[12] = chipId.toByte()
        le32(0xABCD5432).copyInto(b, 32)
        project.toByteArray().copyInto(b, 32 + 48)
        return b
    }
    private fun littlefs(size: Int = 8192) = ByteArray(size).also { "littlefs".toByteArray().copyInto(it, 8) }

    private val main = EspImage(fullImage(), "firmware-heltec-v3.factory.bin")

    @Test fun `a single file plans a single write`() {
        val plan = EspPlan.build(main, null)
        assertEquals(1, plan.size)
        assertEquals(0L, plan.single().offset)
        assertEquals(0x10000L, EspPlan.build(EspImage(app("workspace"), "firmware.bin"), null).single().offset)
    }

    @Test fun `extra files go where the firmware's own partition table says`() {
        val plan = EspPlan.build(main, null, listOf("mt-esp32s3-ota.bin" to app("MeshtasticOTA"), "littlefs-heltec-v3.bin" to littlefs()))
        assertEquals(listOf(0x0L, 0x340000L, 0x670000L), plan.map { it.offset })
        assertTrue("app1" in plan[1].label && "spiffs" in plan[2].label)
    }

    @Test fun `the update helper is recognised by what it is, under either of its names`() {
        assertTrue(EspImage(app("MeshtasticOTA"), "renamed.bin").isUpdateHelper)
        assertTrue(EspImage(app("Meshtastic-OTA"), "bleota-c3.bin").isUpdateHelper)
        assertTrue(!EspImage(app("workspace"), "bleota.bin").isUpdateHelper)
    }

    @Test fun `an update helper chosen as the firmware is refused, because it would replace the firmware`() {
        val why = Firmware("mt-esp32s3-ota.bin", app("MeshtasticOTA")).problemFor(TestBoards.heltecV3)
        assertTrue(why != null && "update helper" in why)
        assertNull(Firmware("firmware.bin", app("workspace")).problemFor(TestBoards.heltecV3))
    }

    @Test fun `extras need a full image to say where they go`() {
        val appOnly = EspImage(app("workspace"), "firmware-heltec-v3.bin")
        assertFailsWith<FlashException> { EspPlan.build(appOnly, null, listOf("littlefs.bin" to littlefs())) }
        assertFailsWith<FlashException> { EspPlan.build(main, 0x10000, listOf("littlefs.bin" to littlefs())) }
    }

    @Test fun `things that are not an update helper or a filesystem are refused as extras`() {
        assertFailsWith<FlashException> { EspPlan.build(main, null, listOf("firmware.bin" to app("workspace"))) }
        assertFailsWith<FlashException> { EspPlan.build(main, null, listOf("notes.txt" to "hello there, this is text".toByteArray())) }
    }

    @Test fun `an update helper for another chip is refused`() {
        val e = assertFailsWith<FlashException> { EspPlan.build(main, null, listOf("mt-esp32-ota.bin" to app("MeshtasticOTA", chipId = 0))) }
        assertTrue("ESP32-S3" in e.message!!)
    }

    @Test fun `an extra that does not fit its partition, or has no partition, is refused`() {
        assertFailsWith<FlashException> { EspPlan.build(main, null, listOf("littlefs.bin" to littlefs(0x180000 + 4096))) }
        val noSecondApp = EspImage(fullImage(withSecondApp = false), "x.factory.bin")
        assertFailsWith<FlashException> { EspPlan.build(noSecondApp, null, listOf("mt-esp32s3-ota.bin" to app("MeshtasticOTA"))) }
    }

    @Test fun `a filesystem image built for a different partition size is refused`() {
        fun sized(blocks: Int) = littlefs().also { le32(4096L, blocks.toLong()).copyInto(it, 24) }
        val spiffs = main.partitions.first { it.subtype == 0x82 }
        val right = (spiffs.size / 4096).toInt()
        assertEquals(2, EspPlan.build(main, null, listOf("littlefs.bin" to sized(right))).size)
        val e = assertFailsWith<FlashException> { EspPlan.build(main, null, listOf("littlefs.bin" to sized(right - 128))) }
        assertTrue("different board" in e.message!!)
    }

    /** The whole run as the app does it: one connection, every file of the plan written and verified in turn. */
    @Test fun `every file of a plan lands at its own place in one session`() {
        val rom = FakeEspRom(8 shl 20, jedecId = 0x1740C8)
        val loader = org.mobilemeshflasher.core.esp.EspRomLoader(rom.link, true, {}, FakeClock()).apply { connect(); detectChip(); prepare(115200) }
        val helper = app("MeshtasticOTA").also { it[100] = 7 }
        val plan = EspPlan.build(main, null, listOf("mt-esp32s3-ota.bin" to helper, "littlefs-heltec-v3.bin" to littlefs().also { it[40] = 9 }))
        assertEquals(3, plan.size)
        for (w in plan) loader.write(w.data, w.offset) {}
        for (w in plan) assertTrue(w.data.contentEquals(rom.flash.copyOfRange(w.offset.toInt(), w.offset.toInt() + w.data.size)), w.label)
        assertEquals(0x55, rom.flash[0x340000 - 1].toInt())                       // between the files: untouched
        assertEquals(0x55, rom.flash[0x670000 - 1].toInt())
    }

    @Test fun `two extras for the same place are refused`() {
        assertFailsWith<FlashException> { EspPlan.build(main, null, listOf("a-littlefs.bin" to littlefs(), "b-littlefs.bin" to littlefs())) }
    }

    @Test fun `the partition table of a full image is read`() {
        assertEquals(listOf("nvs", "app0", "app1", "spiffs"), main.partitions.map { it.name })
        assertEquals(0x340000L, main.partitions.first { it.isSecondApp }.offset)
        assertEquals(0x180000L, main.partitions.first { it.isFilesystem }.size)
        assertTrue(EspImage(app("workspace"), "x.bin").partitions.isEmpty())
    }

    /**
     * Optional check against a real Meshtastic release: set MOBILEMESHFLASHER_MESHTASTIC_FILES to a folder holding
     * a board's .factory.bin, its littlefs-*.bin, the matching mt-*-ota.bin and its .mt.json manifest. The
     * addresses this app plans must be the ones Meshtastic's own manifest gives.
     */
    @Suppress("UNCHECKED_CAST")
    @Test fun `a real Meshtastic install is planned at the addresses Meshtastic's manifest gives`() {
        val dir = System.getenv("MOBILEMESHFLASHER_MESHTASTIC_FILES")?.let { File(it) } ?: return
        val manifests = dir.listFiles { f -> f.name.endsWith(".mt.json") }.orEmpty()
        var checked = 0
        for (m in manifests) {
            val json = MiniJson.parse(m.readText()) as Map<String, Any?>
            val parts = (json["part"] as? List<Map<String, Any?>>) ?: continue
            val files = json["files"] as List<Map<String, Any?>>
            fun file(part: String?) = files.firstOrNull { it["part_name"] == part && part != null }?.get("name") as? String
            val factory = files.map { it["name"] as String }.firstOrNull { it.endsWith(".factory.bin") }?.let { File(dir, it) } ?: continue
            if (!factory.exists()) continue
            val image = EspImage(factory.readBytes(), factory.name)
            val extras = listOfNotNull(file("app1"), file("spiffs")).map { File(dir, it) }.filter { it.exists() }.map { it.name to it.readBytes() }
            val plan = EspPlan.build(image, null, extras)
            fun offsetOf(name: String) = (parts.first { it["name"] == name }["offset"] as String).removePrefix("0x").toLong(16)
            for (w in plan.drop(1)) {
                val partName = w.label.substringAfter("→ ")
                assertEquals(offsetOf(partName), w.offset, "${factory.name}: ${w.label}")
                checked++
            }
            assertNotNull(image.chip)
            println("real Meshtastic install ok: ${factory.name} (${image.chip?.label}) -> " + plan.joinToString { "${it.label} @0x%X".format(it.offset) })
        }
        assertTrue(checked > 0, "no extra files were checked in $dir")
        // every real filesystem image is refused beside another board's firmware
        val factories = dir.listFiles { f -> f.name.endsWith(".factory.bin") }.orEmpty()
        val filesystems = dir.listFiles { f -> f.name.startsWith("littlefs-") }.orEmpty()
        var crossed = 0
        for (f in factories) for (fs in filesystems) {
            val own = fs.name.removePrefix("littlefs-") == f.name.removePrefix("firmware-").removeSuffix(".factory.bin") + ".bin"
            if (own) continue
            assertFailsWith<FlashException>("${fs.name} beside ${f.name}") { EspPlan.build(EspImage(f.readBytes(), f.name), null, listOf(fs.name to fs.readBytes())) }
            crossed++
        }
        println("real Meshtastic filesystem images refused beside another board's firmware: $crossed pairs")
    }
}
