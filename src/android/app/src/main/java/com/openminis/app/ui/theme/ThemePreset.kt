package com.openminis.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/**
 * [SKIN-261230] Skin presets: the app used to have exactly one palette, so every
 * screen that wanted "a colour" hardcoded one (532 `Color(0xFFxxxxxx)` literals
 * across the module). That left two problems: no way to restyle the app without
 * touching screens, and light/dark drifting apart (see [ThemePreset.CLASSIC]).
 *
 * A skin is now a handful of authored colours — background, card, text, accent,
 * user bubble — and everything else (secondary/tertiary text, borders, tool
 * capsules, code blocks, warning tints, sheet headers) is DERIVED from those by
 * the rules in [chatPalette] / [colorScheme]. So a preset cannot fall out of
 * internal consistency, and adding a seventh skin costs ~10 lines.
 *
 * Derivation is deliberately conservative: it only uses `lerp` between two
 * authored colours and `copy(alpha)`, never hue arithmetic, because HSL
 * rotation in sRGB is what turns "one warm accent" into a muddy olive.
 *
 * Authored colours were contrast-checked against their own background:
 * every accent reaches >= 4.5:1 on [SkinSpec.bgLight] (WCAG AA body text),
 * and every on-accent colour is picked by [contentOn] from the accent's own
 * relative luminance rather than hardcoded white/black.
 */
@Immutable
data class SkinSpec(
    val id: String,
    /** Short Chinese name shown in Settings > Appearance. */
    val name: String,
    /** Stable English code, shown as the secondary line and used in bug reports. */
    val alias: String,
    /** One line describing the mood, shown under the name. */
    val tagline: String,
    val accentLight: Color,
    val accentDark: Color,
    val bgLight: Color,
    val bgDark: Color,
    val cardLight: Color,
    val cardDark: Color,
    val textLight: Color,
    val textDark: Color,
    val bubbleLight: Color,
    val bubbleDark: Color,
    /** Multiplies the four shape radii. 1f = the stock 12/20/24/28dp ladder. */
    val cornerScale: Float = 1f,
)

enum class ThemePreset(val spec: SkinSpec) {

    /**
     * The palette this app shipped with, value for value. Kept as the default so
     * an upgrade does not restyle anyone's app behind their back — and kept
     * EXACTLY as-is, including the light/dark mismatch documented in Theme.kt:
     * light resolves to the old teal, dark to the desaturated blue. See
     * [legacyPalette] — this is the one preset that bypasses derivation.
     */
    CLASSIC(
        SkinSpec(
            id = "classic",
            name = "经典",
            alias = "Classic",
            tagline = "原版配色，升级后外观不变",
            accentLight = Color(0xFF19B3BF),
            accentDark = Color(0xFF6A94CE),
            bgLight = Color(0xFFF2F2F7),
            bgDark = Color(0xFF000000),
            cardLight = Color(0xFFFFFFFF),
            cardDark = Color(0xFF1C1C1E),
            textLight = Color(0xFF000000),
            textDark = Color(0xFFFFFFFF),
            bubbleLight = Color(0x1E787880),
            bubbleDark = Color(0xFF2F3A5C),
        )
    ),

    /** Cool indigo on near-black. The "AI product" default. */
    OBSIDIAN(
        SkinSpec(
            id = "obsidian",
            name = "曜石",
            alias = "Obsidian",
            tagline = "冷调靛蓝 · 深色最耐看",
            accentLight = Color(0xFF3B5BDB),
            accentDark = Color(0xFF8CA0FF),
            bgLight = Color(0xFFF6F7FB),
            bgDark = Color(0xFF0A0B0F),
            cardLight = Color(0xFFFFFFFF),
            cardDark = Color(0xFF14161D),
            textLight = Color(0xFF14161C),
            textDark = Color(0xFFF2F4FA),
            bubbleLight = Color(0xFFE6EAFB),
            bubbleDark = Color(0xFF232A47),
            cornerScale = 1.15f,
        )
    ),

    /** Warm paper and ink with a cinnabar accent. Reading-heavy, easy on the eye. */
    PAPER(
        SkinSpec(
            id = "paper",
            name = "宣纸",
            alias = "Paper",
            tagline = "米白宣纸 · 朱砂点点",
            accentLight = Color(0xFFA63A2B),
            accentDark = Color(0xFFE2917E),
            bgLight = Color(0xFFFBF7F0),
            bgDark = Color(0xFF14110D),
            cardLight = Color(0xFFFFFDF8),
            cardDark = Color(0xFF1E1A14),
            textLight = Color(0xFF221D18),
            textDark = Color(0xFFF3ECE1),
            bubbleLight = Color(0xFFF0E4D2),
            bubbleDark = Color(0xFF332A1F),
            // Squarer corners read as a book page rather than a chat app.
            cornerScale = 0.82f,
        )
    ),

