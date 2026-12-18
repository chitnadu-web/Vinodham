package com.devxrohan.nuvora

import kotlin.math.ceil

/** Interpolates between VLC position reports and stops when the reports stop advancing. */
internal class SubtitlePlaybackClock {
    private var positionMs = 0L
    private var anchorMs = 0L
    private var aliveMs = 0L
    private var floorMs = 0L
    private var lastPositionMs: Long? = null
    private var rate = 0.0
    private var behindReports = 0

    fun report(position: Long, now: Long, speed: Double, reset: Boolean = false) {
        val nextRate = speed.takeIf { it.isFinite() && it > 0 } ?: 0.0
        val last = lastPositionMs
        lastPositionMs = position
        if (last == null || reset) {
            reanchor(position, now, nextRate, position)
            return
        }
        val previousReading = read(now)
        if (nextRate != rate) {
            reanchor(position, now, nextRate, position)
            return
        }
        if (last == position) return

        if (position < previousReading - 750 * maxOf(rate, 1.0)) {
            if (++behindReports >= 2) reanchor(position, now, nextRate, position)
            return
        }
        reanchor(position, now, nextRate, previousReading)
    }

    fun read(now: Long): Long {
        val elapsed = (minOf(now, aliveMs + MAX_RUN_ON_MS) - anchorMs).coerceAtLeast(0)
        return maxOf(floorMs, positionMs + (elapsed * rate).toLong())
    }

    fun timeUntil(target: Long, now: Long): Long? {
        if (target <= read(now)) return 0
        if (rate <= 0) return null
        val arrival = anchorMs + ceil((target - positionMs) / rate).toLong()
        return (arrival - now).coerceAtLeast(1).takeIf { arrival <= aliveMs + MAX_RUN_ON_MS }
    }

    private fun reanchor(position: Long, now: Long, speed: Double, floor: Long) {
        positionMs = position
        floorMs = floor
        anchorMs = now
        aliveMs = now
        rate = speed
        behindReports = 0
    }

    private companion object {
        const val MAX_RUN_ON_MS = 1000L
    }
}
