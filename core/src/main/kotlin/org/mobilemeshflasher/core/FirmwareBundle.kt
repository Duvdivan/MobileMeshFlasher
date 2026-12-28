package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspImage
import org.mobilemeshflasher.core.esp.EspPlan

/**
 * A firmware release zip holding files for many boards, as Meshtastic publishes them
 * (`firmware-esp32s3-<version>.zip` and its relatives). The user says which board; this picks the
 * files that board needs, so nobody has to find three names among hundreds.
 *
 * What a board needs is read from the zip, never assumed:
 *  - its firmware is `firmware-<board>-<version>.factory.bin` (ESP32) or `.uf2` (nRF52, Pico);
 *  - an ESP32 board's update helper is whichever helper in the zip is built for the firmware's chip;
 *  - its filesystem image is `littlefs-<board>-<version>.bin`.
 * Each extra is then placed by [EspPlan] from the firmware's own partition table, and one that does not
 * fit this board is left out and reported, since the firmware alone still gives a working node.
 */
class FirmwareBundle private constructor(private val zip: ZipArchive, val name: String, val version: String, private val mainFiles: Map<String, ZipArchive.Entry>) {

    /** The boards this zip has firmware for, by the name the files carry, in alphabetical order. */
    val targets: List<String> = mainFiles.keys.sortedBy { it.lowercase() }

    /** Meshtastic's own name for [target], or null if its device list has none. */
    fun nameFor(target: String): String? = meshtasticTargetNames[target]

    /** The board in this app's list that [target] is built for, or null if none is. */
    fun boardFor(target: String): Board? = generatedMeshtasticTargets.firstOrNull { it.target == target }?.boardId?.let { Boards.byId(it) }

    class Selection(val main: Firmware, val extras: List<Firmware>, val notes: List<String>)

    fun select(target: String): Selection {
        val entry = mainFiles[target] ?: throw FlashException("This zip has no firmware for “$target”.")
        val main = Firmware(entry.name.substringAfterLast('/'), zip.read(entry))
        if (main.kind != Firmware.Kind.ESP_IMAGE) return Selection(main, emptyList(), emptyList())

        val image = main.espImage()
        val notes = mutableListOf<String>()
        val extras = mutableListOf<Firmware>()
        fun tryAdd(candidate: Firmware, what: String) {
            try {
                EspPlan.build(image, null, (extras + candidate).map { it.name to it.bytes })
                extras += candidate
            } catch (e: FlashException) {
                notes += "Left out the $what (${candidate.name}): ${e.message}"
            }
        }

        // The update helper: every helper in the zip is opened, and the one built for this firmware's chip is used.
        val helpers = zip.entries.filter { HELPER.matches(it.name.substringAfterLast('/')) && it.size in 1..(4L shl 20) }
            .map { Firmware(it.name.substringAfterLast('/'), zip.read(it)) }
            .filter { f -> EspImage(f.bytes, f.name).let { it.isUpdateHelper && it.chip == image.chip } }
            .sortedBy { if (it.name.startsWith("mt-")) 0 else 1 }           // the newer naming first
        if (helpers.isEmpty()) notes += "This zip has no update helper for ${image.chip?.label}, so the board is installed without one."
        else tryAdd(helpers.first(), "update helper")

        val filesystem = zip.entries.firstOrNull { it.name.substringAfterLast('/') == "littlefs-$target-$version.bin" }
        if (filesystem == null) notes += "This zip has no filesystem image for $target, so the board is installed without one."
        else tryAdd(Firmware(filesystem.name.substringAfterLast('/'), zip.read(filesystem)), "filesystem image")

        return Selection(main, extras, notes)
    }

    companion object {
        private val MAIN = Regex("""firmware-(.+)-(\d+\.\d+\.\d+\.[0-9a-f]+)\.(factory\.bin|uf2)""")
        private val HELPER = Regex("""(bleota.*|mt-.+-ota)\.bin""")

        /** [zip] as a firmware release for many boards, or null if it is some other kind of zip. */
        fun open(zip: ZipArchive, name: String): FirmwareBundle? {
            val mains = linkedMapOf<String, ZipArchive.Entry>()
            var version: String? = null
            for (entry in zip.entries) {
                val m = MAIN.matchEntire(entry.name.substringAfterLast('/')) ?: continue
                mains.putIfAbsent(m.groupValues[1], entry)
                version = version ?: m.groupValues[2]
            }
            if (mains.isEmpty() || version == null) return null
            return FirmwareBundle(zip, name, version, mains)
        }
    }
}
