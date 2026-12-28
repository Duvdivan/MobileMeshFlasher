package org.mobilemeshflasher.core

/**
 * Asks running firmware to restart into its bootloader: set the port to 1200 baud, then drop DTR.
 *
 * Firmware built on Adafruit's nRF52 core honours this, and so do ESP32 firmware that runs its own USB port
 * (Arduino's USBCDC) and Pico firmware built on the arduino-pico core. The board leaves USB and comes back as a
 * different device. Anything else ignores it.
 */
object UsbTouch {
    fun send(link: SerialLink, clock: Clock = Clock.System) {
        // The board may restart at the first of these, before it has acknowledged the request, so an error
        // here is the board leaving USB as asked, not a failure.
        try {
            link.setBaudRate(1200)
            link.setDtr(true)
            clock.sleep(100)
            link.setDtr(false)
        } catch (e: Exception) {
            return
        }
        clock.sleep(100)
    }
}
