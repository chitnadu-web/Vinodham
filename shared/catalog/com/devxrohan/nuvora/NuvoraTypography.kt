package com.devxrohan.nuvora

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal fun nuvoraTypography(font: FontFamily): Typography {
    val type = Typography()
    return type.copy(
        displayLarge = type.displayLarge.copy(fontFamily = font, fontSize = 32.sp, fontWeight = FontWeight.Bold),
        displayMedium = type.displayMedium.copy(fontFamily = font, fontSize = 28.sp, fontWeight = FontWeight.Bold),
        displaySmall = type.displaySmall.copy(fontFamily = font, fontSize = 24.sp, fontWeight = FontWeight.Bold),
        headlineLarge = type.headlineLarge.copy(fontFamily = font),
        headlineMedium = type.headlineMedium.copy(fontFamily = font, fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
        headlineSmall = type.headlineSmall.copy(fontFamily = font),
        titleLarge = type.titleLarge.copy(fontFamily = font, fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = type.titleMedium.copy(fontFamily = font, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
        titleSmall = type.titleSmall.copy(fontFamily = font),
        bodyLarge = type.bodyLarge.copy(fontFamily = font, fontSize = 16.sp),
        bodyMedium = type.bodyMedium.copy(fontFamily = font, fontSize = 14.sp),
        bodySmall = type.bodySmall.copy(fontFamily = font, fontSize = 12.sp),
        labelLarge = type.labelLarge.copy(fontFamily = font, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
        labelMedium = type.labelMedium.copy(fontFamily = font),
        labelSmall = type.labelSmall.copy(fontFamily = font),
    )
}
