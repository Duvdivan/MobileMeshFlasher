package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.esp.EspChip
import java.net.URLEncoder

/**
 * Help for working out which board is on the cable when USB alone cannot say.
 *
 * An nRF52 board announces a name, which narrows it to the boards that share that name. Nearly every ESP32
 * board announces only its USB chip, so the guide reads what can be read without writing anything (the chip,
 * the flash size) and lists the boards in the two projects' published data that fit. That narrows the
 * field; it does not finish the job. The last step is the person looking at the board, so the guide asks
 * what they can see (the screen, a GPS, a radio chip's name), sets the answers against what each board's
 * firmware is built to drive, and links each candidate to pictures.
 *
 * The data behind this is what the projects publish, and it has gaps and a few contradictions: ten ESP32
 * boards have no chip stated, flash sizes differ between the two lists for four boards, and USB ids are
 * sometimes copied from one board definition to another. So a board is only ruled out by facts that
 * cannot be otherwise (a different chip; firmware laid out for more flash than the board has), and
 * everything softer only changes the order.
 */
object BoardGuide {
    enum class Strength { MATCHES, POSSIBLE }

    class Candidate(val board: Board, val strength: Strength, val notes: List<String>)

    /** What kind of USB port an id belongs to, in words. */
    fun usbKind(usbId: Long?): String = when (usbId?.shr(16)) {
        null -> "an unknown USB port"
        0x303AL -> "the chip's own USB port"
        0x10C4L -> "a Silicon Labs CP210x USB-serial chip"
        0x1A86L -> "a WCH CH34x / CH910x USB-serial chip"
        0x0403L -> "an FTDI USB-serial chip"
        else -> "a USB id of %04X:%04X".format(usbId shr 16, usbId and 0xFFFF)
    }

    /**
     * The ESP32 boards that could be one with [chip], [flashMb] megabytes of flash (null if it could not
     * be read) and USB id [usbId], best fit first.
     */
    fun espCandidates(chip: EspChip, flashMb: Int?, usbId: Long?): List<Candidate> {
        val scored = Boards.all.filter { it.family == ChipFamily.ESP32 && it.chip == chip && it.source.isNotEmpty() }.mapNotNull { board ->
            // firmware laid out for more flash than the board has cannot be for this board
            if (flashMb != null && board.flashMb > flashMb) return@mapNotNull null
            val notes = mutableListOf<String>()
            var score = 0
            when {
                flashMb == null || board.flashMb == 0 -> notes += "flash size not compared"
                board.flashMb == flashMb -> { score += 4; notes += "$flashMb MB flash, as yours" }
                else -> notes += "its firmware is laid out for ${board.flashMb} MB; yours has $flashMb MB"
            }
            var usbAgainst = false
            if (usbId != null && board.usbIds.isNotEmpty()) {
                when {
                    usbId in board.usbIds -> { score += 3; notes += "same USB id" }
                    board.usbIds.any { it shr 16 == usbId shr 16 } -> { score += 2; notes += "same kind of USB port" }
                    else -> { score -= 3; usbAgainst = true; notes += "its definition lists ${usbKind(board.usbIds.first())}, not yours" }
                }
            }
            val strong = flashMb != null && board.flashMb == flashMb && !usbAgainst
            Triple(score, board, Candidate(board, if (strong) Strength.MATCHES else Strength.POSSIBLE, notes))
        }
        return scored.sortedWith(compareByDescending<Triple<Int, Board, Candidate>> { it.first }.thenBy { it.second.label.lowercase() }).map { it.third }
    }

    /** ESP32 boards whose chip is not published, so they can be neither ruled in nor out. */
    val espBoardsWithoutChip: List<Board> = Boards.all.filter { it.family == ChipFamily.ESP32 && it.chip == null && it.source.isNotEmpty() }

    /** Where Meshtastic hosts its own illustration [file] of a board. */
    fun pictureUrl(file: String): String = "https://flasher.meshtastic.org/img/devices/$file"

    /** A web picture search for [board], for boards with no illustration and for seeing real photographs. */
    fun pictureSearchUrl(board: Board): String =
        "https://duckduckgo.com/?iax=images&ia=images&q=" + URLEncoder.encode(board.label + " LoRa board", "UTF-8")

