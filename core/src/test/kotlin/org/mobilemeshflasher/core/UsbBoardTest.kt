package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a device on the cable is taken for. Ids, names and interfaces are those real boards show. */
class UsbBoardTest {
    private val cdc = listOf(2, 10)
    private fun usb(id: Long, name: String?, interfaces: List<Int> = cdc, path: String = "/dev/bus/usb/001/002") =
        UsbBoard(path, (id shr 16).toInt(), (id and 0xFFFF).toInt(), name, interfaces)

    private val heltecV4 = usb(0x303A1001, "USB JTAG/serial debug unit", listOf(2, 10, 255))
    private val heltecV3 = usb(0x10C4EA60, "CP2102 USB to UART Bridge Controller", listOf(255))
    private val rak = usb(0x239A8029, "WisCore RAK4631 Board")
    private val rakDrive = usb(0x239A0029, "WisBlock RAK4631", listOf(2, 10, 8))
    private val wio = usb(0x28861667, "Seeed Wio Tracker L1")

    @Test fun `the common boards are told apart`() {
        for ((b, family) in listOf(heltecV4 to ChipFamily.ESP32, heltecV3 to ChipFamily.ESP32, rak to ChipFamily.NRF52840, wio to ChipFamily.NRF52840,
            usb(0x2E8A0003, "RP2 Boot", listOf(8, 255)) to ChipFamily.RP2, usb(0x1A867523, "USB Serial", listOf(255)) to ChipFamily.ESP32)) {
            assertEquals(family, b.certainFamily, b.toString()); assertTrue(b.isBoard)
        }
        assertEquals(BootState.FIRMWARE, rak.nrfState)
        assertEquals(BootState.BOOTLOADER, rakDrive.nrfState)
        assertFalse(usb(0x046DC52B, "USB Receiver", listOf(3, 3)).isBoard, "a mouse is not a board")
    }

    @Test fun `an ESP32 board's port is the bridge's, the chip's own, or its firmware's`() {
        assertEquals(EspPort.BRIDGE, heltecV3.espPort)
        assertEquals(EspPort.CHIP, heltecV4.espPort)
        assertEquals(EspPort.CHIP, usb(0x303A1001, null).espPort)                 // no name read: the usual case
        // MeshCore's Station G2 build runs the port itself, under the chip's usual id
        assertEquals(EspPort.FIRMWARE, usb(0x303A1001, "BQ Station G2").espPort)
        assertEquals(EspPort.FIRMWARE, usb(0x303A0002, "ESP32-S2").espPort)
        assertEquals(EspPort.FIRMWARE, usb(0x28860059, "XIAO_ESP32S3").espPort)
    }

    @Test fun `firmware that runs its own port names the board`() {
        assertEquals(listOf("uniteng-station-g2"), Boards.detectEsp32("BQ Station G2").map { it.id })
        assertEquals(listOf("lilygo-t-beam-1w"), Boards.detectEsp32("LilyGo TBeam-1W").map { it.id })
        for (name in listOf("USB JTAG/serial debug unit", "CP2102 USB to UART Bridge Controller", null, "")) assertTrue(Boards.detectEsp32(name).isEmpty(), "$name")
        val named = Boards.all.filter { it.family == ChipFamily.ESP32 && it.usbNames.isNotEmpty() }
        assertTrue(named.size in 5..15, "only a few do: $named")
        for (b in named) for (n in b.usbNames) assertEquals(listOf(b.id), Boards.detectEsp32(n).map { it.id }, "$n names one board")
    }

    @Test fun `an id both chips use is settled by the name, or left open`() {
        assertNull(usb(0x28860059, "some firmware").certainFamily)
        assertTrue(usb(0x28860059, "some firmware").couldBe(ChipFamily.ESP32))
        assertEquals(ChipFamily.NRF52840, wio.certainFamily)
        val unphone = usb(0x16D01178, "unPhone")
        assertTrue(unphone.isAmbiguous && unphone.isBoard && unphone.couldBe(ChipFamily.ESP32))
        assertNull(unphone.certainFamily)
    }

    @Test fun `the devices a file could go to are the certain ones, else the open ones`() {
        val open = usb(0x28860059, "some firmware")
        assertEquals(listOf(heltecV4), UsbBoard.candidates(listOf(open, heltecV4, rak), ChipFamily.ESP32))
        assertEquals(listOf(open), UsbBoard.candidates(listOf(open, rak), ChipFamily.ESP32))
        assertTrue(UsbBoard.candidates(listOf(wio), ChipFamily.ESP32).isEmpty(), "a board known to be an nRF52 is never tried as an ESP32")
        assertEquals(listOf(rak, wio), UsbBoard.candidates(listOf(rak, wio, heltecV3), ChipFamily.NRF52840))
        // Seeed's id leans to nRF52, so an unnamed one is a candidate there too
        assertEquals(listOf(open), UsbBoard.candidates(listOf(open, heltecV3), ChipFamily.NRF52840))
    }

    @Test fun `each is described in words`() {
        assertEquals("ESP32-family board (built-in USB) “USB JTAG/serial debug unit” (303A:1001)", heltecV4.toString())
        assertEquals("nRF52 board, in bootloader “WisBlock RAK4631” (239A:0029)", rakDrive.toString())
        assertEquals("ESP32-family board (USB run by its firmware) “BQ Station G2” (303A:1001)", usb(0x303A1001, " BQ Station G2 ").toString())
        assertEquals("CP2102 USB to UART Bridge Controller  ·  10C4:EA60", heltecV3.identity)
    }
}
