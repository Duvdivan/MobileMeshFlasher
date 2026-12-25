package org.mobilemeshflasher.core

import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.Inflater

/** Something that can be read at any position: a file on disk, or bytes in memory. */
interface RandomAccess {
    val size: Long
    fun read(position: Long, length: Int): ByteArray
}

class BytesAccess(private val bytes: ByteArray) : RandomAccess {
    override val size: Long get() = bytes.size.toLong()
    override fun read(position: Long, length: Int): ByteArray {
        if (position < 0 || position + length > bytes.size) throw FlashException("The zip is cut short.")
        return bytes.copyOfRange(position.toInt(), position.toInt() + length)
    }
}

class FileAccess(private val file: RandomAccessFile) : RandomAccess {
    override val size: Long get() = file.length()
    @Synchronized override fun read(position: Long, length: Int): ByteArray {
        if (position < 0 || position + length > file.length()) throw FlashException("The zip is cut short.")
        val out = ByteArray(length)
        file.seek(position)
        file.readFully(out)
        return out
    }
}

/**
 * Reads a zip by its table of contents, taking out only the files asked for. A firmware release zip
 * can be 160 MB holding hundreds of files, of which three are wanted, so it is never read whole.
 */
class ZipArchive(private val source: RandomAccess) {
    class Entry(val name: String, val method: Int, val compressedSize: Long, val size: Long, val crc: Long, internal val headerAt: Long)

    val entries: List<Entry>

    init {
        // The table of contents is found through a record at the very end of the file.
        val tailSize = minOf(source.size, 65_557L).toInt()
        if (tailSize < 22) throw FlashException("This file is not a zip.")
        val tail = source.read(source.size - tailSize, tailSize)
        val end = (tail.size - 22 downTo 0).firstOrNull { tail.u32(it) == 0x06054B50L }
            ?: throw FlashException("This file is not a zip, or is cut short.")
        val count = tail.u16(end + 10)
        val directorySize = tail.u32(end + 12)
        val directoryAt = tail.u32(end + 16)
        if (count == 0xFFFF || directoryAt == 0xFFFFFFFFL || directorySize == 0xFFFFFFFFL) {
            throw FlashException("This zip is in the format for archives over 4 GB, which this app does not read.")
        }
        if (directoryAt + directorySize > source.size || directorySize > 16L shl 20) throw FlashException("This zip is damaged: its table of contents is out of place.")
        val directory = source.read(directoryAt, directorySize.toInt())
        val found = ArrayList<Entry>(count)
        var at = 0
        repeat(count) {
            if (at + 46 > directory.size || directory.u32(at) != 0x02014B50L) throw FlashException("This zip is damaged: its table of contents is cut short.")
            val nameLength = directory.u16(at + 28)
            val skip = directory.u16(at + 30) + directory.u16(at + 32)
            if (at + 46 + nameLength > directory.size) throw FlashException("This zip is damaged: its table of contents is cut short.")
            val name = String(directory, at + 46, nameLength, Charsets.UTF_8)
            found += Entry(name, directory.u16(at + 10), directory.u32(at + 20), directory.u32(at + 24), directory.u32(at + 16), directory.u32(at + 42))
            at += 46 + nameLength + skip
        }
        entries = found
    }

    fun entry(name: String): Entry? = entries.firstOrNull { it.name == name }

    /** The contents of [entry], checked against the checksum the zip records for it. */
    fun read(entry: Entry, maxSize: Int = 64 shl 20): ByteArray {
        if (entry.size > maxSize || entry.compressedSize > maxSize) throw FlashException("“${entry.name}” in the zip is too large to be firmware (%,d bytes).".format(entry.size))
        val header = source.read(entry.headerAt, 30)
        if (header.u32(0) != 0x04034B50L) throw FlashException("This zip is damaged at “${entry.name}”.")
        val dataAt = entry.headerAt + 30 + header.u16(26) + header.u16(28)
        val packed = source.read(dataAt, entry.compressedSize.toInt())
        val out = when (entry.method) {
            0 -> packed
            8 -> {
                val inflater = Inflater(true)
                try {
                    inflater.setInput(packed)
                    val result = ByteArray(entry.size.toInt())
                    var done = 0
                    while (done < result.size) {
                        val n = inflater.inflate(result, done, result.size - done)
                        if (n == 0 && (inflater.finished() || inflater.needsInput())) break
                        done += n
                    }
                    if (done != result.size) throw FlashException("“${entry.name}” in the zip is cut short.")
                    result
                } catch (e: java.util.zip.DataFormatException) {
                    throw FlashException("“${entry.name}” in the zip is damaged.")
                } finally {
                    inflater.end()
                }
            }
            else -> throw FlashException("“${entry.name}” in the zip is packed in a way this app does not read (method ${entry.method}).")
        }
        if (out.size.toLong() != entry.size || CRC32().apply { update(out) }.value != entry.crc) {
            throw FlashException("“${entry.name}” in the zip is damaged: its checksum does not match.")
        }
        return out
    }
}
