package org.mobilemeshflasher.app.usb

import android.content.Context

/**
 * What the app has learned about single boards, so that nobody is asked twice about the same one. A board is known by
 * its USB serial number: an nRF52 board gives its chip's own number, in its bootloader and in firmware alike. It is
 * kept on the phone only.
 */
class BoardMemory(context: Context) {
    private val store = context.getSharedPreferences("boards", Context.MODE_PRIVATE)

    /** What the board's bootloader called itself when it was last seen. Firmware can carry another board's name; this is the board's own. */
    fun bootloader(serial: String): String? = store.getString("$serial.bootloader", null)
    fun sawBootloader(serial: String, name: String) { if (bootloader(serial) != name) store.edit().putString("$serial.bootloader", name).apply() }

    /** What the person said the board is, as the word that firmware for it carries in its name. */
    fun answer(serial: String): String? = store.getString("$serial.answer", null)
    fun answered(serial: String, word: String?) = store.edit().putString("$serial.answer", word).apply()
}
