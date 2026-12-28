package org.mobilemeshflasher.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.map.FoundPlace
import org.mobilemeshflasher.app.map.OpenStreetMap
import org.mobilemeshflasher.app.map.WhereNow
import org.mobilemeshflasher.core.GeoSpot
import org.mobilemeshflasher.core.MapSpot
import org.mobilemeshflasher.core.MapTile
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Where the map is looking: its middle, on the flat map, and how far in. At zoom 0 the world is 256 dp wide, and each step doubles it. */
private class View(x: Double, y: Double, zoom: Double) {
    var x by mutableDoubleStateOf(x)
    var y by mutableDoubleStateOf(y)
    var zoom by mutableDoubleStateOf(zoom)
    val spot: GeoSpot get() = MapSpot(x, y).toGeo()

    /** The width of the world in pixels. */
    fun world(density: Float) = 256.0 * density * 2.0.pow(zoom)

    fun shift(pixels: Offset, density: Float) {
        x = (x - pixels.x / world(density)).let { it - floor(it) }
        y = (y - pixels.y / world(density)).coerceIn(0.0, 1.0)
    }

    /** Zooms by [factor] about a point [from] the middle, which stays where it is on the screen. */
    fun scale(factor: Float, from: Offset, density: Float) {
        val before = world(density)
        zoom = (zoom + ln(factor.toDouble()) / ln(2.0)).coerceIn(LEAST, MOST)
        val after = world(density)
        x += from.x / before - from.x / after
        y = (y + from.y / before - from.y / after).coerceIn(0.0, 1.0)
    }

    companion object {
        const val LEAST = 1.5
        const val MOST = 20.0
        val Saver = listSaver<View, Double>({ listOf(it.x, it.y, it.zoom) }, { View(it[0], it[1], it[2]) })
        fun of(spot: GeoSpot, zoom: Double) = spot.toMap().let { View(it.x, it.y, zoom) }

        /** With nothing else to go by: the part of the world the phone's clock is set for. */
        fun somewhere(): View = of(GeoSpot(30.0, (java.util.TimeZone.getDefault().rawOffset / 3_600_000.0 * 15).coerceIn(-180.0, 180.0)), 2.2)
    }
}

/**
 * Picks a place by moving the map under a pin that stays in the middle, which is more exact than a fingertip. [now] is
 * where the node is set to be, if it has been given a place.
 */
