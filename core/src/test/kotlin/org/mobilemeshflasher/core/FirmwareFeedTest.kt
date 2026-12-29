package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Run on a cut of what the publishers really had on offer on 2026-12-28: release names, dates and file names as they were. */
class FirmwareFeedTest {
    private val listings: Map<String, List<Release>> by lazy {
        val out = linkedMapOf<String, MutableList<Release>>()
        var files = mutableListOf<ReleaseFile>()
        for (line in javaClass.getResource("/releases-2026-12-28.txt")!!.readText().lines().filter { it.isNotEmpty() }) when {
            line.startsWith("# ") -> out[line.drop(2)] = mutableListOf()
            line.startsWith("= ") -> { val (tag, date, state) = line.drop(2).split('\t'); files = mutableListOf(); out.values.last() += Release(tag, date, state == "pre", files) }
            else -> line.split('\t').let { (name, size) -> files += ReleaseFile(name, size.toLong(), "https://example.org/$name") }
        }
        out
    }
    private fun from(who: String) = listings.getValue(who)
    private val v4 = FirmwareName.parse("heltec_v4_repeater-v1.0.0.bin").board!!
    private val rak4631 = TestBoards.rak4631
    private val rak3401 = TestBoards.rak3401

    @Test fun `MeshCore's newest release of each role is offered, in the file that suits the board`() {
        val all = FirmwareFeed.meshCore(from("meshcore-dev/MeshCore"))
        assertEquals(setOf("1.19.0"), all.map { it.version }.toSet())
        assertEquals(setOf(FirmwareRole.REPEATER, FirmwareRole.ROOM_SERVER, FirmwareRole.COMPANION_BLUETOOTH, FirmwareRole.COMPANION_USB), all.filter { it.fits(v4) }.map { it.role }.toSet())
        assertEquals("heltec_v4_repeater-v1.19.0-a292187-merged.bin", all.single { it.fits(v4) && it.role == FirmwareRole.REPEATER }.file.name)
        assertEquals("RAK_3401_repeater-v1.19.0-a292187.zip", all.single { it.fits(rak3401) && it.role == FirmwareRole.REPEATER }.file.name)
        assertEquals("RAK_4631_companion_radio_ble-v1.19.0-a292187.zip", all.single { it.fits(rak4631) && it.role == FirmwareRole.COMPANION_BLUETOOTH }.file.name)
        assertEquals("PicoW_repeater-v1.19.0-a292187.uf2", all.single { it.word == "PicoW" && it.role == FirmwareRole.REPEATER }.file.name)
        assertTrue(all.none { it.word == "wio-e5" }, "an STM32 board, which this app does not flash")
        assertEquals(all.size, all.map { it.word to it.role }.toSet().size)
        assertEquals(all.size, all.map { it.key }.toSet().size)
    }

    @Test fun `a file for a board the app does not know is still offered, under the publisher's name for it`() {
        val kit = FirmwareFeed.meshCore(from("meshcore-dev/MeshCore")).single { it.word == "heltec_v4_expansionkit" && it.role == FirmwareRole.REPEATER }
        assertNull(kit.board); assertEquals("heltec v4 expansionkit", kit.title)
        assertTrue(!kit.fits(v4))
    }

    @Test fun `a build for a special purpose is not taken for the usual one`() {
        val r = Release("repeater-v1.20.0", "2027-01-01", false, listOf(ReleaseFile("RAK_4631_repeater_bridge_rs232-v1.20.0-abc1234.zip", 1, ""), ReleaseFile("RAK_4631_repeater-v1.20.0-abc1234.zip", 1, "")))
        val all = FirmwareFeed.meshCore(listOf(r))
        assertEquals(2, all.size)
        assertEquals("RAK_4631_repeater-v1.20.0-abc1234.zip", all.single { it.fits(rak4631) }.file.name)
    }

    @Test fun `Meshtastic's stable release is found behind a row of newer test ones`() {
        val release = assertNotNull(FirmwareFeed.meshtasticRelease(from("meshtastic/firmware")))
        assertEquals("v2.7.26.54e0d8d", release.tag)
        assertEquals("firmware-2.7.26.54e0d8d.json", FirmwareFeed.manifestOf(release)!!.name)
        val all = FirmwareFeed.meshtastic(release, listOf("heltec-v4" to "esp32s3", "rak4631" to "nrf52840", "pico2w" to "rp2350", "rak3172" to "stm32", "brand-new-board" to "esp32c6"))
        assertEquals(setOf("heltec-v4", "rak4631", "pico2w", "brand-new-board"), all.map { it.target }.toSet())
        val heltec = all.single { it.target == "heltec-v4" }
        assertEquals("firmware-esp32s3-2.7.26.54e0d8d.zip", heltec.file.name); assertEquals("2.7.26", heltec.version)
        assertTrue(heltec.fits(v4)); assertTrue(all.single { it.target == "rak4631" }.fits(rak4631))
        assertEquals("brand-new-board", all.single { it.board == null && it.target == "brand-new-board" }.title)
    }

