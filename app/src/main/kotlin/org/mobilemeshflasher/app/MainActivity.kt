package org.mobilemeshflasher.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import org.mobilemeshflasher.app.flash.DoneNotice
import org.mobilemeshflasher.app.ui.FlasherTheme
import org.mobilemeshflasher.app.ui.Root

/** The app's one screen-holder. The screens themselves are in [org.mobilemeshflasher.app.ui]. */
class MainActivity : ComponentActivity() {
    private var showRisk by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        val app = application as App
        if (savedInstanceState == null) {
            take(intent)
            showRisk = noticeDue()
        }
        setContent { FlasherTheme { Root(app, showRisk, { showRisk = false }) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    override fun onResume() {
        super.onResume()
        (application as App).flasher.look()
        DoneNotice.clear(this)
    }

    /** A firmware file opened with this app, or shared to it, from a browser's downloads or a file manager. */
    private fun take(intent: Intent) {
        // Reopened from Android's list of recent apps, the app is handed the file it was first opened with once more.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        } ?: return
        (application as App).flasher.receive(uri)
    }

    /** The "use at your own risk" notice is put in front of new users the first three times the app is opened. */
    private fun noticeDue(): Boolean {
        val prefs = getPreferences(Context.MODE_PRIVATE)
        val shown = prefs.getInt(PREF_RISK_SHOWN, 0)
        if (shown >= RISK_NOTICE_RUNS) return false
        prefs.edit().putInt(PREF_RISK_SHOWN, shown + 1).apply()
        return true
    }

    companion object {
        const val REPO_URL = "https://github.com/Duvdivan/MobileMeshFlasher"
        private const val PREF_RISK_SHOWN = "risk_notice_shown"
        private const val RISK_NOTICE_RUNS = 3
    }
}
