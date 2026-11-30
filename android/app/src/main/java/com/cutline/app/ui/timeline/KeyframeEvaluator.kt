package com.cutline.app.ui.timeline

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Pure JVM Bezier curve solver and keyframe timeline evaluator mirroring `cutline-core::keyframes`.
 */
object KeyframeEvaluator {

    const val MERGE_TOLERANCE_MS: Long = 20L

    const val PROP_OFFSET_X: String = "transform.offset_x"
    const val PROP_OFFSET_Y: String = "transform.offset_y"
    const val PROP_SCALE: String = "transform.scale"
    const val PROP_ROTATION: String = "transform.rotation"
    const val PROP_OPACITY: String = "transform.opacity"

    fun effectParamKey(instanceId: String, paramKey: String): String =
        "effect:$instanceId:$paramKey"

    sealed interface Curve {
        data object Linear : Curve
        data object EaseIn : Curve
        data object EaseOut : Curve
        data object EaseInOut : Curve
        data object EaseOutExpo : Curve
        data object EaseInExpo : Curve
        data object Overshoot : Curve
        data class CubicBezier(
            val x1: Float,
            val y1: Float,
            val x2: Float,
            val y2: Float,
        ) : Curve
    }

    data class Point(
        val timeMs: Long,
        val value: Float,
        val curve: Curve = Curve.Linear,
    )

    fun solveCubicBezier(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        x: Float,
    ): Float {
        if (!x.isFinite() || x <= 0f) return 0f
        if (x >= 1f) return 1f

        val cx1 = x1.coerceIn(0f, 1f).toDouble()
        val cx2 = x2.coerceIn(0f, 1f).toDouble()
        val cy1 = y1.coerceIn(-2f, 3f).toDouble()
        val cy2 = y2.coerceIn(-2f, 3f).toDouble()
        val targetX = x.toDouble()

        val cx = 3.0 * cx1
        val bx = 3.0 * (cx2 - cx1) - cx
        val ax = 1.0 - cx - bx

        val cy = 3.0 * cy1
        val by = 3.0 * (cy2 - cy1) - cy
        val ay = 1.0 - cy - by

        fun sampleX(t: Double): Double = ((ax * t + bx) * t + cx) * t
        fun sampleY(t: Double): Double = ((ay * t + by) * t + cy) * t
        fun sampleDx(t: Double): Double = (3.0 * ax * t + 2.0 * bx) * t + cx

        var t = targetX
        for (i in 0 until 8) {
            val err = sampleX(t) - targetX
            if (abs(err) < 1e-7) return sampleY(t).toFloat()
            val dx = sampleDx(t)
            if (abs(dx) < 1e-6) break
            t = (t - err / dx).coerceIn(0.0, 1.0)
        }

        var lo = 0.0
        var hi = 1.0
        t = targetX
        for (i in 0 until 24) {
            val sx = sampleX(t)
            if (abs(sx - targetX) < 1e-7) break
            if (targetX > sx) {
                lo = t
            } else {
                hi = t
            }
            t = 0.5 * (lo + hi)
        }
        return sampleY(t).toFloat()
    }

    fun evaluateCurve(curve: Curve, t: Float): Float {
        if (!t.isFinite() || t <= 0f) return 0f
        if (t >= 1f) return 1f
        return when (curve) {
            Curve.Linear -> t
            Curve.EaseIn -> solveCubicBezier(0.42f, 0f, 1f, 1f, t)
            Curve.EaseOut -> solveCubicBezier(0f, 0f, 0.58f, 1f, t)
            Curve.EaseInOut -> solveCubicBezier(0.42f, 0f, 0.58f, 1f, t)
            Curve.EaseOutExpo -> 1f - 2.0.pow(-10.0 * t).toFloat()
            Curve.EaseInExpo -> 2.0.pow(10.0 * t - 10.0).toFloat()
            Curve.Overshoot -> solveCubicBezier(0.34f, 1.56f, 0.64f, 1f, t)
            is Curve.CubicBezier -> solveCubicBezier(curve.x1, curve.y1, curve.x2, curve.y2, t)
        }
    }

    fun evaluateTrack(
        points: List<Point>,
        localMs: Long,
        fallback: Float,
    ): Float {
        if (points.isEmpty()) return fallback
        if (points.size == 1) return points[0].value
        if (localMs <= points.first().timeMs) return points.first().value
        if (localMs >= points.last().timeMs) return points.last().value

        for (i in 0 until points.lastIndex) {
            val k0 = points[i]
            val k1 = points[i + 1]
            if (localMs in k0.timeMs..k1.timeMs) {
                val span = (k1.timeMs - k0.timeMs).coerceAtLeast(0L)
                if (span == 0L) return k1.value
                val rawT = ((localMs - k0.timeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                val eased = evaluateCurve(k0.curve, rawT)
                return k0.value + (k1.value - k0.value) * eased
            }
        }
        return points.last().value
    }

    fun computeLocalTimelineMs(
        presentationTimeUs: Long,
        segmentSourceOffsetMs: Long,
        speed: Float,
        maxClipDurationMs: Long,
    ): Long {
        val safeMax = maxClipDurationMs.coerceAtLeast(1L)
        val totalSrcMs = segmentSourceOffsetMs.coerceAtLeast(0L).toDouble() +
            (presentationTimeUs.coerceAtLeast(0L).toDouble() / 1000.0)
        val safeSpeed = if (speed.isFinite()) speed.coerceIn(0.1f, 8.0f).toDouble() else 1.0
        return (totalSrcMs / safeSpeed).roundToLong().coerceIn(0L, safeMax)
    }

    fun findNearestPointIndex(points: List<Point>, localMs: Long): Int? {
        var bestIdx: Int? = null
        var bestDist = Long.MAX_VALUE
        points.forEachIndexed { idx, pt ->
            val d = abs(pt.timeMs - localMs)
            if (d <= MERGE_TOLERANCE_MS && d < bestDist) {
                bestDist = d
                bestIdx = idx
            }
        }
        return bestIdx
    }

    fun findSegmentStartIndex(points: List<Point>, localMs: Long): Int? {
        if (points.size < 2) return null
        val nearIdx = findNearestPointIndex(points, localMs)
        if (nearIdx != null && nearIdx < points.lastIndex) {
            return nearIdx
        }
        // Also allow editing the enclosing segment curve if playhead sits strictly inside [k_i .. k_{i+1}]
        for (i in 0 until points.lastIndex) {
            if (localMs >= points[i].timeMs && localMs < points[i + 1].timeMs) {
                return i
            }
        }
        return null
    }

    fun findPrevNextTimes(allTimesMs: Collection<Long>, localMs: Long): Pair<Long?, Long?> {
        if (allTimesMs.isEmpty()) return null to null
        val sorted = allTimesMs.distinct().sorted()
        val prev = sorted.lastOrNull { it < localMs - MERGE_TOLERANCE_MS }
        val next = sorted.firstOrNull { it > localMs + MERGE_TOLERANCE_MS }
        return prev to next
    }
}
