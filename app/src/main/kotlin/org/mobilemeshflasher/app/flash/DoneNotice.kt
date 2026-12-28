package org.mobilemeshflasher.app.flash

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.mobilemeshflasher.app.MainActivity
import org.mobilemeshflasher.app.R

/** The notification that a flash has ended, for when the app is not on the screen to say so. */
object DoneNotice {
    private const val ID = 2
    private const val CHANNEL = "done"

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    /** Whether Android will show it. From Android 13 on that takes a yes from the person, which the flashing screen offers to ask for. */
    fun allowed(context: Context): Boolean = manager(context).areNotificationsEnabled()

    fun show(context: Context, run: FlashRun) = try {
        manager(context).createNotificationChannel(NotificationChannel(CHANNEL, "Flashing has ended", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val heading = when (run.outcome) { Outcome.SUCCESS -> "Flashing is done"; Outcome.UNSURE -> "Sent, but not confirmed"; else -> "Flashing did not work" }
        manager(context).notify(ID, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle(heading)
            .setContentText(run.title).setStyle(Notification.BigTextStyle().bigText("${run.title}\n${run.result}")).setContentIntent(open).setAutoCancel(true).build())
    } catch (_: Exception) {
    }

    fun clear(context: Context) = manager(context).cancel(ID)
}
