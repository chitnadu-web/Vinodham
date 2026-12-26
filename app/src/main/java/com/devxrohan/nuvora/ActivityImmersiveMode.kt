package com.devxrohan.nuvora

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

internal fun wantsImmersiveMode(playerOpen: Boolean, television: Boolean, fullScreenSetting: Boolean): Boolean =
    playerOpen || television && fullScreenSetting

@Composable
internal fun ActivityImmersiveMode(enabled: Boolean) {
    if (!enabled) return
    val view = LocalView.current
    val window = view.context.findActivity()?.window ?: return
    DisposableEffect(window, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        val behavior = controller.systemBarsBehavior
        val status = WindowInsetsCompat.Type.statusBars()
        val navigation = WindowInsetsCompat.Type.navigationBars()
        val previous = ViewCompat.getRootWindowInsets(view)
        val visible = (if (previous?.isVisible(status) != false) status else 0) or
            (if (previous?.isVisible(navigation) != false) navigation else 0)
        val previousCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode.also {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        } else 0
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.systemBarsBehavior = behavior
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = previousCutoutMode
                }
            }
            if (visible != 0) controller.show(visible)
        }
    }
}

/** Keep the orientation request across the resolver-to-player handoff. */
@Composable
internal fun PlaybackLandscapeReady(active: Boolean, television: Boolean): Boolean {
    if (!active || television) return true
    val activity = LocalView.current.context.findActivity() ?: return true
    val orientation = LocalConfiguration.current.orientation
    DisposableEffect(activity) {
        val previous = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { activity.requestedOrientation = previous }
    }
    return orientation == Configuration.ORIENTATION_LANDSCAPE
}
