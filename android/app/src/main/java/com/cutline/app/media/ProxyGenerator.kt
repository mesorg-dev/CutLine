package com.cutline.app.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiProxyConfig
import uniffi.cutline_ffi.FfiProxyQuality
import uniffi.cutline_ffi.FfiProxyResolution
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.resume

sealed interface ProxyJobStatus {
    data object Idle : ProxyJobStatus
    data class Generating(val progressPercent: Int) : ProxyJobStatus
    data class Ready(val proxyPath: String) : ProxyJobStatus
    data class Failed(val message: String) : ProxyJobStatus
}

@OptIn(UnstableApi::class)
class ProxyGenerator(
    context: Context,
    private val scope: CoroutineScope,
    private val projectId: String,
    private val onProxyReady: (assetId: String, proxyPath: String) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private val proxiesDir: File = File(appContext.filesDir, "projects/$projectId/proxies").apply {
        if (!exists()) mkdirs()
    }

    private val _statuses = MutableStateFlow<Map<String, ProxyJobStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, ProxyJobStatus>> = _statuses.asStateFlow()

    private data class ProxyRequest(
        val asset: FfiMediaAsset,
        val config: FfiProxyConfig,
    )

    private val queue = ConcurrentLinkedQueue<ProxyRequest>()
    private var workerJob: Job? = null
    private var activeTransformer: Transformer? = null
    @Volatile
    private var isReleased: Boolean = false

    fun syncInitialAssets(assets: List<FfiMediaAsset>) {
        if (isReleased) return
        val current = _statuses.value.toMutableMap()
        assets.forEach { asset ->
            val path = asset.proxyPath
            if (path != null && File(path).exists()) {
                current[asset.id] = ProxyJobStatus.Ready(path)
            } else if (current[asset.id] !is ProxyJobStatus.Generating) {
                current[asset.id] = ProxyJobStatus.Idle
            }
        }
        _statuses.value = current
    }

    fun enqueue(asset: FfiMediaAsset, config: FfiProxyConfig) {
        if (isReleased) return
        if (queue.any { it.asset.id == asset.id }) return
        queue.add(ProxyRequest(asset, config))
        setStatus(asset.id, ProxyJobStatus.Generating(0))
        if (workerJob?.isActive != true) {
            startWorker()
        }
    }

    fun clearAllProxies(): Long {
        workerJob?.cancel()
        workerJob = null
        queue.clear()
        scope.launch(Dispatchers.Main) {
            runCatching { activeTransformer?.cancel() }
            activeTransformer = null
        }

        val files = proxiesDir.listFiles().orEmpty()
        var deletedBytes = 0L
        files.forEach { f ->
            deletedBytes += f.length()
            f.delete()
        }
        _statuses.value = _statuses.value.mapValues { ProxyJobStatus.Idle }
        CutlineLogger.i("Proxy", "Cleared proxy cache (${deletedBytes / 1024} KB)")
        return deletedBytes
    }

    fun cacheSizeBytes(): Long {
        return proxiesDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun release() {
        isReleased = true
        workerJob?.cancel()
        workerJob = null
        queue.clear()
        runCatching { activeTransformer?.cancel() }
        activeTransformer = null
    }

    private fun startWorker() {
        if (isReleased) return
        workerJob = scope.launch(Dispatchers.Main) {
            while (isActive && !isReleased) {
                val next = queue.poll() ?: break
                CutlineLogger.i("Proxy", "Generating proxy for asset=${next.asset.id}")
                runCatching {
                    transcodeProxy(next.asset, next.config)
                }.onSuccess { outFile ->
                    CutlineLogger.i("Proxy", "Proxy ready for asset=${next.asset.id}")
                    setStatus(next.asset.id, ProxyJobStatus.Ready(outFile.absolutePath))
                    onProxyReady(next.asset.id, outFile.absolutePath)
                }.onFailure { err ->
                    CutlineLogger.e("Proxy", "Proxy failed for asset=${next.asset.id}", err)
                    setStatus(
                        next.asset.id,
                        ProxyJobStatus.Failed(err.message ?: "Ошибка создания прокси"),
                    )
                }
            }
        }
    }

    private suspend fun transcodeProxy(
        asset: FfiMediaAsset,
        config: FfiProxyConfig,
    ): File {
        if (isReleased) error("ProxyGenerator released")
        val sourceFile = File(asset.sourcePath)
        if (!sourceFile.exists()) {
            error("Исходный файл не найден: ${asset.displayName}")
        }
        val targetFile = File(proxiesDir, "${asset.id}_proxy.mp4")
        val tempFile = File(proxiesDir, "${asset.id}_proxy.tmp.mp4")
        if (tempFile.exists()) tempFile.delete()

        val targetHeight = when (config.resolutionPreset) {
            FfiProxyResolution.P360 -> 360
            FfiProxyResolution.P540 -> 540
            FfiProxyResolution.P720 -> 720
        }
        val bitrateBps = when (config.quality) {
            FfiProxyQuality.LOW -> 1_200_000
            FfiProxyQuality.MEDIUM -> 2_500_000
            FfiProxyQuality.HIGH -> 4_500_000
        }
        val keyframeSec = (config.keyframeIntervalMs.toFloat() / 1000f).coerceIn(0.25f, 5.0f)

        val videoEffects = mutableListOf<Effect>(
            Presentation.createForHeight(targetHeight),
        )
        config.fpsLimit?.let { fpsLimit ->
            if (fpsLimit > 0u) {
                videoEffects.add(FrameDropEffect.createDefaultFrameDropEffect(fpsLimit.toFloat()))
            }
        }

        val mediaItem = MediaItem.fromUri(Uri.fromFile(sourceFile))
        val editedItem = EditedMediaItem.Builder(mediaItem)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val encoderFactory = DefaultEncoderFactory.Builder(appContext)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(bitrateBps)
                    .setiFrameIntervalSeconds(keyframeSec)
                    .build(),
            )
            .build()

        val result = suspendCancellableCoroutine<Result<File>> { cont ->
            var progressJob: Job? = null
            val transformer = Transformer.Builder(appContext)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        progressJob?.cancel()
                        activeTransformer = null
                        if (targetFile.exists()) targetFile.delete()
                        if (!tempFile.renameTo(targetFile)) {
                            runCatching {
                                tempFile.copyTo(targetFile, overwrite = true)
                                tempFile.delete()
                            }
                        }
                        if (cont.isActive) cont.resume(Result.success(targetFile))
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) {
                        progressJob?.cancel()
                        activeTransformer = null
                        tempFile.delete()
                        if (cont.isActive) cont.resume(Result.failure(exportException))
                    }
                })
                .build()

            activeTransformer = transformer
            runCatching {
                transformer.start(editedItem, tempFile.absolutePath)
            }.onFailure { err ->
                activeTransformer = null
                tempFile.delete()
                if (cont.isActive) cont.resume(Result.failure(err))
                return@suspendCancellableCoroutine
            }

            val holder = ProgressHolder()
            progressJob = scope.launch(Dispatchers.Main) {
                while (isActive && !isReleased) {
                    val state = runCatching { transformer.getProgress(holder) }.getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        setStatus(asset.id, ProxyJobStatus.Generating(holder.progress.coerceIn(0, 99)))
                    }
                    delay(150)
                }
            }

            cont.invokeOnCancellation {
                progressJob.cancel()
                runCatching { transformer.cancel() }
                tempFile.delete()
                activeTransformer = null
            }
        }

        return withContext(Dispatchers.IO) {
            result.getOrThrow()
        }
    }

    private fun setStatus(assetId: String, status: ProxyJobStatus) {
        _statuses.value = _statuses.value.toMutableMap().apply {
            put(assetId, status)
        }
    }
}
