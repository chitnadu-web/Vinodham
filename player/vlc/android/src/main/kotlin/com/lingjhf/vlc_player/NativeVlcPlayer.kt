package com.lingjhf.vlc_player

import android.content.Context
import android.os.SystemClock
import kotlin.math.abs
import android.view.View
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

data class NativePlaybackState(
    val state: String = "idle",
    val position: Long = 0,
    val duration: Long = 0,
    val positionFraction: Float? = null,
    val pictureHeld: Boolean = false,
    val isSeekable: Boolean = false,
    val isLive: Boolean = false,
    val audioTrack: Int = -1,
    val subtitleTrack: Int = -1,
    val trackRevision: Int = 0,
    val playbackSpeed: Float = 1f,
    val volume: Int = 100,
    val audioDelay: Long = 0L,
    val subtitleDelay: Long = 0L,
    val bufferingProgress: Double? = null,
    val error: String? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
)

data class NativeMediaStats(
    val available: Boolean = false,
    val readBytes: Long = 0L,
    val demuxReadBytes: Long = 0L,
    val decodedVideo: Int = 0,
    val decodedAudio: Int = 0,
    val displayedPictures: Int = 0,
    val lostPictures: Int = 0,
    val demuxCorrupted: Int = 0,
    val demuxDiscontinuity: Int = 0,
)

/** Android host for the original libVLC player implementation. */
class NativeVlcPlayer(context: Context, options: List<String> = emptyList(), fit: String = "contain") {
    private val player = VlcPlayerPlatformView(
        context, 0L, ArrayList(options), fit, VlcRenderTarget.VideoLayout(context), onDispose = { _, _ -> },
    )
    private val snapshot = MutableStateFlow(NativePlaybackState())
    private var durationCapMs: Long? = null
    private var measuredDurationMs: Long? = null
    private var liveOpenedAtMs: Long? = null
    private var liveWindowAtJoinMs: Long? = null
    private var liveWindowCountsFromJoin = false
    val state = snapshot.asStateFlow()
    val view: View get() = checkNotNull(player.getView())
    fun videoTexture(): android.view.TextureView? = player.visibleVideoTexture()

    init {
        VlcFontWarmup.startIfNeeded(context.applicationContext)
        player.observe { raw ->
            val event = raw as? Map<*, *> ?: return@observe
            val size = event["videoSize"] as? Map<*, *>
            val reportedDuration = (event["duration"] as? Number)?.toLong() ?: 0L
            checkDurationCap(reportedDuration)
            val position = (event["position"] as? Number)?.toLong() ?: 0L
            val rawFraction = (event["positionFraction"] as? Number)?.toFloat()
            snapshot.value = NativePlaybackState(
                state = event["state"] as? String ?: "idle",
                position = position,
                duration = durationCapMs?.let { minOf(it, reportedDuration) } ?: reportedDuration,
                positionFraction = liveWindowFraction(rawFraction, reportedDuration, position),
                pictureHeld = event["pictureHeld"] == true,
                isSeekable = event["isSeekable"] == true,
                isLive = event["isLive"] == true,
                audioTrack = (event["audioTrack"] as? Number)?.toInt() ?: -1,
                subtitleTrack = (event["subtitleTrack"] as? Number)?.toInt() ?: -1,
                trackRevision = (event["trackRevision"] as? Number)?.toInt() ?: 0,
                playbackSpeed = (event["playbackSpeed"] as? Number)?.toFloat() ?: 1f,
                volume = (event["volume"] as? Number)?.toInt() ?: 100,
                audioDelay = (event["audioDelay"] as? Number)?.toLong() ?: 0L,
                subtitleDelay = (event["subtitleDelay"] as? Number)?.toLong() ?: 0L,
                bufferingProgress = (event["bufferingProgress"] as? Number)?.toDouble(),
                error = event["errorDescription"] as? String,
                videoWidth = (size?.get("width") as? Number)?.toInt() ?: 0,
                videoHeight = (size?.get("height") as? Number)?.toInt() ?: 0,
            )
        }
    }

    suspend fun open(uri: String, headers: Map<String, String> = emptyMap(), options: List<String> = emptyList(),
                     start: Long = 0, keepPicture: Boolean = false, live: Boolean = false, autoPlay: Boolean = true) {
        durationCapMs = null
        measuredDurationMs = null
        liveOpenedAtMs = if (live) SystemClock.elapsedRealtime() else null
        liveWindowAtJoinMs = null
        liveWindowCountsFromJoin = false
        snapshot.value = NativePlaybackState(state = "opening")
        call { player.setSource(uri, headers, options + vlcHeaderOptions(headers), start, keepPicture, autoPlay, it) }
    }
    private fun liveWindowFraction(raw: Float?, windowMs: Long, positionMs: Long): Float? {
        val openedAt = liveOpenedAtMs ?: return raw
        if (raw == null || windowMs <= 0) return raw
        if (liveWindowAtJoinMs == null && raw > 0f) {
            liveWindowCountsFromJoin = abs(windowMs * raw.toDouble() - positionMs) < 1000
            liveWindowAtJoinMs = windowMs
        }
        val joinedWindowMs = liveWindowAtJoinMs ?: return raw
        if (!liveWindowCountsFromJoin) return raw
        val windowStartMs = joinedWindowMs + (SystemClock.elapsedRealtime() - openedAt) - windowMs
        return ((positionMs - windowStartMs).toDouble() / windowMs).coerceIn(0.0, 1.0).toFloat()
    }

