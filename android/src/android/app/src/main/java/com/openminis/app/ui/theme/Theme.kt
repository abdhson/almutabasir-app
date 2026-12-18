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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight // nanoMuse
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Almutabasir brand palette: deep navy surfaces and restrained warm-gold accents.
// The legacy Teal-prefixed private names remain to avoid needless churn in this
// file; their values now follow the imported brand identity.
private val TealPrimary = Color(0xFF0B1F3A)
private val TealOnPrimary = Color(0xFFFFFFFF)
private val TealPrimaryContainer = Color(0xFFE8DFC7)
private val TealOnPrimaryContainer = Color(0xFF1B2431)
private val TealSecondary = Color(0xFF536987)
private val TealOnSecondary = Color(0xFFFFFFFF)
private val TealSecondaryContainer = Color(0xFFF1E5CC)
private val TealOnSecondaryContainer = Color(0xFF17243A)
private val TealTertiary = Color(0xFF9A7137)
private val TealOnTertiary = Color(0xFFFFFFFF)
private val TealTertiaryContainer = Color(0xFFF3E8D1)
private val TealOnTertiaryContainer = Color(0xFF35230D)
private val TealBackground = Color(0xFFF7F7F3)
private val TealOnBackground = Color(0xFF1C1C1E)
private val TealSurface = Color(0xFFF7F7F3)
private val TealOnSurface = Color(0xFF1C1C1E)
private val TealSurfaceVariant = Color(0xFFE5E5EA)
private val TealOnSurfaceVariant = Color(0xFF3C3C43)
private val TealOutline = Color(0xFF6E6E73)

private val TealDarkPrimary = Color(0xFFE8C783)
private val TealDarkOnPrimary = Color(0xFF0B1F3A)
private val TealDarkPrimaryContainer = Color(0xFF3A3020)
private val TealDarkOnPrimaryContainer = Color(0xFFF7EEDB)
private val TealDarkSecondary = Color(0xFFD8C69F)
private val TealDarkOnSecondary = Color(0xFF252016)
private val TealDarkSecondaryContainer = Color(0xFF443A28)
private val TealDarkOnSecondaryContainer = Color(0xFFF1E5CC)
private val TealDarkBackground = Color(0xFF0B1F3A)
private val TealDarkOnBackground = Color(0xFFE5E5EA)
private val TealDarkSurface = Color(0xFF0B1F3A)
private val TealDarkOnSurface = Color(0xFFE5E5EA)
private val TealDarkSurfaceVariant = Color(0xFF3C3C43)
private val TealDarkOnSurfaceVariant = Color(0xFFC7C7CC)
private val TealDarkOutline = Color(0xFF8E8E93)

// Neutral grouped-card surfaces (iOS-style system-grouped background).
// Override Material3's tonal `surfaceContainer*` so cards don't pick up the
// brand primary tint.
// Light: page = warm ivory, card = white
// Dark:  page = brand navy, card = raised navy
private val NeutralGroupedBg = Color(0xFFF7F7F3)
private val NeutralGroupedCard = Color(0xFFFFFFFF)
private val NeutralGroupedCardElevated = Color(0xFFF7F7FA)
private val NeutralOutline = Color(0xFFD1D1D6)

private val NeutralDarkGroupedBg = Color(0xFF0B1F3A)
private val NeutralDarkGroupedCard = Color(0xFF112846)
private val NeutralDarkGroupedCardElevated = Color(0xFF1A3554)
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

// App-wide shape system — larger corners for a modern, friendly feel
// DropdownMenu uses extraSmall, Dialog uses extraLarge, BottomSheet uses extraLarge
private val MinisShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),   // DropdownMenu, Tooltip, OutlinedTextField default
    small = RoundedCornerShape(12.dp),        // Chip, TextField
    medium = RoundedCornerShape(20.dp),       // Card, Snackbar
    large = RoundedCornerShape(24.dp),        // NavigationDrawer
    extraLarge = RoundedCornerShape(28.dp),   // Dialog, BottomSheet
)

@Composable
fun MinisTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val typography = scaledTypography(fontScale)
    val chatPalette = if (darkTheme) DarkChatPalette else LightChatPalette

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = MinisShapes,
        typography = typography,
    ) {
        CompositionLocalProvider(LocalChatPalette provides chatPalette, content = content)
    }
}

private fun TextStyle.scale(factor: Float): TextStyle =
    if (factor == 1f) this else copy(fontSize = fontSize * factor)

// nanoMuse: Muse's type, on the system face. Material's scale carries tracking
// (0.1–0.5sp) and small labels (11–12sp) that read as "Android"; Muse sets
// everything at zero tracking, runs body at 16 and its captions at 13, and
// weights titles SemiBold. The face stays the device's default so the app
// matches Muse on the same phone (MiSans, Roboto, …) and Chinese and Latin
// never come from two fonts.
private fun museTypography(): Typography {
    val base = Typography()
    fun TextStyle.muse(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
        copy(fontSize = size.sp, lineHeight = line.sp, letterSpacing = 0.sp, fontWeight = weight)
    return Typography(
        displayLarge = base.displayLarge.muse(56, 64, FontWeight.SemiBold),
        displayMedium = base.displayMedium.muse(44, 52, FontWeight.SemiBold),
        displaySmall = base.displaySmall.muse(36, 44, FontWeight.SemiBold),
        headlineLarge = base.headlineLarge.muse(32, 40, FontWeight.SemiBold),
        headlineMedium = base.headlineMedium.muse(28, 36, FontWeight.SemiBold),
        headlineSmall = base.headlineSmall.muse(24, 32, FontWeight.SemiBold),
        titleLarge = base.titleLarge.muse(22, 28, FontWeight.SemiBold),
        titleMedium = base.titleMedium.muse(17, 22, FontWeight.SemiBold),
        titleSmall = base.titleSmall.muse(15, 20, FontWeight.Medium),
        bodyLarge = base.bodyLarge.muse(16, 24),
        bodyMedium = base.bodyMedium.muse(14, 20),
        bodySmall = base.bodySmall.muse(13, 18),
        labelLarge = base.labelLarge.muse(15, 20, FontWeight.Medium),
        labelMedium = base.labelMedium.muse(13, 18, FontWeight.Medium),
        labelSmall = base.labelSmall.muse(12, 16, FontWeight.Medium),
    )
}

private fun scaledTypography(factor: Float): Typography {
    val base = museTypography() // nanoMuse: was Material's default scale
    return Typography(
        displayLarge = base.displayLarge.scale(factor),
        displayMedium = base.displayMedium.scale(factor),
        displaySmall = base.displaySmall.scale(factor),
        headlineLarge = base.headlineLarge.scale(factor),
        headlineMedium = base.headlineMedium.scale(factor),
        headlineSmall = base.headlineSmall.scale(factor),
        titleLarge = base.titleLarge.scale(factor),
        titleMedium = base.titleMedium.scale(factor),
        titleSmall = base.titleSmall.scale(factor),
        bodyLarge = base.bodyLarge.scale(factor),
        bodyMedium = base.bodyMedium.scale(factor),
        bodySmall = base.bodySmall.scale(factor),
        labelLarge = base.labelLarge.scale(factor),
        labelMedium = base.labelMedium.scale(factor),
        labelSmall = base.labelSmall.scale(factor),
    )
}
