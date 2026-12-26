package com.devxrohan.nuvora

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal object PlayerChromeStyle {
    val Edge = 16.dp
    val TvEdge = 48.dp
    val FocusWidth = 2.dp
    val FocusFill = VinodhamColors.Crimson.copy(alpha = 0.24f)
    val Foreground = VinodhamColors.TextPrimary
    val Track = Color(0x40FFFFFF)
    val Buffered = VinodhamColors.AmberSoft.copy(alpha = 0.55f)
    val Boost = VinodhamColors.Amber
    const val MotionMs = 160
}
