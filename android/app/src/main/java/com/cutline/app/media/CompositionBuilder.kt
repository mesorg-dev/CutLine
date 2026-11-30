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
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.cutline.app.effects.EffectChainBuilder
import com.cutline.app.effects.InstalledEffectPackage
import com.cutline.app.logging.CutlineLogger
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiTrack
import uniffi.cutline_ffi.FfiTrackKind
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToLong

sealed interface PlannedVideoSegment {
    val timelineStartMs: Long
    val durationMs: Long

    data class BlackGap(
        override val timelineStartMs: Long,
        override val durationMs: Long,
    ) : PlannedVideoSegment

    data class VideoClip(
        val clip: FfiTimelineClip,
        val asset: FfiMediaAsset,
        val mediaPath: String,
        override val timelineStartMs: Long,
        override val durationMs: Long,
        val sourceStartMs: Long,
        val sourceEndMs: Long,
        val speed: Float,
        val segmentSourceOffsetMs: Long = 0L,
        val nextClipOnTrack: FfiTimelineClip? = null,
        val isStillImage: Boolean = false,
        val usingProcessedTimeFile: Boolean = false,
    ) : PlannedVideoSegment
}

sealed interface PlannedAudioSegment {
    val timelineStartMs: Long
    val durationMs: Long

    data class SilentGap(
        override val timelineStartMs: Long,
        override val durationMs: Long,
    ) : PlannedAudioSegment

    data class AudioClip(
        val clip: FfiTimelineClip,
        val asset: FfiMediaAsset,
        val mediaPath: String,
        override val timelineStartMs: Long,
        override val durationMs: Long,
        val sourceStartMs: Long,
        val sourceEndMs: Long,
        val speed: Float,
    ) : PlannedAudioSegment
}

data class TimelineCompositionPlan(
    val areaStartMs: Long,
    val areaEndMs: Long,
    val videoSegments: List<PlannedVideoSegment>,
    val audioTracks: List<List<PlannedAudioSegment>>,
    val hasRealClips: Boolean,
)

/**
 * Pure timeline sequence planner & Media3 [Composition] builder shared by
 * [WorkAreaPrerenderer] and final export.
 *
 * Guarantees gap-free video/audio sequences with explicit black/silent gaps
 * and strictly positive segment durations (`>= 1ms`).
 */
object CompositionBuilder {

    const val SILENT_WAV_DURATION_MS: Long = 5000L

    fun planTimeline(
        snapshot: FfiTimelineSnapshot,
        rangeStartMs: Long,
        rangeEndMs: Long,
        useProxies: Boolean,
        hasAudioTrack: (String) -> Boolean,
        processedFileResolver: ((FfiTimelineClip, FfiMediaAsset) -> File?)? = null,
    ): TimelineCompositionPlan {
        val safeStart = rangeStartMs.coerceAtLeast(0L)
        val safeEnd = rangeEndMs.coerceAtLeast(safeStart)
        if (safeEnd <= safeStart) {
            return TimelineCompositionPlan(
                areaStartMs = safeStart,
                areaEndMs = safeStart,
                videoSegments = emptyList(),
                audioTracks = emptyList(),
                hasRealClips = false,
            )
        }

        val assetsById = snapshot.assets.associateBy { it.id }

        val primaryVideoTrack: FfiTrack? = snapshot.tracks.firstOrNull {
            it.kind == FfiTrackKind.VIDEO && !it.muted && hasClipsInRange(it.clips, safeStart, safeEnd)
        } ?: snapshot.tracks.firstOrNull {
            it.kind == FfiTrackKind.VIDEO && hasClipsInRange(it.clips, safeStart, safeEnd)
        }

        val unmutedAudioTracks = snapshot.tracks.filter {
            it.kind == FfiTrackKind.AUDIO && !it.muted && hasClipsInRange(it.clips, safeStart, safeEnd)
        }

        val videoSegments = planVideoSegments(
            clips = primaryVideoTrack?.clips.orEmpty(),
            assetsById = assetsById,
            areaStartMs = safeStart,
            areaEndMs = safeEnd,
            useProxies = useProxies,
            processedFileResolver = processedFileResolver,
        )

        val audioCandidateTracks = buildList {
            if (primaryVideoTrack != null && !primaryVideoTrack.muted) {
                add(primaryVideoTrack)
            }
            addAll(unmutedAudioTracks)
        }

        val audioTracks = audioCandidateTracks.mapNotNull { track ->
            val planned = planAudioSegments(
                clips = track.clips,
                assetsById = assetsById,
                areaStartMs = safeStart,
                areaEndMs = safeEnd,
                hasAudioTrack = hasAudioTrack,
            )
            planned.takeIf { segs -> segs.any { it is PlannedAudioSegment.AudioClip } }
        }

        val hasRealClips = videoSegments.any { it is PlannedVideoSegment.VideoClip } ||
            audioTracks.isNotEmpty()

        return TimelineCompositionPlan(
            areaStartMs = safeStart,
            areaEndMs = safeEnd,
            videoSegments = videoSegments,
            audioTracks = audioTracks,
            hasRealClips = hasRealClips,
        )
    }

