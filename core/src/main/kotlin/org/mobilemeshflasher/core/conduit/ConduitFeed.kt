package org.mobilemeshflasher.core.conduit

import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.nrf.MiniJson
import java.security.MessageDigest

/**
 * A board MeshOMatic makes Conduit firmware for, as its own list has it. A Conduit is a MeshCore repeater that also joins
 * the MeshOMatic site over Wi-Fi, for coverage maps and for managing repeaters from afar.
 */
class ConduitBoard(
    /** MeshOMatic's name for it, which its addresses use. */
    val id: String,
    val name: String,
    /** MeshOMatic has tried the firmware on this board; if not, it calls it experimental. */
    val tested: Boolean,
    val channel: String,
    val version: String,
    /** What the firmware says it was built for. */
    val hardware: String,
    /** The transmit power it may be set to and the one to start from, as settings of the radio chip in dBm. */
    val power: IntRange,
    val startPower: Int,
    /** About how much the board's own amplifier adds, in dB; 0 without one. */
    val amplifier: Int,
) {
    /** The board in this app's list, if it is there. */
    val board: Board? get() = BOARDS[id]?.let(Boards::byId)

    /** Roughly what comes out at the antenna with the radio chip set to [chip]. */
    fun atAntenna(chip: Int): Int = chip + amplifier

    private companion object {
        val BOARDS = mapOf("heltec_v3" to "heltec-v3", "heltec_v4" to "heltec-v4", "heltec_v4r8" to "heltec-v4-r8", "seeed_xiao_esp32s3" to "seeed-studio-xiao-s3-wio",
            "t3_s3_v1_x" to "lilygo-t3-s3-sx126x", "heltec_wireless_tracker" to "heltec-wireless-tracker", "heltec_tracker_v2" to "heltec-wireless-tracker-v2", "thinknode_m7" to "elecrow-thinknode-m7")
    }
}

/** One of the pieces an installation is made of: what is at [url] goes to [offset]. */
class ConduitPart(val name: String, val offset: Int, val size: Int, val sha256: String, val url: String)

/** Radio settings of a region as MeshOMatic lists them, with the share of the time a node may transmit there. */
class ConduitPreset(val label: String, val radio: String, val dutyPercent: Int?)

class ConduitCatalog(
    val boards: List<ConduitBoard>,
    /** What MeshOMatic wants read before anybody flashes, in its own words. */
    val notice: String,
) {
    fun ofHardware(tag: String?): ConduitBoard? = boards.firstOrNull { it.hardware == tag }
}

/** How far a Conduit has got on MeshOMatic's site, where its owner claims it. */
enum class ConduitClaim {
    /** The site has not had its code from it yet, and does not take that code until it has. */
    CODE_NOT_THERE,
    CODE_THERE,
    /**
     * It has an owner. The site does not say who. Its code is of no use then: entering it is answered as if it were wrong. That is so
     * after a claim, and for a board that was claimed before and installed afresh, which the site gives back to its owner by itself.
     */
    CLAIMED,
}

/** Reads what MeshOMatic's site says about Conduits: the same public lists its own setup page uses, and the answer it gives a Conduit that asks whose it is. */
object ConduitFeed {
    const val SITE = "https://map.meshomatic.net"
    /** A person's own Conduits there, with the button for claiming one. The site has them sign in first, then goes on to it. */
    const val MINE = "$SITE/#observers:mine"
    const val CATALOG = "$SITE/api/conduit-setup/catalog"
    const val PRESETS = "$SITE/api/conduit-setup/presets"
    private const val MOST = 8 * 1024 * 1024

    /** Where to ask about the Conduit with [publicKey]. Conduits ask here themselves, and it takes no account. */
    fun claimUrl(publicKey: String) = "$SITE/api/conduit/claim-status?pubkey=${publicKey.uppercase()}"

    fun partsUrl(board: String, channel: String) = "$SITE/api/conduit-setup/firmware/parts?board=$board&channel=$channel&intent=fresh_install"

    private fun parse(json: String): Any? = try { MiniJson.parse(json) } catch (e: FlashException) { throw FlashException("MeshOMatic's list came in a form this app does not understand.") }
    private fun Any?.map() = this as? Map<*, *>
    private fun Any?.list() = (this as? List<*>).orEmpty()
    private fun Map<*, *>.text(key: String) = this[key] as? String
    private fun Map<*, *>.whole(key: String) = (this[key] as? Double)?.toInt()

