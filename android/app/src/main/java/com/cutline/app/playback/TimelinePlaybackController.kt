package com.cutline.app.playback

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import android.view.Surface
import androidx.annotation.OptIn
import androidx.compose.runtime.withFrameNanos
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.cutline.app.media.PrerenderState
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
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiTrack
import uniffi.cutline_ffi.FfiTrackKind
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

private data class ActiveClipRef(
    val track: FfiTrack,
    val clip: FfiTimelineClip,
    val asset: FfiMediaAsset,
    val sourcePosMs: Long,
    val timelineEndMs: Long,
    val mediaPath: String,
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
) {
    private val appContext: Context = context.applicationContext

    private val _playheadMs = MutableStateFlow(0L)
    val playheadMs: StateFlow<Long> = _playheadMs.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    private val _hasActiveVideo = MutableStateFlow(false)
    val hasActiveVideo: StateFlow<Boolean> = _hasActiveVideo.asStateFlow()

    private val _videoSurfaceReady = MutableStateFlow(false)
    val videoSurfaceReady: StateFlow<Boolean> = _videoSurfaceReady.asStateFlow()

    private val _playingPrerender = MutableStateFlow(false)
    val playingPrerender: StateFlow<Boolean> = _playingPrerender.asStateFlow()

    private var snapshot: FfiTimelineSnapshot? = null
    private var useProxies: Boolean = true
    private var prerenderReady: PrerenderState.Ready? = null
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

    private var attachedSurface: Surface? = null
    private var videoExoPlayer: ExoPlayer? = null
    private var activeVideoKey: String? = null
    private var activeVideoClipSpeed: Float = 1.0f
    private var activeVideoMuted: Boolean = false
    private var prewarmedPlayer: ExoPlayer? = null
    private var prewarmedClipKey: String? = null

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
                    if (isActive && !_isPlaying.value && fastFrame != null) {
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
                if (isActive && !_isPlaying.value && exactFrame != null) {
                    _previewBitmap.value = exactFrame
                }
            }
        }
    }

    fun updatePlaybackContext(
        nextSnapshot: FfiTimelineSnapshot,
        proxiesEnabled: Boolean,
        readyPrerender: PrerenderState.Ready?,
    ) {
        snapshot = nextSnapshot
        useProxies = proxiesEnabled
        prerenderReady = readyPrerender

        val maxDuration = nextSnapshot.totalDurationMs.toLong()
        if (_playheadMs.value > maxDuration && maxDuration >= 0L) {
            _playheadMs.value = maxDuration
        }

        if (_isPlaying.value) {
            syncPlayback(_playheadMs.value, forceSeek = false)
        } else {
            requestScrubPreview(_playheadMs.value, exactOnly = true)
        }
    }

    fun attachVideoSurface(surface: Surface) {
        attachedSurface = surface
        videoExoPlayer?.setVideoSurface(surface)
    }

    fun detachVideoSurface() {
        attachedSurface = null
        _videoSurfaceReady.value = false
        videoExoPlayer?.setVideoSurface(null)
    }

    fun seekTo(ms: Long) {
        val maxDuration = snapshot?.totalDurationMs?.toLong() ?: 0L
        val clamped = ms.coerceIn(0L, maxDuration.coerceAtLeast(0L))
        _playheadMs.value = clamped
        if (_isPlaying.value) {
            syncPlayback(clamped, forceSeek = true)
        } else {
            requestScrubPreview(clamped, exactOnly = false)
        }
    }

    fun stepFrames(deltaFrames: Int) {
        pause()
        val fps = (snapshot?.meta?.fps ?: 30u).toLong().coerceAtLeast(1L)
        val frameMs = (1000.0 / fps.toDouble()).roundToLong().coerceAtLeast(1L)
        val maxDuration = snapshot?.totalDurationMs?.toLong() ?: 0L
        val clamped = (_playheadMs.value + deltaFrames * frameMs).coerceIn(0L, maxDuration.coerceAtLeast(0L))
        _playheadMs.value = clamped
        requestScrubPreview(clamped, exactOnly = true)
    }

    fun togglePlayPause() {
        if (_isPlaying.value) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        val currentSnapshot = snapshot ?: return
        val totalMs = currentSnapshot.totalDurationMs.toLong()
        if (totalMs <= 0L) return

        if (_playheadMs.value >= totalMs) {
            _playheadMs.value = 0L
        }

        scrubRequests.value = null
        _isPlaying.value = true
        syncPlayback(_playheadMs.value, forceSeek = true)

        playbackJob?.cancel()
        playbackJob = scope.launch(Dispatchers.Main) {
            var lastNanos = 0L
            while (isActive && _isPlaying.value) {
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

    fun pause() {
        playbackJob?.cancel()
        playbackJob = null
        _isPlaying.value = false
        _playingPrerender.value = false
        _videoSurfaceReady.value = false
        pauseAndResetPlayers()
        requestScrubPreview(_playheadMs.value, exactOnly = true)
    }

    fun release() {
        playbackJob?.cancel()
        playbackJob = null
        scrubCollectorJob?.cancel()
        scrubCollectorJob = null
        _isPlaying.value = false
        releaseAllPlayers()
        scope.launch(Dispatchers.IO) {
            retrieverMutex.withLock {
                retrieverPool.values.forEach { r -> runCatching { r.release() } }
                retrieverPool.clear()
            }
        }
        frameCache.evictAll()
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
        return clip.sourceInMs.toLong() +
            ((playheadMs - start) * clip.speed.toDouble()).roundToLong()
    }

    private fun findActiveVideoClip(timeMs: Long): ActiveClipRef? {
        val current = snapshot ?: return null
        val assetsById = current.assets.associateBy { it.id }

        for (track in current.tracks) {
            if (track.kind != FfiTrackKind.VIDEO) continue
            for (clip in track.clips) {
                val start = clip.timelineStartMs.toLong()
                val end = start + clip.timelineDurationMs.toLong()
                if (timeMs in start until end) {
                    val asset = assetsById[clip.assetId] ?: continue
                    val sourcePosMs = computeSourcePosMs(clip, timeMs)
                    if (sourcePosMs < clip.sourceOutMs.toLong()) {
                        return ActiveClipRef(
                            track = track,
                            clip = clip,
                            asset = asset,
                            sourcePosMs = sourcePosMs,
                            timelineEndMs = end,
                            mediaPath = resolveVideoPath(asset),
                        )
                    }
                }
            }
        }
        return null
    }

    private fun findNextVideoClip(afterTimeMs: Long): ActiveClipRef? {
        val current = snapshot ?: return null
        val assetsById = current.assets.associateBy { it.id }
        var bestClip: FfiTimelineClip? = null
        var bestTrack: FfiTrack? = null

        for (track in current.tracks) {
            if (track.kind != FfiTrackKind.VIDEO) continue
            for (clip in track.clips) {
                val start = clip.timelineStartMs.toLong()
                if (start >= afterTimeMs) {
                    if (bestClip == null || start < bestClip.timelineStartMs.toLong()) {
                        bestClip = clip
                        bestTrack = track
                    }
                }
            }
        }
        val clip = bestClip ?: return null
        val track = bestTrack ?: return null
        val asset = assetsById[clip.assetId] ?: return null
        return ActiveClipRef(
            track = track,
            clip = clip,
            asset = asset,
            sourcePosMs = clip.sourceInMs.toLong(),
            timelineEndMs = clip.timelineStartMs.toLong() + clip.timelineDurationMs.toLong(),
            mediaPath = resolveVideoPath(asset),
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
            _hasActiveVideo.value = false
            _videoSurfaceReady.value = false
            _previewBitmap.value = null
            scrubRequests.value = null
            return
        }

        _hasActiveVideo.value = true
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
            retrieverMutex.withLock {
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

                    if (frame != null) {
                        frameCache.put(key, frame)
                    }
                    frame
                } catch (_: Exception) {
                    retrieverPool.remove(sourcePath)?.let { runCatching { it.release() } }
                    null
                }
            }
        }
    }

    private fun syncPlayback(timeMs: Long, forceSeek: Boolean) {
        val ready = prerenderReady
        val rev = snapshot?.timelineRevision ?: 0uL
        val workArea = snapshot?.workArea
        val canUsePrerender = ready != null &&
            ready.revision == rev &&
            workArea != null &&
            ready.startMs == workArea.startMs.toLong() &&
            ready.endMs == workArea.endMs.toLong() &&
            timeMs in ready.startMs until ready.endMs &&
            File(ready.filePath).exists()

        if (canUsePrerender && ready != null) {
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
        _hasActiveVideo.value = true
        val key = "prerender:${ready.revision}:${ready.filePath}"
        val offsetMs = (timeMs - ready.startMs).coerceAtLeast(0L)
        val player = ensureVideoPlayer()

        if (activeVideoKey != key) {
            activeVideoKey = key
            _videoSurfaceReady.value = false
            val item = MediaItem.fromUri(Uri.fromFile(File(ready.filePath)))
            player.setMediaItem(item)
            player.playbackParameters = PlaybackParameters(1.0f)
            player.volume = 1f
            player.seekTo(offsetMs)
            player.prepare()
            player.playWhenReady = true
        } else {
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
            _hasActiveVideo.value = false
            _videoSurfaceReady.value = false
            _previewBitmap.value = null
            videoExoPlayer?.let {
                it.playWhenReady = false
                it.pause()
            }
            activeVideoKey = null
            prewarmNextVideo(timeMs)
            return
        }

        _hasActiveVideo.value = true
        val key = "${activeVideo.clip.id}:${activeVideo.mediaPath}:${activeVideo.clip.sourceInMs}:${activeVideo.clip.sourceOutMs}"
        val clipOffsetMs = (activeVideo.sourcePosMs - activeVideo.clip.sourceInMs.toLong()).coerceAtLeast(0L)
        val speed = activeVideo.clip.speed.coerceIn(0.25f, 4.0f)
        val muted = activeVideo.track.muted

        if (activeVideoKey != key) {
            // Promote prewarmed ExoPlayer if it already buffered this exact clip!
            if (prewarmedClipKey == key && prewarmedPlayer != null) {
                val old = videoExoPlayer
                val promoted = prewarmedPlayer!!
                prewarmedPlayer = null
                prewarmedClipKey = null

                old?.setVideoSurface(null)
                old?.release()

                videoExoPlayer = promoted
                attachedSurface?.let { promoted.setVideoSurface(it) }
                activeVideoKey = key
                activeVideoClipSpeed = speed
                activeVideoMuted = muted
                _videoSurfaceReady.value = false
                promoted.playbackParameters = PlaybackParameters(speed)
                promoted.volume = if (muted) 0f else 1f
                if (clipOffsetMs > 0L) {
                    promoted.seekTo(clipOffsetMs)
                }
                promoted.playWhenReady = true
            } else {
                val player = ensureVideoPlayer()
                activeVideoKey = key
                activeVideoClipSpeed = speed
                activeVideoMuted = muted
                _videoSurfaceReady.value = false

                val item = buildClippedMediaItem(
                    path = activeVideo.mediaPath,
                    sourceInMs = activeVideo.clip.sourceInMs.toLong(),
                    sourceOutMs = activeVideo.clip.sourceOutMs.toLong(),
                )
                player.setMediaItem(item)
                player.playbackParameters = PlaybackParameters(speed)
                player.volume = if (muted) 0f else 1f
                player.seekTo(clipOffsetMs)
                player.prepare()
                player.playWhenReady = true
            }
            prewarmNextVideo(activeVideo.timelineEndMs)
        } else {
            val player = videoExoPlayer ?: return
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
    }

    private fun prewarmNextVideo(afterMs: Long) {
        val next = findNextVideoClip(afterMs) ?: return
        val nextKey = "${next.clip.id}:${next.mediaPath}:${next.clip.sourceInMs}:${next.clip.sourceOutMs}"
        if (nextKey == activeVideoKey || nextKey == prewarmedClipKey) return

        prewarmedPlayer?.release()
        val warm = ExoPlayer.Builder(appContext).build().apply {
            playWhenReady = false
            val item = buildClippedMediaItem(
                path = next.mediaPath,
                sourceInMs = next.clip.sourceInMs.toLong(),
                sourceOutMs = next.clip.sourceOutMs.toLong(),
            )
            setMediaItem(item)
            playbackParameters = PlaybackParameters(next.clip.speed.coerceIn(0.25f, 4.0f))
            volume = if (next.track.muted) 0f else 1f
            prepare()
        }
        prewarmedPlayer = warm
        prewarmedClipKey = nextKey
    }

    private fun ensureVideoPlayer(): ExoPlayer {
        videoExoPlayer?.let { existing ->
            attachedSurface?.let { existing.setVideoSurface(it) }
            return existing
        }
        return ExoPlayer.Builder(appContext).build().apply {
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (_isPlaying.value) {
                        _videoSurfaceReady.value = true
                    }
                }
            })
            attachedSurface?.let { setVideoSurface(it) }
            videoExoPlayer = this
        }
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
            val speed = ref.clip.speed.coerceIn(0.25f, 4.0f)
            val muted = ref.track.muted
            val clipOffsetMs = (ref.sourcePosMs - ref.clip.sourceInMs.toLong()).coerceAtLeast(0L)
            val existing = audioSlots[ref.clip.id]

            if (existing == null ||
                existing.mediaPath != ref.mediaPath ||
                existing.sourceInMs != ref.clip.sourceInMs.toLong() ||
                existing.sourceOutMs != ref.clip.sourceOutMs.toLong()
            ) {
                existing?.player?.release()
                val player = ExoPlayer.Builder(appContext).build().apply {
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

    private fun pauseAndResetPlayers() {
        videoExoPlayer?.let {
            it.playWhenReady = false
            it.pause()
        }
        prewarmedPlayer?.let {
            it.playWhenReady = false
        }
        releaseAllAudioSlots()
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
        videoExoPlayer?.setVideoSurface(null)
        videoExoPlayer?.release()
        videoExoPlayer = null
        activeVideoKey = null
        prewarmedPlayer?.release()
        prewarmedPlayer = null
        prewarmedClipKey = null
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
    }
}