    fun planVideoSegments(
        clips: List<FfiTimelineClip>,
        assetsById: Map<String, FfiMediaAsset>,
        areaStartMs: Long,
        areaEndMs: Long,
        useProxies: Boolean,
        processedFileResolver: ((FfiTimelineClip, FfiMediaAsset) -> File?)? = null,
    ): List<PlannedVideoSegment> {
        val safeStart = areaStartMs.coerceAtLeast(0L)
        val safeEnd = areaEndMs.coerceAtLeast(safeStart)
        if (safeEnd <= safeStart) return emptyList()

        val sorted = clips.sortedBy { it.timelineStartMs }
        val result = mutableListOf<PlannedVideoSegment>()
        var cursorMs = safeStart

        for ((clipIndex, clip) in sorted.withIndex()) {
            val clipStart = clip.timelineStartMs.toLong().coerceAtLeast(0L)
            val clipDur = clip.timelineDurationMs.toLong().coerceAtLeast(0L)
            if (clipDur <= 0L) continue
            val clipEnd = clipStart + clipDur
            if (clipEnd <= safeStart || clipStart >= safeEnd) continue

            val asset = assetsById[clip.assetId] ?: continue
            val segStart = maxOf(clipStart, safeStart, cursorMs)
            val segEnd = minOf(clipEnd, safeEnd)
            val segDur = segEnd - segStart
            if (segDur <= 0L) continue

            if (segStart > cursorMs) {
                result.add(
                    PlannedVideoSegment.BlackGap(
                        timelineStartMs = cursorMs,
                        durationMs = (segStart - cursorMs).coerceAtLeast(1L),
                    ),
                )
            }

            val processedFile = if (!asset.isStillImage) {
                processedFileResolver?.invoke(clip, asset)
            } else {
                null
            }
            val rawSpeed = clip.speed
            val baseSpeed = if (rawSpeed.isFinite()) rawSpeed.coerceIn(0.25f, 4.0f) else 1.0f
            val mediaPath: String
            val speed: Float
            val segOffsetSourceMs: Long
            val srcStartMs: Long
            val srcEndMs: Long
            val usingProcessed = processedFile != null && processedFile.exists()

            if (asset.isStillImage) {
                mediaPath = asset.sourcePath
                speed = 1.0f
                segOffsetSourceMs = (segStart - clipStart).coerceAtLeast(0L)
                srcStartMs = 0L
                srcEndMs = segDur.coerceAtLeast(1L)
            } else if (usingProcessed && processedFile != null) {
                mediaPath = processedFile.absolutePath
                speed = 1.0f
                segOffsetSourceMs = (segStart - clipStart).coerceAtLeast(0L)
                srcStartMs = segOffsetSourceMs
                srcEndMs = (segEnd - clipStart).coerceAtLeast(srcStartMs + 1L)
            } else {
                mediaPath = resolveEffectiveMediaPath(asset, useProxies)
                speed = baseSpeed
                val assetDuration = asset.durationMs.toLong().coerceAtLeast(2L)
                val srcInBase = clip.sourceInMs.toLong().coerceIn(0L, assetDuration - 1L)
                segOffsetSourceMs = ((segStart - clipStart) * speed.toDouble()).roundToLong().coerceAtLeast(0L)
                srcStartMs = (srcInBase + segOffsetSourceMs)
                    .coerceIn(0L, assetDuration - 1L)
                srcEndMs = (srcInBase + ((segEnd - clipStart) * speed.toDouble()).roundToLong())
                    .coerceIn(srcStartMs + 1L, assetDuration)
            }

            val nextClip = sorted.getOrNull(clipIndex + 1)
            result.add(
                PlannedVideoSegment.VideoClip(
                    clip = clip,
                    asset = asset,
                    mediaPath = mediaPath,
                    timelineStartMs = segStart,
                    durationMs = segDur,
                    sourceStartMs = srcStartMs,
                    sourceEndMs = srcEndMs,
                    speed = speed,
                    segmentSourceOffsetMs = segOffsetSourceMs,
                    nextClipOnTrack = nextClip,
                    isStillImage = asset.isStillImage,
                    usingProcessedTimeFile = usingProcessed,
                ),
            )
            cursorMs = segEnd
        }

        if (cursorMs < safeEnd) {
            result.add(
                PlannedVideoSegment.BlackGap(
                    timelineStartMs = cursorMs,
                    durationMs = (safeEnd - cursorMs).coerceAtLeast(1L),
                ),
            )
        }

        return result
    }

