package com.fameindustry.usagetracker.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/** The built-in indigo, shown as the "Default" accent. */
val DEFAULT_ACCENT = Color(0xFF6D5BFF)

/** A ready-made colour; [name] is a brand name (not translated) or null for plain colours. */
data class ColorPreset(val color: Long, val name: String? = null)

/** Standard set: every AI's own colour first, then plain colours. */
val COLOR_PRESETS = listOf(
    ColorPreset(0xFFD97757, "Claude"),
    ColorPreset(0xFF10A37F, "ChatGPT"),
    ColorPreset(0xFF3D47FF, "Codex"),
    ColorPreset(0xFF4285F4, "Gemini"),
    ColorPreset(0xFF9B72CB, "Gemini Pro"),
    ColorPreset(0xFF3F8CFF, "Antigravity"),
    ColorPreset(0xFF4D6BFE, "DeepSeek"),
    ColorPreset(0xFFFA520F, "Mistral"),
    ColorPreset(0xFF20808D, "Perplexity"),
    ColorPreset(0xFF0866FF, "Meta AI"),
    ColorPreset(0xFFE5484D),
    ColorPreset(0xFFE93D82),
    ColorPreset(0xFF8E4EC6),
    ColorPreset(0xFF0090FF),
    ColorPreset(0xFF12A594),
    ColorPreset(0xFF46A758),
    ColorPreset(0xFFFFB224),
    ColorPreset(0xFF8B8D98),
)

/**
 * User colours for each AI's bars and charts (ProviderKind.name → ARGB). Snapshot state, so anything
 * that reads it while drawing redraws when it changes, even from plain (non-@Composable) helpers.
 */
object AppColors {
    var ai by mutableStateOf<Map<String, Long>>(emptyMap())
}

private fun onColor(c: Color) = if (c.luminance() > 0.18f) Color(0xFF111114) else Color.White

private fun contrast(a: Color, b: Color): Float {
    val x = a.luminance(); val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

/** Nudges [c] away from mid-grey until text on it reaches WCAG AA (4.5:1). */
private fun readable(c: Color): Color {
    var p = c
    repeat(20) {
        if (contrast(p, onColor(p)) >= 4.5f) return p
        p = lerp(p, if (p.luminance() > 0.18f) Color.White else Color.Black, 0.12f)
    }
    return p
}

/** Recolours the accent roles of [base] around [accent], keeping it readable in either theme. */
fun ColorScheme.withAccent(accent: Color, dark: Boolean): ColorScheme {
    val lum = accent.luminance()
    return if (dark) {
        // Dark backgrounds: lift dim accents so buttons and the selected tab stay visible.
        val primary = readable(if (lum < 0.18f) lerp(accent, Color.White, 0.3f) else accent)
        copy(
            primary = primary,
            onPrimary = onColor(primary),
            primaryContainer = lerp(accent, Color.Black, 0.55f),
            onPrimaryContainer = lerp(accent, Color.White, 0.85f),
            secondary = readable(lerp(primary, Color.White, 0.3f)),
            onSecondary = onColor(readable(lerp(primary, Color.White, 0.3f))),
        )
    } else {
        // Light backgrounds: darken pale accents (yellow, light grey) so text on them has contrast.
        val primary = readable(if (lum > 0.5f) lerp(accent, Color.Black, 0.35f) else accent)
        copy(
            primary = primary,
            onPrimary = onColor(primary),
            primaryContainer = lerp(accent, Color.White, 0.82f),
            onPrimaryContainer = lerp(accent, Color.Black, 0.7f),
            secondary = primary,
            onSecondary = onColor(primary),
            secondaryContainer = lerp(accent, Color.White, 0.86f),
            onSecondaryContainer = lerp(accent, Color.Black, 0.7f),
        )
    }
}
