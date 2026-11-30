package com.cutline.app.ui.timeline

import uniffi.cutline_ffi.FfiSpeedPoint
import uniffi.cutline_ffi.FfiSpeedPreset
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong

object TimeCurveMath {
    const val MIN_SPEED_RAMP = 0.15f
    const val MAX_SPEED_RAMP = 8.0f

    data class SpeedStep(
        val startSourceUs: Long,
        val speed: Float,
    )

    fun presetPoints(preset: FfiSpeedPreset): List<FfiSpeedPoint> = when (preset) {
        FfiSpeedPreset.NORMAL -> listOf(
            FfiSpeedPoint(0.0f, 1.0f),
            FfiSpeedPoint(1.0f, 1.0f),
        )
        FfiSpeedPreset.MONTAGE -> listOf(
            FfiSpeedPoint(0.0f, 3.5f),
            FfiSpeedPoint(0.32f, 3.0f),
            FfiSpeedPoint(0.45f, 0.45f),
            FfiSpeedPoint(0.62f, 0.45f),
            FfiSpeedPoint(0.78f, 2.8f),
            FfiSpeedPoint(1.0f, 2.8f),
        )
        FfiSpeedPreset.HERO -> listOf(
            FfiSpeedPoint(0.0f, 2.4f),
            FfiSpeedPoint(0.28f, 2.0f),
            FfiSpeedPoint(0.44f, 0.35f),
            FfiSpeedPoint(0.66f, 0.35f),
            FfiSpeedPoint(0.82f, 1.8f),
            FfiSpeedPoint(1.0f, 1.2f),
        )
        FfiSpeedPreset.BULLET -> listOf(
            FfiSpeedPoint(0.0f, 1.6f),
            FfiSpeedPoint(0.22f, 1.5f),
            FfiSpeedPoint(0.32f, 0.25f),
            FfiSpeedPoint(0.68f, 0.25f),
            FfiSpeedPoint(0.78f, 1.6f),
            FfiSpeedPoint(1.0f, 1.6f),
        )
        FfiSpeedPreset.FLASH_IN -> listOf(
            FfiSpeedPoint(0.0f, 5.0f),
            FfiSpeedPoint(0.16f, 3.2f),
            FfiSpeedPoint(0.34f, 1.0f),
            FfiSpeedPoint(1.0f, 1.0f),
        )
        FfiSpeedPreset.FLASH_OUT -> listOf(
            FfiSpeedPoint(0.0f, 1.0f),
            FfiSpeedPoint(0.66f, 1.0f),
            FfiSpeedPoint(0.84f, 3.2f),
            FfiSpeedPoint(1.0f, 5.0f),
        )
    }

    fun normalize(points: List<FfiSpeedPoint>): List<FfiSpeedPoint>? {
        val cleaned = points
            .filter { it.sourceProgress.isFinite() && it.speed.isFinite() }
            .map {
                FfiSpeedPoint(
                    sourceProgress = it.sourceProgress.coerceIn(0f, 1f),
                    speed = it.speed.coerceIn(MIN_SPEED_RAMP, MAX_SPEED_RAMP),
                )
            }
            .sortedBy { it.sourceProgress }
        if (cleaned.size < 2) return null

        val deduped = mutableListOf<FfiSpeedPoint>()
        for (pt in cleaned) {
            val last = deduped.lastOrNull()
            if (last != null && abs(last.sourceProgress - pt.sourceProgress) < 1e-4f) {
                deduped[deduped.lastIndex] = pt
            } else {
                deduped.add(pt)
            }
        }
        if (deduped.size < 2) return null
        deduped[0] = deduped[0].copy(sourceProgress = 0f)
        deduped[deduped.lastIndex] = deduped.last().copy(sourceProgress = 1f)
        return deduped
    }

    private fun effectivePoints(
        constantSpeed: Float,
        ramp: List<FfiSpeedPoint>?,
    ): List<FfiSpeedPoint> {
        ramp?.let(::normalize)?.let { return it }
        val safe = if (constantSpeed.isFinite()) {
            constantSpeed.coerceIn(MIN_SPEED_RAMP, MAX_SPEED_RAMP)
        } else {
            1f
        }
        return listOf(FfiSpeedPoint(0f, safe), FfiSpeedPoint(1f, safe))
    }

    private fun segmentTimelineDuration(sourceSegMs: Double, v0: Double, v1: Double): Double {
        if (sourceSegMs <= 0.0) return 0.0
        return if (abs(v1 - v0) < 1e-4) {
            sourceSegMs / v0
        } else {
            sourceSegMs * ln(v1 / v0) / (v1 - v0)
        }
    }

