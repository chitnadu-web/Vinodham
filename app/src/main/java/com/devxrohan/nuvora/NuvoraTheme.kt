package com.devxrohan.nuvora

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

private val Outfit = FontFamily(
    Font(R.font.outfit_regular, FontWeight.Normal),
    Font(R.font.outfit_medium, FontWeight.Medium),
    Font(R.font.outfit_semibold, FontWeight.SemiBold),
    Font(R.font.outfit_bold, FontWeight.Bold),
    Font(R.font.outfit_extrabold, FontWeight.ExtraBold),
    Font(R.font.outfit_black, FontWeight.Black),
)

internal object VinodhamColors {
    val Background = Color(0xFF0B0B0F)
    val Surface = Color(0xFF0E0E14)
    val SurfaceLow = Color(0xFF13131B)
    val SurfaceCard = Color(0xFF171721)
    val SurfaceElevated = Color(0xFF1F1F2C)
    val SurfaceHighest = Color(0xFF2A2A3B)
    val Border = Color(0xFF272738)
    val Crimson = Color(0xFFE50914)
    val CrimsonBright = Color(0xFFFF2E3B)
    val CrimsonDark = Color(0xFF7D0A10)
    val Amber = Color(0xFFF5A623)
    val AmberSoft = Color(0xFFFFC857)
    val TextPrimary = Color(0xFFF5F5F7)
    val TextMuted = Color(0xFF9E9FAF)
}

private val cinemaDark = darkColorScheme(
    primary = VinodhamColors.Crimson,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF4A0D12),
    onPrimaryContainer = Color(0xFFFFDAD9),
    secondary = VinodhamColors.Amber,
    onSecondary = Color(0xFF1A1000),
    secondaryContainer = Color(0xFF3A280A),
    onSecondaryContainer = Color(0xFFFFE0A3),
    tertiary = Color(0xFFFF4D5A),
    onTertiary = Color.White,
    background = VinodhamColors.Background,
    onBackground = VinodhamColors.TextPrimary,
    surface = VinodhamColors.Surface,
    onSurface = VinodhamColors.TextPrimary,
    surfaceVariant = VinodhamColors.SurfaceElevated,
    onSurfaceVariant = VinodhamColors.TextMuted,
    surfaceContainerLowest = VinodhamColors.Background,
    surfaceContainerLow = VinodhamColors.SurfaceLow,
    surfaceContainer = VinodhamColors.SurfaceCard,
    surfaceContainerHigh = VinodhamColors.SurfaceElevated,
    surfaceContainerHighest = VinodhamColors.SurfaceHighest,
    outline = Color(0xFF38384A),
    outlineVariant = VinodhamColors.Border,
    error = Color(0xFFFF5252),
    onError = Color.White,
)

@Composable
internal fun NuvoraTheme(content: @Composable () -> Unit) {
    // Always use Vinodham's Cinema Dark & Crimson palette rather than wallpaper dynamic colors.
    MaterialTheme(
        colorScheme = cinemaDark,
        typography = nuvoraTypography(Outfit),
        content = content,
    )
}
