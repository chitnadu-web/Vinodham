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
    val Background = Color(0xFF141415)
    val Surface = Color(0xFF0F0F10)
    val SurfaceLow = Color(0xFF141415)
    val SurfaceCard = Color(0xFF19191B)
    val SurfaceElevated = Color(0xFF232325)
    val SurfaceHighest = Color(0xFF2C2C2F)
    val Border = Color(0x14EDEDED)
    val Crimson = Color(0xFFE50914)
    val CrimsonBright = Color(0xFFE50914)
    val CrimsonDark = Color(0xFF3A1215)
    // Quiet secondary neutral tokens so chrome never competes with the single crimson accent.
    val Amber = Color(0xFFA1A1A6)
    val AmberSoft = Color(0xFFEDEDED)
    val TextPrimary = Color(0xFFEDEDED)
    val TextMuted = Color(0xFF85858B)
}

private val cinemaDark = darkColorScheme(
    primary = VinodhamColors.Crimson,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2B1416),
    onPrimaryContainer = Color(0xFFF5D0D2),
    secondary = VinodhamColors.TextPrimary,
    onSecondary = Color(0xFF141415),
    secondaryContainer = VinodhamColors.SurfaceElevated,
    onSecondaryContainer = VinodhamColors.TextPrimary,
    tertiary = VinodhamColors.Crimson,
    onTertiary = Color.White,
    background = VinodhamColors.Background,
    onBackground = VinodhamColors.TextPrimary,
    surface = VinodhamColors.Surface,
    onSurface = VinodhamColors.TextPrimary,
    surfaceVariant = VinodhamColors.SurfaceElevated,
    onSurfaceVariant = VinodhamColors.TextMuted,
    surfaceContainerLowest = VinodhamColors.Surface,
    surfaceContainerLow = VinodhamColors.SurfaceLow,
    surfaceContainer = VinodhamColors.SurfaceCard,
    surfaceContainerHigh = VinodhamColors.SurfaceElevated,
    surfaceContainerHighest = VinodhamColors.SurfaceHighest,
    outline = Color(0x29EDEDED),
    outlineVariant = VinodhamColors.Border,
    error = Color(0xFFE5484D),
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
