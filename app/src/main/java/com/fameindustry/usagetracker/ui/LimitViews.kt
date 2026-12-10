package com.fameindustry.usagetracker.ui

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import androidx.compose.animation.core.Animatable
import com.fameindustry.usagetracker.appLocale
import com.fameindustry.usagetracker.ui.theme.AppColors
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fameindustry.usagetracker.data.LimitStyle
import com.fameindustry.usagetracker.data.LimitWindow
import com.fameindustry.usagetracker.data.ProviderKind
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Fill colours per AI, taken from their logos. ChatGPT chat is a lighter green than its logo
 * so it stands apart from Codex's blues; Antigravity keeps its rainbow.
 */
fun ProviderKind?.palette(): List<Color> {
    // A colour the user picked for this AI: that colour fading to a lighter tint.
    this?.let { AppColors.ai[it.name] }?.let { val c = Color(it); return listOf(c, lerp(c, Color.White, 0.45f)) }
    return brandPalette()
}

fun ProviderKind?.brandPalette(): List<Color> = when (this) {
    ProviderKind.CLAUDE -> listOf(Color(0xFFD97757), Color(0xFFF4A27E))
    ProviderKind.CHATGPT -> listOf(Color(0xFF10A37F), Color(0xFF7BF1C8))
    ProviderKind.CODEX -> listOf(Color(0xFF3D47FF), Color(0xFF86A3FF), Color(0xFFC9B8FF))
    ProviderKind.GEMINI, ProviderKind.GEMINI_CHAT -> listOf(Color(0xFF4285F4), Color(0xFF9B72CB), Color(0xFFD96570))
    ProviderKind.ANTIGRAVITY -> listOf(Color(0xFF3F8CFF), Color(0xFF5DBB63), Color(0xFFF5A623), Color(0xFFF0533A))
    null -> listOf(Color(0xFF6D5BFF), Color(0xFFB39BFF))
}

private val exhausted = listOf(Color(0xFFFF4D5E), Color(0xFFFF8A80))

/** Brand colours while there's room left; red once the window is used up. */
private fun fillColors(kind: ProviderKind?, percent: Float) = if (percent >= 100f) exhausted else kind.palette()

/** Number colour: brand while fine, amber from 80 %, red when used up. */
@Composable
fun usageColor(percent: Float, kind: ProviderKind? = null): Color = when {
    percent >= 100f -> MaterialTheme.colorScheme.error
    percent >= 80f -> Color(0xFFFFA726)
    else -> kind.palette().first().takeIf { kind != null } ?: MaterialTheme.colorScheme.primary
}

/**
 * Fill fraction that sweeps up from 0 when first shown and glides to new values afterwards.
 * Plain animateFloatAsState would start at the target and skip the opening sweep.
 */
@Composable
fun fillState(target: Float, key: String? = null): State<Float> {
    // With a key, the opening sweep plays only the first time per app launch; scrolling a block
    // off screen and back (or switching tabs) shows it already filled.
    val anim = remember(key) {
        Animatable(if (key == null || PlayedOnce.first(key)) 0f else target.coerceIn(0f, 1f))
    }
    LaunchedEffect(target) {
        if (anim.value == 0f) {
            // Let the screen finish its first layout before sweeping, so the two don't share frames.
            withFrameNanos { }
            delay(120)
        }
        anim.animateTo(target.coerceIn(0f, 1f), tween(durationMillis = 900, easing = FastOutSlowInEasing))
    }
    return anim.asState()
}

/** Value form, for places that redraw anyway. Prefer [fillState] and read it inside draw lambdas. */
@Composable
fun animatedFill(target: Float, key: String? = null): Float = fillState(target, key).value

/** Only this tiny Text recomposes per animation frame, not the whole bar or card. */
@Composable
private fun AnimatedPercent(fill: State<Float>, color: Color, style: TextStyle) {
    Text("${(fill.value * 100).roundToInt()}%", style = style, fontWeight = FontWeight.SemiBold, color = color)
}

/** Remembers, for this process only, which opening animations have already played. */
object PlayedOnce {
    private val keys = mutableSetOf<String>()
    fun first(key: String): Boolean = synchronized(keys) { keys.add(key) }
}

/**
 * [animKey] identifies the block so each window's sweep plays once per launch; null = always animate.
 * [kind] picks the AI's colours.
 */
