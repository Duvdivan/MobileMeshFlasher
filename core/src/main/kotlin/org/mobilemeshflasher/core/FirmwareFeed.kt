package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.conduit.ConduitBoard

/** A file attached to a release. [sha256] is what the publisher's server says its checksum is, or null if it does not say. */
class ReleaseFile(val name: String, val size: Long, val url: String, val sha256: String? = null)

/** One release as published: [tag] names it, and [published] is its date, as 2026-12-03. */
class Release(val tag: String, val published: String, val prerelease: Boolean, val files: List<ReleaseFile>)

/** The kinds of firmware there are, as the lists are divided. */
enum class FirmwareFamily(val label: String) { MESHCORE("MeshCore"), MESHTASTIC("Meshtastic"), BOOTLOADER("Bootloaders") }

/** Where firmware can be fetched from without leaving the app. Only what a publisher calls a stable release is offered. */
enum class Publisher(
    val family: FirmwareFamily,
    /** Its name among others of its [family]. */
    val label: String,
    /** Its name by itself. */
    val title: String,
    val about: String,
    /** Who makes it, and where to see more. */
    val by: String, val home: String,
    /** Where its releases are, on GitHub; null if they are kept elsewhere. */
    val repo: String?,
) {
    MESHCORE(FirmwareFamily.MESHCORE, "Official", "MeshCore", "The MeshCore project's own releases.", "the MeshCore project", "https://github.com/meshcore-dev/MeshCore", "meshcore-dev/MeshCore"),
    OBSERVER(FirmwareFamily.MESHCORE, "Observer", "MeshCore observer", "Community repeaters and room servers that also report what they hear to MQTT brokers, over the board's Wi-Fi. After flashing, set the Wi-Fi and brokers in Node settings.",
        "agessaman", "https://github.com/agessaman/MeshCore", null),
    CONDUIT(FirmwareFamily.MESHCORE, "Conduit", "MeshOMatic Conduit", "A MeshCore repeater for the MeshOMatic site: it reports what it hears for its coverage maps, and lets you manage your repeaters from there. It needs Wi-Fi and a free MeshOMatic account, and updates itself.",
        "MeshOMatic", "https://meshomatic.net", null),
    ZEPHCORE(FirmwareFamily.MESHCORE, "ZephCore", "ZephCore", "A community port of MeshCore to Zephyr. Settings do not carry over to or from MeshCore's own firmware.", "liquidraver", "https://github.com/liquidraver/ZephCore", "liquidraver/ZephCore"),
    MESHTASTIC(FirmwareFamily.MESHTASTIC, "Official", "Meshtastic", "The Meshtastic project's own releases. One firmware does every role; the role is set in the Meshtastic app.", "the Meshtastic project", "https://github.com/meshtastic/firmware", "meshtastic/firmware"),
    OTAFIX(FirmwareFamily.BOOTLOADER, "OTAFIX", "OTAFIX bootloader", "Bootloader updates for nRF52 boards. Flash the firmware you want afterwards.", "oltaco", "https://github.com/oltaco/Adafruit_nRF52_Bootloader_OTAFIX", "oltaco/Adafruit_nRF52_Bootloader_OTAFIX"),
}

/** A file, or for Meshtastic a few files out of a release zip, that a publisher has for one board. */
class Offer(
    val publisher: Publisher,
    /** What it makes of the board; null where there is no choice. */
    val role: FirmwareRole?,
    /** The publisher's own word for the board. */
    val word: String,
    val board: Board?,
    val version: String,
    val published: String,
    val file: ReleaseFile,
    /** The board to take out of [file], when that is a release zip for many. */
    val target: String? = null,
    private val name: String? = null,
    /** What its publisher says about how well tried it is, where it does. */
    val remark: String? = null,
) {
    /** The board in words: its name in this app if it has one, else the publisher's. */
    val title: String get() = name ?: board?.label ?: word.replace('_', ' ')
    /** Tells this offer from every other. */
    val key: String get() = listOfNotNull(publisher.name.lowercase(), version, target ?: file.name).joinToString("-").replace(Regex("[^A-Za-z0-9._-]"), "_")

    /** Whether this is for [other], as far as the lists can say. Several names stand for one board where makers and projects differ. */
    fun fits(other: Board): Boolean = when {
        publisher == Publisher.OTAFIX -> board != null && board.bootloaders.any { b -> other.bootloaders.any { it.boardId == b.boardId } }
        else -> board != null && board.id == other.id
    }
}

