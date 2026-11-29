package com.cutline.app.effects

import android.content.Context
import com.cutline.app.logging.CutlineLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.cutline_ffi.FfiCatalogEntry
import uniffi.cutline_ffi.FfiCatalogIndex
import uniffi.cutline_ffi.FfiEffectManifest
import uniffi.cutline_ffi.parseCatalogIndexJson
import uniffi.cutline_ffi.parseEffectManifestToml
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class InstalledEffectPackage(
    val manifest: FfiEffectManifest,
    val directory: File,
    val glslSource: String,
    val sizeBytes: Long,
)

data class CatalogFetchResult(
    val index: FfiCatalogIndex,
    val fromCache: Boolean,
)

/**
 * Manages downloadable effects & transitions stored in `filesDir/effects/<id>/`,
 * caching `index.json` locally for offline use and validating every package via Rust UniFFI.
 */
class EffectsRepository(
    context: Context,
    private val httpGet: (String) -> ByteArray = ::defaultHttpGet,
    private val catalogParser: (String) -> FfiCatalogIndex = ::parseCatalogIndexJson,
    private val manifestParser: (String) -> FfiEffectManifest = ::parseEffectManifestToml,
) {
    private val appContext: Context = context.applicationContext
    private val effectsRoot: File = File(appContext.filesDir, "effects").apply {
        if (!exists()) mkdirs()
    }
    private val catalogCacheFile: File = File(effectsRoot, CATALOG_CACHE_FILE)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getCatalogBaseUrl(): String {
        val saved = prefs.getString(KEY_BASE_URL, null)?.trim()
        return if (saved.isNullOrBlank()) DEFAULT_CATALOG_BASE_URL else normalizeBaseUrl(saved)
    }

    fun setCatalogBaseUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) {
            prefs.edit().remove(KEY_BASE_URL).apply()
        } else {
            prefs.edit().putString(KEY_BASE_URL, normalizeBaseUrl(trimmed)).apply()
        }
    }

    fun resetCatalogBaseUrl() {
        prefs.edit().remove(KEY_BASE_URL).apply()
    }

    fun loadCachedCatalog(): FfiCatalogIndex? {
        if (!catalogCacheFile.exists()) return null
        return runCatching {
            val raw = catalogCacheFile.readText(Charsets.UTF_8)
            catalogParser(raw)
        }.onFailure { err ->
            CutlineLogger.w("EffectsRepo", "Failed to read cached catalog", err)
        }.getOrNull()
    }

    suspend fun fetchCatalog(forceRefresh: Boolean = true): Result<CatalogFetchResult> =
        withContext(Dispatchers.IO) {
            if (!forceRefresh) {
                loadCachedCatalog()?.let { cached ->
                    return@withContext Result.success(CatalogFetchResult(cached, fromCache = true))
                }
            }

            val url = getCatalogBaseUrl() + "index.json"
            val networkResult = runCatching {
                val bytes = httpGet(url)
                val jsonText = bytes.toString(Charsets.UTF_8)
                val parsed = catalogParser(jsonText)
                effectsRoot.mkdirs()
                catalogCacheFile.writeText(jsonText, Charsets.UTF_8)
                CutlineLogger.i(
                    "EffectsRepo",
                    "Fetched catalog (${parsed.packages.size} packages) from $url",
                )
                CatalogFetchResult(index = parsed, fromCache = false)
            }

            if (networkResult.isSuccess) {
                return@withContext networkResult
            }

            val error = networkResult.exceptionOrNull()
            CutlineLogger.w("EffectsRepo", "Network catalog fetch failed: ${error?.message}", error)
            val cached = loadCachedCatalog()
            if (cached != null) {
                return@withContext Result.success(CatalogFetchResult(index = cached, fromCache = true))
            }
            Result.failure(error ?: IllegalStateException("Не удалось загрузить каталог эффектов"))
        }

    suspend fun downloadPackage(entry: FfiCatalogEntry): Result<InstalledEffectPackage> =
        withContext(Dispatchers.IO) {
            val baseUrl = getCatalogBaseUrl()
            val safeId = sanitizeId(entry.id)
            if (safeId.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Некорректный ID пакета"))
            }

            val tempDir = File(effectsRoot, ".tmp_${safeId}_${System.currentTimeMillis()}")
            val targetDir = File(effectsRoot, safeId)

            runCatching {
                effectsRoot.mkdirs()
                if (tempDir.exists()) tempDir.deleteRecursively()
                tempDir.mkdirs()

                for (relPath in entry.files) {
                    val cleanRel = relPath.trimStart('/')
                    val fileName = File(cleanRel).name
                    if (fileName.isBlank()) error("Пустое имя файла в пакете ${entry.id}")
                    val fileUrl = baseUrl + cleanRel
                    val bytes = httpGet(fileUrl)
                    if (bytes.isEmpty()) error("Пустой файл $cleanRel")
                    File(tempDir, fileName).writeBytes(bytes)
                }

                val manifestFile = File(tempDir, "manifest.toml")
                if (!manifestFile.exists()) {
                    error("В пакете ${entry.id} отсутствует manifest.toml")
                }
                val manifest = manifestParser(manifestFile.readText(Charsets.UTF_8))

                val glslFile = File(tempDir, manifest.shaderGlsl)
                if (!glslFile.exists()) {
                    error("Отсутствует шейдер ${manifest.shaderGlsl}")
                }
                val glslSource = glslFile.readText(Charsets.UTF_8)
                if (glslSource.isBlank()) {
                    error("Файл шейдера пуст")
                }

                if (targetDir.exists()) {
                    targetDir.deleteRecursively()
                }
                if (!tempDir.renameTo(targetDir)) {
                    tempDir.copyRecursively(targetDir, overwrite = true)
                    tempDir.deleteRecursively()
                }

                val installedSize = directorySizeBytes(targetDir)
                CutlineLogger.i(
                    "EffectsRepo",
                    "Installed package ${manifest.id} v${manifest.version} ($installedSize bytes)",
                )
                InstalledEffectPackage(
                    manifest = manifest,
                    directory = targetDir,
                    glslSource = glslSource,
                    sizeBytes = installedSize,
                )
            }.onFailure { err ->
                runCatching { tempDir.deleteRecursively() }
                CutlineLogger.e("EffectsRepo", "Download failed for ${entry.id}", err)
            }
        }

    fun deletePackage(id: String): Boolean {
        val safeId = sanitizeId(id)
        if (safeId.isBlank()) return false
        val dir = File(effectsRoot, safeId)
        val deleted = if (dir.exists()) dir.deleteRecursively() else false
        if (deleted) {
            CutlineLogger.i("EffectsRepo", "Deleted effect package $safeId")
        }
        return deleted
    }

    fun listInstalledPackages(): List<InstalledEffectPackage> {
        val dirs = effectsRoot.listFiles { file ->
            file.isDirectory && !file.name.startsWith(".")
        } ?: return emptyList()

        return dirs.mapNotNull { dir -> loadPackageFromDir(dir) }
            .sortedBy { it.manifest.name }
    }

    fun getInstalledPackage(id: String): InstalledEffectPackage? {
        val safeId = sanitizeId(id)
        if (safeId.isBlank()) return null
        val dir = File(effectsRoot, safeId)
        if (!dir.isDirectory) return null
        return loadPackageFromDir(dir)
    }

    fun isInstalled(id: String): Boolean {
        val safeId = sanitizeId(id)
        if (safeId.isBlank()) return false
        val dir = File(effectsRoot, safeId)
        return dir.isDirectory && File(dir, "manifest.toml").exists()
    }

    fun getTotalInstalledBytes(): Long {
        val dirs = effectsRoot.listFiles { file ->
            file.isDirectory && !file.name.startsWith(".")
        } ?: return 0L
        return dirs.sumOf { directorySizeBytes(it) }
    }

    private fun loadPackageFromDir(dir: File): InstalledEffectPackage? {
        val manifestFile = File(dir, "manifest.toml")
        if (!manifestFile.exists()) return null
        return runCatching {
            val manifest = manifestParser(manifestFile.readText(Charsets.UTF_8))
            val glslFile = File(dir, manifest.shaderGlsl)
            if (!glslFile.exists()) return null
            val glslSource = glslFile.readText(Charsets.UTF_8)
            InstalledEffectPackage(
                manifest = manifest,
                directory = dir,
                glslSource = glslSource,
                sizeBytes = directorySizeBytes(dir),
            )
        }.onFailure { err ->
            CutlineLogger.w("EffectsRepo", "Corrupt local package in ${dir.name}", err)
        }.getOrNull()
    }

    private fun directorySizeBytes(dir: File): Long {
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun sanitizeId(id: String): String =
        id.trim().replace(Regex("[^a-zA-Z0-9_-]"), "")

    private fun normalizeBaseUrl(raw: String): String =
        if (raw.endsWith('/')) raw else "$raw/"

    companion object {
        const val DEFAULT_CATALOG_BASE_URL =
            "https://raw.githubusercontent.com/mesorg-dev/CutLine/main/effects-catalog/"
        private const val CATALOG_CACHE_FILE = "catalog_cache.json"
        private const val PREFS_NAME = "cutline_effects_prefs"
        private const val KEY_BASE_URL = "catalog_base_url"

        fun defaultHttpGet(urlString: String): ByteArray {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json, text/plain, */*")
            }
            return try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    error("HTTP $code при загрузке $urlString")
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }
    }
}