    /**
     * The boards a Conduit can be installed on from here. Left out are those MeshOMatic hands firmware out for only after a
     * hardware check on its own page, and those whose firmware starts with its transmitter off until its owner has decided:
     * both want steps this app does not have.
     */
    fun catalog(json: String): ConduitCatalog {
        val root = parse(json).map() ?: throw FlashException("MeshOMatic's list came in a form this app does not understand.")
        val checked = root["pre_flash_checks"].map()?.keys.orEmpty()
        val boards = root["boards"].list().mapNotNull { it.map() }.mapNotNull { b ->
            val id = b.text("board") ?: return@mapNotNull null
            if (id in checked || b["has_tx_optin_build"] == true || b.text("firmware_type") != "conduit") return@mapNotNull null
            val image = b["images"].list().mapNotNull { it.map() }.firstOrNull { it["default"] == true && it["fresh_install"] == true && it["features"].map()?.get("tx_optin") != true } ?: return@mapNotNull null
            ConduitBoard(id, b.text("display_name") ?: id, b.text("support_tier") == "tested", image.text("channel") ?: return@mapNotNull null, image.text("version") ?: return@mapNotNull null,
                image.text("hw_tag") ?: return@mapNotNull null, (b.whole("tx_floor_dbm") ?: return@mapNotNull null)..(b.whole("tx_locked_max_dbm") ?: return@mapNotNull null),
                b.whole("tx_start_dbm") ?: return@mapNotNull null, b.whole("pa_gain_db_est") ?: 0)
        }
        val notice = root["flash_notice"].map()?.get("body").list().filterIsInstance<String>().joinToString("\n\n")
        if (boards.isEmpty()) throw FlashException("MeshOMatic's list has no Conduit firmware in a form this app knows.")
        return ConduitCatalog(boards, notice)
    }

    /** The presets that go by a name. The site also lists settings it has only seen in use, some of them in part. */
    fun presets(json: String): List<ConduitPreset> = parse(json).map()?.get("presets").list().mapNotNull { it.map() }.mapNotNull { p ->
        val radio = p.text("stored")?.takeIf { it.count { c -> c == ',' } == 3 && p.text("source") == "named" } ?: return@mapNotNull null
        ConduitPreset(p.text("label") ?: return@mapNotNull null, radio, p.whole("duty_cycle_pct"))
    }

    /** Null if the answer is not one this app understands. */
    fun claim(json: String): ConduitClaim? = parse(json).map()?.let { m -> when {
        m["claimed"] == true -> ConduitClaim.CLAIMED
        m["claimed"] != false -> null
        else -> if (m["pairing_code_received"] == true) ConduitClaim.CODE_THERE else ConduitClaim.CODE_NOT_THERE
    } }

    /** The pieces for a board, checked for making sense together: from the start of the flash, none over another. */
    fun parts(json: String): List<ConduitPart> {
        val root = parse(json).map()
        val parts = root?.get("parts").list().mapNotNull { it.map() }.map { p ->
            val url = p.text("url").orEmpty()
            ConduitPart(p.text("name").orEmpty(), p.whole("offset") ?: -1, p.whole("size") ?: -1, p.text("sha256").orEmpty(), if (url.startsWith("/")) SITE + url else url)
        }.sortedBy { it.offset }
        val fine = parts.isNotEmpty() && parts.first().offset == 0 && root?.get("erase_all") == true && parts.last().let { it.offset + it.size <= MOST } &&
            parts.all { it.size > 0 && it.sha256.length == 64 && it.url.startsWith("$SITE/") } && parts.zipWithNext().all { (a, b) -> a.offset + a.size <= b.offset }
        if (!fine) throw FlashException("MeshOMatic's list of files for this board is not one this app can install.")
        return parts
    }

    /** Makes one full image of the pieces, [bytes] being in the order of [parts]. Every piece has to be the one that was listed. */
    fun join(parts: List<ConduitPart>, bytes: List<ByteArray>): ByteArray {
        val image = ByteArray(parts.maxOf { it.offset + it.size }) { 0xFF.toByte() }                 // what empty flash holds
        for ((part, data) in parts.zip(bytes)) {
            val sum = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            if (data.size != part.size || !sum.equals(part.sha256, ignoreCase = true)) throw FlashException("A file from MeshOMatic (${part.name}) does not match the checksum given for it, so it was thrown away. Try again.")
            data.copyInto(image, part.offset)
        }
        return image
    }
}
