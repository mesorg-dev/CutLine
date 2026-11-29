package com.cutline.app.playback

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import android.util.LruCache
import android.view.Surface
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiTrack
import uniffi.cutline_ffi.FfiTrackKind
import java.util.concurrent.Executors
import kotlin.math.abs

private data class ActiveClipRef(
    val track: FfiTrack,
    val clip: FfiTimelineClip,
    val asset: FfiMediaAsset,
    val sourceTimeMs: Long,
)

private class PreparedPlayer(
    val clipId: String,
    val sourcePath: String,
    val player: MediaPlayer,
    var isPrepared: Boolean = false,
    var isStarted: Boolean = false,
    var currentSpeed: Float = 1.0f,
    var currentMuted: Boolean = false,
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

    private val scrubExecutor = Executors.newSingleThreadExecutor()
    private var scrubRetriever: MediaMetadataRetriever? = null
    private var scrubRetrieverPath: String? = null
    @Volatile
    private var latestFrameRequestId: Long = 0L

    private val frameCache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val audioPlayers = mutableMapOf<String, PreparedPlayer>()
    private var videoPlayer: PreparedPlayer? = null
    private var attachedSurface: Surface? = null

    fun updateSnapshot(nextSnapshot: FfiTimelineSnapshot) {
        snapshot = nextSnapshot
        val maxDuration = nextSnapshot.totalDurationMs.toLong()
        if (_playheadMs.value > maxDuration && maxDuration > 0L) {
            _playheadMs.value = maxDuration
        }
        syncPreviewAt(_playheadMs.value, exact = !_isPlaying.value)
        if (_isPlaying.value) {
            syncMediaPlayers(_playheadMs.value)
        }
    }

    fun attachVideoSurface(surface: Surface) {
        attachedSurface = surface
        val existing = videoPlayer
        if (existing != null) {
            runCatching { existing.player.setSurface(surface) }
        } else if (_isPlaying.value) {
            syncMediaPlayers(_playheadMs.value)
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
        syncPreviewAt(clamped, exact = !_isPlaying.value)
        if (_isPlaying.value) {
            syncMediaPlayers(clamped, forceSeek = true)
        }
    }

    fun stepFrames(deltaFrames: Int) {
        pause()
        val fps = (snapshot?.meta?.fps ?: 30u).toLong().coerceAtLeast(1L)
        val frameMs = (1000.0 / fps.toDouble()).toLong().coerceAtLeast(1L)
        seekTo(_playheadMs.value + deltaFrames * frameMs)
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
                        syncPreviewAt(nextMs, exact = false)
                        syncMediaPlayers(nextMs)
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
        releaseAllPlayers()
        syncPreviewAt(_playheadMs.value, exact = true)
    }

    fun release() {
        playbackJob?.cancel()
        playbackJob = null
        _isPlaying.value = false
        releaseAllPlayers()
        scrubExecutor.execute {
            runCatching { scrubRetriever?.release() }
            scrubRetriever = null
            scrubRetrieverPath = null
        }
        scrubExecutor.shutdown()
        frameCache.evictAll()
    }

    private fun findActiveClip(kind: FfiTrackKind, timeMs: Long): ActiveClipRef? {
        val current = snapshot ?: return null
        val assetsById = current.assets.associateBy { it.id }

        for (track in current.tracks) {
            if (track.kind != kind) continue
            for (clip in track.clips) {
                val start = clip.timelineStartMs.toLong()
                val end = start + clip.timelineDurationMs.toLong()
                if (timeMs in start until end) {
                    val asset = assetsById[clip.assetId] ?: continue
                    val offsetMs = ((timeMs - start) * clip.speed.toDouble()).toLong()
                    val sourceTimeMs = (clip.sourceInMs.toLong() + offsetMs)
                        .coerceIn(0L, asset.durationMs.toLong())
                    return ActiveClipRef(track, clip, asset, sourceTimeMs)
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
                    val offsetMs = ((timeMs - start) * clip.speed.toDouble()).toLong()
                    val sourceTimeMs = (clip.sourceInMs.toLong() + offsetMs)
                        .coerceIn(0L, asset.durationMs.toLong())
                    active.add(ActiveClipRef(track, clip, asset, sourceTimeMs))
                }
            }
        }
        return active
    }

    private fun syncPreviewAt(timeMs: Long, exact: Boolean) {
        val activeVideo = findActiveClip(FfiTrackKind.VIDEO, timeMs)
        if (activeVideo == null) {
            _hasActiveVideo.value = false
            _videoSurfaceReady.value = false
            _previewBitmap.value = null
            return
        }

        _hasActiveVideo.value = true

        // Skip redundant retriever decoding when TextureView video player is actively rendering frames.
        if (_isPlaying.value && _videoSurfaceReady.value && videoPlayer?.clipId == activeVideo.clip.id) {
            return
        }

        val bucketMs = if (exact) {
            (activeVideo.sourceTimeMs / 16L) * 16L
        } else {
            (activeVideo.sourceTimeMs / 60L) * 60L
        }
        val key = "${activeVideo.asset.id}:$bucketMs"
        frameCache.get(key)?.let { cached ->
            _previewBitmap.value = cached
            return
        }

        val requestId = ++latestFrameRequestId
        val sourcePath = activeVideo.asset.sourcePath
        val option = if (exact) {
            MediaMetadataRetriever.OPTION_CLOSEST
        } else {
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        }

        scrubExecutor.execute {
            if (requestId != latestFrameRequestId) return@execute
            try {
                if (scrubRetrieverPath != sourcePath || scrubRetriever == null) {
                    runCatching { scrubRetriever?.release() }
                    scrubRetriever = MediaMetadataRetriever().apply {
                        setDataSource(sourcePath)
                    }
                    scrubRetrieverPath = sourcePath
                }

                val retriever = scrubRetriever ?: return@execute
                val timeUs = activeVideo.sourceTimeMs * 1000L
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(timeUs, option, 720, 720)
                } else {
                    retriever.getFrameAtTime(timeUs, option)
                }
                if (frame != null && requestId == latestFrameRequestId) {
                    frameCache.put(key, frame)
                    _previewBitmap.value = frame
                }
            } catch (_: Exception) {
                // Keep previous preview frame on transient decode errors.
            }
        }
    }

    private fun syncMediaPlayers(timeMs: Long, forceSeek: Boolean = false) {
        syncAudioPlayers(timeMs, forceSeek)
        syncVideoPlayer(timeMs, forceSeek)
    }

    private fun syncAudioPlayers(timeMs: Long, forceSeek: Boolean) {
        val activeRefs = findActiveAudioClips(timeMs)
        val activeIds = activeRefs.map { it.clip.id }.toSet()

        val staleIds = audioPlayers.keys.filter { it !in activeIds }
        for (staleId in staleIds) {
            audioPlayers.remove(staleId)?.let { releasePreparedPlayer(it) }
        }

        for (ref in activeRefs) {
            val existing = audioPlayers[ref.clip.id]
            if (existing == null || existing.sourcePath != ref.asset.sourcePath) {
                existing?.let { releasePreparedPlayer(it) }
                audioPlayers[ref.clip.id] = createAndStartPlayer(
                    ref = ref,
                    surface = null,
                    onFirstFrame = null,
                )
            } else {
                updatePlayerState(existing, ref, forceSeek)
            }
        }
    }

    private fun syncVideoPlayer(timeMs: Long, forceSeek: Boolean) {
        val surface = attachedSurface
        val activeVideo = findActiveClip(FfiTrackKind.VIDEO, timeMs)
        if (activeVideo == null || surface == null) {
            videoPlayer?.let {
                releasePreparedPlayer(it)
                videoPlayer = null
            }
            _videoSurfaceReady.value = false
            return
        }

        val existing = videoPlayer
        if (existing == null ||
            existing.clipId != activeVideo.clip.id ||
            existing.sourcePath != activeVideo.asset.sourcePath
        ) {
            existing?.let { releasePreparedPlayer(it) }
            _videoSurfaceReady.value = false
            videoPlayer = createAndStartPlayer(
                ref = activeVideo,
                surface = surface,
                onFirstFrame = {
                    if (videoPlayer?.clipId == activeVideo.clip.id && _isPlaying.value) {
                        _videoSurfaceReady.value = true
                    }
                },
            )
        } else {
            updatePlayerState(existing, activeVideo, forceSeek)
        }
    }

    private fun createAndStartPlayer(
        ref: ActiveClipRef,
        surface: Surface?,
        onFirstFrame: (() -> Unit)?,
    ): PreparedPlayer {
        val mediaPlayer = MediaPlayer()
        val holder = PreparedPlayer(
            clipId = ref.clip.id,
            sourcePath = ref.asset.sourcePath,
            player = mediaPlayer,
            currentSpeed = ref.clip.speed,
            currentMuted = ref.track.muted,
        )

        try {
            mediaPlayer.setDataSource(ref.asset.sourcePath)
            if (surface != null) {
                mediaPlayer.setSurface(surface)
                mediaPlayer.setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        onFirstFrame?.invoke()
                    }
                    false
                }
            }
            mediaPlayer.setOnPreparedListener { mp ->
                holder.isPrepared = true
                if (!_isPlaying.value) return@setOnPreparedListener
                val vol = if (holder.currentMuted) 0f else 1f
                mp.setVolume(vol, vol)
                runCatching {
                    mp.playbackParams = PlaybackParams().setSpeed(holder.currentSpeed.coerceIn(0.25f, 4.0f))
                }
                mp.seekTo(ref.sourceTimeMs.toInt())
                mp.start()
                holder.isStarted = true
                if (surface != null) {
                    onFirstFrame?.invoke()
                }
            }
            mediaPlayer.setOnErrorListener { _, _, _ -> true }
            mediaPlayer.prepareAsync()
        } catch (_: Exception) {
            runCatching { mediaPlayer.release() }
        }

        return holder
    }

    private fun updatePlayerState(
        holder: PreparedPlayer,
        ref: ActiveClipRef,
        forceSeek: Boolean,
    ) {
        if (!holder.isPrepared) return
        val mp = holder.player
        val muted = ref.track.muted
        if (holder.currentMuted != muted) {
            holder.currentMuted = muted
            val vol = if (muted) 0f else 1f
            runCatching { mp.setVolume(vol, vol) }
        }

        val speed = ref.clip.speed.coerceIn(0.25f, 4.0f)
        if (abs(holder.currentSpeed - speed) > 0.01f) {
            holder.currentSpeed = speed
            runCatching { mp.playbackParams = PlaybackParams().setSpeed(speed) }
        }

        val currentPos = runCatching { mp.currentPosition.toLong() }.getOrDefault(ref.sourceTimeMs)
        if (forceSeek || abs(currentPos - ref.sourceTimeMs) > 160L) {
            runCatching { mp.seekTo(ref.sourceTimeMs.toInt()) }
        }
        if (!holder.isStarted && _isPlaying.value) {
            runCatching {
                mp.start()
                holder.isStarted = true
            }
        }
    }

    private fun releaseAllPlayers() {
        audioPlayers.values.forEach { releasePreparedPlayer(it) }
        audioPlayers.clear()
        videoPlayer?.let { releasePreparedPlayer(it) }
        videoPlayer = null
    }

    private fun releasePreparedPlayer(holder: PreparedPlayer) {
        runCatching {
            if (holder.isStarted && holder.player.isPlaying) {
                holder.player.stop()
            }
        }
        runCatching { holder.player.release() }
    }
}
