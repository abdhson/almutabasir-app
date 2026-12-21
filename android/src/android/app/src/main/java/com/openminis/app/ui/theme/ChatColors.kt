package com.openminis.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

// Semantic chat colors resolved from LocalChatPalette, provided by MinisTheme.
@Immutable
data class ChatPalette(
    val isDark: Boolean,
    val background: Color,
    val secondaryBg: Color,
    val inputBg: Color,
    val inputIconBg: Color,
    val inputIconBorder: Color,
    val inputBorder: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val tertiaryText: Color,
    val disabledText: Color,
    val userBubble: Color,
    val onUserBubble: Color,
    val assistantBubble: Color,
    val toolBg: Color,
    val toolBorder: Color,
    val toolCapsuleBg: Color,
    val separator: Color,
    val sendButton: Color,
    val sendButtonDisabled: Color,
    val codeBlockBg: Color,
    val codeBlockText: Color,
    val inlineCodeBg: Color,
    val inlineCodeText: Color,
    val link: Color,
    val blockquoteBar: Color,
    val thinking: Color,
    val warningBg: Color,
    val warningText: Color,
    val tableBorder: Color,
    val inputShadow: Color,
    val toastBg: Color,
    val thumbnailBorder: Color,
    val sheetHeaderBg: Color,
    val sheetHeaderBorder: Color,
    val fabAccent: Color,
)

// Exact LightChatPalette values recovered from the legacy APK's ChatColorsKt.
val LightChatPalette = ChatPalette(
    isDark = false,
    background = Color(0xFFF7F8FC),
    secondaryBg = Color(0xFFE5EAF2),
    inputBg = Color.White,
    inputIconBg = Color(0xFFE8F0F7),
    inputIconBorder = Color(0xFFD1DFEC),
    inputBorder = Color(0x66738AA0),
    primaryText = Color(0xFF122236),
    secondaryText = Color(0xFF536A83),
    tertiaryText = Color(0xFF7F92A6),
    disabledText = Color(0xFF9EADBA),
    userBubble = Color(0xFF1D6FC1),
    onUserBubble = Color.White,
    assistantBubble = Color(0xFFF9FBFD),
    toolBg = Color(0xFFE6EEF6),
    toolBorder = Color(0xFFD1DFEC),
    toolCapsuleBg = Color(0xFFF2F6FA),
    separator = Color(0xFFD2DEE9),
    sendButton = Color(0xFF9A7B1F),
    sendButtonDisabled = Color(0xFF9EADBA),
    codeBlockBg = Color(0xFF0E1B2B),
    codeBlockText = Color(0xFFEAF3FC),
    inlineCodeBg = Color(0xFFDDE9F4),
    inlineCodeText = Color(0xFF155895),
    link = Color(0xFF146EBA),
    blockquoteBar = Color(0x801D6FC1),
    thinking = Color(0xFF1D6FC1),
    warningBg = Color(0x14FF9500),
    warningText = Color(0x73000000),
    tableBorder = Color(0xFFD5E0EA),
    inputShadow = Color.Transparent,
    toastBg = Color(0x301D6FC1),
    thumbnailBorder = Color(0x558196AA),
    sheetHeaderBg = Color.White,
    sheetHeaderBorder = Color(0xFFD5E0EA),
    fabAccent = Color(0xFF1D6FC1),
)

// Exact DarkChatPalette values recovered from the legacy APK's ChatColorsKt.
val DarkChatPalette = ChatPalette(
    isDark = true,
    background = Color(0xFF0B1220),
    secondaryBg = Color(0xFF131E33),
    inputBg = Color(0xFF16233B),
    inputIconBg = Color(0xFF192945),
    inputIconBorder = Color(0xFF46546C),
    inputBorder = Color(0x805A6A86),
    primaryText = Color(0xFFF8FAFC),
    secondaryText = Color(0xFF94A3B8),
    tertiaryText = Color(0xFF71819A),
    disabledText = Color(0xFF5E6D84),
    userBubble = Color(0xFF8C701C),
    onUserBubble = Color.White,
    assistantBubble = Color(0xFF131E33),
    toolBg = Color(0xFF192945),
    toolBorder = Color(0xFF46546C),
    toolCapsuleBg = Color(0xFF16233B),
    separator = Color(0xFF33415A),
    sendButton = Color(0xFFE5C158),
    sendButtonDisabled = Color(0xFF526A81),
    codeBlockBg = Color(0xFF0B1726),
    codeBlockText = Color(0xFFDCEAF7),
    inlineCodeBg = Color(0xFF243A50),
    inlineCodeText = Color(0xFFE5C158),
    link = Color(0xFFE5C158),
    blockquoteBar = Color(0x80E5C158),
    thinking = Color(0xFFE5C158),
    warningBg = Color(0x14FF9F0A),
    warningText = Color(0x73FFFFFF),
    tableBorder = Color(0xFF344B63),
    inputShadow = Color(0x66000000),
    toastBg = Color(0x3368B9FF),
    thumbnailBorder = Color(0x664B647D),
    sheetHeaderBg = Color(0xFF131E33),
    sheetHeaderBorder = Color(0x5546546C),
    fabAccent = Color(0xFFE5C158),
)

val LocalChatPalette = compositionLocalOf { LightChatPalette }

// Short accessor: ChatColors.primaryText instead of LocalChatPalette.current.primaryText
val ChatColors: ChatPalette
    @Composable
    @ReadOnlyComposable
    get() = LocalChatPalette.current
