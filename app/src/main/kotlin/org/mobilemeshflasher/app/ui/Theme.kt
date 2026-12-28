package org.mobilemeshflasher.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.mobilemeshflasher.app.R

/** The colours, after meshcore.io: near-black greys, white for what matters, blue for what can be tapped. */
object Ink {
    val Top = Color(0xFF0D1526)
    val Bottom = Color(0xFF070B14)
    val Card = Color(0xFF111827)
    val Raised = Color(0xFF1B2536)
    val Line = Color(0xFF232E41)
    val LineStrong = Color(0xFF3A475C)
    val White = Color(0xFFF9FAFB)
    val Text = Color(0xFFE5E9F0)
    val Muted = Color(0xFF9CA8BA)
    val Blue = Color(0xFF60A5FA)
    val Green = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Red = Color(0xFFF87171)
}

private val inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_semibold, FontWeight.SemiBold), Font(R.font.inter_bold, FontWeight.Bold),
)

/** The typeface of the title and of large figures. */
@OptIn(ExperimentalTextApi::class)
val Oxanium = FontFamily(Font(R.font.oxanium, FontWeight.ExtraBold, variationSettings = FontVariation.Settings(FontVariation.weight(800))))

private fun type(size: Double, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = inter, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp)

private val typography = Typography(
    headlineSmall = type(22.0, 28, FontWeight.Bold),
    titleLarge = type(20.0, 26, FontWeight.Bold),
    titleMedium = type(16.5, 22, FontWeight.SemiBold),
    titleSmall = type(14.5, 20, FontWeight.SemiBold),
    bodyLarge = type(15.0, 21),
    bodyMedium = type(14.0, 20),
    bodySmall = type(12.5, 17),
    labelLarge = type(15.0, 20, FontWeight.SemiBold),
    labelMedium = type(12.5, 16, FontWeight.SemiBold),
    labelSmall = type(11.5, 14, FontWeight.SemiBold),
)

val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = 0.sp)

private val colours = darkColorScheme(
    primary = Ink.Blue, onPrimary = Ink.Bottom, primaryContainer = Color(0xFF1E3A5F), onPrimaryContainer = Ink.White,
    secondary = Ink.Muted, onSecondary = Ink.Bottom, secondaryContainer = Ink.Raised, onSecondaryContainer = Ink.White,
    tertiary = Ink.Green, onTertiary = Ink.Bottom,
    background = Ink.Bottom, onBackground = Ink.Text, surface = Ink.Card, onSurface = Ink.Text,
    surfaceVariant = Ink.Raised, onSurfaceVariant = Ink.Muted,
    surfaceContainerLowest = Ink.Bottom, surfaceContainerLow = Ink.Card, surfaceContainer = Ink.Card,
    surfaceContainerHigh = Color(0xFF172032), surfaceContainerHighest = Ink.Raised,
    outline = Ink.LineStrong, outlineVariant = Ink.Line, error = Ink.Red, onError = Ink.Bottom,
)

@Composable
fun FlasherTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colours, typography = typography, content = content)
