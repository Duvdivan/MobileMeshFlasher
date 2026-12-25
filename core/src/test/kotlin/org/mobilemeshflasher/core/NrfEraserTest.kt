package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.nrf.DfuImage
import org.mobilemeshflasher.core.nrf.InitPacket
import org.mobilemeshflasher.core.nrf.NrfEraser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The erase program's behaviour is proved by tools/make_eraser.py, which runs it in a CPU emulator.
 * These tests guard what the app does with it.
 */
class NrfEraserTest {
    private val image = NrfEraser.image()

    @Test fun `the image is the program twice, so one copy sits at 0x27000 on either kind of board`() {
        val fw = image.firmware
        assertEquals(2 * NrfEraser.PAGE, fw.size)
        assertTrue(fw.copyOfRange(0, NrfEraser.PAGE).contentEquals(fw.copyOfRange(NrfEraser.PAGE, 2 * NrfEraser.PAGE)))
        for (start in NrfEraser.worksAt) {
            // where the copy that runs sits inside the image, for a board whose applications begin at [start]
            val offset = (NrfEraser.LINKED_AT - start).toInt()
            assertTrue(offset == 0 || offset == NrfEraser.PAGE)
        }
    }

    @Test fun `every vector points into the copy at 0x27000, as Thumb code`() {
        val fw = image.firmware
        val stack = fw.u32(0)
        assertTrue(stack in 0x20000000L..0x20040000L && stack % 8 == 0L, "stack 0x%X".format(stack))
        var used = 0
        for (i in 1 until 64) {
            val v = fw.u32(4 * i)
            if (v == 0L) continue
            assertEquals(1L, v and 1, "vector $i is not Thumb")
            assertTrue((v and 1L.inv()) in (NrfEraser.LINKED_AT + 0x100) until (NrfEraser.LINKED_AT + NrfEraser.PAGE), "vector $i -> 0x%X".format(v))
            used++
        }
        assertTrue(used >= 10)
        assertEquals(0xFFL, fw[NrfEraser.PAGE - 1].toLong() and 0xFF)       // the rest of the page is blank
    }

    @Test fun `it is sent as ordinary application firmware with a matching checksum`() {
        assertEquals(DfuImage.Target.APPLICATION, image.target)
        InitPacket.check(image.initPacket, image.firmware)
    }
}