@Composable
fun LimitWindows(
    windows: List<LimitWindow>,
    style: LimitStyle,
    now: Long,
    modifier: Modifier = Modifier,
    animKey: String? = null,
    kind: ProviderKind? = null,
) {
    fun key(w: LimitWindow) = animKey?.let { "$it:${w.id}:$style" }
    if (style != LimitStyle.BAR && windows.any { it.usedPercent != null }) {
        // Rings / reservoirs in a wrapping grid, three per row.
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            windows.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    row.forEach {
                        if (style == LimitStyle.RING) LimitRing(it, now, Modifier.weight(1f), key(it), kind)
                        else LimitTank(it, now, Modifier.weight(1f), key(it), kind)
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    } else {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            windows.forEach { LimitBar(it, now, key(it), kind) }
        }
    }
}

/** One line per limit for the compact view: name, thin bar, percent and time to reset. */
@Composable
fun CompactLimitRow(w: LimitWindow, now: Long, animKey: String? = null, kind: ProviderKind? = null) {
    val pct = w.usedPercent
    val fill = fillState((pct ?: 0f) / 100f, animKey)
    val color = usageColor(pct ?: 0f, kind)
    val colors = fillColors(kind, pct ?: 0f)
    val track = MaterialTheme.colorScheme.surfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(w.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.15f))
        Hspace(8)
        if (pct != null) {
            Canvas(Modifier.weight(1f).height(6.dp)) {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = r)
                val x = size.width * fill.value
                if (x > 0f) drawRoundRect(Brush.horizontalGradient(colors, 0f, size.width),
                    size = Size(x.coerceAtLeast(size.height), size.height), cornerRadius = r)
            }
        } else {
            Text(w.detail.orEmpty(), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        }
        Text(
            when {
                w.remaining != null -> "${w.remaining}/${w.total ?: w.remaining}"
                pct != null -> "${pct.roundToInt()}%"
                else -> ""
            },
            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = color,
            textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(48.dp),
        )
        // Always takes the same width, even with no reset time (Claude sends none for an unused
        // window), so the bars of every row start and end at the same place.
        Text(
            w.resetsAt?.let { if (it <= now) str(R.string.reset_done) else duration(it - now) }.orEmpty(),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(84.dp),
        )
    }
}

@Composable
fun LimitBar(w: LimitWindow, now: Long, animKey: String? = null, kind: ProviderKind? = null) {
    val pct = w.usedPercent
    val fill = fillState((pct ?: 0f) / 100f, animKey)
    val color = usageColor(pct ?: 0f, kind)
    val colors = fillColors(kind, pct ?: 0f)
    val track = MaterialTheme.colorScheme.surfaceVariant
    Column {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(w.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (w.remaining != null) {
                // Counters read better as "uses left" than as a percent.
                Text(str(R.string.lv_left_of, w.remaining, w.total ?: w.remaining), style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold, color = color)
            } else if (pct != null) {
                AnimatedPercent(fill, color, MaterialTheme.typography.labelLarge) // counts up with the bar
            } else {
                Text(w.detail ?: "", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (pct != null) {
            Spacer(Modifier.height(6.dp))
            // fill.value is read inside the draw lambda: each frame only redraws, no recomposition/layout.
            Canvas(Modifier.fillMaxWidth().height(10.dp)) {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = r)
                val w = size.width * fill.value
                // Gradient spans the full track, so a fuller bar shows more of the brand's colours.
                val brush = Brush.horizontalGradient(colors, startX = 0f, endX = size.width)
                if (w > 0f) drawRoundRect(brush, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
            }
        }
        resetText(w.resetsAt, now)?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Ring that fills clockwise from 12 o'clock. */
@Composable
fun LimitRing(w: LimitWindow, now: Long, modifier: Modifier = Modifier, animKey: String? = null, kind: ProviderKind? = null) {
    val pct = w.usedPercent ?: 0f
    val fill = fillState(pct / 100f, animKey)
    val colors = fillColors(kind, pct)
    val track = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(76.dp)) {
                val stroke = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round)
                drawArc(track, 0f, 360f, useCenter = false, style = stroke)
                drawArc(Brush.linearGradient(colors, Offset.Zero, Offset(size.width, size.height)),
                    -90f, 360f * fill.value, useCenter = false, style = stroke)
            }
            CenterValue(w, fill, MaterialTheme.colorScheme.onSurface)
        }
        Caption(w, now)
    }
}

/**
 * Reservoir: a glass tank whose water rises as the limit is used, with two layers of moving waves
 * on the surface. Both the level and the wave phase are read only while drawing, so the endless
 * wave motion costs a redraw per frame and never a recomposition.
 */
@Composable
fun LimitTank(w: LimitWindow, now: Long, modifier: Modifier = Modifier, animKey: String? = null, kind: ProviderKind? = null) {
    val pct = w.usedPercent ?: 0f
    val fill = fillState(pct / 100f, animKey)
    val colors = fillColors(kind, pct)
    val glass = MaterialTheme.colorScheme.surfaceVariant
    val rim = MaterialTheme.colorScheme.outline
    val waves = rememberInfiniteTransition(label = "waves")
    val phase = waves.animateFloat(
        0f, (2 * PI).toFloat(),
        infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "phase",
    )
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.width(78.dp).height(104.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.width(72.dp).height(100.dp)) {
                val r = 16.dp.toPx()
                val tank = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))) }
                drawPath(tank, glass)
                clipPath(tank) {
                    val level = fill.value
                    if (level > 0f) {
                        // Waves calm down near empty and full so the water never spills over the rim.
                        val amp = 4.dp.toPx() * (level * 4f).coerceAtMost(1f) * ((1f - level) * 4f).coerceIn(0.35f, 1f)
                        val y0 = size.height * (1f - level)
                        val brush = if (colors.size > 2) Brush.horizontalGradient(colors)
                        else Brush.verticalGradient(colors.reversed(), startY = y0, endY = size.height)
                        fun wave(shift: Float, scale: Float) = Path().apply {
                            moveTo(0f, size.height)
                            var x = 0f
                            while (x <= size.width + 4f) {
                                val y = y0 + amp * scale * sin(2f * PI.toFloat() * x / size.width * 1.2f + phase.value + shift)
                                lineTo(x, y)
                                x += 3f
                            }
                            lineTo(size.width, size.height)
                            close()
                        }
                        drawPath(wave(PI.toFloat(), 0.8f), brush, alpha = 0.45f) // back wave
                        drawPath(wave(0f, 1f), brush) // front wave
                    }
                }
                drawPath(tank, rim, style = Stroke(1.5.dp.toPx()))
            }
            // Light text with a soft shadow reads on both empty glass and coloured water.
            CenterValue(w, fill, Color.White, shadow = true)
        }
        Caption(w, now)
    }
}