    fun evaluateSpeedAtProgress(
        constantSpeed: Float,
        ramp: List<FfiSpeedPoint>?,
        progress: Float,
    ): Float {
        val pts = effectivePoints(constantSpeed, ramp)
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            if (p <= b.sourceProgress) {
                val span = (b.sourceProgress - a.sourceProgress).coerceAtLeast(1e-6f)
                val frac = ((p - a.sourceProgress) / span).coerceIn(0f, 1f)
                return a.speed + (b.speed - a.speed) * frac
            }
        }
        return pts.last().speed
    }

    fun computeDurationMs(
        sourceSpanMs: Long,
        constantSpeed: Float,
        ramp: List<FfiSpeedPoint>?,
    ): Long {
        if (sourceSpanMs <= 0L) return 1L
        val pts = effectivePoints(constantSpeed, ramp)
        val span = sourceSpanMs.toDouble()
        var total = 0.0
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val dp = (b.sourceProgress - a.sourceProgress).coerceAtLeast(0f).toDouble()
            total += segmentTimelineDuration(dp * span, a.speed.toDouble(), b.speed.toDouble())
        }
        return total.roundToLong().coerceAtLeast(1L)
    }

    fun mapTimelineToSourceOffsetMs(
        localTimelineMs: Long,
        sourceSpanMs: Long,
        constantSpeed: Float,
        ramp: List<FfiSpeedPoint>?,
        reversed: Boolean,
    ): Long {
        if (sourceSpanMs <= 0L) return 0L
        val pts = effectivePoints(constantSpeed, ramp)
        val span = sourceSpanMs.toDouble()
        val segDurations = DoubleArray(pts.size - 1)
        var totalTl = 0.0
        for (i in 0 until pts.size - 1) {
            val dp = (pts[i + 1].sourceProgress - pts[i].sourceProgress).coerceAtLeast(0f).toDouble()
            val d = segmentTimelineDuration(dp * span, pts[i].speed.toDouble(), pts[i + 1].speed.toDouble())
            segDurations[i] = d
            totalTl += d
        }
        if (totalTl <= 0.0 || localTimelineMs <= 0L) {
            return if (reversed) sourceSpanMs else 0L
        }
        val roundedDur = totalTl.roundToLong().coerceAtLeast(1L)
        if (localTimelineMs >= roundedDur) {
            return if (reversed) 0L else sourceSpanMs
        }

        val clampedTl = localTimelineMs.toDouble().coerceIn(0.0, totalTl)
        var elapsed = 0.0
        var forwardP = 1.0
        for (i in 0 until pts.size - 1) {
            val segTl = segDurations[i]
            val p0 = pts[i].sourceProgress.toDouble()
            val p1 = pts[i + 1].sourceProgress.toDouble()
            val v0 = pts[i].speed.toDouble()
            val v1 = pts[i + 1].speed.toDouble()
            if (clampedTl <= elapsed + segTl || i + 1 == pts.size - 1) {
                val r = if (segTl > 1e-9) ((clampedTl - elapsed) / segTl).coerceIn(0.0, 1.0) else 0.0
                val u = if (abs(v1 - v0) < 1e-4) {
                    r
                } else {
                    val vAt = v0 * (v1 / v0).pow(r)
                    ((vAt - v0) / (v1 - v0)).coerceIn(0.0, 1.0)
                }
                forwardP = p0 + (p1 - p0) * u
                break
            }
            elapsed += segTl
        }

        val forwardOffset = (forwardP.coerceIn(0.0, 1.0) * span).roundToLong()
        return if (reversed) {
            (sourceSpanMs - forwardOffset).coerceIn(0L, sourceSpanMs)
        } else {
            forwardOffset.coerceIn(0L, sourceSpanMs)
        }
    }

    /**
     * Quantizes a piecewise speed ramp into discrete micro-intervals (`>= 20ms` input source steps)
     * suitable for Media3's `SpeedProvider`.
     */
    fun buildQuantizedSteps(
        sourceSpanMs: Long,
        constantSpeed: Float,
        ramp: List<FfiSpeedPoint>?,
        stepMs: Long = 25L,
    ): List<SpeedStep> {
        val safeSpanUs = sourceSpanMs.coerceAtLeast(1L) * 1000L
        val normalized = ramp?.let(::normalize)
        if (normalized == null) {
            val safe = if (constantSpeed.isFinite()) {
                constantSpeed.coerceIn(MIN_SPEED_RAMP, MAX_SPEED_RAMP)
            } else {
                1f
            }
            return listOf(SpeedStep(0L, safe))
        }
        val stepCount = ((sourceSpanMs / stepMs.coerceAtLeast(15L)).toInt()).coerceIn(8, 200)
        val steps = ArrayList<SpeedStep>(stepCount)
        for (i in 0 until stepCount) {
            val midProgress = (i + 0.5f) / stepCount.toFloat()
            val speed = evaluateSpeedAtProgress(constantSpeed, normalized, midProgress)
                .coerceIn(MIN_SPEED_RAMP, MAX_SPEED_RAMP)
            val startUs = (safeSpanUs * i) / stepCount
            val last = steps.lastOrNull()
            if (last == null || abs(last.speed - speed) > 0.01f) {
                steps.add(SpeedStep(startUs, speed))
            }
        }
        return steps.ifEmpty { listOf(SpeedStep(0L, 1f)) }
    }
}
