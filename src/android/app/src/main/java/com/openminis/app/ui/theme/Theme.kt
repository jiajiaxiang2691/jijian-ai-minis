package com.openminis.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Accent: iOS blue, desaturated. [T-android-accent-blue-parity]
//
// HISTORY, corrected [SKIN-261230]: the paragraph below used to claim the light
// accent had been moved to #528AD2. It had not. `TealPrimary` is still the old
// teal #19B3BF, only `TealDarkPrimary` was ever switched to the blue, so light
// and dark mode resolved to two different hues — and white text on the teal
// sits at 2.5:1, below WCAG AA for body text.
//
// Both are now fixed the honest way: the legacy values below are kept EXACTLY as
// shipped and are used only by [ThemePreset.CLASSIC], while every other skin
// derives its accent from an authored, contrast-checked colour (see
// ThemePreset.kt). Nothing about the stock appearance moves on upgrade.
//
// Original intent, for the record — hue and lightness from iOS
// Assets.xcassets/AccentColor.colorset, saturation dialled back ~30%:
//   light  #3686EE -> #528AD2   (3.62:1 on white)
//   dark   #5490E4 -> #6A94CE   (5.93:1 on #000)
// If you want CLASSIC's light mode to match its dark mode, set
// TealPrimary = Color(0xFF3567C4) — that is the one-line version of this fix,
// at 5.9:1 instead of the 2.5:1 teal.
//
// Names keep the `Teal` prefix only to avoid churning 90+ call sites; the
// value is the contract, not the name.
private val TealPrimary = Color(0xFF19B3BF)
private val TealOnPrimary = Color(0xFFFFFFFF)
private val TealPrimaryContainer = Color(0xFFB2DFDB)
private val TealOnPrimaryContainer = Color(0xFF00332F)
private val TealSecondary = Color(0xFF4A6360)
private val TealOnSecondary = Color(0xFFFFFFFF)
private val TealSecondaryContainer = Color(0xFFCCE8E4)
private val TealOnSecondaryContainer = Color(0xFF05201D)
private val TealTertiary = Color(0xFF46617A)
private val TealOnTertiary = Color(0xFFFFFFFF)
private val TealTertiaryContainer = Color(0xFFCDE5FF)
private val TealOnTertiaryContainer = Color(0xFF001D32)
private val TealBackground = Color(0xFFF5FAFA)
private val TealOnBackground = Color(0xFF171D1C)
private val TealSurface = Color(0xFFF5FAFA)
private val TealOnSurface = Color(0xFF171D1C)
private val TealSurfaceVariant = Color(0xFFDAE5E2)
private val TealOnSurfaceVariant = Color(0xFF3F4947)
private val TealOutline = Color(0xFF6F7977)

private val TealDarkPrimary = Color(0xFF6A94CE)
private val TealDarkOnPrimary = Color(0xFF003737)
private val TealDarkPrimaryContainer = Color(0xFF1A6B6B)
private val TealDarkOnPrimaryContainer = Color(0xFFB2DFDB)
private val TealDarkSecondary = Color(0xFFB1CCC8)
private val TealDarkOnSecondary = Color(0xFF1C3532)
private val TealDarkSecondaryContainer = Color(0xFF334B48)
private val TealDarkOnSecondaryContainer = Color(0xFFCCE8E4)
private val TealDarkBackground = Color(0xFF0E1514)
private val TealDarkOnBackground = Color(0xFFDEE4E2)
private val TealDarkSurface = Color(0xFF0E1514)
private val TealDarkOnSurface = Color(0xFFDEE4E2)
private val TealDarkSurfaceVariant = Color(0xFF3F4947)
private val TealDarkOnSurfaceVariant = Color(0xFFBEC9C6)
private val TealDarkOutline = Color(0xFF899390)

// Neutral grouped-card surfaces (iOS-style system-grouped background).
// Override Material3's tonal `surfaceContainer*` so cards don't pick up the
// teal primary tint.
// Light: page = #F2F2F7 gray, card = white
// Dark:  page = #000, card = #1C1C1E
private val NeutralGroupedBg = Color(0xFFF2F2F7)
private val NeutralGroupedCard = Color(0xFFFFFFFF)
private val NeutralGroupedCardElevated = Color(0xFFF7F7FA)
private val NeutralOutline = Color(0xFFD1D1D6)

private val NeutralDarkGroupedBg = Color(0xFF000000)
private val NeutralDarkGroupedCard = Color(0xFF1C1C1E)
private val NeutralDarkGroupedCardElevated = Color(0xFF2C2C2E)
private val NeutralDarkOutline = Color(0xFF38383A)

