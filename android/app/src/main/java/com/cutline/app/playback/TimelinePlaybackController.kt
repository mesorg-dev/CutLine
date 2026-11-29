package com.cutline.app.playback

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import android.view.Surface
import androidx.compose.runtime.withFrameNanos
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
import kotlin.math.abs
import kotlin.math.roundToLong

private data class ActiveClipRef(
    val track: FfiTrack,
    val clip: FfiTimelineClip,
    val asset: FfiMediaAsset,
    val sourcePosMs: Long,
    val timelineEndMs: Long,
)

private data class ScrubRequest(
    val assetId: String,
    val sourcePath: String,
    val sourcePosMs: Long,
    val exactOnly: Boolean,
)

private class ManagedPlayer(
    val clipId: String,
    val sourcePath: String,
    val player: MediaPlayer,
    var timelineStartMs: Long,
    var timelineEndMs: Long,
    var sourceInMs: Long,
    var sourceOutMs: Long,
    var speed: Float,
    var muted: Boolean,
    var isPrepared: Boolean = false,
    var isStarted: Boolean = false,
    var pendingSeekMs: Long = 0L,
)

class TimelinePlaybackController(
    private val scope: CoroutineScope,
) {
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

    private var snapshot: FfiTimelineSnapshot? = null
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

    private val audioPlayers = mutableMapOf<String, ManagedPlayer>()
    private var videoPlayer: ManagedPlayer? = null
    private var attachedSurface: Surface? = null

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

                    // Debounce after finger stops to refine to exact frame.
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

    fun updateSnapshot(nextSnapshot: FfiTimelineSnapshot) {
        snapshot = nextSnapshot
        val maxDuration = nextSnapshot.totalDurationMs.toLong()
        if (_playheadMs.value > maxDuration && maxDuration >= 0L) {
            _playheadMs.value = maxDuration
        }
        if (_isPlaying.value) {
            syncMediaPlayers(_playheadMs.value, forceSeek = false)
        } else {
            requestScrubPreview(_playheadMs.value, exactOnly = true)
        }
    }

    fun attachVideoSurface(surface: Surface) {
        attachedSurface = surface
        val existing = videoPlayer
        if (existing != null) {
            runCatching { existing.player.setSurface(surface) }
        } else if (_isPlaying.value) {
            syncVideoPlayer(_playheadMs.value, forceSeek = true)
        }
    }

    fun detachVideoSurface() {
        attachedSurface = null
        _videoSurfaceReady.value = false
        videoPlayer?.let {
            runCatching { it.player.setSurface(null) }
        }
    }

    fun seekTo(ms: Long) {
        val maxDuration = snapshot?.totalDurationMs?.toLong() ?: 0L
        val clamped = ms.coerceIn(0L, maxDuration.coerceAtLeast(0L))
        _playheadMs.value = clamped
        if (_isPlaying.value) {
            syncMediaPlayers(clamped, forceSeek = true)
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
        syncMediaPlayers(_playheadMs.value, forceSeek = true)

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
                        // Normal playback tick: NO seekTo(), NO MediaMetadataRetriever!
                        syncMediaPlayers(nextMs, forceSeek = false)
                    }
                }
            }
        }
    }

    fun pause() {
        playbackJob?.cancel()
        playbackJob = null
        _isPlaying.value = false
        _videoSurfaceReady.value = false
        pauseAndReleasePlayers()
        requestScrubPreview(_playheadMs.value, exactOnly = true)
    }

    fun release() {
        playbackJob?.cancel()
        playbackJob = null
        scrubCollectorJob?.cancel()
        scrubCollectorJob = null
        _isPlaying.value = false
        pauseAndReleasePlayers()
        scope.launch(Dispatchers.IO) {
            retrieverMutex.withLock {
                retrieverPool.values.forEach { r -> runCatching { r.release() } }
                retrieverPool.clear()
            }
        }
        frameCache.evictAll()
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
                        return ActiveClipRef(track, clip, asset, sourcePosMs, end)
                    }
                }
            }
        }
        return null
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
                        active.add(ActiveClipRef(track, clip, asset, sourcePosMs, end))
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
        val key = frameCacheKey(activeVideo.asset.id, bucketMs, exactOnly)
        frameCache.get(key)?.let { cached ->
            _previewBitmap.value = cached
            if (exactOnly) return
        }

        scrubRequests.value = ScrubRequest(
            assetId = activeVideo.asset.id,
            sourcePath = activeVideo.asset.sourcePath,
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

    private fun syncMediaPlayers(timeMs: Long, forceSeek: Boolean) {
        syncAudioPlayers(timeMs, forceSeek)
        syncVideoPlayer(timeMs, forceSeek)
    }

    private fun syncAudioPlayers(timeMs: Long, forceSeek: Boolean) {
        val activeRefs = findActiveAudioClips(timeMs)
        val activeIds = activeRefs.map { it.clip.id }.toSet()

        val staleIds = audioPlayers.keys.filter { it !in activeIds }
        for (staleId in staleIds) {
            audioPlayers.remove(staleId)?.let { releaseManagedPlayer(it) }
        }

        for (ref in activeRefs) {
            val existing = audioPlayers[ref.clip.id]
            if (existing == null || existing.sourcePath != ref.asset.sourcePath) {
                existing?.let { releaseManagedPlayer(it) }
                audioPlayers[ref.clip.id] = createAndPreparePlayer(
                    ref = ref,
                    surface = null,
                    isVideo = false,
                )
            } else {
                enforceClipPlayback(existing, ref, forceSeek)
            }
        }
    }

    private fun syncVideoPlayer(timeMs: Long, forceSeek: Boolean) {
        val activeVideo = findActiveVideoClip(timeMs)
        if (activeVideo == null) {
            _hasActiveVideo.value = false
            _videoSurfaceReady.value = false
            _previewBitmap.value = null
            videoPlayer?.let {
                releaseManagedPlayer(it)
                videoPlayer = null
            }
            return
        }

        _hasActiveVideo.value = true
        val surface = attachedSurface ?: return

        val existing = videoPlayer
        if (existing == null ||
            existing.clipId != activeVideo.clip.id ||
            existing.sourcePath != activeVideo.asset.sourcePath
        ) {
            existing?.let { releaseManagedPlayer(it) }
            _videoSurfaceReady.value = false
            videoPlayer = createAndPreparePlayer(
                ref = activeVideo,
                surface = surface,
                isVideo = true,
            )
        } else {
            enforceClipPlayback(existing, activeVideo, forceSeek)
        }
    }

    private fun createAndPreparePlayer(
        ref: ActiveClipRef,
        surface: Surface?,
        isVideo: Boolean,
    ): ManagedPlayer {
        val mp = MediaPlayer()
        val holder = ManagedPlayer(
            clipId = ref.clip.id,
            sourcePath = ref.asset.sourcePath,
            player = mp,
            timelineStartMs = ref.clip.timelineStartMs.toLong(),
            timelineEndMs = ref.timelineEndMs,
            sourceInMs = ref.clip.sourceInMs.toLong(),
            sourceOutMs = ref.clip.sourceOutMs.toLong(),
            speed = ref.clip.speed.coerceIn(0.25f, 4.0f),
            muted = ref.track.muted,
            pendingSeekMs = ref.sourcePosMs,
        )

        try {
            mp.setDataSource(ref.asset.sourcePath)
            if (surface != null) {
                mp.setSurface(surface)
                mp.setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START &&
                        _isPlaying.value &&
                        videoPlayer === holder
                    ) {
                        _videoSurfaceReady.value = true
                    }
                    false
                }
            }

            mp.setOnSeekCompleteListener { player ->
                if (!holder.isPrepared) return@setOnSeekCompleteListener
                if (!_isPlaying.value) return@setOnSeekCompleteListener
                if (isVideo && videoPlayer !== holder) return@setOnSeekCompleteListener
                if (!isVideo && audioPlayers[holder.clipId] !== holder) return@setOnSeekCompleteListener

                val nowPlayhead = _playheadMs.value
                if (nowPlayhead < holder.timelineStartMs || nowPlayhead >= holder.timelineEndMs) {
                    runCatching {
                        if (player.isPlaying) player.pause()
                    }
                    holder.isStarted = false
                    return@setOnSeekCompleteListener
                }

                runCatching {
                    val vol = if (holder.muted) 0f else 1f
                    player.setVolume(vol, vol)
                    player.playbackParams = PlaybackParams().setSpeed(holder.speed)
                    if (!player.isPlaying) {
                        player.start()
                    }
                    holder.isStarted = true
                    if (isVideo) {
                        _videoSurfaceReady.value = true
                    }
                }
            }

            mp.setOnPreparedListener { player ->
                holder.isPrepared = true
                if (!_isPlaying.value) return@setOnPreparedListener
                if (isVideo && videoPlayer !== holder) return@setOnPreparedListener
                if (!isVideo && audioPlayers[holder.clipId] !== holder) return@setOnPreparedListener

                val currentPlayhead = _playheadMs.value
                if (currentPlayhead < holder.timelineStartMs || currentPlayhead >= holder.timelineEndMs) {
                    return@setOnPreparedListener
                }

                val targetSourceMs = (holder.sourceInMs +
                    ((currentPlayhead - holder.timelineStartMs) * holder.speed.toDouble()).roundToLong())
                    .coerceIn(holder.sourceInMs, holder.sourceOutMs)

                if (targetSourceMs >= holder.sourceOutMs) {
                    return@setOnPreparedListener
                }

                val vol = if (holder.muted) 0f else 1f
                player.setVolume(vol, vol)
                runCatching {
                    player.playbackParams = PlaybackParams().setSpeed(holder.speed)
                }
                seekExact(player, targetSourceMs)
            }

            mp.setOnErrorListener { _, _, _ -> true }
            mp.prepareAsync()
        } catch (_: Exception) {
            runCatching { mp.release() }
        }

        return holder
    }

    private fun enforceClipPlayback(
        holder: ManagedPlayer,
        ref: ActiveClipRef,
        forceSeek: Boolean,
    ) {
        holder.timelineStartMs = ref.clip.timelineStartMs.toLong()
        holder.timelineEndMs = ref.timelineEndMs
        holder.sourceInMs = ref.clip.sourceInMs.toLong()
        holder.sourceOutMs = ref.clip.sourceOutMs.toLong()

        if (!holder.isPrepared) {
            holder.pendingSeekMs = ref.sourcePosMs
            return
        }

        val mp = holder.player
        val muted = ref.track.muted
        if (holder.muted != muted) {
            holder.muted = muted
            val vol = if (muted) 0f else 1f
            runCatching { mp.setVolume(vol, vol) }
        }

        val speed = ref.clip.speed.coerceIn(0.25f, 4.0f)
        if (abs(holder.speed - speed) > 0.01f) {
            holder.speed = speed
            runCatching { mp.playbackParams = PlaybackParams().setSpeed(speed) }
        }

        // Immediately stop player if hardware clock already reached sourceOutMs.
        val hardwarePosMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(ref.sourcePosMs)
        if (!forceSeek && holder.isStarted && hardwarePosMs >= holder.sourceOutMs) {
            runCatching {
                if (mp.isPlaying) mp.pause()
            }
            holder.isStarted = false
            return
        }

        if (forceSeek) {
            seekExact(mp, ref.sourcePosMs.coerceIn(holder.sourceInMs, holder.sourceOutMs))
        }
    }

    private fun seekExact(mp: MediaPlayer, targetMs: Long) {
        val safeMs = targetMs.coerceAtLeast(0L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { mp.seekTo(safeMs, MediaPlayer.SEEK_CLOSEST) }
        } else {
            runCatching { mp.seekTo(safeMs.toInt()) }
        }
    }

    private fun pauseAndReleasePlayers() {
        audioPlayers.values.forEach { releaseManagedPlayer(it) }
        audioPlayers.clear()
        videoPlayer?.let { releaseManagedPlayer(it) }
        videoPlayer = null
    }

    private fun releaseManagedPlayer(holder: ManagedPlayer) {
        runCatching {
            if (holder.isPrepared && holder.player.isPlaying) {
                holder.player.pause()
            }
        }
        runCatching { holder.player.stop() }
        runCatching { holder.player.release() }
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
