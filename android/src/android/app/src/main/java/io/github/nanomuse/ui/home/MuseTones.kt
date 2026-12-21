package io.github.nanomuse.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.openminis.app.ui.theme.ChatColors

/**
 * The few neutrals Muse's pages are built from. OpenMinis' Material scheme uses iOS grouped
 * colours (`surface` is the grey page, `surfaceVariant` the white card), which is the opposite
 * of what a Muse page needs, so the shell names its own.
 */
object MuseTones {
    private val dark: Boolean
        @Composable @ReadOnlyComposable get() = ChatColors.background.luminance() < 0.5f

    /** True in the dark theme (the chat palette's, which follows the in-app override). */
    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = dark

    /** Legacy Almutabasir surface used by cards and shell chrome. */
    val surface: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF131E33) else Color.White

    val fill: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF192945) else Color(0xFFE5EAF2)

    val bubble: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF16233B) else Color(0xFFF9FBFD)

    val disc: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF20314D) else Color(0xFFE6EEF6)

    val hairline: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF46546C) else Color(0xFFD5E0EA)

    val canvas: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF0B1220) else Color(0xFFF7F8FC)

    val action: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFFE5C158) else Color(0xFF9A7B1F)

    val signal: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFFE5C158) else Color(0xFF9A7B1F)

    private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
}