    fun setMeasuredDuration(milliseconds: Long) {
        measuredDurationMs = milliseconds
        val current = snapshot.value
        checkDurationCap(current.duration)
        durationCapMs?.let { snapshot.value = current.copy(duration = minOf(current.duration, it)) }
    }

    private fun checkDurationCap(reportedDuration: Long) {
        val measured = measuredDurationMs ?: return
        if (reportedDuration - measured > 1_000) durationCapMs = measured
    }

    suspend fun play() { call(player::play) }
    suspend fun pause() { call(player::pause) }
    suspend fun stop() { call(player::stop) }
    suspend fun seekTo(milliseconds: Long) { call { player.seekTo(milliseconds, it) } }
    suspend fun seekToFraction(value: Float) { call { player.seekToFraction(value, it) } }
    suspend fun setFit(value: String) { call { player.setFit(value, it) } }
    suspend fun setSpeed(value: Float) { call { player.setPlaybackSpeed(value, it) } }
    suspend fun setVolume(value: Int) { call { player.setVolume(value, it) } }
    suspend fun setAudioDelay(microseconds: Long) { call { player.setAudioDelay(microseconds, it) } }
    suspend fun setSubtitleDelay(microseconds: Long) { call { player.setSubtitleDelay(microseconds, it) } }
    suspend fun setSubtitleLook(
        textScale: Int,
        color: Int,
        backgroundColor: Int,
        backgroundOpacity: Int,
        outlineThickness: Int,
        raise: Double,
    ): Boolean = call {
        player.setSubtitleLook(
            VlcNativeSubtitles.Look(
                textScale = textScale,
                color = color,
                backgroundColor = backgroundColor,
                backgroundOpacity = backgroundOpacity,
                outlineThickness = outlineThickness,
                raise = raise,
            ),
            it,
        )
    } == true

    suspend fun getMediaStats(): NativeMediaStats {
        val raw = call(player::getMediaStats) as? Map<*, *> ?: return NativeMediaStats()
        return NativeMediaStats(
            available = raw["available"] == true,
            readBytes = (raw["readBytes"] as? Number)?.toLong() ?: 0L,
            demuxReadBytes = (raw["demuxReadBytes"] as? Number)?.toLong() ?: 0L,
            decodedVideo = (raw["decodedVideo"] as? Number)?.toInt() ?: 0,
            decodedAudio = (raw["decodedAudio"] as? Number)?.toInt() ?: 0,
            displayedPictures = (raw["displayedPictures"] as? Number)?.toInt() ?: 0,
            lostPictures = (raw["lostPictures"] as? Number)?.toInt() ?: 0,
            demuxCorrupted = (raw["demuxCorrupted"] as? Number)?.toInt() ?: 0,
            demuxDiscontinuity = (raw["demuxDiscontinuity"] as? Number)?.toInt() ?: 0,
        )
    }

    suspend fun getAudioTracks(): List<Pair<Int, String>> = tracks(call(player::getAudioTracks))
    suspend fun getSubtitleTracks(): List<Pair<Int, String>> = tracks(call(player::getSubtitleTracks))
    suspend fun getTrackLanguages(): Pair<List<String?>, List<String?>> {
        val media = call(player::getMediaInfo) as? Map<*, *>
        fun languages(key: String): List<String?> = (media?.get(key) as? List<*>).orEmpty().map {
            (it as? Map<*, *>)?.get("language") as? String
        }
        return languages("audioTracks") to languages("subtitleTracks")
    }

    suspend fun setAudioTrack(id: Int) { call { player.setAudioTrack(id, it) } }
    suspend fun setSubtitleTrack(id: Int) {
        if (id < 0) call(player::disableSubtitle) else call { player.setSubtitleTrack(id, it) }
    }
    suspend fun addSubtitle(uri: String) { call { player.addSubtitle(uri, it) } }

    fun close() {
        player.observe(null)
        player.dispose()
    }

    private fun tracks(value: Any?): List<Pair<Int, String>> = (value as? List<*>).orEmpty().mapNotNull { raw ->
        val track = raw as? Map<*, *> ?: return@mapNotNull null
        val id = (track["id"] as? Number)?.toInt() ?: return@mapNotNull null
        id to (track["name"] as? String ?: id.toString())
    }

    private suspend fun call(action: (VlcResult) -> Unit): Any? = suspendCancellableCoroutine { pending ->
        action(object : VlcResult {
            override fun success(result: Any?) {
                if (pending.isActive) pending.resume(result)
            }

            override fun error(code: String, message: String?, details: Any?) {
                if (pending.isActive) pending.resumeWithException(IllegalStateException(message ?: code))
            }
        })
    }
}


private fun vlcHeaderOptions(headers: Map<String, String>): List<String> {
    var userAgent: String? = null
    var referer: String? = null
    for ((name, value) in headers) {
        if (value.isEmpty() || '\r' in value || '\n' in value) continue
        when (name.trim().lowercase()) {
            "user-agent" -> if (userAgent == null) userAgent = value
            "referer", "referrer" -> if (referer == null) referer = value
        }
    }
    return buildList {
        userAgent?.let { add(":http-user-agent=$it") }
        referer?.let { add(":http-referrer=$it") }
    }
}
