package org.mobilemeshflasher.core.esp

/**
 * Where a chip family keeps the two watchdogs that must be quietened while its ROM bootloader works over
 * the chip's own USB port: the RTC watchdog (unlock, clear its config, lock) and the "super" watchdog
 * (unlock, set its auto-feed bit, lock). Addresses and keys are esptool's, checked against it in the tests.
 */
class EspWatchdogs(
    val wdtProtect: Long, val wdtConfig0: Long,
    val swdProtect: Long, val swdConfig: Long, val swdKey: Long, val swdAutoFeed: Long,
) {
    companion object {
        const val WDT_KEY = 0x50D83AA1L
    }
}

/** The Espressif chips whose ROM bootloader this app can drive. */
enum class EspChip(
    val label: String,
    /** The chip id firmware images carry in their header, and (on newer chips) the ROM reports. */
    val imageChipId: Int,
    /** Where the second-stage bootloader sits in flash; a full image for the chip has its first code there. */
    val bootloaderOffset: Int,
    /** Base of the SPI controller wired to the flash chip, and the register offsets used to read its id. */
    val spiBase: Long, val spiUsr: Int, val spiUsr2: Int, val spiMisoDlen: Int, val spiW0: Int,
    /** The original ESP32's ROM takes four words to start a compressed write; every later chip takes five. */
    val deflBeginWords: Int,
    val watchdogs: EspWatchdogs?,
    /** Value of the ROM's identification word, for chips too old to report a chip id. */
    val magic: Long? = null,
    /**
     * The register whose lowest bit keeps the chip in its bootloader through a reset (RTC_CNTL_OPTION1).
     * Firmware that runs its own USB port sets it when asked for the bootloader, so it has to be cleared
     * before the board can start its firmware again. Null where the chip has no such port.
     */
    val stayInBootloader: Long? = null,
) {
    ESP32("ESP32", 0, 0x1000, 0x3FF42000, 0x1C, 0x24, 0x2C, 0x80, 4, null, magic = 0x00F01D83),
    ESP32_S2("ESP32-S2", 2, 0x1000, 0x3F402000, 0x18, 0x20, 0x28, 0x58, 5, null, magic = 0x000007C6),
    ESP32_S3("ESP32-S3", 9, 0x0, 0x60002000, 0x18, 0x20, 0x28, 0x58, 5,
        EspWatchdogs(0x600080B0, 0x60008098, 0x600080B8, 0x600080B4, 0x8F1D312A, 0x80000000), magic = 0x9, stayInBootloader = 0x6000812C),
    ESP32_C3("ESP32-C3", 5, 0x0, 0x60002000, 0x18, 0x20, 0x28, 0x58, 5,
        EspWatchdogs(0x600080A8, 0x60008090, 0x600080B0, 0x600080AC, 0x8F1D312A, 0x80000000)),
    ESP32_C2("ESP32-C2", 12, 0x0, 0x60002000, 0x18, 0x20, 0x28, 0x58, 5,
        EspWatchdogs(0x6000809C, 0x60008084, 0x600080B0, 0x600080AC, 0x8F1D312A, 0x80000000)),
    ESP32_C6("ESP32-C6", 13, 0x0, 0x60003000, 0x18, 0x20, 0x28, 0x58, 5,
        EspWatchdogs(0x600B1C18, 0x600B1C00, 0x600B1C20, 0x600B1C1C, 0x50D83AA1, 0x00040000)),
    ESP32_H2("ESP32-H2", 16, 0x0, 0x60003000, 0x18, 0x20, 0x28, 0x58, 5,
        EspWatchdogs(0x600B1C1C, 0x600B1C00, 0x600B1C24, 0x600B1C20, 0x50D83AA1, 0x00040000));

    companion object {
        fun byImageChipId(id: Int): EspChip? = entries.firstOrNull { it.imageChipId == id }
        fun byMagic(magic: Long): EspChip? = entries.firstOrNull { it.magic == magic }

        /** Flash size in bytes from the capacity byte of a JEDEC id, or null if the code is not a known one. */
        fun flashSizeFromId(jedecId: Long): Long? {
            val code = ((jedecId shr 16) and 0xFF).toInt()
            val kilobytes = when (code) {
                0x12, 0x32 -> 256; 0x13, 0x33 -> 512
                0x14, 0x34 -> 1024; 0x15, 0x35 -> 2 * 1024; 0x16, 0x36 -> 4 * 1024; 0x17, 0x37 -> 8 * 1024
                0x18, 0x38 -> 16 * 1024; 0x19, 0x39 -> 32 * 1024; 0x1A, 0x3A, 0x20 -> 64 * 1024
                0x1B, 0x21 -> 128 * 1024; 0x1C, 0x22 -> 256 * 1024
                else -> return null
            }
            return kilobytes.toLong() * 1024
        }
    }
}
