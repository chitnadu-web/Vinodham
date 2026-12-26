package com.devxrohan.nuvora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem as ExoItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.PlayerView
import com.lingjhf.vlc_player.NativeMediaStats
import com.lingjhf.vlc_player.NativePlaybackState
import com.lingjhf.vlc_player.NativeVlcPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.log10
import kotlin.math.roundToInt

/** Uses a second demuxer for clear adaptive sources VLC cannot start. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AdaptivePlaybackEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    options: List<String>,
    private var fit: String,
) {
    private val snapshot = MutableStateFlow(NativePlaybackState())
    val state = snapshot.asStateFlow()
    private val container = FrameLayout(context)
    private var nativeSync: Job? = null
    private val nativeDelegate = lazy {
        NativeVlcPlayer(context, options, fit).also { player ->
            container.addView(player.view, 0, ViewGroup.LayoutParams(-1, -1))
            nativeSync = scope.launch { player.state.collect { if (exo == null) snapshot.value = it } }
        }
    }
    private val native by nativeDelegate
    val view: View get() = container
    private var exo: ExoPlayer? = null
    private var exoView: PlayerView? = null
    private var captionStyle = textOnlyCaptionStyle(android.graphics.Color.WHITE, outline = true)
    private var captionRaise = 0f
    private var ticker: Job? = null
    private var enhancer: LoudnessEnhancer? = null
    private var requestedVolume = 100
    private var adaptiveVolume = 100
    private val manifestInfo = MutableStateFlow<AdaptiveManifestInfo?>(null)
    val adaptiveInfo = manifestInfo.asStateFlow()
    val usesMedia3: Boolean get() = exo != null
    private var audioId = -1
    private var subtitleId = -1
    private var rendered = false
    val hasRenderedAdaptiveFrame: Boolean get() = exo != null && rendered
    private var adaptiveHttpBytes: AtomicLong? = null
    private var reportAdaptive: (() -> Unit)? = null
    private var trackRevision = 0
    private var sidecarDelayUs = 0L
    @Volatile private var adaptiveAudioDelayUs = 0L
    private var torrentReadCursor: AtomicLong? = null

    suspend fun captureSwitchFrame(): Bitmap? {
        val surface = exoView?.videoSurfaceView
            ?: if (nativeDelegate.isInitialized()) native.videoTexture() else null
        if (surface == null || surface.width <= 0 || surface.height <= 0 ||
            container.width <= 0 || container.height <= 0) return null

        val scale = minOf(1f, 1280f / maxOf(container.width, container.height))
        val width = (surface.width * scale).roundToInt().coerceAtLeast(1)
        val height = (surface.height * scale).roundToInt().coerceAtLeast(1)
        val frame = when (surface) {
            is TextureView -> surface.takeIf { it.isAvailable }?.getBitmap(width, height)
            is SurfaceView -> if (surface.holder.surface.isValid) {
                suspendCancellableCoroutine { continuation ->
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        PixelCopy.request(surface, bitmap, { result ->
                            if (result == PixelCopy.SUCCESS && continuation.isActive) continuation.resume(bitmap)
                            else {
                                bitmap.recycle()
                                if (continuation.isActive) continuation.resume(null)
                            }
                        }, Handler(Looper.getMainLooper()))
                    } catch (_: IllegalArgumentException) {
                        bitmap.recycle()
                        continuation.resume(null)
                    }
                }
            } else null
            else -> null
        } ?: return null
        val origin = IntArray(2).also(container::getLocationInWindow)
        val offset = IntArray(2).also(surface::getLocationInWindow)
        val left = (offset[0] - origin[0]) * scale
        val top = (offset[1] - origin[1]) * scale
        return try {
            Bitmap.createBitmap((container.width * scale).roundToInt().coerceAtLeast(1),
                (container.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { viewport ->
                Canvas(viewport).apply {
                    drawColor(android.graphics.Color.BLACK)
                    drawBitmap(frame, null, RectF(left, top, left + width, top + height), null)
                }
            }
        } finally {
            frame.recycle()
        }
    }

    fun torrentReaderOffset(): Long? = torrentReadCursor?.get()?.takeIf { it > 0L }

    suspend fun open(
        uri: String, headers: Map<String, String>, options: List<String>, start: Long, keepPicture: Boolean,
        live: Boolean, useMedia3: Boolean = false, formatUrl: String = uri, qualityCap: Int = Int.MAX_VALUE,
        manualQualityHeight: Int? = null,
        audioLanguages: List<String> = emptyList(), metered: Boolean = false, bufferMb: Int? = null,
        autoPlay: Boolean = true, formatMime: String? = null, license: PlaybackLicense? = null,
        subtitlesOff: Boolean = false,
        videoDecoding: DecoderMode = DecoderMode.Automatic, audioDecoding: DecoderMode = DecoderMode.Automatic,
        diagnostics: PlaybackDiagnostics? = null,
        trackTorrentOffset: Boolean = false,
    ) {
        manifestInfo.value = null
        torrentReadCursor = null
        if (!useMedia3) {
            releaseAdaptive()
            diagnostics?.engine(media3 = false)
            native.view.visibility = View.VISIBLE
            snapshot.value = NativePlaybackState(state = "opening")
            native.open(uri, headers, options, start, keepPicture, live, autoPlay)
            return
        }
        if (nativeDelegate.isInitialized()) {
            native.stop()
            native.view.visibility = View.INVISIBLE
        }
        releaseAdaptive()
        snapshot.value = NativePlaybackState(state = "opening", isLive = live)
        rendered = false
        sidecarDelayUs = 0L
        trackRevision = 0
        audioId = -1
        subtitleId = -1
        val transferred = AtomicLong()
        val readCursor = if (trackTorrentOffset) AtomicLong(-1L).also { torrentReadCursor = it } else null
        val trackedReader = java.util.concurrent.atomic.AtomicReference<DataSource?>()
        adaptiveHttpBytes = transferred
        val http = OkHttpDataSource.Factory(playbackHttp).setDefaultRequestProperties(headers)
            .setTransferListener(object : TransferListener {
                override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                    if (readCursor != null && isNetwork && dataSpec.uri.toString() == uri) {
                        readCursor.set(dataSpec.position)
                        trackedReader.set(source)
                    }
                }
                override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                    if (isNetwork) transferred.addAndGet(bytesTransferred.toLong())
                    if (trackedReader.get() === source) readCursor?.addAndGet(bytesTransferred.toLong())
                }
            })
        val upstreamData = DefaultDataSource.Factory(context, http)
        val publicUrl = publicExtensionPage(uri)
        val useCache = license == null && !live && publicUrl != null && headers.keys.all { name ->
                name.equals("User-Agent", true) || name.equals("Referer", true)
            }
        val cache = if (useCache) withContext(Dispatchers.IO) { getCache(context.applicationContext) } else null
        val mediaData = if (cache == null) upstreamData else {
            val requestIdentity = playbackCacheKey(headers.toSortedMap(String.CASE_INSENSITIVE_ORDER).toString())
            val cached = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstreamData)
                .setCacheKeyFactory { spec -> playbackCacheKey(requestIdentity + ":" + spec.uri) }
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            MediaCacheRoutingFactory(upstreamData, cached, progressiveUrl = publicUrl.takeIf { formatMime == null })
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, if (metered) 20_000 else 40_000, 1_500, 3_000)
            .setBackBuffer(when {
                live -> 0
                metered -> 5_000
                formatMime != null -> 20_000
                else -> 15_000
            }, true)
            .setPrioritizeTimeOverSizeThresholds(false)
        bufferMb?.let { loadControl.setTargetBufferBytes(it.coerceIn(8, 512) * 1024 * 1024) }
        val sources = DefaultMediaSourceFactory(mediaData, IndexedMediaExtractors())
        if (license != null) {
            val local = license.localResponse
            val callback = if (local != null) LocalMediaDrmCallback(local) else
                HttpMediaDrmCallback(license.endpoint, license.headers.isNotEmpty(),
                    OkHttpDataSource.Factory(licenseHttp)).apply {
                    license.headers.forEach { (name, value) -> setKeyRequestProperty(name, value) }
                }
            val drm = DefaultDrmSessionManager.Builder()
                .setPlayClearSamplesWithoutKeys(true)
                .setMultiSession(local == null)
                .setKeyRequestParameters(license.keyRequestParameters)
                .setUuidAndExoMediaDrmProvider(license.scheme, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(callback)
            sources.setDrmSessionManagerProvider { drm }
        }
        val renderers = AdaptivePlaybackRenderers(context, videoDecoding, audioDecoding) { adaptiveAudioDelayUs }
        val trackSelector = DefaultTrackSelector(
            context,
            AdaptiveTrackSelection.Factory(
                /* minDurationForQualityIncreaseMs = */ 10_000,
                /* maxDurationForQualityDecreaseMs = */ 25_000,
                /* minDurationToRetainAfterDiscardMs = */ 25_000,
                /* bandwidthFraction = */ 0.7f,
            ),
        )
        val engine = ExoPlayer.Builder(context, renderers)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl.build())
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setMediaSourceFactory(sources)
            .build()
        exo = engine
        diagnostics?.let { log ->
            log.engine(media3 = true)
            var decoderName: String? = null
            var reportedDecoder: Pair<String, String>? = null
            var stallCount = 0
            var stallStart: Long? = null
            var stallMs = 0L
            fun logDecoder() {
                val name = decoderName ?: return
                val format = engine.videoFormat ?: return
                val mime = format.sampleMimeType ?: return
                if (reportedDecoder == (name to mime)) return
                reportedDecoder = name to mime
                val hardware = runCatching {
                    sequenceOf(false, true).mapNotNull { secure ->
                        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, false).firstOrNull { it.name == name }
                    }.firstOrNull()?.hardwareAccelerated
                }.getOrNull()
                log.decoder(name, hardware)
            }
            engine.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                    decoderName = name
                    logDecoder()
                }
                override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                    log.format(format.width, format.height, format.frameRate, format.bitrate)
                    logDecoder()
                }
                override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                    if (state == Player.STATE_BUFFERING && rendered && engine.playWhenReady) {
                        if (stallStart == null) {
                            stallStart = eventTime.realtimeMs
                            stallCount++
                        }
                    } else {
                        stallStart?.let { stallMs += (eventTime.realtimeMs - it).coerceAtLeast(0) }
                        stallStart = null
                    }
                }
            })
            reportAdaptive = {
                val counters = engine.videoDecoderCounters
                counters?.ensureUpdated()
                val pending = stallStart?.let { (android.os.SystemClock.elapsedRealtime() - it).coerceAtLeast(0) } ?: 0
                log.media3Summary(transferred.get(), counters?.renderedOutputBufferCount ?: 0,
                    counters?.droppedBufferCount ?: 0, stallCount, stallMs + pending)
            }
        }
        val surface = PlayerView(context).apply {
            useController = false
            resizeMode = fitMode(fit)
            subtitleView?.applyCaptionStyle()
            player = engine
        }
        exoView = surface
        container.addView(surface, ViewGroup.LayoutParams(-1, -1))
        // Keep PlayerView's cue listener, but lay captions out against the player viewport.
        surface.subtitleView?.let { subtitles ->
            (subtitles.parent as? ViewGroup)?.removeView(subtitles)
            container.addView(subtitles, ViewGroup.LayoutParams(-1, -1))
        }
        engine.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                rendered = true
                publish(engine)
            }

            override fun onTracksChanged(tracks: Tracks) {
                trackRevision++
                val heights = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { group ->
                    (0 until group.length).map { group.getTrackFormat(it).height }
                }.filter { it > 0 }.distinct().sortedDescending()
                // Single-quality streams should not advertise an ABR quality ladder.
                manifestInfo.value = if (heights.size > 1) AdaptiveManifestInfo(heights) else null
                audioId = selectedTrack(engine, C.TRACK_TYPE_AUDIO)
                subtitleId = selectedTrack(engine, C.TRACK_TYPE_TEXT)
                publish(engine)
            }

            override fun onEvents(player: Player, events: Player.Events) = publish(engine)

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                ticker?.cancel()
                ticker = if (isPlaying) scope.launch {
                    while (exo === engine && engine.isPlaying) {
                        delay(750)
                        publish(engine)
                    }
                } else null
                publish(engine)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (exo !== engine) return
                releaseEnhancer()
                applyAdaptiveVolume(engine, audioSessionId)
            }

            override fun onPlayerError(error: PlaybackException) = publish(engine)
        })
        engine.trackSelectionParameters = buildMedia3VideoParams(
            engine.trackSelectionParameters,
            engine.currentTracks,
            manualQualityHeight,
            qualityCap,
        ).buildUpon()
            .setPreferredAudioLanguages(*audioLanguages.toTypedArray())
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitlesOff)
            .build()

        val upstream = formatUrl.toHttpUrlOrNull()
        val mime = if (license != null) MimeTypes.APPLICATION_MPD else formatMime ?: when {
            upstream?.looksLikeDash() == true -> MimeTypes.APPLICATION_MPD
            upstream?.looksLikeHls() == true -> MimeTypes.APPLICATION_M3U8
            else -> null
        }
        val item = ExoItem.Builder().setUri(Uri.parse(uri)).setMimeType(mime)
        if (license != null) item.setDrmConfiguration(
            ExoItem.DrmConfiguration.Builder(license.scheme)
                .setLicenseUri(license.endpoint?.let(Uri::parse))
                .setLicenseRequestHeaders(license.headers)
                .build(),
        )
        if (!live) engine.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
        engine.setMediaItem(item.build(),
            if (live) C.TIME_UNSET else start)
        applyAdaptiveVolume(engine, engine.audioSessionId)
        engine.playWhenReady = autoPlay
        engine.prepare()
    }

    /**
     * Switches Media3 video quality in-place without restarting playback.
     * Returns true when applied live (Media3), or false when the caller must reopen (LibVLC).
     */
    fun setVideoQuality(manualHeight: Int?, autoCap: Int): Boolean {
        val engine = exo ?: return false
        engine.trackSelectionParameters = buildMedia3VideoParams(
            engine.trackSelectionParameters,
            engine.currentTracks,
            manualHeight,
            autoCap,
        )
        publish(engine)
        return true
    }

    private fun buildMedia3VideoParams(
        current: androidx.media3.common.TrackSelectionParameters,
        tracks: Tracks,
        manualHeight: Int?,
        autoCap: Int,
    ): androidx.media3.common.TrackSelectionParameters {
        val builder = current.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (manualHeight == null) {
            // Auto ABR: allow smooth upgrades/downgrades up to autoCap.
            return builder
                .setMinVideoSize(0, 0)
                .setMaxVideoSize(Int.MAX_VALUE, autoCap)
                .build()
        }
        // Manual quality lock: override matching video tracks when known, and pin min/max height as guard.
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            val matching = (0 until group.length).filter { idx ->
                group.isTrackSupported(idx) && group.getTrackFormat(idx).height == manualHeight
            }
            if (matching.isNotEmpty()) {
                builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, matching))
            }
        }
        return builder
            .setMinVideoSize(0, manualHeight)
            .setMaxVideoSize(Int.MAX_VALUE, manualHeight)
            .build()
    }

    private fun publish(engine: ExoPlayer) {
        if (exo !== engine) return
        val error = engine.playerError
        val playback = when {
            error != null -> "error"
            engine.playbackState == Player.STATE_ENDED -> "ended"
            engine.playbackState == Player.STATE_BUFFERING -> "buffering"
            engine.isPlaying -> "playing"
            engine.playbackState == Player.STATE_READY -> "paused"
            else -> "opening"
        }
        val duration = engine.duration.coerceAtLeast(0L)
        snapshot.value = NativePlaybackState(
            state = playback,
            position = engine.currentPosition.coerceAtLeast(0L),
            duration = duration,
            positionFraction = if (duration > 0) (engine.currentPosition.toDouble() / duration).toFloat() else null,
            isSeekable = engine.isCurrentMediaItemSeekable,
            isLive = engine.isCurrentMediaItemLive,
            audioTrack = audioId,
            subtitleTrack = subtitleId,
            trackRevision = trackRevision,
            playbackSpeed = engine.playbackParameters.speed,
            volume = adaptiveVolume,
            audioDelay = adaptiveAudioDelayUs,
            subtitleDelay = sidecarDelayUs,
            bufferingProgress = engine.bufferedPercentage.toDouble(),
            error = error?.errorCodeName,
            videoWidth = engine.videoSize.width,
            videoHeight = engine.videoSize.height,
        )
    }

    fun httpFailureStatus(): Int? =
        generateSequence<Throwable>(exo?.playerError) { it.cause }.take(8)
            .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode

    private fun tracks(engine: ExoPlayer, type: Int): List<Pair<Tracks.Group, Int>> =
        engine.currentTracks.groups.filter { it.type == type }.flatMap { group ->
            (0 until group.length).filter { index ->
                group.isTrackSupported(index, type == C.TRACK_TYPE_AUDIO)
            }.map { group to it }
        }

    private fun selectedTrack(engine: ExoPlayer, type: Int): Int =
        tracks(engine, type).indexOfFirst { (group, index) -> group.isTrackSelected(index) }

    private fun names(engine: ExoPlayer, type: Int): List<Pair<Int, String>> =
        tracks(engine, type).mapIndexed { index, (group, track) ->
            val format = group.getTrackFormat(track)
            index to (format.label ?: format.language ?: "Track ${index + 1}")
        }

    private fun select(engine: ExoPlayer, type: Int, id: Int) {
        val builder = engine.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
            .setTrackTypeDisabled(type, id < 0)
        tracks(engine, type).getOrNull(id)?.let { (group, track) ->
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track))
        }
        engine.trackSelectionParameters = builder.build()
    }

    fun setMeasuredDuration(ms: Long) {
        if (exo == null) native.setMeasuredDuration(ms)
    }

    fun bufferedFraction(): Float? = exo?.let { engine ->
        (engine.bufferedPercentage / 100f).coerceIn(0f, 1f)
    }

    fun bufferedPositionMs(): Long? = exo?.bufferedPosition?.coerceAtLeast(0)

    suspend fun play() = exo?.play() ?: native.play()
    suspend fun pause() = exo?.pause() ?: native.pause()
    suspend fun stop() {
        val engine = exo
        if (engine != null) engine.stop() else if (nativeDelegate.isInitialized()) native.stop()
    }

    suspend fun seekTo(ms: Long) = exo?.seekTo(ms) ?: native.seekTo(ms)
    suspend fun seekToFraction(fraction: Float) {
        val engine = exo
        if (engine == null) native.seekToFraction(fraction)
        else if (engine.duration > 0L) engine.seekTo((engine.duration * fraction).toLong())
    }

    suspend fun setFit(value: String) {
        fit = value
        if (nativeDelegate.isInitialized()) native.setFit(value)
        exoView?.resizeMode = fitMode(value)
    }

    suspend fun setSpeed(value: Float) = exo?.setPlaybackSpeed(value) ?: native.setSpeed(value)
    suspend fun setVolume(value: Int): Int {
        requestedVolume = value
        val engine = exo
        if (engine == null) {
            native.setVolume(value)
            return value
        }
        applyAdaptiveVolume(engine, engine.audioSessionId)
        return adaptiveVolume
    }

    private fun applyAdaptiveVolume(engine: ExoPlayer, sessionId: Int) {
        val baseVolume = requestedVolume.coerceIn(0, 100)
        adaptiveVolume = baseVolume
        engine.volume = baseVolume / 100f
        if (requestedVolume <= 100 || sessionId <= 0) {
            releaseEnhancer()
        } else {
            try {
                val effect = enhancer ?: LoudnessEnhancer(sessionId).also { enhancer = it }
                effect.setTargetGain((2000 * log10(requestedVolume / 100.0)).roundToInt())
                if (effect.setEnabled(true) == AudioEffect.SUCCESS) adaptiveVolume = requestedVolume
                else releaseEnhancer()
            } catch (_: RuntimeException) {
                releaseEnhancer()
            }
        }
        publish(engine)
    }

    private fun releaseEnhancer() {
        val effect = enhancer
        enhancer = null
        runCatching { effect?.release() }
    }

    suspend fun setAudioDelay(us: Long) {
        val offset = us.coerceIn(-5_000_000L, 5_000_000L)
        adaptiveAudioDelayUs = offset
        val engine = exo
        if (engine == null) native.setAudioDelay(offset)
        else publish(engine)
    }

    suspend fun setSubtitleDelay(us: Long) {
        val engine = exo
        if (engine == null) native.setSubtitleDelay(us) else {
            sidecarDelayUs = us
            publish(engine)
        }
    }

    suspend fun setSubtitleLook(textScale: Int, color: Int, backgroundColor: Int,
        backgroundOpacity: Int, outlineThickness: Int, raise: Double): Boolean {
        captionStyle = textOnlyCaptionStyle(color, outline = outlineThickness > 0)
        captionRaise = raise.toFloat().coerceIn(0f, .20f)
        if (exo == null) return native.setSubtitleLook(textScale, color, backgroundColor, backgroundOpacity, outlineThickness, raise)
        val subtitles = exoView?.subtitleView ?: return false
        subtitles.applyCaptionStyle()
        return true
    }

    private fun SubtitleView.applyCaptionStyle() {
        setApplyEmbeddedStyles(false)
        setStyle(captionStyle)
        setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION + captionRaise)
    }

    private fun textOnlyCaptionStyle(color: Int, outline: Boolean) = CaptionStyleCompat(
        color,
        android.graphics.Color.TRANSPARENT,
        android.graphics.Color.TRANSPARENT,
        if (outline) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
        android.graphics.Color.BLACK,
        null,
    )

    suspend fun getMediaStats(): NativeMediaStats {
        val engine = exo ?: return native.getMediaStats()
        val counters = engine.videoDecoderCounters
        counters?.ensureUpdated()
        return NativeMediaStats(
            readBytes = adaptiveHttpBytes?.get() ?: 0,
            decodedVideo = counters?.renderedOutputBufferCount ?: 0,
            displayedPictures = if (rendered) maxOf(1, counters?.renderedOutputBufferCount ?: 0) else 0,
            lostPictures = counters?.droppedBufferCount ?: 0,
        )
    }

    suspend fun getAudioTracks() = exo?.let { names(it, C.TRACK_TYPE_AUDIO) } ?: native.getAudioTracks()
    suspend fun getSubtitleTracks() = exo?.let { names(it, C.TRACK_TYPE_TEXT) } ?: native.getSubtitleTracks()

    suspend fun getTrackLanguages(): Pair<List<String?>, List<String?>> {
        val engine = exo ?: return native.getTrackLanguages()
        fun languages(type: Int) = tracks(engine, type).map { (group, track) -> group.getTrackFormat(track).language }
        return languages(C.TRACK_TYPE_AUDIO) to languages(C.TRACK_TYPE_TEXT)
    }

    suspend fun setAudioTrack(id: Int) = exo?.let { select(it, C.TRACK_TYPE_AUDIO, id) } ?: native.setAudioTrack(id)
    suspend fun setSubtitleTrack(id: Int) = exo?.let { select(it, C.TRACK_TYPE_TEXT, id) } ?: native.setSubtitleTrack(id)
    suspend fun addSubtitle(uri: String) {
        val engine = exo ?: return native.addSubtitle(uri)
        val media = engine.currentMediaItem ?: return
        val parsed = Uri.parse(uri)
        val mime = when (parsed.lastPathSegment?.substringAfterLast('.')?.lowercase()) {
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "xml", "dfxp" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        val config = ExoItem.SubtitleConfiguration.Builder(parsed).setMimeType(mime)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val position = engine.currentPosition
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        engine.setMediaItem(media.buildUpon().setSubtitleConfigurations(listOf(config)).build(), position)
        engine.prepare()
    }

    fun close() {
        nativeSync?.cancel()
        releaseAdaptive()
        if (nativeDelegate.isInitialized()) native.close()
    }

    private fun releaseAdaptive() {
        reportAdaptive?.invoke()
        reportAdaptive = null
        adaptiveHttpBytes = null
        ticker?.cancel()
        ticker = null
        exoView?.let { surface ->
            surface.player = null
            surface.subtitleView?.let(container::removeView)
            container.removeView(surface)
        }
        exoView = null
        val old = exo
        exo = null
        releaseEnhancer()
        old?.release()
    }

    companion object {
        private var sharedCache: SimpleCache? = null
        private val playbackHttp by lazy {
            AppNetwork.builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .followSslRedirects(false)
                .build()
        }

        private val licenseHttp by lazy {
            playbackHttp.newBuilder().followRedirects(false).addInterceptor { chain ->
                if (!chain.request().url.isHttps) throw java.io.IOException("DRM license requires HTTPS")
                chain.proceed(chain.request())
            }.build()
        }

        fun cacheBytes(context: Context): Long = getCache(context)?.cacheSpace ?: 0L

        fun clearVideoCache(context: Context) {
            getCache(context)?.let { cache -> cache.keys.toList().forEach(cache::removeResource) }
        }

        @Synchronized
        private fun getCache(context: Context): SimpleCache? = sharedCache ?: runCatching {
            SimpleCache(java.io.File(context.cacheDir, "adaptive-video"), LeastRecentlyUsedCacheEvictor(160L * 1024 * 1024),
                StandaloneDatabaseProvider(context))
        }.getOrNull()?.also { sharedCache = it }
    }

    private fun fitMode(fit: String) = when (fit) {
        "cover" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
}

/** Save reusable video bytes while keeping playlists and local subtitle files on their own transport. */
@androidx.annotation.OptIn(UnstableApi::class)
private class MediaCacheRoutingFactory(
    private val upstream: DataSource.Factory,
    private val cache: DataSource.Factory,
    private val progressiveUrl: okhttp3.HttpUrl?,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = object : DataSource {
        private var source: DataSource? = null
        private val listeners = mutableListOf<TransferListener>()

        override fun addTransferListener(listener: TransferListener) {
            listeners.add(listener)
            source?.addTransferListener(listener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val url = dataSpec.uri.toString().toHttpUrlOrNull()
            val extension = url?.encodedPath?.substringAfterLast('.')?.lowercase()
            val cacheable = url != null && (extension in mediaExtensions ||
                url == progressiveUrl && (extension == null || extension in setOf("bin", "video")))
            val opened = (if (cacheable) cache else upstream).createDataSource()
            source = opened
            listeners.forEach(opened::addTransferListener)
            return opened.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            checkNotNull(source).read(buffer, offset, length)

        override fun getUri(): Uri? = source?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()

        override fun close() {
            val opened = source
            source = null
            opened?.close()
        }
    }

    private companion object {
        val mediaExtensions = setOf("mp4", "m4v", "m4s", "m4a", "ts", "aac", "webm", "mkv", "mp3")
    }
}

private fun playbackCacheKey(value: String): String {
    val hash = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    return android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP)
}
