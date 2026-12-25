package org.mobilemeshflasher.core.nrf

/** CRC-16/CCITT-FALSE as Nordic's bootloader computes it, over both packets and whole firmware images. */
object Crc16 {
    fun compute(data: ByteArray, initial: Int = 0xFFFF): Int {
        var crc = initial
        for (b in data) {
            crc = ((crc shr 8) and 0x00FF) or ((crc shl 8) and 0xFF00)
            crc = crc xor (b.toInt() and 0xFF)
            crc = crc xor ((crc and 0x00FF) shr 4)
            crc = crc xor ((crc shl 12) and 0xFFFF)
            crc = crc xor (((crc and 0x00FF) shl 5) and 0xFFFF)
        }
        return crc and 0xFFFF
    }
}
