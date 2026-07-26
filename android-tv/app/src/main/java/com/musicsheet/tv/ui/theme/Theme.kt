package com.musicsheet.tv.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

// TV 练琴场景固定深色(护眼 + 焦点对比),不跟随系统
private val TVColorScheme = darkColorScheme(
    primary = Accent,
    onPrimary = androidx.compose.ui.graphics.Color.White,
    primaryContainer = AccentSoft,
    onPrimaryContainer = StaffInk,
    background = BgDark,
    onBackground = OnDark,
    surface = BgDarkElevated,
    onSurface = OnDark,
    surfaceVariant = BgDarkCard,
    onSurfaceVariant = OnDarkMuted,
    outline = Divider,
    outlineVariant = Divider,
)

@Composable
fun MusicSheetTVTheme(
    content: @Composable () -> Unit,
) {
    // isSystemInDarkTheme 保留接口语义,但 TV 固定深色
    @Suppress("UNUSED_EXPRESSION")
    isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = TVColorScheme,
        typography = TVTypography,
        content = content,
    )
}