    fun planAudioSegments(
        clips: List<FfiTimelineClip>,
        assetsById: Map<String, FfiMediaAsset>,
        areaStartMs: Long,
        areaEndMs: Long,
        hasAudioTrack: (String) -> Boolean,
    ): List<PlannedAudioSegment> {
        val safeStart = areaStartMs.coerceAtLeast(0L)
        val safeEnd = areaEndMs.coerceAtLeast(safeStart)
        if (safeEnd <= safeStart) return emptyList()

        val sorted = clips.sortedBy { it.timelineStartMs }
        val result = mutableListOf<PlannedAudioSegment>()
        var cursorMs = safeStart
        var audioClipCount = 0

        for (clip in sorted) {
            val clipStart = clip.timelineStartMs.toLong().coerceAtLeast(0L)
            val clipDur = clip.timelineDurationMs.toLong().coerceAtLeast(0L)
            if (clipDur <= 0L) continue
            val clipEnd = clipStart + clipDur
            if (clipEnd <= safeStart || clipStart >= safeEnd) continue

            val asset = assetsById[clip.assetId] ?: continue
            if (!hasAudioTrack(asset.sourcePath)) continue

            val segStart = maxOf(clipStart, safeStart, cursorMs)
            val segEnd = minOf(clipEnd, safeEnd)
            val segDur = segEnd - segStart
            if (segDur <= 0L) continue

            if (segStart > cursorMs) {
                result.add(
                    PlannedAudioSegment.SilentGap(
                        timelineStartMs = cursorMs,
                        durationMs = (segStart - cursorMs).coerceAtLeast(1L),
                    ),
                )
            }

            val rawSpeed = clip.speed
            val speed = if (rawSpeed.isFinite()) rawSpeed.coerceIn(0.25f, 4.0f) else 1.0f
            val assetDuration = asset.durationMs.toLong().coerceAtLeast(2L)
            val srcInBase = clip.sourceInMs.toLong().coerceIn(0L, assetDuration - 1L)
            val srcStartMs = (srcInBase + ((segStart - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(0L, assetDuration - 1L)
            val srcEndMs = (srcInBase + ((segEnd - clipStart) * speed.toDouble()).roundToLong())
                .coerceIn(srcStartMs + 1L, assetDuration)

            result.add(
                PlannedAudioSegment.AudioClip(
                    clip = clip,
                    asset = asset,
                    mediaPath = asset.sourcePath,
                    timelineStartMs = segStart,
                    durationMs = segDur,
                    sourceStartMs = srcStartMs,
                    sourceEndMs = srcEndMs,
                    speed = speed,
                ),
            )
            cursorMs = segEnd
            audioClipCount += 1
        }

        if (audioClipCount == 0) return emptyList()

        if (cursorMs < safeEnd) {
            result.add(
                PlannedAudioSegment.SilentGap(
                    timelineStartMs = cursorMs,
                    durationMs = (safeEnd - cursorMs).coerceAtLeast(1L),
                ),
            )
        }

        return result
    }

    @OptIn(UnstableApi::class)
    fun buildMedia3Composition(
        context: Context,
        snapshot: FfiTimelineSnapshot,
        areaStartMs: Long,
        areaEndMs: Long,
        useProxies: Boolean,
        outputWidth: Int,
        outputHeight: Int,
        projectFps: Int,
        allowEmptyTimeline: Boolean = false,
        installedEffects: Map<String, InstalledEffectPackage> = emptyMap(),
        processedFileResolver: ((FfiTimelineClip, FfiMediaAsset) -> File?)? = null,
        extraVideoEffectsProvider: (PlannedVideoSegment.VideoClip) -> List<Effect> = { seg ->
            if (installedEffects.isEmpty()) {
                emptyList()
            } else {
                EffectChainBuilder.buildClipEffects(
                    clip = seg.clip,
                    nextClipOnTrack = seg.nextClipOnTrack,
                    installedPackages = installedEffects,
                    segmentSourceOffsetMs = seg.segmentSourceOffsetMs,
                    segmentSourceDurationMs = (seg.sourceEndMs - seg.sourceStartMs).coerceAtLeast(1L),
                )
            }
        },
    ): Composition? {
        val audioPresenceCache = HashMap<String, Boolean>()
        val plan = planTimeline(
            snapshot = snapshot,
            rangeStartMs = areaStartMs,
            rangeEndMs = areaEndMs,
            useProxies = useProxies,
            hasAudioTrack = { path -> probeHasAudioTrack(path, audioPresenceCache) },
            processedFileResolver = processedFileResolver,
        )

        if (!allowEmptyTimeline && !plan.hasRealClips) {
            return null
        }
        if (plan.videoSegments.isEmpty()) {
            return null
        }

        val safeW = outputWidth.coerceIn(256, 4096)
        val safeH = outputHeight.coerceIn(256, 4096)
        val safeFps = projectFps.coerceIn(15, 120)

        val blackFrameFile = ensureBlackFrameFile(context)
        val videoBuilder = EditedMediaItemSequence.Builder()
        for (segment in plan.videoSegments) {
            when (segment) {
                is PlannedVideoSegment.BlackGap -> {
                    videoBuilder.addItem(
                        buildBlackFrameItem(
                            blackFrameFile = blackFrameFile,
                            durationMs = segment.durationMs,
                            projectFps = safeFps,
                            width = safeW,
                            height = safeH,
                        ),
                    )
                }

                is PlannedVideoSegment.VideoClip -> {
                    val file = File(segment.mediaPath)
                    if (!file.exists()) {
                        CutlineLogger.w(
                            "CompositionBuilder",
                            "Missing video file ${segment.mediaPath}, substituting black gap",
                        )
                        videoBuilder.addItem(
                            buildBlackFrameItem(
                                blackFrameFile = blackFrameFile,
                                durationMs = segment.durationMs,
                                projectFps = safeFps,
                                width = safeW,
                                height = safeH,
                            ),
                        )
                        continue
                    }

                    val videoEffects = mutableListOf<Effect>(
                        Presentation.createForWidthAndHeight(
                            safeW,
                            safeH,
                            Presentation.LAYOUT_SCALE_TO_FIT,
                        ),
                    )
                    videoEffects.addAll(extraVideoEffectsProvider(segment))
                    if (abs(segment.speed - 1.0f) > 0.01f) {
                        videoEffects.add(SpeedChangeEffect(segment.speed))
                    }

                    val edited = if (segment.isStillImage) {
                        val imageItem = MediaItem.Builder()
                            .setUri(Uri.fromFile(file))
                            .setMimeType(MimeTypes.IMAGE_PNG)
                            .build()
                        EditedMediaItem.Builder(imageItem)
                            .setDurationUs(segment.durationMs.coerceAtLeast(1L) * 1000L)
                            .setFrameRate(safeFps)
                            .setRemoveAudio(true)
                            .setRemoveVideo(false)
                            .setEffects(Effects(emptyList(), videoEffects))
                            .build()
                    } else {
                        val mediaItem = MediaItem.Builder()
                            .setUri(Uri.fromFile(file))
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder()
                                    .setStartPositionMs(segment.sourceStartMs)
                                    .setEndPositionMs(segment.sourceEndMs)
                                    .build(),
                            )
                            .build()
                        EditedMediaItem.Builder(mediaItem)
                            .setRemoveAudio(true)
                            .setRemoveVideo(false)
                            .setEffects(Effects(emptyList(), videoEffects))
                            .build()
                    }
                    videoBuilder.addItem(edited)
                }
            }
        }

        val sequences = mutableListOf(videoBuilder.build())
        if (plan.audioTracks.isNotEmpty()) {
            val silentWavFile = ensureSilentWavFile(context)
            for (audioTrack in plan.audioTracks) {
                val audioBuilder = EditedMediaItemSequence.Builder()
                for (segment in audioTrack) {
                    when (segment) {
                        is PlannedAudioSegment.SilentGap -> {
                            appendSilentAudioGap(audioBuilder, silentWavFile, segment.durationMs)
                        }

                        is PlannedAudioSegment.AudioClip -> {
                            val file = File(segment.mediaPath)
                            if (!file.exists()) {
                                CutlineLogger.w(
                                    "CompositionBuilder",
                                    "Missing audio file ${segment.mediaPath}, substituting silence",
                                )
                                appendSilentAudioGap(audioBuilder, silentWavFile, segment.durationMs)
                                continue
                            }

                            val mediaItem = MediaItem.Builder()
                                .setUri(Uri.fromFile(file))
                                .setClippingConfiguration(
                                    MediaItem.ClippingConfiguration.Builder()
                                        .setStartPositionMs(segment.sourceStartMs)
                                        .setEndPositionMs(segment.sourceEndMs)
                                        .build(),
                                )
                                .build()

                            val audioProcessors = mutableListOf<AudioProcessor>()
                            if (abs(segment.speed - 1.0f) > 0.01f) {
                                audioProcessors.add(
                                    SonicAudioProcessor().apply { setSpeed(segment.speed) },
                                )
                            }

                            val edited = EditedMediaItem.Builder(mediaItem)
                                .setRemoveAudio(false)
                                .setRemoveVideo(true)
                                .setEffects(Effects(audioProcessors, emptyList()))
                                .build()
                            audioBuilder.addItem(edited)
                        }
                    }
                }
                sequences.add(audioBuilder.build())
            }
        }

        return Composition.Builder(sequences).build()
    }

    fun resolveEffectiveMediaPath(asset: FfiMediaAsset, useProxies: Boolean): String {
        val proxy = asset.proxyPath
        if (useProxies && !proxy.isNullOrBlank() && File(proxy).exists()) {
            return proxy
        }
        return asset.sourcePath
    }

    private fun hasClipsInRange(clips: List<FfiTimelineClip>, startMs: Long, endMs: Long): Boolean {
        return clips.any { c ->
            val s = c.timelineStartMs.toLong()
            val e = s + c.timelineDurationMs.toLong()
            e > startMs && s < endMs
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildBlackFrameItem(
        blackFrameFile: File,
        durationMs: Long,
        projectFps: Int,
        width: Int,
        height: Int,
    ): EditedMediaItem {
        val safeDurationMs = durationMs.coerceAtLeast(1L)
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(blackFrameFile))
            .setMimeType(MimeTypes.IMAGE_PNG)
            .build()

        val presentation = Presentation.createForWidthAndHeight(
            width,
            height,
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

    @OptIn(UnstableApi::class)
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

    private fun probeHasAudioTrack(
        sourcePath: String,
        cache: MutableMap<String, Boolean>,
    ): Boolean {
        cache[sourcePath]?.let { return it }
        val found = runCatching {
            if (!File(sourcePath).exists()) return@runCatching false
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
                runCatching { extractor.release() }
            }
        }.onFailure { err ->
            CutlineLogger.w("CompositionBuilder", "Audio probe failed for $sourcePath", err)
        }.getOrDefault(false)
        cache[sourcePath] = found
        return found
    }

    private fun ensureBlackFrameFile(context: Context): File {
        val file = File(context.cacheDir, "black_frame.png")
        if (!file.exists() || file.length() == 0L) {
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bmp.eraseColor(Color.BLACK)
                FileOutputStream(file).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            } finally {
                bmp.recycle()
            }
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
                putInt(16)
                putShort(1)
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
}
