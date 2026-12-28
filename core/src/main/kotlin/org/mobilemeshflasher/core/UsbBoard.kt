package org.mobilemeshflasher.core

/** What drives an ESP32 board's USB port. It decides how the board is asked to enter its bootloader. */
enum class EspPort {
    /** A separate USB-to-serial chip, wired to the chip's reset and boot pins. */
    BRIDGE,
    /** The chip's own USB serial port, which is always there and can reset the chip. */
    CHIP,
    /**
     * A USB port run by the firmware itself (Arduino's "USB mode 0"). It vanishes when the firmware
     * restarts, takes a 1200-baud request to enter the bootloader, stays silent until the phone raises
     * DTR, and announces the board definition's name.
     */
    FIRMWARE,
}

/** One device on the phone's USB port: what it shows there, and what that says about the board. */
class UsbBoard(
    /** Android's name for this connection. A board that leaves USB and comes back gets a new one. */
    val path: String,
    val vendorId: Int,
    val productId: Int,
    productName: String?,
    /** The class number of each of its interfaces: 2 and 10 are a serial port, 8 a drive, 255 the maker's own. */
    val interfaceClasses: List<Int>,
) {
    val productName: String? = productName?.trim()?.takeIf { it.isNotEmpty() }
    val usbId: Long get() = (vendorId.toLong() shl 16) or productId.toLong()
    val showsDrive: Boolean get() = DRIVE in interfaceClasses
    private val hasSerialPort: Boolean get() = CDC_DATA in interfaceClasses

    /** The kind of board, judged by who made its USB interface. */
    val family: ChipFamily? = when (vendorId) {
        ESPRESSIF, SILABS, WCH, FTDI -> ChipFamily.ESP32
        ADAFRUIT, SEEED, NORDIC -> ChipFamily.NRF52840
        RASPBERRY_PI -> ChipFamily.RP2
        else -> null
    }

    /**
     * True for a serial device whose USB id does not settle what chip it has. Seeed uses one vendor id, and
     * in Meshtastic's board files even one product id, for both ESP32-S3 and nRF52 boards; and a few boards
     * (unPhone) carry a vendor id this app has no entry for. A device showing a drive is a bootloader, which
     * is never in doubt.
     */
    val isAmbiguous: Boolean = !showsDrive && (vendorId == SEEED || (family == null && hasSerialPort))

    /** Bootloader, running firmware, or cannot tell: see [Boards.bootState]. Only means anything for nRF52 boards. */
    val nrfState: BootState =
        if (family != ChipFamily.NRF52840) BootState.UNKNOWN else Boards.bootState(usbId, this.productName, showsDrive)

    /**
     * The chip family when the USB identity leaves no doubt, else null. For Seeed's shared vendor id the
     * product name must be one an nRF52 board is known to announce, or the board must show a bootloader drive.
     */
    val certainFamily: ChipFamily? = when {
        !isAmbiguous -> family
        Boards.detectEsp32(this.productName).isNotEmpty() -> ChipFamily.ESP32
        vendorId == SEEED && (Boards.detectNrf52(this.productName) != null || nrfState != BootState.UNKNOWN) -> ChipFamily.NRF52840
        else -> null
    }

    /** True for anything that is, or could be, a board this app works with. */
    val isBoard: Boolean get() = family != null || isAmbiguous

    /** True if this can be a board of [wanted]: its id says so, or its id says nothing either way. */
    fun couldBe(wanted: ChipFamily): Boolean = family == wanted || (wanted == ChipFamily.ESP32 && isAmbiguous)

    /** How an ESP32 board's USB port works. Only means anything when this is, or is taken for, an ESP32 board. */
    val espPort: EspPort = when {
        vendorId == SILABS || vendorId == WCH || vendorId == FTDI -> EspPort.BRIDGE
        // The chip's own port has a third interface, for a debugger, and says "JTAG". Firmware that runs its
        // own port usually borrows the same id, so the id alone does not tell the two apart.
        vendorId == ESPRESSIF && productId == CHIP_SERIAL_PID &&
            (MAKERS_OWN in interfaceClasses || this.productName == null || "JTAG" in this.productName.uppercase()) -> EspPort.CHIP
        else -> EspPort.FIRMWARE
    }

    /** What the board is taken for, in a few words. */
    val kind: String = when {
        nrfState == BootState.BOOTLOADER -> "nRF52 board, in bootloader"
        nrfState == BootState.FIRMWARE -> "nRF52 board, running firmware"
        isAmbiguous && certainFamily == null -> "USB serial device"
        family == ChipFamily.NRF52840 -> "nRF52 board"
        family == ChipFamily.RP2 -> "Raspberry Pi Pico"
        family == ChipFamily.ESP32 && espPort == EspPort.BRIDGE -> "ESP32-family board (USB-serial bridge)"
        family == ChipFamily.ESP32 && espPort == EspPort.CHIP -> "ESP32-family board (built-in USB)"
        family == ChipFamily.ESP32 || certainFamily == ChipFamily.ESP32 -> "ESP32-family board (USB run by its firmware)"
        else -> "Unknown device"
    }

    /** The product name and USB id, for a line under the board's name. */
    val identity: String get() = listOfNotNull(productName, "%04X:%04X".format(vendorId, productId)).joinToString("  ·  ")

    override fun toString(): String = "$kind${productName?.let { " “$it”" } ?: ""} (%04X:%04X)".format(vendorId, productId)

    companion object {
        const val ESPRESSIF = 0x303A
        const val CHIP_SERIAL_PID = 0x1001
        const val SILABS = 0x10C4      // CP210x bridges
        const val WCH = 0x1A86         // CH34x / CH910x bridges
        const val FTDI = 0x0403
        const val ADAFRUIT = 0x239A    // most nRF52 boards, including RAK, Heltec and LilyGo
        const val SEEED = 0x2886
        const val NORDIC = 0x1915
        const val RASPBERRY_PI = 0x2E8A

        const val DRIVE = 8
        const val CDC_DATA = 10
        const val MAKERS_OWN = 255

        /** The devices in [all] that could be flashed as a board of [family]; ids that say so come before ids that say nothing. */
        fun candidates(all: List<UsbBoard>, family: ChipFamily): List<UsbBoard> =
            all.filter { it.certainFamily == family }.ifEmpty { all.filter { it.couldBe(family) && it.certainFamily.let { c -> c == null || c == family } } }
    }
}
