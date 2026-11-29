package com.cutline.app.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.cutline.app.logging.CutlineLogger
import uniffi.cutline_ffi.FfiAudioAnalysis
import uniffi.cutline_ffi.FfiBeatFocus
import uniffi.cutline_ffi.FfiMediaKind
import uniffi.cutline_ffi.analyzeAudioFile
import java.io.File
import java.util.UUID

data class ImportedMedia(
    val kind: FfiMediaKind,
    val displayName: String,
    val localPath: String,
    val durationMs: ULong,
    val width: UInt?,
    val height: UInt?,
    val fps: Float?,
    val waveformPeaks: List<Float>,
    val audioAnalysis: FfiAudioAnalysis?,
)

class MediaImporter(context: Context) {

    private val appContext: Context = context.applicationContext

    fun importMedia(
        projectId: String,
        uri: Uri,
        kind: FfiMediaKind,
        beatFocus: FfiBeatFocus = FfiBeatFocus.BASS,
    ): Result<ImportedMedia> {
        CutlineLogger.i("MediaImporter", "Starting import kind=$kind uri=$uri")
        return runCatching {
            val mediaDir = File(appContext.filesDir, "projects/$projectId/media").apply {
                if (!exists()) {
                    mkdirs()
                }
            }

            val displayName = runCatching { resolveDisplayName(uri) }.getOrNull() ?: defaultName(kind)
            val ext = runCatching { resolveExtension(uri, displayName, kind) }.getOrNull()
                ?: if (kind == FfiMediaKind.VIDEO) "mp4" else "mp3"
            val safeBase = displayName
                .substringBeforeLast('.')
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .take(40)
                .ifBlank { "media" }
            val localFile = File(mediaDir, "${UUID.randomUUID().toString().take(8)}_$safeBase.$ext")

            appContext.contentResolver.openInputStream(uri)?.use { input ->
                localFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: error("Не удалось прочитать выбранный файл")

            if (!localFile.exists() || localFile.length() == 0L) {
                localFile.delete()
                error("Импортированный файл пуст")
            }

            val metadata = extractMetadata(localFile.absolutePath, kind)

            if (kind == FfiMediaKind.AUDIO) {
                val analysis = analyzeAudioFile(
                    path = localFile.absolutePath,
                    focus = beatFocus,
                    peaksPerSecond = WAVEFORM_PEAKS_PER_SECOND,
                )
                val durationMs = when {
                    analysis.durationMs > 0uL && metadata.durationMs > 0uL ->
                        minOf(analysis.durationMs, metadata.durationMs)
                    analysis.durationMs > 0uL -> analysis.durationMs
                    else -> metadata.durationMs
                }
                CutlineLogger.i("MediaImporter", "Audio imported: $displayName (${durationMs}ms)")
                ImportedMedia(
                    kind = kind,
                    displayName = displayName,
                    localPath = localFile.absolutePath,
                    durationMs = durationMs.coerceAtLeast(100uL),
                    width = null,
                    height = null,
                    fps = null,
                    waveformPeaks = analysis.waveformPeaks,
                    audioAnalysis = analysis,
                )
            } else {
                CutlineLogger.i(
                    "MediaImporter",
                    "Video imported: $displayName (${metadata.width}x${metadata.height}, ${metadata.durationMs}ms)",
                )
                ImportedMedia(
                    kind = kind,
                    displayName = displayName,
                    localPath = localFile.absolutePath,
                    durationMs = metadata.durationMs.coerceAtLeast(100uL),
                    width = metadata.width,
                    height = metadata.height,
                    fps = metadata.fps,
                    waveformPeaks = emptyList(),
                    audioAnalysis = null,
                )
            }
        }.onFailure { err ->
            CutlineLogger.e("MediaImporter", "Import failed for $uri", err)
        }
    }

    fun reanalyzeAudio(
        sourcePath: String,
        focus: FfiBeatFocus,
        peaksPerSecond: UInt = WAVEFORM_PEAKS_PER_SECOND,
    ): Result<FfiAudioAnalysis> {
        return runCatching {
            analyzeAudioFile(sourcePath, focus, peaksPerSecond)
        }.onFailure { err ->
            CutlineLogger.logFfiError("MediaImporter", "reanalyzeAudio", err)
        }
    }

    private data class ExtractedMetadata(
        val durationMs: ULong,
        val width: UInt?,
        val height: UInt?,
        val fps: Float?,
    )

    private fun extractMetadata(path: String, kind: FfiMediaKind): ExtractedMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(1L)
                ?.toULong() ?: 1000uL

            if (kind == FfiMediaKind.AUDIO) {
                return ExtractedMetadata(durationMs, null, null, null)
            }

            val rawW = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
            val rawH = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
            val rotation = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0

            val (w, h) = if (rawW != null && rawH != null && (rotation == 90 || rotation == 270)) {
                rawH.toUInt() to rawW.toUInt()
            } else {
                rawW?.toUInt() to rawH?.toUInt()
            }

            val captureFps = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()
                ?.takeIf { it.isFinite() && it > 0f }
            val frameCountFps = if (captureFps == null && durationMs > 0uL && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toFloatOrNull()
                    ?.let { frames -> frames / (durationMs.toFloat() / 1000f) }
                    ?.takeIf { it.isFinite() && it > 0f }
            } else {
                captureFps
            }

            ExtractedMetadata(
                durationMs = durationMs,
                width = w?.takeIf { it > 0u },
                height = h?.takeIf { it > 0u },
                fps = frameCountFps,
            )
        } catch (t: Throwable) {
            CutlineLogger.w("MediaImporter", "Metadata extraction failed for $path", t)
            ExtractedMetadata(1000uL, null, null, null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        appContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    return cursor.getString(index)
                }
            }
        }
        return uri.lastPathSegment
    }

    private fun resolveExtension(uri: Uri, displayName: String, kind: FfiMediaKind): String {
        val fromName = displayName.substringAfterLast('.', "").lowercase()
        if (fromName.isNotBlank() && fromName.length <= 5) {
            return fromName
        }
        val mime = appContext.contentResolver.getType(uri)
        val fromMime = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        if (!fromMime.isNullOrBlank()) {
            return fromMime
        }
        return if (kind == FfiMediaKind.VIDEO) "mp4" else "mp3"
    }

    private fun defaultName(kind: FfiMediaKind): String =
        if (kind == FfiMediaKind.VIDEO) "video_clip" else "audio_track"

    companion object {
        const val WAVEFORM_PEAKS_PER_SECOND: UInt = 25u
    }
}
