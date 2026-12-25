package org.mobilemeshflasher.core.nrf

import org.mobilemeshflasher.core.FlashException
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** Reads the `.zip` update packages made by `adafruit-nrfutil dfu genpkg` (what MeshCore and PlatformIO publish). */
object DfuPackage {
    fun looksLikeZip(data: ByteArray): Boolean =
        data.size > 4 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte()

    fun read(zip: ByteArray, maxSize: Int, name: String): DfuImage {
        val files = mutableMapOf<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(zip)).use { z ->
                var total = 0L
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val bytes = z.readBytes()
                    total += bytes.size
                    if (total > 16L * 1024 * 1024) throw FlashException("The package is unreasonably large.")
                    files[e.name.substringAfterLast('/')] = bytes
                }
            }
        } catch (e: FlashException) {
            throw e
        } catch (e: Exception) {
            throw FlashException("Could not open the package as a zip file: ${e.message}")
        }
        val manifestText = files["manifest.json"]?.toString(Charsets.UTF_8)
            ?: throw FlashException("This zip is not a firmware update package (it has no manifest.json).")
        val manifest = (MiniJson.parse(manifestText) as? Map<*, *>)?.get("manifest") as? Map<*, *>
            ?: throw FlashException("The package's manifest.json is not in the expected form.")

        val extras = listOf("bootloader", "softdevice", "softdevice_bootloader").filter { manifest[it] != null }
        if (extras.isNotEmpty()) {
            throw FlashException("This package replaces the ${extras.joinToString(" and ")}, not just the firmware. This app only installs application firmware, so nothing was written.")
        }
        val app = manifest["application"] as? Map<*, *>
            ?: throw FlashException("The package contains no application firmware.")
        val bin = files[(app["bin_file"] as? String)?.substringAfterLast('/')]
            ?: throw FlashException("The package's firmware file is missing.")
        val dat = files[(app["dat_file"] as? String)?.substringAfterLast('/')]
            ?: throw FlashException("The package's init packet file is missing.")
        if (bin.isEmpty()) throw FlashException("The package's firmware file is empty.")
        if (bin.size > maxSize) throw FlashException("The firmware (%,d bytes) is larger than this board can hold (%,d).".format(bin.size, maxSize))
        InitPacket.check(dat, bin)
        return DfuImage(bin, dat, name)
    }
}

/** Just enough JSON to read a package manifest: objects, arrays, strings, numbers, true/false/null. */
internal object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value()
        p.skipSpace()
        if (p.pos != text.length) throw FlashException("The package's manifest.json has trailing text.")
        return v
    }

    private class Parser(val s: String) {
        var pos = 0
        fun fail(): Nothing = throw FlashException("The package's manifest.json could not be read (position $pos).")
        fun skipSpace() { while (pos < s.length && s[pos].isWhitespace()) pos++ }

        fun value(): Any? {
            skipSpace()
            if (pos >= s.length) fail()
            return when (val c = s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                else -> if (c == '-' || c.isDigit()) num() else word()
            }
        }

        private fun obj(): Map<String, Any?> {
            val m = linkedMapOf<String, Any?>()
            pos++
            skipSpace()
            if (pos < s.length && s[pos] == '}') { pos++; return m }
            while (true) {
                skipSpace()
                if (pos >= s.length || s[pos] != '"') fail()
                val k = str()
                skipSpace()
                if (pos >= s.length || s[pos] != ':') fail()
                pos++
                m[k] = value()
                skipSpace()
                if (pos >= s.length) fail()
                if (s[pos] == ',') { pos++; continue }
                if (s[pos] == '}') { pos++; return m }
                fail()
            }
        }

        private fun arr(): List<Any?> {
            val l = mutableListOf<Any?>()
            pos++
            skipSpace()
            if (pos < s.length && s[pos] == ']') { pos++; return l }
            while (true) {
                l += value()
                skipSpace()
                if (pos >= s.length) fail()
                if (s[pos] == ',') { pos++; continue }
                if (s[pos] == ']') { pos++; return l }
                fail()
            }
        }

        private fun str(): String {
            val b = StringBuilder()
            pos++
            while (true) {
                if (pos >= s.length) fail()
                val c = s[pos++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (pos >= s.length) fail()
                        when (val e = s[pos++]) {
                            'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000C')
                            'u' -> {
                                if (pos + 4 > s.length) fail()
                                b.append(s.substring(pos, pos + 4).toIntOrNull(16)?.toChar() ?: fail())
                                pos += 4
                            }
                            else -> b.append(e)
                        }
                    }
                    else -> b.append(c)
                }
            }
        }

        private fun num(): Double {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] in "+-.eE")) pos++
            return s.substring(start, pos).toDoubleOrNull() ?: fail()
        }

        private fun word(): Any? {
            for ((w, v) in listOf("true" to true, "false" to false, "null" to null)) {
                if (s.startsWith(w, pos)) { pos += w.length; return v }
            }
            fail()
        }
    }
}