private val LightColorScheme = lightColorScheme(
    primary = TealPrimary,
    onPrimary = TealOnPrimary,
    primaryContainer = TealPrimaryContainer,
    onPrimaryContainer = TealOnPrimaryContainer,
    secondary = TealSecondary,
    onSecondary = TealOnSecondary,
    secondaryContainer = TealSecondaryContainer,
    onSecondaryContainer = TealOnSecondaryContainer,
    tertiary = TealTertiary,
    onTertiary = TealOnTertiary,
    tertiaryContainer = TealTertiaryContainer,
    onTertiaryContainer = TealOnTertiaryContainer,
    background = NeutralGroupedBg,
    onBackground = TealOnBackground,
    surface = NeutralGroupedBg,
    onSurface = TealOnSurface,
    surfaceVariant = NeutralGroupedCard,
    onSurfaceVariant = TealOnSurfaceVariant,
    surfaceContainerLowest = NeutralGroupedBg,
    surfaceContainerLow = NeutralGroupedCard,
    surfaceContainer = NeutralGroupedCard,
    surfaceContainerHigh = NeutralGroupedCardElevated,
    surfaceContainerHighest = NeutralGroupedCardElevated,
    outline = NeutralOutline,
    outlineVariant = NeutralOutline,
)

private val DarkColorScheme = darkColorScheme(
    primary = TealDarkPrimary,
    onPrimary = TealDarkOnPrimary,
    primaryContainer = TealDarkPrimaryContainer,
    onPrimaryContainer = TealDarkOnPrimaryContainer,
    secondary = TealDarkSecondary,
    onSecondary = TealDarkOnSecondary,
    secondaryContainer = TealDarkSecondaryContainer,
    onSecondaryContainer = TealDarkOnSecondaryContainer,
    background = NeutralDarkGroupedBg,
    onBackground = TealDarkOnBackground,
    surface = NeutralDarkGroupedBg,
    onSurface = TealDarkOnSurface,
    surfaceVariant = NeutralDarkGroupedCard,
    onSurfaceVariant = TealDarkOnSurfaceVariant,
    surfaceContainerLowest = NeutralDarkGroupedBg,
    surfaceContainerLow = NeutralDarkGroupedCard,
    surfaceContainer = NeutralDarkGroupedCard,
    surfaceContainerHigh = NeutralDarkGroupedCardElevated,
    surfaceContainerHighest = NeutralDarkGroupedCardElevated,
    outline = NeutralDarkOutline,
    outlineVariant = NeutralDarkOutline,
)

// App-wide FAB accent color (warm beige, matching iOS New Chat button).
// Reads from ChatPalette so it follows the in-app theme override (theme_mode pref),
// not android.isSystemInDarkTheme(), which only tracks the system setting.
@Composable
fun minisFabColor(): Color = LocalChatPalette.current.fabAccent

// App-wide shape system — larger corners for a modern, friendly feel.
// DropdownMenu uses extraSmall, Dialog uses extraLarge, BottomSheet uses extraLarge.
//
// [SKIN-261230] The ladder is now scaled per skin (宣纸 tighter, 霓虹 rounder,
// 纯粹 hard-edged) instead of being one fixed set of four radii, because corner
// radius is the second-strongest identity signal after colour. Stock remains
// 12/20/24/28dp for [ThemePreset.CLASSIC] and every skin whose cornerScale is 1.
private fun minisShapes(radii: IntArray) = Shapes(
    extraSmall = RoundedCornerShape(radii[0].dp),
    small = RoundedCornerShape(radii[0].dp),
    medium = RoundedCornerShape(radii[1].dp),
    large = RoundedCornerShape(radii[2].dp),
    extraLarge = RoundedCornerShape(radii[3].dp),
)

@Composable
fun MinisTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    fontScale: Float = 1f,
    preset: ThemePreset = ThemePreset.CLASSIC,
    content: @Composable () -> Unit,
) {
    // [SKIN-261230] CLASSIC resolves to the shipped constants verbatim (see
    // [ThemePreset.chatPalette] below); every other skin is derived from its
    // SkinSpec so its Material roles and its chat surfaces cannot disagree.
    val colorScheme = if (preset.isClassic) {
        if (darkTheme) DarkColorScheme else LightColorScheme
    } else {
        preset.spec.colorScheme(darkTheme)
    }
    val typography = scaledTypography(fontScale)
    val chatPalette = preset.chatPalette(darkTheme)
    val shapes = remember(preset) { minisShapes(preset.cornerRadii()) }
    val configuration = appThemeConfiguration(LocalConfiguration.current, darkTheme)

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = shapes,
        typography = typography,
    ) {
        CompositionLocalProvider(
            LocalConfiguration provides configuration,
            LocalChatPalette provides chatPalette,
            com.openminis.app.ui.chat.LocalGlassPolicy provides com.openminis.app.ui.chat.rememberGlassPolicy(),
            content = content,
        )
    }
}

