package com.akai.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * AK AI theme — dark, deep purple/blue, matching the design reference
 * (glowing orb, violet gradients on a near-black background).
 */
val AkaiBackground = Color(0xFF0B0614)
val AkaiSurface = Color(0xFF17102A)
val AkaiSurfaceLight = Color(0xFF221741)
val AkaiPurple = Color(0xFFA855F7)
val AkaiPurpleDeep = Color(0xFF7C3AED)
val AkaiBlue = Color(0xFF3B82F6)
val AkaiBlueLight = Color(0xFF60A5FA)
val AkaiText = Color(0xFFF3EFFA)
val AkaiTextMuted = Color(0xFFB7AED1)
val AkaiGreen = Color(0xFF34D399)
val AkaiAmber = Color(0xFFFBBF24)

private val DarkColors = darkColorScheme(
    primary = AkaiPurple,
    onPrimary = Color.White,
    secondary = AkaiBlue,
    onSecondary = Color.White,
    tertiary = AkaiPurpleDeep,
    background = AkaiBackground,
    onBackground = AkaiText,
    surface = AkaiSurface,
    onSurface = AkaiText,
    surfaceVariant = AkaiSurfaceLight,
    onSurfaceVariant = AkaiTextMuted,
    error = Color(0xFFF87171)
)

@Composable
fun AKAITheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        content = content
    )
}
