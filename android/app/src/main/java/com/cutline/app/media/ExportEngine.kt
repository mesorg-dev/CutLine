package com.cutline.app.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioEncoderSettings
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
import uniffi.cutline_ffi.FfiExportConfig
import uniffi.cutline_ffi.FfiExportFormat
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiVideoCodec
import uniffi.cutline_ffi.calcRecommendedBitrate
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExportRequestSpec(
    val width: Int,
    val height: Int,
    val fps: Int,
    val rangeStartMs: Long,
    val rangeEndMs: Long,
    val codec: FfiVideoCodec,
    val videoBitrateKbps: Int,
    val audioBitrateKbps: Int,
    val format: FfiExportFormat,
    val workAreaOnly: Boolean,
    val outputDisplayName: String,
) {
    val durationMs: Long get() = (rangeEndMs - rangeStartMs).coerceAtLeast(0L)
}

/**
 * Pure validation & parameter builder for final video export, testable on JVM without Media3 runtime.
 */
object ExportConfigBuilder {

    val SUPPORTED_AUDIO_BITRATES_KBPS = listOf(128, 192, 256, 320)
    const val MIN_MANUAL_VIDEO_KBPS = 2_000
    const val MAX_MANUAL_VIDEO_KBPS = 50_000

    fun buildExportSpec(
        snapshot: FfiTimelineSnapshot,
        config: FfiExportConfig,
        workAreaOnly: Boolean,
        autoBitrateProvider: (UInt, UInt, UInt, FfiVideoCodec) -> UInt = ::calcRecommendedBitrate,
    ): Result<ExportRequestSpec> = runCatching {
        if (config.format == FfiExportFormat.MKV) {
            error("Контейнер MKV пока доступен только на ПК — выберите MP4")
        }

        val width = snapshot.meta.width.toInt().coerceIn(256, 4096)
        val height = snapshot.meta.height.toInt().coerceIn(256, 4096)
        val fps = snapshot.meta.fps.toInt().coerceIn(15, 120)

        val workArea = snapshot.workArea
        val useWorkArea = workAreaOnly && workArea != null
        val rangeStartMs = if (useWorkArea) workArea!!.startMs.toLong().coerceAtLeast(0L) else 0L
        val rangeEndMs = if (useWorkArea) {
            workArea!!.endMs.toLong().coerceAtLeast(rangeStartMs)
        } else {
            snapshot.totalDurationMs.toLong().coerceAtLeast(0L)
        }

        if (rangeEndMs <= rangeStartMs) {
            error(
                if (useWorkArea) {
                    "Выделенная зона пуста"
                } else {
                    "На таймлайне нет клипов для экспорта"
                },
            )
        }

        val hasClipsInRange = snapshot.tracks.any { track ->
            track.clips.any { clip ->
                val s = clip.timelineStartMs.toLong()
                val e = s + clip.timelineDurationMs.toLong()
                e > rangeStartMs && s < rangeEndMs
            }
        }
        if (!hasClipsInRange) {
            error("В выбранном диапазоне нет клипов для экспорта")
        }

        val videoBitrateKbps = config.manualBitrateKbps?.let { manual ->
            manual.toInt().coerceIn(MIN_MANUAL_VIDEO_KBPS, MAX_MANUAL_VIDEO_KBPS)
        } ?: autoBitrateProvider(
            snapshot.meta.width,
            snapshot.meta.height,
            snapshot.meta.fps,
            config.codec,
        ).toInt().coerceIn(1_000, MAX_MANUAL_VIDEO_KBPS)

        val audioBitrateKbps = config.audioBitrateKbps.toInt().let { raw ->
            SUPPORTED_AUDIO_BITRATES_KBPS.minByOrNull { kotlin.math.abs(it - raw) } ?: 192
        }

        val safeName = snapshot.meta.name
            .trim()
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .trim('_')
            .take(28)
            .ifBlank { "Cutline" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "${safeName}_$stamp.mp4"

        ExportRequestSpec(
            width = width,
            height = height,
            fps = fps,
            rangeStartMs = rangeStartMs,
            rangeEndMs = rangeEndMs,
            codec = config.codec,
            videoBitrateKbps = videoBitrateKbps,
            audioBitrateKbps = audioBitrateKbps,
            format = config.format,
            workAreaOnly = useWorkArea,
            outputDisplayName = displayName,
        )
    }
}

sealed interface ExportState {
    data object Idle : ExportState
    data class Exporting(
        val progressPercent: Int,
        val elapsedMs: Long,
    ) : ExportState

    data class Completed(
        val shareUri: Uri?,
        val localFilePath: String,
        val displayName: String,
        val fileSizeBytes: Long,
        val savedToGallery: Boolean,
        val locationLabel: String,
        val elapsedMs: Long,
    ) : ExportState

