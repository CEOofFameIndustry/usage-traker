package com.fameindustry.usagetracker.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.fameindustry.usagetracker.data.ThemeMode

// Fixed, vivid palette built around the app icon's indigo. Android's wallpaper-based dynamic colours
// were dropped on purpose: they came out muted ("swampy") on most wallpapers.

private val Dark = darkColorScheme(
    primary = Color(0xFF8B7BFF),              // indigo accent only (buttons, selected nav)
    onPrimary = Color(0xFF14104A),
    primaryContainer = Color(0xFF342B9C),
    onPrimaryContainer = Color(0xFFE4E0FF),
    secondary = Color(0xFFB3A8FF),
    onSecondary = Color(0xFF1B1460),
    secondaryContainer = Color(0xFF2A2A2D),
    onSecondaryContainer = Color(0xFFE6E6EA),
    tertiary = Color(0xFFFFB547),
    // Neutral greys everywhere else, so cards don't look blue-tinted.
    background = Color(0xFF0E0E10),
    onBackground = Color(0xFFF2F2F4),
    surface = Color(0xFF0E0E10),
    onSurface = Color(0xFFF2F2F4),
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFFAEAEB2),
    surfaceContainerLowest = Color(0xFF090909),
    surfaceContainerLow = Color(0xFF161617),
    surfaceContainer = Color(0xFF1B1B1D),
    surfaceContainerHigh = Color(0xFF212123),
    surfaceContainerHighest = Color(0xFF262628),
    outline = Color(0xFF48484A),
    outlineVariant = Color(0xFF2C2C2E),
    error = Color(0xFFFF5C6C),
    onError = Color(0xFF4A0010),
    errorContainer = Color(0xFF5E1621),
    onErrorContainer = Color(0xFFFFD9DC),
)

private val Light = lightColorScheme(
    primary = Color(0xFF4F46E5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2DFFF),
    onPrimaryContainer = Color(0xFF1A1470),
    secondary = Color(0xFF5B50F0),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E1FF),
    onSecondaryContainer = Color(0xFF1A1470),
    tertiary = Color(0xFFF59E0B),
    background = Color(0xFFF5F6FB),
    onBackground = Color(0xFF14161D),
    surface = Color(0xFFF5F6FB),
    onSurface = Color(0xFF14161D),
    surfaceVariant = Color(0xFFE4E6EF),
    onSurfaceVariant = Color(0xFF575D6C),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF9FAFD),
    surfaceContainer = Color(0xFFEFF0F6),
    surfaceContainerHigh = Color(0xFFF9FAFD),
    surfaceContainerHighest = Color.White,
    outline = Color(0xFFC9CCD8),
    outlineVariant = Color(0xFFE4E6EF),
    error = Color(0xFFE5484D),
    onError = Color.White,
    errorContainer = Color(0xFFFFE1E3),
    onErrorContainer = Color(0xFF5E0B12),
)

@Composable
fun UsageTrakerTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    /** ARGB of the user's accent; null keeps the built-in indigo. */
    accent: Long? = null,
    aiColors: Map<String, Long> = emptyMap(),
    content: @Composable () -> Unit,
) {
    SideEffect { AppColors.ai = aiColors }
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val base = if (dark) Dark else Light
    val scheme = remember(base, accent, dark) { accent?.let { base.withAccent(Color(it), dark) } ?: base }
    MaterialTheme(colorScheme = scheme, typography = Typography, content = content)
}
