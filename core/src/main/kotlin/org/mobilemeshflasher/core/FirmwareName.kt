package org.mobilemeshflasher.core

/** What a MeshCore build does, as its file name says. */
enum class FirmwareRole(val label: String, /** Has a text command line on USB, so it can be set up from this app. */ val hasCommandLine: Boolean = false) {
    COMPANION_BLUETOOTH("Bluetooth companion"),
    COMPANION_USB("USB companion"),
    COMPANION_WIFI("Wi-Fi companion"),
    COMPANION("Companion"),
    REPEATER("Repeater", true),
    ROOM_SERVER("Room server", true),
    SENSOR("Sensor", true),
    KISS_MODEM("KISS modem"),
    /** MeshOMatic's firmware: a repeater that also joins its site. It has a setup of its own. */
    CONDUIT("Conduit"),
}

/**
 * What a firmware file's name says it is. Both projects name their files to a pattern:
 *
 *   MeshCore    `heltec_v4_r8_repeater-v1.19.0-a292187-merged.bin`
 *   Meshtastic  `firmware-heltec-v3-2.7.26.54e0d8d.factory.bin`
 *
 * A name is a label, not proof: anyone can rename a file. So this is used to tell the person holding the
 * phone what they picked, and to point out a clash with the board on the cable, never to decide what is
 * written. A board is only named when the file's own word for it is exactly one this app knows.
 */
class FirmwareName private constructor(
    /** "MeshCore" or "Meshtastic", or null if the name follows neither pattern. */
    val project: String?,
    /** The file's own word for the board, as written; null if there is none. */
    val build: String?,
    val board: Board?,
    val role: FirmwareRole?,
    val version: String?,
    /** It also reports what it hears to MQTT brokers over Wi-Fi: "Heltec_v3_repeater_observer_mqtt-v1.19.0.3-70078b0.bin". */
    val isObserver: Boolean = false,
) {
    /** The board in words: its name here if known, else the file's own word for it. */
    val boardWords: String? get() = board?.label ?: build

    companion object {
        private val DOWNLOAD_COPY = Regex("""\s*\(\d+\)(?=\.|$)""")                       // "file (1).bin", as browsers name a second copy
        private val EXTENSION = Regex("""(\.factory\.bin|\.bin|\.uf2|-ota\.zip|\.zip)$""", RegexOption.IGNORE_CASE)
        private val MESHTASTIC = Regex("""firmware-(.+)-(\d+\.\d+\.\d+)(?:\.[0-9a-f]+)?(?:-update)?""", RegexOption.IGNORE_CASE)
        private val OBSERVER = Regex("""^[-_]observer(?=[-_.]|$)""", RegexOption.IGNORE_CASE)
        /** What ZephCore puts between the board and the role for an ESP32: "heltec_wifi_lora32_v4-esp32s3-procpu-repeater-e6da09f-merged.bin". */
        private val ZEPHYR_CHIP = Regex("""-esp32\w*-\w+$""", RegexOption.IGNORE_CASE)
        private val VERSION = Regex("""[-_]v?(\d+\.\d+(?:\.\d+)*)(?=[-_.]|$)""")
        private val ROLE = Regex("""[-_](companion[-_]radio(?:[-_](ble|usb|wifi))?|companion|(?:logging[-_])?repeater|repeatr|room[-_]server|kiss[-_]modem|sensor|conduit)(?=[-_.]|$)""", RegexOption.IGNORE_CASE)

        private fun plain(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

        /** Words for boards with case and punctuation set aside; a word that several boards share names none. */
        private fun dictionary(entries: Iterable<Pair<String, String>>): Map<String, Board> =
            entries.groupBy({ plain(it.first) }, { it.second }).filterValues { it.distinct().size == 1 }
                .mapNotNull { (word, ids) -> Boards.byId(ids.first())?.let { word to it } }.toMap()

        /** ZephCore's files are named in the same way, some of them for other words. */
        private val meshCore = dictionary(zephCoreBuilds.map { it.key to it.value }) + dictionary(generatedMeshCoreBuilds.map { it.key to it.value })
        private val meshtastic = dictionary(generatedMeshtasticTargets.mapNotNull { t -> t.boardId?.let { t.target to it } })
        private val labels = dictionary(generatedBoards.flatMap { b -> (listOf(b.label) + b.aliases).map { it to b.id } })

        /** The board [word] stands for: in the project's own file names first, then the other's, then by label. */
        private fun lookUp(word: String, first: Map<String, Board>, second: Map<String, Board>): Board? {
            val key = plain(word)
            return first[key] ?: second[key] ?: labels[key]
        }

        fun parse(fileName: String): FirmwareName {
            val stem = fileName.substringAfterLast('/').replace(DOWNLOAD_COPY, "").replace(EXTENSION, "").removeSuffix("-merged")
            MESHTASTIC.matchEntire(stem)?.let { m ->
                val build = m.groupValues[1]
                return FirmwareName("Meshtastic", build, lookUp(build, meshtastic, meshCore), null, m.groupValues[2])
            }
            val role = ROLE.find(stem) ?: return FirmwareName(null, null, null, null, VERSION.find(stem)?.groupValues?.get(1))
            val build = stem.substring(0, role.range.first).replace(ZEPHYR_CHIP, "")
            val said = role.groupValues[1].lowercase().replace('-', '_')
            val kind = when {
                said.startsWith("companion") -> when (role.groupValues[2].lowercase()) {
                    "ble" -> FirmwareRole.COMPANION_BLUETOOTH; "usb" -> FirmwareRole.COMPANION_USB; "wifi" -> FirmwareRole.COMPANION_WIFI
                    else -> FirmwareRole.COMPANION
                }
                "repeat" in said -> FirmwareRole.REPEATER
                said == "room_server" -> FirmwareRole.ROOM_SERVER
                said == "sensor" -> FirmwareRole.SENSOR
                said == "conduit" -> FirmwareRole.CONDUIT
                else -> FirmwareRole.KISS_MODEM
            }
            return FirmwareName("MeshCore", build.ifEmpty { null }, lookUp(build, meshCore, meshtastic), kind, VERSION.find(stem, role.range.last)?.groupValues?.get(1),
                OBSERVER.containsMatchIn(stem.substring(role.range.last + 1)))
        }
    }
}
