package com.cutline.app.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.Surface
import androidx.annotation.OptIn
import androidx.compose.runtime.withFrameNanos
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.cutline.app.effects.EffectChainBuilder
import com.cutline.app.effects.EffectsRepository
import com.cutline.app.effects.InstalledEffectPackage
import com.cutline.app.effects.toKeyframePointMap
import com.cutline.app.logging.CutlineLogger
import com.cutline.app.media.ClipTimeProcessor
import com.cutline.app.media.PrerenderState
import com.cutline.app.ui.timeline.KeyframeEvaluator
import com.cutline.app.ui.timeline.TimeCurveMath
import com.cutline.app.ui.timeline.TimelineMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.cutline_ffi.FfiClipTransform
import uniffi.cutline_ffi.FfiKeyframeTrack
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiTrack
import uniffi.cutline_ffi.FfiTrackKind
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToLong

private data class ActiveClipRef(
    val track: FfiTrack,
    val clip: FfiTimelineClip,
    val nextClipOnTrack: FfiTimelineClip?,
    val asset: FfiMediaAsset,
    val sourcePosMs: Long,
    val timelineEndMs: Long,
    val mediaPath: String,
    val effectiveSpeed: Float = clip.speed.coerceIn(0.25f, 4.0f),
    val effectiveSourceInMs: Long = clip.sourceInMs.toLong(),
    val effectiveSourceOutMs: Long = clip.sourceOutMs.toLong(),
    val usingProcessedTimeFile: Boolean = false,
)

private data class ScrubRequest(
    val assetId: String,
    val sourcePath: String,
    val sourcePosMs: Long,
    val exactOnly: Boolean,
)

private class ActiveAudioSlot(
    val clipId: String,
    val mediaPath: String,
    val sourceInMs: Long,
    val sourceOutMs: Long,
    val player: ExoPlayer,
    var speed: Float,
    var muted: Boolean,
)

