package com.cutline.app.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.cutline.app.effects.EffectsRepository
import com.cutline.app.logging.CutlineLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiWorkArea
import java.io.File
import kotlin.math.roundToInt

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
    private val effectsRepository: EffectsRepository? = null,
    private val clipTimeProcessor: ClipTimeProcessor? = null,
) {
    private val appContext: Context = context.applicationContext
    private val cacheDir: File = File(appContext.cacheDir, "prerender/$projectId").apply {
        if (!exists()) mkdirs()
    }

    private val _state = MutableStateFlow<PrerenderState>(PrerenderState.Idle)
    val state: StateFlow<PrerenderState> = _state.asStateFlow()

    private var activeTransformer: Transformer? = null
    private var buildJob: Job? = null
    private var progressJob: Job? = null
    @Volatile
    private var isReleased: Boolean = false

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
        buildJob?.cancel()
        buildJob = null
        progressJob?.cancel()
        progressJob = null
        runCatching { activeTransformer?.cancel() }
        activeTransformer = null
        _state.value = PrerenderState.Idle
    }

    fun release() {
        isReleased = true
        cancel()
        cleanOldFiles(keepName = null)
    }

    fun startPrerender(
        snapshot: FfiTimelineSnapshot,
        useProxies: Boolean,
    ) {
        if (isReleased) return
        val workArea = snapshot.workArea ?: return
        val startMs = workArea.startMs.toLong()
        val endMs = workArea.endMs.toLong()
        if (endMs <= startMs) return

        cancel()
        _state.value = PrerenderState.Rendering(0)
        val targetRevision = snapshot.timelineRevision

        buildJob = scope.launch(Dispatchers.Main) {
            val prepResult = withContext(Dispatchers.IO) {
                runCatching {
                    cleanOldFiles(keepName = null)
                    val (previewW, previewH) = computePreviewResolution(
                        snapshot.meta.width.toInt(),
                        snapshot.meta.height.toInt(),
                    )
                    val projectFps = snapshot.meta.fps.toInt().coerceIn(15, 60)
                    val installedEffects = effectsRepository
                        ?.listInstalledPackages()
                        ?.associateBy { it.manifest.id }
                        .orEmpty()
                    CompositionBuilder.buildMedia3Composition(
                        context = appContext,
                        snapshot = snapshot,
                        areaStartMs = startMs,
                        areaEndMs = endMs,
                        useProxies = useProxies,
                        outputWidth = previewW,
                        outputHeight = previewH,
                        projectFps = projectFps,
                        allowEmptyTimeline = false,
                        installedEffects = installedEffects,
                        processedFileResolver = { c, a -> clipTimeProcessor?.resolveReadyFile(c, a) },
                    )
                }
            }

            if (!isActive || isReleased) return@launch

            val composition = prepResult.getOrElse { t ->
                CutlineLogger.e("Prerender", "Failed to build prerender composition", t)
                _state.value = PrerenderState.Failed(
                    t.message ?: "Ошибка подготовки композиции предрендера",
                )
                return@launch
            }

            if (composition == null) {
                _state.value = PrerenderState.Failed("В выделенной зоне нет клипов для предрендера")
                return@launch
            }

            val outFile = File(cacheDir, "preview_cache_${targetRevision}.mp4")
            val tempFile = File(cacheDir, "preview_cache_${targetRevision}.tmp.mp4")
            if (tempFile.exists()) tempFile.delete()

            val encoderFactory = DefaultEncoderFactory.Builder(appContext)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(2_500_000)
                        .setiFrameIntervalSeconds(0.5f)
                        .build(),
                )
                .build()

            CutlineLogger.i("Prerender", "Starting prerender [${startMs}..$endMs] rev=$targetRevision")

            val transformer = Transformer.Builder(appContext)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(c: Composition, exportResult: ExportResult) {
                        progressJob?.cancel()
                        progressJob = null
                        activeTransformer = null
                        if (isReleased) {
                            tempFile.delete()
                            return
                        }
                        if (outFile.exists()) outFile.delete()
                        if (!tempFile.renameTo(outFile)) {
                            runCatching {
                                tempFile.copyTo(outFile, overwrite = true)
                                tempFile.delete()
                            }
                        }
                        cleanOldFiles(keepName = outFile.name)
                        CutlineLogger.i("Prerender", "Prerender completed rev=$targetRevision")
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
                        CutlineLogger.e("Prerender", "Prerender Transformer error", exportException)
                        _state.value = PrerenderState.Failed(
                            exportException.message ?: "Ошибка предрендера",
                        )
                    }
                })
                .build()

            activeTransformer = transformer
            runCatching {
                transformer.start(composition, tempFile.absolutePath)
            }.onFailure { err ->
                activeTransformer = null
                tempFile.delete()
                CutlineLogger.e("Prerender", "Failed to start Transformer", err)
                _state.value = PrerenderState.Failed(err.message ?: "Не удалось запустить предрендер")
                return@launch
            }

            val holder = ProgressHolder()
            progressJob = scope.launch(Dispatchers.Main) {
                while (isActive && !isReleased) {
                    val state = runCatching { transformer.getProgress(holder) }
                        .getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        _state.value = PrerenderState.Rendering(holder.progress.coerceIn(0, 99))
                    }
                    delay(120)
                }
            }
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