    @Test fun `observer test versions are passed over`() {
        val all = FirmwareFeed.observer(from("observer"))
        assertEquals(setOf("1.19.0.3"), all.map { it.version }.toSet())
        assertEquals(setOf(FirmwareRole.REPEATER, FirmwareRole.ROOM_SERVER), all.filter { it.fits(FirmwareName.parse("Heltec_v3_repeater.bin").board!!) }.map { it.role }.toSet())
        assertTrue(all.isNotEmpty() && all.all { it.file.name.endsWith("-merged.bin") && FirmwareName.parse(it.file.name).isObserver })
        val newer = Release("v1.19.0.10", "", false, listOf(ReleaseFile("Heltec_v3_repeater_observer_mqtt-v1.19.0.10-aaaaaaa-merged.bin", 0, "")))
        assertEquals("1.19.0.10", FirmwareFeed.observer(from("observer") + newer).single { it.word.equals("Heltec_v3", true) && it.role == FirmwareRole.REPEATER }.version)
    }

    @Test fun `bootloader updates go to the boards that take them`() {
        val all = FirmwareFeed.otafix(from("oltaco"))
        assertEquals(17, all.size); assertEquals(setOf("OTAFIX2.3"), all.map { it.version }.toSet())
        assertEquals("update-wiscore_rak3401_bootloader-0.9.2-OTAFIX2.3-BP1.4_nosd.uf2", all.single { it.fits(rak3401) }.file.name)
        assertEquals("update-wiscore_rak4631_board_bootloader-0.9.2-OTAFIX2.3-BP1.4_nosd.uf2", all.single { it.fits(rak4631) }.file.name)
        assertTrue(all.none { it.title.isBlank() || '_' in it.title }, all.joinToString { it.title })
    }

    @Test fun `ZephCore's names are read, special builds apart`() {
        val all = FirmwareFeed.zephCore(from("zephcore"))
        assertEquals(setOf("1.19.1"), all.map { it.version }.toSet())
        assertTrue(all.any { it.word == "heltec_wifi_lora32_v3" && it.role == FirmwareRole.REPEATER && it.file.name.endsWith("-merged.bin") })
        val v4 = all.filter { it.role == FirmwareRole.REPEATER && it.fits(Boards.byId("heltec-v4")!!) }
        assertEquals(listOf("Heltec V4, before V4.3", "Heltec V4.3"), v4.map { it.title }, "both are for the board, and told apart"); assertTrue(v4.all { it.remark != null } && "v43" in v4.last().file.name && "v43" !in v4.first().file.name)
        assertEquals("heltec-v4-r8", all.first { it.word == "heltec_wifi_lora32_v4_r8" }.board?.id)
        for ((word, id) in zephCoreBuilds) { assertNotNull(Boards.byId(id), id); assertEquals(id, FirmwareName.parse("$word-repeater-e6da09f.zip").board?.id, word) }
        assertTrue(all.any { it.word == "heltec_t114 noscreen" } && all.any { it.word == "heltec_t114" && it.board != null && it.file.name.endsWith(".zip") && "noscreen" !in it.file.name })
        assertEquals(all.size, all.map { it.word to it.role }.toSet().size)
    }

    @Test fun `nothing is offered from an empty or all-test list`() {
        assertEquals(emptyList(), FirmwareFeed.meshCore(emptyList())); assertEquals(emptyList(), FirmwareFeed.otafix(from("meshtastic/firmware").filter { it.prerelease }))
        assertNull(FirmwareFeed.meshtasticRelease(from("meshtastic/firmware").filter { it.prerelease }))
    }

    @Test fun `a zip is read in parts, without fetching all of it`() {
        val bytes = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { z ->
                val r = java.util.Random(3)
                for (i in 0 until 40) { z.putNextEntry(java.util.zip.ZipEntry("file$i.bin")); z.write(ByteArray(100_000).also(r::nextBytes)); z.closeEntry() }
            }
        }.toByteArray()
        var fetched = 0L
        val zip = ZipArchive(PartAccess(bytes.size.toLong()) { from, n -> fetched += n; bytes.copyOfRange(from.toInt(), from.toInt() + n) })
        assertEquals(40, zip.entries.size)
        val whole = ZipArchive(BytesAccess(bytes))
        for (i in listOf(0, 17, 39)) assertTrue(whole.read(whole.entry("file$i.bin")!!).contentEquals(zip.read(zip.entry("file$i.bin")!!)))
        assertTrue(fetched < bytes.size / 3, "$fetched of ${bytes.size}")
        assertFailsWith<FlashException> { PartAccess(100) { _, _ -> ByteArray(3) }.read(0, 50) }
    }

    @Test fun `every source of firmware is under the kind it is, with whoever makes it`() {
        assertEquals(listOf(Publisher.MESHCORE, Publisher.OBSERVER, Publisher.CONDUIT, Publisher.ZEPHCORE), Publisher.entries.filter { it.family == FirmwareFamily.MESHCORE })
        assertEquals(listOf(Publisher.MESHTASTIC), Publisher.entries.filter { it.family == FirmwareFamily.MESHTASTIC })
        assertEquals(listOf(Publisher.OTAFIX), Publisher.entries.filter { it.family == FirmwareFamily.BOOTLOADER })
        assertTrue(Publisher.entries.all { it.home.startsWith("https://") && (it.repo == null || it.home == "https://github.com/${it.repo}") })
        assertEquals(FirmwareFamily.entries.toSet(), FirmwareSources.all.map { it.family }.toSet())
    }
}
