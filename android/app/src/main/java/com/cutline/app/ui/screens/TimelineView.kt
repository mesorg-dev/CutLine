package com.cutline.app.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.cutline.app.media.ClipTimeJobState
import com.cutline.app.media.ThumbnailCache
import com.cutline.app.ui.theme.CutlinePalette
import com.cutline.app.ui.theme.CutlineRadius
import com.cutline.app.ui.timeline.TimelineMath
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.cutline_ffi.FfiBeatMarker
import uniffi.cutline_ffi.FfiEditFeedback
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiMediaKind
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiTrack
import uniffi.cutline_ffi.FfiTrackKind
import uniffi.cutline_ffi.FfiTrimEdge
import uniffi.cutline_ffi.FfiWorkArea
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val TRACK_HEADER_WIDTH = 64.dp
private val RULER_HEIGHT = 34.dp
private val VIDEO_TRACK_HEIGHT = 64.dp
private val AUDIO_TRACK_HEIGHT = 54.dp
private val TRACK_SPACING = 6.dp
private val TRIM_HANDLE_TOUCH_WIDTH = 28.dp
private val TRIM_HANDLE_VISIBLE_WIDTH = 14.dp

@Composable
fun TimelineView(
    snapshot: FfiTimelineSnapshot,
    playheadMs: Long,
    selectedClipId: String?,
    snapEnabled: Boolean,
    useProxies: Boolean,
    prerenderReady: Boolean,
    thumbnailCache: ThumbnailCache,
    onScrubStart: () -> Unit,
    onScrubTo: (Long) -> Unit,
    onSelectClip: (String?) -> Unit,
    onToggleTrackMute: (String) -> Unit,
    onDeleteTrack: (String) -> Unit,
    onUpdateWorkArea: (ULong, ULong) -> Unit,
    onBeginGesture: () -> Unit,
    onMoveClip: (
        clipId: String,
        targetTrackId: String,
        requestedStartMs: ULong,
        snapThresholdMs: ULong,
    ) -> FfiEditFeedback?,
    onTrimClip: (
        clipId: String,
        edge: FfiTrimEdge,
        requestedMs: ULong,
        snapThresholdMs: ULong,
    ) -> FfiEditFeedback?,
    onEndGesture: () -> Unit,
    onCancelGesture: () -> Unit,
    onOpenClipTransition: (String) -> Unit = {},
    timeJobs: Map<String, ClipTimeJobState> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val viewConfig = LocalViewConfiguration.current
    val textMeasurer = rememberTextMeasurer()

    // Strict physical pixels per millisecond (px/ms).
    val minPxPerMs = with(density) { 8.dp.toPx() / 1000f }
    val maxPxPerMs = with(density) { 420.dp.toPx() / 1000f }
    val initialPxPerMs = with(density) { 56.dp.toPx() / 1000f }
    var pxPerMs by remember { mutableFloatStateOf(initialPxPerMs) }

    var draggingClipId by remember { mutableStateOf<String?>(null) }
    var activeSnapTimeMs by remember { mutableStateOf<Long?>(null) }

    val assetsById = remember(snapshot.assets) { snapshot.assets.associateBy { it.id } }
    val maxTimelineMs = remember(snapshot.totalDurationMs, snapshot.activeBeats) {
        val lastBeat = snapshot.activeBeats.maxOfOrNull { it.timeMs.toLong() } ?: 0L
        maxOf(snapshot.totalDurationMs.toLong(), lastBeat, 4000L) + 2000L
    }

    val currentPlayhead by rememberUpdatedState(playheadMs)
    val currentPxPerMs by rememberUpdatedState(pxPerMs)
    val currentSnapEnabled by rememberUpdatedState(snapEnabled)
    val currentMaxTimelineMs by rememberUpdatedState(maxTimelineMs)
    val currentTracks by rememberUpdatedState(snapshot.tracks)
    val currentSelectedClipId by rememberUpdatedState(selectedClipId)
    val currentWorkArea by rememberUpdatedState(snapshot.workArea)

    val trackVerticalBoundsPx = remember(snapshot.tracks, density) {
        with(density) {
            var cursor = 8.dp.toPx()
            snapshot.tracks.map { track ->
                val h = if (track.kind == FfiTrackKind.VIDEO) {
                    VIDEO_TRACK_HEIGHT.toPx()
                } else {
                    AUDIO_TRACK_HEIGHT.toPx()
                }
                val top = cursor
                val bottom = cursor + h
                cursor += h + TRACK_SPACING.toPx()
                top to bottom
            }
        }
    }
    val trackVerticalOffsetsPx = remember(trackVerticalBoundsPx) {
        trackVerticalBoundsPx.map { (top, bottom) -> (top + bottom) / 2f }
    }
    val currentTrackBoundsPx by rememberUpdatedState(trackVerticalBoundsPx)

    val videoTrackCount = remember(snapshot.tracks) {
        snapshot.tracks.count { it.kind == FfiTrackKind.VIDEO }
    }
    val audioTrackCount = remember(snapshot.tracks) {
        snapshot.tracks.count { it.kind == FfiTrackKind.AUDIO }
    }

    fun currentSnapThresholdMs(): ULong {
        if (!currentSnapEnabled) return 0uL
        val px12dp = with(density) { 12.dp.toPx() }
        val safePxPerMs = if (currentPxPerMs.isFinite() && currentPxPerMs > 0.0001f) {
            currentPxPerMs
        } else {
            initialPxPerMs
        }
        return (px12dp / safePxPerMs).roundToLong().coerceIn(15L, 250L).toULong()
    }

    fun triggerSnapHaptic(feedback: FfiEditFeedback?, previousSnapMs: Long?): Long? {
        if (feedback != null && feedback.snapped) {
            val snapTime = feedback.snapTimeMs?.toLong()
            if (snapTime != null && snapTime != previousSnapMs) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                activeSnapTimeMs = snapTime
            }
            return snapTime
        }
        activeSnapTimeMs = null
        return null
    }

    val trackLabelCounters = remember(snapshot.tracks) {
        var v = 0
        var a = 0
        snapshot.tracks.associate { track ->
            val short = if (track.kind == FfiTrackKind.VIDEO) {
                v += 1
                "V$v"
            } else {
                a += 1
                "A$a"
            }
            track.id to short
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val headerWidthPx = with(density) { TRACK_HEADER_WIDTH.toPx() }
            val viewportWidthPx = (constraints.maxWidth.toFloat() - headerWidthPx).coerceAtLeast(1f)
            val viewportCenterPx = viewportWidthPx / 2f
            val handleTouchPx = with(density) { TRIM_HANDLE_TOUCH_WIDTH.toPx() }
            val handleVisiblePx = with(density) { TRIM_HANDLE_VISIBLE_WIDTH.toPx() }
            val verticalScroll = rememberScrollState()

            fun timeToX(ms: Long): Float = TimelineMath.timeToX(ms, playheadMs, pxPerMs, viewportCenterPx)

            Column(modifier = Modifier.fillMaxSize()) {
                // Top row: Corner FPS cell + Time Ruler & Beat Markers + Work Area
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(RULER_HEIGHT)
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .width(TRACK_HEADER_WIDTH)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Text(
                            text = "${snapshot.meta.fps}f",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clipToBounds()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    onScrubStart()
                                    val startX = down.position.x
                                    val targetMs =
                                        (currentPlayhead + ((startX - viewportCenterPx) / currentPxPerMs).roundToLong())
                                            .coerceIn(0L, currentMaxTimelineMs)
                                    onScrubTo(targetMs)

                                    do {
                                        val event = awaitPointerEvent()
                                        val pan = event.calculatePan()
                                        if (abs(pan.x) > 0.5f) {
                                            val deltaMs = (-pan.x / currentPxPerMs).roundToLong()
                                            onScrubTo((currentPlayhead + deltaMs).coerceIn(0L, currentMaxTimelineMs))
                                            event.changes.forEach { it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            },
                    ) {
                        RulerCanvas(
                            playheadMs = playheadMs,
                            pxPerMs = pxPerMs,
                            centerX = viewportCenterPx,
                            beats = snapshot.activeBeats,
                            workArea = snapshot.workArea,
                            prerenderReady = prerenderReady,
                            activeSnapTimeMs = activeSnapTimeMs,
                            textMeasurer = textMeasurer,
                        )

                        // Draggable Work Area start/end edge markers on the Ruler
                        snapshot.workArea?.let { area ->
                            val startX = timeToX(area.startMs.toLong())
                            val endX = timeToX(area.endMs.toLong())
                            val markerHalfPx = with(density) { 10.dp.toPx() }

                            if (startX in -30f..(viewportWidthPx + 30f)) {
                                WorkAreaMarkerHandle(
                                    isStart = true,
                                    prerenderReady = prerenderReady,
                                    modifier = Modifier
                                        .offset { IntOffset((startX - markerHalfPx).roundToInt(), 0) }
                                        .pointerInput("work_start") {
                                            var initialMs = 0L
                                            var totalDx = 0f
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    initialMs = currentWorkArea?.startMs?.toLong() ?: 0L
                                                    totalDx = 0f
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    totalDx += dragAmount
                                                    val curEnd = currentWorkArea?.endMs?.toLong() ?: 1000L
                                                    val nextStart = (initialMs + (totalDx / currentPxPerMs).roundToLong())
                                                        .coerceIn(0L, (curEnd - 100L).coerceAtLeast(0L))
                                                    onUpdateWorkArea(nextStart.toULong(), curEnd.toULong())
                                                },
                                            )
                                        },
                                )
                            }
                            if (endX in -30f..(viewportWidthPx + 30f)) {
                                WorkAreaMarkerHandle(
                                    isStart = false,
                                    prerenderReady = prerenderReady,
                                    modifier = Modifier
                                        .offset { IntOffset((endX - markerHalfPx).roundToInt(), 0) }
                                        .pointerInput("work_end") {
                                            var initialMs = 0L
                                            var totalDx = 0f
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    initialMs = currentWorkArea?.endMs?.toLong() ?: 1000L
                                                    totalDx = 0f
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    totalDx += dragAmount
                                                    val curStart = currentWorkArea?.startMs?.toLong() ?: 0L
                                                    val nextEnd = (initialMs + (totalDx / currentPxPerMs).roundToLong())
                                                        .coerceAtLeast(curStart + 100L)
                                                    onUpdateWorkArea(curStart.toULong(), nextEnd.toULong())
                                                },
                                            )
                                        },
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Track rows area (left headers + right TimelineViewport)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(verticalScroll),
                    ) {
                        // Left track header column
                        Column(
                            verticalArrangement = Arrangement.spacedBy(TRACK_SPACING),
                            modifier = Modifier
                                .width(TRACK_HEADER_WIDTH)
                                .padding(top = 8.dp, bottom = 16.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                        ) {
                            snapshot.tracks.forEach { track ->
                                val rowHeight = if (track.kind == FfiTrackKind.VIDEO) {
                                    VIDEO_TRACK_HEIGHT
                                } else {
                                    AUDIO_TRACK_HEIGHT
                                }
                                val canDelete = if (track.kind == FfiTrackKind.VIDEO) {
                                    videoTrackCount > 1
                                } else {
                                    audioTrackCount > 1
                                }
                                TrackHeaderCell(
                                    shortName = trackLabelCounters[track.id] ?: track.name,
                                    track = track,
                                    canDelete = canDelete,
                                    onToggleMute = { onToggleTrackMute(track.id) },
                                    onDeleteTrack = { onDeleteTrack(track.id) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(rowHeight),
                                )
                            }
                        }

                        // Right TimelineViewport
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clipToBounds()
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val downPos = down.position
                                        var isScrubbing = false
                                        var wasMultiTouch = false
                                        var totalPanX = 0f
                                        var lastChangeConsumed = down.isConsumed

                                        do {
                                            val event = awaitPointerEvent()
                                            val pressedCount = event.changes.count { it.pressed }
                                            if (pressedCount >= 2) {
                                                wasMultiTouch = true
                                                val zoom = event.calculateZoom()
                                                if (zoom.isFinite() && zoom > 0f && abs(zoom - 1f) > 0.002f) {
                                                    pxPerMs = (currentPxPerMs * zoom).coerceIn(
                                                        minPxPerMs,
                                                        maxPxPerMs,
                                                    )
                                                }
                                                event.changes.forEach { it.consume() }
                                            } else if (pressedCount == 1 && !wasMultiTouch) {
                                                val pan = event.calculatePan()
                                                totalPanX += abs(pan.x)
                                                if (!isScrubbing && totalPanX > viewConfig.touchSlop) {
                                                    isScrubbing = true
                                                    onScrubStart()
                                                }
                                                if (isScrubbing && abs(pan.x) > 0.2f) {
                                                    val deltaMs = (-pan.x / currentPxPerMs).roundToLong()
                                                    onScrubTo(
                                                        (currentPlayhead + deltaMs).coerceIn(
                                                            0L,
                                                            currentMaxTimelineMs,
                                                        ),
                                                    )
                                                    event.changes.forEach { it.consume() }
                                                }
                                            }
                                            if (event.changes.any { it.isConsumed }) {
                                                lastChangeConsumed = true
                                            }
                                        } while (event.changes.any { it.pressed })

                                        if (!isScrubbing && !wasMultiTouch && !lastChangeConsumed) {
                                            val hitClip = hitTestClipAt(
                                                pos = downPos,
                                                tracks = currentTracks,
                                                trackBoundsPx = currentTrackBoundsPx,
                                                playheadMs = currentPlayhead,
                                                pxPerMs = currentPxPerMs,
                                                centerX = viewportCenterPx,
                                            )
                                            if (hitClip == null) {
                                                onSelectClip(null)
                                            }
                                        }
                                    }
                                },
                        ) {
                            TimelineGuidesCanvas(
                                playheadMs = playheadMs,
                                pxPerMs = pxPerMs,
                                centerX = viewportCenterPx,
                                beats = snapshot.activeBeats,
                                activeSnapTimeMs = activeSnapTimeMs,
                                modifier = Modifier.matchParentSize(),
                            )

                            Column(
                                verticalArrangement = Arrangement.spacedBy(TRACK_SPACING),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp, bottom = 16.dp),
                            ) {
                                snapshot.tracks.forEachIndexed { trackIndex, track ->
                                    val rowHeight = if (track.kind == FfiTrackKind.VIDEO) {
                                        VIDEO_TRACK_HEIGHT
                                    } else {
                                        AUDIO_TRACK_HEIGHT
                                    }

                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(rowHeight)
                                            .clipToBounds()
                                            .background(
                                                MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                                            ),
                                    ) {
                                        track.clips.forEach { clip ->
                                            val asset = assetsById[clip.assetId]
                                            val isSelected = clip.id == selectedClipId
                                            val isDragging = clip.id == draggingClipId

                                            val clipStartMs = clip.timelineStartMs.toLong()
                                            val clipEndMs = clipStartMs + clip.timelineDurationMs.toLong()
                                            val rawLeftPx = timeToX(clipStartMs)
                                            val rawRightPx = timeToX(clipEndMs)
                                            val rawWidthPx = (rawRightPx - rawLeftPx).coerceAtLeast(2f)
                                            val clampedBounds = TimelineMath.clampVisibleClipBounds(
                                                rawLeftPx = rawLeftPx,
                                                rawRightPx = rawRightPx,
                                                viewportWidthPx = viewportWidthPx,
                                                hitSlopPx = handleTouchPx,
                                            )

                                            if (clampedBounds.isVisible) {
                                                val visLeftPx = clampedBounds.visLeftPx
                                                val visWidthPx = clampedBounds.visWidthPx

                                                val clipRef by rememberUpdatedState(clip)
                                                val trackIndexRef by rememberUpdatedState(trackIndex)

                                                if (visWidthPx > 0.5f) {
                                                    TimelineClipBody(
                                                        clip = clip,
                                                        asset = asset,
                                                        trackKind = track.kind,
                                                        isSelected = isSelected,
                                                        isDragging = isDragging,
                                                        useProxies = useProxies,
                                                        rawLeftPx = rawLeftPx,
                                                        rawRightPx = rawRightPx,
                                                        rawWidthPx = rawWidthPx,
                                                        visLeftPx = visLeftPx,
                                                        visWidthPx = visWidthPx,
                                                        viewportWidthPx = viewportWidthPx,
                                                        rowHeight = rowHeight,
                                                        thumbnailCache = thumbnailCache,
                                                        timeJob = timeJobs[clip.id],
                                                        modifier = Modifier
                                                            .offset { IntOffset(visLeftPx.roundToInt(), 0) }
                                                            .zIndex(
                                                                when {
                                                                    isDragging -> 4f
                                                                    isSelected -> 2f
                                                                    else -> 1f
                                                                },
                                                            )
                                                            .pointerInput(clip.id) {
                                                                awaitEachGesture {
                                                                    val down = awaitFirstDown(requireUnconsumed = false)
                                                                    var longPressed = false
                                                                    var cancelledByMove = false
                                                                    var releaseChange: PointerInputChange? = null

                                                                    val timeoutResult = withTimeoutOrNull(
                                                                        viewConfig.longPressTimeoutMillis,
                                                                    ) {
                                                                        while (true) {
                                                                            val event = awaitPointerEvent(
                                                                                PointerEventPass.Main,
                                                                            )
                                                                            val change = event.changes.firstOrNull {
                                                                                it.id == down.id
                                                                            }
                                                                            if (change == null || !change.pressed) {
                                                                                releaseChange = change
                                                                                return@withTimeoutOrNull false
                                                                            }
                                                                            if ((change.position - down.position).getDistance() > viewConfig.touchSlop) {
                                                                                cancelledByMove = true
                                                                                return@withTimeoutOrNull false
                                                                            }
                                                                        }
                                                                    }

                                                                    if (timeoutResult == null && !cancelledByMove) {
                                                                        longPressed = true
                                                                    }

                                                                    if (!longPressed) {
                                                                        if (!cancelledByMove) {
                                                                            down.consume()
                                                                            releaseChange?.consume()
                                                                            val nextSelection =
                                                                                if (currentSelectedClipId == clipRef.id) {
                                                                                    null
                                                                                } else {
                                                                                    clipRef.id
                                                                                }
                                                                            onSelectClip(nextSelection)
                                                                        }
                                                                        return@awaitEachGesture
                                                                    }

                                                                    // Enter Long-Press + Drag mode
                                                                    haptic.performHapticFeedback(
                                                                        HapticFeedbackType.LongPress,
                                                                    )
                                                                    onSelectClip(clipRef.id)
                                                                    onBeginGesture()
                                                                    draggingClipId = clipRef.id

                                                                    val initialStartMs =
                                                                        clipRef.timelineStartMs.toLong()
                                                                    val initialTrackY = trackVerticalOffsetsPx
                                                                        .getOrNull(trackIndexRef) ?: 0f
                                                                    var totalDx = 0f
                                                                    var totalDy = 0f
                                                                    var lastSnapMs: Long? = null

                                                                    try {
                                                                        while (true) {
                                                                            val event = awaitPointerEvent()
                                                                            if (event.changes.count { it.pressed } > 1) {
                                                                                onCancelGesture()
                                                                                break
                                                                            }
                                                                            val change = event.changes.firstOrNull {
                                                                                it.id == down.id
                                                                            }
                                                                            if (change == null || !change.pressed) {
                                                                                change?.consume()
                                                                                onEndGesture()
                                                                                break
                                                                            }
                                                                            val delta = change.positionChange()
                                                                            if (delta != Offset.Zero) {
                                                                                change.consume()
                                                                                totalDx += delta.x
                                                                                totalDy += delta.y

                                                                                val reqStartMs =
                                                                                    (initialStartMs + (totalDx / currentPxPerMs).roundToLong())
                                                                                        .coerceAtLeast(0L)
                                                                                val pointerTrackY = initialTrackY + totalDy
                                                                                val targetTrack = findCompatibleTrackAtY(
                                                                                    tracks = currentTracks,
                                                                                    trackCentersY = trackVerticalOffsetsPx,
                                                                                    sourceKind = track.kind,
                                                                                    yPx = pointerTrackY,
                                                                                ) ?: track

                                                                                val feedback = onMoveClip(
                                                                                    clipRef.id,
                                                                                    targetTrack.id,
                                                                                    reqStartMs.toULong(),
                                                                                    currentSnapThresholdMs(),
                                                                                )
                                                                                lastSnapMs = triggerSnapHaptic(
                                                                                    feedback,
                                                                                    lastSnapMs,
                                                                                )
                                                                            }
                                                                        }
                                                                    } finally {
                                                                        draggingClipId = null
                                                                        activeSnapTimeMs = null
                                                                    }
                                                                }
                                                            },
                                                    )
                                                }

                                                if (clip.transitionIn != null && track.kind == FfiTrackKind.VIDEO && rawLeftPx in -24f..(viewportWidthPx + 24f)) {
                                                    val diamondSizeDp = 18.dp
                                                    val diamondHalfPx = with(density) { (diamondSizeDp / 2).toPx() }
                                                    val badgeLeftPx = (rawLeftPx - diamondHalfPx)
                                                        .coerceIn(0f, (viewportWidthPx - diamondHalfPx * 2f).coerceAtLeast(0f))
                                                    Box(
                                                        contentAlignment = Alignment.Center,
                                                        modifier = Modifier
                                                            .offset {
                                                                IntOffset(
                                                                    badgeLeftPx.roundToInt(),
                                                                    with(density) { 4.dp.roundToPx() },
                                                                )
                                                            }
                                                            .size(diamondSizeDp)
                                                            .zIndex(6f)
                                                            .clickable {
                                                                onSelectClip(clip.id)
                                                                onOpenClipTransition(clip.id)
                                                            },
                                                    ) {
                                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                                            val r = size.minDimension * 0.45f
                                                            val cx = size.width / 2f
                                                            val cy = size.height / 2f
                                                            val path = Path().apply {
                                                                moveTo(cx, cy - r)
                                                                lineTo(cx + r, cy)
                                                                lineTo(cx, cy + r)
                                                                lineTo(cx - r, cy)
                                                                close()
                                                            }
                                                            drawPath(path = path, color = Color(0xFFFFB74D))
                                                        }
                                                    }
                                                }

                                                if (isSelected) {
                                                    // Flush inward trim handles with 0px gap inside [rawLeftPx .. rawRightPx].
                                                    val handleHalfTouch = handleTouchPx / 2f
                                                    val effectiveHandleWidthPx = minOf(handleVisiblePx, rawWidthPx / 2f)

                                                    if (rawLeftPx in -handleVisiblePx..(viewportWidthPx + handleVisiblePx)) {
                                                        val touchLeftPx = (rawLeftPx + effectiveHandleWidthPx / 2f - handleHalfTouch)
                                                            .coerceIn(0f, (viewportWidthPx - handleTouchPx).coerceAtLeast(0f))
                                                        val visualOffsetInsideTouch = (rawLeftPx - touchLeftPx).roundToInt()

                                                        TrimHandle(
                                                            isLeft = true,
                                                            rowHeight = rowHeight,
                                                            visibleWidthDp = with(density) { effectiveHandleWidthPx.toDp() },
                                                            visualOffsetX = visualOffsetInsideTouch,
                                                            modifier = Modifier
                                                                .offset { IntOffset(touchLeftPx.roundToInt(), 0) }
                                                                .zIndex(5f)
                                                                .pointerInput(clip.id, FfiTrimEdge.START) {
                                                                    var initialEdgeMs = 0L
                                                                    var totalDx = 0f
                                                                    var lastSnapMs: Long? = null
                                                                    detectHorizontalDragGestures(
                                                                        onDragStart = {
                                                                            onBeginGesture()
                                                                            initialEdgeMs =
                                                                                clipRef.timelineStartMs.toLong()
                                                                            totalDx = 0f
                                                                            lastSnapMs = null
                                                                        },
                                                                        onHorizontalDrag = { change, dragAmount ->
                                                                            change.consume()
                                                                            totalDx += dragAmount
                                                                            val reqMs =
                                                                                (initialEdgeMs + (totalDx / currentPxPerMs).roundToLong())
                                                                                    .coerceAtLeast(0L)
                                                                            val fb = onTrimClip(
                                                                                clipRef.id,
                                                                                FfiTrimEdge.START,
                                                                                reqMs.toULong(),
                                                                                currentSnapThresholdMs(),
                                                                            )
                                                                            lastSnapMs = triggerSnapHaptic(fb, lastSnapMs)
                                                                        },
                                                                        onDragEnd = {
                                                                            activeSnapTimeMs = null
                                                                            onEndGesture()
                                                                        },
                                                                        onDragCancel = {
                                                                            activeSnapTimeMs = null
                                                                            onCancelGesture()
                                                                        },
                                                                    )
                                                                },
                                                        )
                                                    }

                                                    if (rawRightPx in -handleVisiblePx..(viewportWidthPx + handleVisiblePx)) {
                                                        val handleLeftVisual = rawRightPx - effectiveHandleWidthPx
                                                        val touchLeftPx = (rawRightPx - effectiveHandleWidthPx / 2f - handleHalfTouch)
                                                            .coerceIn(0f, (viewportWidthPx - handleTouchPx).coerceAtLeast(0f))
                                                        val visualOffsetInsideTouch = (handleLeftVisual - touchLeftPx).roundToInt()

                                                        TrimHandle(
                                                            isLeft = false,
                                                            rowHeight = rowHeight,
                                                            visibleWidthDp = with(density) { effectiveHandleWidthPx.toDp() },
                                                            visualOffsetX = visualOffsetInsideTouch,
                                                            modifier = Modifier
                                                                .offset { IntOffset(touchLeftPx.roundToInt(), 0) }
                                                                .zIndex(5f)
                                                                .pointerInput(clip.id, FfiTrimEdge.END) {
                                                                    var initialEdgeMs = 0L
                                                                    var totalDx = 0f
                                                                    var lastSnapMs: Long? = null
                                                                    detectHorizontalDragGestures(
                                                                        onDragStart = {
                                                                            onBeginGesture()
                                                                            initialEdgeMs =
                                                                                clipRef.timelineStartMs.toLong() +
                                                                                    clipRef.timelineDurationMs.toLong()
                                                                            totalDx = 0f
                                                                            lastSnapMs = null
                                                                        },
                                                                        onHorizontalDrag = { change, dragAmount ->
                                                                            change.consume()
                                                                            totalDx += dragAmount
                                                                            val reqMs =
                                                                                (initialEdgeMs + (totalDx / currentPxPerMs).roundToLong())
                                                                                    .coerceAtLeast(1L)
                                                                            val fb = onTrimClip(
                                                                                clipRef.id,
                                                                                FfiTrimEdge.END,
                                                                                reqMs.toULong(),
                                                                                currentSnapThresholdMs(),
                                                                            )
                                                                            lastSnapMs = triggerSnapHaptic(fb, lastSnapMs)
                                                                        },
                                                                        onDragEnd = {
                                                                            activeSnapTimeMs = null
                                                                            onEndGesture()
                                                                        },
                                                                        onDragCancel = {
                                                                            activeSnapTimeMs = null
                                                                            onCancelGesture()
                                                                        },
                                                                    )
                                                                },
                                                        )
                                                    }
                                                }
                                            }
                                            if (track.kind == FfiTrackKind.VIDEO && track.clips.size >= 2) {
                                                val minSeamClipWidthPx = with(density) { 32.dp.toPx() }
                                                val seamHitboxDp = 36.dp
                                                val seamHitboxPx = with(density) { seamHitboxDp.toPx() }
                                                val rowHeightPx = with(density) { rowHeight.toPx() }
                                                val clipWidthsById = track.clips.associate { c ->
                                                    val s = c.timelineStartMs.toLong()
                                                    val e = s + c.timelineDurationMs.toLong()
                                                    c.id to (timeToX(e) - timeToX(s))
                                                }
                                                val seams = TimelineMath.findTransitionSeams(
                                                    clips = track.clips.map { c ->
                                                        TimelineMath.TransitionSeamInput(
                                                            id = c.id,
                                                            timelineStartMs = c.timelineStartMs.toLong(),
                                                            timelineDurationMs = c.timelineDurationMs.toLong(),
                                                            hasTransitionIn = c.transitionIn != null,
                                                        )
                                                    },
                                                    toleranceMs = 60L,
                                                )
                                                seams.forEach { seam ->
                                                    val leftW = clipWidthsById[seam.leftClipId] ?: 0f
                                                    val rightW = clipWidthsById[seam.rightClipId] ?: 0f
                                                    val shouldShow = TimelineMath.shouldShowTransitionSeamButton(
                                                        leftWidthPx = leftW,
                                                        rightWidthPx = rightW,
                                                        leftClipId = seam.leftClipId,
                                                        rightClipId = seam.rightClipId,
                                                        selectedClipId = selectedClipId,
                                                        draggingClipId = draggingClipId,
                                                        minClipWidthPx = minSeamClipWidthPx,
                                                    )
                                                    if (shouldShow) {
                                                        val seamX = timeToX(seam.seamTimeMs)
                                                        if (seamX in (-seamHitboxPx)..(viewportWidthPx + seamHitboxPx)) {
                                                            TransitionSeamButton(
                                                                hasTransition = seam.hasTransition,
                                                                onClick = {
                                                                    haptic.performHapticFeedback(
                                                                        HapticFeedbackType.TextHandleMove,
                                                                    )
                                                                    onOpenClipTransition(seam.rightClipId)
                                                                },
                                                                modifier = Modifier
                                                                    .offset {
                                                                        IntOffset(
                                                                            (seamX - seamHitboxPx / 2f).roundToInt(),
                                                                            ((rowHeightPx - seamHitboxPx) / 2f).roundToInt(),
                                                                        )
                                                                    }
                                                                    .zIndex(7f),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Fixed Center Playhead across track viewport
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = TRACK_HEADER_WIDTH),
                    ) {
                        drawLine(
                            color = Color.White,
                            start = Offset(viewportCenterPx, 0f),
                            end = Offset(viewportCenterPx, size.height),
                            strokeWidth = 1.5.dp.toPx(),
                        )
                    }
                }
            }

            // Compact Playhead cap at the very top of ruler so it does not cover second labels
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(RULER_HEIGHT)
                    .padding(start = TRACK_HEADER_WIDTH),
            ) {
                val capHalf = 4.dp.toPx()
                val capHeight = 5.dp.toPx()
                val path = Path().apply {
                    moveTo(viewportCenterPx - capHalf, 0f)
                    lineTo(viewportCenterPx + capHalf, 0f)
                    lineTo(viewportCenterPx, capHeight)
                    close()
                }
                drawPath(path = path, color = Color.White)
                drawLine(
                    color = Color.White,
                    start = Offset(viewportCenterPx, capHeight),
                    end = Offset(viewportCenterPx, size.height),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
        }
    }
}

@Composable
private fun TransitionSeamButton(
    hasTransition: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnClick by rememberUpdatedState(onClick)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(36.dp)
            .pointerInput(hasTransition) {
                detectTapGestures {
                    currentOnClick()
                }
            },
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (hasTransition) CutlinePalette.AccentPrimary else CutlinePalette.SurfaceCard,
            border = BorderStroke(
                width = 1.dp,
                color = if (hasTransition) CutlinePalette.AccentPrimary else CutlinePalette.BorderSubtle,
            ),
            modifier = Modifier.size(22.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (hasTransition) {
                        Icons.AutoMirrored.Outlined.CompareArrows
                    } else {
                        Icons.Outlined.Add
                    },
                    contentDescription = if (hasTransition) "Изменить переход" else "Добавить переход",
                    tint = if (hasTransition) CutlinePalette.BgCanvas else CutlinePalette.TextPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun TrackHeaderCell(
    shortName: String,
    track: FfiTrack,
    canDelete: Boolean,
    onToggleMute: () -> Unit,
    onDeleteTrack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(topEnd = CutlineRadius.Clip, bottomEnd = CutlineRadius.Clip),
        modifier = modifier.padding(end = 4.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize(),
        ) {
            Text(
                text = shortName,
                style = MaterialTheme.typography.labelSmall,
                color = if (track.muted) {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = onToggleMute,
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        imageVector = if (track.muted) {
                            Icons.AutoMirrored.Outlined.VolumeOff
                        } else {
                            Icons.AutoMirrored.Outlined.VolumeUp
                        },
                        contentDescription = if (track.muted) "Включить звук" else "Выключить звук",
                        tint = if (track.muted) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (canDelete) {
                    IconButton(
                        onClick = onDeleteTrack,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Удалить дорожку",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineClipBody(
    clip: FfiTimelineClip,
    asset: FfiMediaAsset?,
    trackKind: FfiTrackKind,
    isSelected: Boolean,
    isDragging: Boolean,
    useProxies: Boolean,
    rawLeftPx: Float,
    rawRightPx: Float,
    rawWidthPx: Float,
    visLeftPx: Float,
    visWidthPx: Float,
    viewportWidthPx: Float,
    rowHeight: Dp,
    thumbnailCache: ThumbnailCache,
    timeJob: ClipTimeJobState? = null,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val visWidthDp = with(density) { visWidthPx.toDp() }
    val tileWidthPx = with(density) { (rowHeight * 1.15f).toPx() }.coerceAtLeast(36f)
    val tileWidthDp = with(density) { tileWidthPx.toDp() }

    val effectiveVideoPath = remember(asset?.sourcePath, asset?.proxyPath, useProxies) {
        if (asset == null) {
            null
        } else {
            val proxy = asset.proxyPath
            if (useProxies && !proxy.isNullOrBlank() && File(proxy).exists()) {
                proxy
            } else {
                asset.sourcePath
            }
        }
    }

    val tileRange = TimelineMath.computeVisibleTileRange(
        rawLeftPx = rawLeftPx,
        rawWidthPx = rawWidthPx,
        visLeftPx = visLeftPx,
        visWidthPx = visWidthPx,
        tileWidthPx = tileWidthPx,
    )
    val totalTiles = tileRange.totalTiles
    val visStartTile = tileRange.startTile
    val visEndTile = tileRange.endTile

    val sourceSpanMs = (clip.sourceOutMs - clip.sourceInMs).toLong().coerceAtLeast(1L)

    // Preload visible filmstrip tiles into ThumbnailCache without squeezing.
    var cacheEpoch by remember { mutableStateOf(0) }
    val stillBitmap = remember(asset?.id, asset?.sourcePath, asset?.isStillImage) {
        if (asset != null && asset.isStillImage && File(asset.sourcePath).exists()) {
            runCatching { BitmapFactory.decodeFile(asset.sourcePath) }.getOrNull()
        } else {
            null
        }
    }
    LaunchedEffect(clip.id, visStartTile, visEndTile, totalTiles, effectiveVideoPath, asset?.isStillImage) {
        if (trackKind == FfiTrackKind.VIDEO && asset != null && !asset.isStillImage && asset.kind == FfiMediaKind.VIDEO && effectiveVideoPath != null) {
            val startTs = clip.sourceInMs + ((visStartTile.toFloat() / totalTiles) * sourceSpanMs).roundToLong().toULong()
            val endTs = clip.sourceInMs + (((visEndTile + 1).toFloat() / totalTiles).coerceAtMost(1f) * sourceSpanMs).roundToLong().toULong()
            thumbnailCache.loadClipThumbnails(
                assetId = asset.id,
                sourcePath = effectiveVideoPath,
                sourceInMs = startTs,
                sourceOutMs = endTs.coerceAtLeast(startTs + 1uL),
                count = (visEndTile - visStartTile + 1).coerceIn(3, 6),
            )
            cacheEpoch += 1
        }
    }

    val containerBg = if (trackKind == FfiTrackKind.VIDEO) {
        CutlinePalette.SurfaceCard
    } else {
        Color(0xFF161D24)
    }
    val unselectedBorder = MaterialTheme.colorScheme.outlineVariant
    val selectedColor = if (isDragging) MaterialTheme.colorScheme.primary else CutlinePalette.AccentPrimary
    val clipShape = RoundedCornerShape(
        topStart = if (rawLeftPx >= 0f) CutlineRadius.Clip else 0.dp,
        bottomStart = if (rawLeftPx >= 0f) CutlineRadius.Clip else 0.dp,
        topEnd = if (rawRightPx <= viewportWidthPx) CutlineRadius.Clip else 0.dp,
        bottomEnd = if (rawRightPx <= viewportWidthPx) CutlineRadius.Clip else 0.dp,
    )

    Box(
        modifier = modifier
            .width(visWidthDp)
            .height(rowHeight)
            .graphicsLayer {
                if (isDragging) {
                    scaleX = 1.02f
                    scaleY = 1.04f
                    alpha = 0.92f
                }
            }
            .clip(clipShape)
            .background(containerBg)
            .clipToBounds(),
    ) {
        if (trackKind == FfiTrackKind.VIDEO && asset != null) {
            if (stillBitmap != null) {
                for (tileIdx in visStartTile..visEndTile) {
                    val tileXInVis = (rawLeftPx - visLeftPx) + tileIdx * tileWidthPx
                    Image(
                        bitmap = stillBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .offset { IntOffset(tileXInVis.roundToInt(), 0) }
                            .width(tileWidthDp)
                            .fillMaxHeight(),
                    )
                }
            } else {
                val cachedSamples = remember(cacheEpoch, clip.id, visStartTile, visEndTile, totalTiles) {
                    val startTs = clip.sourceInMs + ((visStartTile.toFloat() / totalTiles) * sourceSpanMs).roundToLong().toULong()
                    val endTs = clip.sourceInMs + (((visEndTile + 1).toFloat() / totalTiles).coerceAtMost(1f) * sourceSpanMs).roundToLong().toULong()
                    thumbnailCache.getCachedThumbnails(
                        asset.id,
                        startTs,
                        endTs.coerceAtLeast(startTs + 1uL),
                        count = (visEndTile - visStartTile + 1).coerceIn(3, 6),
                    )
                }

                for (tileIdx in visStartTile..visEndTile) {
                    val tileXInVis = (rawLeftPx - visLeftPx) + tileIdx * tileWidthPx
                    val sampleIdx = (tileIdx - visStartTile).coerceIn(0, (cachedSamples.size - 1).coerceAtLeast(0))
                    val bmp: Bitmap? = cachedSamples.getOrNull(sampleIdx)
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .offset { IntOffset(tileXInVis.roundToInt(), 0) }
                                .width(tileWidthDp)
                                .fillMaxHeight(),
                        )
                    }
                }
            }
        } else if (asset != null && asset.waveformPeaks.isNotEmpty()) {
            LockedWaveformCanvas(
                peaks = asset.waveformPeaks,
                assetDurationMs = asset.durationMs,
                sourceInMs = clip.sourceInMs,
                sourceOutMs = clip.sourceOutMs,
                rawLeftPx = rawLeftPx,
                rawWidthPx = rawWidthPx,
                visLeftPx = visLeftPx,
                waveColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.78f),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 4.dp),
            )
        }

        // Keyframe white diamonds along the bottom edge when selected
        if (isSelected && clip.keyframes.isNotEmpty() && rawWidthPx > 1f) {
            val clipDurMs = clip.timelineDurationMs.toLong().coerceAtLeast(1L)
            val uniqueTimesMs = remember(clip.keyframes) {
                clip.keyframes.flatMap { tr -> tr.points.map { it.timeMs.toLong() } }.distinct().sorted()
            }
            if (uniqueTimesMs.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val r = 3.8.dp.toPx()
                    val cy = size.height - 6.dp.toPx()
                    for (tMs in uniqueTimesMs) {
                        val frac = (tMs.toFloat() / clipDurMs.toFloat()).coerceIn(0f, 1f)
                        val cx = (rawLeftPx - visLeftPx) + frac * rawWidthPx
                        if (cx in -r..(size.width + r)) {
                            val dPath = Path().apply {
                                moveTo(cx, cy - r)
                                lineTo(cx + r, cy)
                                lineTo(cx, cy + r)
                                lineTo(cx - r, cy)
                                close()
                            }
                            drawPath(path = dPath, color = CutlinePalette.AccentPrimary)
                        }
                    }
                }
            }
        }

        // Unbroken outline / selection border anchored strictly to rawLeftPx..rawRightPx
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = if (isSelected || isDragging) 2.dp.toPx() else 1.dp.toPx()
            val halfStroke = strokePx / 2f
            val borderCol = if (isSelected || isDragging) selectedColor else unselectedBorder

            // Top & bottom continuous lines
            drawLine(
                color = borderCol,
                start = Offset(0f, halfStroke),
                end = Offset(size.width, halfStroke),
                strokeWidth = strokePx,
            )
            drawLine(
                color = borderCol,
                start = Offset(0f, size.height - halfStroke),
                end = Offset(size.width, size.height - halfStroke),
                strokeWidth = strokePx,
            )
            if (rawLeftPx >= 0f) {
                drawLine(
                    color = borderCol,
                    start = Offset(halfStroke, 0f),
                    end = Offset(halfStroke, size.height),
                    strokeWidth = strokePx,
                )
            }
            if (rawRightPx <= viewportWidthPx) {
                drawLine(
                    color = borderCol,
                    start = Offset(size.width - halfStroke, 0f),
                    end = Offset(size.width - halfStroke, size.height),
                    strokeWidth = strokePx,
                )
            }
        }

        // Compact shortened label top-left so thumbnails/waveforms remain visible
        if (visWidthPx > 36f) {
            val leftShift = if (isSelected && rawLeftPx >= 0f) TRIM_HANDLE_VISIBLE_WIDTH + 4.dp else 4.dp
            val rightShift = if (isSelected && rawRightPx <= viewportWidthPx) TRIM_HANDLE_VISIBLE_WIDTH + 4.dp else 4.dp
            val fallbackLabel = if (trackKind == FfiTrackKind.VIDEO) "Видео" else "Аудио"
            val shortLabel = remember(asset?.displayName, fallbackLabel) {
                TimelineMath.formatClipDisplayName(asset?.displayName, fallback = fallbackLabel)
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = leftShift, top = 4.dp, end = rightShift)
                    .background(CutlinePalette.ClipChipOverlay, RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Text(
                    text = shortLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                    color = CutlinePalette.TextPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val hasRampBadge = !clip.speedRamp.isNullOrEmpty()
            val hasSpeedBadge = hasRampBadge || abs(clip.speed - 1.0f) > 0.02f
            val hasRevBadge = clip.reversed
            val hasFxBadge = clip.effects.isNotEmpty()
            if (visWidthPx > 72f && (hasSpeedBadge || hasRevBadge || hasFxBadge)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 4.dp, end = rightShift),
                ) {
                    if (hasRevBadge) {
                        Box(
                            modifier = Modifier
                                .background(CutlinePalette.ClipChipOverlay, RoundedCornerShape(5.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "REV",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                                color = Color(0xFFFFB74D),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    if (hasSpeedBadge) {
                        val spdText = if (hasRampBadge) "RAMP" else String.format(Locale.US, "%.2gx", clip.speed)
                        Box(
                            modifier = Modifier
                                .background(CutlinePalette.ClipChipOverlay, RoundedCornerShape(5.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = spdText,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                                color = CutlinePalette.AccentPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    if (hasFxBadge) {
                        val enabledFx = clip.effects.count { it.enabled }
                        val fxLabel = if (clip.effects.size > 1) "FX · $enabledFx" else "FX"
                        Box(
                            modifier = Modifier
                                .background(CutlinePalette.ClipChipOverlay, RoundedCornerShape(5.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = fxLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                                color = if (enabledFx > 0) Color(0xFF7EC898) else CutlinePalette.TextSecondary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        if (timeJob is ClipTimeJobState.Processing) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(timeJob.progress.coerceIn(0.05f, 1f))
                    .height(3.dp)
                    .background(CutlinePalette.WorkAreaAccent),
            )
        }
    }
}

@Composable
private fun LockedWaveformCanvas(
    peaks: List<Float>,
    assetDurationMs: ULong,
    sourceInMs: ULong,
    sourceOutMs: ULong,
    rawLeftPx: Float,
    rawWidthPx: Float,
    visLeftPx: Float,
    waveColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        if (peaks.isEmpty() || assetDurationMs == 0uL || rawWidthPx <= 0f) return@Canvas
        val dur = assetDurationMs.toFloat().coerceAtLeast(1f)
        val srcStartFrac = (sourceInMs.toFloat() / dur).coerceIn(0f, 1f)
        val srcEndFrac = (sourceOutMs.toFloat() / dur).coerceIn(srcStartFrac, 1f)

        val stepPx = 3.dp.toPx()
        val strokeW = 1.8.dp.toPx()
        val midY = size.height / 2f

        val firstBarIdx = floor(((visLeftPx - rawLeftPx) / stepPx).coerceAtLeast(0f)).toInt()
        val lastBarIdx = floor(((visLeftPx + size.width - rawLeftPx) / stepPx).coerceAtLeast(0f)).toInt()

        for (barIdx in firstBarIdx..lastBarIdx) {
            val x = (rawLeftPx - visLeftPx) + barIdx * stepPx
            if (!x.isFinite() || x < 0f || x > size.width) continue
            val clipFrac = ((barIdx * stepPx) / rawWidthPx).coerceIn(0f, 1f)
            val assetFrac = srcStartFrac + (srcEndFrac - srcStartFrac) * clipFrac
            val peakIdx = (assetFrac * peaks.size).toInt().coerceIn(0, peaks.lastIndex)
            val rawPeak = peaks[peakIdx]
            val amp = if (rawPeak.isFinite()) rawPeak.coerceIn(0.05f, 1f) else 0.05f
            val halfH = amp * midY * 0.88f
            if (halfH.isFinite() && halfH >= 0f) {
                drawLine(
                    color = waveColor,
                    start = Offset(x, midY - halfH),
                    end = Offset(x, midY + halfH),
                    strokeWidth = strokeW,
                )
            }
        }
    }
}

@Composable
private fun TrimHandle(
    isLeft: Boolean,
    rowHeight: Dp,
    visibleWidthDp: Dp,
    visualOffsetX: Int,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .width(TRIM_HANDLE_TOUCH_WIDTH)
            .height(rowHeight),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .offset { IntOffset(visualOffsetX, 0) }
                .width(visibleWidthDp)
                .height(rowHeight)
                .background(
                    color = Color(0xFFECEFF4),
                    shape = if (isLeft) {
                        RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp)
                    } else {
                        RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp)
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(18.dp)
                    .background(Color(0xFF1A1D22), RoundedCornerShape(1.dp)),
            )
        }
    }
}

@Composable
private fun WorkAreaMarkerHandle(
    isStart: Boolean,
    prerenderReady: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = if (prerenderReady) Color(0xFF7EC898) else MaterialTheme.colorScheme.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .width(20.dp)
            .height(RULER_HEIGHT),
    ) {
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(16.dp)
                .background(
                    color = accent,
                    shape = if (isStart) {
                        RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp)
                    } else {
                        RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp)
                    },
                ),
        )
    }
}

@Composable
private fun RulerCanvas(
    playheadMs: Long,
    pxPerMs: Float,
    centerX: Float,
    beats: List<FfiBeatMarker>,
    workArea: FfiWorkArea?,
    prerenderReady: Boolean,
    activeSnapTimeMs: Long?,
    textMeasurer: TextMeasurer,
) {
    val tickColor = MaterialTheme.colorScheme.outline
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val beatColor = MaterialTheme.colorScheme.primary
    val workAreaColor = if (prerenderReady) {
        Color(0xFF7EC898).copy(alpha = 0.24f)
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    }
    val workAreaStroke = if (prerenderReady) Color(0xFF7EC898) else MaterialTheme.colorScheme.primary
    val labelStyle = TextStyle(fontSize = 10.sp, color = labelColor)

    Canvas(modifier = Modifier.fillMaxSize()) {
        if (!pxPerMs.isFinite() || pxPerMs <= 0f || size.width <= 0f) return@Canvas
        workArea?.let { area ->
            val leftX = TimelineMath.timeToX(area.startMs.toLong(), playheadMs, pxPerMs, centerX)
                .coerceIn(0f, size.width)
            val rightX = TimelineMath.timeToX(area.endMs.toLong(), playheadMs, pxPerMs, centerX)
                .coerceIn(0f, size.width)
            if (rightX > leftX) {
                drawRect(
                    color = workAreaColor,
                    topLeft = Offset(leftX, 0f),
                    size = Size(rightX - leftX, size.height),
                )
                drawLine(
                    color = workAreaStroke,
                    start = Offset(leftX, 1.dp.toPx()),
                    end = Offset(rightX, 1.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                )
            }
        }

        val visibleStartMs = ((playheadMs - (centerX / pxPerMs)).toLong()).coerceAtLeast(0L)
        val visibleEndMs = (playheadMs + ((size.width - centerX) / pxPerMs)).toLong().coerceAtLeast(visibleStartMs)

        val (minorStep, majorStep) = when {
            pxPerMs >= 0.25f -> 100L to 500L
            pxPerMs >= 0.11f -> 250L to 1000L
            pxPerMs >= 0.05f -> 500L to 2000L
            pxPerMs >= 0.02f -> 1000L to 5000L
            else -> 2000L to 10000L
        }

        val firstTick = (visibleStartMs / minorStep) * minorStep
        var t = firstTick
        var guardIterations = 0
        while (t <= visibleEndMs + minorStep && guardIterations < 500) {
            guardIterations += 1
            val x = centerX + (t - playheadMs) * pxPerMs
            if (x in -20f..(size.width + 20f)) {
                val isMajor = t % majorStep == 0L
                val tickH = if (isMajor) 10.dp.toPx() else 5.dp.toPx()
                drawLine(
                    color = tickColor,
                    start = Offset(x, size.height - tickH),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
                if (isMajor) {
                    val label = formatRulerTime(t)
                    val measured = textMeasurer.measure(label, style = labelStyle)
                    val centeredX = x - measured.size.width / 2f
                    if (centeredX + measured.size.width > 0f && centeredX < size.width) {
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(centeredX, 6.dp.toPx()),
                        )
                    }
                }
            }
            t += minorStep
        }

        val diamondRadius = 3.5.dp.toPx()
        val diamondY = size.height - 5.dp.toPx()
        beats.forEach { beat ->
            val beatMs = beat.timeMs.toLong()
            if (beatMs in (visibleStartMs - 100L)..(visibleEndMs + 100L)) {
                val x = centerX + (beatMs - playheadMs) * pxPerMs
                val isSnapped = activeSnapTimeMs == beatMs
                val alpha = if (isSnapped) 1f else (0.45f + 0.55f * beat.strength).coerceIn(0.35f, 1f)
                val r = if (isSnapped) diamondRadius * 1.35f else diamondRadius
                val path = Path().apply {
                    moveTo(x, diamondY - r)
                    lineTo(x + r, diamondY)
                    lineTo(x, diamondY + r)
                    lineTo(x - r, diamondY)
                    close()
                }
                drawPath(path = path, color = beatColor.copy(alpha = alpha))
            }
        }
    }
}

@Composable
private fun TimelineGuidesCanvas(
    playheadMs: Long,
    pxPerMs: Float,
    centerX: Float,
    beats: List<FfiBeatMarker>,
    activeSnapTimeMs: Long?,
    modifier: Modifier = Modifier,
) {
    val beatGuideColor = MaterialTheme.colorScheme.primary

    Canvas(modifier = modifier) {
        if (!pxPerMs.isFinite() || pxPerMs <= 0f || size.width <= 0f) return@Canvas
        val visibleStartMs = ((playheadMs - (centerX / pxPerMs)).toLong()).coerceAtLeast(0L)
        val visibleEndMs = (playheadMs + ((size.width - centerX) / pxPerMs)).toLong().coerceAtLeast(visibleStartMs)

        beats.forEach { beat ->
            val beatMs = beat.timeMs.toLong()
            if (beatMs in (visibleStartMs - 100L)..(visibleEndMs + 100L)) {
                val x = centerX + (beatMs - playheadMs) * pxPerMs
                val isSnapped = activeSnapTimeMs == beatMs
                val alpha = if (isSnapped) 0.9f else (0.10f + 0.20f * beat.strength).coerceIn(0.08f, 0.32f)
                drawLine(
                    color = beatGuideColor.copy(alpha = alpha),
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = if (isSnapped) 2.dp.toPx() else 1.dp.toPx(),
                )
            }
        }

        if (activeSnapTimeMs != null && beats.none { it.timeMs.toLong() == activeSnapTimeMs }) {
            val x = centerX + (activeSnapTimeMs - playheadMs) * pxPerMs
            drawLine(
                color = beatGuideColor.copy(alpha = 0.9f),
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 2.dp.toPx(),
            )
        }
    }
}

private fun hitTestClipAt(
    pos: Offset,
    tracks: List<FfiTrack>,
    trackBoundsPx: List<Pair<Float, Float>>,
    playheadMs: Long,
    pxPerMs: Float,
    centerX: Float,
): FfiTimelineClip? {
    tracks.forEachIndexed { idx, track ->
        val (top, bottom) = trackBoundsPx.getOrNull(idx) ?: return@forEachIndexed
        if (pos.y in top..bottom) {
            for (clip in track.clips) {
                val left = centerX + (clip.timelineStartMs.toLong() - playheadMs) * pxPerMs
                val width = (clip.timelineDurationMs.toLong() * pxPerMs).coerceAtLeast(2f)
                if (pos.x in left..(left + width)) {
                    return clip
                }
            }
        }
    }
    return null
}

private fun findCompatibleTrackAtY(
    tracks: List<FfiTrack>,
    trackCentersY: List<Float>,
    sourceKind: FfiTrackKind,
    yPx: Float,
): FfiTrack? {
    var bestTrack: FfiTrack? = null
    var bestDist = Float.MAX_VALUE
    tracks.forEachIndexed { idx, track ->
        if (track.kind == sourceKind) {
            val centerY = trackCentersY.getOrNull(idx) ?: return@forEachIndexed
            val dist = abs(yPx - centerY)
            if (dist < bestDist) {
                bestDist = dist
                bestTrack = track
            }
        }
    }
    return bestTrack
}

private fun formatRulerTime(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = safe / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val tenths = (safe % 1000L) / 100L
    return if (tenths == 0L) {
        String.format(Locale.US, "%d:%02d", mins, secs)
    } else {
        String.format(Locale.US, "%d:%02d.%d", mins, secs, tenths)
    }
}
