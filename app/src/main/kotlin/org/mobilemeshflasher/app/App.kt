package org.mobilemeshflasher.app

import android.app.Application
import org.mobilemeshflasher.app.flash.Flasher
import org.mobilemeshflasher.app.flash.LogBook
import org.mobilemeshflasher.app.map.OpenStreetMap
import org.mobilemeshflasher.app.online.Downloads
import org.mobilemeshflasher.app.online.Web
import org.mobilemeshflasher.app.usb.Foreground
import org.mobilemeshflasher.app.usb.UsbAccess

/** Holds what outlives any one screen: access to the USB port, and the flasher with the run it may have under way. */
class App : Application() {
    lateinit var usb: UsbAccess
        private set
    lateinit var flasher: Flasher
        private set
    val web by lazy { Web(this) }
    val downloads by lazy { Downloads(this, web) }
    val map by lazy { OpenStreetMap(this, web) }

    override fun onCreate() {
        super.onCreate()
        val foreground = Foreground(this)
        usb = UsbAccess(this, foreground)
        flasher = Flasher(this, usb, LogBook(), foreground)
    }
}
