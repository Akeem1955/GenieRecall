package com.akimy.geniev2

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

internal enum class GenieTab(val title: String, val glyph: Glyph) {
    HOME("Home", Glyph.HOME),
    RECALL("Recall", Glyph.RECALL),
    MEDIA("Live", Glyph.MEDIA),
    HISTORY("Recaps", Glyph.HISTORY)
}

internal fun Session.statusLabel() = when (mode) {
    Mode.IDLE -> "Session off"
    Mode.SAMPLE -> "Sample session"
    Mode.LIVE -> "Session active"
    Mode.MEDIA -> "Media session"
}

@Composable
internal fun GenieBrand(onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.genie_logo), contentDescription = null, modifier = Modifier.size(38.dp))
        Spacer(Modifier.width(10.dp))
        Text("Genie", Modifier.weight(1f), fontFamily = GenieSerif, fontSize = 32.sp)
        IconButton(onClick = onSettings, modifier = Modifier.semantics {
            contentDescription = "Genie settings"
        }) { GenieGlyph(Glyph.SETTINGS, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
internal fun GenieDashboard(
    app: GenieApp,
    session: Session,
    media: MediaStatus,
    historyEnabled: Boolean,
    connected: Boolean,
    onStart: () -> Unit,
    showSample: () -> Unit,
    navigate: (GenieTab) -> Unit,
    screenGuide: () -> Unit,
    guideSettings: () -> Unit
) {
    val live = session.mode != Mode.IDLE && session.mode != Mode.SAMPLE
    CompanionHero(
        session = session,
        connected = connected,
        onPrimary = if (session.mode == Mode.IDLE) onStart else ({ navigate(GenieTab.RECALL) })
    )
    ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Voice navigation", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            GuideVoiceMeter(app)
            if (connected) {
                TextButton(onClick = screenGuide) { Text("Hear this screen") }
            }
            TextButton(onClick = guideSettings) { Text(if (connected) "Wake word settings" else "Set up voice navigation") }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Your tools", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.weight(1f))
        if (historyEnabled) StateLozenge("History on", live = true)
    }
    DashboardLink(GenieTab.RECALL, "Ask Genie", "Find something you saw or heard.", MaterialTheme.colorScheme.primaryContainer) {
        navigate(GenieTab.RECALL)
    }
    DashboardLink(GenieTab.MEDIA, "Live media", if (media.running) media.message else "Captions, translation, and adapted speech.",
        MaterialTheme.colorScheme.secondaryContainer) { navigate(GenieTab.MEDIA) }
    DashboardLink(GenieTab.HISTORY, "Daily recaps", "Review private notes and export text.", MaterialTheme.colorScheme.surfaceVariant) {
        navigate(GenieTab.HISTORY)
    }
    if (!live && session.mode != Mode.SAMPLE) TextButton(onClick = showSample, modifier = Modifier.fillMaxWidth()) {
        Text("Try a sample session")
    }
}

@Composable
private fun CompanionHero(session: Session, connected: Boolean, onPrimary: () -> Unit) {
    val active = session.mode == Mode.LIVE || session.mode == Mode.MEDIA
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
        .background(Brush.linearGradient(listOf(GenieInk, Color(0xFF204F3D))))) {
        val showArt = maxWidth >= 295.dp && density.fontScale <= 1.25f
        if (showArt) {
            OrbitIllustration(Modifier.align(Alignment.CenterEnd).size((maxWidth * .45f).coerceAtMost(252.dp))
                .offset(x = 4.dp, y = 6.dp), active)
        }
        Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth(if (showArt) .62f else 1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StateLozenge(session.statusLabel(), active, onDark = true)
                Text(if (active) "Your session" else "Screen, sound, and recall",
                    style = MaterialTheme.typography.headlineLarge,
                    color = GenieHeroText, modifier = Modifier.semantics { heading() })
                Text(if (active) "Go back to what you’ve seen and heard."
                    else "Follow your screen, listen your way, and recall what matters.",
                    style = MaterialTheme.typography.bodyMedium, color = Color(0xFFDBE8D1))
            }
            Button(onClick = onPrimary, colors = ButtonDefaults.buttonColors(containerColor = GenieLime, contentColor = GenieInk),
                modifier = Modifier.heightIn(min = 52.dp), contentPadding = PaddingValues(horizontal = 17.dp, vertical = 12.dp)) {
                Text(when {
                    session.mode != Mode.IDLE -> "Open recall"
                    connected -> "Start a session"
                    else -> "Enable screen guide"
                })
                Spacer(Modifier.width(10.dp))
                GenieGlyph(Glyph.NEXT, size = 18.dp)
            }
            if (session.mode == Mode.IDLE) Text(
                if (connected) "Screen recall starts only when you choose." else "Enable Genie’s service in Android Accessibility.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFDBE8D1))
        }
    }
}

