package com.cutline.app.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import com.cutline.app.logging.CutlineLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

class ThumbnailCache {

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val decodeSemaphore = Semaphore(2)

    fun getCachedThumbnails(
        assetId: String,
        sourceInMs: ULong,
        sourceOutMs: ULong,
        count: Int = DEFAULT_THUMB_COUNT,
    ): List<Bitmap?> {
        val timestamps = sampleTimestamps(sourceInMs, sourceOutMs, count)
        return timestamps.map { ts -> cache.get(cacheKey(assetId, ts)) }
    }

    suspend fun loadClipThumbnails(
        assetId: String,
        sourcePath: String,
        sourceInMs: ULong,
        sourceOutMs: ULong,
        count: Int = DEFAULT_THUMB_COUNT,
    ): List<Bitmap?> {
        val timestamps = sampleTimestamps(sourceInMs, sourceOutMs, count)
        val missing = timestamps.filter { ts -> cache.get(cacheKey(assetId, ts)) == null }
        if (missing.isEmpty()) {
            return timestamps.map { ts -> cache.get(cacheKey(assetId, ts)) }
        }

        withContext(Dispatchers.IO) {
            decodeSemaphore.withPermit {
                if (!File(sourcePath).exists()) return@withPermit
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(sourcePath)
                    for (ts in missing) {
                        val key = cacheKey(assetId, ts)
                        if (cache.get(key) != null) continue
                        val timeUs = ts.coerceAtLeast(0L) * 1000L
                        val rawBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(
                                timeUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                THUMB_MAX_DIM,
                                THUMB_MAX_DIM,
                            )
                        } else {
                            retriever.getFrameAtTime(
                                timeUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            )?.let { scaleDown(it, THUMB_MAX_DIM) }
                        }
                        if (rawBitmap != null && rawBitmap.width > 0 && rawBitmap.height > 0) {
                            cache.put(key, rawBitmap)
                        }
                    }
                } catch (t: Throwable) {
                    CutlineLogger.w("ThumbnailCache", "Thumbnail decode failed for $sourcePath", t)
                } finally {
                    runCatching { retriever.release() }
                }
            }
        }

        return timestamps.map { ts -> cache.get(cacheKey(assetId, ts)) }
    }

    fun clear() {
        cache.evictAll()
    }

    private fun sampleTimestamps(sourceInMs: ULong, sourceOutMs: ULong, count: Int): List<Long> {
        val safeCount = count.coerceIn(3, 6)
        val start = sourceInMs.toLong()
        val end = sourceOutMs.toLong().coerceAtLeast(start + 1L)
        val span = end - start
        return List(safeCount) { idx ->
            val raw = start + ((span * (idx * 2L + 1L)) / (safeCount * 2L))
            (raw / QUANTIZE_BUCKET_MS) * QUANTIZE_BUCKET_MS
        }
    }

    private fun cacheKey(assetId: String, quantizedMs: Long): String = "$assetId:$quantizedMs"

    private fun scaleDown(bitmap: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }

    private companion object {
        const val MAX_CACHE_KB = 20 * 1024
        const val DEFAULT_THUMB_COUNT = 5
        const val THUMB_MAX_DIM = 144
        const val QUANTIZE_BUCKET_MS = 200L
    }
}
