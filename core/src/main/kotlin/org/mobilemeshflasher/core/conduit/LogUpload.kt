package org.mobilemeshflasher.core.conduit

import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.nrf.MiniJson
import java.net.URLEncoder

/** How sending a log went. [says] is for the person; [needsCode]: the code is of no more use. */
class LogAnswer(val sent: Boolean, val says: String, val needsCode: Boolean = false)

/**
 * Hands a log to MeshOMatic. The site takes logs from apps like this one under an upload code, which a person makes in their account
 * there and brings to the app: it lasts a quarter of an hour and does nothing else, so the app never has anything to do with the account.
 */
object LogUpload {
    /** Where the code is made. The site has a person sign in first. */
    const val PAGE = "${ConduitFeed.SITE}/me#applogs"
    const val CODE_HEADER = "X-Upload-Code"
    /** The most the site takes, in bytes. */
    const val MOST = 256 * 1024
    private const val SIGNS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val boardId = Regex("[A-Za-z0-9._-]{1,40}")
    private val key = Regex("[0-9A-Fa-f]{64}")

    /** The upload code in what was typed or pasted, as the site writes it; null if that is not one. */
    fun code(typed: String): String? =
        typed.uppercase().filterNot { it.isWhitespace() || it in "-‐‑–—" }.takeIf { it.length == 8 && it.all(SIGNS::contains) }?.let { it.take(4) + "-" + it.drop(4) }

    /** Where to send it. [board] is the site's own name for the kind of board, [publicKey] the Conduit's; either can be left out. */
    fun url(version: String, board: String? = null, publicKey: String? = null): String = buildString {
        append(ConduitFeed.SITE).append("/api/conduit-setup/app-logs?client_app=Mobile%20Mesh%20Flasher&platform=android")
        append("&client_version=").append(URLEncoder.encode(version.take(24), "UTF-8"))
        board?.takeIf(boardId::matches)?.let { append("&board=").append(it) }
        publicKey?.takeIf(key::matches)?.let { append("&pubkey32=").append(it.uppercase()) }
    }

    /** [text] as it is sent. Of one that is too long, the start stays, which says what app and phone it is from, and then as much of the end as fits. */
    fun body(text: String): ByteArray {
        val whole = text.encodeToByteArray()
        if (whole.size <= MOST) return whole
        val start = (text.substringBefore("\n\n").take(500) + "\n\n(The oldest lines did not fit.)\n").encodeToByteArray()
        val room = MOST - start.size
        val lines = text.lines()
        var from = lines.size
        var size = 0
        while (from > 0) { size += lines[from - 1].encodeToByteArray().size + 1; if (size > room) break; from-- }
        return start + lines.drop(from).joinToString("\n").encodeToByteArray()
    }

    /** What the site's answer means. */
    fun answer(status: Int, body: String): LogAnswer {
        val m = try { MiniJson.parse(body) as? Map<*, *> } catch (_: FlashException) { null }
        if (status == 200 && m?.get("ok") == true) {
            val id = when (val i = m["id"]) { is Number -> i.toLong().toString(); is String -> i.take(40); else -> null }
            return LogAnswer(true, "MeshOMatic has the log" + (id?.let { ". Its number there is $it" } ?: "") + ".")
        }
        val why = (m?.get("detail") as? Map<*, *>)?.get("kind")
        return when {
            why == "bad_code" || why == "no_code" || status == 401 -> LogAnswer(false, "MeshOMatic did not take the code. One works for 15 minutes and for five logs. Make a new one on the site.", needsCode = true)
            why == "user_rate_limited" -> LogAnswer(false, "MeshOMatic takes 20 logs a day from one account, and has had those. Try again tomorrow, or use Share.")
            why == "code_rate_limited" -> LogAnswer(false, "MeshOMatic has had too many tries from your internet connection. Wait ten minutes, then try again.")
            why == "ip_rate_limited" || status == 429 -> LogAnswer(false, "MeshOMatic has had too many logs from your internet connection. Wait an hour, then try again.")
            why == "unavailable" || status == 503 -> LogAnswer(false, "MeshOMatic takes no logs at the moment. Try again later, or use Share.")
            status >= 500 -> LogAnswer(false, "MeshOMatic could not keep the log. Try again later, or use Share.")
            else -> LogAnswer(false, "MeshOMatic did not take the log (error $status${(why as? String)?.let { ", " + it.take(40) }.orEmpty()}). Use Share instead.")
        }
    }
}
