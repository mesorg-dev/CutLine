package com.cutline.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.cutline_ffi.FfiClipTransform
import uniffi.cutline_ffi.FfiExportConfig
import uniffi.cutline_ffi.FfiExportFormat
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiMediaKind
import uniffi.cutline_ffi.FfiProjectMeta
import uniffi.cutline_ffi.FfiProxyConfig
import uniffi.cutline_ffi.FfiProxyQuality
import uniffi.cutline_ffi.FfiProxyResolution
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiTrack
import uniffi.cutline_ffi.FfiTrackKind
import uniffi.cutline_ffi.FfiVideoCodec

class CompositionBuilderTest {

    private fun sampleSnapshot(clips: List<FfiTimelineClip>): FfiTimelineSnapshot {
        val asset = FfiMediaAsset(
            id = "asset-1",
            kind = FfiMediaKind.VIDEO,
            displayName = "clip.mp4",
            sourcePath = "/tmp/clip.mp4",
            proxyPath = null,
            durationMs = 10_000uL,
            width = 1080u,
            height = 1920u,
            fps = 30f,
            waveformPeaks = emptyList(),
            isStillImage = false,
        )
        return FfiTimelineSnapshot(
            meta = FfiProjectMeta(
                id = "proj-1",
                name = "Test",
                width = 1080u,
                height = 1920u,
                fps = 30u,
                proxy = FfiProxyConfig(
                    enabled = false,
                    resolutionPreset = FfiProxyResolution.P540,
                    fpsLimit = null,
                    keyframeIntervalMs = 500u,
                    quality = FfiProxyQuality.MEDIUM,
                ),
                createdAtMs = 0uL,
                updatedAtMs = 0uL,
            ),
            exportConfig = FfiExportConfig(
                format = FfiExportFormat.MP4,
                codec = FfiVideoCodec.H264,
                manualBitrateKbps = null,
                audioBitrateKbps = 192u,
            ),
            assets = listOf(asset),
            segments = emptyList(),
            tracks = listOf(
                FfiTrack(
                    id = "v1",
                    kind = FfiTrackKind.VIDEO,
                    name = "Video 1",
                    muted = false,
                    locked = false,
                    clips = clips,
                ),
            ),
            workArea = null,
            timelineRevision = 1uL,
            activeBeats = emptyList(),
            beatSourceAssetId = null,
            canUndo = false,
            canRedo = false,
            beatSensitivity = 0.55f,
            beatMinIntervalMs = 180uL,
            estimatedBpm = null,
            totalDurationMs = 10_000uL,
        )
    }

    private fun clip(
        id: String,
        startMs: ULong,
        durationMs: ULong,
        sourceInMs: ULong = 0uL,
        speed: Float = 1.0f,
    ): FfiTimelineClip = FfiTimelineClip(
        id = id,
        assetId = "asset-1",
        timelineStartMs = startMs,
        timelineDurationMs = durationMs,
        sourceInMs = sourceInMs,
        sourceOutMs = sourceInMs + (durationMs.toDouble() * speed).toULong(),
        speed = speed,
        speedRamp = null,
        reversed = false,
        transitionIn = null,
        effects = emptyList(),
        transform = FfiClipTransform(0f, 0f, 1f, 0f, 1f),
        keyframes = emptyList(),
    )

    @Test
    fun workAreaWithStartMiddleEndGapsInsertsBlackSegmentsWithPositiveDurations() {
        val clips = listOf(
            clip("c1", startMs = 1000uL, durationMs = 1500uL), // [1000..2500]
            clip("c2", startMs = 4000uL, durationMs = 1000uL), // [4000..5000]
        )
        val snapshot = sampleSnapshot(clips)

        val plan = CompositionBuilder.planTimeline(
            snapshot = snapshot,
            rangeStartMs = 0L,
            rangeEndMs = 6000L,
            useProxies = false,
            hasAudioTrack = { false },
        )

        assertTrue(plan.hasRealClips)
        assertEquals(5, plan.videoSegments.size)

        val seg0 = plan.videoSegments[0] as PlannedVideoSegment.BlackGap
        val seg1 = plan.videoSegments[1] as PlannedVideoSegment.VideoClip
        val seg2 = plan.videoSegments[2] as PlannedVideoSegment.BlackGap
        val seg3 = plan.videoSegments[3] as PlannedVideoSegment.VideoClip
        val seg4 = plan.videoSegments[4] as PlannedVideoSegment.BlackGap

        assertEquals(1000L, seg0.durationMs)
        assertEquals(1500L, seg1.durationMs)
        assertEquals(1500L, seg2.durationMs)
        assertEquals(1000L, seg3.durationMs)
        assertEquals(1000L, seg4.durationMs)

        assertEquals(6000L, plan.videoSegments.sumOf { it.durationMs })
        assertTrue(plan.videoSegments.all { it.durationMs > 0L })
    }

    @Test
    fun completelyEmptyWorkAreaProducesSingleBlackSegmentWithoutCrashing() {
        val snapshot = sampleSnapshot(emptyList())

        val plan = CompositionBuilder.planTimeline(
            snapshot = snapshot,
            rangeStartMs = 500L,
            rangeEndMs = 3500L,
            useProxies = false,
            hasAudioTrack = { false },
        )

        assertFalse(plan.hasRealClips)
        assertEquals(1, plan.videoSegments.size)
        val gap = plan.videoSegments[0] as PlannedVideoSegment.BlackGap
        assertEquals(500L, gap.timelineStartMs)
        assertEquals(3000L, gap.durationMs)
    }

    @Test
    fun invertedRangeProducesEmptyPlanWithoutNegativeDurations() {
        val snapshot = sampleSnapshot(listOf(clip("c1", startMs = 0uL, durationMs = 2000uL)))
        val plan = CompositionBuilder.planTimeline(
            snapshot = snapshot,
            rangeStartMs = 2000L,
            rangeEndMs = 1000L,
            useProxies = false,
            hasAudioTrack = { true },
        )
        assertTrue(plan.videoSegments.isEmpty())
        assertTrue(plan.audioTracks.isEmpty())
        assertFalse(plan.hasRealClips)
    }
}