@Composable
fun MapScreen(map: OpenStreetMap, now: GeoSpot?, onCredit: () -> Unit, onPick: (GeoSpot) -> Unit, onBack: () -> Unit) {
    val view = rememberSaveable(saver = View.Saver) { now?.let { View.of(it, 16.0) } ?: map.last?.let { (spot, zoom) -> View.of(spot, zoom) } ?: View.somewhere() }
    DisposableEffect(Unit) { onDispose { map.last = view.spot to view.zoom } }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    var moving by remember { mutableStateOf<Job?>(null) }
    fun move(work: suspend () -> Unit) { moving?.cancel(); moving = scope.launch { work() } }

    // where the phone is: looked up when the button is tapped, and at no other time
    val context = LocalContext.current
    val where = remember { WhereNow(context) }
    var looking by remember { mutableStateOf<Job?>(null) }
    /** What came of looking, and whether that is bad news. It goes once the map is moved by hand. */
    var found by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    fun byHand() { found = null; looking?.cancel(); looking = null }
    fun look() {
        found = null
        if (!where.switchedOn) { found = "Location is switched off on this phone." to true; return }
        looking?.cancel()
        looking = scope.launch {
            var any = false
            where.look().collect { fix ->
                any = true
                moving?.cancel()
                fix.spot.toMap().let { view.x = it.x; view.y = it.y }
                view.zoom = if (fix.metres > 400) 13.5 else maxOf(view.zoom, 17.0)
                found = (if (fix.metres > 400) "Android gave only a rough place, to within about ${if (fix.metres >= 1000) "${(fix.metres + 500) / 1000} km" else "${fix.metres} m"}. Move the map to the spot."
                    else "This is where you are, to within about ${fix.metres} m. Move the map to correct it.") to (fix.metres > 400)
            }
            if (!any) found = "The phone could not find out where it is. Try again outdoors, or near a window." to true
            looking = null
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (answers.values.any { it }) look() else found = "Android does not let the app know where you are, so nothing was looked up. You can allow it in the phone's settings for this app." to true
    }

    fun zoomBy(steps: Float, from: Offset = Offset.Zero) = move {
        var done = 0f
        animate(0f, steps, animationSpec = tween(220)) { v, _ -> view.scale(2f.pow(v - done), from, density); done = v }
    }

    val top: @Composable () -> Unit = {
        TopBar("Pick a place", onBack, "Move the map so that the pin is on the spot")
        Finder(map) { spot, zoom ->
            byHand()
            moving?.cancel()
            spot.toMap().let { view.x = it.x; view.y = it.y }
            view.zoom = zoom ?: maxOf(view.zoom, 16.0)
        }
    }
    val chart: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier) {
            Tiles(map, view, now, Modifier.fillMaxSize().tag("map")
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { at ->
                            byHand()
                            val by = Offset(size.width / 2f, size.height / 2f) - at
                            move { var done = 0f; animate(0f, 1f, animationSpec = tween(260)) { v, _ -> view.shift(by * (v - done), density); done = v } }
                        },
                        onDoubleTap = { at -> zoomBy(1f, at - Offset(size.width / 2f, size.height / 2f)) },
                    )
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val velocity = VelocityTracker()
                        val first = awaitFirstDown(requireUnconsumed = false)
                        moving?.cancel()
                        velocity.addPosition(first.uptimeMillis, first.position)
                        var path = Offset.Zero
                        var going = false
                        var pinched = false
                        do {
                            val event = awaitPointerEvent()
                            val pan = event.calculatePan()
                            val zoom = event.calculateZoom()
                            path += pan
                            if (event.changes.count { it.pressed } > 1) pinched = true
                            if (!going && (hypot(path.x, path.y) > viewConfiguration.touchSlop || pinched)) { going = true; byHand() }
                            if (going) {
                                view.shift(pan, density)
                                if (zoom != 1f) view.scale(zoom, event.calculateCentroid() - Offset(size.width / 2f, size.height / 2f), density)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            event.changes.firstOrNull { it.id == first.id }?.let { velocity.addPosition(it.uptimeMillis, it.position) }
                        } while (event.changes.any { it.pressed })
                        // a flick sends the map on a little
                        val v = velocity.calculateVelocity()
                        val speed = hypot(v.x, v.y)
                        if (going && !pinched && speed > 300) move {
                            var done = 0f
                            AnimationState(0f, speed.coerceAtMost(9000f)).animateDecay(exponentialDecay(1.6f)) { view.shift(Offset(v.x, v.y) * ((value - done) / speed), density); done = value }
                        }
                    }
                })
            Column(Modifier.align(Alignment.CenterEnd).padding(10.dp), Arrangement.spacedBy(8.dp)) {
                MapButton {
                    if (looking != null) Box(Modifier.size(48.dp).clickable(onClickLabel = "Stop looking") { byHand() }, Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), Ink.Blue, 2.4.dp) }
                    else IconTap(Icon.Locate, "Where I am now", Ink.Blue, modifier = Modifier.tag("whereNow")) { if (where.allowed) look() else ask.launch(WhereNow.PERMISSIONS) }
                }
                for ((image, says, steps) in listOf(Triple(Icon.Plus, "Zoom in", 1f), Triple(Icon.Minus, "Zoom out", -1f))) MapButton { IconTap(image, says, Ink.White) { zoomBy(steps) } }
            }
            Text(OpenStreetMap.CREDIT, Modifier.align(Alignment.BottomEnd).background(Ink.Card.copy(alpha = 0.8f)).clickable(onClickLabel = "Open OpenStreetMap's copyright page", onClick = onCredit).padding(horizontal = 8.dp, vertical = 4.dp),
                color = Ink.Text, style = MaterialTheme.typography.labelSmall)
        }
    }
    val answer: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().background(Ink.Card).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
            val spot = view.spot
            Column(Modifier.page, Arrangement.spacedBy(10.dp)) {
                Fact("Pin is at", "${spot.latText}, ${spot.lonText}")
                if (looking != null && found == null) Small("Finding out where you are…", modifier = Modifier.tag("whereNote"))
                found?.let { (text, bad) -> Small(text, if (bad) Ink.Amber else Ink.Green, Modifier.tag("whereNote")) }
                if (found == null && view.zoom < CLOSE) Small("Zoom in further for the exact spot.", Ink.Amber)
                MainButton("Use this place", Modifier.fillMaxWidth().tag("usePlace"), Icon.Pin) { onPick(spot) }
            }
        }
    }
    // on a phone held sideways the rest goes beside the map, which would have no height left
    if (LocalConfiguration.current.screenHeightDp < 500) Row(Modifier.fillMaxSize().background(Ink.Bottom)) {
        chart(Modifier.weight(1.35f).fillMaxHeight())
        Column(Modifier.weight(1f).fillMaxHeight().background(Ink.Card).displayCutoutPadding().imePadding()) {
            top()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.Bottom) { answer() }
        }
    } else Column(Modifier.fillMaxSize().background(Ink.Bottom).imePadding()) {
        top()
        chart(Modifier.weight(1f).fillMaxWidth())
        answer()
    }
}

