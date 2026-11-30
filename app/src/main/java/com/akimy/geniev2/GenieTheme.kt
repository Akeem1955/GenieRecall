package com.akimy.geniev2

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val GenieInk = Color(0xFF102C25)
internal val GenieMoss = Color(0xFF235846)
internal val GenieLime = Color(0xFFD9EF9F)
internal val GenieHeroText = Color(0xFFF6F9E9)
internal val GenieSerif = FontFamily(Font(R.font.instrument_serif))

private val GenieSans = FontFamily(Font(R.font.dm_sans))
private val shape = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

private val light = lightColorScheme(
    primary = Color(0xFF225742), onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAD2), onPrimaryContainer = Color(0xFF153428),
    secondary = Color(0xFF4F5D3B), secondaryContainer = Color(0xFFE4EDCF), onSecondaryContainer = GenieInk,
    background = Color(0xFFF4F5EC), onBackground = Color(0xFF152921),
    surface = Color(0xFFFCFDF6), onSurface = Color(0xFF152921),
    surfaceVariant = Color(0xFFE8EBE0), onSurfaceVariant = Color(0xFF48594F),
    surfaceContainer = Color(0xFFEEF1E6), surfaceContainerHigh = Color(0xFFF0F2E8),
    outline = Color(0xFF6D7D70), outlineVariant = Color(0xFFD5DDD0)
)
private val dark = darkColorScheme(
    primary = Color(0xFFB9DEA0), onPrimary = GenieInk,
    primaryContainer = Color(0xFF264B3A), onPrimaryContainer = Color(0xFFDDF2CC),
    secondary = Color(0xFFCADCB3), secondaryContainer = Color(0xFF36452D), onSecondaryContainer = Color(0xFFEDF6DD),
    background = Color(0xFF121D17), onBackground = Color(0xFFF1F6E9),
    surface = Color(0xFF1A2920), onSurface = Color(0xFFF1F6E9),
    surfaceVariant = Color(0xFF314237), onSurfaceVariant = Color(0xFFBCCCBF),
    surfaceContainer = Color(0xFF223329), surfaceContainerHigh = Color(0xFF293A2F),
    outline = Color(0xFF8D9C8F), outlineVariant = Color(0xFF485D50)
)

@Composable
internal fun GenieTheme(content: @Composable () -> Unit) {
    val base = Typography()
    val type = Typography(
        displayLarge = TextStyle(fontFamily = GenieSerif, fontSize = 56.sp, lineHeight = 56.sp),
        headlineLarge = TextStyle(fontFamily = GenieSerif, fontSize = 44.sp, lineHeight = 46.sp),
        headlineMedium = TextStyle(fontFamily = GenieSerif, fontSize = 36.sp, lineHeight = 39.sp),
        headlineSmall = base.headlineSmall.copy(fontFamily = GenieSans, fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontFamily = GenieSans, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontFamily = GenieSans, fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.copy(fontFamily = GenieSans, lineHeight = 24.sp),
        bodyMedium = base.bodyMedium.copy(fontFamily = GenieSans, lineHeight = 21.sp),
        bodySmall = base.bodySmall.copy(fontFamily = GenieSans),
        labelLarge = base.labelLarge.copy(fontFamily = GenieSans, fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontFamily = GenieSans, fontWeight = FontWeight.Medium)
    )
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, typography = type, shapes = shape, content = content)
}

internal enum class Glyph { HOME, RECALL, MEDIA, HISTORY, SHIELD, SETTINGS, NEXT, WAND, MIC, CAPTIONS, FOLDER, MORE, PLAY, PAUSE, AUDIO, FIT }