    data class Failed(val message: String) : ExportState
}

@OptIn(UnstableApi::class)
class ExportEngine(
    context: Context,
    private val scope: CoroutineScope,
    private val effectsRepository: EffectsRepository,
    private val clipTimeProcessor: ClipTimeProcessor? = null,
) {
    private val appContext: Context = context.applicationContext
    private val exportsDir: File = File(appContext.cacheDir, "exports").apply {
        if (!exists()) mkdirs()
    }

    private val _state = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = _state.asStateFlow()

    private var activeTransformer: Transformer? = null
    private var exportJob: Job? = null
    private var progressJob: Job? = null
    @Volatile
    private var isReleased: Boolean = false

    fun resetState() {
        if (_state.value !is ExportState.Exporting) {
            _state.value = ExportState.Idle
        }
    }

    fun cancel() {
        exportJob?.cancel()
        exportJob = null
        progressJob?.cancel()
        progressJob = null
        runCatching { activeTransformer?.cancel() }
        activeTransformer = null
        CutlineLogger.i("Export", "Export cancelled by user")
        if (_state.value is ExportState.Exporting) {
            _state.value = ExportState.Idle
        }
    }

    fun release() {
        isReleased = true
        cancel()
    }

    fun startExport(
        snapshot: FfiTimelineSnapshot,
        config: FfiExportConfig,
        workAreaOnly: Boolean,
    ) {
        if (isReleased) return
        val spec = ExportConfigBuilder.buildExportSpec(snapshot, config, workAreaOnly)
            .getOrElse { err ->
                CutlineLogger.w("Export", "Export validation failed: ${err.message}")
                _state.value = ExportState.Failed(err.message ?: "Некорректные параметры экспорта")
                return
            }

        cancel()
        val startUptimeMs = SystemClock.uptimeMillis()
        _state.value = ExportState.Exporting(progressPercent = 0, elapsedMs = 0L)

        CutlineLogger.i(
            "Export",
            "Starting export ${spec.width}x${spec.height}@${spec.fps}fps codec=${spec.codec} " +
                "vBitrate=${spec.videoBitrateKbps}kbps aBitrate=${spec.audioBitrateKbps}kbps " +
                "range=[${spec.rangeStartMs}..${spec.rangeEndMs}] workAreaOnly=${spec.workAreaOnly}",
        )

        exportJob = scope.launch(Dispatchers.Main) {
            val prepResult = withContext(Dispatchers.IO) {
                runCatching {
                    exportsDir.mkdirs()
                    cleanOldTempFiles()
                    val installedEffects = effectsRepository
                        .listInstalledPackages()
                        .associateBy { it.manifest.id }

                    CompositionBuilder.buildMedia3Composition(
                        context = appContext,
                        snapshot = snapshot,
                        areaStartMs = spec.rangeStartMs,
                        areaEndMs = spec.rangeEndMs,
                        useProxies = false, // Always export using original source files
                        outputWidth = spec.width,
                        outputHeight = spec.height,
                        projectFps = spec.fps,
                        allowEmptyTimeline = false,
                        installedEffects = installedEffects,
                        processedFileResolver = { c, a -> clipTimeProcessor?.resolveReadyFile(c, a) },
                    )
                }
            }

            if (!isActive || isReleased) return@launch

            val composition = prepResult.getOrElse { err ->
                CutlineLogger.e("Export", "Failed to build export composition", err)
                _state.value = ExportState.Failed(err.message ?: "Ошибка подготовки композиции экспорта")
                return@launch
            }

            if (composition == null) {
                _state.value = ExportState.Failed("В выбранной области нет медиа для экспорта")
                return@launch
            }

            val tempFile = File(exportsDir, "export_tmp_${System.currentTimeMillis()}.mp4")
            val finalCacheFile = File(exportsDir, spec.outputDisplayName)
            if (tempFile.exists()) tempFile.delete()

            val videoMime = when (spec.codec) {
                FfiVideoCodec.H264 -> MimeTypes.VIDEO_H264
                FfiVideoCodec.H265 -> MimeTypes.VIDEO_H265
            }

            val encoderFactory = DefaultEncoderFactory.Builder(appContext)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(spec.videoBitrateKbps * 1000)
                        .build(),
                )
                .setRequestedAudioEncoderSettings(
                    AudioEncoderSettings.Builder()
                        .setBitrate(spec.audioBitrateKbps * 1000)
                        .build(),
                )
                .setEnableFallback(true)
                .build()

            var lastMilestone = 0
            val transformer = Transformer.Builder(appContext)
                .setVideoMimeType(videoMime)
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
                        finalizeExportFile(
                            tempFile = tempFile,
                            finalCacheFile = finalCacheFile,
                            displayName = spec.outputDisplayName,
                            elapsedMs = SystemClock.uptimeMillis() - startUptimeMs,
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
                        CutlineLogger.e("Export", "Transformer export error", exportException)
                        _state.value = ExportState.Failed(
                            exportException.message ?: "Ошибка кодирования видео",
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
                CutlineLogger.e("Export", "Failed to start export Transformer", err)
                _state.value = ExportState.Failed(err.message ?: "Не удалось запустить экспорт")
                return@launch
            }

            val holder = ProgressHolder()
            progressJob = scope.launch(Dispatchers.Main) {
                while (isActive && !isReleased) {
                    val state = runCatching { transformer.getProgress(holder) }
                        .getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                    val pct = if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        holder.progress.coerceIn(0, 99)
                    } else {
                        (_state.value as? ExportState.Exporting)?.progressPercent ?: 0
                    }
                    val elapsed = SystemClock.uptimeMillis() - startUptimeMs
                    if (pct >= lastMilestone + 25) {
                        lastMilestone = (pct / 25) * 25
                        CutlineLogger.i("Export", "Export progress: $pct% (${elapsed / 1000}s)")
                    }
                    _state.value = ExportState.Exporting(progressPercent = pct, elapsedMs = elapsed)
                    delay(150)
                }
            }
        }
    }

