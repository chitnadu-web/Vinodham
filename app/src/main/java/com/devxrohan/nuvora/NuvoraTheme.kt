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
    val Background = Color(0xFF0D1824)
    val Surface = Color(0xFF0A131D)
    val SurfaceLow = Color(0xFF101E2E)
    val SurfaceCard = Color(0xCC162638)
    val SurfaceElevated = Color(0xD91E334B)
    val SurfaceHighest = Color(0xFF284260)
    val GlassBar = Color(0xB8111F30)
    val Border = Color(0x24E2EEFF)
    val BorderStrong = Color(0x52E2EEFF)
    // Atlas Blue active accent (tabs, primary actions, focus highlights)
    val Crimson = Color(0xFF3B82F6)
    val CrimsonBright = Color(0xFF60A5FA)
    val CrimsonDark = Color(0xFF1D3E78)
    // Dedicated live-broadcast dot color
    val LiveDot = Color(0xFFEF4444)
    val Amber = Color(0xFF93C5FD)
    val AmberSoft = Color(0xFFE2EEFF)
    val TextPrimary = Color(0xFFEEF4FC)
    val TextMuted = Color(0xFF96ACC7)
}

private val cinemaDark = darkColorScheme(
    primary = VinodhamColors.Crimson,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1A3561),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = VinodhamColors.Amber,
    onSecondary = Color(0xFF0A131D),
    secondaryContainer = VinodhamColors.SurfaceElevated,
    onSecondaryContainer = VinodhamColors.TextPrimary,
    tertiary = VinodhamColors.CrimsonBright,
    onTertiary = Color(0xFF0A131D),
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
    outline = VinodhamColors.BorderStrong,
    outlineVariant = VinodhamColors.Border,
    error = Color(0xFFF87171),
    onError = Color(0xFF1F0909),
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
