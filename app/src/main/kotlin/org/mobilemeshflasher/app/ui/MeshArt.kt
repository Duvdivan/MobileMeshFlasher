package org.mobilemeshflasher.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.random.Random

/** A small made-up mesh network: radios scattered over an area, each linked to those near it. */
private class MeshGraph(seed: Int, columns: Int, rows: Int) {
    /** Where a node is, as a share of the width and height, and when it lights up as progress goes from 0 to 1. */
    class Node(val x: Float, val y: Float, val at: Float, val size: Float)
    class Link(val a: Node, val b: Node, val phase: Float)

    val nodes: List<Node>
    val links: List<Link>

    init {
        val random = Random(seed)
        val placed = mutableListOf<Node>()
        for (c in 0 until columns) for (r in 0 until rows) {
            val x = (c + 0.5f + (random.nextFloat() - 0.5f) * 0.72f) / columns
            val y = (r + 0.5f + (random.nextFloat() - 0.5f) * 0.72f) / rows
            // left to right, with neighbours a little out of step, so progress spreads like a flood through a mesh
            placed += Node(x, y, (x * 0.86f + random.nextFloat() * 0.14f).coerceIn(0.01f, 0.985f), 0.8f + random.nextFloat() * 0.7f)
        }
        nodes = placed
        val joined = mutableListOf<Link>()
        for (n in nodes) {
            nodes.filter { it !== n }.sortedBy { hypot((it.x - n.x) * columns, (it.y - n.y) * rows) }.take(3).forEach { m ->
                if (joined.none { (it.a === n && it.b === m) || (it.a === m && it.b === n) }) {
                    joined += if (n.at <= m.at) Link(n, m, random.nextFloat()) else Link(m, n, random.nextFloat())
                }
            }
        }
        links = joined
    }
}

private fun DrawScope.at(n: MeshGraph.Node) = Offset(n.x * size.width, n.y * size.height)

/** The faint network behind the title. */
@Composable
fun MeshBackdrop(modifier: Modifier = Modifier) {
    val graph = remember { MeshGraph(seed = 11, columns = 9, rows = 4) }
    Canvas(modifier) {
        for (l in graph.links) drawLine(Ink.Blue.copy(alpha = 0.10f), at(l.a), at(l.b), 1.dp.toPx())
        for (n in graph.nodes) drawCircle(Ink.Blue.copy(alpha = 0.22f), 1.7.dp.toPx() * n.size, at(n))
    }
}

/**
 * Progress shown as a network coming alive: radios light up from left to right as [progress] goes from 0 to
 * 1, and packets run along the links between the lit ones while [busy]. [tone] is the colour of a lit radio.
 */
@Composable
fun MeshProgress(progress: Float, tone: Color, busy: Boolean, modifier: Modifier = Modifier) {
    val graph = remember { MeshGraph(seed = 29, columns = 10, rows = 6) }
    val reached by animateFloatAsState(progress, tween(500, easing = LinearEasing), label = "reached")
    val colour by animateColorAsState(tone, tween(600), label = "tone")
    val clock = rememberInfiniteTransition(label = "packets")
    val time by clock.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "time")
    Canvas(modifier) {
        val dim = Ink.LineStrong
        /** 0 when unlit, 1 when lit, in between for the moment it lights up. All are lit when the whole is done. */
        fun lit(n: MeshGraph.Node) = ((reached * 1.035f - n.at) / 0.035f).coerceIn(0f, 1f)
        for (l in graph.links) {
            val on = lit(l.b)
            drawLine(lerp(dim.copy(alpha = 0.35f), colour.copy(alpha = 0.55f), on), at(l.a), at(l.b), 1.2.dp.toPx())
        }
        if (busy) for (l in graph.links) {
            // a packet runs along each lit link in turn, and more often at the edge of what is lit
            if (lit(l.b) <= 0f) continue
            val t = (time + l.phase) % 1f
            if (t > 0.45f) continue
            val f = t / 0.45f
            val from = at(l.a); val to = at(l.b)
            drawCircle(Ink.White.copy(alpha = 0.9f * (1 - (f - 0.5f) * (f - 0.5f) * 3.2f)), 1.5.dp.toPx(), Offset(from.x + (to.x - from.x) * f, from.y + (to.y - from.y) * f))
        }
        for (n in graph.nodes) {
            val on = lit(n)
            val fresh = if (busy && on > 0f) (1f - ((reached - n.at) / 0.12f)).coerceIn(0f, 1f) else 0f
            val r = 2.4.dp.toPx() * n.size
            if (on > 0f) {
                val glow = r * (3.6f + 3.4f * fresh)
                drawCircle(Brush.radialGradient(listOf(colour.copy(alpha = 0.34f * on), Color.Transparent), at(n), glow), glow, at(n))
            }
            drawCircle(lerp(dim, colour, on), r * (1f + 0.35f * fresh), at(n))
        }
    }
}
