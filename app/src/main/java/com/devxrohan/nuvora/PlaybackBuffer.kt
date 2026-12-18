package com.devxrohan.nuvora

import android.app.ActivityManager
import android.content.Context
import android.net.Uri

internal fun deviceAdaptiveHeight(context: Context, panelHeight: Int, hardwareDecoding: Boolean): Int {
    val manager = context.getSystemService(ActivityManager::class.java)
    val totalMb = manager?.memoryInfo()?.totalMem?.div(PLAYBACK_MIB)
    return adaptiveHeightForDevice(totalMb, manager?.isLowRamDevice == true, panelHeight, hardwareDecoding)
}

internal fun preferredAdaptiveHeight(deviceCap: Int, quality: QualityPreference): Int {
    val height = when (quality) {
        QualityPreference.any -> deviceCap
        QualityPreference.q360 -> 360
        QualityPreference.q480 -> 480
        QualityPreference.q720 -> 720
        QualityPreference.q1080 -> 1080
        QualityPreference.q4k -> 2160
    }
    return minOf(deviceCap, height)
}

private fun ActivityManager.memoryInfo() = ActivityManager.MemoryInfo().also(::getMemoryInfo)

internal fun networkBufferPlan(
    context: Context,
    stream: StreamResult,
    measuredRuntimeMs: Long?,
    runtimeMinutes: Int?,
    overrideMb: Int?,
    metered: Boolean,
    adaptiveMaxHeight: Int,
): PlaybackBufferPlan? {
    val uri = Uri.parse(stream.url)
    if (uri.scheme?.lowercase() !in listOf("http", "https")) return null

    val memory = context.getSystemService(ActivityManager::class.java)?.memoryInfo()
    val totalMb = memory?.totalMem?.takeIf { it > 0 }?.div(PLAYBACK_MIB) ?: 4096L
    val freeMb = memory?.availMem?.takeIf { it > 0 }?.div(PLAYBACK_MIB)
    return networkBufferPlan(stream.source, stream.quality, looksLikeAdaptiveVideo(stream.url), totalMb, freeMb,
        measuredRuntimeMs, runtimeMinutes, overrideMb, metered, adaptiveMaxHeight)
}

internal fun looksLikeAdaptiveVideo(url: String): Boolean {
    val uri = Uri.parse(url)
    if (uri.scheme?.lowercase() !in listOf("http", "https")) return false
    return looksLikeAdaptiveVideo(uri.path.orEmpty().lowercase(), uri.encodedQuery.orEmpty().lowercase())
}
