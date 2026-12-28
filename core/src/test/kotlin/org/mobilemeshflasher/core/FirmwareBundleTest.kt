package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspImage
import org.mobilemeshflasher.core.esp.EspPlan
import org.mobilemeshflasher.core.nrf.MiniJson
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirmwareBundleTest {
    private fun zipOf(files: List<Pair<String, ByteArray>>, stored: Set<String> = emptySet()): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in files) {
                val e = ZipEntry(name)
                if (name in stored) {
                    e.method = ZipEntry.STORED; e.size = bytes.size.toLong(); e.compressedSize = bytes.size.toLong()
                    e.crc = java.util.zip.CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(e); z.write(bytes); z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun partition(name: String, type: Int, subtype: Int, offset: Long, size: Long): ByteArray {
        val e = ByteArray(32)
        e[0] = 0xAA.toByte(); e[1] = 0x50; e[2] = type.toByte(); e[3] = subtype.toByte()
        le32(offset, size).copyInto(e, 4)
        name.toByteArray().copyInto(e, 12)
        return e
    }

    /** A full image for chip [chipId] (9 = ESP32-S3, 5 = ESP32-C3) with a second app slot and a filesystem partition. */
    private fun factory(chipId: Int): ByteArray {
        val b = ByteArray(0x20000) { (it * 31).toByte() }
        b[0] = 0xE9.toByte(); b[12] = chipId.toByte(); b[13] = 0
        val table = partition("app0", 0, 0x10, 0x10000, 0x330000) + partition("app1", 0, 0x11, 0x340000, 0x330000) +
            partition("spiffs", 1, 0x82, 0x670000, 0x180000)
        ByteArray(0xC00) { 0xFF.toByte() }.copyInto(b, 0x8000)
        table.copyInto(b, 0x8000)
        return b
    }

    private fun helper(chipId: Int): ByteArray {
        val b = ByteArray(4096)
        b[0] = 0xE9.toByte(); b[12] = chipId.toByte()
        le32(0xABCD5432).copyInto(b, 32)
        "MeshtasticOTA".toByteArray().copyInto(b, 32 + 48)
        return b
    }

    private fun littlefs(blocks: Int) = ByteArray(8192).also { "littlefs".toByteArray().copyInto(it, 8); le32(4096L, blocks.toLong()).copyInto(it, 24) }

    private val version = "2.7.26.54e0d8d"
    private val release = listOf(
        "device-install.sh" to "#!/bin/sh\n".toByteArray(),
        "firmware-heltec-v4-$version.factory.bin" to factory(9),
        "firmware-heltec-v4-$version.bin" to helper(9).also { "workspace".toByteArray().copyInto(it, 32 + 48); it[32 + 48 + 9] = 0 },
        "littlefs-heltec-v4-$version.bin" to littlefs(0x180),
        "firmware-heltec-v4-tft-$version.factory.bin" to factory(9),
        "littlefs-heltec-v4-tft-$version.bin" to littlefs(0x100),           // built for another layout
        "firmware-some-c3-board-$version.factory.bin" to factory(5),
        "mt-esp32s3-ota.bin" to helper(9),
        "mt-esp32c3-ota.bin" to helper(5),
    )

    @Test fun `a zip is read by its table of contents, packed or not, and checked`() {
        val big = ByteArray(300_000) { (it % 251).toByte() }
        val bytes = zipOf(listOf("a.txt" to "hello".toByteArray(), "big.bin" to big, "plain.bin" to big), stored = setOf("plain.bin"))
        val zip = ZipArchive(BytesAccess(bytes))
        assertEquals(listOf("a.txt", "big.bin", "plain.bin"), zip.entries.map { it.name })
        assertEquals("hello", String(zip.read(zip.entry("a.txt")!!)))
        assertTrue(zip.read(zip.entry("big.bin")!!).contentEquals(big))
        assertTrue(zip.read(zip.entry("plain.bin")!!).contentEquals(big))
        assertEquals(0, zip.entry("plain.bin")!!.method)
        assertNull(zip.entry("missing"))
        // one flipped byte inside a file is caught by its checksum
        val at = bytes.size / 2
        val damaged = bytes.copyOf().also { it[at] = (it[at].toInt() xor 0x55).toByte() }
        assertFailsWith<FlashException> { ZipArchive(BytesAccess(damaged)).let { z -> z.entries.forEach { z.read(it) } } }
        assertFailsWith<FlashException> { ZipArchive(BytesAccess(ByteArray(100))) }
        assertFailsWith<FlashException> { ZipArchive(BytesAccess(bytes.copyOf(bytes.size - 40))) }
        assertFailsWith<FlashException> { zip.read(zip.entry("big.bin")!!, maxSize = 1000) }
    }

    @Test fun `the same zip reads the same from a file on disk`() {
        val bytes = zipOf(release)
        val file = File.createTempFile("bundle", ".zip")
        try {
            file.writeBytes(bytes)
            RandomAccessFile(file, "r").use { raf ->
                val zip = ZipArchive(FileAccess(raf))
                assertEquals(release.map { it.first }, zip.entries.map { it.name })
                for ((name, content) in release) assertTrue(zip.read(zip.entry(name)!!).contentEquals(content), name)
            }
        } finally { file.delete() }
    }

    @Test fun `a release zip lists its boards and the right three files are picked for one`() {
        val bundle = assertNotNull(FirmwareBundle.open(ZipArchive(BytesAccess(zipOf(release))), "firmware-esp32s3-$version.zip"))
        assertEquals(version, bundle.version)
        assertEquals(listOf("heltec-v4", "heltec-v4-tft", "some-c3-board"), bundle.targets)
        assertEquals("Heltec V4", bundle.nameFor("heltec-v4")); assertEquals("heltec-v4", bundle.boardFor("heltec-v4")?.id)
        assertNull(bundle.nameFor("some-c3-board")); assertNull(bundle.boardFor("some-c3-board"))        // not in Meshtastic's list

        val pick = bundle.select("heltec-v4")
        assertEquals("firmware-heltec-v4-$version.factory.bin", pick.main.name)    // the full image, not the update-only .bin
        assertEquals(listOf("mt-esp32s3-ota.bin", "littlefs-heltec-v4-$version.bin"), pick.extras.map { it.name })
        assertEquals(emptyList(), pick.notes)
        val plan = EspPlan.build(EspImage(pick.main.bytes, pick.main.name), null, pick.extras.map { it.name to it.bytes })
        assertEquals(listOf(0x0L, 0x340000L, 0x670000L), plan.map { it.offset })
    }

    @Test fun `the helper is chosen by the chip it is built for, not by its name`() {
        val pick = FirmwareBundle.open(ZipArchive(BytesAccess(zipOf(release))), "x.zip")!!.select("some-c3-board")
        assertEquals(listOf("mt-esp32c3-ota.bin"), pick.extras.map { it.name })
        assertTrue(pick.notes.single().startsWith("This zip has no filesystem image"))
    }

    @Test fun `an extra that does not fit the board is left out and said so, and the firmware still goes`() {
        val pick = FirmwareBundle.open(ZipArchive(BytesAccess(zipOf(release))), "x.zip")!!.select("heltec-v4-tft")
        assertEquals(listOf("mt-esp32s3-ota.bin"), pick.extras.map { it.name })
        assertTrue("Left out the filesystem image" in pick.notes.single() && "different board" in pick.notes.single(), pick.notes.toString())
        assertFailsWith<FlashException> { FirmwareBundle.open(ZipArchive(BytesAccess(zipOf(release))), "x.zip")!!.select("no-such-board") }
    }

    @Test fun `other zips are not taken for a release`() {
        assertNull(FirmwareBundle.open(ZipArchive(BytesAccess(golden("app.zip"))), "app.zip"))               // an nRF52 update package
        assertNull(FirmwareBundle.open(ZipArchive(BytesAccess(zipOf(listOf("readme.txt" to ByteArray(10))))), "x.zip"))
    }

    /**
     * Optional, against the real thing: set MOBILEMESHFLASHER_MESHTASTIC_ZIPS to a folder of Meshtastic
     * release zips. Every board in every zip is selected, and for every ESP32 board the address planned
     * for each extra file must equal the one in that board's own .mt.json manifest inside the zip.
     */
    @Suppress("UNCHECKED_CAST")
    @Test fun `every board in real Meshtastic release zips is picked and placed as its manifest says`() {
        val dir = System.getenv("MOBILEMESHFLASHER_MESHTASTIC_ZIPS")?.let { File(it) } ?: return
        var zips = 0
        for (file in dir.listFiles { f -> f.name.endsWith(".zip") }.orEmpty().sortedBy { it.name }) {
            RandomAccessFile(file, "r").use { raf ->
                val zip = ZipArchive(FileAccess(raf))
                val bundle = assertNotNull(FirmwareBundle.open(zip, file.name), file.name)
                var esp = 0; var placed = 0; var other = 0; val leftOut = mutableListOf<String>()
                for (target in bundle.targets) {
                    val pick = bundle.select(target)
                    if (pick.main.kind != Firmware.Kind.ESP_IMAGE) {
                        assertTrue(pick.main.kind == Firmware.Kind.NRF_UF2 || pick.main.kind == Firmware.Kind.RP2_UF2, "$target: ${pick.main.kind}")
                        assertEquals(emptyList(), pick.extras); other++; continue
                    }
                    esp++
                    leftOut += pick.notes.map { "$target: $it" }
                    val plan = EspPlan.build(EspImage(pick.main.bytes, pick.main.name), null, pick.extras.map { it.name to it.bytes })
                    val manifest = zip.entry("firmware-$target-${bundle.version}.mt.json")?.let { MiniJson.parse(String(zip.read(it))) as Map<String, Any?> }
                    val parts = manifest?.get("part") as? List<Map<String, Any?>>
                    val files = manifest?.get("files") as? List<Map<String, Any?>>
                    for (w in plan.drop(1)) {
                        val partName = w.label.substringAfter("→ ")
                        val fileName = w.label.substringBefore(" →")
                        if (parts != null) {
                            val offset = (parts.first { it["name"] == partName }["offset"] as String).removePrefix("0x").toLong(16)
                            assertEquals(offset, w.offset, "$target: ${w.label}")
                        }
                        if (files != null && parts != null) {
                            // The manifest names the same file for that slot. It calls the second application
                            // slot "app1" as a role, even where the partition itself is named "flashApp".
                            val subtype = parts.first { it["name"] == partName }["subtype"]
                            val role = if (subtype == "ota_1") "app1" else partName
                            assertEquals(fileName, files.firstOrNull { it["part_name"] == role }?.get("name"), "$target: $partName")
                        }
                        placed++
                    }
                }
                println("real release ${file.name}: ${bundle.targets.size} boards; $esp ESP32 with $placed extra files placed as their manifests say; $other nRF52/Pico; left out: ${leftOut.size}")
                leftOut.take(6).forEach { println("   $it") }
                zips++
            }
        }
        assertTrue(zips > 0, "no zips in $dir")
    }
}
