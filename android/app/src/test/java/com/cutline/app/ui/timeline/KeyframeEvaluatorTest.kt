package com.cutline.app.ui.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframeEvaluatorTest {

    @Test
    fun cubicBezierSolverHandlesEndpointsAndStandardCurvesAccurately() {
        assertEquals(0f, KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.Linear, 0f), 0.0001f)
        assertEquals(1f, KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.Linear, 1f), 0.0001f)
        assertEquals(0.42f, KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.Linear, 0.42f), 0.0001f)
        assertEquals(0.5f, KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.EaseInOut, 0.5f), 0.001f)

        assertTrue(KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.EaseOut, 0.25f) > 0.25f)
        assertTrue(KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.EaseIn, 0.25f) < 0.25f)
        assertTrue(KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.EaseOutExpo, 0.2f) > 0.7f)
        assertTrue(KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.EaseInExpo, 0.2f) < 0.05f)
        assertTrue(KeyframeEvaluator.evaluateCurve(KeyframeEvaluator.Curve.Overshoot, 0.7f) > 1.0f)
    }

    @Test
    fun evaluateTrackHandlesEmptySingleAndMultiKeyBoundaryCases() {
        assertEquals(1.5f, KeyframeEvaluator.evaluateTrack(emptyList(), 500L, 1.5f), 0.0001f)

        val single = listOf(KeyframeEvaluator.Point(timeMs = 400L, value = 2.0f))
        assertEquals(2.0f, KeyframeEvaluator.evaluateTrack(single, 0L, 1.0f), 0.0001f)
        assertEquals(2.0f, KeyframeEvaluator.evaluateTrack(single, 1200L, 1.0f), 0.0001f)

        val multi = listOf(
            KeyframeEvaluator.Point(timeMs = 200L, value = 1.0f, curve = KeyframeEvaluator.Curve.Linear),
            KeyframeEvaluator.Point(timeMs = 1200L, value = 3.0f, curve = KeyframeEvaluator.Curve.EaseOut),
        )
        assertEquals(1.0f, KeyframeEvaluator.evaluateTrack(multi, 50L, 0.5f), 0.0001f)
        assertEquals(2.0f, KeyframeEvaluator.evaluateTrack(multi, 700L, 0.5f), 0.001f)
        assertEquals(3.0f, KeyframeEvaluator.evaluateTrack(multi, 2000L, 0.5f), 0.0001f)
    }

    @Test
    fun localTimelineMsMappingAndPrevNextNavigationWorkAccurately() {
        assertEquals(
            1000L,
            KeyframeEvaluator.computeLocalTimelineMs(
                presentationTimeUs = 1_000_000L,
                segmentSourceOffsetMs = 1000L,
                speed = 2.0f,
                maxClipDurationMs = 3000L,
            ),
        )

        val (prev, next) = KeyframeEvaluator.findPrevNextTimes(listOf(0L, 500L, 1200L), localMs = 505L)
        assertEquals(0L, prev)
        assertEquals(1200L, next)

        val (prevAtEnd, nextAtEnd) = KeyframeEvaluator.findPrevNextTimes(listOf(0L, 500L), localMs = 500L)
        assertEquals(0L, prevAtEnd)
        assertNull(nextAtEnd)
    }
}
