package org.mobilemeshflasher.app.online

import android.content.Context
import android.net.http.HttpResponseCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.mobilemeshflasher.app.BuildConfig
import org.mobilemeshflasher.app.MainActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** The person has not let the app go online. */
class NotAllowedException : IOException("The app has not been allowed to use the internet.")

/** A server gave an answer other than the thing asked for. */
class AnswerException(val code: Int, text: String) : IOException(text)

/**
 * The app's one way onto the internet. Everything that goes online goes through here, and nothing does until the
 * person has said yes on the app's own question: Android has none for this, since an app either declares internet use
 * for good or can never have it. The answer can be taken back on the main screen.
 *
 * Only https addresses are asked, and what is sent is what a browser would send: the address, the language, and which
 * app is asking. The one thing that is handed over, with [post], is a log the person chose to send.
 */
class Web(context: Context) {
    private val store = context.getSharedPreferences("online", Context.MODE_PRIVATE)
    private val _allowed = MutableStateFlow(store.getBoolean("allowed", false))
    val allowed: StateFlow<Boolean> = _allowed

    init {
        if (HttpResponseCache.getInstalled() == null) try { HttpResponseCache.install(File(context.cacheDir, "web"), STORED) } catch (_: IOException) {}      // no room: it works without
    }

    fun allow(yes: Boolean) {
        store.edit().putBoolean("allowed", yes).apply()
        _allowed.value = yes
    }

    private fun connect(address: String, headers: Map<String, String>): HttpURLConnection {
        if (!_allowed.value) throw NotAllowedException()
        val url = URL(address)
        if (url.protocol != "https") throw IOException("“$address” is not a secure address.")
        return (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", AGENT)
            setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())
            headers.forEach(::setRequestProperty)
        }
    }

    private fun HttpURLConnection.expect(wanted: Int) {
        if (responseCode == wanted) return
        val limited = (responseCode == 403 || responseCode == 429) && getHeaderField("X-RateLimit-Remaining") == "0"
        throw AnswerException(responseCode, if (limited) "GitHub answers 60 questions an hour from one internet connection, and those are used up. Try again in a while." else "The server ${url.host} answered with error $responseCode.")
    }

    /** What is at [url]. When it cannot be reached, the copy from last time will do if [staleWillDo], however old. */
    fun get(url: String, staleWillDo: Boolean = false, headers: Map<String, String> = emptyMap()): ByteArray = try {
        read(url, headers)
    } catch (e: IOException) {
        if (!staleWillDo || e is NotAllowedException) throw e
        try { read(url, headers + ("Cache-Control" to "only-if-cached, max-stale=" + 365 * 24 * 3600)) } catch (_: IOException) { throw e }
    }

    private fun read(url: String, headers: Map<String, String>): ByteArray {
        val c = connect(url, headers)
        try {
            c.expect(200)
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    /** The whole of a file, telling [progress] how many bytes have come and out of how many (0 if the server does not say). */
    fun download(url: String, limit: Long, progress: (done: Long, of: Long) -> Unit): ByteArray {
        val c = connect(url, mapOf("Cache-Control" to "no-store"))
        try {
            c.expect(200)
            val size = c.contentLengthLong.coerceAtLeast(0)
            if (size > limit) throw IOException("The file is larger than any firmware for these boards.")
            val out = ByteArrayOutputStream(size.toInt().coerceAtLeast(1 shl 16))
            val buffer = ByteArray(1 shl 16)
            c.inputStream.use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > limit) throw IOException("The file is larger than any firmware for these boards.")
                    progress(out.size().toLong(), size)
                }
            }
            if (size > 0 && out.size().toLong() != size) throw IOException("The download was cut short.")
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }

    /** [length] bytes of the file at [url], starting at [from]. */
    fun part(url: String, from: Long, length: Int, progress: (Int) -> Unit): ByteArray {
        val c = connect(url, mapOf("Range" to "bytes=$from-${from + length - 1}", "Cache-Control" to "no-store", "Accept-Encoding" to "identity"))
        try {
            c.expect(206)
            val out = ByteArray(length)
            var got = 0
            c.inputStream.use { input ->
                while (got < length) {
                    val n = input.read(out, got, length - got)
                    if (n < 0) throw IOException("The download was cut short.")
                    got += n
                    progress(n)
                }
            }
            return out
        } finally {
            c.disconnect()
        }
    }

    /** Hands [body] to [url], and returns the server's answer with its status, whatever it is. It goes to that address and to no other the server may point to. */
    fun post(url: String, body: ByteArray, headers: Map<String, String>): Pair<Int, String> {
        val c = connect(url, headers + ("Content-Type" to "text/plain; charset=utf-8"))
        try {
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(body) }
            val status = c.responseCode
            return status to (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
        } finally {
            c.disconnect()
        }
    }

    private companion object {
        const val STORED = 48L * 1024 * 1024
        val AGENT = BuildConfig.WEB_AGENT.ifEmpty { "MobileMeshFlasher/${BuildConfig.VERSION_NAME} (+${MainActivity.REPO_URL})" }
    }
}
