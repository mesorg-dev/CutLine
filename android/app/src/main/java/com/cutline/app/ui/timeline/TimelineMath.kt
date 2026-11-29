package com.cutline.app.ui.timeline

import kotlin.math.roundToLong

data class VisibleClipBounds(
    val visLeftPx: Float,
    val visRightPx: Float,
    val visWidthPx: Float,
    val isVisible: Boolean,
)

/**
 * Pure, NaN/Infinity-safe math helpers for timeline coordinate mapping,
 * long-clip viewport clamping, and drift-free frame stepping.
 */
object TimelineMath {

    fun timeToX(
        timeMs: Long,
        playheadMs: Long,
        pxPerMs: Float,
        centerX: Float,
    ): Float {
        if (!pxPerMs.isFinite() || pxPerMs <= 0f || !centerX.isFinite()) {
            return if (centerX.isFinite()) centerX else 0f
        }
        val deltaMs = (timeMs - playheadMs).toDouble()
        val raw = centerX.toDouble() + deltaMs * pxPerMs.toDouble()
        return if (raw.isFinite()) raw.toFloat() else centerX
    }

    fun xToTimeMs(
        xPx: Float,
        playheadMs: Long,
        pxPerMs: Float,
        centerX: Float,
        minMs: Long = 0L,
        maxMs: Long = Long.MAX_VALUE,
    ): Long {
        val safeMin = minMs.coerceAtLeast(0L)
        val safeMax = maxMs.coerceAtLeast(safeMin)
        if (!xPx.isFinite() || !pxPerMs.isFinite() || pxPerMs <= 0f || !centerX.isFinite()) {
            return playheadMs.coerceIn(safeMin, safeMax)
        }
        val deltaMs = ((xPx.toDouble() - centerX.toDouble()) / pxPerMs.toDouble()).roundToLong()
        val raw = playheadMs + deltaMs
        return raw.coerceIn(safeMin, safeMax)
    }

    /**
     * Clamps a clip's raw pixel span `[rawLeftPx..rawRightPx]` to the visible viewport `[0f..viewportWidthPx]`
     * so clips much wider than the screen never allocate oversized Compose layouts or negative widths.
     */
    fun clampVisibleClipBounds(
        rawLeftPx: Float,
        rawRightPx: Float,
        viewportWidthPx: Float,
        hitSlopPx: Float = 0f,
    ): VisibleClipBounds {
        val safeViewport = if (viewportWidthPx.isFinite()) viewportWidthPx.coerceAtLeast(0f) else 0f
        val safeSlop = if (hitSlopPx.isFinite()) hitSlopPx.coerceAtLeast(0f) else 0f
        if (safeViewport <= 0f || !rawLeftPx.isFinite() || !rawRightPx.isFinite()) {
            return VisibleClipBounds(0f, 0f, 0f, isVisible = false)
        }
        val orderedLeft = minOf(rawLeftPx, rawRightPx)
        val orderedRight = maxOf(rawLeftPx, rawRightPx)
        if (orderedRight < -safeSlop || orderedLeft > safeViewport + safeSlop) {
            return VisibleClipBounds(0f, 0f, 0f, isVisible = false)
        }
        val visLeft = orderedLeft.coerceIn(0f, safeViewport)
        val visRight = orderedRight.coerceIn(visLeft, safeViewport)
        val visWidth = (visRight - visLeft).coerceAtLeast(0f)
        return VisibleClipBounds(
            visLeftPx = visLeft,
            visRightPx = visRight,
            visWidthPx = visWidth,
            isVisible = visWidth > 0f || (orderedRight >= -safeSlop && orderedLeft <= safeViewport + safeSlop),
        )
    }

    /**
     * Steps by [deltaFrames] on an integer frame grid for [fps] without cumulative rounding drift.
     */
    fun stepFrameTimeMs(
        currentMs: Long,
        deltaFrames: Int,
        fps: Double,
        maxDurationMs: Long,
    ): Long {
        val safeMax = maxDurationMs.coerceAtLeast(0L)
        val safeCurrent = currentMs.coerceIn(0L, safeMax)
        val safeFps = if (fps.isFinite() && fps >= 1.0) fps else 30.0
        val currentFrame = (safeCurrent.toDouble() * safeFps / 1000.0).roundToLong()
        val maxFrame = (safeMax.toDouble() * safeFps / 1000.0).roundToLong()
        val targetFrame = (currentFrame + deltaFrames.toLong()).coerceIn(0L, maxFrame)
        return (targetFrame.toDouble() * 1000.0 / safeFps).roundToLong().coerceIn(0L, safeMax)
    }
}
