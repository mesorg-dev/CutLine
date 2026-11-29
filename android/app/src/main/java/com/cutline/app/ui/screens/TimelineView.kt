package com.cutline.app.ui.screens

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.cutline.app.media.ThumbnailCache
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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val TRACK_HEADER_WIDTH = 64.dp
private val RULER_HEIGHT = 32.dp
private val VIDEO_TRACK_HEIGHT = 64.dp
private val AUDIO_TRACK_HEIGHT = 54.dp
private val TRACK_SPACING = 6.dp
private val TRIM_HANDLE_TOUCH_WIDTH = 24.dp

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
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val viewConfig = LocalViewConfiguration.current
    val textMeasurer = rememberTextMeasurer()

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
        return (px12dp / currentPxPerMs).roundToLong().coerceIn(15L, 250L).toULong()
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
            val timelineAreaWidthPx = (constraints.maxWidth.toFloat() - headerWidthPx).coerceAtLeast(1f)
            val timelineCenterX = timelineAreaWidthPx / 2f
            val verticalScroll = rememberScrollState()

            Column(modifier = Modifier.fillMaxSize()) {
                // Top row: Corner spacer + Time Ruler & Beat Markers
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
                                    var moved = false
                                    onScrubStart()
                                    val startX = down.position.x
                                    val targetMs =
                                        (currentPlayhead + ((startX - timelineCenterX) / currentPxPerMs).roundToLong())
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
                            centerX = timelineCenterX,
                            beats = snapshot.activeBeats,
                            workArea = snapshot.workArea,
                            prerenderReady = prerenderReady,
                            activeSnapTimeMs = activeSnapTimeMs,
                            textMeasurer = textMeasurer,
                        )

                        // Draggable Work Area start/end edge markers on the Ruler
                        snapshot.workArea?.let { area ->
                            val startX = timelineCenterX + (area.startMs.toLong() - playheadMs) * pxPerMs
                            val endX = timelineCenterX + (area.endMs.toLong() - playheadMs) * pxPerMs
                            val markerHalfPx = with(density) { 10.dp.toPx() }

                            if (startX in -30f..(timelineAreaWidthPx + 30f)) {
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
                            if (endX in -30f..(timelineAreaWidthPx + 30f)) {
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

                // Track rows area (left sticky headers + right interactive timeline canvas)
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

                        // Right scrollable/zoomable tracks area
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
                                                if (abs(zoom - 1f) > 0.002f) {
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
                                                centerX = timelineCenterX,
                                            )
                                            if (hitClip == null) {
                                                onSelectClip(null)
                                            }
                                        }
                                    }
                                },
                        ) {
                            // Beat guide lines + snap guide across all tracks
                            TimelineGuidesCanvas(
                                playheadMs = playheadMs,
                                pxPerMs = pxPerMs,
                                centerX = timelineCenterX,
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
                                            .background(
                                                MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                                            ),
                                    ) {
                                        track.clips.forEach { clip ->
                                            val asset = assetsById[clip.assetId]
                                            val isSelected = clip.id == selectedClipId
                                            val isDragging = clip.id == draggingClipId

                                            val clipStartMs = clip.timelineStartMs.toLong()
                                            val clipDurMs = clip.timelineDurationMs.toLong()
                                            val rawLeftPx = timelineCenterX + (clipStartMs - playheadMs) * pxPerMs
                                            val rawWidthPx = (clipDurMs * pxPerMs).coerceAtLeast(2f)
                                            val rawRightPx = rawLeftPx + rawWidthPx

                                            // Skip clips completely outside the viewport; clamp wide clips to avoid parent width cap.
                                            if (rawRightPx >= -120f && rawLeftPx <= timelineAreaWidthPx + 120f) {
                                                val visLeftPx = rawLeftPx.coerceAtLeast(-120f)
                                                val visRightPx = rawRightPx.coerceAtMost(timelineAreaWidthPx + 120f)
                                                val visWidthPx = (visRightPx - visLeftPx).coerceAtLeast(2f)
                                                val visStartFrac = ((visLeftPx - rawLeftPx) / rawWidthPx).coerceIn(0f, 1f)
                                                val visEndFrac = ((visRightPx - rawLeftPx) / rawWidthPx).coerceIn(visStartFrac, 1f)
                                                val sourceSpan = (clip.sourceOutMs - clip.sourceInMs).toDouble()
                                                val visSourceInMs = clip.sourceInMs + (sourceSpan * visStartFrac).roundToLong().toULong()
                                                val visSourceOutMs = (clip.sourceInMs + (sourceSpan * visEndFrac).roundToLong().toULong())
                                                    .coerceIn(visSourceInMs + 1uL, clip.sourceOutMs.coerceAtLeast(visSourceInMs + 1uL))

                                                val clipRef by rememberUpdatedState(clip)
                                                val trackIndexRef by rememberUpdatedState(trackIndex)

                                                TimelineClipItem(
                                                    clip = clip,
                                                    asset = asset,
                                                    trackKind = track.kind,
                                                    isSelected = isSelected,
                                                    isDragging = isDragging,
                                                    useProxies = useProxies,
                                                    visWidthPx = visWidthPx,
                                                    visSourceInMs = visSourceInMs,
                                                    visSourceOutMs = visSourceOutMs,
                                                    rowHeight = rowHeight,
                                                    thumbnailCache = thumbnailCache,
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
                                                                        val nextSelection = if (currentSelectedClipId == clipRef.id) {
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

                                                if (isSelected) {
                                                    val handleHalfPx = with(density) {
                                                        (TRIM_HANDLE_TOUCH_WIDTH / 2).toPx()
                                                    }

                                                    if (rawLeftPx in -48f..(timelineAreaWidthPx + 48f)) {
                                                        TrimHandle(
                                                            isLeft = true,
                                                            rowHeight = rowHeight,
                                                            modifier = Modifier
                                                                .offset {
                                                                    IntOffset(
                                                                        (rawLeftPx - handleHalfPx).roundToInt(),
                                                                        0,
                                                                    )
                                                                }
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

                                                    if (rawRightPx in -48f..(timelineAreaWidthPx + 48f)) {
                                                        TrimHandle(
                                                            isLeft = false,
                                                            rowHeight = rowHeight,
                                                            modifier = Modifier
                                                                .offset {
                                                                    IntOffset(
                                                                        (rawRightPx - handleHalfPx).roundToInt(),
                                                                        0,
                                                                    )
                                                                }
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
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Fixed Center Playhead across ruler/tracks
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = TRACK_HEADER_WIDTH),
                    ) {
                        drawLine(
                            color = Color.White,
                            start = Offset(timelineCenterX, 0f),
                            end = Offset(timelineCenterX, size.height),
                            strokeWidth = 1.5.dp.toPx(),
                        )
                    }
                }
            }

            // Playhead cap on top of ruler
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(RULER_HEIGHT)
                    .padding(start = TRACK_HEADER_WIDTH),
            ) {
                val capHalf = 5.dp.toPx()
                val capHeight = 8.dp.toPx()
                val path = Path().apply {
                    moveTo(timelineCenterX - capHalf, 0f)
                    lineTo(timelineCenterX + capHalf, 0f)
                    lineTo(timelineCenterX + capHalf, capHeight * 0.55f)
                    lineTo(timelineCenterX, capHeight)
                    lineTo(timelineCenterX - capHalf, capHeight * 0.55f)
                    close()
                }
                drawPath(path = path, color = Color.White)
                drawLine(
                    color = Color.White,
                    start = Offset(timelineCenterX, capHeight),
                    end = Offset(timelineCenterX, size.height),
                    strokeWidth = 1.5.dp.toPx(),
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
        shape = RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp),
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
private fun TimelineClipItem(
    clip: FfiTimelineClip,
    asset: FfiMediaAsset?,
    trackKind: FfiTrackKind,
    isSelected: Boolean,
    isDragging: Boolean,
    useProxies: Boolean,
    visWidthPx: Float,
    visSourceInMs: ULong,
    visSourceOutMs: ULong,
    rowHeight: androidx.compose.ui.unit.Dp,
    thumbnailCache: ThumbnailCache,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val widthDp = with(density) { visWidthPx.toDp() }
    val shape = RoundedCornerShape(7.dp)

    val borderColor = when {
        isDragging -> MaterialTheme.colorScheme.primary
        isSelected -> Color(0xFFECEFF4)
        else -> MaterialTheme.colorScheme.outline
    }
    val borderWidth = if (isSelected || isDragging) 1.5.dp else 1.dp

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

    val thumbInMs = remember(visSourceInMs) { (visSourceInMs / 400uL) * 400uL }
    val thumbOutMs = remember(visSourceOutMs, thumbInMs) {
        ((visSourceOutMs + 399uL) / 400uL * 400uL).coerceAtLeast(thumbInMs + 1uL)
    }

    var thumbnails by remember(clip.id, thumbInMs, thumbOutMs, effectiveVideoPath) {
        mutableStateOf(
            if (trackKind == FfiTrackKind.VIDEO && asset != null) {
                thumbnailCache.getCachedThumbnails(
                    asset.id,
                    thumbInMs,
                    thumbOutMs,
                    count = 5,
                )
            } else {
                emptyList()
            },
        )
    }

    LaunchedEffect(clip.assetId, thumbInMs, thumbOutMs, effectiveVideoPath) {
        if (trackKind == FfiTrackKind.VIDEO && asset != null && asset.kind == FfiMediaKind.VIDEO && effectiveVideoPath != null) {
            thumbnails = thumbnailCache.loadClipThumbnails(
                assetId = asset.id,
                sourcePath = effectiveVideoPath,
                sourceInMs = thumbInMs,
                sourceOutMs = thumbOutMs,
                count = 5,
            )
        }
    }

    val containerBg = if (trackKind == FfiTrackKind.VIDEO) {
        Color(0xFF1D2229)
    } else {
        Color(0xFF192229)
    }

    Box(
        modifier = modifier
            .requiredWidth(widthDp)
            .height(rowHeight)
            .graphicsLayer {
                if (isDragging) {
                    scaleX = 1.02f
                    scaleY = 1.04f
                    alpha = 0.92f
                }
            }
            .clip(shape)
            .background(containerBg)
            .border(borderWidth, borderColor, shape),
    ) {
        if (trackKind == FfiTrackKind.VIDEO) {
            Row(modifier = Modifier.fillMaxSize()) {
                val slots = thumbnails.ifEmpty { listOf(null) }
                slots.forEach { bmp: Bitmap? ->
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(Color(0xFF20252C)),
                        )
                    }
                }
            }
        } else if (asset != null && asset.waveformPeaks.isNotEmpty()) {
            SlicedWaveformCanvas(
                peaks = asset.waveformPeaks,
                assetDurationMs = asset.durationMs,
                sourceInMs = visSourceInMs,
                sourceOutMs = visSourceOutMs,
                waveColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.78f),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 4.dp),
            )
        }

        // Compact label + speed badge
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp)
                .background(Color(0xB3101215), RoundedCornerShape(4.dp))
                .padding(horizontal = 5.dp, vertical = 2.dp),
        ) {
            Text(
                text = asset?.displayName ?: "Clip",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFECEDF0),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (abs(clip.speed - 1.0f) > 0.02f) {
                Text(
                    text = String.format(Locale.US, "%.2gx", clip.speed),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun SlicedWaveformCanvas(
    peaks: List<Float>,
    assetDurationMs: ULong,
    sourceInMs: ULong,
    sourceOutMs: ULong,
    waveColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        if (peaks.isEmpty() || assetDurationMs == 0uL) return@Canvas
        val dur = assetDurationMs.toFloat().coerceAtLeast(1f)
        val startFrac = (sourceInMs.toFloat() / dur).coerceIn(0f, 1f)
        val endFrac = (sourceOutMs.toFloat() / dur).coerceIn(startFrac, 1f)
        val startIdx = floor(startFrac * peaks.size).toInt().coerceIn(0, peaks.lastIndex)
        val endIdx = ceil(endFrac * peaks.size).toInt().coerceIn(startIdx + 1, peaks.size)
        val sliceCount = (endIdx - startIdx).coerceAtLeast(1)

        val midY = size.height / 2f
        val maxBars = (size.width / 2.5.dp.toPx()).toInt().coerceIn(8, 220)
        val step = size.width / maxBars
        val strokeW = (step * 0.55f).coerceIn(1.dp.toPx(), 2.5.dp.toPx())

        for (bar in 0 until maxBars) {
            val peakIdx = (startIdx + (bar.toFloat() / maxBars * sliceCount).toInt())
                .coerceIn(0, peaks.lastIndex)
            val amp = peaks[peakIdx].coerceIn(0.05f, 1f)
            val x = bar * step + step * 0.5f
            val halfH = amp * midY * 0.88f
            drawLine(
                color = waveColor,
                start = Offset(x, midY - halfH),
                end = Offset(x, midY + halfH),
                strokeWidth = strokeW,
            )
        }
    }
}

@Composable
private fun TrimHandle(
    isLeft: Boolean,
    rowHeight: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .width(TRIM_HANDLE_TOUCH_WIDTH)
            .height(rowHeight),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .width(10.dp)
                .height(rowHeight - 4.dp)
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
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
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
        workArea?.let { area ->
            val leftX = (centerX + (area.startMs.toLong() - playheadMs) * pxPerMs).coerceIn(0f, size.width)
            val rightX = (centerX + (area.endMs.toLong() - playheadMs) * pxPerMs).coerceIn(0f, size.width)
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
        val visibleEndMs = (playheadMs + ((size.width - centerX) / pxPerMs)).toLong().coerceAtLeast(0L)

        val (minorStep, majorStep) = when {
            pxPerMs >= 0.25f -> 100L to 500L
            pxPerMs >= 0.11f -> 250L to 1000L
            pxPerMs >= 0.05f -> 500L to 2000L
            pxPerMs >= 0.02f -> 1000L to 5000L
            else -> 2000L to 10000L
        }

        val firstTick = (visibleStartMs / minorStep) * minorStep
        var t = firstTick
        while (t <= visibleEndMs + minorStep) {
            val x = centerX + (t - playheadMs) * pxPerMs
            if (x in -20f..(size.width + 20f)) {
                val isMajor = t % majorStep == 0L
                val tickH = if (isMajor) 12.dp.toPx() else 6.dp.toPx()
                drawLine(
                    color = tickColor,
                    start = Offset(x, size.height - tickH),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
                if (isMajor) {
                    val label = formatRulerTime(t)
                    val measured = textMeasurer.measure(label, style = labelStyle)
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(x + 3.dp.toPx(), 4.dp.toPx()),
                    )
                }
            }
            t += minorStep
        }

        // Beat diamond markers along the ruler bottom edge
        val diamondRadius = 4.dp.toPx()
        val diamondY = size.height - 6.dp.toPx()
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
        val visibleStartMs = ((playheadMs - (centerX / pxPerMs)).toLong()).coerceAtLeast(0L)
        val visibleEndMs = (playheadMs + ((size.width - centerX) / pxPerMs)).toLong().coerceAtLeast(0L)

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
