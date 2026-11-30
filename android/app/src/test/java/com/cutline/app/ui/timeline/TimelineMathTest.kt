package com.cutline.app.ui.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

class TimelineMathTest {

    @Test
    fun timeToXMapsPlayheadToCenterAndHandlesNonFiniteInputs() {
        val center = 500f
        val pxPerMs = 0.1f

        assertEquals(500f, TimelineMath.timeToX(1000L, 1000L, pxPerMs, center), 0.001f)
        assertEquals(700f, TimelineMath.timeToX(3000L, 1000L, pxPerMs, center), 0.001f)
        assertEquals(300f, TimelineMath.timeToX(0L, 2000L, pxPerMs, center), 0.001f)

        // Division by zero / NaN guards
        assertEquals(center, TimelineMath.timeToX(5000L, 1000L, 0f, center), 0.001f)
        assertEquals(center, TimelineMath.timeToX(5000L, 1000L, Float.NaN, center), 0.001f)
        assertEquals(0f, TimelineMath.timeToX(5000L, 1000L, 0.1f, Float.POSITIVE_INFINITY), 0.001f)
    }

    @Test
    fun clampVisibleClipBoundsClampsLongClipWiderThanViewport() {
        val viewportWidth = 1080f

        // Long clip spanning from -3500px to +4800px (much wider than screen)
        val clamped = TimelineMath.clampVisibleClipBounds(
            rawLeftPx = -3500f,
            rawRightPx = 4800f,
            viewportWidthPx = viewportWidth,
        )
        assertTrue(clamped.isVisible)
        assertEquals(0f, clamped.visLeftPx, 0.001f)
        assertEquals(1080f, clamped.visRightPx, 0.001f)
        assertEquals(1080f, clamped.visWidthPx, 0.001f)

        // Clip completely offscreen to the left
        val offLeft = TimelineMath.clampVisibleClipBounds(
            rawLeftPx = -900f,
            rawRightPx = -100f,
            viewportWidthPx = viewportWidth,
            hitSlopPx = 28f,
        )
        assertFalse(offLeft.isVisible)
        assertEquals(0f, offLeft.visWidthPx, 0.001f)

        // Negative viewport / NaN clip coordinates produce zero width without crashing
        val invalid = TimelineMath.clampVisibleClipBounds(
            rawLeftPx = Float.NaN,
            rawRightPx = 500f,
            viewportWidthPx = -100f,
        )
        assertFalse(invalid.isVisible)
        assertEquals(0f, invalid.visWidthPx, 0.001f)
    }

    @Test
    fun stepFrameTimeMsHasZeroCumulativeDriftAt24_30_60Fps() {
        for (fps in listOf(24.0, 30.0, 60.0)) {
            val framesPerSecond = fps.roundToLong().toInt()
            var t = 0L

            // Step forward 1 full second frame-by-frame
            repeat(framesPerSecond) {
                t = TimelineMath.stepFrameTimeMs(
                    currentMs = t,
                    deltaFrames = 1,
                    fps = fps,
                    maxDurationMs = 5000L,
                )
            }
            assertEquals("1 second forward at $fps FPS should hit 1000ms", 1000L, t)

            // Step forward 2 more seconds and back 3 seconds -> must land at 0ms
            repeat(framesPerSecond * 2) {
                t = TimelineMath.stepFrameTimeMs(t, 1, fps, 5000L)
            }
            assertEquals("3 seconds forward at $fps FPS should hit 3000ms", 3000L, t)

            repeat(framesPerSecond * 3) {
                t = TimelineMath.stepFrameTimeMs(t, -1, fps, 5000L)
            }
            assertEquals("Stepping back to start at $fps FPS should hit 0ms", 0L, t)
        }
    }

    @Test
    fun computeVisibleTileRangeNeverThrowsOnTrailingEdgePartialTile() {
        // Reproduces real device crash: rawWidthPx=250f, tileWidthPx=100f, scrolled so rawLeftPx=-205f
        val trailing = TimelineMath.computeVisibleTileRange(
            rawLeftPx = -205f,
            rawWidthPx = 250f,
            visLeftPx = 0f,
            visWidthPx = 45f,
            tileWidthPx = 100f,
        )
        assertEquals(3, trailing.totalTiles)
        assertEquals(2, trailing.startTile)
        assertEquals(2, trailing.endTile)

        // Tiny clip smaller than 1 tile scrolled slightly past left edge
        val tiny = TimelineMath.computeVisibleTileRange(
            rawLeftPx = -60f,
            rawWidthPx = 80f,
            visLeftPx = 0f,
            visWidthPx = 20f,
            tileWidthPx = 100f,
        )
        assertEquals(1, tiny.totalTiles)
        assertEquals(0, tiny.startTile)
        assertEquals(0, tiny.endTile)
    }

