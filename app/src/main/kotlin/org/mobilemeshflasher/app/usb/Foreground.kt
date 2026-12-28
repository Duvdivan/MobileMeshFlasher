package org.mobilemeshflasher.app.usb

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock

/** Knows whether the app's screen is in front, and since when. A system dialog over it counts as not in front. */
class Foreground(app: Application) : Application.ActivityLifecycleCallbacks {
    /** When the screen last came to the front ([SystemClock.elapsedRealtime]), or null while it is covered or closed. */
    @Volatile var since: Long? = null
        private set

    /** When the screen was last covered or left, by a system dialog for one; 0 if it never was. */
    @Volatile var coveredAt = 0L
        private set

    /** Whether the app's screen can be seen at all: true under a system dialog, false with another app open or the screen off. */
    @Volatile var visible = false
        private set

    init { app.registerActivityLifecycleCallbacks(this) }

    override fun onActivityResumed(activity: Activity) { since = SystemClock.elapsedRealtime() }
    override fun onActivityPaused(activity: Activity) { since = null; coveredAt = SystemClock.elapsedRealtime() }
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityStarted(activity: Activity) { visible = true }
    override fun onActivityStopped(activity: Activity) { visible = false }
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
