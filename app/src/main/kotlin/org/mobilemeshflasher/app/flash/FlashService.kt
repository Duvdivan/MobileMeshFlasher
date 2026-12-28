package org.mobilemeshflasher.app.flash

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.mobilemeshflasher.app.MainActivity
import org.mobilemeshflasher.app.R

/**
 * Runs while a board is being written, so that Android keeps the app and the phone awake if the screen is
 * turned off or another app is opened. It does no work itself: the run belongs to [Flasher].
 */
class FlashService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val notification = build(this, intent?.getStringExtra(TITLE) ?: "Flashing", null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(ID, notification)
        } catch (e: Exception) {
            // Android allows this only while the app has access to a board, and the cable may just have come out.
            // Closing without having shown a notification would take the app down with it, so show one of the
            // kind that needs nothing, and close. The run goes on by itself while the app stays in front.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) try { startForeground(ID, build(this, "Flashing", null), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE) } catch (_: Exception) {}
            stopSelf()
            return START_NOT_STICKY
        }
        up = true
        if (!wanted) { stopSelf(); return START_NOT_STICKY }         // the run ended while this was starting
        if (awake == null) {
            awake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MobileMeshFlasher:flash").apply { setReferenceCounted(false); acquire(LONGEST_RUN_MS) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        up = false
        super.onDestroy()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "flash"
        private const val TITLE = "title"
        private const val LONGEST_RUN_MS = 20 * 60_000L

        /**
         * Android closes an app that stops a service of this kind before it has shown its notification. A run
         * can end that soon (the wrong chip, say), so a service still starting is left to notice by itself
         * that it is no longer wanted.
         */
        @Volatile private var wanted = false
        @Volatile private var up = false

        private fun build(context: Context, title: String, percent: Int?): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Flashing a board", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText("Keep the board plugged in")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(100, percent ?: 0, percent == null).build()
        }

        /**
         * Android only allows this kind of service to an app that has been given access to a USB device, and
         * closes an app that starts one without it, so that is checked first. Copying to a drive needs no such
         * access, and goes without the service.
         */
        fun start(context: Context, title: String) = try {
            val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
            if (usb.deviceList.values.any { usb.hasPermission(it) }) { wanted = true; context.startForegroundService(Intent(context, FlashService::class.java).putExtra(TITLE, title)) } else Unit
        } catch (e: Exception) {
            wanted = false       // not allowed just now (the app is not in front): carry on without it
        }

        fun update(context: Context, title: String, percent: Int) = try {
            context.getSystemService(NotificationManager::class.java).notify(ID, build(context, title, percent))
        } catch (e: Exception) {
        }

        fun stop(context: Context) {
            wanted = false
            if (up) context.stopService(Intent(context, FlashService::class.java))
        }
    }
}
