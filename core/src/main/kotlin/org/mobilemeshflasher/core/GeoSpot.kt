package org.mobilemeshflasher.core

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** A place on Earth, in decimal degrees. */
data class GeoSpot(val lat: Double, val lon: Double) {
    /** Five decimals, which is to about a metre. */
    val latText: String get() = "%.5f".format(Locale.US, lat)
    val lonText: String get() = "%.5f".format(Locale.US, lon)

    /**
     * Where this is on the flat square map that web maps are cut from (Web Mercator): 0 to 1 from west to east and
     * from north to south. The map ends at about 85 degrees north and south.
     */
    fun toMap(): MapSpot {
        val angle = Math.toRadians(lat.coerceIn(-MAP_EDGE, MAP_EDGE))
        return MapSpot((lon + 180) / 360, (1 - ln(tan(angle) + 1 / kotlin.math.cos(angle)) / PI) / 2)
    }

    companion object {
        private const val MAP_EDGE = 85.05112878

        fun of(lat: Double, lon: Double): GeoSpot? = if (abs(lat) <= 90 && abs(lon) <= 180) GeoSpot(lat, lon) else null

        // 38.9072 · N 38.9072 · 38.9072° N · 38°54'26.1"N · 38 54.435 N
        private const val NUMBER = """(\d{1,3}(?:[.,]\d+)?)"""
        private const val ANGLE = """([-+−])?\s*$NUMBER\s*(?:[°ºd]\s*(?:$NUMBER\s*(?:['’′]\s*(?:$NUMBER\s*(?:["”″]|'')\s*)?)?)?)?"""
        private val LETTER_LAST = Regex("()" + ANGLE + """\s*([NSEWnsew](?![a-zA-Z]))?""")
        private val LETTER_FIRST = Regex("""([NSEWnsew])\s*""" + ANGLE + "()")

        /**
         * Reads a pair of coordinates as people paste them from map apps, latitude first unless the letters say
         * otherwise; null if [text] is anything else, such as the name of a town.
         */
        fun parse(text: String): GeoSpot? {
            val t = text.trim().removePrefix("(").removeSuffix(")").trim()
            val angle = if (t.firstOrNull()?.isLetter() == true) LETTER_FIRST else LETTER_LAST
            val first = angle.matchAt(t, 0) ?: return null
            val rest = t.substring(first.range.last + 1).trimStart()
            val second = angle.matchEntire(rest.removePrefix(",").removePrefix(";").trim()) ?: return null
            val (a, aEast) = read(first) ?: return null
            val (b, bEast) = read(second) ?: return null
            if (aEast != null && aEast == bEast) return null                    // two latitudes, or two longitudes
            return if (aEast == true || bEast == false) of(b, a) else of(a, b)
        }

        /** The angle, and whether its letter makes it a longitude (true) or a latitude (false); null for no letter. */
        private fun read(m: MatchResult): Pair<Double, Boolean?>? {
            val (before, sign, degrees, minutes, seconds, after) = m.destructured
            fun number(s: String) = if (s.isEmpty()) 0.0 else s.replace(',', '.').toDouble()
            if (number(minutes) >= 60 || number(seconds) >= 60) return null
            val letter = (before + after).uppercase()
            val size = number(degrees) + number(minutes) / 60 + number(seconds) / 3600
            val negative = (sign.isNotEmpty() && sign != "+") != (letter == "S" || letter == "W")
            return (if (negative) -size else size) to if (letter.isEmpty()) null else letter == "E" || letter == "W"
        }
    }
}

/** A point on the flat map: see [GeoSpot.toMap]. */
data class MapSpot(val x: Double, val y: Double) {
    fun toGeo(): GeoSpot {
        val east = x - kotlin.math.floor(x)                                    // the map goes round
        return GeoSpot(Math.toDegrees(atan(sinh(PI * (1 - 2 * y.coerceIn(0.0, 1.0))))), east * 360 - 180)
    }
}

/** One square picture of the map: [x] and [y] count from the north-west corner, of 2^[zoom] each way. */
data class MapTile(val zoom: Int, val x: Int, val y: Int) {
    /** The tile one step out that has this one as a quarter of it. */
    val parent: MapTile? get() = if (zoom == 0) null else MapTile(zoom - 1, x shr 1, y shr 1)

    companion object {
        /**
         * The tiles that cover a view centred on [centre], [width] by [height] in units of one tile's side, each with
         * its place: how many sides right of and below the centre its corner is. Nearest the centre first.
         */
        fun covering(centre: MapSpot, zoom: Int, width: Double, height: Double): List<Pair<MapTile, Pair<Double, Double>>> {
            val across = 1 shl zoom
            val cx = centre.x * across
            val cy = centre.y * across
            val columns = kotlin.math.floor(cx - width / 2).toInt()..kotlin.math.floor(cx + width / 2).toInt()
            val rows = maxOf(0, kotlin.math.floor(cy - height / 2).toInt())..minOf(across - 1, kotlin.math.floor(cy + height / 2).toInt())
            return rows.flatMap { y -> columns.map { x -> MapTile(zoom, Math.floorMod(x, across), y) to (x - cx to y - cy) } }
                .sortedBy { (_, at) -> (at.first + 0.5) * (at.first + 0.5) + (at.second + 0.5) * (at.second + 0.5) }
        }
    }
}
