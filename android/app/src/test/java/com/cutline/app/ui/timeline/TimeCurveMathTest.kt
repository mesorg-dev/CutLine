package com.cutline.app.ui.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.cutline_ffi.FfiSpeedPoint
import uniffi.cutline_ffi.FfiSpeedPreset

class TimeCurveMathTest {

    @Test
    fun piecewiseRampDurationAndReverseEndpointsMatchCore() {
        val ramp = listOf(
            FfiSpeedPoint(0.0f, 0.5f),
            FfiSpeedPoint(0.5f, 2.0f),
            FfiSpeedPoint(1.0f, 4.0f),
        )
        val dur = TimeCurveMath.computeDurationMs(6000L, 1.0f, ramp)
        assertTrue(dur in 3000L..6500L)

        assertEquals(6000L, TimeCurveMath.mapTimelineToSourceOffsetMs(0L, 6000L, 1.0f, ramp, reversed = true))
        assertEquals(0L, TimeCurveMath.mapTimelineToSourceOffsetMs(dur, 6000L, 1.0f, ramp, reversed = true))

        val midFwd = TimeCurveMath.mapTimelineToSourceOffsetMs(dur / 2L, 6000L, 1.0f, ramp, reversed = false)
        assertTrue(midFwd in 500L..5500L)
    }

    @Test
    fun presetsAndQuantizedStepsStayWithinBounds() {
        val bullet = TimeCurveMath.presetPoints(FfiSpeedPreset.BULLET)
        val steps = TimeCurveMath.buildQuantizedSteps(4000L, 1.0f, bullet)
        assertTrue(steps.size > 4)
        assertEquals(0L, steps.first().startSourceUs)
        assertTrue(steps.all { it.speed in TimeCurveMath.MIN_SPEED_RAMP..TimeCurveMath.MAX_SPEED_RAMP })
    }
}