@Composable
private fun CenterValue(w: LimitWindow, fill: State<Float>, color: Color, shadow: Boolean = false) {
    val base = MaterialTheme.typography.titleSmall.let {
        if (shadow) it.copy(shadow = Shadow(Color(0x99000000), Offset(0f, 1.5f), 4f)) else it
    }
    val textColor = if (shadow && fill.value < 0.45f) MaterialTheme.colorScheme.onSurface else color
    when {
        w.remaining != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${w.remaining}", style = base, fontWeight = FontWeight.SemiBold, color = textColor)
            Text(str(R.string.lv_of, w.total ?: w.remaining), style = MaterialTheme.typography.labelSmall, color = textColor.copy(alpha = 0.8f))
        }
        w.usedPercent != null -> AnimatedPercent(fill, textColor, base)
        else -> Text(w.detail ?: "—", style = base, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Caption(w: LimitWindow, now: Long) {
    Text(w.label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    resetText(w.resetsAt, now, short = true)?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
}

fun resetText(at: Long?, now: Long, short: Boolean = false): String? {
    at ?: return null
    val left = at - now
    if (left <= 0) return str(R.string.reset_done)
    val d = duration(left)
    return if (short) str(R.string.reset_in_short, d) else str(R.string.reset_in, d, formatTime(at))
}

fun duration(ms: Long): String {
    val m = ms / 60_000
    val days = m / 1440
    val hours = (m % 1440) / 60
    val mins = m % 60
    return when {
        days > 0 -> str(R.string.dur_dh, days.toInt(), hours.toInt())
        hours > 0 -> str(R.string.dur_hm, hours.toInt(), mins.toInt())
        else -> str(R.string.dur_m, mins.coerceAtLeast(1).toInt())
    }
}

fun formatTime(ms: Long): String = SimpleDateFormat("HH:mm, d MMM", appLocale()).format(ms)
fun formatDate(ms: Long): String = SimpleDateFormat("d MMM yyyy", appLocale()).format(ms)
fun formatDateTime(ms: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", appLocale()).format(ms)
fun formatDay(day: Long): String = SimpleDateFormat("d MMM", appLocale()).format(day * 86_400_000L)

fun ago(ms: Long, now: Long): String {
    val d = now - ms
    return when {
        d < 60_000 -> str(R.string.ago_now)
        d < 3_600_000 -> str(R.string.ago_min, (d / 60_000).toInt())
        d < 86_400_000 -> str(R.string.ago_hour, (d / 3_600_000).toInt())
        else -> formatDateTime(ms)
    }
}

@Composable
fun Hspace(w: Int) = Spacer(Modifier.width(w.dp))