@Composable
internal fun GenieGlyph(glyph: Glyph, modifier: Modifier = Modifier, color: Color = LocalContentColor.current, size: Dp = 24.dp) {
    Canvas(modifier.size(size)) {
        val unit = this.size.minDimension / 24f
        val stroke = 1.8f * unit
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(color, point(x1, y1), point(x2, y2), stroke, StrokeCap.Round)
        }
        fun path(vararg coords: Float, close: Boolean = false) {
            val p = Path().apply {
                moveTo(coords[0] * unit, coords[1] * unit)
                for (index in 2 until coords.size step 2) lineTo(coords[index] * unit, coords[index + 1] * unit)
                if (close) close()
            }
            drawPath(p, color, style = Stroke(width = stroke, cap = StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        fun box(x: Float, y: Float, w: Float, h: Float, corner: Float) {
            drawRoundRect(color, point(x, y), Size(w * unit, h * unit),
                androidx.compose.ui.geometry.CornerRadius(corner * unit), style = Stroke(stroke))
        }
        when (glyph) {
            Glyph.HOME -> path(3f, 10f, 12f, 3f, 21f, 10f, 21f, 20f, 15f, 20f, 15f, 14f, 9f, 14f, 9f, 20f, 3f, 20f, close = true)
            Glyph.RECALL -> {
                drawCircle(color, 6.6f * unit, point(10f, 10f), style = Stroke(stroke))
                line(15f, 15f, 21f, 21f)
                line(10f, 7f, 10f, 13f)
                line(7f, 10f, 13f, 10f)
            }
            Glyph.MEDIA -> listOf(7f, 13f, 19f, 13f, 7f).forEachIndexed { i, h ->
                val x = 4f + 4f * i
                line(x, (24f - h) / 2, x, (24f + h) / 2)
            }
            Glyph.HISTORY -> {
                box(5f, 3f, 14f, 18f, 3f)
                line(9f, 8f, 15f, 8f)
                line(9f, 12f, 15f, 12f)
                line(9f, 16f, 13f, 16f)
            }
            Glyph.SHIELD -> {
                path(12f, 3f, 20f, 6f, 19f, 14f, 16f, 18f, 12f, 21f, 8f, 18f, 5f, 14f, 4f, 6f, close = true)
                path(8f, 12f, 11f, 15f, 16f, 10f)
            }
            Glyph.SETTINGS -> {
                line(4f, 7f, 20f, 7f)
                line(4f, 17f, 20f, 17f)
                drawCircle(color, 2.5f * unit, point(9f, 7f))
                drawCircle(color, 2.5f * unit, point(15f, 17f))
            }
            Glyph.NEXT -> {
                line(5f, 12f, 19f, 12f)
                path(13f, 6f, 19f, 12f, 13f, 18f)
            }
            Glyph.WAND -> {
                path(12f, 2f, 14.7f, 9.3f, 22f, 12f, 14.7f, 14.7f, 12f, 22f, 9.3f, 14.7f, 2f, 12f, 9.3f, 9.3f, close = true)
            }
            Glyph.MIC -> {
                box(9f, 3f, 6f, 11f, 3f)
                drawArc(color, 0f, 180f, false, point(6f, 6f), Size(12f * unit, 12f * unit),
                    style = Stroke(width = stroke, cap = StrokeCap.Round))
                line(12f, 18f, 12f, 22f)
            }
            Glyph.CAPTIONS -> {
                box(3f, 5f, 18f, 14f, 3f)
                line(7f, 11f, 10f, 11f)
                line(13f, 11f, 17f, 11f)
                line(7f, 15f, 14f, 15f)
            }
            Glyph.FOLDER -> path(3f, 6f, 9f, 6f, 11f, 8f, 21f, 8f, 21f, 19f, 3f, 19f, close = true)
            Glyph.MORE -> listOf(5f, 12f, 19f).forEach { y -> drawCircle(color, 1.55f * unit, point(12f, y)) }
            Glyph.PLAY -> path(8f, 4f, 20f, 12f, 8f, 20f, close = true)
            Glyph.PAUSE -> {
                line(9f, 5f, 9f, 19f)
                line(15f, 5f, 15f, 19f)
            }
            Glyph.AUDIO -> {
                path(3f, 9f, 7f, 9f, 12f, 5f, 12f, 19f, 7f, 15f, 3f, 15f, close = true)
                path(16f, 8f, 18f, 10f, 18f, 14f, 16f, 16f)
                path(19f, 5f, 22f, 9f, 22f, 15f, 19f, 19f)
            }
            Glyph.FIT -> {
                path(9f, 4f, 4f, 4f, 4f, 9f)
                path(15f, 4f, 20f, 4f, 20f, 9f)
                path(4f, 15f, 4f, 20f, 9f, 20f)
                path(20f, 15f, 20f, 20f, 15f, 20f)
            }
        }
    }
}

@Composable
internal fun SectionTitle(title: String, detail: String? = null) {
    Text(title, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
    detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
internal fun ToolCard(
    tint: Color = MaterialTheme.colorScheme.surface,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = tint,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun StateLozenge(label: String, live: Boolean, onDark: Boolean = false) {
    val text = if (onDark) GenieHeroText else MaterialTheme.colorScheme.onSurface
    val bg = if (onDark) Color.White.copy(alpha = .10f) else MaterialTheme.colorScheme.surface
    Row(Modifier.background(bg, CircleShape).border(1.dp, text.copy(alpha = .18f), CircleShape)
        .padding(horizontal = 12.dp, vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(if (live && onDark) GenieLime else if (live)
            MaterialTheme.colorScheme.primary else text.copy(alpha = .5f), CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium, color = text)
    }
}
