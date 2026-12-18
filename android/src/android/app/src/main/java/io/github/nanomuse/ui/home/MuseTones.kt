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
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF112338) else Color.White

    val fill: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF1A3046) else Color(0xFFE5EDF5)

    val bubble: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF14263A) else Color(0xFFF9FBFD)

    val disc: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF1D344B) else Color(0xFFE6EEF6)

    val hairline: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF2D455E) else Color(0xFFD5E0EA)

    val canvas: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF081321) else Color(0xFFEEF3F8)

    val action: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF68B9FF) else Color(0xFF1D6FC1)

    val signal: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF73D5D9) else Color(0xFF147F8D)

    private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
}
