package com.cutline.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.cutline.app.logging.CutlineLogger
import com.cutline.app.ui.timeline.TimeCurveMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiTimelineClip
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToLong

sealed interface ClipTimeJobState {
    data class Processing(val progress: Float) : ClipTimeJobState
    data class Ready(val filePath: String) : ClipTimeJobState
    data class Error(val message: String) : ClipTimeJobState
}

/**
 * Background processor & cache manager for speed-ramped and reversed video clips.
 * Outputs processed clips into `projects/<projectId>/cache/time_<clipId>_<hash>.mp4`.
 */
class ClipTimeProcessor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val projectId: String,
) {
    private val _states = MutableStateFlow<Map<String, ClipTimeJobState>>(emptyMap())
    val states: StateFlow<Map<String, ClipTimeJobState>> = _states.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Pair<String, Job>>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun cacheDir(): File {
        val dir = File(context.filesDir, "projects/$projectId/cache")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun mediaDir(): File {
        val dir = File(context.filesDir, "projects/$projectId/media")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun needsProcessing(clip: FfiTimelineClip, asset: FfiMediaAsset?): Boolean {
        if (asset == null || asset.isStillImage) return false
        return clip.reversed || !clip.speedRamp.isNullOrEmpty()
    }

    fun computeConfigHash(clip: FfiTimelineClip, asset: FfiMediaAsset): String {
        val sb = StringBuilder()
            .append(asset.sourcePath).append('|')
            .append(clip.sourceInMs).append('|')
            .append(clip.sourceOutMs).append('|')
            .append(clip.speed).append('|')
            .append(clip.reversed).append('|')
        clip.speedRamp?.forEach { pt ->
            sb.append(String.format(java.util.Locale.US, "%.4f:%.4f,", pt.sourceProgress, pt.speed))
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sb.toString().toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun cacheFileFor(clip: FfiTimelineClip, asset: FfiMediaAsset): File {
        val hash = computeConfigHash(clip, asset)
        return File(cacheDir(), "time_${clip.id}_$hash.mp4")
    }

    fun resolveReadyFile(clip: FfiTimelineClip, asset: FfiMediaAsset?): File? {
        if (asset == null || !needsProcessing(clip, asset)) return null
        val file = cacheFileFor(clip, asset)
        return if (file.exists() && file.length() > 1024L) file else null
    }

    fun ensureProcessed(
        clip: FfiTimelineClip,
        asset: FfiMediaAsset?,
        onReady: (() -> Unit)? = null,
    ) {
        if (asset == null || !needsProcessing(clip, asset)) {
            jobs.remove(clip.id)?.second?.cancel()
            _states.update { it - clip.id }
            return
        }
        val outFile = cacheFileFor(clip, asset)
        if (outFile.exists() && outFile.length() > 1024L) {
            _states.update { it + (clip.id to ClipTimeJobState.Ready(outFile.absolutePath)) }
            return
        }

        val hash = computeConfigHash(clip, asset)
        val existing = jobs[clip.id]
        if (existing != null && existing.first == hash && existing.second.isActive) {
            return
        }
        existing?.second?.cancel()

        val job = scope.launch {
            _states.update { it + (clip.id to ClipTimeJobState.Processing(0f)) }
            val tmpFile = File(cacheDir(), "time_${clip.id}_${hash}.tmp.mp4")
            try {
                if (tmpFile.exists()) tmpFile.delete()
                if (clip.reversed) {
                    renderReversedClip(clip, asset, tmpFile) { prog ->
                        _states.update { it + (clip.id to ClipTimeJobState.Processing(prog)) }
                    }
                } else {
                    renderSpeedRampClip(clip, asset, tmpFile) { prog ->
                        _states.update { it + (clip.id to ClipTimeJobState.Processing(prog)) }
                    }
                }
                if (tmpFile.exists() && tmpFile.length() > 1024L) {
                    if (outFile.exists()) outFile.delete()
                    check(tmpFile.renameTo(outFile)) { "Не удалось сохранить кэш скорости" }
                    _states.update { it + (clip.id to ClipTimeJobState.Ready(outFile.absolutePath)) }
                    onReady?.invoke()
                } else {
                    error("Пустой выходной файл обработки скорости")
                }
            } catch (ce: CancellationException) {
                tmpFile.delete()
                throw ce
            } catch (t: Throwable) {
                tmpFile.delete()
                CutlineLogger.e("ClipTimeProcessor", "Failed processing clip ${clip.id}: ${t.message}", t)
                _states.update {
                    it + (clip.id to ClipTimeJobState.Error(t.message ?: "Ошибка обработки"))
                }
            }
        }
        jobs[clip.id] = hash to job
    }

    @OptIn(UnstableApi::class)
    private suspend fun renderSpeedRampClip(
        clip: FfiTimelineClip,
        asset: FfiMediaAsset,
        outFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val sourceFile = File(asset.sourcePath)
        check(sourceFile.exists()) { "Файл не найден: ${asset.sourcePath}" }

        val srcIn = clip.sourceInMs.toLong().coerceAtLeast(0L)
        val srcOut = clip.sourceOutMs.toLong().coerceAtLeast(srcIn + 1L)
        val sourceSpan = (srcOut - srcIn).coerceAtLeast(1L)
        val steps = TimeCurveMath.buildQuantizedSteps(sourceSpan, clip.speed, clip.speedRamp)
        val hasAudio = withContext(Dispatchers.IO) { probeHasAudio(asset.sourcePath) }

        val speedProvider = object : SpeedProvider {
            override fun getSpeed(timeUs: Long): Float {
                var chosen = steps.first().speed
                for (step in steps) {
                    if (step.startSourceUs <= timeUs) {
                        chosen = step.speed
                    } else {
                        break
                    }
                }
                return chosen.coerceIn(TimeCurveMath.MIN_SPEED_RAMP, TimeCurveMath.MAX_SPEED_RAMP)
            }

            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
                for (step in steps) {
                    if (step.startSourceUs > timeUs) {
                        return step.startSourceUs
                    }
                }
                return C.TIME_UNSET
            }
        }

        val pair = Effects.createExperimentalSpeedChangingEffect(speedProvider)
        val audioProcessors: List<AudioProcessor> = if (hasAudio) listOf(pair.first) else emptyList()
        val videoEffects: List<Effect> = listOf(pair.second)

        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(sourceFile))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(srcIn)
                    .setEndPositionMs(srcOut)
                    .build(),
            )
            .build()

        val edited = EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(!hasAudio)
            .setRemoveVideo(false)
            .setEffects(Effects(audioProcessors, videoEffects))
            .build()

        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                var finished = false
                val transformer = Transformer.Builder(context)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (!finished) {
                                finished = true
                                onProgress(1f)
                                if (cont.isActive) cont.resume(Unit)
                            }
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            if (!finished) {
                                finished = true
                                if (cont.isActive) cont.resumeWithException(exportException)
                            }
                        }
                    })
                    .build()

                val progressHolder = ProgressHolder()
                val poll = object : Runnable {
                    override fun run() {
                        if (finished) return
                        if (transformer.getProgress(progressHolder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress((progressHolder.progress / 100f).coerceIn(0f, 0.99f))
                        }
                        mainHandler.postDelayed(this, 180L)
                    }
                }

                cont.invokeOnCancellation {
                    finished = true
                    mainHandler.removeCallbacks(poll)
                    runCatching { transformer.cancel() }
                }

                transformer.start(edited, outFile.absolutePath)
                mainHandler.postDelayed(poll, 180L)
            }
        }
    }

    private suspend fun renderReversedClip(
        clip: FfiTimelineClip,
        asset: FfiMediaAsset,
        outFile: File,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val sourceSpan = (clip.sourceOutMs - clip.sourceInMs).toLong().coerceAtLeast(1L)
        val outDurationMs = clip.timelineDurationMs.toLong().coerceAtLeast(33L)
        val fps = 30
        val rawW = (asset.width?.toInt() ?: 1280).coerceIn(256, 1080)
        val rawH = (asset.height?.toInt() ?: 720).coerceIn(256, 1920)
        // Ensure even dimensions for AVC encoder
        val encW = (rawW and 1.inv()).coerceAtLeast(256)
        val encH = (rawH and 1.inv()).coerceAtLeast(256)

        val retriever = MediaMetadataRetriever()
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var surface: android.view.Surface? = null

        try {
            retriever.setDataSource(asset.sourcePath)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, encW, encH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (encW * encH * 5).coerceIn(1_500_000, 10_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = codec
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = codec.createInputSurface()
            surface = inputSurface
            codec.start()

            val localMuxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = localMuxer
            val bufferInfo = MediaCodec.BufferInfo()
            val frameUs = 1_000_000L / fps
            var writtenFrames = 0L

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) codec.signalEndOfInputStream()
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!endOfStream) break
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            trackIndex = localMuxer.addTrack(codec.outputFormat)
                            localMuxer.start()
                            muxerStarted = true
                        }
                    } else if (outIdx >= 0) {
                        val encoded = codec.getOutputBuffer(outIdx)
                        if (encoded != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
                            bufferInfo.presentationTimeUs = writtenFrames * frameUs
                            writtenFrames += 1L
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            localMuxer.writeSampleData(trackIndex, encoded, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }

            val totalFrames = ((outDurationMs * fps) / 1000L).toInt().coerceAtLeast(2)
            val srcIn = clip.sourceInMs.toLong()
            val destRect = Rect(0, 0, encW, encH)

            for (frameIdx in 0 until totalFrames) {
                coroutineContext.ensureActive()
                val outMs = ((frameIdx.toDouble() / totalFrames.toDouble()) * outDurationMs).roundToLong()
                val srcOffsetMs = TimeCurveMath.mapTimelineToSourceOffsetMs(
                    localTimelineMs = outMs,
                    sourceSpanMs = sourceSpan,
                    constantSpeed = clip.speed,
                    ramp = clip.speedRamp,
                    reversed = true,
                )
                val targetSourceUs = (srcIn + srcOffsetMs).coerceAtLeast(0L) * 1000L
                val bmp = retriever.getFrameAtTime(targetSourceUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(targetSourceUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)

                val canvas: Canvas = inputSurface.lockCanvas(null)
                try {
                    canvas.drawColor(android.graphics.Color.BLACK)
                    if (bmp != null) {
                        canvas.drawBitmap(bmp, null, destRect, null)
                        bmp.recycle()
                    }
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainEncoder(endOfStream = false)
                onProgress(((frameIdx + 1).toFloat() / totalFrames.toFloat()).coerceIn(0f, 0.98f))
                if (frameIdx % 4 == 0) delay(1L)
            }
            drainEncoder(endOfStream = true)
            onProgress(1f)
        } finally {
            runCatching { retriever.release() }
            runCatching { surface?.release() }
            runCatching {
                encoder?.stop()
                encoder?.release()
            }
            runCatching {
                if (muxerStarted) muxer?.stop()
                muxer?.release()
            }
        }
    }

    suspend fun extractFreezeFramePng(
        videoPath: String,
        sourceTimeMs: Long,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoPath)
                val us = sourceTimeMs.coerceAtLeast(0L) * 1000L
                val bmp: Bitmap = retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
                    ?: error("Не удалось извлечь кадр в указанной позиции")

                val outFile = File(mediaDir(), "freeze_${UUID.randomUUID()}.png")
                FileOutputStream(outFile).use { fos ->
                    check(bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                        "Не удалось записать PNG стоп-кадра"
                    }
                }
                bmp.recycle()
                outFile
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    private fun probeHasAudio(path: String): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(path)
            (0 until extractor.trackCount).any { idx ->
                extractor.getTrackFormat(idx)
                    .getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun release() {
        jobs.values.forEach { it.second.cancel() }
        jobs.clear()
        mainHandler.removeCallbacksAndMessages(null)
    }
}
