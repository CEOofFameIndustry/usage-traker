package com.fameindustry.usagetracker

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.fameindustry.usagetracker.ui.parseHex
import com.fameindustry.usagetracker.ui.theme.withAccent
import com.fameindustry.usagetracker.ui.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorTest {
    @Test fun hexParsing() {
        assertEquals("#D97757", parseHex("#d97757")!!.toHex())
        assertEquals("#FF8800", parseHex("F80")!!.toHex())
        assertEquals("#10A37F", parseHex("#FF10A37F")!!.toHex())
        assertNull(parseHex("#12345"))
        assertNull(parseHex("#GG0000"))
    }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /** Text on buttons must stay readable whatever accent the user picks, in both themes. */
    @Test fun accentKeepsButtonTextReadable() {
        val picks = listOf(Color.White, Color.Black, Color(0xFFFFFF00), Color(0xFF000080), Color(0xFFD97757), Color(0xFF10A37F), Color(0xFF888888))
        for (c in picks) for (dark in listOf(true, false)) {
            val s = (if (dark) darkColorScheme() else lightColorScheme()).withAccent(c, dark)
            assertTrue("${c.toHex()} dark=$dark: ${contrast(s.primary, s.onPrimary)}", contrast(s.primary, s.onPrimary) >= 4.5f)
        }
    }
}
