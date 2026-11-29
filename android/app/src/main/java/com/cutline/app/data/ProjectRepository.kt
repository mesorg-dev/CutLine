package com.cutline.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.cutline.app.logging.CutlineLogger
import uniffi.cutline_ffi.EditorSession
import uniffi.cutline_ffi.FfiAudioAnalysis
import uniffi.cutline_ffi.FfiBeatFocus
import uniffi.cutline_ffi.FfiException
import uniffi.cutline_ffi.FfiProjectMeta
import uniffi.cutline_ffi.FfiProxyConfig
import uniffi.cutline_ffi.FfiVideoCodec
import uniffi.cutline_ffi.ResolutionPresetInfo
import uniffi.cutline_ffi.analyzeAudioFile
import uniffi.cutline_ffi.calcRecommendedBitrate
import uniffi.cutline_ffi.coreVersion
import uniffi.cutline_ffi.createProjectJson
import uniffi.cutline_ffi.listProjectPresets
import uniffi.cutline_ffi.parseProjectMeta
import java.io.File

data class ProjectBitrateEstimate(
    val h264Kbps: UInt,
    val h265Kbps: UInt,
)

data class CachedAudioProbe(
    val file: File,
    val displayName: String,
)

class ProjectRepository(context: Context) {

    private val appContext: Context = context.applicationContext

    private val projectsDir: File = File(appContext.filesDir, "projects").apply {
        if (!exists()) {
            mkdirs()
        }
    }

    fun getCoreVersion(): String = runCatching { coreVersion() }
        .onFailure { CutlineLogger.e("ProjectRepo", "coreVersion() failed", it) }
        .getOrDefault("0.1.0")

    fun getResolutionPresets(): List<ResolutionPresetInfo> = runCatching { listProjectPresets() }
        .onFailure { CutlineLogger.e("ProjectRepo", "listProjectPresets() failed", it) }
        .getOrDefault(emptyList())

    fun loadProjects(): List<FfiProjectMeta> {
        val files = projectsDir.listFiles { file ->
            file.isFile && file.name.endsWith(PROJECT_FILE_SUFFIX)
        } ?: return emptyList()

        return files
            .mapNotNull { file ->
                runCatching {
                    val json = file.readText(Charsets.UTF_8)
                    parseProjectMeta(json)
                }.onFailure { err ->
                    CutlineLogger.w("ProjectRepo", "Failed to parse project file ${file.name}", err)
                }.getOrNull()
            }
            .sortedByDescending { it.updatedAtMs }
    }

    fun createAndSaveProject(
        name: String,
        width: UInt,
        height: UInt,
        fps: UInt,
        proxy: FfiProxyConfig,
    ): Result<FfiProjectMeta> {
        return try {
            val json = createProjectJson(
                name = name,
                width = width,
                height = height,
                fps = fps,
                proxy = proxy,
            )
            val meta = parseProjectMeta(json)
            projectFile(meta.id).writeText(json, Charsets.UTF_8)
            CutlineLogger.i("ProjectRepo", "Created project id=${meta.id} (${width}x$height @ $fps)")
            Result.success(meta)
        } catch (e: FfiException) {
            CutlineLogger.logFfiError("ProjectRepo", "createProjectJson", e)
            Result.failure(IllegalArgumentException(ffiMessage(e), e))
        } catch (e: Throwable) {
            CutlineLogger.e("ProjectRepo", "createAndSaveProject failed", e)
            Result.failure(e)
        }
    }

    fun openSession(projectId: String): Result<EditorSession> {
        return try {
            val json = projectFile(projectId).readText(Charsets.UTF_8)
            val session = EditorSession.fromJson(json)
            CutlineLogger.i("ProjectRepo", "Opened EditorSession for project=$projectId")
            Result.success(session)
        } catch (e: FfiException) {
            CutlineLogger.logFfiError("ProjectRepo", "openSession($projectId)", e)
            Result.failure(IllegalStateException(ffiMessage(e), e))
        } catch (e: Throwable) {
            CutlineLogger.e("ProjectRepo", "openSession($projectId) failed", e)
            Result.failure(e)
        }
    }

    fun saveProjectJson(projectId: String, json: String): Result<Unit> {
        return runCatching {
            projectFile(projectId).writeText(json, Charsets.UTF_8)
        }.onFailure { err ->
            CutlineLogger.e("ProjectRepo", "Failed to save project $projectId", err)
        }
    }

    fun deleteProject(projectId: String): Boolean {
        val targetFile = projectFile(projectId)
        val deleted = runCatching {
            if (targetFile.exists()) targetFile.delete() else false
        }.onFailure { err ->
            CutlineLogger.e("ProjectRepo", "Failed to delete project $projectId", err)
        }.getOrDefault(false)
        return deleted
    }

    fun getRecommendedBitrates(meta: FfiProjectMeta): ProjectBitrateEstimate {
        return ProjectBitrateEstimate(
            h264Kbps = calcRecommendedBitrate(meta.width, meta.height, meta.fps, FfiVideoCodec.H264),
            h265Kbps = calcRecommendedBitrate(meta.width, meta.height, meta.fps, FfiVideoCodec.H265),
        )
    }

    fun copyAudioUriToCache(uri: Uri): Result<CachedAudioProbe> {
        return runCatching {
            val displayName = resolveDisplayName(uri) ?: "audio_track"
            val ext = resolveExtension(uri, displayName)
            val outFile = File(
                appContext.cacheDir,
                "beat_probe_${System.currentTimeMillis()}.$ext",
            )
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: error("Не удалось открыть выбранный аудиофайл")

            CachedAudioProbe(file = outFile, displayName = displayName)
        }
    }

    fun analyzeCachedAudio(
        file: File,
        focus: FfiBeatFocus,
        peaksPerSecond: UInt = 40u,
    ): Result<FfiAudioAnalysis> {
        return try {
            Result.success(analyzeAudioFile(file.absolutePath, focus, peaksPerSecond))
        } catch (e: FfiException) {
            Result.failure(IllegalStateException(ffiMessage(e), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun projectFile(projectId: String): File =
        File(projectsDir, "$projectId$PROJECT_FILE_SUFFIX")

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

    private fun resolveExtension(uri: Uri, displayName: String): String {
        val fromName = displayName.substringAfterLast('.', "").lowercase()
        if (fromName.isNotBlank() && fromName.length <= 5) {
            return fromName
        }
        val mime = appContext.contentResolver.getType(uri)
        val fromMime = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return fromMime ?: "audio"
    }

    private fun ffiMessage(e: FfiException): String = when (e) {
        is FfiException.Validation -> e.reason
        is FfiException.Serialization -> e.reason
        is FfiException.Audio -> e.reason
    }

    private companion object {
        const val PROJECT_FILE_SUFFIX = ".cutline.json"
    }
}
