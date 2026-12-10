package com.fameindustry.usagetracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.data.Brand
import com.fameindustry.usagetracker.data.ProviderKind

/** [tinted]: white glyph on a coloured circle; otherwise the logo keeps its own colours on white. */
private class Look(val logo: Int, val background: Brush, val tinted: Boolean = true, val scale: Float = 0.55f)

private fun flat(c: Long) = Brush.linearGradient(listOf(Color(c), Color(c)))
private fun gradient(vararg c: Long) = Brush.linearGradient(c.map { Color(it) })

private fun Brand.look() = when (this) {
    Brand.CLAUDE -> Look(R.drawable.ic_logo_claude, flat(0xFFD97757))
    Brand.CHATGPT -> Look(R.drawable.ic_logo_openai, flat(0xFF10A37F))
    // Gemini's mark is a blue-violet-rose gradient.
    Brand.GEMINI -> Look(R.drawable.ic_logo_gemini, gradient(0xFF4285F4, 0xFF9B72CB, 0xFFD96570))
}

private fun ProviderKind.look() = when (this) {
    ProviderKind.CODEX -> Look(R.drawable.ic_logo_codex, flat(0xFFFFFFFF), tinted = false, scale = 0.78f)
    ProviderKind.ANTIGRAVITY -> Look(R.drawable.ic_logo_antigravity, flat(0xFFFFFFFF), tinted = false, scale = 0.7f)
    else -> brand.look()
}

@Composable
private fun Badge(look: Look, description: String, size: Int) {
    Box(
        Modifier.size(size.dp).background(look.background, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(look.logo), description,
            tint = if (look.tinted) Color.White else Color.Unspecified,
            modifier = Modifier.size((size * look.scale).dp),
        )
    }
}

@Composable
fun BrandBadge(brand: Brand, size: Int = 40) = Badge(brand.look(), brand.title, size)

@Composable
fun ProviderIcon(kind: ProviderKind, size: Int = 40) = Badge(kind.look(), kind.title, size)