/** What MeshOMatic offers a Conduit for. The files are pieces, listed when one is fetched; see [org.mobilemeshflasher.core.conduit.ConduitFeed]. */
fun ConduitBoard.offer() = Offer(Publisher.CONDUIT, null, id, board, version, version.take(10), ReleaseFile("${id}_conduit-$version-merged.bin", 0, ""), name = name, remark = if (tested) "tested by MeshOMatic" else "experimental")

/** Works out, from what each publisher has released, which file is for which board. */
object FirmwareFeed {
    private val VERSION = Regex("""\d+\.\d+(?:\.\d+)*""")

    /** The newest release that [wanted] picks out and its publisher calls finished. */
    private fun newest(releases: List<Release>, wanted: (Release) -> Boolean = { true }): Release? =
        releases.filter { !it.prerelease && it.files.isNotEmpty() && wanted(it) }.maxByOrNull { it.published }

    /**
     * One offer for each board and role among [files]. A board often has several files, of which this app has a
     * favourite: for an ESP32 board the merged image, which works whatever is on the board; for an nRF52 one the update
     * package, which its bootloader checks; for a Pico the .uf2. A .bin with no merged one beside it is for a chip this
     * app does not flash.
     */
    private fun offers(publisher: Publisher, files: List<ReleaseFile>, version: String?, published: String): List<Offer> =
        files.mapNotNull { f -> rank(f.name)?.let { r -> FirmwareName.parse(f.name).takeIf { it.role != null && it.build != null }?.let { Triple(f, it, r) } } }
            .groupBy { (f, name, _) -> Triple(name.build!!.lowercase(), name.role, variantOf(f.name)) }
            .map { (key, some) -> some.minBy { it.third } to key.third }
            .map { (best, variant) -> best.let { (f, name, _) -> Offer(publisher, name.role, name.build!! + variant, name.board.takeIf { variant.isEmpty() }, version ?: name.version ?: "", published, f) } }
            .sortedBy { it.title.lowercase() }

    private val AFTER_ROLE = Regex("""(?:companion[-_]radio(?:[-_](?:ble|usb|wifi))?|companion|repeater|repeatr|room[-_]server|kiss[-_]modem|sensor)(.*?)-v\d""", RegexOption.IGNORE_CASE)

    /** What a file's name adds after the role, such as "_bridge_rs232": a build for a special purpose, not to be taken for the usual one. */
    private fun variantOf(name: String): String = AFTER_ROLE.find(name)?.groupValues?.get(1)?.replace(Regex("[-_]observer([-_]mqtt)?", RegexOption.IGNORE_CASE), "")?.lowercase().orEmpty()

    private fun rank(name: String): Int? = when {
        name.endsWith("-merged.bin", true) -> 0
        name.endsWith(".zip", true) -> 1
        name.endsWith(".uf2", true) -> 2
        else -> null
    }

    /** MeshCore publishes companions, repeaters and room servers as releases of their own. */
    fun meshCore(releases: List<Release>): List<Offer> = listOf("companion-", "repeater-", "room-server-").flatMap { kind ->
        newest(releases) { it.tag.startsWith(kind) }?.let { offers(Publisher.MESHCORE, it.files, VERSION.find(it.tag)?.value, it.published) }.orEmpty()
    }

