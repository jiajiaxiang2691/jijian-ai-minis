package com.openminis.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePresetContrastTest {

    @Test
    fun `content on every authored skin accent meets WCAG AA`() {
        ThemePreset.entries.forEach { preset ->
            listOf(preset.spec.accentLight, preset.spec.accentDark).forEachIndexed { index, accent ->
                val content = contentOn(accent)
                val ratio = contrastRatio(content, accent)
                assertTrue(
                    "${preset.spec.id} ${if (index == 0) "light" else "dark"} accent " +
                        "must have >= 4.5:1 content contrast; got $ratio",
                    ratio >= 4.5f,
                )
            }
        }
    }

    @Test
    fun `contentOn chooses the higher contrast neutral`() {
        val samples = listOf(
            Color(0xFF8CA0FF), // cool, light dark-mode accent
            Color(0xFFE2917E), // warm, light dark-mode accent
            Color(0xFF6FD39E), // green, light dark-mode accent
            Color(0xFFA868FF), // saturated light violet
            Color(0xFF111111), // near-black monochrome accent
            Color(0xFFF5F5F5), // near-white monochrome accent
            Color(0xFF7F7F7F), // around the black/white crossover
        )

        samples.forEach { background ->
            val chosen = contentOn(background)
            val alternative = if (chosen == Color.White) Color.Black else Color.White
            assertTrue(
                "contentOn must not choose a lower-contrast neutral for $background",
                contrastRatio(chosen, background) >= contrastRatio(alternative, background),
            )
        }
    }

    private fun contrastRatio(foreground: Color, background: Color): Float {
        val foregroundLuminance = foreground.luminance()
        val backgroundLuminance = background.luminance()
        return (maxOf(foregroundLuminance, backgroundLuminance) + 0.05f) /
            (minOf(foregroundLuminance, backgroundLuminance) + 0.05f)
    }
}
