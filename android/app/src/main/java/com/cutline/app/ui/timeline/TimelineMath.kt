package com.cutline.app.ui.timeline

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

data class VisibleClipBounds(
    val visLeftPx: Float,
    val visRightPx: Float,
    val visWidthPx: Float,
    val isVisible: Boolean,
)

data class VisibleTileRange(
    val totalTiles: Int,
    val startTile: Int,
    val endTile: Int,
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

    /**
     * Computes safe visible filmstrip tile indices `[startTile..endTile]` bounded inside `[0..totalTiles-1]`.
     * Prevents `coerceIn` empty-range crashes when scrolling near the trailing edge of a clip.
     */
    fun computeVisibleTileRange(
        rawLeftPx: Float,
        rawWidthPx: Float,
        visLeftPx: Float,
        visWidthPx: Float,
        tileWidthPx: Float,
    ): VisibleTileRange {
        val safeTileW = if (tileWidthPx.isFinite() && tileWidthPx > 1f) tileWidthPx else 36f
        val safeRawW = if (rawWidthPx.isFinite() && rawWidthPx > 0f) rawWidthPx else safeTileW
        val safeVisW = if (visWidthPx.isFinite() && visWidthPx > 0f) visWidthPx else 0f
        val safeRawL = if (rawLeftPx.isFinite()) rawLeftPx else 0f
        val safeVisL = if (visLeftPx.isFinite()) visLeftPx else 0f

        val totalTiles = ceil((safeRawW / safeTileW).toDouble()).toInt().coerceAtLeast(1)
        val maxIdx = totalTiles - 1
        val startTile = floor(((safeVisL - safeRawL) / safeTileW).coerceAtLeast(0f))
            .toInt()
            .coerceIn(0, maxIdx)
        val endTile = floor(((safeVisL + safeVisW - safeRawL) / safeTileW).coerceAtLeast(0f))
            .toInt()
            .coerceIn(startTile, maxIdx)

        return VisibleTileRange(
            totalTiles = totalTiles,
            startTile = startTile,
            endTile = endTile,
        )
    }

    /**
     * Produces a compact Pro Editor clip label (max ~15 chars).
     * Strips directory paths and common media extensions, and abbreviates long hex/UUID hashes
     * such as `9851255cf541a10fd05ccbb634.mp4` into `9851…634`.
     */
    fun formatClipDisplayName(
        rawName: String?,
        fallback: String = "Клип",
        maxLength: Int = 15,
    ): String {
        val safeMax = maxLength.coerceAtLeast(6)
        val fileName = rawName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        if (fileName.isEmpty()) return fallback

        val dotIdx = fileName.lastIndexOf('.')
        val stem = if (dotIdx > 0 && fileName.length - dotIdx - 1 in 2..5) {
            fileName.substring(0, dotIdx).trim()
        } else {
            fileName
        }
        if (stem.isEmpty()) return fallback

        val compactHex = stem.filterNot { it == '-' || it == '_' }
        val isHexHash = compactHex.length >= 12 && compactHex.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
        }
        if (isHexHash) {
            return "${compactHex.take(4)}…${compactHex.takeLast(3)}"
        }

        return if (stem.length <= safeMax) {
            stem
        } else {
            "${stem.take(safeMax - 1).trimEnd()}…"
        }
    }

    data class TransitionSeamInput(
        val id: String,
        val timelineStartMs: Long,
        val timelineDurationMs: Long,
        val hasTransitionIn: Boolean,
    )

    data class TransitionSeam(
        val leftClipId: String,
        val rightClipId: String,
        val seamTimeMs: Long,
        val hasTransition: Boolean,
    )

    /**
     * Finds consecutive adjacent clip pairs `(clipA, clipB)` on a video track
     * whose gap lies within `[0 .. toleranceMs]` (60 ms default ~1-2 frame rounding allowance).
     */
    fun findTransitionSeams(
        clips: List<TransitionSeamInput>,
        toleranceMs: Long = 60L,
    ): List<TransitionSeam> {
        if (clips.size < 2) return emptyList()
        val safeTolerance = toleranceMs.coerceAtLeast(0L)
        val sorted = clips.sortedBy { it.timelineStartMs }
        val seams = mutableListOf<TransitionSeam>()
        for (idx in 0 until sorted.lastIndex) {
            val clipA = sorted[idx]
            val clipB = sorted[idx + 1]
            val clipAEnd = clipA.timelineStartMs + clipA.timelineDurationMs.coerceAtLeast(0L)
            val gap = clipB.timelineStartMs - clipAEnd
            if (gap in 0L..safeTolerance) {
                seams.add(
                    TransitionSeam(
                        leftClipId = clipA.id,
                        rightClipId = clipB.id,
                        seamTimeMs = clipB.timelineStartMs,
                        hasTransition = clipB.hasTransitionIn,
                    ),
                )
            }
        }
        return seams
    }

    /**
     * Determines whether a transition seam button should be shown without conflicting
     * with narrow clips or trim handles on a selected/dragged clip.
     */
    fun shouldShowTransitionSeamButton(
        leftWidthPx: Float,
        rightWidthPx: Float,
        leftClipId: String,
        rightClipId: String,
        selectedClipId: String?,
        draggingClipId: String?,
        minClipWidthPx: Float,
    ): Boolean {
        if (!leftWidthPx.isFinite() || !rightWidthPx.isFinite() || !minClipWidthPx.isFinite()) {
            return false
        }
        if (leftWidthPx < minClipWidthPx || rightWidthPx < minClipWidthPx) return false
        if (selectedClipId == leftClipId || selectedClipId == rightClipId) return false
        if (draggingClipId == leftClipId || draggingClipId == rightClipId) return false
        return true
    }

    /**
     * Clamps a transform payload into the exact editor limits enforced by `cutline-core`.
     */
    fun clampTransformValues(
        offsetX: Float,
        offsetY: Float,
        scale: Float,
        rotationDeg: Float,
        opacity: Float,
    ): FloatArray {
        val ox = if (offsetX.isFinite()) offsetX.coerceIn(-2.0f, 2.0f) else 0f
        val oy = if (offsetY.isFinite()) offsetY.coerceIn(-2.0f, 2.0f) else 0f
        val sc = if (scale.isFinite()) scale.coerceIn(0.1f, 5.0f) else 1.0f
        val rot = if (rotationDeg.isFinite()) rotationDeg.coerceIn(-360.0f, 360.0f) else 0f
        val op = if (opacity.isFinite()) opacity.coerceIn(0.0f, 1.0f) else 1.0f
        return floatArrayOf(ox, oy, sc, rot, op)
    }
}
