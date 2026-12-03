package com.game777.member.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Brand = Color(0xFF27A35F)        // 主色（綠）
val BrandLight = Color(0xFFD8F1E2)
val TextStrong = Color(0xFF2E3A36)
val FieldBg = Color(0xFFEFF0EF)
val DisabledBg = Color(0xFFC9CBCA)
val Up = Color(0xFF27A35F)
val Down = Color(0xFFD93A3A)

private val scheme = lightColorScheme(
    primary = Brand,
    onPrimary = Color.White,
    primaryContainer = BrandLight,
    onPrimaryContainer = Color(0xFF0B3D22),
    secondary = Brand,
    background = Color(0xFFF4F5F4),
    onBackground = TextStrong,
    surface = Color.White,
    onSurface = TextStrong,
    surfaceVariant = FieldBg,
    onSurfaceVariant = Color(0xFF6B7570),
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF7F8F7),
    outline = Color(0xFFD0D5D2),
    outlineVariant = Color(0xFFE3E6E4),
    error = Down
)

@Composable
fun GameTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
