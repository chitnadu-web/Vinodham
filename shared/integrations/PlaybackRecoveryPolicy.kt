package com.devxrohan.nuvora


internal enum class StallAction { None, Nudge, Recover }

internal class StallClock(private val elapsedMs: () -> Long = ::monotonicTimeMs) {
    private var lastTickMs: Long? = null
    private var lastPositionMs: Long? = null
    var stalledForMs: Long = 0L
        private set

    fun tick(positionMs: Long): Boolean {
        val now = elapsedMs()
        val last = lastTickMs
        lastTickMs = now
        val moved = lastPositionMs != null && positionMs != lastPositionMs
        lastPositionMs = positionMs
        if (moved) {
            stalledForMs = 0L
            return true
        }
        if (last == null) return false
        val elapsed = now - last
        if (elapsed > 0) stalledForMs += elapsed
        return false
    }

    fun restart() {
        lastTickMs = elapsedMs()
        stalledForMs = 0L
    }

    fun reset() {
        lastTickMs = null
        lastPositionMs = null
        stalledForMs = 0L
    }
}

internal class FirstFrameWatch(private val elapsedMs: () -> Long = ::monotonicTimeMs) {
    private var openedAtMs = elapsedMs()
    private var progressAtMs = openedAtMs
    private var lastStateRank = 0
    private var lastPrebuffer = -1.0
    private var lastReadBytes = 0L
    private var lastDemuxBytes = 0L
    private var lastDecodedVideo = 0
    private var lastDecodedAudio = 0

    fun restart() {
        openedAtMs = elapsedMs()
        progressAtMs = openedAtMs
        lastStateRank = 0
        lastPrebuffer = -1.0
        lastReadBytes = 0L
        lastDemuxBytes = 0L
        lastDecodedVideo = 0
        lastDecodedAudio = 0
    }

    fun sample(
        state: String,
        prebuffer: Double?,
        readBytes: Long,
        demuxReadBytes: Long,
        decodedVideo: Int,
        decodedAudio: Int,
    ): Boolean {
        val rank = when (state) {
            "opening" -> 1
            "buffering" -> 2
            "playing", "paused" -> 3
            else -> 0
        }
        val progress = rank > lastStateRank ||
            (prebuffer != null && prebuffer > lastPrebuffer) ||
            readBytes > lastReadBytes ||
            demuxReadBytes > lastDemuxBytes ||
            decodedVideo > lastDecodedVideo ||
            decodedAudio > lastDecodedAudio

        lastStateRank = maxOf(lastStateRank, rank)
        if (prebuffer != null) lastPrebuffer = maxOf(lastPrebuffer, prebuffer)
        lastReadBytes = maxOf(lastReadBytes, readBytes)
        lastDemuxBytes = maxOf(lastDemuxBytes, demuxReadBytes)
        lastDecodedVideo = maxOf(lastDecodedVideo, decodedVideo)
        lastDecodedAudio = maxOf(lastDecodedAudio, decodedAudio)

        if (progress) progressAtMs = elapsedMs()
        return progress
    }

    fun timedOut(idleLimitMs: Long = 30_000L, totalLimitMs: Long = 60_000L): Boolean {
        val now = elapsedMs()
        return (now - openedAtMs) >= totalLimitMs || (now - progressAtMs) >= idleLimitMs
    }
}

internal fun stallActionFor(
    stalledForMs: Long,
    hadFrames: Boolean,
    lastAction: StallAction,
    arriving: Boolean,
    afterSeek: Boolean,
    adaptive: Boolean,
): StallAction {
    var giveUpMs = STALL_RECOVER_AFTER_MS
    if (afterSeek && giveUpMs < STALL_RECOVER_AFTER_SEEK_MS) giveUpMs = STALL_RECOVER_AFTER_SEEK_MS
    if (arriving && giveUpMs < STALL_RECOVER_WHILE_ARRIVING_MS) giveUpMs = STALL_RECOVER_WHILE_ARRIVING_MS
    if (stalledForMs >= giveUpMs && lastAction != StallAction.Recover) return StallAction.Recover
    if (!hadFrames || arriving || adaptive) return StallAction.None
    val nudgeMs = if (afterSeek) STALL_NUDGE_AFTER_SEEK_MS else STALL_NUDGE_AFTER_MS
    if (stalledForMs >= nudgeMs && lastAction == StallAction.None) return StallAction.Nudge
    return StallAction.None
}

internal class PlaybackEndProgress {
    private var lastPositionMs = 0L
    private var lastDurationMs = 0L

    fun remember(positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L || positionMs !in 1L..durationMs) return
        lastPositionMs = positionMs
        lastDurationMs = durationMs
    }

    fun reset() {
        lastPositionMs = 0L
        lastDurationMs = 0L
    }

    fun isInterrupted(positionMs: Long, durationMs: Long, isLive: Boolean): Boolean {
        return !isLive && !hasReachedEnd(positionMs, durationMs)
    }

    fun hasReachedEnd(positionMs: Long, durationMs: Long): Boolean {
        // At EOF some VLC sources release their timing data before reporting the state.
        val duration = durationMs.takeIf { it > 0L } ?: lastDurationMs
        val position = positionMs.takeIf { it > 0L } ?: lastPositionMs
        val tolerance = (duration / 100).coerceIn(2_000L, 20_000L)
        return duration > 0L && position > 0L && position >= duration - tolerance
    }
}

internal fun nextFailoverIndex(
    from: Int,
    total: Int,
    tried: Set<Int>,
): Int? {
    if (total <= 0) return null
    for (step in 1..total) {
        val candidate = (from + step) % total
        if (candidate !in tried) return candidate
    }
    return null
}

internal const val STALL_NUDGE_AFTER_MS = 10_000L
internal const val STALL_RECOVER_AFTER_MS = 25_000L
internal const val STALL_NUDGE_AFTER_SEEK_MS = 20_000L
internal const val STALL_RECOVER_AFTER_SEEK_MS = 40_000L
internal const val STALL_RECOVER_WHILE_ARRIVING_MS = 60_000L
internal val RECOVERY_BACKOFF_MS = longArrayOf(1_000L, 3_000L)
internal const val HEALTHY_RESET_MS = 30_000L
internal const val SESSION_REOPEN_CAP = 8

private fun monotonicTimeMs() = System.nanoTime() / 1_000_000L
