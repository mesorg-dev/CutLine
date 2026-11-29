package com.cutline.app.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiTrackKind
import uniffi.cutline_ffi.FfiWorkArea
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

sealed interface PrerenderState {
    data object Idle : PrerenderState
    data class Rendering(val progressPercent: Int) : PrerenderState
    data class Ready(
        val filePath: String,
        val startMs: Long,
        val endMs: Long,
        val revision: ULong,
    ) : PrerenderState

    data class Failed(val message: String) : PrerenderState
}

@OptIn(UnstableApi::class)
class WorkAreaPrerenderer(
    context: Context,
    private val scope: CoroutineScope,
    private val projectId: String,
) {
    private val appContext: Context = context.applicationContext
    private val cacheDir: File = File(appContext.cacheDir, "prerender/$projectId").apply {
        if (!exists()) mkdirs()
    }

    private val _state = MutableStateFlow<PrerenderState>(PrerenderState.Idle)
    val state: StateFlow<PrerenderState> = _state.asStateFlow()

    private var activeTransformer: Transformer? = null
    private var progressJob: Job? = null

    fun invalidateIfNeeded(revision: ULong, workArea: FfiWorkArea?) {
        val current = _state.value
        if (current is PrerenderState.Ready) {
            val matches = current.revision == revision &&
                workArea != null &&
                current.startMs == workArea.startMs.toLong() &&
                current.endMs == workArea.endMs.toLong() &&
                File(current.filePath).exists()
            if (!matches) {
                _state.value = PrerenderState.Idle
            }
        }
    }

    fun readyFileFor(
        playheadMs: Long,
        revision: ULong,
        workArea: FfiWorkArea?,
    ): PrerenderState.Ready? {
        val current = _state.value as? PrerenderState.Ready ?: return null
        if (current.revision != revision || workArea == null) return null
        if (current.startMs != workArea.startMs.toLong() || current.endMs != workArea.endMs.toLong()) {
            return null
        }
        if (!File(current.filePath).exists()) return null
        return if (playheadMs in current.startMs until current.endMs) current else null
    }

    fun cancel() {
        progressJob?.cancel()
        progressJob = null
        runCatching { activeTransformer?.cancel() }
        activeTransformer = null
        _state.value = PrerenderState.Idle
    }

    fun release() {
        cancel()
        cleanOldFiles(keepName = null)
    }

    fun startPrerender(
        snapshot: FfiTimelineSnapshot,
        useProxies: Boolean,
    ) {
        val workArea = snapshot.workArea ?: return
        val startMs = workArea.startMs.toLong()
        val endMs = workArea.endMs.toLong()
        if (endMs <= startMs) return

        cancel()
        cleanOldFiles(keepName = null)

        val outFile = File(cacheDir, "preview_cache_${snapshot.timelineRevision}.mp4")
        val tempFile = File(cacheDir, "preview_cache_${snapshot.timelineRevision}.tmp.mp4")
        if (tempFile.exists()) tempFile.delete()

        val composition = buildComposition(snapshot, startMs, endMs, useProxies)
        if (composition == null) {
            _state.value = PrerenderState.Failed("В выделенной зоне нет клипов для предрендера")
            return
        }

        val encoderFactory = DefaultEncoderFactory.Builder(appContext)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(2_500_000)
                    .setiFrameIntervalSeconds(0.5f)
                    .build(),
            )
            .build()

        _state.value = PrerenderState.Rendering(0)
        val targetRevision = snapshot.timelineRevision

        val transformer = Transformer.Builder(appContext)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoderFactory)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(c: Composition, exportResult: ExportResult) {
                    progressJob?.cancel()
                    progressJob = null
                    activeTransformer = null
                    if (outFile.exists()) outFile.delete()
                    tempFile.renameTo(outFile)
                    cleanOldFiles(keepName = outFile.name)
                    _state.value = PrerenderState.Ready(
                        filePath = outFile.absolutePath,
                        startMs = startMs,
                        endMs = endMs,
                        revision = targetRevision,
                    )
                }

                override fun onError(
                    c: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    progressJob?.cancel()
                    progressJob = null
                    activeTransformer = null
                    tempFile.delete()
                    _state.value = PrerenderState.Failed(
                        exportException.message ?: "Ошибка предрендера",
                    )
                }
            })
            .build()

        activeTransformer = transformer
        transformer.start(composition, tempFile.absolutePath)

        val holder = ProgressHolder()
        progressJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val state = transformer.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    _state.value = PrerenderState.Rendering(holder.progress.coerceIn(0, 99))
                }
                delay(120)
            }
        }
    }

    private fun buildComposition(
        snapshot: FfiTimelineSnapshot,
        areaStartMs: Long,
        areaEndMs: Long,
        useProxies: Boolean,
    ): Composition? {
        val assetsById = snapshot.assets.associateBy { it.id }
        val (previewW, previewH) = computePreviewResolution(
            snapshot.meta.width.toInt(),
            snapshot.meta.height.toInt(),
        )

        val sequences = mutableListOf<EditedMediaItemSequence>()

        // Primary unmuted Video sequence (or first video track)
        val videoTrack = snapshot.tracks.firstOrNull {
            it.kind == FfiTrackKind.VIDEO && !it.muted && hasClipsInRange(it.clips, areaStartMs, areaEndMs)
        } ?: snapshot.tracks.firstOrNull {
            it.kind == FfiTrackKind.VIDEO && hasClipsInRange(it.clips, areaStartMs, areaEndMs)
        }

        if (videoTrack != null) {
            buildSequenceForTrack(
                clips = videoTrack.clips,
                assetsById = assetsById,
                areaStartMs = areaStartMs,
                areaEndMs = areaEndMs,
                removeAudio = videoTrack.muted,
                removeVideo = false,
                useProxies = useProxies,
                previewWidth = previewW,
                previewHeight = previewH,
            )?.let { sequences.add(it) }
        }

        // Unmuted Audio tracks
        snapshot.tracks
            .filter { it.kind == FfiTrackKind.AUDIO && !it.muted }
            .forEach { audioTrack ->
                buildSequenceForTrack(
                    clips = audioTrack.clips,
                    assetsById = assetsById,
                    areaStartMs = areaStartMs,
                    areaEndMs = areaEndMs,
                    removeAudio = false,
                    removeVideo = true,
                    useProxies = useProxies,
                    previewWidth = previewW,
                    previewHeight = previewH,
                )?.let { sequences.add(it) }
            }

        if (sequences.isEmpty()) return null
        return Composition.Builder(sequences).build()
    }

    private fun buildSequenceForTrack(
        clips: List<FfiTimelineClip>,
        assetsById: Map<String, FfiMediaAsset>,
        areaStartMs: Long,
        areaEndMs: Long,
        removeAudio: Boolean,
        removeVideo: Boolean,
        useProxies: Boolean,
        previewWidth: Int,
        previewHeight: Int,
    ): EditedMediaItemSequence? {
        val sorted = clips.sortedBy { it.timelineStartMs }
        val builder = EditedMediaItemSequence.Builder()
        var cursorMs = areaStartMs
        var itemCount = 0

        for (clip in sorted) {
            val clipStart = clip.timelineStartMs.toLong()
            val clipEnd = clipStart + clip.timelineDurationMs.toLong()
            if (clipEnd <= areaStartMs || clipStart >= areaEndMs) continue

            val asset = assetsById[clip.assetId] ?: continue
            val segStart = maxOf(clipStart, areaStartMs)
            val segEnd = minOf(clipEnd, areaEndMs)
            if (segEnd <= segStart) continue

            if (segStart > cursorMs) {
                builder.addGap((segStart - cursorMs) * 1000L)
            }

            val speed = clip.speed.coerceIn(0.25f, 4.0f)
            val srcStartMs = (clip.sourceInMs.toLong() + ((segStart - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(0L, asset.durationMs.toLong())
            val srcEndMs = (clip.sourceInMs.toLong() + ((segEnd - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(srcStartMs + 1L, asset.durationMs.toLong())

            val filePath = if (!removeVideo && useProxies && !asset.proxyPath.isNullOrBlank()) {
                val proxy = asset.proxyPath!!
                if (File(proxy).exists()) proxy else asset.sourcePath
            } else {
                asset.sourcePath
            }

            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(File(filePath)))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(srcStartMs)
                        .setEndPositionMs(srcEndMs)
                        .build(),
                )
                .build()

            val videoEffects = mutableListOf<Effect>()
            val audioProcessors = mutableListOf<AudioProcessor>()

            if (!removeVideo) {
                videoEffects.add(
                    Presentation.createForWidthAndHeight(
                        previewWidth,
                        previewHeight,
                        Presentation.LAYOUT_SCALE_TO_FIT,
                    ),
                )
                if (abs(speed - 1.0f) > 0.01f) {
                    videoEffects.add(SpeedChangeEffect(speed))
                }
            }
            if (!removeAudio && abs(speed - 1.0f) > 0.01f) {
                audioProcessors.add(SonicAudioProcessor().apply { setSpeed(speed) })
            }

            val edited = EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(removeAudio)
                .setRemoveVideo(removeVideo)
                .setEffects(Effects(audioProcessors, videoEffects))
                .build()

            builder.addItem(edited)
            cursorMs = segEnd
            itemCount += 1
        }

        if (itemCount == 0) return null
        if (cursorMs < areaEndMs) {
            builder.addGap((areaEndMs - cursorMs) * 1000L)
        }
        return builder.build()
    }

    private fun hasClipsInRange(clips: List<FfiTimelineClip>, startMs: Long, endMs: Long): Boolean {
        return clips.any { c ->
            val s = c.timelineStartMs.toLong()
            val e = s + c.timelineDurationMs.toLong()
            e > startMs && s < endMs
        }
    }

    private fun computePreviewResolution(width: Int, height: Int): Pair<Int, Int> {
        val shortTarget = 540.0
        val w = width.coerceAtLeast(256).toDouble()
        val h = height.coerceAtLeast(256).toDouble()
        val scale = shortTarget / minOf(w, h)
        val outW = (((w * scale) / 2.0).roundToInt() * 2).coerceIn(256, 1920)
        val outH = (((h * scale) / 2.0).roundToInt() * 2).coerceIn(256, 1920)
        return outW to outH
    }

    private fun cleanOldFiles(keepName: String?) {
        cacheDir.listFiles()?.forEach { file ->
            if (file.name != keepName) {
                file.delete()
            }
        }
    }
}
