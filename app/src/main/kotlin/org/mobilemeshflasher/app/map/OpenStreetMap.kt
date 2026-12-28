package org.mobilemeshflasher.app.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.mobilemeshflasher.app.online.Web
import org.mobilemeshflasher.core.GeoSpot
import org.mobilemeshflasher.core.MapTile
import java.io.IOException
import java.net.URLEncoder

/** A place found by name, and how far to zoom in to see it whole. */
class FoundPlace(val name: String, val spot: GeoSpot, val zoom: Double)

/**
 * Pictures of the map, and the search for a place by name, both from OpenStreetMap, and only while the map is open.
 * What it asks for is what any web map asks for: the squares in view, or the words typed. Nothing about a node or a
 * board is sent.
 *
 * It keeps to the rules of the volunteers' servers (operations.osmfoundation.org/policies/tiles, /nominatim): it says
 * which app is asking, loads two squares at a time and only those in view, keeps them as long as the server says,
 * and searches when told to, not at every letter.
 */
class OpenStreetMap(context: Context, private val web: Web) {
    private val places = context.getSharedPreferences("map", Context.MODE_PRIVATE)
    private val pictures = object : LruCache<MapTile, ImageBitmap>(MEMORY_KB) { override fun sizeOf(key: MapTile, value: ImageBitmap) = value.width * value.height * 2 / 1024 }
    private val gate = Semaphore(2)

    private val _arrived = MutableStateFlow(0)
    /** Goes up with each square that arrives, so that the map is drawn again. */
    val arrived: StateFlow<Int> = _arrived

    fun picture(tile: MapTile): ImageBitmap? = pictures.get(tile)

    /** Fetches [tile] if it is not at hand. True if it is there now. */
    suspend fun load(tile: MapTile): Boolean {
        if (pictures.get(tile) != null) return true
        return gate.withPermit {
            withContext(Dispatchers.IO) {
                if (pictures.get(tile) != null) return@withContext true
                val url = "https://tile.openstreetmap.org/${tile.zoom}/${tile.x}/${tile.y}.png"
                val bytes = try { web.get(url, staleWillDo = true) } catch (_: IOException) { null }
                val bitmap = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) } ?: return@withContext false
                pictures.put(tile, bitmap.asImageBitmap())
                _arrived.update { it + 1 }
                true
            }
        }
    }

    /** Looks a place up by name. Throws [IOException] if the service cannot be reached. */
    suspend fun search(words: String): List<FoundPlace> = withContext(Dispatchers.IO) {
        val answer = JSONArray(String(web.get("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=6&q=" + URLEncoder.encode(words.take(200), "UTF-8")), Charsets.UTF_8))
        (0 until answer.length()).map(answer::getJSONObject).mapNotNull { o ->
            val spot = GeoSpot.of(o.optDouble("lat"), o.optDouble("lon")) ?: return@mapNotNull null
            val box = o.optJSONArray("boundingbox")?.takeIf { it.length() == 4 }?.let { b -> maxOf(b.getDouble(1) - b.getDouble(0), b.getDouble(3) - b.getDouble(2)) }
            // the zoom at which the longer side of the place about fills a phone's width
            val zoom = if (box == null || box <= 0) 16.0 else (Math.log(360 * 1.4 / box) / Math.log(2.0)).coerceIn(4.0, 18.0)
            FoundPlace(o.optString("display_name"), spot, zoom)
        }
    }

    // ---- where the map was left --------------------------------------------------------------------------

    /** The middle of the map and its zoom when it was last open, or null the first time. */
    var last: Pair<GeoSpot, Double>?
        get() = places.getString("last", null)?.split(' ')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 3 }?.let { (lat, lon, zoom) -> GeoSpot.of(lat, lon)?.let { it to zoom } }
        set(value) { if (value != null) places.edit().putString("last", "${value.first.lat} ${value.first.lon} ${value.second}").apply() }

    companion object {
        const val CREDIT = "© OpenStreetMap contributors"
        const val CREDIT_URL = "https://www.openstreetmap.org/copyright"
        const val DEEPEST = 19
        private const val MEMORY_KB = 24 * 1024
    }
}