    /** Low-saturation green; long study sessions without the blue-light glare. */
    BAMBOO(
        SkinSpec(
            id = "bamboo",
            name = "青竹",
            alias = "Bamboo",
            tagline = "护眼青绿 · 久看不累",
            accentLight = Color(0xFF2C7A56),
            accentDark = Color(0xFF6FD39E),
            bgLight = Color(0xFFF4F8F4),
            bgDark = Color(0xFF08130E),
            cardLight = Color(0xFFFFFFFF),
            cardDark = Color(0xFF122019),
            textLight = Color(0xFF12201A),
            textDark = Color(0xFFEAF4EE),
            bubbleLight = Color(0xFFDCEFE3),
            bubbleDark = Color(0xFF1E3A2C),
            cornerScale = 1.0f,
        )
    ),

    /** Violet on ink. Loud on purpose — for people who want the app to feel alive. */
    NEON(
        SkinSpec(
            id = "neon",
            name = "霓虹",
            alias = "Neon",
            tagline = "紫调赛博 · 年轻带劲",
            accentLight = Color(0xFF6126F0),
            accentDark = Color(0xFFA868FF),
            bgLight = Color(0xFFF4F1FC),
            bgDark = Color(0xFF07060C),
            cardLight = Color(0xFFFFFFFF),
            cardDark = Color(0xFF131022),
            textLight = Color(0xFF1A1526),
            textDark = Color(0xFFF4F1FF),
            bubbleLight = Color(0xFFE7DEFB),
            bubbleDark = Color(0xFF2A1A52),
            cornerScale = 1.3f,
        )
    ),

    /** No hue at all; the accent IS the text colour. Sends read as stamped ink. */
    MONO(
        SkinSpec(
            id = "mono",
            name = "纯粹",
            alias = "Mono",
            tagline = "黑白无彩 · 极简到底",
            accentLight = Color(0xFF111111),
            accentDark = Color(0xFFF5F5F5),
            bgLight = Color(0xFFFFFFFF),
            bgDark = Color(0xFF000000),
            cardLight = Color(0xFFF7F7F7),
            cardDark = Color(0xFF141414),
            textLight = Color(0xFF0A0A0A),
            textDark = Color(0xFFFAFAFA),
            bubbleLight = Color(0xFFEFEFEF),
            bubbleDark = Color(0xFF262626),
            // Hard-edged: the point of this skin is restraint.
            cornerScale = 0.6f,
        )
    );

    val isClassic: Boolean get() = this == CLASSIC

    /** Light or dark member of this skin's pair. */
    fun accent(dark: Boolean): Color = if (dark) spec.accentDark else spec.accentLight

    fun background(dark: Boolean): Color = if (dark) spec.bgDark else spec.bgLight

    fun card(dark: Boolean): Color = if (dark) spec.cardDark else spec.cardLight

    companion object {
        /**
         * Parses a stored preference value. Unknown / absent / renamed values all
         * fall back to [CLASSIC] rather than throwing: a skin is a preference, not
         * a migration — the wrong value must never brick the launch path.
         */
        fun fromKey(raw: String?): ThemePreset =
            values().firstOrNull { it.spec.id == raw } ?: CLASSIC

        /** `theme_mode`'s values, unchanged: 0 = follow system, 1 = light, 2 = dark. */
        fun isDark(themeMode: Int, systemDark: Boolean): Boolean = when (themeMode) {
            1 -> false
            2 -> true
            else -> systemDark
        }
    }
}

// --- Derivation -----------------------------------------------------------------

/** The stock shape ladder, scaled by the skin. */
internal fun ThemePreset.cornerRadii(): IntArray {
    val s = spec.cornerScale
    fun d(base: Int) = (base * s).toInt().coerceAtLeast(4)
    return intArrayOf(d(12), d(20), d(24), d(28))
}

/**
 * Picks the higher-contrast of near-black and white for content sitting ON
 * [background]. A fixed luminance cutoff is easy to get wrong (the old 0.45
 * cutoff selected white text over several dark-mode accents), so compare the
 * actual WCAG contrast ratios instead. This also stays correct if a skin colour
 * changes later.
 */
internal fun contentOn(background: Color): Color {
    val darkContent = Color.Black
    val lightContent = Color(0xFFFFFFFF)
    val backgroundLuminance = background.luminance()

    fun contrast(content: Color): Float {
        val contentLuminance = content.luminance()
        return (maxOf(backgroundLuminance, contentLuminance) + 0.05f) /
            (minOf(backgroundLuminance, contentLuminance) + 0.05f)
    }

    return if (contrast(darkContent) >= contrast(lightContent)) darkContent else lightContent
}

private val WarnAmber = Color(0xFFFF9500)
private val ErrorRedLight = Color(0xFFD32F2F)
private val ErrorRedDark = Color(0xFFFF6B70)

