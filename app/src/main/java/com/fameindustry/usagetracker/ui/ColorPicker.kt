package com.fameindustry.usagetracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import com.fameindustry.usagetracker.ui.theme.COLOR_PRESETS
import com.fameindustry.usagetracker.ui.theme.ColorPreset

fun Color.toHex(): String = "#%06X".format(toArgb() and 0xFFFFFF)

/** "#RGB", "#RRGGBB" or "#AARRGGBB", with or without "#"; alpha is ignored (always opaque). */
fun parseHex(text: String): Color? {
    var h = text.trim().removePrefix("#")
    if (h.length == 3) h = h.map { "$it$it" }.joinToString("")
    if (h.length == 8) h = h.substring(2)
    if (h.length != 6 || !h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    return Color(0xFF000000 or h.toLong(16))
}

private fun hsvOf(c: Color) = FloatArray(3).also { android.graphics.Color.colorToHSV(c.toArgb(), it) }
private fun fromHsv(h: Float, s: Float, v: Float) = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)))

/** A colour circle; a check mark when selected, a small caption under it if [label] is given. */
@Composable
fun ColorSwatch(color: Color?, selected: Boolean, label: String?, onClick: () -> Unit, size: Int = 40) {
    Column(
        Modifier.width((size + 18).dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(size.dp)
                .background(
                    // null: "custom" — a rainbow ring, since the colour is whatever the user makes.
                    color?.let { Brush.linearGradient(listOf(it, it)) }
                        ?: Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)),
                    CircleShape,
                )
                .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            when {
                selected -> Icon(Icons.Filled.Check, null, tint = if ((color ?: Color.White).luminance() > 0.45f) Color.Black else Color.White)
                color == null -> Icon(Icons.Outlined.Palette, null, tint = Color.White)
            }
        }
        if (label != null) {
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetRow(selected: Color?, presets: List<ColorPreset> = COLOR_PRESETS, size: Int = 36, onPick: (Color) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { p ->
            val c = Color(p.color)
            ColorSwatch(c, selected?.toArgb() == c.toArgb(), p.name, { onPick(c) }, size)
        }
    }
}

/** A horizontal bar showing [colors] as a gradient; drag or tap to set [value] in 0..1. */
@Composable
private fun GradientSlider(label: String, valueText: String, value: Float, colors: List<Color>, onChange: (Float) -> Unit) {
    val update by rememberUpdatedState(onChange)
    val ring = MaterialTheme.colorScheme.onSurface
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(18.dp))
        Canvas(
            Modifier.weight(1f).height(32.dp)
                .pointerInput(Unit) { detectTapGestures { update((it.x / size.width).coerceIn(0f, 1f)) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ -> update((change.position.x / size.width).coerceIn(0f, 1f)) }
                },
        ) {
            val r = size.height / 2
            drawRoundRect(Brush.horizontalGradient(colors), topLeft = Offset(0f, r * 0.45f),
                size = androidx.compose.ui.geometry.Size(size.width, r * 1.1f), cornerRadius = CornerRadius(r))
            val x = (value * size.width).coerceIn(r * 0.7f, size.width - r * 0.7f)
            drawCircle(Color.White, r * 0.7f, Offset(x, r))
            drawCircle(ring, r * 0.7f, Offset(x, r), style = Stroke(2.dp.toPx()))
        }
        Text(valueText, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.End, modifier = Modifier.width(40.dp))
    }
}

/**
 * Pick any colour: standard presets, RGB or HSV sliders, or a HEX code. All stay in sync.
 * [onReset] adds a button that drops the custom colour (back to the default).
 */
@Composable
fun ColorPickerDialog(
    title: String,
    initial: Color,
    onPick: (Color) -> Unit,
    onDismiss: () -> Unit,
    onReset: (() -> Unit)? = null,
) {
    var color by remember { mutableStateOf(initial) }
    // HSV kept separately: hue would be lost whenever saturation or value hits 0.
    var hsv by remember { mutableStateOf(hsvOf(initial).toList()) }
    var hex by remember { mutableStateOf(initial.toHex()) }
    var mode by remember { mutableIntStateOf(0) }

    fun setRgb(c: Color, keepHex: Boolean = false) {
        color = c
        val h = hsvOf(c)
        // Grey has no hue of its own; keep the hue the user was on.
        hsv = listOf(if (h[1] == 0f) hsv[0] else h[0], h[1], h[2])
        if (!keepHex) hex = c.toHex()
    }
    fun setHsv(h: Float, s: Float, v: Float) {
        hsv = listOf(h, s, v)
        color = fromHsv(h, s, v)
        hex = color.toHex()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp).background(color, RoundedCornerShape(14.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)))
                    Hspace(14)
                    Column {
                        Text(color.toHex(), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                        val a = color.toArgb()
                        Text("RGB ${(a shr 16) and 255}, ${(a shr 8) and 255}, ${a and 255}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("HSV ${hsv[0].toInt()}°, ${(hsv[1] * 100).toInt()}%, ${(hsv[2] * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                PresetRow(color, size = 32) { setRgb(it) }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("RGB", "HSV").forEachIndexed { i, l ->
                        SegmentedButton(mode == i, { mode = i }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) }
                    }
                }
                val a = color.toArgb()
                val r = (a shr 16) and 255; val g = (a shr 8) and 255; val b = a and 255
                if (mode == 0) {
                    fun rgb(r: Int, g: Int, b: Int) = Color(r, g, b)
                    GradientSlider("R", "$r", r / 255f, listOf(rgb(0, g, b), rgb(255, g, b))) { setRgb(rgb((it * 255).toInt(), g, b)) }
                    GradientSlider("G", "$g", g / 255f, listOf(rgb(r, 0, b), rgb(r, 255, b))) { setRgb(rgb(r, (it * 255).toInt(), b)) }
                    GradientSlider("B", "$b", b / 255f, listOf(rgb(r, g, 0), rgb(r, g, 255))) { setRgb(rgb(r, g, (it * 255).toInt())) }
                } else {
                    val (h, s, v) = hsv
                    GradientSlider("H", "${h.toInt()}°", h / 360f, (0..6).map { fromHsv(it * 60f % 360f, 1f, 1f) }) {
                        setHsv((it * 360f).coerceAtMost(359.9f), s, v)
                    }
                    GradientSlider("S", "${(s * 100).toInt()}%", s, listOf(fromHsv(h, 0f, v), fromHsv(h, 1f, v))) { setHsv(h, it, v) }
                    GradientSlider("V", "${(v * 100).toInt()}%", v, listOf(Color.Black, fromHsv(h, s, 1f))) { setHsv(h, s, it) }
                }
                OutlinedTextField(
                    hex,
                    { t -> hex = t.uppercase().filter { it == '#' || it.isLetterOrDigit() }.take(9); parseHex(hex)?.let { setRgb(it, keepHex = true) } },
                    label = { Text("HEX") },
                    singleLine = true,
                    isError = parseHex(hex) == null,
                    supportingText = { Text(str(R.string.picker_hex_hint)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPick(color); onDismiss() }) { Text(str(R.string.picker_apply)) } },
        dismissButton = {
            Row {
                onReset?.let { TextButton(onClick = { it(); onDismiss() }) { Text(str(R.string.picker_reset)) } }
                TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) }
            }
        },
    )
}
