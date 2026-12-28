package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshcore.CompanionSerial
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The answer is laid out as MyMesh::handleCmdFrame writes it for CMD_DEVICE_QUERY in MeshCore 1.19. */
class CompanionSerialTest {
    private val question = byteArrayOf('<'.code.toByte(), 2, 0, 22, 3)

    private fun answer(board: String, version: String): ByteArray {
        fun field(s: String, n: Int) = s.toByteArray().copyOf(n)
        val m = byteArrayOf(13, 14, 50, 8) + le32(123456) + field("01-Dec-2026", 12) + field(board, 40) + field(version, 20) + byteArrayOf(0, 1)
        return byteArrayOf('>'.code.toByte(), m.size.toByte(), 0) + m
    }

    private fun ask(reply: ByteArray): Pair<FakeLink, org.mobilemeshflasher.core.meshcore.CompanionInfo?> {
        val link = FakeLink { if (it.contentEquals(question)) reply else ByteArray(0) }
        return link to CompanionSerial(link, FakeClock()).ask()
    }

    @Test fun `a USB companion says its board and version, and is sent only the one question`() {
        val (link, info) = ask(answer("Heltec V3", "v1.19.0-a292187"))
        assertEquals("Heltec V3", assertNotNull(info).board); assertEquals("v1.19.0-a292187", info.version)
        assertContentEquals(question, link.written.toByteArray())
    }

    @Test fun `other traffic before the answer is passed over`() {
        val push = byteArrayOf('>'.code.toByte(), 3, 0, 0x88.toByte(), 1, 2)
        val (_, info) = ask("boot > ready\r\n".toByteArray() + push + answer("RAK 4631", "v1.19.0"))
        assertEquals("RAK 4631", info?.board)
    }

    @Test fun `silence, text, and an answer cut short are not a companion`() {
        assertNull(ask(ByteArray(0)).second)
        assertNull(ask("  -> Unknown command\r\n".toByteArray()).second)
        assertNull(ask(answer("Heltec V3", "v1").copyOf(20)).second)
    }
}
