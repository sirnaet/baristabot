package com.example.baristabot

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Warm coffee palette: espresso brown, caramel and cream.
private val LightColors = lightColorScheme(
    primary = Color(0xFF6F4E37), onPrimary = Color.White,
    primaryContainer = Color(0xFFEBD9C8), onPrimaryContainer = Color(0xFF2B1708),
    secondary = Color(0xFFB07D4F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF4E6D8), onSecondaryContainer = Color(0xFF3A2410),
    background = Color(0xFFFFF8F1), onBackground = Color(0xFF241A12),
    surface = Color(0xFFFFF8F1), onSurface = Color(0xFF241A12),
    surfaceVariant = Color(0xFFF1E3D3), onSurfaceVariant = Color(0xFF52443A),
    outline = Color(0xFF85746A)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFE2B98F), onPrimary = Color(0xFF3F2512),
    primaryContainer = Color(0xFF5A3A24), onPrimaryContainer = Color(0xFFF7E1CD),
    secondary = Color(0xFFD9B592), onSecondary = Color(0xFF3A2410),
    secondaryContainer = Color(0xFF4A3322), onSecondaryContainer = Color(0xFFF4E6D8),
    background = Color(0xFF1B130E), onBackground = Color(0xFFEFE0D3),
    surface = Color(0xFF1B130E), onSurface = Color(0xFFEFE0D3),
    surfaceVariant = Color(0xFF3A2D24), onSurfaceVariant = Color(0xFFD7C3B3),
    outline = Color(0xFF9F8D80)
)

@Composable
fun BaristaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content
    )
}