package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The places here are public landmarks. */
class GeoSpotTest {
    private fun same(lat: Double, lon: Double, text: String) {
        val spot = assertNotNull(GeoSpot.parse(text), text)
        assertEquals(lat, spot.lat, 0.00001, text)
        assertEquals(lon, spot.lon, 0.00001, text)
    }

    @Test fun `coordinates are read as map apps give them`() {
        for (text in listOf("48.85837, 2.29448", "48.85837,2.29448", "48.85837 2.29448", " (48.85837, 2.29448) ", "48.85837° N, 2.29448° E", "48.85837N 2.29448E", "N48.85837 E2.29448",
            "2.29448 E, 48.85837 N", "+48.85837, +2.29448", "48.85837; 2.29448")) same(48.85837, 2.29448, text)
        same(-33.85678, 151.21530, "-33.85678, 151.21530")
        same(-33.85678, 151.21530, "33.85678 S 151.21530 E")
        same(40.68925, -74.04450, "40.68925, −74.04450")                       // a real minus sign, as web pages use
        same(40.689247, -74.044502, """40°41'21.3"N 74°02'40.2"W""")
        same(40.689247, -74.044502, """40° 41′ 21.29″ N, 74° 2′ 40.21″ W""")
        same(40.68925, -74.04450, "40°41.355'N 74°02.67'W")
    }

    @Test fun `anything else is a place to search for`() {
        for (text in listOf("", "Paris", "10 Main Street", "48.85837", "91.0, 10.0", "10.0, 181.0", "48N 49N", "2E 3E", "40°61'00\"N 74°02'40\"W", "12, 34, 56", "Route 66, Exit 5")) assertNull(GeoSpot.parse(text), text)
    }

    @Test fun `a place keeps its position on the way to the flat map and back`() {
        for (lat in listOf(-85.0, -33.85678, 0.0, 48.85837, 84.9)) for (lon in listOf(-180.0, -74.0445, 0.0, 151.2153, 179.99999)) {
            val back = GeoSpot(lat, lon).toMap().toGeo()
            assertEquals(lat, back.lat, 1e-9); assertEquals(lon, back.lon, 1e-9)
        }
        val middle = GeoSpot(0.0, 0.0).toMap()
        assertEquals(0.5, middle.x, 1e-12); assertEquals(0.5, middle.y, 1e-12)
        assertEquals("-33.85678", GeoSpot(-33.856784, 151.2).latText)
    }

    @Test fun `the tiles asked for are the ones the place is on`() {
        // the numbers OpenStreetMap's own wiki formula gives for these places
        fun tileAt(lat: Double, lon: Double, zoom: Int) = MapTile.covering(GeoSpot(lat, lon).toMap(), zoom, 0.0, 0.0).single().first
        assertEquals(MapTile(17, 66371, 45091), tileAt(48.85837, 2.29448, 17))
        assertEquals(MapTile(10, 942, 614), tileAt(-33.85678, 151.21530, 10))
        assertEquals(MapTile(0, 0, 0), tileAt(10.0, 10.0, 0))
        val view = MapTile.covering(GeoSpot(48.85837, 2.29448).toMap(), 17, 3.0, 5.0)
        assertTrue(view.size in 15..24); assertEquals(MapTile(17, 66371, 45091), view.first().first)
        // round the back of the world, and never above its top
        val edge = MapTile.covering(GeoSpot(84.0, 179.9).toMap(), 3, 3.0, 5.0).map { it.first }
        assertTrue(edge.any { it.x == 0 } && edge.any { it.x == 7 } && edge.all { it.y in 0..7 })
        assertEquals(MapTile(16, 33185, 22545), MapTile(17, 66371, 45091).parent); assertNull(MapTile(0, 0, 0).parent)
    }
}
