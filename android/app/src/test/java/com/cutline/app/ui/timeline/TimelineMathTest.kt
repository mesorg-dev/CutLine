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
}
