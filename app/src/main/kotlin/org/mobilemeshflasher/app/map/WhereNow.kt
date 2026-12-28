package org.mobilemeshflasher.app.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import org.mobilemeshflasher.core.GeoSpot

/** Where the phone is, to within so many [metres]. */
class Fix(val spot: GeoSpot, val metres: Int)

/**
 * Finds out where the phone is, when the person taps the button for it and at no other time. Android asks them first,
 * and gives an app nothing before they agree. Each tap looks once and stops: nothing listens before or after, and the
 * place goes nowhere but onto the map.
 */
class WhereNow(private val context: Context) {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private fun has(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    private val exact: Boolean get() = has(Manifest.permission.ACCESS_FINE_LOCATION)
    /** Whether Android has been told that the app may know, exactly or roughly. */
    val allowed: Boolean get() = exact || has(Manifest.permission.ACCESS_COARSE_LOCATION)
    val switchedOn: Boolean get() = LocationManagerCompat.isLocationEnabled(manager)

    /**
     * Looks once with every means the phone has. A rough answer from nearby networks usually comes first and one from
     * satellites later, so this gives each answer that is clearly better than the last, and ends when all have had
     * their say or [PATIENCE_MS] is up.
     */
    @SuppressLint("MissingPermission")              // the caller has seen to that: see [allowed]
    fun look(): Flow<Fix> = callbackFlow {
        val means = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            if (exact) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { LocationManagerCompat.hasProvider(manager, it) && manager.isProviderEnabled(it) }
        val stop = CancellationSignal()
        var waiting = means.size
        var best = Float.MAX_VALUE
        for (m in means) LocationManagerCompat.getCurrentLocation(manager, m, stop, ContextCompat.getMainExecutor(context)) { l ->
            val within = l?.let { if (it.hasAccuracy()) it.accuracy else 1000f }
            if (l != null && within!! < best * 0.8f) {
                best = within
                GeoSpot.of(l.latitude, l.longitude)?.let { trySend(Fix(it, within.toInt().coerceAtLeast(1))) }
            }
            if (--waiting == 0) close()
        }
        if (means.isEmpty()) close()
        launch { delay(PATIENCE_MS); close() }
        awaitClose { stop.cancel() }
    }

    companion object {
        /** Asked for together: Android then lets the person choose between their exact and their rough whereabouts. */
        val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        private const val PATIENCE_MS = 30_000L
    }
}