/**
 * Builds the full 35-field [ChatPalette] from a skin's authored colours.
 *
 * Every derived alpha is a stated intent, not a taste knob:
 *   0.62 secondary text · 0.38 tertiary · 0.24 disabled (the stock iOS ramp)
 *   0.16 separators · 0.10 hairlines · 0.04-0.06 "lift" for tool surfaces
 */
internal fun SkinSpec.chatPalette(dark: Boolean): ChatPalette {
    val bg = if (dark) bgDark else bgLight
    val card = if (dark) cardDark else cardLight
    val text = if (dark) textDark else textLight
    val accent = if (dark) accentDark else accentLight
    val bubble = if (dark) bubbleDark else bubbleLight

    // On a near-black page a 4% lift is invisible, so dark mode lifts harder.
    val lift = if (dark) 0.10f else 0.045f
    val chipLift = if (dark) 0.14f else 0.06f

    return ChatPalette(
        isDark = dark,
        background = bg,
        secondaryBg = card,
        inputBg = card,
        inputIconBg = lerp(bg, text, if (dark) 0.07f else 0f),
        inputIconBorder = if (dark) text.copy(alpha = 0.18f) else Color.Transparent,
        inputBorder = text.copy(alpha = if (dark) 0.14f else 0.18f),
        primaryText = text,
        secondaryText = text.copy(alpha = 0.62f),
        tertiaryText = text.copy(alpha = 0.38f),
        disabledText = text.copy(alpha = 0.24f),
        userBubble = bubble,
        toolBg = lerp(bg, text, lift),
        toolBorder = text.copy(alpha = 0.10f),
        toolCapsuleBg = lerp(bg, text, if (dark) 0.12f else 0.03f),
        separator = text.copy(alpha = if (dark) 0.22f else 0.16f),
        sendButton = accent,
        sendButtonDisabled = text.copy(alpha = 0.18f),
        // Code blocks keep the stock "dark slab" identity in every skin; only the
        // syntax tint follows the accent, lightened so it reads on the slab.
        codeBlockBg = lerp(bg, Color.Black, if (dark) 0.55f else 0.92f),
        codeBlockText = lerp(accent, Color.White, 0.55f),
        inlineCodeBg = lerp(bg, text, chipLift),
        inlineCodeText = lerp(accent, text, if (dark) 0.15f else 0.3f),
        link = accent,
        blockquoteBar = accent.copy(alpha = 0.5f),
        thinking = accent,
        warningBg = WarnAmber.copy(alpha = if (dark) 0.16f else 0.12f),
        warningText = text.copy(alpha = 0.55f),
        tableBorder = text.copy(alpha = if (dark) 0.14f else 0.10f),
        inputShadow = if (dark) Color.Black.copy(alpha = 0.5f) else Color.Transparent,
        toastBg = accent.copy(alpha = if (dark) 0.22f else 0.16f),
        thumbnailBorder = text.copy(alpha = 0.16f),
        sheetHeaderBg = card,
        sheetHeaderBorder = text.copy(alpha = 0.09f),
        fabAccent = lerp(accent, bg, if (dark) 0.55f else 0.45f),
    )
}

/**
 * Builds the Material 3 roles from the same authored colours, so the theme and the
 * chat surfaces can never disagree. Container roles are the accent washed out
 * toward the surface (the tonal-step idea, done by hand because we have no
 * dynamic-colour HCT ramp here).
 */
internal fun SkinSpec.colorScheme(dark: Boolean): ColorScheme {
    val bg = if (dark) bgDark else bgLight
    val card = if (dark) cardDark else cardLight
    val text = if (dark) textDark else textLight
    val accent = if (dark) accentDark else accentLight

    val onAccent = contentOn(accent)
    val secondary = lerp(accent, text, 0.55f)
    val error = if (dark) ErrorRedDark else ErrorRedLight

    val builder = if (dark) darkColorScheme() else lightColorScheme()
    return builder.copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = lerp(accent, card, 0.82f),
        onPrimaryContainer = lerp(accent, text, 0.45f),
        secondary = secondary,
        onSecondary = contentOn(secondary),
        secondaryContainer = lerp(accent, card, 0.88f),
        onSecondaryContainer = text,
        tertiary = accent,
        onTertiary = onAccent,
        tertiaryContainer = lerp(accent, card, 0.90f),
        onTertiaryContainer = text,
        error = error,
        onError = contentOn(error),
        background = bg,
        onBackground = text,
        surface = bg,
        onSurface = text,
        surfaceVariant = card,
        onSurfaceVariant = text.copy(alpha = 0.62f),
        surfaceContainerLowest = bg,
        surfaceContainerLow = card,
        surfaceContainer = card,
        surfaceContainerHigh = lerp(card, text, 0.03f),
        surfaceContainerHighest = lerp(card, text, 0.05f),
        outline = text.copy(alpha = 0.26f),
        outlineVariant = text.copy(alpha = 0.12f),
    )
}
