package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.conduit.LogUpload
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogUploadTest {
    @Test fun `a code is taken however it was typed or pasted, and nothing else is`() {
        for (typed in listOf("K7QX-2PMD", "k7qx2pmd", " K7QX 2PMD\n", "K7QX–2PMD")) assertEquals("K7QX-2PMD", LogUpload.code(typed))
        for (other in listOf("", "K7Q2ZP", "K7QX-2PM", "K7QX-2PMDD", "K7QX-2PM0", "K7QX-2PMI", "a password!")) assertNull(LogUpload.code(other), other)      // the site has no 0, 1, I or O in them; six signs are a pairing code
    }

    @Test fun `the address says which app and board, and leaves out what it does not know`() {
        val key = "ab".repeat(32)
        assertEquals("https://map.meshomatic.net/api/conduit-setup/app-logs?client_app=Mobile%20Mesh%20Flasher&platform=android&client_version=2.4.1&board=heltec_v4&pubkey32=${key.uppercase()}", LogUpload.url("2.4.1", "heltec_v4", key))
        assertEquals("https://map.meshomatic.net/api/conduit-setup/app-logs?client_app=Mobile%20Mesh%20Flasher&platform=android&client_version=2.4.1", LogUpload.url("2.4.1", "a b&c=d", "abcd"))
    }

    @Test fun `a log that is too long keeps its start and its newest lines`() {
        val short = "Mobile Mesh Flasher 2.4.1 on a phone\n\n12:00:00  ✓ done"; assertContentEquals(short.encodeToByteArray(), LogUpload.body(short))
        val long = "Mobile Mesh Flasher 2.4.1 on a phone\n\n" + (1..9000).joinToString("\n") { "12:00:00  ✓ line $it of a log that goes on" }
        val sent = LogUpload.body(long); val text = sent.decodeToString()
        assertTrue(sent.size in LogUpload.MOST - 100..LogUpload.MOST, "${sent.size}"); assertTrue(text.startsWith("Mobile Mesh Flasher 2.4.1 on a phone\n\n(The oldest") && text.endsWith("line 9000 of a log that goes on") && "\uFFFD" !in text)
        val one = LogUpload.body("start\n\n" + "x".repeat(LogUpload.MOST * 2)); assertTrue(one.size <= LogUpload.MOST)
    }

    @Test fun `the site's answers are put in words`() {
        fun no(status: Int, kind: String) = LogUpload.answer(status, """{"detail":{"kind":"$kind","message":"This is theirs."}}""").also { assertFalse(it.sent) }
        val yes = LogUpload.answer(200, """{"ok":true,"id":42,"created_at":"2026-12-29T12:00:00Z","text_bytes":10,"redactions":{"ipv4":1}}"""); assertTrue(yes.sent); assertEquals("MeshOMatic has the log. Its number there is 42.", yes.says)
        assertTrue(LogUpload.answer(200, """{"ok":true}""").sent)
        // as it answered on 2026-12-29
        val bad = LogUpload.answer(401, """{"detail":{"kind":"bad_code","message":"This upload code does not work. Make a new one on the site."}}"""); assertTrue(bad.needsCode && "Make a new one" in bad.says)
        assertTrue("tomorrow" in no(429, "user_rate_limited").says); assertTrue("ten minutes" in no(429, "code_rate_limited").says); assertTrue("an hour" in no(429, "ip_rate_limited").says)
        assertTrue("at the moment" in no(503, "unavailable").says); assertTrue("could not keep" in no(500, "not_stored").says); assertTrue("400, bad_metadata" in no(400, "bad_metadata").says)
        assertFalse(LogUpload.answer(200, "<html>sign in to this Wi-Fi</html>").sent); assertFalse(LogUpload.answer(502, "").sent); assertFalse(LogUpload.answer(302, "").needsCode)
    }
}
