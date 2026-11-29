package com.cutline.app.effects

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.cutline_ffi.FfiCatalogEntry
import uniffi.cutline_ffi.FfiCatalogIndex
import uniffi.cutline_ffi.FfiEffectKind
import uniffi.cutline_ffi.FfiEffectManifest
import uniffi.cutline_ffi.FfiEffectParamSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EffectsRepositoryTest {

    private fun testCatalogParser(json: String): FfiCatalogIndex {
        val obj = JSONObject(json)
        val arr = obj.getJSONArray("packages")
        val entries = (0 until arr.length()).map { i ->
            val item = arr.getJSONObject(i)
            val filesArr = item.getJSONArray("files")
            val files = (0 until filesArr.length()).map { j -> filesArr.getString(j) }
            FfiCatalogEntry(
                id = item.getString("id"),
                name = item.getString("name"),
                kind = if (item.getString("kind") == "transition") FfiEffectKind.TRANSITION else FfiEffectKind.EFFECT,
                description = item.getString("description"),
                version = item.getString("version"),
                sizeBytes = item.getLong("size_bytes").toULong(),
                files = files,
                category = item.getString("category"),
            )
        }
        return FfiCatalogIndex(schemaVersion = obj.optInt("schema_version", 1).toUInt(), packages = entries)
    }

    private fun testManifestParser(toml: String): FfiEffectManifest {
        val lines = toml.lines().map { it.trim() }
        fun field(key: String): String = lines.firstOrNull { it.startsWith("$key =") }
            ?.substringAfter("=")?.trim()?.trim('"')
            ?: error("Missing manifest field $key")

        return FfiEffectManifest(
            id = field("id"),
            name = field("name"),
            kind = if (field("kind") == "transition") FfiEffectKind.TRANSITION else FfiEffectKind.EFFECT,
            version = field("version"),
            category = field("category"),
            description = field("description"),
            shaderGlsl = field("shader_glsl"),
            shaderWgsl = field("shader_wgsl"),
            params = listOf(
                FfiEffectParamSpec(
                    key = "intensity",
                    label = "Интенсивность",
                    defaultValue = 0.5f,
                    minValue = 0.0f,
                    maxValue = 1.0f,
                    step = 0.05f,
                ),
            ),
        )
    }

    @Test
    fun fetchCatalogCachesOfflineAndDownloadDeleteTracksDiskBytes() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var failNetwork = false
        val fakeFiles = mapOf(
            "https://example.test/catalog/index.json" to """
                {
                  "schema_version": 1,
                  "packages": [
                    {
                      "id": "vignette",
                      "name": "Виньетка",
                      "kind": "effect",
                      "description": "Test vignette",
                      "version": "1.0.0",
                      "size_bytes": 250,
                      "files": ["effects/vignette/manifest.toml", "effects/vignette/shader.glsl"],
                      "category": "Optics"
                    }
                  ]
                }
            """.trimIndent().toByteArray(),
            "https://example.test/catalog/effects/vignette/manifest.toml" to """
                id = "vignette"
                name = "Виньетка"
                kind = "effect"
                version = "1.0.0"
                category = "Optics"
                description = "Test vignette"
                shader_glsl = "shader.glsl"
                shader_wgsl = "shader.wgsl"
            """.trimIndent().toByteArray(),
            "https://example.test/catalog/effects/vignette/shader.glsl" to
                "#version 300 es\nvoid main() {}\n".toByteArray(),
        )

        val repo = EffectsRepository(
            context = app,
            httpGet = { url ->
                if (failNetwork) throw IllegalStateException("offline")
                fakeFiles[url] ?: error("404: $url")
            },
            catalogParser = ::testCatalogParser,
            manifestParser = ::testManifestParser,
        )
        repo.setCatalogBaseUrl("https://example.test/catalog/")

        val fetched = repo.fetchCatalog(forceRefresh = true).getOrThrow()
        assertFalse(fetched.fromCache)
        assertEquals(1, fetched.index.packages.size)

        // Offline fallback uses cached index.json
        failNetwork = true
        val offline = repo.fetchCatalog(forceRefresh = true).getOrThrow()
        assertTrue(offline.fromCache)
        assertEquals("vignette", offline.index.packages.first().id)

        // Download package -> installed & disk bytes > 0
        failNetwork = false
        val pkg = repo.downloadPackage(fetched.index.packages.first()).getOrThrow()
        assertEquals("vignette", pkg.manifest.id)
        assertTrue(repo.isInstalled("vignette"))
        assertTrue(repo.getTotalInstalledBytes() > 0L)
        assertNotNull(repo.getInstalledPackage("vignette"))

        // Delete package -> frees disk space
        assertTrue(repo.deletePackage("vignette"))
        assertFalse(repo.isInstalled("vignette"))
        assertEquals(0L, repo.getTotalInstalledBytes())
    }

    @Test
    fun downloadRejectsCorruptManifestWithoutPollutingInstalledDir() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = EffectsRepository(
            context = app,
            httpGet = { url ->
                when {
                    url.endsWith("manifest.toml") -> "broken = true".toByteArray()
                    else -> "#version 300 es\nvoid main() {}\n".toByteArray()
                }
            },
            catalogParser = ::testCatalogParser,
            manifestParser = ::testManifestParser,
        )
        repo.setCatalogBaseUrl("https://example.test/catalog/")

        val entry = FfiCatalogEntry(
            id = "broken-fx",
            name = "Broken",
            kind = FfiEffectKind.EFFECT,
            description = "bad",
            version = "1.0.0",
            sizeBytes = 10uL,
            files = listOf("effects/broken-fx/manifest.toml", "effects/broken-fx/shader.glsl"),
            category = "Test",
        )
        val res = repo.downloadPackage(entry)
        assertTrue(res.isFailure)
        assertFalse(repo.isInstalled("broken-fx"))
    }
}