/** [SKIN-261230] CLASSIC's one hand-written branch: the exact shipped palettes. */
private fun ThemePreset.chatPalette(dark: Boolean): ChatPalette = when {
    isClassic && dark -> DarkChatPalette
    isClassic -> LightChatPalette
    else -> spec.chatPalette(dark)
}

/**
 * [UI-261108-01] The composition's Configuration with the night mode of the
 * theme Minis actually uses. Compose's isSystemInDarkTheme() reads
 * LocalConfiguration's uiMode, and Material3's ModalBottomSheet uses it to set
 * its own dialog window's status and navigation bar icons. With the phone in
 * dark mode and Minis set to Light, every sheet turned the status bar icons
 * white over a light page (and the reverse with Minis set to Dark), although
 * the sheet does not cover the status bar. Resources (stringResource,
 * colorResource) read the Context, not this, so only theme decisions follow.
 */
@Composable
private fun appThemeConfiguration(base: android.content.res.Configuration, darkTheme: Boolean): android.content.res.Configuration {
    val mask = android.content.res.Configuration.UI_MODE_NIGHT_MASK
    val night = if (darkTheme) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
    return remember(base, darkTheme) {
        if (base.uiMode and mask == night) base
        else android.content.res.Configuration(base).apply { uiMode = (uiMode and mask.inv()) or night }
    }
}

/**
 * [T-multi-select-share] Re-themes a subtree light or dark regardless of the app's
 * own appearance, keeping the app's typography (font scale) and shapes. The chat
 * export uses it so a dark app can share a light page and the other way round:
 * every chat row reads its colours from MaterialTheme / LocalChatPalette.
 */
@Composable
fun MinisAppearance(
    darkTheme: Boolean,
    preset: ThemePreset = ThemePreset.CLASSIC,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (preset.isClassic) {
            if (darkTheme) DarkColorScheme else LightColorScheme
        } else {
            preset.spec.colorScheme(darkTheme)
        },
        shapes = if (preset.isClassic) minisShapes(intArrayOf(12, 20, 24, 28)) else minisShapes(preset.cornerRadii()),
        typography = MaterialTheme.typography,
    ) {
        CompositionLocalProvider(
            LocalChatPalette provides preset.chatPalette(darkTheme),
            content = content,
        )
    }
}

private fun TextStyle.scale(factor: Float): TextStyle =
    if (factor == 1f) this else copy(fontSize = fontSize * factor)

/**
 * [T-fa-locale] Each paragraph takes its direction from its own text, but
 * stays left-aligned.
 *
 * The app keeps a left-to-right layout in every language (LocaleWrap.forceLtr),
 * and under an LTR layout Compose otherwise lays every paragraph out LTR too.
 * Persian or Arabic text that mixes in Latin words ("کلیدهای API و ورود با OAuth") then
 * comes out in left-to-right word order, which a Persian reader reads
 * scrambled. Content direction fixes the word order; Left (not Start, which
 * would follow an RTL paragraph to the right edge) keeps every label where it
 * sits today. For left-to-right text both are what it already had.
 * Mirrored settings screens swap Left for Right (SettingsRtl.mirroredTypography).
 */
private fun TextStyle.bidi(): TextStyle =
    copy(textDirection = TextDirection.Content, textAlign = TextAlign.Left)

private fun scaledTypography(factor: Float): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.scale(factor).bidi(),
        displayMedium = base.displayMedium.scale(factor).bidi(),
        displaySmall = base.displaySmall.scale(factor).bidi(),
        headlineLarge = base.headlineLarge.scale(factor).bidi(),
        headlineMedium = base.headlineMedium.scale(factor).bidi(),
        headlineSmall = base.headlineSmall.scale(factor).bidi(),
        titleLarge = base.titleLarge.scale(factor).bidi(),
        titleMedium = base.titleMedium.scale(factor).bidi(),
        titleSmall = base.titleSmall.scale(factor).bidi(),
        bodyLarge = base.bodyLarge.scale(factor).bidi(),
        bodyMedium = base.bodyMedium.scale(factor).bidi(),
        bodySmall = base.bodySmall.scale(factor).bidi(),
        labelLarge = base.labelLarge.scale(factor).bidi(),
        labelMedium = base.labelMedium.scale(factor).bidi(),
        labelSmall = base.labelSmall.scale(factor).bidi(),
    )
}
