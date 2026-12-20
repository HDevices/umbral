package com.hdev.umbral.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val UmbralColorScheme = darkColorScheme(
    primary = UmbralAmber,
    onPrimary = Color(0xFF201504),
    primaryContainer = Color(0xFF3D2A0C),
    onPrimaryContainer = Color(0xFFFFDFA8),
    secondary = UmbralTextDim,
    onSecondary = Color(0xFF201504),
    secondaryContainer = UmbralSurfaceHigh,
    onSecondaryContainer = UmbralText,
    tertiary = UmbralAmberDeep,
    onTertiary = Color(0xFF201504),
    background = UmbralBg,
    onBackground = UmbralText,
    surface = UmbralSurface,
    onSurface = UmbralText,
    surfaceVariant = UmbralSurfaceHigh,
    onSurfaceVariant = UmbralTextDim,
    outline = UmbralOutline,
    outlineVariant = Color(0xFF2C2823),
    error = UmbralDanger,
    onError = Color(0xFF2A0B02),
)

@Composable
fun UmbralTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = UmbralColorScheme,
        typography = Typography,
        content = content,
    )
}
