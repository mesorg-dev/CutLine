package com.cutline.app.data

import android.content.Context
import uniffi.cutline_ffi.FfiException
import uniffi.cutline_ffi.FfiProjectMeta
import uniffi.cutline_ffi.FfiProxyConfig
import uniffi.cutline_ffi.FfiVideoCodec
import uniffi.cutline_ffi.ResolutionPresetInfo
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

class ProjectRepository(context: Context) {

    private val projectsDir: File = File(context.filesDir, "projects").apply {
        if (!exists()) {
            mkdirs()
        }
    }

    fun getCoreVersion(): String = coreVersion()

    fun getResolutionPresets(): List<ResolutionPresetInfo> = listProjectPresets()

    fun loadProjects(): List<FfiProjectMeta> {
        val files = projectsDir.listFiles { file ->
            file.isFile && file.name.endsWith(PROJECT_FILE_SUFFIX)
        } ?: return emptyList()

        return files
            .mapNotNull { file ->
                runCatching {
                    val json = file.readText(Charsets.UTF_8)
                    parseProjectMeta(json)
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
            val targetFile = File(projectsDir, "${meta.id}$PROJECT_FILE_SUFFIX")
            targetFile.writeText(json, Charsets.UTF_8)
            Result.success(meta)
        } catch (e: FfiException) {
            val message = when (e) {
                is FfiException.Validation -> e.reason
                is FfiException.Serialization -> e.reason
            }
            Result.failure(IllegalArgumentException(message, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun deleteProject(projectId: String): Boolean {
        val targetFile = File(projectsDir, "$projectId$PROJECT_FILE_SUFFIX")
        return if (targetFile.exists()) targetFile.delete() else false
    }

    fun getRecommendedBitrates(meta: FfiProjectMeta): ProjectBitrateEstimate {
        return ProjectBitrateEstimate(
            h264Kbps = calcRecommendedBitrate(meta.width, meta.height, meta.fps, FfiVideoCodec.H264),
            h265Kbps = calcRecommendedBitrate(meta.width, meta.height, meta.fps, FfiVideoCodec.H265),
        )
    }

    private companion object {
        const val PROJECT_FILE_SUFFIX = ".cutline.json"
    }
}
