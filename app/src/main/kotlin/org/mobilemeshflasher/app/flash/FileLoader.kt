package org.mobilemeshflasher.app.flash

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.mobilemeshflasher.core.FileAccess
import org.mobilemeshflasher.core.Firmware
import org.mobilemeshflasher.core.FirmwareBundle
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.ZipArchive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/** A release zip for many boards, open and ready to have one board's files taken out of it. */
class OpenBundle(val bundle: FirmwareBundle, private val file: File, private val handle: RandomAccessFile) {
    fun close() {
        try { handle.close() } catch (_: Exception) {}
        file.delete()
    }
}

/** Reads files the person picked, or another app handed over. All of it is slow; call it off the main thread. */
class FileLoader(private val context: Context) {
    sealed class Loaded {
        class Single(val firmware: Firmware) : Loaded()
        class Release(val open: OpenBundle) : Loaded()
    }

    private val resolver get() = context.contentResolver

    private fun about(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "firmware"
        var size = -1L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) }?.let { name = it }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                }
            }
        } catch (_: Exception) {
            // a file whose provider will not describe it can still be read
        }
        return name to size
    }

    private fun open(uri: Uri): InputStream = try {
        resolver.openInputStream(uri)
    } catch (e: Exception) {
        throw FlashException("the file could not be opened (${e.message ?: e.javaClass.simpleName})")
    } ?: throw FlashException("the file could not be opened")

    /**
     * Reads the file at [uri]. A zip is copied into the app's own cache first, so that a release zip of
     * 170 MB can be read by its table of contents without ever being held in memory. What a file is, is told
     * by its opening bytes: a download does not always keep its name.
     */
    fun load(uri: Uri, progress: (name: String, percent: Int?) -> Unit): Loaded {
        val (name, size) = about(uri)
        progress(name, null)
        open(uri).buffered(1 shl 16).use { input ->
            input.mark(8)
            val start = ByteArray(4).also { var got = 0; while (got < 4) { val n = input.read(it, got, 4 - got); if (n < 0) break; got += n } }
            input.reset()
            if (start[0] != 'P'.code.toByte() || start[1] != 'K'.code.toByte()) return Loaded.Single(Firmware(name, readAll(input)))
            return loadZip(name, size, input, progress)
        }
    }

    private fun loadZip(name: String, size: Long, input: InputStream, progress: (String, Int?) -> Unit): Loaded {
        val file = File.createTempFile("picked", ".zip", context.cacheDir)
        var keep = false
        try {
            file.outputStream().use { out ->
                val buffer = ByteArray(1 shl 16)
                var copied = 0L
                var shown = -1
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    copied += n
                    if (copied > MAX_ZIP_BYTES) throw FlashException("the zip is over 1 GB, larger than any firmware release")
                    if (size > 0 && (copied * 100 / size).toInt() != shown) { shown = (copied * 100 / size).toInt(); progress(name, shown) }
                }
            }
            val handle = RandomAccessFile(file, "r")
            try {
                val release = try { FirmwareBundle.open(ZipArchive(FileAccess(handle)), name) } catch (e: FlashException) { null }
                if (release != null) { keep = true; return Loaded.Release(OpenBundle(release, file, handle)) }
            } finally {
                if (!keep) handle.close()
            }
            // not a release for many boards: an nRF52 update package, or nothing this app knows
            if (file.length() > MAX_FILE_BYTES) throw FlashException("this zip does not hold firmware this app recognises")
            return Loaded.Single(Firmware(name, file.readBytes()))
        } finally {
            if (!keep) file.delete()
        }
    }

    /** Reads one file that is not a release zip: an extra for a Meshtastic install. */
    fun loadOne(uri: Uri): Firmware = open(uri).use { Firmware(about(uri).first, readAll(it)) }

    private fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > MAX_FILE_BYTES) throw FlashException("the file is larger than any firmware for these boards (over 32 MB)")
        }
    }

    /** Clears zips left behind if the app was closed while one was open. */
    fun clearLeftovers() {
        context.cacheDir.listFiles { f -> f.name.startsWith("picked") && f.name.endsWith(".zip") }?.forEach { it.delete() }
    }

    private companion object {
        const val MAX_FILE_BYTES = 32 * 1024 * 1024
        const val MAX_ZIP_BYTES = 1L shl 30
    }
}
