package org.mobilemeshflasher.app.flash

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import androidx.core.content.IntentCompat

/** A removable drive Android has ready. [start] opens Android's folder chooser on it, where Android can do that. */
class Drive(val name: String, val start: Uri?)

/**
 * The removable drives on the phone: a board's bootloader shows one, and a memory card is one too. Android tells
 * any app their names, and nothing of what is on them, so this needs no permission.
 */
object Drives {
    fun ready(context: Context): List<Drive> = try {
        context.getSystemService(StorageManager::class.java).storageVolumes
            .filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
            .map { Drive(it.getDescription(context), startOf(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    private fun startOf(volume: StorageVolume): Uri? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) null
        else IntentCompat.getParcelableExtra(volume.createOpenDocumentTreeIntent(), DocumentsContract.EXTRA_INITIAL_URI, Uri::class.java)
}
