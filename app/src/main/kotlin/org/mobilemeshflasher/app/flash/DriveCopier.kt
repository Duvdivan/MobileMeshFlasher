package org.mobilemeshflasher.app.flash

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileOutputStream

/**
 * Reads from and writes to a folder the user picked with Android's folder chooser: here, the USB drive a
 * board's bootloader presents. Android does the actual disk writing, exactly as a file manager would.
 */
class DriveCopier(private val resolver: ContentResolver) {
    private fun rootOf(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** Names and document ids of the files directly inside the folder, or null if the folder is gone. */
    private fun children(tree: Uri): Map<String, String>? = try {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        resolver.query(uri, columns, null, null, null)?.use { c ->
            val out = linkedMapOf<String, String>()
            while (c.moveToNext()) out[c.getString(0) ?: ""] = c.getString(1)
            out
        }
    } catch (e: Exception) {
        null
    }

    /** The text of INFO_UF2.TXT in the folder, or null if there is none. */
    fun readInfo(tree: Uri): String? {
        val files = children(tree) ?: return null
        val id = files.entries.firstOrNull { it.key.equals("INFO_UF2.TXT", ignoreCase = true) }?.value ?: return null
        return try {
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))?.use { input ->
                String(input.readBytes().take(4096).toByteArray(), Charsets.ISO_8859_1)
            }
        } catch (e: Exception) {
            null
        }
    }

    /** True while the folder can still be listed. A board's drive disappears when the board restarts. */
    fun stillThere(tree: Uri): Boolean = children(tree) != null

    /**
     * Writes [bytes] into the folder as [name] and returns how many bytes were handed over before the
     * drive stopped accepting them. A board restarts the moment it has the whole file, so the drive
     * can vanish before Android has finished tidying up; that is not treated as an error here.
     */
    fun write(tree: Uri, name: String, bytes: ByteArray, progress: (Int) -> Unit): Int {
        val document = DocumentsContract.createDocument(resolver, rootOf(tree), "application/octet-stream", name)
            ?: throw IllegalStateException("Android would not create a file on that drive")
        var written = 0
        try {
            resolver.openFileDescriptor(document, "w")?.use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { out ->
                    while (written < bytes.size) {
                        val n = minOf(32 * 1024, bytes.size - written)
                        out.write(bytes, written, n)
                        written += n
                        progress(written * 100 / bytes.size)
                    }
                    out.flush()
                    descriptor.fileDescriptor.sync()      // push it to the drive now, not when Android gets round to it
                }
            } ?: throw IllegalStateException("Android would not open the new file for writing")
        } catch (e: java.io.IOException) {
            // usually the drive going away; the caller decides what that means from how far we got
        }
        return written
    }
}
