package org.mobilemeshflasher.core.nrf

import org.mobilemeshflasher.core.FlashException

/**
 * The "erase everything" step for nRF52840 boards. A bootloader's serial update only erases the room the
 * new firmware needs and can never reach the pages where firmware keeps its settings, identity and
 * contacts. So the erasing is done by a tiny program, sent to the board as if it were firmware: it erases
 * every page between itself and the bootloader, then restarts the board into its bootloader.
 *
 * The program is tools/eraser/erase.S, built and run in a CPU emulator by tools/make_eraser.py. It is one
 * 4096-byte page linked to run at 0x27000; the image sent is that page twice, which puts a copy at 0x27000
 * whether the bootloader places applications at 0x26000 or 0x27000. It does not reach an external flash
 * chip, where a few boards keep a companion's contacts.
 */
object NrfEraser {
    const val PAGE = 4096
    const val LINKED_AT = 0x27000L

    /** The two application addresses the image works at: after SoftDevice S140 v6 and v7. */
    val worksAt: List<Long> = listOf(0x26000L, 0x27000L)

    /** How long the board is off USB while the program runs: about 85 ms a page, with margin. */
    const val RUN_TIME_MS = 30_000L

    private val page: ByteArray by lazy {
        val stream = NrfEraser::class.java.getResourceAsStream("/nrf52_erase_page.bin")
            ?: throw FlashException("The erase program is missing from this build of the app.")
        stream.use { it.readBytes() }.also {
            if (it.size != PAGE) throw FlashException("The erase program in this build of the app is damaged.")
        }
    }

    fun image(): DfuImage {
        val both = page + page
        return DfuImage(both, InitPacket.build(both), "erase program")
    }
}