    /** ZephCore's names give the chip and end in the source's version: "heltec_t114-repeater-noscreen-e6da09f.zip". */
    private val ZEPHCORE = Regex("""(.+?)(?:-esp32\w*-\w+)?-(companion|repeater)(?:-(\w+?))?-[0-9a-f]{7}(?:-merged\.bin|\.zip|\.uf2)""")

    fun zephCore(releases: List<Release>): List<Offer> {
        val release = newest(releases) ?: return emptyList()
        return release.files.mapNotNull { f -> ZEPHCORE.matchEntire(f.name)?.let { m -> Triple(f, m.destructured, rank(f.name)!!) } }
            .groupBy { (_, m, _) -> m.toList() }.map { (_, some) -> some.minBy { it.third } }
            .map { (f, m, _) ->
                val (word, role, variant) = m
                Offer(Publisher.ZEPHCORE, if (role == "repeater") FirmwareRole.REPEATER else FirmwareRole.COMPANION, if (variant.isEmpty()) word else "$word $variant",
                    FirmwareName.parse("${word}_repeater.zip").board.takeIf { variant.isEmpty() }, VERSION.find(release.tag)?.value ?: release.tag, release.published, f,
                    name = zephCoreVariants[word]?.first, remark = zephCoreVariants[word]?.second)
            }.sortedBy { it.title.lowercase() }
    }

    /** The observer project keeps its own list, in which test versions carry a word after the number: "v1.19.0.18-dev". */
    fun observer(releases: List<Release>): List<Offer> =
        releases.filter { Regex("""v?\d+(\.\d+)*""").matches(it.tag) }.flatMap { r -> offers(Publisher.OBSERVER, r.files, r.tag.removePrefix("v"), r.published) }
            .groupBy { it.word.lowercase() to it.role }.map { (_, some) -> some.maxWith(compareBy(byNumber) { it.version }) }.sortedBy { it.title.lowercase() }

    private val byNumber = Comparator<String> { a, b ->
        val x = a.split('.'); val y = b.split('.')
        (0 until maxOf(x.size, y.size)).firstNotNullOfOrNull { i -> ((x.getOrNull(i)?.toIntOrNull() ?: 0) compareTo (y.getOrNull(i)?.toIntOrNull() ?: 0)).takeIf { it != 0 } } ?: 0
    }

    /** The newest finished Meshtastic release, whose list of boards (see [manifestOf]) says which of its zips each is in. */
    fun meshtasticRelease(releases: List<Release>): Release? = newest(releases) { manifestOf(it) != null }

    /** The small file in a Meshtastic release that lists its boards and their chips. */
    fun manifestOf(release: Release): ReleaseFile? = release.files.firstOrNull { Regex("""firmware-[\d.]+[0-9a-f]*\.json""").matches(it.name) }

    /** [boards] pairs each of Meshtastic's board names with its chip, as the manifest has them. */
    fun meshtastic(release: Release, boards: List<Pair<String, String>>): List<Offer> = boards.mapNotNull { (target, chip) ->
        val zip = release.files.firstOrNull { it.name.startsWith("firmware-$chip-") && it.name.endsWith(".zip") } ?: return@mapNotNull null
        if (chip !in CHIPS) return@mapNotNull null
        val known = generatedMeshtasticTargets.firstOrNull { it.target == target }
        Offer(Publisher.MESHTASTIC, null, target, known?.boardId?.let { Boards.byId(it) }, Regex("""\d+\.\d+\.\d+""").find(release.tag)?.value ?: release.tag, release.published, zip, target, known?.name)
    }.sortedBy { it.title.lowercase() }

    /** The chips this app flashes, by Meshtastic's names for them. */
    private val CHIPS = setOf("esp32", "esp32s2", "esp32s3", "esp32c3", "esp32c6", "nrf52840", "rp2040", "rp2350")

