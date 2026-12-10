package com.fameindustry.usagetracker.ui

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import android.content.Intent
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.Computer
import com.fameindustry.usagetracker.data.PairedPc
import com.fameindustry.usagetracker.data.ProviderKind
import java.time.LocalDate
import java.util.Locale
import android.net.Uri
import androidx.compose.material3.AssistChip
import androidx.compose.ui.platform.LocalContext
import com.fameindustry.usagetracker.data.Brand
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Login
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.blur
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fameindustry.usagetracker.data.AppState
import com.fameindustry.usagetracker.data.LogEntry
import com.fameindustry.usagetracker.data.LogType
import com.fameindustry.usagetracker.work.today
import kotlin.math.roundToInt

/**
 * Usage tab: exact tokens from paired PCs on top, then how much of each limit was used (sum of every
 * increase seen between refreshes, since providers report fullness, not tokens, for subscriptions).
 */
@Composable
fun UsageScreen(state: AppState) {
    LaunchedEffect(Unit) { com.fameindustry.usagetracker.net.PcSync.refreshAll() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // Tapping a bar opens a zoom-in detail popup; the content behind it is blurred.
    var detail by remember { mutableStateOf<BarDetail?>(null) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().then(if (detail != null) Modifier.blur(16.dp) else Modifier)) {
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text(str(R.string.tokens)) })
                Tab(tab == 1, { tab = 1 }, text = { Text(str(R.string.time)) })
            }
            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(300)) { it * dir / 5 } + fadeIn(tween(300))) togetherWith
                        (slideOutHorizontally(tween(250)) { -it * dir / 5 } + fadeOut(tween(200)))
                },
                label = "usageTabs",
            ) { t -> if (t == 0) TokensTab(state) { detail = it } else TimeTab(state) { detail = it } }
        }
        detail?.let { BarDetailOverlay(it) { detail = null } }
    }
}

