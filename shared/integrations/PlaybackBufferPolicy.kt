package com.devxrohan.nuvora

import kotlin.math.ceil

internal val networkBufferChoicesMb = listOf(64, 128, 256, 512, 1024)

internal const val PLAYBACK_MIB = 1024L * 1024
private val sizeInLabel = Regex("""(\d+(?:[.,]\d+)?)\s*(gb|mb|gib|mib)\b""", RegexOption.IGNORE_CASE)
private val uhdInLabel = Regex("""\b(4k|uhd|2160[pi]?)\b""")
private val heightInLabel = Regex("""\b(\d{3,4})[pi]\b""")

private val adaptiveRungs = listOf(720, 1080, 1440, 2160)

internal fun adaptiveHeightForDevice(totalMb: Long?, lowRam: Boolean, panelHeight: Int, hardwareDecoding: Boolean): Int {
    val low = lowRam || (totalMb != null && totalMb in 1..2047)
    val deviceCap = when {
        !hardwareDecoding && low -> 720
        !hardwareDecoding -> 1080
        // 4K Android TVs, Google TV, Nvidia Shield, and Fire TV Stick 4K often have 2–4 GB RAM with 4K HW decoders.
        panelHeight >= 2160 -> 2160
        !low && (totalMb == null || totalMb >= 3072) -> 2160
        else -> 1080
    }
    val panelCap = if (panelHeight > 0) adaptiveRungs.firstOrNull { it >= panelHeight } ?: 2160 else 2160
    return minOf(deviceCap, panelCap)
}

internal fun stepDownAdaptiveHeight(currentCap: Int): Int? =
    adaptiveRungs.lastOrNull { it < currentCap }

internal const val VLC_DEFAULT_PREFETCH_BYTES = 16L * 1024 * 1024

internal data class PlaybackBufferPlan(
    val mediaOption: String,
    val capacityBytes: Long = VLC_DEFAULT_PREFETCH_BYTES,
)

internal fun networkBufferPlan(
    label: String,
    quality: Int?,
    adaptive: Boolean,
    totalMb: Long,
    freeMb: Long?,
    measuredRuntimeMs: Long?,
    runtimeMinutes: Int?,
    overrideMb: Int?,
    metered: Boolean,
    adaptiveMaxHeight: Int,
): PlaybackBufferPlan {
    val ramCapMb = (totalMb / 16).coerceIn(48, 1024)
    val capMb = if (freeMb != null && freeMb < 4 * ramCapMb) ramCapMb / 2 else ramCapMb
    val runtimeMs = measuredRuntimeMs?.takeIf { it > 0 } ?: runtimeMinutes?.toLong()?.times(60_000)
    val kbps = estimateBitrateKbps(label, quality, runtimeMs)
    val targetSeconds = when {
        metered -> 25
        adaptiveMaxHeight <= 1080 && kbps < 15_000 -> 45
        kbps >= 15_000 -> 90
        else -> 60
    }

    return if (adaptive) {
        val topKbps = bitrateForHeight(adaptiveMaxHeight, remux = false)
        val seconds = (overrideMb?.toLong() ?: capMb) * PLAYBACK_MIB * 8 / (topKbps * 1000L)
        val target = if (overrideMb == null) minOf(seconds, targetSeconds.toLong()) else seconds
        PlaybackBufferPlan(":adaptive-maxbuffer=${target.coerceAtLeast(10) * 1000}")
    } else {
        val wantedMb = ceil(targetSeconds * kbps * 1000.0 / 8 / PLAYBACK_MIB).toLong()
        val ringMb = overrideMb?.toLong() ?: wantedMb.coerceIn(16, capMb)
        PlaybackBufferPlan(":prefetch-buffer-size=${ringMb * 1024}", capacityBytes = ringMb * PLAYBACK_MIB)
    }
}

internal fun looksLikeAdaptiveVideo(path: String, query: String): Boolean =
    path.endsWith(".m3u8") || path.endsWith(".m3u") || path.endsWith(".mpd") ||
        ".m3u8" in query || ".mpd" in query

private fun estimateBitrateKbps(sourceLabel: String, quality: Int?, runtimeMs: Long?): Int {
    val label = sourceLabel.lowercase()
    val size = sizeInLabel.find(label)
    if (size != null && runtimeMs != null && runtimeMs >= 1000) {
        val (amount, unit) = size.destructured
        val count = amount.replace(',', '.').toDoubleOrNull()
        if (count != null && count.isFinite() && count > 0) {
            val bytes = count * if (unit.startsWith('g')) PLAYBACK_MIB * 1024 else PLAYBACK_MIB
            val kbps = bytes * 8 / (runtimeMs / 1000) / 1000
            if (kbps in 300.0..150_000.0) return kbps.toInt()
        }
    }
    val height = quality?.takeIf { it > 0 } ?: when {
        uhdInLabel.containsMatchIn(label) -> 2160
        else -> heightInLabel.find(label)?.groupValues?.get(1)?.toIntOrNull()
    }
    return height?.let { bitrateForHeight(it, remux = "remux" in label) } ?: 8000
}

private fun bitrateForHeight(height: Int, remux: Boolean): Int = when {
    height >= 2160 -> if (remux) 60_000 else 25_000
    height >= 1080 -> if (remux) 30_000 else 8000
    height >= 720 -> 4000
    else -> 2000
}