    private fun finalizeExportFile(
        tempFile: File,
        finalCacheFile: File,
        displayName: String,
        elapsedMs: Long,
    ) {
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                if (!tempFile.exists() || tempFile.length() == 0L) {
                    error("Итоговый видеофайл пуст")
                }
                if (finalCacheFile.exists()) finalCacheFile.delete()
                if (!tempFile.renameTo(finalCacheFile)) {
                    tempFile.copyTo(finalCacheFile, overwrite = true)
                    tempFile.delete()
                }
                val fileSize = finalCacheFile.length()
                val gallerySave = saveToAndroidGallery(finalCacheFile, displayName)
                val shareUri = gallerySave.uri ?: runCatching {
                    FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.fileprovider",
                        finalCacheFile,
                    )
                }.getOrNull()

                CutlineLogger.i(
                    "Export",
                    "Export completed: $displayName (${fileSize / (1024 * 1024)} MB, " +
                        "gallery=${gallerySave.savedToGallery}, ${elapsedMs / 1000}s)",
                )
                ExportState.Completed(
                    shareUri = shareUri,
                    localFilePath = finalCacheFile.absolutePath,
                    displayName = displayName,
                    fileSizeBytes = fileSize,
                    savedToGallery = gallerySave.savedToGallery,
                    locationLabel = gallerySave.locationLabel,
                    elapsedMs = elapsedMs,
                )
            }

            result.onSuccess { completed ->
                _state.value = completed
            }.onFailure { err ->
                CutlineLogger.e("Export", "Failed finalizing exported video", err)
                _state.value = ExportState.Failed(err.message ?: "Ошибка сохранения видео")
            }
        }
    }

    private data class GallerySaveResult(
        val uri: Uri?,
        val savedToGallery: Boolean,
        val locationLabel: String,
    )

    private fun saveToAndroidGallery(sourceFile: File, displayName: String): GallerySaveResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching {
                val resolver = appContext.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(
                        MediaStore.Video.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_MOVIES}/Cutline",
                    )
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore.insert returned null")

                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { input ->
                            input.copyTo(out)
                        }
                    } ?: error("Failed to open MediaStore output stream")

                    val publishValues = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                    }
                    resolver.update(uri, publishValues, null, null)
                    GallerySaveResult(
                        uri = uri,
                        savedToGallery = true,
                        locationLabel = "Галерея (Movies/Cutline)",
                    )
                } catch (e: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            }.onFailure { err ->
                CutlineLogger.w("Export", "MediaStore gallery save failed, keeping cache copy", err)
            }.getOrElse {
                GallerySaveResult(
                    uri = null,
                    savedToGallery = false,
                    locationLabel = "Кэш приложения (доступно через Поделиться)",
                )
            }
        }

        // API 26-28 fallback
        return runCatching {
            @Suppress("DEPRECATION")
            val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val cutlineDir = File(moviesDir, "Cutline").apply { mkdirs() }
            val destFile = File(cutlineDir, displayName)
            sourceFile.copyTo(destFile, overwrite = true)
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(destFile.absolutePath),
                arrayOf("video/mp4"),
                null,
            )
            GallerySaveResult(
                uri = Uri.fromFile(destFile),
                savedToGallery = true,
                locationLabel = "Movies/Cutline",
            )
        }.onFailure { err ->
            CutlineLogger.w("Export", "Legacy gallery save failed, keeping FileProvider copy", err)
        }.getOrElse {
            GallerySaveResult(
                uri = null,
                savedToGallery = false,
                locationLabel = "Кэш приложения (доступно через Поделиться)",
            )
        }
    }

    private fun cleanOldTempFiles() {
        exportsDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("export_tmp_")) {
                file.delete()
            }
        }
    }
}