    /**
     * What the person can see on the board. Every part is optional: a null [screen] or [radio] and a false
     * [gpsBuiltIn] mean "not answered", and an unanswered question counts against no board.
     */
    data class Seen(val screen: Screen? = null, val gpsBuiltIn: Boolean = false, val radio: String? = null) {
        val isEmpty: Boolean get() = screen == null && !gpsBuiltIn && radio == null
    }

    /**
     * Why [board] does not fit what was [seen], in words; empty if it fits. A board whose firmware source
     * says nothing about a feature is never counted against, and a "no" to GPS counts against nothing:
     * the source names a GPS for boards that only have a socket for one.
     */
    fun objections(board: Board, seen: Seen): List<String> {
        val out = mutableListOf<String>()
        val screen = seen.screen
        if (screen != null && board.screens.isNotEmpty() && screen !in board.screens) {
            out += "its firmware drives " + board.screens.joinToString(" or ") { it.words } + ", and you see " + screen.words +
                if (screen == Screen.NONE) " (a few boards are also sold without their screen)" else ""
        }
        if (seen.gpsBuiltIn && board.gps == false) out += "its firmware has no GPS, and yours has one built in"
        val radio = seen.radio
        if (radio != null && board.radios.isNotEmpty() && radio !in board.radios) {
            out += "its firmware is built for the " + board.radios.joinToString(" or ") { radioLabel(it) } + ", not the " + radioLabel(radio)
        }
        return out
    }

    /** A radio chip under the names it is printed and sold as. */
    fun radioLabel(radio: String): String = if (radio == "SX1276") "SX1276 (also RFM95, SX1278)" else radio

    /** What the firmware source says [board] carries, as one line; "" if it says nothing. */
    fun features(board: Board): String = listOfNotNull(
        board.screens.takeIf { it.isNotEmpty() }?.joinToString(" or ") { it.words }?.replaceFirstChar { it.uppercase() },
        board.radios.takeIf { it.isNotEmpty() }?.let { "radio " + it.joinToString(" / ") },
        when (board.gps) { true -> "GPS built in, or one can be added"; false -> "no GPS"; null -> null },
    ).joinToString(" · ")

    /** The screen kinds worth offering for [boards]: none unless the answer could tell some of them apart. */
    fun screenChoices(boards: List<Board>): List<Screen> {
        val stated = boards.filter { it.screens.isNotEmpty() }
        return Screen.entries.filter { kind -> stated.any { kind in it.screens } }.takeIf { kinds -> kinds.any { k -> stated.any { k !in it.screens } } }.orEmpty()
    }

    /** The radio chips worth offering for [boards], likewise. */
    fun radioChoices(boards: List<Board>): List<String> {
        val stated = boards.filter { it.radios.isNotEmpty() }
        return stated.flatMap { it.radios }.distinct().sorted().takeIf { all -> all.any { r -> stated.any { r !in it.radios } } }.orEmpty()
    }

    /** Whether asking about a built-in GPS could rule any of [boards] out while leaving others. */
    fun gpsWorthAsking(boards: List<Board>): Boolean = boards.any { it.gps == false } && boards.any { it.gps != false }

    /** What to look at, once the list is short. */
    val checklist: List<String> = listOf(
        "Look for a name printed on the board itself: often on the back, beside the antenna connector, or on the metal shield over the radio. Compare it with the names in the list, including the revision (V3 and V4 are different boards).",
        "Compare the board with the pictures: the screen (none, a small black-and-white one, colour, e-paper), the number and place of the buttons, and the connectors.",
        "Check what you ordered. The seller's listing or the box usually names the exact model and revision.",
        "If the board came with firmware, the firmware may know: use “Ask firmware” above. It works for Meshtastic, and for MeshCore repeaters, room servers, sensors and USB companions, and changes nothing on the node.",
        "If you are still between two boards, do not settle it with a bootloader update. Firmware for the wrong board of the same chip usually just does not work and can be replaced; a bootloader for the wrong board can need a debug probe to undo.",
    )
}
