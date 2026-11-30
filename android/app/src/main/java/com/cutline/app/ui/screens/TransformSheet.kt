package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cutline.app.effects.EffectChainBuilder
import com.cutline.app.effects.toEvaluatorCurve
import com.cutline.app.ui.theme.CutlinePalette
import com.cutline.app.ui.theme.CutlineRadius
import com.cutline.app.ui.timeline.KeyframeEvaluator
import uniffi.cutline_ffi.FfiClipTransform
import uniffi.cutline_ffi.FfiEasingCurve
import uniffi.cutline_ffi.FfiKeyframe
import uniffi.cutline_ffi.FfiKeyframeTrack
import uniffi.cutline_ffi.FfiTimelineClip
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Compact docked transform & opacity inspector supporting live keyframes,
 * easing curve editing, and preview touch gestures without covering the video canvas.
 */
@Composable
fun TransformSheet(
    clip: FfiTimelineClip,
    transform: FfiClipTransform,
    localPlayheadMs: Long,
    isPlayheadInsideClip: Boolean,
    onBeginDrag: () -> Unit,
    onTransformChange: (FfiClipTransform) -> Unit,
    onFinishDrag: () -> Unit,
    onUpsertKeyframe: (property: String, localMs: Long, value: Float, easing: FfiEasingCurve, recordHistory: Boolean) -> Unit,
    onDeleteKeyframe: (property: String, localMs: Long) -> Unit,
    onJumpToLocalMs: (Long) -> Unit,
    onOpenCurveEditor: (property: String, label: String, keyframeIndex: Int, currentEasing: FfiEasingCurve) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var dragStarted by remember { mutableStateOf(false) }

    val tracksByProp = remember(clip.keyframes) {
        clip.keyframes.associateBy { it.property }
    }
    val allKeyframeTimes = remember(clip.keyframes) {
        clip.keyframes.flatMap { tr -> tr.points.map { it.timeMs.toLong() } }.distinct().sorted()
    }

    // Evaluate live keyframed values at localPlayheadMs when no gesture override is active
    fun evalProp(prop: String, baseVal: Float): Float {
        val pts = tracksByProp[prop]?.points ?: return baseVal
        if (pts.isEmpty()) return baseVal
        return KeyframeEvaluator.evaluateTrack(
            points = pts.map { KeyframeEvaluator.Point(it.timeMs.toLong(), it.value, it.easing.toEvaluatorCurve()) },
            localMs = localPlayheadMs,
            fallback = baseVal,
        )
    }

    val effectiveScale = evalProp(KeyframeEvaluator.PROP_SCALE, transform.scale).coerceIn(0.1f, 4f)
    val effectiveRot = evalProp(KeyframeEvaluator.PROP_ROTATION, transform.rotationDeg).coerceIn(-180f, 180f)
    val effectiveX = evalProp(KeyframeEvaluator.PROP_OFFSET_X, transform.offsetX).coerceIn(-1f, 1f)
    val effectiveY = evalProp(KeyframeEvaluator.PROP_OFFSET_Y, transform.offsetY).coerceIn(-1f, 1f)
    val effectiveOpacity = evalProp(KeyframeEvaluator.PROP_OPACITY, transform.opacity).coerceIn(0f, 1f)

    val isIdentity = EffectChainBuilder.isIdentityTransform(transform) &&
        clip.keyframes.none { it.property.startsWith("transform.") }

    fun dispatchPropertyChange(
        property: String,
        newValue: Float,
        updatedTransform: FfiClipTransform,
    ) {
        if (!dragStarted) {
            dragStarted = true
            onBeginDrag()
        }
        val pts = tracksByProp[property]?.points.orEmpty()
        if (pts.isNotEmpty() && isPlayheadInsideClip) {
            val evalPts = pts.map { KeyframeEvaluator.Point(it.timeMs.toLong(), it.value, it.easing.toEvaluatorCurve()) }
            val nearIdx = KeyframeEvaluator.findNearestPointIndex(evalPts, localPlayheadMs)
            val easing = nearIdx?.let { pts[it].easing } ?: FfiEasingCurve.Linear
            onUpsertKeyframe(property, localPlayheadMs, newValue, easing, false)
        } else {
            onTransformChange(updatedTransform)
        }
    }

    fun dispatchSliderFinish() {
        if (dragStarted) {
            dragStarted = false
            onFinishDrag()
        }
    }

    fun toggleKeyframe(property: String, currentValue: Float) {
        if (!isPlayheadInsideClip) return
        val pts = tracksByProp[property]?.points.orEmpty()
        val evalPts = pts.map { KeyframeEvaluator.Point(it.timeMs.toLong(), it.value, it.easing.toEvaluatorCurve()) }
        val nearIdx = KeyframeEvaluator.findNearestPointIndex(evalPts, localPlayheadMs)
        if (nearIdx != null) {
            onDeleteKeyframe(property, localPlayheadMs)
        } else {
            onUpsertKeyframe(property, localPlayheadMs, currentValue, FfiEasingCurve.EaseInOut, true)
        }
    }

    fun openCurveFor(property: String, label: String) {
        val pts = tracksByProp[property]?.points ?: return
        val evalPts = pts.map { KeyframeEvaluator.Point(it.timeMs.toLong(), it.value, it.easing.toEvaluatorCurve()) }
        val segIdx = KeyframeEvaluator.findSegmentStartIndex(evalPts, localPlayheadMs) ?: return
        onOpenCurveEditor(property, label, segIdx, pts[segIdx].easing)
    }

    fun resetSingleProperty(property: String, defaultValue: Float, resetTransform: FfiClipTransform) {
        onBeginDrag()
        val pts = tracksByProp[property]?.points.orEmpty()
        if (pts.isNotEmpty() && isPlayheadInsideClip) {
            onUpsertKeyframe(property, localPlayheadMs, defaultValue, FfiEasingCurve.Linear, false)
        } else {
            onTransformChange(resetTransform)
        }
        onFinishDrag()
    }

    Surface(
        shape = CutlineRadius.SheetTopShape,
        color = CutlinePalette.SurfacePanel,
        border = BorderStroke(1.dp, CutlinePalette.BorderSubtle),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 34.dp, height = 4.dp)
                    .background(CutlinePalette.BorderSubtle, RoundedCornerShape(2.dp)),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Трансформация",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(
                        onClick = onResetAll,
                        enabled = !isIdentity,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Сбросить всё",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Закрыть",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (allKeyframeTimes.isNotEmpty() || isPlayheadInsideClip) {
                KeyframeJumpBar(
                    allTimesMs = allKeyframeTimes,
                    localPlayheadMs = localPlayheadMs,
                    isPlayheadInsideClip = isPlayheadInsideClip,
                    onJumpToLocalMs = onJumpToLocalMs,
                )
            }

            if (!isPlayheadInsideClip) {
                Text(
                    text = "Переместите курсор на этот клип, чтобы видеть изменения и ставить ключи ◆.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val tabs = listOf("Позиция / Масштаб", "Прозрачность")
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, tabs.size),
                    ) {
                        Text(
                            text = label,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (selectedTab == 0) {
                TransformSliderRow(
                    label = "Масштаб",
                    valueText = String.format(Locale.US, "%d%%", (effectiveScale * 100f).roundToInt()),
                    value = effectiveScale,
                    defaultValue = 1.0f,
                    valueRange = 0.1f..4.0f,
                    track = tracksByProp[KeyframeEvaluator.PROP_SCALE],
                    localPlayheadMs = localPlayheadMs,
                    canKeyframe = isPlayheadInsideClip,
                    onValueChange = { next ->
                        val q = ((next * 100f).roundToInt() / 100f).coerceIn(0.1f, 4.0f)
                        dispatchPropertyChange(KeyframeEvaluator.PROP_SCALE, q, transform.copy(scale = q))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = { resetSingleProperty(KeyframeEvaluator.PROP_SCALE, 1f, transform.copy(scale = 1f)) },
                    onToggleKeyframe = { toggleKeyframe(KeyframeEvaluator.PROP_SCALE, effectiveScale) },
                    onOpenCurve = { openCurveFor(KeyframeEvaluator.PROP_SCALE, "Масштаб") },
                )

                TransformSliderRow(
                    label = "Поворот",
                    valueText = String.format(Locale.US, "%d°", effectiveRot.roundToInt()),
                    value = effectiveRot,
                    defaultValue = 0.0f,
                    valueRange = -180f..180f,
                    track = tracksByProp[KeyframeEvaluator.PROP_ROTATION],
                    localPlayheadMs = localPlayheadMs,
                    canKeyframe = isPlayheadInsideClip,
                    onValueChange = { next ->
                        val q = next.roundToInt().toFloat().coerceIn(-180f, 180f)
                        dispatchPropertyChange(KeyframeEvaluator.PROP_ROTATION, q, transform.copy(rotationDeg = q))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = {
                        resetSingleProperty(KeyframeEvaluator.PROP_ROTATION, 0f, transform.copy(rotationDeg = 0f))
                    },
                    onToggleKeyframe = { toggleKeyframe(KeyframeEvaluator.PROP_ROTATION, effectiveRot) },
                    onOpenCurve = { openCurveFor(KeyframeEvaluator.PROP_ROTATION, "Поворот") },
                )

                TransformSliderRow(
                    label = "Позиция X",
                    valueText = String.format(Locale.US, "%+d%%", (effectiveX * 100f).roundToInt()),
                    value = effectiveX,
                    defaultValue = 0.0f,
                    valueRange = -1f..1f,
                    track = tracksByProp[KeyframeEvaluator.PROP_OFFSET_X],
                    localPlayheadMs = localPlayheadMs,
                    canKeyframe = isPlayheadInsideClip,
                    onValueChange = { next ->
                        val q = ((next * 100f).roundToInt() / 100f).coerceIn(-1f, 1f)
                        dispatchPropertyChange(KeyframeEvaluator.PROP_OFFSET_X, q, transform.copy(offsetX = q))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = {
                        resetSingleProperty(KeyframeEvaluator.PROP_OFFSET_X, 0f, transform.copy(offsetX = 0f))
                    },
                    onToggleKeyframe = { toggleKeyframe(KeyframeEvaluator.PROP_OFFSET_X, effectiveX) },
                    onOpenCurve = { openCurveFor(KeyframeEvaluator.PROP_OFFSET_X, "Позиция X") },
                )

                TransformSliderRow(
                    label = "Позиция Y",
                    valueText = String.format(Locale.US, "%+d%%", (effectiveY * 100f).roundToInt()),
                    value = effectiveY,
                    defaultValue = 0.0f,
                    valueRange = -1f..1f,
                    track = tracksByProp[KeyframeEvaluator.PROP_OFFSET_Y],
                    localPlayheadMs = localPlayheadMs,
                    canKeyframe = isPlayheadInsideClip,
                    onValueChange = { next ->
                        val q = ((next * 100f).roundToInt() / 100f).coerceIn(-1f, 1f)
                        dispatchPropertyChange(KeyframeEvaluator.PROP_OFFSET_Y, q, transform.copy(offsetY = q))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = {
                        resetSingleProperty(KeyframeEvaluator.PROP_OFFSET_Y, 0f, transform.copy(offsetY = 0f))
                    },
                    onToggleKeyframe = { toggleKeyframe(KeyframeEvaluator.PROP_OFFSET_Y, effectiveY) },
                    onOpenCurve = { openCurveFor(KeyframeEvaluator.PROP_OFFSET_Y, "Позиция Y") },
                )
            } else {
                TransformSliderRow(
                    label = "Прозрачность",
                    valueText = String.format(Locale.US, "%d%%", (effectiveOpacity * 100f).roundToInt()),
                    value = effectiveOpacity,
                    defaultValue = 1.0f,
                    valueRange = 0f..1f,
                    track = tracksByProp[KeyframeEvaluator.PROP_OPACITY],
                    localPlayheadMs = localPlayheadMs,
                    canKeyframe = isPlayheadInsideClip,
                    onValueChange = { next ->
                        val q = ((next * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
                        dispatchPropertyChange(KeyframeEvaluator.PROP_OPACITY, q, transform.copy(opacity = q))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = {
                        resetSingleProperty(KeyframeEvaluator.PROP_OPACITY, 1f, transform.copy(opacity = 1f))
                    },
                    onToggleKeyframe = { toggleKeyframe(KeyframeEvaluator.PROP_OPACITY, effectiveOpacity) },
                    onOpenCurve = { openCurveFor(KeyframeEvaluator.PROP_OPACITY, "Прозрачность") },
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    listOf(0.25f, 0.5f, 0.75f, 1.0f).forEach { preset ->
                        FilterChip(
                            selected = abs(effectiveOpacity - preset) < 0.02f,
                            onClick = {
                                resetSingleProperty(
                                    KeyframeEvaluator.PROP_OPACITY,
                                    preset,
                                    transform.copy(opacity = preset),
                                )
                            },
                            label = {
                                Text(
                                    text = "${(preset * 100).roundToInt()}%",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun TransformSliderRow(
    label: String,
    valueText: String,
    value: Float,
    defaultValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    track: FfiKeyframeTrack?,
    localPlayheadMs: Long,
    canKeyframe: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    onReset: () -> Unit,
    onToggleKeyframe: () -> Unit,
    onOpenCurve: () -> Unit,
) {
    val evalPts = remember(track?.points) {
        track?.points?.map {
            KeyframeEvaluator.Point(it.timeMs.toLong(), it.value, it.easing.toEvaluatorCurve())
        }.orEmpty()
    }
    val hasKeyframeHere = remember(evalPts, localPlayheadMs) {
        KeyframeEvaluator.findNearestPointIndex(evalPts, localPlayheadMs) != null
    }
    val canOpenCurve = remember(evalPts, localPlayheadMs) {
        KeyframeEvaluator.findSegmentStartIndex(evalPts, localPlayheadMs) != null
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
                KeyframeInlineControls(
                    hasKeyframeHere = hasKeyframeHere,
                    hasAnyKeyframes = evalPts.isNotEmpty(),
                    canKeyframe = canKeyframe,
                    canOpenCurve = canOpenCurve,
                    onToggleKeyframe = onToggleKeyframe,
                    onOpenCurve = onOpenCurve,
                )
                if (abs(value - defaultValue) > 0.005f) {
                    IconButton(
                        onClick = onReset,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestartAlt,
                            contentDescription = "Сбросить $label",
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
        )
    }
}

@Composable
internal fun KeyframeJumpBar(
    allTimesMs: List<Long>,
    localPlayheadMs: Long,
    isPlayheadInsideClip: Boolean,
    onJumpToLocalMs: (Long) -> Unit,
) {
    val (prevMs, nextMs) = remember(allTimesMs, localPlayheadMs) {
        KeyframeEvaluator.findPrevNextTimes(allTimesMs, localPlayheadMs)
    }
    Surface(
        shape = RoundedCornerShape(CutlineRadius.Pill),
        color = CutlinePalette.SurfaceCard,
        border = BorderStroke(1.dp, CutlinePalette.BorderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            TextButton(
                onClick = { prevMs?.let(onJumpToLocalMs) },
                enabled = prevMs != null,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Icon(Icons.Outlined.ChevronLeft, contentDescription = "Пред. ключ", modifier = Modifier.size(16.dp))
                Text("◆", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
            }
            Text(
                text = if (isPlayheadInsideClip) {
                    "Ключи: ${allTimesMs.size} · ${String.format(Locale.US, "%.2fс", localPlayheadMs / 1000f)}"
                } else {
                    "Ключи: ${allTimesMs.size}"
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
            TextButton(
                onClick = { nextMs?.let(onJumpToLocalMs) },
                enabled = nextMs != null,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text("◆", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                Icon(Icons.Outlined.ChevronRight, contentDescription = "След. ключ", modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun KeyframeInlineControls(
    hasKeyframeHere: Boolean,
    hasAnyKeyframes: Boolean,
    canKeyframe: Boolean,
    canOpenCurve: Boolean,
    onToggleKeyframe: () -> Unit,
    onOpenCurve: () -> Unit,
) {
    if (canOpenCurve) {
        Surface(
            onClick = onOpenCurve,
            shape = RoundedCornerShape(6.dp),
            color = CutlinePalette.SurfaceRaised,
            border = BorderStroke(1.dp, CutlinePalette.WorkAreaAccent.copy(alpha = 0.7f)),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ShowChart,
                    contentDescription = "График",
                    tint = CutlinePalette.WorkAreaAccent,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "График",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = CutlinePalette.WorkAreaAccent,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }

    Surface(
        onClick = { if (canKeyframe) onToggleKeyframe() },
        shape = RoundedCornerShape(6.dp),
        color = if (hasKeyframeHere) CutlinePalette.AccentPrimary else CutlinePalette.SurfaceRaised,
        border = BorderStroke(
            width = 1.dp,
            color = when {
                hasKeyframeHere -> CutlinePalette.AccentPrimary
                hasAnyKeyframes -> CutlinePalette.WorkAreaAccent
                else -> CutlinePalette.BorderSubtle
            },
        ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = "◆",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = when {
                    hasKeyframeHere -> CutlinePalette.BgCanvas
                    !canKeyframe -> CutlinePalette.TextMuted
                    hasAnyKeyframes -> CutlinePalette.WorkAreaAccent
                    else -> CutlinePalette.TextPrimary
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
