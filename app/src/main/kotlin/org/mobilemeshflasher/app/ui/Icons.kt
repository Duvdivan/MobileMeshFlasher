package org.mobilemeshflasher.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The app's icons: line drawings on a 24-unit grid, made for this app. */
object Icon {
    private fun lines(vararg paths: String, width: Float = 1.9f) = ImageVector.Builder("icon", 24.dp, 24.dp, 24f, 24f).apply {
        for (p in paths) addPath(PathParser().parsePathString(p).toNodes(), PathFillType.NonZero, stroke = SolidColor(Color.White),
            strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }.build()

    private fun solid(path: String) = ImageVector.Builder("icon", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(PathParser().parsePathString(path).toNodes(), PathFillType.NonZero, fill = SolidColor(Color.White))
    }.build()

    private fun circle(x: Float, y: Float, r: Float) = "M${x - r},$y a$r,$r 0 1,0 ${2 * r},0 a$r,$r 0 1,0 ${-2 * r},0"

    val Plug by lazy { lines("M9.5,2.5 h5 v5.5 h-5 z", "M8,8 h8 v4.5 a2,2 0 0,1 -2,2 h-4 a2,2 0 0,1 -2,-2 z", "M12,14.5 v2 a4,4 0 0,1 -4,4 H4.5") }
    val Chip by lazy { lines("M8,5.5 h8 a2.5,2.5 0 0,1 2.5,2.5 v8 a2.5,2.5 0 0,1 -2.5,2.5 h-8 a2.5,2.5 0 0,1 -2.5,-2.5 v-8 a2.5,2.5 0 0,1 2.5,-2.5 z", "M10,10 h4 v4 h-4 z", "M9.5,2.5 v3 M14.5,2.5 v3 M9.5,18.5 v3 M14.5,18.5 v3 M2.5,9.5 h3 M2.5,14.5 h3 M18.5,9.5 h3 M18.5,14.5 h3") }
    val File by lazy { lines("M13.5,3 H7.5 a2.5,2.5 0 0,0 -2.5,2.5 v13 a2.5,2.5 0 0,0 2.5,2.5 h9 a2.5,2.5 0 0,0 2.5,-2.5 V8.5 z", "M13.5,3 v5.5 h5.5") }
    val Zip by lazy { lines("M13.5,3 H7.5 a2.5,2.5 0 0,0 -2.5,2.5 v13 a2.5,2.5 0 0,0 2.5,2.5 h9 a2.5,2.5 0 0,0 2.5,-2.5 V8.5 z", "M13.5,3 v5.5 h5.5", "M9.5,3.5 v1.5 M9.5,8 v1.5 M9.5,12.5 v1.5") }
    val Bolt by lazy { solid("M13.2,2.2 L4.6,13.6 c-0.35,0.47 -0.02,1.1 0.55,1.1 H10.6 l-0.95,6.6 c-0.1,0.7 0.8,1.05 1.2,0.5 L19.4,10.4 c0.35,-0.47 0.02,-1.1 -0.55,-1.1 H13.4 l0.95,-6.6 c0.1,-0.7 -0.75,-1.05 -1.15,-0.5 z") }
    val Check by lazy { lines("M5,12.7 L9.7,17.3 L19,7.3", width = 2.4f) }
    val CheckRing by lazy { lines(circle(12f, 12f, 9f), "M8,12.4 L10.9,15.2 L16.2,9.4") }
    val Warning by lazy { lines("M10.6,4.4 L2.9,17.8 a1.6,1.6 0 0,0 1.4,2.4 h15.4 a1.6,1.6 0 0,0 1.4,-2.4 L13.4,4.4 a1.6,1.6 0 0,0 -2.8,0 z", "M12,9.5 v4.3", "M12,17 v0.01") }
    val Info by lazy { lines(circle(12f, 12f, 9f), "M12,11.2 v5", "M12,7.8 v0.01") }
    val Fault by lazy { lines(circle(12f, 12f, 9f), "M9,9 l6,6 M15,9 l-6,6") }
    val Down by lazy { lines("M6,9.5 l6,6 l6,-6") }
    val Right by lazy { lines("M9.5,6 l6,6 l-6,6") }
    val Back by lazy { lines("M19.5,12 H5", "M11,5.8 L4.8,12 L11,18.2") }
    val Close by lazy { lines("M6,6 l12,12 M18,6 l-12,12") }
    val Sliders by lazy { lines("M3.5,7.5 h8 M17.5,7.5 h3 M3.5,16.5 h3 M12.5,16.5 h8", circle(14.5f, 7.5f, 2.7f), circle(9.5f, 16.5f, 2.7f)) }
    val Terminal by lazy { lines("M5.5,4 h13 a2.5,2.5 0 0,1 2.5,2.5 v11 a2.5,2.5 0 0,1 -2.5,2.5 h-13 a2.5,2.5 0 0,1 -2.5,-2.5 v-11 a2.5,2.5 0 0,1 2.5,-2.5 z", "M7.3,9 l3,3 l-3,3 M12.8,15 h4") }
    val Search by lazy { lines(circle(10.8f, 10.8f, 6.8f), "M15.9,15.9 L20.5,20.5") }
    val Refresh by lazy { lines("M20,4.5 v5 h-5", "M19.6,9.5 a8,8 0 1,0 0.3,4.2") }
    val Copy by lazy { lines("M11,8.5 h7 a2.5,2.5 0 0,1 2.5,2.5 v7 a2.5,2.5 0 0,1 -2.5,2.5 h-7 a2.5,2.5 0 0,1 -2.5,-2.5 v-7 a2.5,2.5 0 0,1 2.5,-2.5 z", "M5.5,15.5 a2,2 0 0,1 -2,-2 V6 a2.5,2.5 0 0,1 2.5,-2.5 h7.5 a2,2 0 0,1 2,2") }
    val Share by lazy { lines(circle(17.8f, 5.2f, 2.6f), circle(6.2f, 12f, 2.6f), circle(17.8f, 18.8f, 2.6f), "M8.5,10.7 l7,-4.1 M8.5,13.3 l7,4.1") }
    val Bin by lazy { lines("M4,7 h16", "M9,7 V4.5 h6 V7", "M6.3,7 l0.9,12 a1.6,1.6 0 0,0 1.6,1.5 h6.4 a1.6,1.6 0 0,0 1.6,-1.5 l0.9,-12") }
    val Eraser by lazy { lines("M20,20 H9.2 L4.4,15.2 a2.2,2.2 0 0,1 0,-3.1 l7.7,-7.7 a2.2,2.2 0 0,1 3.1,0 l4.4,4.4 a2.2,2.2 0 0,1 0,3.1 L11.5,20", "M8.6,7.9 l7.5,7.5") }
    val Key by lazy { lines(circle(7.8f, 16f, 4.3f), "M10.9,12.9 L20,3.8", "M16.2,7.6 l3,3") }
    val Clock by lazy { lines(circle(12f, 12f, 9f), "M12,7 v5.2 l3.4,2") }
    val Waves by lazy { lines("M12,12 v0.01", "M8.6,15.4 a4.8,4.8 0 0,1 0,-6.8 M15.4,8.6 a4.8,4.8 0 0,1 0,6.8", "M5.6,18.4 a9,9 0 0,1 0,-12.8 M18.4,5.6 a9,9 0 0,1 0,12.8", width = 2f) }
    val Power by lazy { lines("M12,3.5 v8", "M7,6.6 a7.8,7.8 0 1,0 10,0") }
    val Folder by lazy { lines("M3.5,7 a2,2 0 0,1 2,-2 h3.8 l2.2,2.5 h7 a2,2 0 0,1 2,2 v7.5 a2,2 0 0,1 -2,2 h-13 a2,2 0 0,1 -2,-2 z") }
    val Save by lazy { lines("M12,4 v10.5 M7.6,10.4 l4.4,4.3 l4.4,-4.3", "M4.5,16.5 v1.5 a2,2 0 0,0 2,2 h11 a2,2 0 0,0 2,-2 v-1.5") }
    val Outside by lazy { lines("M14,4.5 h5.5 v5.5", "M19.5,4.5 l-8.5,8.5", "M18,14 v4 a2,2 0 0,1 -2,2 H6.5 a2,2 0 0,1 -2,-2 V8 a2,2 0 0,1 2,-2 h4") }
    val Plus by lazy { lines("M12,5 v14 M5,12 h14") }
    val Locate by lazy { lines(circle(12f, 12f, 6f), "M12,2.8 v3.2 M12,18 v3.2 M2.8,12 h3.2 M18,12 h3.2", "M12,12 v0.01", width = 2f) }
    val Minus by lazy { lines("M5,12 h14") }
    val Eye by lazy { lines("M2.8,12 C4.8,8.2 8.1,5.8 12,5.8 s7.2,2.4 9.2,6.2 c-2,3.8 -5.3,6.2 -9.2,6.2 s-7.2,-2.4 -9.2,-6.2 z", circle(12f, 12f, 2.8f)) }
    val Send by lazy { lines("M4,12.2 L20.2,4 L14.6,20.2 L11,13.3 z", "M11,13.3 L20.2,4") }
    val Pin by lazy { lines("M12,21 c-4,-3.6 -7,-7.2 -7,-11 a7,7 0 0,1 14,0 c0,3.8 -3,7.4 -7,11 z", circle(12f, 10f, 2.5f)) }
    val Lock by lazy { lines("M7.5,11 h9 a2,2 0 0,1 2,2 v5.5 a2,2 0 0,1 -2,2 h-9 a2,2 0 0,1 -2,-2 V13 a2,2 0 0,1 2,-2 z", "M8.2,11 V7.7 a3.8,3.8 0 0,1 7.6,0 V11") }
    val Mesh by lazy { lines(circle(5.5f, 6f, 2.3f), circle(18.5f, 8f, 2.3f), circle(8f, 18f, 2.3f), circle(17.5f, 18.5f, 1.8f), "M7.7,6.4 l8.5,1.3 M6,8.3 l1.4,7.5 M10.2,17.9 l5.5,0.4 M17,9.8 l-7.4,6.6") }
    val Battery by lazy { lines("M5,7.5 h11 a2,2 0 0,1 2,2 v5 a2,2 0 0,1 -2,2 H5 a2,2 0 0,1 -2,-2 v-5 a2,2 0 0,1 2,-2 z", "M21,10.8 v2.4", "M7,10.5 v3 M10.5,10.5 v3") }
    val Picture by lazy { lines("M5.5,4.5 h13 a2,2 0 0,1 2,2 v11 a2,2 0 0,1 -2,2 h-13 a2,2 0 0,1 -2,-2 v-11 a2,2 0 0,1 2,-2 z", circle(8.8f, 9.6f, 1.6f), "M4,17 l4.8,-4.3 l3.2,2.8 l3.4,-3.6 l4.8,4.6") }
    val Drive by lazy { lines("M8.5,9 h7 v9.5 a2.5,2.5 0 0,1 -2.5,2.5 h-2 a2.5,2.5 0 0,1 -2.5,-2.5 z", "M9.8,9 V3.5 h4.4 V9") }
    val Wifi by lazy { lines("M12,18.6 v0.01", "M8.3,14.8 a5.3,5.3 0 0,1 7.4,0", "M5.2,11.6 a9.7,9.7 0 0,1 13.6,0", "M2.6,8.4 a13.4,13.4 0 0,1 18.8,0", width = 2f) }
    val Cloud by lazy { lines("M7.4,18.5 h9.6 a4,4 0 0,0 0.7,-7.95 a5.9,5.9 0 0,0 -11.3,-0.9 a4.45,4.45 0 0,0 1,8.85 z", "M12,16 v-4.6 M10,13.2 l2,-2 l2,2") }
    val Bell by lazy { lines("M5.8,16.8 h12.4 c-1.3,-1.6 -1.9,-3 -1.9,-6.3 a4.3,4.3 0 0,0 -8.6,0 c0,3.3 -0.6,4.7 -1.9,6.3 z", "M12,6 V4.2", "M10.2,19.8 a2.1,2.1 0 0,0 3.6,0") }
    val Stop by lazy { solid("M8.5,6.5 h7 a2,2 0 0,1 2,2 v7 a2,2 0 0,1 -2,2 h-7 a2,2 0 0,1 -2,-2 v-7 a2,2 0 0,1 2,-2 z") }
    val Question by lazy { lines(circle(12f, 12f, 9f), "M9.6,9.4 a2.5,2.5 0 1,1 3.6,2.4 c-0.8,0.45 -1.2,0.9 -1.2,1.9", "M12,16.8 v0.01") }
    val Phone by lazy { lines("M8.5,2.8 h7 a2,2 0 0,1 2,2 v14.4 a2,2 0 0,1 -2,2 h-7 a2,2 0 0,1 -2,-2 V4.8 a2,2 0 0,1 2,-2 z", "M11,18.2 h2") }
}
