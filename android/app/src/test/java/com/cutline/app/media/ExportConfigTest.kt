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
import uniffi.cutline_ffi.FfiWorkArea

class ExportConfigTest {

    private fun sampleSnapshot(
        totalDurationMs: ULong = 5000uL,
        workArea: FfiWorkArea? = FfiWorkArea(1000uL, 3500uL),
        clips: List<FfiTimelineClip> = listOf(
            FfiTimelineClip(
                id = "c1",
                assetId = "a1",
                timelineStartMs = 0uL,
                timelineDurationMs = 5000uL,
                sourceInMs = 0uL,
                sourceOutMs = 5000uL,
                speed = 1.0f,
                speedRamp = null,
                reversed = false,
                transitionIn = null,
                effects = emptyList(),
                transform = FfiClipTransform(0f, 0f, 1f, 0f, 1f),
                keyframes = emptyList(),
            ),
        ),
    ): FfiTimelineSnapshot {
        val asset = FfiMediaAsset(
            id = "a1",
            kind = FfiMediaKind.VIDEO,
            displayName = "video.mp4",
            sourcePath = "/tmp/video.mp4",
            proxyPath = null,
            durationMs = 5000uL,
            width = 1080u,
            height = 1920u,
            fps = 60f,
            waveformPeaks = emptyList(),
            isStillImage = false,
        )
        return FfiTimelineSnapshot(
            meta = FfiProjectMeta(
                id = "p1",
                name = "Night Edit",
                width = 1080u,
                height = 1920u,
                fps = 60u,
                proxy = FfiProxyConfig(
                    enabled = true,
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
            workArea = workArea,
            timelineRevision = 1uL,
            activeBeats = emptyList(),
            beatSourceAssetId = null,
            canUndo = false,
            canRedo = false,
            beatSensitivity = 0.55f,
            beatMinIntervalMs = 180uL,
            estimatedBpm = null,
            totalDurationMs = totalDurationMs,
        )
    }

    @Test
    fun buildExportSpecAutoBitrateAndFullTimelineSucceeds() {
        val snap = sampleSnapshot()
        val cfg = FfiExportConfig(
            format = FfiExportFormat.MP4,
            codec = FfiVideoCodec.H265,
            manualBitrateKbps = null,
            audioBitrateKbps = 256u,
        )
        val spec = ExportConfigBuilder.buildExportSpec(
            snapshot = snap,
            config = cfg,
            workAreaOnly = false,
            autoBitrateProvider = { _, _, _, codec ->
                if (codec == FfiVideoCodec.H265) 11_800u else 16_800u
            },
        ).getOrThrow()

        assertEquals(1080, spec.width)
        assertEquals(1920, spec.height)
        assertEquals(60, spec.fps)
        assertEquals(0L, spec.rangeStartMs)
        assertEquals(5000L, spec.rangeEndMs)
        assertEquals(11_800, spec.videoBitrateKbps)
        assertEquals(256, spec.audioBitrateKbps)
        assertFalse(spec.workAreaOnly)
        assertTrue(spec.outputDisplayName.endsWith(".mp4"))
    }

    @Test
    fun buildExportSpecClampsManualBitrateAndUsesWorkAreaRange() {
        val snap = sampleSnapshot(workArea = FfiWorkArea(1200uL, 3800uL))
        val cfg = FfiExportConfig(
            format = FfiExportFormat.MP4,
            codec = FfiVideoCodec.H264,
            manualBitrateKbps = 80_000u,
            audioBitrateKbps = 320u,
        )
        val spec = ExportConfigBuilder.buildExportSpec(
            snapshot = snap,
            config = cfg,
            workAreaOnly = true,
            autoBitrateProvider = { _, _, _, _ -> 10_000u },
        ).getOrThrow()

        assertTrue(spec.workAreaOnly)
        assertEquals(1200L, spec.rangeStartMs)
        assertEquals(3800L, spec.rangeEndMs)
        assertEquals(ExportConfigBuilder.MAX_MANUAL_VIDEO_KBPS, spec.videoBitrateKbps)
        assertEquals(320, spec.audioBitrateKbps)
    }

    @Test
    fun buildExportSpecRejectsMkvAndEmptyTimeline() {
        val snap = sampleSnapshot()
        val mkvCfg = FfiExportConfig(
            format = FfiExportFormat.MKV,
            codec = FfiVideoCodec.H264,
            manualBitrateKbps = null,
            audioBitrateKbps = 192u,
        )
        assertTrue(
            ExportConfigBuilder.buildExportSpec(
                snapshot = snap,
                config = mkvCfg,
                workAreaOnly = false,
                autoBitrateProvider = { _, _, _, _ -> 10_000u },
            ).isFailure,
        )

        val emptySnap = sampleSnapshot(totalDurationMs = 0uL, clips = emptyList())
        val mp4Cfg = FfiExportConfig(
            format = FfiExportFormat.MP4,
            codec = FfiVideoCodec.H264,
            manualBitrateKbps = null,
            audioBitrateKbps = 192u,
        )
        assertTrue(
            ExportConfigBuilder.buildExportSpec(
                snapshot = emptySnap,
                config = mp4Cfg,
                workAreaOnly = false,
                autoBitrateProvider = { _, _, _, _ -> 10_000u },
            ).isFailure,
        )
    }
}