@OptIn(UnstableApi::class)
class TimelinePlaybackController(
    context: Context,
    private val scope: CoroutineScope,
    private val effectsRepository: EffectsRepository? = null,
    private val clipTimeProcessor: ClipTimeProcessor? = null,
) {
    private val appContext: Context = context.applicationContext

    private val _playheadMs = MutableStateFlow(0L)
    val playheadMs: StateFlow<Long> = _playheadMs.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    private val _isVideoVisible = MutableStateFlow(false)
    val isVideoVisible: StateFlow<Boolean> = _isVideoVisible.asStateFlow()

    val hasActiveVideo: StateFlow<Boolean> = _isVideoVisible.asStateFlow()

    private val _videoSurfaceReady = MutableStateFlow(false)
    val videoSurfaceReady: StateFlow<Boolean> = _videoSurfaceReady.asStateFlow()

    private val _playingPrerender = MutableStateFlow(false)
    val playingPrerender: StateFlow<Boolean> = _playingPrerender.asStateFlow()

    private var snapshot: FfiTimelineSnapshot? = null
    private var useProxies: Boolean = true
    private var prerenderReady: PrerenderState.Ready? = null
    private var installedEffects: Map<String, InstalledEffectPackage> = emptyMap()
    private val liveEffectParams = ConcurrentHashMap<String, AtomicReference<FloatArray>>()
    private val liveClipTransforms = ConcurrentHashMap<String, AtomicReference<FfiClipTransform>>()
    private val liveClipKeyframes =
        ConcurrentHashMap<String, AtomicReference<Map<String, List<KeyframeEvaluator.Point>>>>()
    private var playbackJob: Job? = null

    private val scrubRequests = MutableStateFlow<ScrubRequest?>(null)
    private var scrubCollectorJob: Job? = null
    private var lastFastScrubMs: Long = 0L

    private val retrieverMutex = Mutex()
    private val retrieverPool = LinkedHashMap<String, MediaMetadataRetriever>(8, 0.75f, true)

    private val frameCache = object : LruCache<String, Bitmap>(20 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var isReleased: Boolean = false

    private var attachedSurface: Surface? = null

    // Ping-pong dual ExoPlayer instances: primary renders to TextureView, standby pre-cues next clip.
    private var primaryPlayer: ExoPlayer? = null
    private var standbyPlayer: ExoPlayer? = null
    private var activeVideoKey: String? = null
    private var standbyVideoKey: String? = null
    private var activeVideoClipSpeed: Float = 1.0f
    private var activeVideoMuted: Boolean = false

    private val audioSlots = mutableMapOf<String, ActiveAudioSlot>()

    init {
        scrubCollectorJob = scope.launch {
            scrubRequests.collectLatest { req ->
                if (req == null || _isPlaying.value) return@collectLatest

                if (!req.exactOnly) {
                    val now = SystemClock.uptimeMillis()
                    val elapsed = now - lastFastScrubMs
                    if (elapsed < SCRUB_THROTTLE_MS) {
                        delay(SCRUB_THROTTLE_MS - elapsed)
                    }
                    if (!isActive || _isPlaying.value) return@collectLatest

                    lastFastScrubMs = SystemClock.uptimeMillis()
                    val fastFrame = decodePooledFrame(
                        assetId = req.assetId,
                        sourcePath = req.sourcePath,
                        sourcePosMs = req.sourcePosMs,
                        exact = false,
                    )
                    if (isActive && !_isPlaying.value && _isVideoVisible.value && fastFrame != null) {
                        _previewBitmap.value = fastFrame
                    }

                    delay(EXACT_DEBOUNCE_MS)
                    if (!isActive || _isPlaying.value) return@collectLatest
                }

                val exactFrame = decodePooledFrame(
                    assetId = req.assetId,
                    sourcePath = req.sourcePath,
                    sourcePosMs = req.sourcePosMs,
                    exact = true,
                )
                if (isActive && !_isPlaying.value && _isVideoVisible.value && exactFrame != null) {
                    _previewBitmap.value = exactFrame
                }
            }
        }
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (isReleased) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post {
                if (!isReleased) block()
            }
        }
    }

    fun updatePlaybackContext(
        nextSnapshot: FfiTimelineSnapshot,
        proxiesEnabled: Boolean,
        readyPrerender: PrerenderState.Ready?,
    ) {
        if (isReleased) return
        runOnMain {
            val activeBefore = findActiveVideoClip(_playheadMs.value)
            val prevTransform = activeBefore?.clip?.id?.let { liveClipTransforms[it]?.get() }
            val prevKeyframes = activeBefore?.clip?.id?.let { liveClipKeyframes[it]?.get() }
            snapshot = nextSnapshot
            useProxies = proxiesEnabled
            prerenderReady = readyPrerender
            refreshInstalledEffectsLocked()

            val maxDuration = nextSnapshot.totalDurationMs.toLong()
            if (_playheadMs.value > maxDuration && maxDuration >= 0L) {
                _playheadMs.value = maxDuration
            }

            if (_isPlaying.value) {
                syncPlayback(_playheadMs.value, forceSeek = false)
            } else {
                val activeVideo = findActiveVideoClip(_playheadMs.value)
                _isVideoVisible.value = activeVideo != null
                if (activeVideo == null) {
                    _videoSurfaceReady.value = false
                    _previewBitmap.value = null
                } else {
                    val key = clipKey(activeVideo)
                    val clipOffsetMs =
                        (activeVideo.sourcePosMs - activeVideo.clip.sourceInMs.toLong())
                            .coerceAtLeast(0L)
                    val animatedChanged = prevTransform != liveClipTransforms[activeVideo.clip.id]?.get() ||
                        prevKeyframes != liveClipKeyframes[activeVideo.clip.id]?.get()
                    if (activeVideoKey != null && activeVideoKey != key && _videoSurfaceReady.value) {
                        acquirePlayerForClip(
                            activeVideo = activeVideo,
                            key = key,
                            clipOffsetMs = clipOffsetMs,
                            playWhenReady = false,
                            seekParameters = SeekParameters.EXACT,
                        )
                    } else if (animatedChanged && _videoSurfaceReady.value && activeVideoKey == key) {
                        val player = primaryPlayer
                        if (player != null) {
                            player.setSeekParameters(SeekParameters.EXACT)
                            player.seekTo(clipOffsetMs)
                        }
                    } else if (!_videoSurfaceReady.value) {
                        requestScrubPreview(_playheadMs.value, exactOnly = true)
                    }
                }
            }
        }
    }

    fun reloadInstalledEffects() {
        if (isReleased) return
        runOnMain {
            refreshInstalledEffectsLocked()
            if (_isPlaying.value) {
                syncPlayback(_playheadMs.value, forceSeek = false)
            } else {
                val activeVideo = findActiveVideoClip(_playheadMs.value) ?: return@runOnMain
                val key = clipKey(activeVideo)
                if (activeVideoKey != key) {
                    val clipOffsetMs =
                        (activeVideo.sourcePosMs - activeVideo.clip.sourceInMs.toLong())
                            .coerceAtLeast(0L)
                    acquirePlayerForClip(
                        activeVideo = activeVideo,
                        key = key,
                        clipOffsetMs = clipOffsetMs,
                        playWhenReady = false,
                        seekParameters = SeekParameters.EXACT,
                    )
                }
            }
        }
    }

    /**
     * Updates shader uniform parameters for [instanceId] in-place for zero-lag slider scrubbing
     * and nudges ExoPlayer by a frame when paused so changes show immediately in the preview.
     */
    fun updateLiveEffectParam(
        effectId: String,
        instanceId: String,
        params: Map<String, Float>,
    ) {
        if (isReleased) return
        val pkg = installedEffects[effectId] ?: return
        val packed = EffectChainBuilder.packParams(pkg.manifest, params)
        val ref = liveEffectParams.getOrPut(instanceId) { AtomicReference(packed) }
        ref.set(packed)

        if (!_isPlaying.value) {
            runOnMain {
                val activeVideo = findActiveVideoClip(_playheadMs.value) ?: return@runOnMain
                if (activeVideo.clip.effects.any { it.id == instanceId && it.enabled }) {
                    val player = primaryPlayer ?: return@runOnMain
                    if (activeVideoKey == clipKey(activeVideo)) {
                        val offsetMs =
                            (activeVideo.sourcePosMs - activeVideo.clip.sourceInMs.toLong())
                                .coerceAtLeast(0L)
                        player.setSeekParameters(SeekParameters.EXACT)
                        player.seekTo(offsetMs)
                    }
                }
            }
        }
    }

    /**
     * Updates spatial transform & opacity in-place for zero-lag gesture/slider updates,
     * attaching [TransformOpacityGlEffect] cleanly when leaving identity defaults.
     */
    fun updateLiveClipTransform(
        clipId: String,
        transform: FfiClipTransform,
    ) {
        if (isReleased) return
        liveClipTransforms.getOrPut(clipId) { AtomicReference(transform) }.set(transform)
        nudgePausedVideoForClip(clipId)
    }

    /**
     * Updates keyframe tracks in-place for real-time curve & slider updates while paused.
     */
    fun updateLiveClipKeyframes(
        clipId: String,
        tracks: List<FfiKeyframeTrack>,
    ) {
        if (isReleased) return
        val pointMap = tracks.toKeyframePointMap()
        liveClipKeyframes.getOrPut(clipId) { AtomicReference(pointMap) }.set(pointMap)
        nudgePausedVideoForClip(clipId)
    }

    private fun nudgePausedVideoForClip(clipId: String) {
        if (!_isPlaying.value) {
            runOnMain {
                val activeVideo = findActiveVideoClip(_playheadMs.value) ?: return@runOnMain
                if (activeVideo.clip.id != clipId) return@runOnMain
                val key = clipKey(activeVideo)
                val clipOffsetMs =
                    (activeVideo.sourcePosMs - activeVideo.clip.sourceInMs.toLong())
                        .coerceAtLeast(0L)
                if (activeVideoKey != key || !_videoSurfaceReady.value) {
                    acquirePlayerForClip(
                        activeVideo = activeVideo,
                        key = key,
                        clipOffsetMs = clipOffsetMs,
                        playWhenReady = false,
                        seekParameters = SeekParameters.EXACT,
                    )
                } else {
                    val player = primaryPlayer ?: return@runOnMain
                    player.setSeekParameters(SeekParameters.EXACT)
                    player.seekTo(clipOffsetMs)
                }
            }
        }
    }

    private fun refreshInstalledEffectsLocked() {
        val repo = effectsRepository ?: return
        val loaded = repo.listInstalledPackages().associateBy { it.manifest.id }
        installedEffects = loaded

        // Keep live AtomicReference maps synchronized with clip parameters, transforms & keyframes
        val current = snapshot ?: return
        for (track in current.tracks) {
            if (track.kind != FfiTrackKind.VIDEO) continue
            for (clip in track.clips) {
                liveClipTransforms.getOrPut(clip.id) { AtomicReference(clip.transform) }.set(clip.transform)
                val pointMap = clip.keyframes.toKeyframePointMap()
                liveClipKeyframes.getOrPut(clip.id) { AtomicReference(pointMap) }.set(pointMap)
                for (inst in clip.effects) {
                    val pkg = loaded[inst.effectId] ?: continue
                    val packed = EffectChainBuilder.packParams(pkg.manifest, inst.params)
                    liveEffectParams.getOrPut(inst.id) { AtomicReference(packed) }.set(packed)
                }
            }
        }
    }

    fun attachVideoSurface(surface: Surface) {
        if (isReleased) return
        runOnMain {
            attachedSurface = surface
            runCatching {
                primaryPlayer?.setVideoSurface(surface)
            }.onFailure { err ->
                CutlineLogger.e("ExoPlayer", "attachVideoSurface failed", err)
            }
        }
    }

    fun detachVideoSurface() {
        if (isReleased) return
        runOnMain {
            attachedSurface = null
            _videoSurfaceReady.value = false
            runCatching {
                primaryPlayer?.setVideoSurface(null)
            }.onFailure { err ->
                CutlineLogger.w("ExoPlayer", "detachVideoSurface failed", err)
            }
        }
    }

    fun seekTo(ms: Long) {
        if (isReleased) return
        runOnMain {
            val maxDuration = snapshot?.totalDurationMs?.toLong() ?: 0L
            val clamped = ms.coerceIn(0L, maxDuration.coerceAtLeast(0L))
            _playheadMs.value = clamped
            if (_isPlaying.value) {
                syncPlayback(clamped, forceSeek = true)
            } else {
                requestScrubPreview(clamped, exactOnly = false)
            }
        }
    }

    /**
     * Steps the playhead instantaneously by [deltaFrames] using exact project FPS frame math
     * and renders the paused target frame directly on ExoPlayer with [SeekParameters.EXACT].
     */
    fun stepFrames(deltaFrames: Int) {
        if (isReleased) return
        runOnMain {
            if (_isPlaying.value) {
                stopPlaybackLoopAndPausePlayers(preservePausedFrame = true)
            }
            scrubRequests.value = null

            val fps = (snapshot?.meta?.fps ?: 30u).toDouble().coerceAtLeast(1.0)
            val maxDurationMs = snapshot?.totalDurationMs?.toLong()?.coerceAtLeast(0L) ?: 0L
            val newPlayheadMs = TimelineMath.stepFrameTimeMs(
                currentMs = _playheadMs.value,
                deltaFrames = deltaFrames,
                fps = fps,
                maxDurationMs = maxDurationMs,
            )

            _playheadMs.value = newPlayheadMs

            val activeVideo = findActiveVideoClip(newPlayheadMs)
            if (activeVideo == null) {
                _isVideoVisible.value = false
                _videoSurfaceReady.value = false
                _previewBitmap.value = null
                primaryPlayer?.let {
                    it.playWhenReady = false
                    it.pause()
                }
                activeVideoKey = null
                preCueNextVideo(afterTimeMs = newPlayheadMs)
                return@runOnMain
            }

            _isVideoVisible.value = true
            if (activeVideo.asset.isStillImage) {
                _videoSurfaceReady.value = false
                primaryPlayer?.let {
                    it.playWhenReady = false
                    it.pause()
                }
                activeVideoKey = null
                requestScrubPreview(newPlayheadMs, exactOnly = true)
                return@runOnMain
            }

            val key = clipKey(activeVideo)
            val clipOffsetMs = (activeVideo.sourcePosMs - activeVideo.effectiveSourceInMs).coerceAtLeast(0L)

            val currentPrimary = primaryPlayer
            val player = if (activeVideoKey == key && currentPrimary != null) {
                currentPrimary
            } else {
                acquirePlayerForClip(
                    activeVideo = activeVideo,
                    key = key,
                    clipOffsetMs = clipOffsetMs,
                    playWhenReady = false,
                    seekParameters = SeekParameters.EXACT,
                )
            } ?: return@runOnMain

            attachedSurface?.let { player.setVideoSurface(it) }
            player.playWhenReady = false
            player.setSeekParameters(SeekParameters.EXACT)
            player.seekTo(clipOffsetMs)

            // Ensure paused Surface frame replaces any stale scrub Bitmap immediately once ready.
            if (_videoSurfaceReady.value) {
                _previewBitmap.value = null
            }

            val timeToEndMs = activeVideo.timelineEndMs - newPlayheadMs
            if (timeToEndMs <= PRE_CUE_LOOKAHEAD_MS) {
                preCueNextVideo(afterTimeMs = activeVideo.timelineEndMs)
            }
        }
    }

    fun togglePlayPause() {
        if (isReleased) return
        if (_isPlaying.value) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        if (isReleased) return
        runOnMain {
            val currentSnapshot = snapshot ?: return@runOnMain
            val totalMs = currentSnapshot.totalDurationMs.toLong()
            if (totalMs <= 0L) return@runOnMain

            if (_playheadMs.value >= totalMs) {
                _playheadMs.value = 0L
            }

            CutlineLogger.d("ExoPlayer", "Play started at ${_playheadMs.value}ms")
            scrubRequests.value = null
            _isPlaying.value = true
            syncPlayback(_playheadMs.value, forceSeek = true)

            playbackJob?.cancel()
            playbackJob = scope.launch(Dispatchers.Main) {
                var lastNanos = 0L
                while (isActive && _isPlaying.value && !isReleased) {
                    withFrameNanos { frameNanos ->
                        if (lastNanos == 0L) {
                            lastNanos = frameNanos
                            return@withFrameNanos
                        }
                        val deltaMs = ((frameNanos - lastNanos) / 1_000_000L).coerceIn(0L, 100L)
                        lastNanos = frameNanos
                        if (deltaMs <= 0L) return@withFrameNanos

                        val duration = snapshot?.totalDurationMs?.toLong() ?: 0L
                        val nextMs = _playheadMs.value + deltaMs
                        if (nextMs >= duration) {
                            _playheadMs.value = duration
                            pause()
                        } else {
                            _playheadMs.value = nextMs
                            syncPlayback(nextMs, forceSeek = false)
                        }
                    }
                }
            }
        }
    }

    fun pause() {
        if (isReleased) return
        runOnMain {
            val wasPlaying = _isPlaying.value
            stopPlaybackLoopAndPausePlayers(preservePausedFrame = true)
            val hasClip = findActiveVideoClip(_playheadMs.value) != null
            _isVideoVisible.value = hasClip
            if (!hasClip) {
                _videoSurfaceReady.value = false
                _previewBitmap.value = null
            } else if (!wasPlaying && !_videoSurfaceReady.value) {
                requestScrubPreview(_playheadMs.value, exactOnly = true)
            } else if (hasClip && _videoSurfaceReady.value) {
                _previewBitmap.value = null
            }
        }
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        playbackJob?.cancel()
        playbackJob = null
        scrubCollectorJob?.cancel()
        scrubCollectorJob = null
        _isPlaying.value = false
        _isVideoVisible.value = false
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseAllPlayers()
        } else {
            mainHandler.post { releaseAllPlayers() }
        }
        scope.launch(Dispatchers.IO) {
            retrieverMutex.withLock {
                retrieverPool.values.forEach { r -> runCatching { r.release() } }
                retrieverPool.clear()
            }
        }
        frameCache.evictAll()
    }

    private fun stopPlaybackLoopAndPausePlayers(preservePausedFrame: Boolean) {
        playbackJob?.cancel()
        playbackJob = null
        _isPlaying.value = false
        _playingPrerender.value = false
        if (!preservePausedFrame) {
            _videoSurfaceReady.value = false
        }
        primaryPlayer?.let {
            it.playWhenReady = false
            it.pause()
        }
        standbyPlayer?.let {
            it.playWhenReady = false
        }
        releaseAllAudioSlots()
    }

    private fun resolveVideoPath(asset: FfiMediaAsset): String {
        val proxy = asset.proxyPath
        if (useProxies && !proxy.isNullOrBlank() && File(proxy).exists()) {
            return proxy
        }
        return asset.sourcePath
    }

    private fun computeSourcePosMs(clip: FfiTimelineClip, playheadMs: Long): Long {
        val start = clip.timelineStartMs.toLong()
        val localMs = (playheadMs - start).coerceAtLeast(0L)
        val sourceSpan = (clip.sourceOutMs - clip.sourceInMs).toLong().coerceAtLeast(1L)
        val offset = TimeCurveMath.mapTimelineToSourceOffsetMs(
            localTimelineMs = localMs,
            sourceSpanMs = sourceSpan,
            constantSpeed = clip.speed,
            ramp = clip.speedRamp,
            reversed = clip.reversed,
        )
        return (clip.sourceInMs.toLong() + offset).coerceIn(clip.sourceInMs.toLong(), clip.sourceOutMs.toLong())
    }

    private fun buildVideoActiveRef(
        track: FfiTrack,
        clip: FfiTimelineClip,
        nextClipOnTrack: FfiTimelineClip?,
        asset: FfiMediaAsset,
        timeMs: Long,
    ): ActiveClipRef {
        val start = clip.timelineStartMs.toLong()
        val clipDur = clip.timelineDurationMs.toLong().coerceAtLeast(1L)
        val end = start + clipDur
        if (asset.isStillImage) {
            return ActiveClipRef(
                track = track,
                clip = clip,
                nextClipOnTrack = nextClipOnTrack,
                asset = asset,
                sourcePosMs = 0L,
                timelineEndMs = end,
                mediaPath = asset.sourcePath,
                effectiveSpeed = 1.0f,
                effectiveSourceInMs = 0L,
                effectiveSourceOutMs = clipDur,
                usingProcessedTimeFile = false,
            )
        }
        val processedFile = clipTimeProcessor?.resolveReadyFile(clip, asset)
        if (processedFile != null) {
            val localMs = (timeMs - start).coerceIn(0L, (clipDur - 1L).coerceAtLeast(0L))
            return ActiveClipRef(
                track = track,
                clip = clip,
                nextClipOnTrack = nextClipOnTrack,
                asset = asset,
                sourcePosMs = localMs,
                timelineEndMs = end,
                mediaPath = processedFile.absolutePath,
                effectiveSpeed = 1.0f,
                effectiveSourceInMs = 0L,
                effectiveSourceOutMs = clipDur,
                usingProcessedTimeFile = true,
            )
        }
        val safeSpeed = if (clip.speed.isFinite()) clip.speed.coerceIn(0.25f, 4.0f) else 1.0f
        return ActiveClipRef(
            track = track,
            clip = clip,
            nextClipOnTrack = nextClipOnTrack,
            asset = asset,
            sourcePosMs = computeSourcePosMs(clip, timeMs).coerceIn(
                clip.sourceInMs.toLong(),
                (clip.sourceOutMs.toLong() - 1L).coerceAtLeast(clip.sourceInMs.toLong()),
            ),
            timelineEndMs = end,
            mediaPath = resolveVideoPath(asset),
            effectiveSpeed = safeSpeed,
            effectiveSourceInMs = clip.sourceInMs.toLong(),
            effectiveSourceOutMs = clip.sourceOutMs.toLong(),
            usingProcessedTimeFile = false,
        )
    }

    private fun clipKey(ref: ActiveClipRef): String {
        val versions = installedEffects.mapValues { it.value.manifest.version }
        val hasLiveXform = liveClipTransforms[ref.clip.id]?.get()?.let {
            !EffectChainBuilder.isIdentityTransform(it)
        } ?: false
        val hasLiveXformKf = liveClipKeyframes[ref.clip.id]?.get()?.keys?.any {
            it.startsWith("transform.")
        } ?: false
        val fxSig = EffectChainBuilder.clipEffectSignature(
            clip = ref.clip,
            nextClipOnTrack = ref.nextClipOnTrack,
            installedPackageVersions = versions,
            hasLiveTransform = hasLiveXform,
            hasLiveTransformKeyframes = hasLiveXformKf,
        )
        return "${ref.clip.id}:${ref.mediaPath}:${ref.effectiveSourceInMs}:${ref.effectiveSourceOutMs}:$fxSig"
    }

    private fun findActiveVideoClip(timeMs: Long): ActiveClipRef? {
        val current = snapshot ?: return null
        val assetsById = current.assets.associateBy { it.id }

        for (track in current.tracks) {
            if (track.kind != FfiTrackKind.VIDEO) continue
            val sorted = track.clips.sortedBy { it.timelineStartMs }
            for ((idx, clip) in sorted.withIndex()) {
                val start = clip.timelineStartMs.toLong()
                val end = start + clip.timelineDurationMs.toLong()
                if (timeMs in start until end) {
                    val asset = assetsById[clip.assetId] ?: continue
                    return buildVideoActiveRef(
                        track = track,
                        clip = clip,
                        nextClipOnTrack = sorted.getOrNull(idx + 1),
                        asset = asset,
                        timeMs = timeMs,
                    )
                }
            }
        }
        return null
    }

    private fun findNextVideoClip(afterTimeMs: Long): ActiveClipRef? {
        val current = snapshot ?: return null
        val assetsById = current.assets.associateBy { it.id }
        var bestClip: FfiTimelineClip? = null
        var bestNextClip: FfiTimelineClip? = null
        var bestTrack: FfiTrack? = null

        for (track in current.tracks) {
            if (track.kind != FfiTrackKind.VIDEO) continue
            val sorted = track.clips.sortedBy { it.timelineStartMs }
            for ((idx, clip) in sorted.withIndex()) {
                val start = clip.timelineStartMs.toLong()
                if (start >= afterTimeMs) {
                    if (bestClip == null || start < bestClip.timelineStartMs.toLong()) {
                        bestClip = clip
                        bestNextClip = sorted.getOrNull(idx + 1)
                        bestTrack = track
                    }
                }
            }
        }
        val clip = bestClip ?: return null
        val track = bestTrack ?: return null
        val asset = assetsById[clip.assetId] ?: return null
        return buildVideoActiveRef(
            track = track,
            clip = clip,
            nextClipOnTrack = bestNextClip,
            asset = asset,
            timeMs = clip.timelineStartMs.toLong(),
        )
    }

    private fun findActiveAudioClips(timeMs: Long): List<ActiveClipRef> {
        val current = snapshot ?: return emptyList()
        val assetsById = current.assets.associateBy { it.id }
        val active = mutableListOf<ActiveClipRef>()

        for (track in current.tracks) {
            if (track.kind != FfiTrackKind.AUDIO) continue
            for (clip in track.clips) {
                val start = clip.timelineStartMs.toLong()
                val end = start + clip.timelineDurationMs.toLong()
                if (timeMs in start until end) {
                    val asset = assetsById[clip.assetId] ?: continue
                    val sourcePosMs = computeSourcePosMs(clip, timeMs)
                    if (sourcePosMs < clip.sourceOutMs.toLong()) {
                        active.add(
                            ActiveClipRef(
                                track = track,
                                clip = clip,
                                nextClipOnTrack = null,
                                asset = asset,
                                sourcePosMs = sourcePosMs,
                                timelineEndMs = end,
                                mediaPath = asset.sourcePath,
                            ),
                        )
                    }
                }
            }
        }
        return active
    }

    private fun requestScrubPreview(timeMs: Long, exactOnly: Boolean) {
        val activeVideo = findActiveVideoClip(timeMs)
        if (activeVideo == null) {
            _isVideoVisible.value = false
            _videoSurfaceReady.value = false
            _previewBitmap.value = null
            scrubRequests.value = null
            return
        }

        _isVideoVisible.value = true
        val bucketMs = if (exactOnly) {
            activeVideo.sourcePosMs
        } else {
            (activeVideo.sourcePosMs / 50L) * 50L
        }
        val key = frameCacheKey(activeVideo.mediaPath, bucketMs, exactOnly)
        frameCache.get(key)?.let { cached ->
            _previewBitmap.value = cached
            if (exactOnly) return
        }

        scrubRequests.value = ScrubRequest(
            assetId = activeVideo.mediaPath,
            sourcePath = activeVideo.mediaPath,
            sourcePosMs = activeVideo.sourcePosMs,
            exactOnly = exactOnly,
        )
    }

    private suspend fun decodePooledFrame(
        assetId: String,
        sourcePath: String,
        sourcePosMs: Long,
        exact: Boolean,
    ): Bitmap? {
        val bucketMs = if (exact) sourcePosMs else (sourcePosMs / 50L) * 50L
        val key = frameCacheKey(assetId, bucketMs, exact)
        frameCache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            if (!isReleased && sourcePath.endsWith(".png", ignoreCase = true) && File(sourcePath).exists()) {
                val bmp = runCatching { BitmapFactory.decodeFile(sourcePath) }.getOrNull()
                if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                    val out = if (exact) bmp else scaleBitmap(bmp, 480)
                    frameCache.put(key, out)
                    return@withContext out
                }
            }
            retrieverMutex.withLock {
                if (isReleased || !File(sourcePath).exists()) return@withLock null
                try {
                    val retriever = retrieverPool[sourcePath] ?: MediaMetadataRetriever().apply {
                        setDataSource(sourcePath)
                    }.also { created ->
                        if (retrieverPool.size >= MAX_RETRIEVER_POOL) {
                            val eldest = retrieverPool.entries.firstOrNull()
                            if (eldest != null) {
                                runCatching { eldest.value.release() }
                                retrieverPool.remove(eldest.key)
                            }
                        }
                        retrieverPool[sourcePath] = created
                    }

                    val timeUs = sourcePosMs.coerceAtLeast(0L) * 1000L
                    val option = if (exact) {
                        MediaMetadataRetriever.OPTION_CLOSEST
                    } else {
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    }

                    val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        val dim = if (exact) 720 else 480
                        retriever.getScaledFrameAtTime(timeUs, option, dim, dim)
                    } else {
                        retriever.getFrameAtTime(timeUs, option)?.let { raw ->
                            if (exact) raw else scaleBitmap(raw, 480)
                        }
                    }

                    if (frame != null && frame.width > 0 && frame.height > 0) {
                        frameCache.put(key, frame)
                        frame
                    } else {
                        null
                    }
                } catch (t: Throwable) {
                    CutlineLogger.w("ScrubDecoder", "Frame decode failed for $sourcePath @ ${sourcePosMs}ms", t)
                    retrieverPool.remove(sourcePath)?.let { runCatching { it.release() } }
                    null
                }
            }
        }
    }

    private fun activeReadyPrerender(timeMs: Long): PrerenderState.Ready? {
        val ready = prerenderReady ?: return null
        val rev = snapshot?.timelineRevision ?: 0uL
        val workArea = snapshot?.workArea ?: return null
        if (ready.revision != rev) return null
        if (ready.startMs != workArea.startMs.toLong() || ready.endMs != workArea.endMs.toLong()) return null
        if (timeMs !in ready.startMs until ready.endMs) return null
        if (!File(ready.filePath).exists()) return null
        return ready
    }

    private fun syncPlayback(timeMs: Long, forceSeek: Boolean) {
        val ready = activeReadyPrerender(timeMs)
        if (ready != null) {
            _playingPrerender.value = true
            releaseAllAudioSlots()
            syncPrerenderVideo(ready, timeMs, forceSeek)
        } else {
            _playingPrerender.value = false
            syncLiveAudio(timeMs, forceSeek)
            syncLiveVideo(timeMs, forceSeek)
        }
    }

    private fun syncPrerenderVideo(
        ready: PrerenderState.Ready,
        timeMs: Long,
        forceSeek: Boolean,
    ) {
        _isVideoVisible.value = true
        val key = "prerender:${ready.revision}:${ready.filePath}"
        val offsetMs = (timeMs - ready.startMs).coerceAtLeast(0L)
        val player = ensurePrimaryPlayer()

        if (activeVideoKey != key) {
            activeVideoKey = key
            _videoSurfaceReady.value = false
            player.setSeekParameters(SeekParameters.DEFAULT)
            player.setVideoEffects(emptyList())
            val item = MediaItem.fromUri(Uri.fromFile(File(ready.filePath)))
            player.setMediaItem(item)
            player.playbackParameters = PlaybackParameters(1.0f)
            player.volume = 1f
            player.seekTo(offsetMs)
            player.prepare()
            player.playWhenReady = true
        } else {
            player.setSeekParameters(SeekParameters.DEFAULT)
            if (forceSeek) {
                player.seekTo(offsetMs)
            }
            if (!player.playWhenReady) {
                player.playWhenReady = true
            }
        }
    }

    private fun syncLiveVideo(timeMs: Long, forceSeek: Boolean) {
        val activeVideo = findActiveVideoClip(timeMs)
        if (activeVideo == null) {
            // In a gap: hide video layer immediately and pre-cue the next clip on standby.
            _isVideoVisible.value = false
            _videoSurfaceReady.value = false
            _previewBitmap.value = null
            primaryPlayer?.let {
                it.playWhenReady = false
                it.pause()
            }
            activeVideoKey = null
            preCueNextVideo(afterTimeMs = timeMs)
            return
        }

        _isVideoVisible.value = true
        if (activeVideo.asset.isStillImage) {
            _videoSurfaceReady.value = false
            primaryPlayer?.let {
                it.playWhenReady = false
                it.pause()
            }
            activeVideoKey = null
            requestScrubPreview(timeMs, exactOnly = true)
            val timeToEndMs = activeVideo.timelineEndMs - timeMs
            if (timeToEndMs <= PRE_CUE_LOOKAHEAD_MS) {
                preCueNextVideo(afterTimeMs = activeVideo.timelineEndMs)
            }
            return
        }

        val key = clipKey(activeVideo)
        val clipOffsetMs = (activeVideo.sourcePosMs - activeVideo.effectiveSourceInMs).coerceAtLeast(0L)
        val speed = activeVideo.effectiveSpeed
        val muted = activeVideo.track.muted

        if (activeVideoKey != key) {
            acquirePlayerForClip(
                activeVideo = activeVideo,
                key = key,
                clipOffsetMs = clipOffsetMs,
                playWhenReady = true,
                seekParameters = SeekParameters.DEFAULT,
            )
        } else {
            val player = ensurePrimaryPlayer()
            player.setSeekParameters(SeekParameters.DEFAULT)
            if (abs(activeVideoClipSpeed - speed) > 0.01f) {
                activeVideoClipSpeed = speed
                player.playbackParameters = PlaybackParameters(speed)
            }
            if (activeVideoMuted != muted) {
                activeVideoMuted = muted
                player.volume = if (muted) 0f else 1f
            }
            if (forceSeek) {
                player.seekTo(clipOffsetMs)
            }
            if (!player.playWhenReady) {
                player.playWhenReady = true
            }
        }

        // Pre-cue the upcoming clip on standby ~500 ms before the current clip ends.
        val timeToEndMs = activeVideo.timelineEndMs - timeMs
        if (timeToEndMs <= PRE_CUE_LOOKAHEAD_MS) {
            preCueNextVideo(afterTimeMs = activeVideo.timelineEndMs)
        }
    }

    /**
     * Promotes [standbyPlayer] via ping-pong surface swap if it already pre-cued [key],
     * avoiding codec teardown/reinit at cut boundaries.
     */
    private fun acquirePlayerForClip(
        activeVideo: ActiveClipRef,
        key: String,
        clipOffsetMs: Long,
        playWhenReady: Boolean,
        seekParameters: SeekParameters,
    ): ExoPlayer? {
        if (isReleased) return null
        if (activeVideo.asset.isStillImage || !File(activeVideo.mediaPath).exists()) {
            if (!File(activeVideo.mediaPath).exists()) {
                CutlineLogger.w("ExoPlayer", "Media file missing: ${activeVideo.mediaPath}")
            }
            return null
        }
        val speed = activeVideo.effectiveSpeed
        val muted = activeVideo.track.muted

        val currentStandby = standbyPlayer
        if (standbyVideoKey == key && currentStandby != null) {
            val oldPrimary = primaryPlayer
            oldPrimary?.let { old ->
                old.playWhenReady = false
                old.pause()
                old.setVideoSurface(null)
            }
            primaryPlayer = currentStandby
            standbyPlayer = oldPrimary
            standbyVideoKey = activeVideoKey

            activeVideoKey = key
            activeVideoClipSpeed = speed
            activeVideoMuted = muted
            _videoSurfaceReady.value = true

            attachedSurface?.let { currentStandby.setVideoSurface(it) }
            currentStandby.setSeekParameters(seekParameters)
            currentStandby.playbackParameters = PlaybackParameters(speed)
            currentStandby.volume = if (muted) 0f else 1f
            // Preserve the pre-cued buffered frame at sourceInMs unless starting deep inside the clip.
            if (clipOffsetMs > CUT_SEEK_TOLERANCE_MS || seekParameters == SeekParameters.EXACT) {
                currentStandby.seekTo(clipOffsetMs)
            }
            currentStandby.playWhenReady = playWhenReady
            return currentStandby
        }

        val player = ensurePrimaryPlayer()
        activeVideoKey = key
        activeVideoClipSpeed = speed
        activeVideoMuted = muted
        _videoSurfaceReady.value = false

        val item = buildClippedMediaItem(
            path = activeVideo.mediaPath,
            sourceInMs = activeVideo.effectiveSourceInMs,
            sourceOutMs = activeVideo.effectiveSourceOutMs,
        )
        val clipForEffects = if (activeVideo.usingProcessedTimeFile) {
            activeVideo.clip.copy(speed = 1.0f)
        } else {
            activeVideo.clip
        }
        val clipEffects = EffectChainBuilder.buildClipEffects(
            clip = clipForEffects,
            nextClipOnTrack = activeVideo.nextClipOnTrack,
            installedPackages = installedEffects,
            liveParamsOverride = liveEffectParams,
            liveTransformOverride = liveClipTransforms,
            liveKeyframesOverride = liveClipKeyframes,
        )
        runCatching {
            player.setSeekParameters(seekParameters)
            player.setVideoEffects(clipEffects)
            player.setMediaItem(item)
            player.playbackParameters = PlaybackParameters(speed)
            player.volume = if (muted) 0f else 1f
            player.seekTo(clipOffsetMs)
            player.prepare()
            player.playWhenReady = playWhenReady
        }.onFailure { err ->
            CutlineLogger.e("ExoPlayer", "Failed to prepare clip ${activeVideo.clip.id}", err)
        }
        return player
    }

    private fun preCueNextVideo(afterTimeMs: Long) {
        if (isReleased) return
        val next = findNextVideoClip(afterTimeMs) ?: return
        if (next.asset.isStillImage || !File(next.mediaPath).exists()) return
        val nextKey = clipKey(next)
        if (nextKey == activeVideoKey || nextKey == standbyVideoKey) return

        val standby = standbyPlayer ?: createVideoPlayer().also { standbyPlayer = it }
        runCatching {
            standby.playWhenReady = false
            standby.pause()
            standby.setVideoSurface(null)
            standby.setSeekParameters(SeekParameters.DEFAULT)
            val clipForEffects = if (next.usingProcessedTimeFile) {
                next.clip.copy(speed = 1.0f)
            } else {
                next.clip
            }
            val clipEffects = EffectChainBuilder.buildClipEffects(
                clip = clipForEffects,
                nextClipOnTrack = next.nextClipOnTrack,
                installedPackages = installedEffects,
                liveParamsOverride = liveEffectParams,
                liveTransformOverride = liveClipTransforms,
                liveKeyframesOverride = liveClipKeyframes,
            )
            standby.setVideoEffects(clipEffects)
            val item = buildClippedMediaItem(
                path = next.mediaPath,
                sourceInMs = next.effectiveSourceInMs,
                sourceOutMs = next.effectiveSourceOutMs,
            )
            val speed = next.effectiveSpeed
            standby.setMediaItem(item)
            standby.playbackParameters = PlaybackParameters(speed)
            standby.volume = if (next.track.muted) 0f else 1f
            standby.seekTo(0L)
            standby.prepare()
            standbyVideoKey = nextKey
        }.onFailure { err ->
            CutlineLogger.w("ExoPlayer", "Standby pre-cue failed for ${next.clip.id}", err)
        }
    }

    private fun ensurePrimaryPlayer(): ExoPlayer {
        primaryPlayer?.let { existing ->
            attachedSurface?.let { existing.setVideoSurface(it) }
            return existing
        }
        return createVideoPlayer().also { created ->
            attachedSurface?.let { created.setVideoSurface(it) }
            primaryPlayer = created
        }
    }

    private fun createVideoPlayer(): ExoPlayer {
        lateinit var created: ExoPlayer
        created = ExoPlayer.Builder(appContext).build().apply {
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!isReleased && created === primaryPlayer && _isVideoVisible.value) {
                        _videoSurfaceReady.value = true
                        _previewBitmap.value = null
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    CutlineLogger.e("ExoPlayer", "Video playback error (${error.errorCodeName})", error)
                    if (!isReleased && created === primaryPlayer) {
                        _videoSurfaceReady.value = false
                    }
                }
            })
        }
        return created
    }

    private fun syncLiveAudio(timeMs: Long, forceSeek: Boolean) {
        val activeRefs = findActiveAudioClips(timeMs)
        val activeIds = activeRefs.map { it.clip.id }.toSet()

        val staleIds = audioSlots.keys.filter { it !in activeIds }
        for (staleId in staleIds) {
            audioSlots.remove(staleId)?.player?.let { p ->
                p.playWhenReady = false
                p.release()
            }
        }

        for (ref in activeRefs) {
            if (!File(ref.mediaPath).exists()) continue
            val rawSpeed = ref.clip.speed
            val speed = if (rawSpeed.isFinite()) rawSpeed.coerceIn(0.25f, 4.0f) else 1.0f
            val muted = ref.track.muted
            val clipOffsetMs = (ref.sourcePosMs - ref.clip.sourceInMs.toLong()).coerceAtLeast(0L)
            val existing = audioSlots[ref.clip.id]

            if (existing == null ||
                existing.mediaPath != ref.mediaPath ||
                existing.sourceInMs != ref.clip.sourceInMs.toLong() ||
                existing.sourceOutMs != ref.clip.sourceOutMs.toLong()
            ) {
                runCatching { existing?.player?.release() }
                runCatching {
                    val player = ExoPlayer.Builder(appContext).build().apply {
                        addListener(object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) {
                                CutlineLogger.e("ExoPlayer", "Audio slot error for clip=${ref.clip.id}", error)
                            }
                        })
                        val item = buildClippedMediaItem(
                            path = ref.mediaPath,
                            sourceInMs = ref.clip.sourceInMs.toLong(),
                            sourceOutMs = ref.clip.sourceOutMs.toLong(),
                        )
                        setMediaItem(item)
                        playbackParameters = PlaybackParameters(speed)
                        volume = if (muted) 0f else 1f
                        seekTo(clipOffsetMs)
                        prepare()
                        playWhenReady = true
                    }
                    audioSlots[ref.clip.id] = ActiveAudioSlot(
                        clipId = ref.clip.id,
                        mediaPath = ref.mediaPath,
                        sourceInMs = ref.clip.sourceInMs.toLong(),
                        sourceOutMs = ref.clip.sourceOutMs.toLong(),
                        player = player,
                        speed = speed,
                        muted = muted,
                    )
                }.onFailure { err ->
                    CutlineLogger.e("ExoPlayer", "Failed creating audio slot for ${ref.clip.id}", err)
                }
            } else {
                if (abs(existing.speed - speed) > 0.01f) {
                    existing.speed = speed
                    existing.player.playbackParameters = PlaybackParameters(speed)
                }
                if (existing.muted != muted) {
                    existing.muted = muted
                    existing.player.volume = if (muted) 0f else 1f
                }
                if (forceSeek) {
                    existing.player.seekTo(clipOffsetMs)
                }
                if (!existing.player.playWhenReady) {
                    existing.player.playWhenReady = true
                }
            }
        }
    }

    private fun buildClippedMediaItem(
        path: String,
        sourceInMs: Long,
        sourceOutMs: Long,
    ): MediaItem {
        val safeStart = sourceInMs.coerceAtLeast(0L)
        val safeEnd = sourceOutMs.coerceAtLeast(safeStart + 1L)
        return MediaItem.Builder()
            .setUri(Uri.fromFile(File(path)))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(safeStart)
                    .setEndPositionMs(safeEnd)
                    .build(),
            )
            .build()
    }

    private fun releaseAllAudioSlots() {
        audioSlots.values.forEach { slot ->
            slot.player.playWhenReady = false
            slot.player.release()
        }
        audioSlots.clear()
    }

    private fun releaseAllPlayers() {
        releaseAllAudioSlots()
        primaryPlayer?.setVideoSurface(null)
        primaryPlayer?.release()
        primaryPlayer = null
        activeVideoKey = null
        standbyPlayer?.setVideoSurface(null)
        standbyPlayer?.release()
        standbyPlayer = null
        standbyVideoKey = null
    }

    private fun frameCacheKey(assetId: String, bucketMs: Long, exact: Boolean): String =
        "$assetId:${if (exact) "e" else "s"}:$bucketMs"

    private fun scaleBitmap(bitmap: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val w = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private companion object {
        const val SCRUB_THROTTLE_MS = 55L
        const val EXACT_DEBOUNCE_MS = 150L
        const val MAX_RETRIEVER_POOL = 6
        const val PRE_CUE_LOOKAHEAD_MS = 500L
        const val CUT_SEEK_TOLERANCE_MS = 40L
    }
}