@Composable
private fun DashboardLink(tab: GenieTab, label: String, detail: String, tint: Color, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(47.dp).clip(MaterialTheme.shapes.medium).background(tint),
                contentAlignment = Alignment.Center) {
                GenieGlyph(tab.glyph, color = MaterialTheme.colorScheme.onSurface, size = 25.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GenieGlyph(Glyph.NEXT, color = MaterialTheme.colorScheme.primary, size = 19.dp)
        }
    }
}

@Composable
private fun OrbitIllustration(modifier: Modifier, active: Boolean) {
    val phase = if (active && ValueAnimator.areAnimatorsEnabled()) {
        val animation = rememberInfiniteTransition(label = "Orbit animation")
        animation.animateFloat(0f, 360f, infiniteRepeatable(tween(13_000, easing = LinearEasing)), label = "Orbit angle").value
    } else 0f
    Canvas(modifier) {
        val n = size.minDimension / 180f
        val pivot = center
        drawCircle(Brush.radialGradient(listOf(Color(0xFF648B41), Color.Transparent), pivot, 88 * n),
            radius = 88 * n, center = pivot)
        repeat(4) { band ->
            val diameter = (86 + band * 17) * n
            drawCircle(GenieLime.copy(alpha = .26f - band * .038f), diameter / 2, pivot, style = Stroke(n))
        }
        val orbRadius = 39 * n
        drawCircle(Brush.radialGradient(listOf(Color(0xFFE6F8AB), Color(0xFFA8CE79), Color(0xFF548C61)),
            pivot - Offset(12 * n, 16 * n), orbRadius * 1.5f), orbRadius, pivot)
        rotate(-24f, pivot) {
            drawOval(Color(0xFFE1EDA1).copy(alpha = .88f), pivot - Offset(76 * n, 28 * n),
                Size(152 * n, 56 * n), style = Stroke(n * 1.2f))
        }
        repeat(7) { index ->
            val startX = pivot.x + (index - 3) * 7 * n
            val bar = listOf(7, 13, 21, 28, 18, 12, 6)[index] * n
            drawLine(GenieInk.copy(alpha = .83f), Offset(startX, pivot.y - bar / 2),
                Offset(startX, pivot.y + bar / 2), 1.8f * n, StrokeCap.Round)
        }
        for ((x, y) in listOf(-64f to -49f, 51f to -58f, 62f to 46f, -54f to 55f)) {
            val c = pivot + Offset(x * n, y * n)
            val radius = 5.5f * n
            val path = Path().apply {
                moveTo(c.x, c.y - radius); lineTo(c.x + 1.4f * n, c.y - 1.4f * n)
                lineTo(c.x + radius, c.y); lineTo(c.x + 1.4f * n, c.y + 1.4f * n)
                lineTo(c.x, c.y + radius); lineTo(c.x - 1.4f * n, c.y + 1.4f * n)
                lineTo(c.x - radius, c.y); lineTo(c.x - 1.4f * n, c.y - 1.4f * n); close()
            }
            drawPath(path, GenieLime)
        }
        val angle = (phase + 35f) * kotlin.math.PI / 180.0
        val p = pivot + Offset((cos(angle) * 70 * n).toFloat(), (sin(angle) * 70 * n).toFloat())
        drawCircle(Color(0xFFE6F8AB), 3.2f * n, p)
    }
}
