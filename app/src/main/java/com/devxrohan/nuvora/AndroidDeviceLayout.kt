package com.devxrohan.nuvora

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal enum class BrowseLayout(val label: String, val labelResource: Int) {
    Auto("Automatic", R.string.setup_auto),
    Mobile("Mobile", R.string.setup_mobile),
    Television("TV", R.string.setup_tv),
}
internal val LocalBrowseLayout = staticCompositionLocalOf { BrowseLayout.Auto }

internal val tabletLayoutWidth = 600.dp

internal fun isTelevision(context: Context, configuration: Configuration = context.resources.configuration): Boolean {
    val mode = configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
    val features = context.packageManager
    return mode == Configuration.UI_MODE_TYPE_TELEVISION ||
        features.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        features.hasSystemFeature("android.hardware.type.television") ||
        features.hasSystemFeature("amazon.hardware.fire_tv")
}

@Composable
internal fun usesTelevisionLayout(): Boolean {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return when (LocalBrowseLayout.current) {
        BrowseLayout.Auto -> remember(context, configuration.uiMode) { isTelevision(context, configuration) }
        BrowseLayout.Mobile -> false
        BrowseLayout.Television -> true
    }
}

internal fun allowsPlaybackOrientation(context: Context, configuration: Configuration, television: Boolean): Boolean =
    !television && !(Build.VERSION.SDK_INT >= 36 && context.applicationInfo.targetSdkVersion >= 36 &&
        configuration.smallestScreenWidthDp >= tabletLayoutWidth.value)