    /** What the OTAFIX project calls each board in its file names, and the Board-ID inside that file. Read from the files of 0.9.2-OTAFIX2.3. */
    private val otafixBoards = mapOf(
        "heltec_t096" to "Heltec-T096-v1", "heltec_t114" to "HT-n5262", "heltec_t1" to "Heltec-T1", "lilygo_techo" to "nRF52840-TEcho-v1",
        "minewsemi_mx25le01" to "MinewSemi-MX25LE01", "promicro_nrf52840" to "nRF52840-promicro", "sensecap_solar_p1" to "nRF52840-SeeedSenseCAPSolarP1-v1",
        "t1000_e" to "nRF52840-T1000-E-v1", "thinknode_m1" to "nRF52840-ThinkNodeM1-v1", "thinknode_m3" to "nRF52840-ThinkNode-M3-v1", "thinknode_m6" to "nRF52840-ThinkNodeM6-v1",
        "wio_tracker_l1" to "TRACKER L1", "wiscore_rak3401" to "WisBlock-RAK3401-Board", "wiscore_rak4631_board" to "WisBlock-RAK4631-Board", "wismesh_tag" to "WisMesh-Tag",
        "xiao_nrf52840_ble" to "nRF52840-SeeedXiao-v1", "xiao_nrf52840_ble_sense" to "nRF52840-SeeedXiaoSense-v1",
    )
    private val otafixNames = mapOf("wiscore_rak3401" to "RAK3401 (1 W)", "wiscore_rak4631_board" to "RAK4631", "heltec_t114" to "Heltec T114", "promicro_nrf52840" to "ProMicro nRF52840 and boards built on it",
        "minewsemi_mx25le01" to "MinewSemi MX25LE01", "xiao_nrf52840_ble" to "XIAO nRF52840", "xiao_nrf52840_ble_sense" to "XIAO nRF52840 Sense", "wio_tracker_l1" to "Wio Tracker L1", "t1000_e" to "T1000-E", "lilygo_techo" to "LilyGo T-Echo",
        "sensecap_solar_p1" to "SenseCAP Solar Node P1", "heltec_t096" to "Heltec T096", "heltec_t1" to "Heltec T1", "thinknode_m1" to "ThinkNode M1", "thinknode_m3" to "ThinkNode M3", "thinknode_m6" to "ThinkNode M6", "wismesh_tag" to "WisMesh Tag")

    /** Of a bootloader's files, the one that updates a board over USB: the others are for debug probes, or replace more than is needed. */
    fun otafix(releases: List<Release>): List<Offer> {
        val release = newest(releases) ?: return emptyList()
        return release.files.mapNotNull { f ->
            val word = Regex("""update-(.+)_bootloader-.*_nosd\.uf2""").matchEntire(f.name)?.groupValues?.get(1) ?: return@mapNotNull null
            Offer(Publisher.OTAFIX, null, word, Boards.forBootloaderId(otafixBoards[word]), Regex("""OTAFIX[\d.]+""").find(release.tag)?.value ?: release.tag, release.published, f, name = otafixNames[word])
        }.sortedBy { it.title.lowercase() }
    }
}

/** A file on a web server that hands out parts of itself: enough to read a zip without downloading all of it. */
class PartAccess(override val size: Long, private val fetch: (from: Long, length: Int) -> ByteArray) : RandomAccess {
    private var heldAt = 0L
    private var held = ByteArray(0)

    /** Small reads are made from a larger piece, since each trip to the server takes far longer than the bytes do. */
    @Synchronized
    override fun read(position: Long, length: Int): ByteArray {
        if (position < 0 || position + length > size) throw FlashException("The zip is cut short.")
        if (position < heldAt || position + length > heldAt + held.size) {
            val take = maxOf(length.toLong(), minOf(PIECE, size - position)).toInt()
            val got = fetch(position, take)
            if (got.size != take) throw FlashException("The server sent ${got.size} bytes where $take were asked for.")
            heldAt = position
            held = got
        }
        val from = (position - heldAt).toInt()
        return held.copyOfRange(from, from + length)
    }

    private companion object { const val PIECE = 128L * 1024 }
}