/** A button that lies on the map. */
@Composable
private fun MapButton(content: @Composable () -> Unit) =
    Box(Modifier.clip(RoundedCornerShape(12.dp)).background(Ink.Card.copy(alpha = 0.92f)).border(1.dp, Ink.LineStrong, RoundedCornerShape(12.dp))) { content() }

/** Below this zoom a finger's width on the map is more than a street. */
private const val CLOSE = 14.0

/** A box to type a place or coordinates in, and what was found. */
@Composable
private fun Finder(map: OpenStreetMap, onGo: (GeoSpot, zoom: Double?) -> Unit) {
    val scope = rememberCoroutineScope()
    val keys = LocalSoftwareKeyboardController.current
    var words by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<FoundPlace>?>(null) }
    var trouble by remember { mutableStateOf<String?>(null) }

    fun look() {
        if (words.isBlank() || busy) return
        keys?.hide()                     // the focus stays: given up, a real keyboard's Enter would go on to press the Back button
        found = null; trouble = null
        GeoSpot.parse(words)?.let { onGo(it, null); return }
        busy = true
        scope.launch {
            try {
                val places = map.search(words.trim())
                if (places.size == 1) onGo(places[0].spot, places[0].zoom) else found = places
                if (places.isEmpty()) trouble = "Nothing by that name was found."
            } catch (_: IOException) {
                trouble = "The search needs the internet, and could not be reached."
            } catch (_: org.json.JSONException) {
                trouble = "The search service gave an answer the app does not understand."
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxWidth().background(Ink.Top).padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
        Entry(words, { words = it; trouble = null }, Modifier.tag("findPlace"), hint = "Town, address or coordinates", problem = trouble,
            keyboard = KeyboardOptions(KeyboardCapitalization.Words, false, imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { look() }),
            leading = { Glyph(Icon.Search, Ink.Muted, 18.dp) },
            trailing = { if (busy) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), Ink.Blue, 2.2.dp) else if (words.isNotEmpty()) IconTap(Icon.Right, "Find it", Ink.Blue) { look() } })
        found?.let { places ->
            Column(Modifier.padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Ink.Card)) {
                places.forEachIndexed { i, p ->
                    if (i > 0) HorizontalDivider(color = Ink.Line)
                    Text(p.name, Modifier.fillMaxWidth().clickable { found = null; onGo(p.spot, p.zoom) }.padding(horizontal = 14.dp, vertical = 11.dp), color = Ink.White, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun Tiles(map: OpenStreetMap, view: View, now: GeoSpot?, modifier: Modifier) = BoxWithConstraints(modifier.background(Color(0xFFD9DEE5)).clipToBounds().semantics { contentDescription = "Map" }) {
    val density = LocalDensity.current.density
    val arrived by map.arrived.collectAsStateWithLifecycle()
    var offline by remember { mutableStateOf(false) }
    val level = view.zoom.roundToInt().coerceIn(0, OpenStreetMap.DEEPEST)
    val side = 256 * density * 2f.pow((view.zoom - level).toFloat())                          // of one square, in pixels
    val across = constraints.maxWidth / side.toDouble()
    val down = constraints.maxHeight / side.toDouble()
    val wanted = MapTile.covering(MapSpot(view.x, view.y), level, across, down)

    // fetch what is in view, once the map has all but come to rest
    val names = wanted.map { it.first }.toSet()
    LaunchedEffect(names) {
        delay(90)
        while (true) {
            val results = coroutineScope { wanted.map { (tile, _) -> async { map.load(tile) } }.awaitAll() }
            offline = results.isNotEmpty() && results.none { it }
            if (results.all { it }) return@LaunchedEffect
            delay(6000)                                                                       // no signal, perhaps: try again while the map stays open
        }
    }

    Canvas(Modifier.fillMaxSize()) {
        @Suppress("UNUSED_EXPRESSION") arrived
        for ((tile, at) in wanted) {
            val left = floor(size.width / 2 + at.first * side).toInt()
            val top = floor(size.height / 2 + at.second * side).toInt()
            val place = IntOffset(left, top)
            val box = IntSize(ceil(side).toInt() + 1, ceil(side).toInt() + 1)
            val picture = map.picture(tile)
            if (picture != null) drawImage(picture, dstOffset = place, dstSize = box, filterQuality = FilterQuality.Medium) else enlarged(map, tile, place, box)
        }
        now?.toMap()?.let { m ->
            val world = view.world(density)
            var dx = m.x - view.x
            if (dx > 0.5) dx -= 1 else if (dx < -0.5) dx += 1
            val at = Offset((size.width / 2 + dx * world).toFloat(), (size.height / 2 + (m.y - view.y) * world).toFloat())
            drawCircle(Color.White, 9.dp.toPx(), at); drawCircle(Color(0xFF2563EB), 6.5.dp.toPx(), at)
        }
        pin()
    }
    AnimatedVisibility(offline, Modifier.align(Alignment.TopCenter).padding(12.dp), enter = fadeIn(), exit = fadeOut()) {
        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Ink.Card).padding(12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Glyph(Icon.Warning, Ink.Amber, 18.dp)
            Small("No map: the phone seems to be offline. Coordinates can still be typed above.", Ink.Text, Modifier.tag("offline"))
        }
    }
}

/** Fills in for a square that has yet to arrive with the part of a coarser one that covers it. */
private fun DrawScope.enlarged(map: OpenStreetMap, tile: MapTile, place: IntOffset, box: IntSize) {
    var above = tile.parent
    var steps = 1
    while (above != null && steps <= 5) {
        val picture = map.picture(above)
        if (picture != null) {
            val part = picture.width shr steps
            val within = (1 shl steps) - 1
            drawImage(picture, IntOffset((tile.x and within) * part, (tile.y and within) * part), IntSize(part, part), place, box, filterQuality = FilterQuality.Low)
            return
        }
        above = above.parent
        steps++
    }
}

/** The pin, its point on the middle of the map. */
private fun DrawScope.pin() {
    val tip = center
    val r = 13.dp.toPx()
    val head = Offset(tip.x, tip.y - 34.dp.toPx())
    val body = Path().apply {
        moveTo(tip.x, tip.y)
        cubicTo(tip.x - r * 0.35f, tip.y - r * 0.9f, head.x - r, head.y + r * 0.9f, head.x - r, head.y)
        arcTo(Rect(head, r), 180f, 180f, false)
        cubicTo(head.x + r, head.y + r * 0.9f, tip.x + r * 0.35f, tip.y - r * 0.9f, tip.x, tip.y)
        close()
    }
    drawOval(Color.Black.copy(alpha = 0.28f), Offset(tip.x - 7.dp.toPx(), tip.y - 2.5.dp.toPx()), Size(14.dp.toPx(), 5.dp.toPx()))
    drawPath(body, Color(0xFFE11D48))
    drawPath(body, Color.White, style = Stroke(1.8.dp.toPx()))
    drawCircle(Color.White, 5.dp.toPx(), head)
}