@Composable
private fun TokensTab(state: AppState, onBar: (BarDetail) -> Unit) {
    val today = today()
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { SectionTitle(str(R.string.tokens)) }
        if (state.pcs.isEmpty()) {
            item {
                Text(
                    str(R.string.usage_no_pc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(state.pcs, key = { it.id }) { TokenCard(it, onBar) }

        item {
            SectionTitle(str(R.string.usage_fill))
            Text(
                str(R.string.usage_fill_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.accounts.isEmpty()) {
            item { Text(str(R.string.no_accounts), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(state.accounts, key = { it.id }) { acc ->
            val days = state.usage.filter { it.accountId == acc.id }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProviderIcon(acc.kind, 32)
                        Hspace(10)
                        Text(acc.name, style = MaterialTheme.typography.titleMedium)
                    }
                    if (days.isEmpty()) {
                        Text(str(R.string.usage_no_data),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    days.groupBy { it.windowLabel }.forEach { (label, list) ->
                        val week = list.filter { it.day > today - 7 }.sumOf { it.consumedPercent.toDouble() }
                        val month = list.filter { it.day > today - 30 }.sumOf { it.consumedPercent.toDouble() }
                        Column {
                            Row {
                                Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                Text(str(R.string.usage_7_30, week.roundToInt(), month.roundToInt()),
                                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(Modifier.height(6.dp))
                            val series = (0 until 14).map { i -> list.find { it.day == today - 13 + i }?.consumedPercent ?: 0f }
                            DailyBars(series, acc.kind.palette().first(), dayLabels = barDayLabels(),
                                valueLabels = series.map { "${it.roundToInt()}%" },
                                title = "${acc.name} · $label", onBar = onBar)
                            Row {
                                Text(formatDay(today - 13), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                Text(str(R.string.today_lc), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimeTab(state: AppState, onBar: (BarDetail) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.pcs.isEmpty()) {
            item {
                Text(
                    str(R.string.usage_no_pc_time),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(state.pcs, key = { it.id }) { TimeCard(it, onBar) }
    }
}

/** Active working time from one paired computer: per agent today / 7 / 30 days + a 14-day chart. */
@Composable
private fun TimeCard(pc: PairedPc, onBar: (BarDetail) -> Unit) {
    val now by rememberNow()
    val summary = pc.summary
    val day = LocalDate.now()
    val keys = (13 downTo 0).map { day.minusDays(it.toLong()).toString() }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, null, modifier = Modifier.size(28.dp))
                Hspace(10)
                Column(Modifier.weight(1f)) {
                    Text(summary?.host ?: str(R.string.computer), style = MaterialTheme.typography.titleMedium)
                    Text(
                        pc.error ?: summary?.let { str(R.string.updated_ago, ago(it.at, now)) } ?: str(R.string.pc_waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (pc.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val agents = agentKinds.mapNotNull { (k, kind, title) ->
                summary?.agents?.get(k)?.takeIf { it.secs.isNotEmpty() }?.let { Triple(it, kind, title) }
            }
            if (summary != null && agents.isEmpty()) {
                Text(str(R.string.time_no_data),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            agents.forEach { (a, kind, title) ->
                fun sum(days: Int) = (0 until days).sumOf { a.secs[day.minusDays(it.toLong()).toString()] ?: 0L }
                val total30 = a.secs.values.sum()
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProviderIcon(kind, 28)
                        Hspace(10)
                        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth()) {
                        StatStr(str(R.string.stat_today), fmtDur(sum(1)), Modifier.weight(1f))
                        StatStr(str(R.string.stat_7), fmtDur(sum(7)), Modifier.weight(1f))
                        StatStr(str(R.string.stat_30), fmtDur(total30), Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    // Chart in minutes per day.
                    DailyBars(keys.map { ((a.secs[it] ?: 0L) / 60f) }, kind.palette().first(),
                        barDayLabels(), keys.map { fmtDur(a.secs[it] ?: 0L) }, title = title, onBar = onBar)
                    Row {
                        Text(formatDay(today() - 13), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text(str(R.string.today_lc), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatStr(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Seconds → "3 год 20 хв" / "3h 20m", or "45 хв" when under an hour. */
fun fmtDur(secs: Long): String {
    val m = secs / 60
    val h = m / 60
    return if (h > 0) str(R.string.dur_hm, h, m % 60) else str(R.string.dur_m, m)
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

private val agentKinds = listOf(
    Triple("claude", ProviderKind.CLAUDE, "Claude Code"),
    Triple("codex", ProviderKind.CODEX, "Codex"),
    Triple("gemini", ProviderKind.GEMINI, "Gemini CLI"),
)

/** Token totals from one paired computer: per agent today / 7 / 30 days, a 14-day chart and top models. */
@Composable
private fun TokenCard(pc: PairedPc, onBar: (BarDetail) -> Unit) {
    val now by rememberNow()
    val summary = pc.summary
    val day = LocalDate.now()
    val keys = (13 downTo 0).map { day.minusDays(it.toLong()).toString() } // yyyy-MM-dd, oldest first
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Computer, null, modifier = Modifier.size(28.dp))
                Hspace(10)
                Column(Modifier.weight(1f)) {
                    Text(summary?.host ?: str(R.string.computer), style = MaterialTheme.typography.titleMedium)
                    Text(
                        pc.error ?: summary?.let { str(R.string.updated_ago, ago(it.at, now)) } ?: str(R.string.pc_waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (pc.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val agents = agentKinds.mapNotNull { (k, kind, title) -> summary?.agents?.get(k)?.let { Triple(it, kind, title) } }
            if (summary != null && agents.isEmpty()) {
                Text(str(R.string.usage_no_logs),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            agents.forEach { (a, kind, title) ->
                fun sum(days: Int) = (0 until days).sumOf { a.days[day.minusDays(it.toLong()).toString()]?.sum() ?: 0L }
                val month = a.days.values.fold(LongArray(4)) { acc, v -> v.forEachIndexed { i, x -> acc[i] += x }; acc }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProviderIcon(kind, 28)
                        Hspace(10)
                        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Stat(str(R.string.stat_today), sum(1), Modifier.weight(1f))
                        Stat(str(R.string.stat_7), sum(7), Modifier.weight(1f))
                        Stat(str(R.string.stat_30), month.sum(), Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    DailyBars(keys.map { (a.days[it]?.sum() ?: 0L).toFloat() }, kind.palette().first(),
                        barDayLabels(), keys.map { tokens(a.days[it]?.sum() ?: 0L) }, title = title, onBar = onBar)
                    Row {
                        Text(formatDay(today() - 13), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text(str(R.string.today_lc), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        str(R.string.tokens_split, tokens(month[0]), tokens(month[1]), tokens(month[2] + month[3])),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    a.models.entries.sortedByDescending { it.value.sum() }.take(3).forEach { (model, v) ->
                        Text("• $model — ${tokens(v.sum())}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: Long, modifier: Modifier) {
    Column(modifier) {
        Text(tokens(value), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 1 234 → "1,2 тис.", 3 400 000 → "3,4 млн", 1 150 000 000 → "1,15 млрд". */
fun tokens(n: Long): String = when {
    n >= 1_000_000_000 -> str(R.string.tok_b, n / 1e9)
    n >= 1_000_000 -> str(R.string.tok_m, n / 1e6)
    n >= 1_000 -> str(R.string.tok_k, n / 1e3)
    else -> n.toString()
}

/** 14-day bar chart. Tapping a bar calls [onBar] with its day, value and on-screen rect (hero start). */
@Composable
private fun DailyBars(
    values: List<Float>,
    color: Color = MaterialTheme.colorScheme.primary,
    dayLabels: List<String> = emptyList(),
    valueLabels: List<String> = emptyList(),
    title: String = "",
    onBar: (BarDetail) -> Unit = {},
) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val max = values.max().coerceAtLeast(1f)
    val grow = fillState(1f)
    val n = values.size
    // Canvas position in the window, read at tap time (updated without recomposing while scrolling).
    val winPos = remember { object { var x = 0f; var y = 0f } }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .onGloballyPositioned { winPos.x = it.positionInWindow().x; winPos.y = it.positionInWindow().y }
            .pointerInput(n, values) {
                detectTapGestures { off ->
                    val gap = 4.dp.toPx()
                    val w = (size.width - gap * (n - 1)) / n
                    val i = (off.x / (w + gap)).toInt().coerceIn(0, n - 1)
                    val x = i * (w + gap)
                    onBar(
                        BarDetail(
                            title = title,
                            value = valueLabels.getOrElse(i) { "" },
                            date = dayLabels.getOrElse(i) { "" },
                            color = color,
                            fraction = (values[i] / max).coerceIn(0f, 1f),
                            origin = Rect(Offset(winPos.x + x, winPos.y), Size(w, size.height.toFloat())),
                        ),
                    )
                }
            },
    ) {
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        values.forEachIndexed { i, v ->
            val x = i * (w + gap)
            drawRoundRect(track, Offset(x, 0f), Size(w, size.height), CornerRadius(3.dp.toPx()))
            val h = size.height * (v / max) * grow.value
            if (h > 0) drawRoundRect(color, Offset(x, size.height - h), Size(w, h), CornerRadius(3.dp.toPx()))
        }
    }
}

/** One tapped bar, for the detail popup. [origin] is its rect in window coords — where the hero starts. */
data class BarDetail(
    val title: String,
    val value: String,
    val date: String,
    val color: Color,
    val fraction: Float,
    val origin: Rect = Rect.Zero,
)

/** Detail popup for a tapped bar: enlarged bar, value and date, over a dimmed and blurred backdrop. */
@Composable
private fun BarDetailOverlay(d: BarDetail, onDismiss: () -> Unit) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.32f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() },
        contentAlignment = Alignment.Center,
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 16.dp),
        ) {
            Column(
                Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (d.title.isNotBlank()) {
                    Text(d.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(d.value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = d.color)
                Canvas(Modifier.size(width = 72.dp, height = 150.dp)) {
                    val r = CornerRadius(10.dp.toPx())
                    drawRoundRect(track, cornerRadius = r)
                    val h = size.height * d.fraction
                    if (h > 0) drawRoundRect(d.color, topLeft = Offset(0f, size.height - h), size = Size(size.width, h), cornerRadius = r)
                }
                Text(d.date, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Day labels for the 14-bar window, oldest→today, in the UI's locale. */
private fun barDayLabels(): List<String> = (0..13).map { formatDay(today() - 13 + it) }
