package com.cutline.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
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
import uniffi.cutline_ffi.FfiTrack
import uniffi.cutline_ffi.FfiTrackKind
import uniffi.cutline_ffi.FfiWorkArea
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

        val composition = try {
            buildComposition(snapshot, startMs, endMs, useProxies)
        } catch (t: Throwable) {
            _state.value = PrerenderState.Failed(
                t.message ?: "Ошибка подготовки композиции предрендера",
            )
            return
        }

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
        val projectFps = snapshot.meta.fps.toInt().coerceIn(15, 60)
        val audioTrackPresenceCache = HashMap<String, Boolean>()

        val primaryVideoTrack: FfiTrack? = snapshot.tracks.firstOrNull {
            it.kind == FfiTrackKind.VIDEO && !it.muted && hasClipsInRange(it.clips, areaStartMs, areaEndMs)
        } ?: snapshot.tracks.firstOrNull {
            it.kind == FfiTrackKind.VIDEO && hasClipsInRange(it.clips, areaStartMs, areaEndMs)
        }

        val unmutedAudioTracks = snapshot.tracks.filter {
            it.kind == FfiTrackKind.AUDIO && !it.muted && hasClipsInRange(it.clips, areaStartMs, areaEndMs)
        }

        val hasAnyVideoInRange = primaryVideoTrack != null
        val hasAnyAudioInRange = unmutedAudioTracks.isNotEmpty() ||
            (primaryVideoTrack != null && !primaryVideoTrack.muted)

        if (!hasAnyVideoInRange && !hasAnyAudioInRange) {
            return null
        }

        val sequences = mutableListOf<EditedMediaItemSequence>()

        // 1. Continuous gap-free video-only sequence (real clips + black_frame.png gaps, all removeAudio=true)
        val blackFrameFile = ensureBlackFrameFile(appContext)
        val videoSequence = buildContinuousVideoSequence(
            clips = primaryVideoTrack?.clips.orEmpty(),
            assetsById = assetsById,
            blackFrameFile = blackFrameFile,
            areaStartMs = areaStartMs,
            areaEndMs = areaEndMs,
            useProxies = useProxies,
            previewWidth = previewW,
            previewHeight = previewH,
            projectFps = projectFps,
        )
        sequences.add(videoSequence)

        // 2. Separate audio-only sequences (only for tracks whose overlapping clips actually contain audio)
        val audioCandidateTracks = buildList {
            if (primaryVideoTrack != null && !primaryVideoTrack.muted) {
                add(primaryVideoTrack)
            }
            addAll(unmutedAudioTracks)
        }

        val silentWavFile by lazy { ensureSilentWavFile(appContext) }
        for (track in audioCandidateTracks) {
            val audioSequence = buildAudioOnlySequence(
                clips = track.clips,
                assetsById = assetsById,
                silentWavFile = silentWavFile,
                areaStartMs = areaStartMs,
                areaEndMs = areaEndMs,
                audioCache = audioTrackPresenceCache,
            )
            if (audioSequence != null) {
                sequences.add(audioSequence)
            }
        }

        return Composition.Builder(sequences).build()
    }

    private fun buildContinuousVideoSequence(
        clips: List<FfiTimelineClip>,
        assetsById: Map<String, FfiMediaAsset>,
        blackFrameFile: File,
        areaStartMs: Long,
        areaEndMs: Long,
        useProxies: Boolean,
        previewWidth: Int,
        previewHeight: Int,
        projectFps: Int,
    ): EditedMediaItemSequence {
        val sorted = clips.sortedBy { it.timelineStartMs }
        val builder = EditedMediaItemSequence.Builder()
        var cursorMs = areaStartMs

        for (clip in sorted) {
            val clipStart = clip.timelineStartMs.toLong()
            val clipEnd = clipStart + clip.timelineDurationMs.toLong()
            if (clipEnd <= areaStartMs || clipStart >= areaEndMs) continue

            val asset = assetsById[clip.assetId] ?: continue
            val segStart = maxOf(clipStart, areaStartMs, cursorMs)
            val segEnd = minOf(clipEnd, areaEndMs)
            if (segEnd <= segStart) continue

            if (segStart > cursorMs) {
                builder.addItem(
                    buildBlackFrameItem(
                        blackFrameFile = blackFrameFile,
                        durationMs = segStart - cursorMs,
                        projectFps = projectFps,
                        previewWidth = previewWidth,
                        previewHeight = previewHeight,
                    ),
                )
            }

            val speed = clip.speed.coerceIn(0.25f, 4.0f)
            val assetDuration = asset.durationMs.toLong().coerceAtLeast(2L)
            val srcStartMs = (clip.sourceInMs.toLong() + ((segStart - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(0L, assetDuration - 1L)
            val srcEndMs = (clip.sourceInMs.toLong() + ((segEnd - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(srcStartMs + 1L, assetDuration)

            val filePath = if (useProxies && !asset.proxyPath.isNullOrBlank()) {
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

            val videoEffects = mutableListOf<Effect>(
                Presentation.createForWidthAndHeight(
                    previewWidth,
                    previewHeight,
                    Presentation.LAYOUT_SCALE_TO_FIT,
                ),
            )
            if (abs(speed - 1.0f) > 0.01f) {
                videoEffects.add(SpeedChangeEffect(speed))
            }

            val edited = EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(true)
                .setRemoveVideo(false)
                .setEffects(Effects(emptyList(), videoEffects))
                .build()

            builder.addItem(edited)
            cursorMs = segEnd
        }

        if (cursorMs < areaEndMs) {
            builder.addItem(
                buildBlackFrameItem(
                    blackFrameFile = blackFrameFile,
                    durationMs = areaEndMs - cursorMs,
                    projectFps = projectFps,
                    previewWidth = previewWidth,
                    previewHeight = previewHeight,
                ),
            )
        }

        return builder.build()
    }

    private fun buildBlackFrameItem(
        blackFrameFile: File,
        durationMs: Long,
        projectFps: Int,
        previewWidth: Int,
        previewHeight: Int,
    ): EditedMediaItem {
        val safeDurationMs = durationMs.coerceAtLeast(1L)
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(blackFrameFile))
            .setMimeType(MimeTypes.IMAGE_PNG)
            .build()

        val presentation = Presentation.createForWidthAndHeight(
            previewWidth,
            previewHeight,
            Presentation.LAYOUT_SCALE_TO_FIT,
        )

        return EditedMediaItem.Builder(mediaItem)
            .setDurationUs(safeDurationMs * 1000L)
            .setFrameRate(projectFps)
            .setRemoveAudio(true)
            .setRemoveVideo(false)
            .setEffects(Effects(emptyList(), listOf(presentation)))
            .build()
    }

    private fun buildAudioOnlySequence(
        clips: List<FfiTimelineClip>,
        assetsById: Map<String, FfiMediaAsset>,
        silentWavFile: File,
        areaStartMs: Long,
        areaEndMs: Long,
        audioCache: MutableMap<String, Boolean>,
    ): EditedMediaItemSequence? {
        val sorted = clips.sortedBy { it.timelineStartMs }
        val builder = EditedMediaItemSequence.Builder()
        var cursorMs = areaStartMs
        var audioItemCount = 0

        for (clip in sorted) {
            val clipStart = clip.timelineStartMs.toLong()
            val clipEnd = clipStart + clip.timelineDurationMs.toLong()
            if (clipEnd <= areaStartMs || clipStart >= areaEndMs) continue

            val asset = assetsById[clip.assetId] ?: continue
            if (!hasAudioTrack(asset.sourcePath, audioCache)) continue

            val segStart = maxOf(clipStart, areaStartMs, cursorMs)
            val segEnd = minOf(clipEnd, areaEndMs)
            if (segEnd <= segStart) continue

            if (segStart > cursorMs) {
                appendSilentAudioGap(builder, silentWavFile, segStart - cursorMs)
            }

            val speed = clip.speed.coerceIn(0.25f, 4.0f)
            val assetDuration = asset.durationMs.toLong().coerceAtLeast(2L)
            val srcStartMs = (clip.sourceInMs.toLong() + ((segStart - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(0L, assetDuration - 1L)
            val srcEndMs = (clip.sourceInMs.toLong() + ((segEnd - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(srcStartMs + 1L, assetDuration)

            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(File(asset.sourcePath)))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(srcStartMs)
                        .setEndPositionMs(srcEndMs)
                        .build(),
                )
                .build()

            val audioProcessors = mutableListOf<AudioProcessor>()
            if (abs(speed - 1.0f) > 0.01f) {
                audioProcessors.add(SonicAudioProcessor().apply { setSpeed(speed) })
            }

            val edited = EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(false)
                .setRemoveVideo(true)
                .setEffects(Effects(audioProcessors, emptyList()))
                .build()

            builder.addItem(edited)
            cursorMs = segEnd
            audioItemCount += 1
        }

        if (audioItemCount == 0) return null

        if (cursorMs < areaEndMs) {
            appendSilentAudioGap(builder, silentWavFile, areaEndMs - cursorMs)
        }
        return builder.build()
    }

    private fun appendSilentAudioGap(
        builder: EditedMediaItemSequence.Builder,
        silentWavFile: File,
        gapMs: Long,
    ) {
        var remaining = gapMs.coerceAtLeast(1L)
        while (remaining > 0L) {
            val chunkMs = minOf(remaining, SILENT_WAV_DURATION_MS)
            val item = MediaItem.Builder()
                .setUri(Uri.fromFile(silentWavFile))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(0L)
                        .setEndPositionMs(chunkMs)
                        .build(),
                )
                .build()
            val edited = EditedMediaItem.Builder(item)
                .setRemoveAudio(false)
                .setRemoveVideo(true)
                .build()
            builder.addItem(edited)
            remaining -= chunkMs
        }
    }

    private fun hasAudioTrack(
        sourcePath: String,
        cache: MutableMap<String, Boolean>,
    ): Boolean {
        cache[sourcePath]?.let { return it }
        val found = runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(sourcePath)
                var hasAudio = false
                for (i in 0 until extractor.trackCount) {
                    val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                    if (mime != null && mime.startsWith("audio/", ignoreCase = true)) {
                        hasAudio = true
                        break
                    }
                }
                hasAudio
            } finally {
                extractor.release()
            }
        }.getOrDefault(false)
        cache[sourcePath] = found
        return found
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

    private fun ensureBlackFrameFile(context: Context): File {
        val file = File(context.cacheDir, "black_frame.png")
        if (!file.exists() || file.length() == 0L) {
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.BLACK)
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            bmp.recycle()
        }
        return file
    }

    private fun ensureSilentWavFile(context: Context): File {
        val file = File(context.cacheDir, "silent_5s.wav")
        val sampleRate = 44_100
        val channels = 1
        val bitsPerSample = 16
        val numSamples = (sampleRate * (SILENT_WAV_DURATION_MS / 1000L)).toInt()
        val dataSize = numSamples * channels * (bitsPerSample / 8)
        val totalExpectedSize = 44L + dataSize.toLong()

        if (!file.exists() || file.length() != totalExpectedSize) {
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + dataSize)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16) // PCM chunk size
                putShort(1) // PCM format
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(sampleRate * channels * (bitsPerSample / 8))
                putShort((channels * (bitsPerSample / 8)).toShort())
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize)
            }.array()

            FileOutputStream(file).use { out ->
                out.write(header)
                val zeros = ByteArray(16 * 1024)
                var remaining = dataSize
                while (remaining > 0) {
                    val toWrite = minOf(remaining, zeros.size)
                    out.write(zeros, 0, toWrite)
                    remaining -= toWrite
                }
            }
        }
        return file
    }

    private fun cleanOldFiles(keepName: String?) {
        cacheDir.listFiles()?.forEach { file ->
            if (file.name != keepName) {
                file.delete()
            }
        }
    }

    private companion object {
        const val SILENT_WAV_DURATION_MS = 5000L
    }
}