    @Test
    fun formatClipDisplayNameAbbreviatesHashesAndTruncatesLongNames() {
        assertEquals(
            "9851…634",
            TimelineMath.formatClipDisplayName("9851255cf541a10fd05ccbb634.mp4"),
        )
        assertEquals(
            "Intro",
            TimelineMath.formatClipDisplayName("/storage/emulated/0/Movies/Intro.mp4"),
        )
        assertEquals(
            "VID_20261130_1…",
            TimelineMath.formatClipDisplayName("VID_20261130_123456_HDR.mov"),
        )
        assertEquals(
            "Видео",
            TimelineMath.formatClipDisplayName("   ", fallback = "Видео"),
        )
        assertEquals(
            "Клип",
            TimelineMath.formatClipDisplayName(null),
        )
    }

    @Test
    fun findTransitionSeamsDetectsAdjacentPairsAndHidesOnSelectionOrNarrowClips() {
        val clips = listOf(
            TimelineMath.TransitionSeamInput("c1", timelineStartMs = 0L, timelineDurationMs = 1500L, hasTransitionIn = false),
            TimelineMath.TransitionSeamInput("c2", timelineStartMs = 1520L, timelineDurationMs = 2000L, hasTransitionIn = true),
            TimelineMath.TransitionSeamInput("c3", timelineStartMs = 3800L, timelineDurationMs = 1200L, hasTransitionIn = false),
            TimelineMath.TransitionSeamInput("c4", timelineStartMs = 5000L, timelineDurationMs = 1000L, hasTransitionIn = false),
        )
        val seams = TimelineMath.findTransitionSeams(clips, toleranceMs = 60L)
        assertEquals(2, seams.size)
        assertEquals("c1", seams[0].leftClipId)
        assertEquals("c2", seams[0].rightClipId)
        assertEquals(1520L, seams[0].seamTimeMs)
        assertTrue(seams[0].hasTransition)

        assertEquals("c3", seams[1].leftClipId)
        assertEquals("c4", seams[1].rightClipId)
        assertEquals(5000L, seams[1].seamTimeMs)
        assertFalse(seams[1].hasTransition)

        assertTrue(
            TimelineMath.shouldShowTransitionSeamButton(
                leftWidthPx = 120f,
                rightWidthPx = 140f,
                leftClipId = "c1",
                rightClipId = "c2",
                selectedClipId = "c4",
                draggingClipId = null,
                minClipWidthPx = 96f,
            ),
        )
        assertFalse(
            TimelineMath.shouldShowTransitionSeamButton(
                leftWidthPx = 80f,
                rightWidthPx = 140f,
                leftClipId = "c1",
                rightClipId = "c2",
                selectedClipId = null,
                draggingClipId = null,
                minClipWidthPx = 96f,
            ),
        )
        assertFalse(
            TimelineMath.shouldShowTransitionSeamButton(
                leftWidthPx = 140f,
                rightWidthPx = 140f,
                leftClipId = "c1",
                rightClipId = "c2",
                selectedClipId = "c2",
                draggingClipId = null,
                minClipWidthPx = 96f,
            ),
        )
    }

    @Test
    fun clampTransformValuesEnforcesBoundsAndHandlesNonFiniteInputs() {
        val clamped = TimelineMath.clampTransformValues(
            offsetX = 4.5f,
            offsetY = -3.2f,
            scale = 0.01f,
            rotationDeg = 500f,
            opacity = 1.8f,
        )
        assertEquals(2.0f, clamped[0], 0.0001f)
        assertEquals(-2.0f, clamped[1], 0.0001f)
        assertEquals(0.1f, clamped[2], 0.0001f)
        assertEquals(360.0f, clamped[3], 0.0001f)
        assertEquals(1.0f, clamped[4], 0.0001f)

        val fallback = TimelineMath.clampTransformValues(
            offsetX = Float.NaN,
            offsetY = Float.POSITIVE_INFINITY,
            scale = Float.NaN,
            rotationDeg = Float.NEGATIVE_INFINITY,
            opacity = Float.NaN,
        )
        assertEquals(0.0f, fallback[0], 0.0001f)
        assertEquals(0.0f, fallback[1], 0.0001f)
        assertEquals(1.0f, fallback[2], 0.0001f)
        assertEquals(0.0f, fallback[3], 0.0001f)
        assertEquals(1.0f, fallback[4], 0.0001f)
    }
}
