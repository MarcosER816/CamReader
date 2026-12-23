package com.motionscout.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * D-065: neutral greys and one orange, for what can be tapped or is happening now. The camera screen is always dark
 * (black around the picture); the other screens follow the phone. ThemeTest checks the contrast of every pair.
 */
internal val DarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFFFFB068), onPrimary = Color(0xFF4A2800), primaryContainer = Color(0xFF6B3F10), onPrimaryContainer = Color(0xFFFFDDBD),
    secondary = Color(0xFFD9C3AE), onSecondary = Color(0xFF3B2D1F), secondaryContainer = Color(0xFF524435), onSecondaryContainer = Color(0xFFF7DFC8),
    tertiary = Color(0xFF8BD5A0), onTertiary = Color(0xFF00391A), tertiaryContainer = Color(0xFF155230), onTertiaryContainer = Color(0xFFB4F1C4),
    background = Color(0xFF121314), onBackground = Color(0xFFE5E3E1), surface = Color(0xFF121314), onSurface = Color(0xFFE5E3E1),
    surfaceVariant = Color(0xFF43474B), onSurfaceVariant = Color(0xFFC3C5C9), inverseSurface = Color(0xFFE5E3E1), inverseOnSurface = Color(0xFF2F3032),
    inversePrimary = Color(0xFF8F4E00), outline = Color(0xFF8D9195), outlineVariant = Color(0xFF43474B),
    surfaceDim = Color(0xFF121314), surfaceBright = Color(0xFF38393B), surfaceContainerLowest = Color(0xFF0C0D0E), surfaceContainerLow = Color(0xFF1A1B1D),
    surfaceContainer = Color(0xFF1E2022), surfaceContainerHigh = Color(0xFF282A2D), surfaceContainerHighest = Color(0xFF333538),
)

internal val LightColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF8F4E00), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFFFDCC0), onPrimaryContainer = Color(0xFF2E1500),
    secondary = Color(0xFF6D5B4A), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFF7DFC8), onSecondaryContainer = Color(0xFF261A0C),
    tertiary = Color(0xFF2B6A45), onTertiary = Color(0xFFFFFFFF), tertiaryContainer = Color(0xFFB4F1C4), onTertiaryContainer = Color(0xFF00210D),
    background = Color(0xFFFAF9F8), onBackground = Color(0xFF1B1C1D), surface = Color(0xFFFAF9F8), onSurface = Color(0xFF1B1C1D),
    surfaceVariant = Color(0xFFDFE2E6), onSurfaceVariant = Color(0xFF45494D), inverseSurface = Color(0xFF2F3032), inverseOnSurface = Color(0xFFF1F0EF),
    inversePrimary = Color(0xFFFFB068), outline = Color(0xFF75797E), outlineVariant = Color(0xFFC5C8CC),
    surfaceDim = Color(0xFFDBDAD9), surfaceBright = Color(0xFFFAF9F8), surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF4F3F2),
    surfaceContainer = Color(0xFFEEEDEC), surfaceContainerHigh = Color(0xFFE8E7E6), surfaceContainerHighest = Color(0xFFE3E2E1),
)

@Composable
fun MotionScoutTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)

/** Distances on a 4 dp grid. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 16.dp
    val l = 24.dp
    val xl = 32.dp
}

/** Colours drawn on the camera picture (any background, so each line has a dark edge). */
object PictureColors {
    /** Followed. */
    val followed = Color(0xFFFFFFFF)
    /** Being photographed now. */
    val target = Color(0xFFFF9A3C)
    /** Photographed. */
    val done = Color(0xFF7BE495)
    val edge = Color(0x99000000)
}
