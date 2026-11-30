package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cutline.app.ui.theme.CutlinePalette
import com.cutline.app.ui.theme.CutlineRadius
import com.cutline.app.ui.timeline.TimeCurveMath
import uniffi.cutline_ffi.FfiSpeedPoint
import uniffi.cutline_ffi.FfiSpeedPreset
import uniffi.cutline_ffi.FfiTimelineClip
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedSheet(
    clip: FfiTimelineClip,
    isVideoClip: Boolean,
    onApplyConstantSpeed: (Float) -> Unit,
    onApplySpeedRamp: (List<FfiSpeedPoint>?) -> Unit,
    onApplySpeedPreset: (FfiSpeedPreset) -> Unit,
    onToggleReversed: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember(clip.id) {
        mutableIntStateOf(if (!clip.speedRamp.isNullOrEmpty() && isVideoClip) 1 else 0)
    }
    var constantSpeed by remember(clip.id, clip.speed) {
        mutableFloatStateOf(clip.speed.coerceIn(0.25f, 4.0f))
    }
    var rampPoints by remember(clip.id, clip.speedRamp) {
        mutableStateOf(
            clip.speedRamp?.takeIf { it.size >= 2 } ?: TimeCurveMath.presetPoints(FfiSpeedPreset.MONTAGE),
        )
    }
    var selectedPointIdx by remember(clip.id) { mutableIntStateOf(0) }

    val sourceSpanMs = (clip.sourceOutMs - clip.sourceInMs).toLong().coerceAtLeast(1L)
    val previewDurationMs = remember(selectedTab, constantSpeed, rampPoints, sourceSpanMs) {
        if (selectedTab == 0) {
            TimeCurveMath.computeDurationMs(sourceSpanMs, constantSpeed, null)
        } else {
            TimeCurveMath.computeDurationMs(sourceSpanMs, 1.0f, rampPoints)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = CutlineRadius.SheetTopShape,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Скорость и время",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = String.format(Locale.US, "Длительность клипа: %.2f с", previewDurationMs / 1000.0),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = "Закрыть")
                }
            }

            if (isVideoClip) {
                Surface(
                    shape = RoundedCornerShape(CutlineRadius.Card),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, CutlinePalette.BorderSubtle),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Реверс (обратный ход)",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                            )
                            Text(
                                text = "Кэшируется в фоне перед воспроизведением",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Switch(
                            checked = clip.reversed,
                            onCheckedChange = onToggleReversed,
                        )
                    }
                }

                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) {
                        Text("Обычная", maxLines = 1, softWrap = false)
                    }
                    SegmentedButton(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) {
                        Text("Кривая (Велосити)", maxLines = 1, softWrap = false)
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (selectedTab == 0 || !isVideoClip) {
                Text(
                    text = String.format(Locale.US, "%.2fx", constantSpeed),
                    style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                )
                Slider(
                    value = constantSpeed,
                    onValueChange = { constantSpeed = (it * 20f).roundToInt() / 20f },
                    valueRange = 0.25f..4.0f,
                )
                val quickSpeeds = listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f, 4.0f)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    quickSpeeds.forEach { spd ->
                        FilterChip(
                            selected = abs(constantSpeed - spd) < 0.03f,
                            onClick = { constantSpeed = spd },
                            label = {
                                Text(
                                    text = "${spd}x",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                        )
                    }
                }
                Button(
                    onClick = {
                        onApplyConstantSpeed(constantSpeed)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(CutlineRadius.Pill),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Применить ${String.format(Locale.US, "%.2fx", constantSpeed)}")
                }
            } else {
                val presets = listOf(
                    FfiSpeedPreset.NORMAL to "Обычная",
                    FfiSpeedPreset.MONTAGE to "Montage",
                    FfiSpeedPreset.HERO to "Hero",
                    FfiSpeedPreset.BULLET to "Bullet",
                    FfiSpeedPreset.FLASH_IN to "Flash In",
                    FfiSpeedPreset.FLASH_OUT to "Flash Out",
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    presets.forEach { (preset, label) ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                if (preset == FfiSpeedPreset.NORMAL) {
                                    onApplySpeedPreset(FfiSpeedPreset.NORMAL)
                                    onDismiss()
                                } else {
                                    rampPoints = TimeCurveMath.presetPoints(preset)
                                    selectedPointIdx = 0
                                }
                            },
                            label = {
                                Text(
                                    text = label,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                        )
                    }
                }

                VelocityCurveCanvas(
                    points = rampPoints,
                    selectedIdx = selectedPointIdx.coerceIn(0, (rampPoints.size - 1).coerceAtLeast(0)),
                    onSelectPoint = { selectedPointIdx = it },
                    onPointsChange = { rampPoints = it },
                )

                val activePt = rampPoints.getOrNull(selectedPointIdx.coerceIn(0, (rampPoints.size - 1).coerceAtLeast(0)))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (activePt != null) {
                            String.format(
                                Locale.US,
                                "Точка #%d: %.2fx (%.0f%%)",
                                selectedPointIdx + 1,
                                activePt.speed,
                                activePt.sourceProgress * 100f,
                            )
                        } else {
                            ""
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (rampPoints.size < 8) {
                                    val idx = selectedPointIdx.coerceIn(0, rampPoints.size - 2)
                                    val a = rampPoints[idx]
                                    val b = rampPoints[idx + 1]
                                    val midP = (a.sourceProgress + b.sourceProgress) * 0.5f
                                    val midV = (a.speed + b.speed) * 0.5f
                                    val nextList = rampPoints.toMutableList()
                                    nextList.add(idx + 1, FfiSpeedPoint(midP, midV))
                                    rampPoints = nextList
                                    selectedPointIdx = idx + 1
                                }
                            },
                            enabled = rampPoints.size < 8,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Точка", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                val idx = selectedPointIdx
                                if (rampPoints.size > 2 && idx in 1 until (rampPoints.size - 1)) {
                                    val nextList = rampPoints.toMutableList()
                                    nextList.removeAt(idx)
                                    rampPoints = nextList
                                    selectedPointIdx = (idx - 1).coerceAtLeast(0)
                                }
                            },
                            enabled = rampPoints.size > 2 && selectedPointIdx in 1 until (rampPoints.size - 1),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Outlined.Remove, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Убрать", maxLines = 1, softWrap = false)
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(
                        onClick = {
                            onApplySpeedRamp(null)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Сброс 1.0x", maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = {
                            onApplySpeedRamp(rampPoints)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                        modifier = Modifier.weight(1.4f),
                    ) {
                        Text("Применить кривую", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun VelocityCurveCanvas(
    points: List<FfiSpeedPoint>,
    selectedIdx: Int,
    onSelectPoint: (Int) -> Unit,
    onPointsChange: (List<FfiSpeedPoint>) -> Unit,
) {
    val logMin = ln(TimeCurveMath.MIN_SPEED_RAMP.toDouble()).toFloat()
    val logMax = ln(TimeCurveMath.MAX_SPEED_RAMP.toDouble()).toFloat()
    fun speedToYNorm(speed: Float): Float {
        val logV = ln(speed.coerceIn(TimeCurveMath.MIN_SPEED_RAMP, TimeCurveMath.MAX_SPEED_RAMP).toDouble()).toFloat()
        return ((logV - logMin) / (logMax - logMin)).coerceIn(0f, 1f)
    }
    fun yNormToSpeed(yNorm: Float): Float {
        val logV = logMin + yNorm.coerceIn(0f, 1f) * (logMax - logMin)
        return kotlin.math.E.pow(logV.toDouble()).toFloat()
            .coerceIn(TimeCurveMath.MIN_SPEED_RAMP, TimeCurveMath.MAX_SPEED_RAMP)
    }

    var draggingIdx by remember { mutableIntStateOf(-1) }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(190.dp)
            .background(CutlinePalette.SurfaceCard, RoundedCornerShape(CutlineRadius.Card))
            .pointerInput(points) {
                detectTapGestures { pos ->
                    val pad = 20.dp.toPx()
                    val plotW = (size.width - pad * 2f).coerceAtLeast(1f)
                    val plotH = (size.height - pad * 2f).coerceAtLeast(1f)
                    var bestIdx = -1
                    var bestDist = Float.MAX_VALUE
                    points.forEachIndexed { idx, pt ->
                        val px = pad + pt.sourceProgress * plotW
                        val py = pad + (1f - speedToYNorm(pt.speed)) * plotH
                        val d = kotlin.math.hypot(pos.x - px, pos.y - py)
                        if (d < bestDist) {
                            bestDist = d
                            bestIdx = idx
                        }
                    }
                    if (bestIdx >= 0 && bestDist <= 38.dp.toPx()) {
                        onSelectPoint(bestIdx)
                    }
                }
            }
            .pointerInput(points) {
                detectDragGestures(
                    onDragStart = { pos ->
                        val pad = 20.dp.toPx()
                        val plotW = (size.width - pad * 2f).coerceAtLeast(1f)
                        val plotH = (size.height - pad * 2f).coerceAtLeast(1f)
                        var bestIdx = -1
                        var bestDist = Float.MAX_VALUE
                        points.forEachIndexed { idx, pt ->
                            val px = pad + pt.sourceProgress * plotW
                            val py = pad + (1f - speedToYNorm(pt.speed)) * plotH
                            val d = kotlin.math.hypot(pos.x - px, pos.y - py)
                            if (d < bestDist) {
                                bestDist = d
                                bestIdx = idx
                            }
                        }
                        if (bestIdx >= 0 && bestDist <= 42.dp.toPx()) {
                            draggingIdx = bestIdx
                            onSelectPoint(bestIdx)
                        } else {
                            draggingIdx = -1
                        }
                    },
                    onDrag = { change, _ ->
                        val idx = draggingIdx
                        if (idx !in points.indices) return@detectDragGestures
                        change.consume()
                        val pad = 20.dp.toPx()
                        val plotW = (size.width - pad * 2f).coerceAtLeast(1f)
                        val plotH = (size.height - pad * 2f).coerceAtLeast(1f)
                        val normX = ((change.position.x - pad) / plotW).coerceIn(0f, 1f)
                        val normY = (1f - (change.position.y - pad) / plotH).coerceIn(0f, 1f)
                        val newSpeed = (yNormToSpeed(normY) * 20f).roundToInt() / 20f
                        val newProgress = when (idx) {
                            0 -> 0f
                            points.lastIndex -> 1f
                            else -> {
                                val minP = points[idx - 1].sourceProgress + 0.04f
                                val maxP = points[idx + 1].sourceProgress - 0.04f
                                normX.coerceIn(minP, maxP.coerceAtLeast(minP))
                            }
                        }
                        val updated = points.toMutableList()
                        updated[idx] = FfiSpeedPoint(newProgress, newSpeed)
                        onPointsChange(updated)
                    },
                    onDragEnd = { draggingIdx = -1 },
                    onDragCancel = { draggingIdx = -1 },
                )
            },
    ) {
        val pad = 20.dp.toPx()
        val plotW = (size.width - pad * 2f).coerceAtLeast(1f)
        val plotH = (size.height - pad * 2f).coerceAtLeast(1f)
        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)

        // Horizontal speed reference lines
        val refSpeeds = listOf(0.25f, 0.5f, 1.0f, 2.0f, 4.0f, 8.0f)
        refSpeeds.forEach { spd ->
            val y = pad + (1f - speedToYNorm(spd)) * plotH
            val isUnit = abs(spd - 1.0f) < 0.01f
            drawLine(
                color = if (isUnit) CutlinePalette.TextSecondary.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.1f),
                start = Offset(pad, y),
                end = Offset(pad + plotW, y),
                strokeWidth = if (isUnit) 1.5.dp.toPx() else 1.dp.toPx(),
                pathEffect = if (isUnit) null else dash,
            )
        }

        if (points.size >= 2) {
            val linePath = Path()
            val fillPath = Path()
            val baseY = pad + (1f - speedToYNorm(1.0f)) * plotH
            points.forEachIndexed { idx, pt ->
                val x = pad + pt.sourceProgress * plotW
                val y = pad + (1f - speedToYNorm(pt.speed)) * plotH
                if (idx == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, baseY)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
                if (idx == points.lastIndex) {
                    fillPath.lineTo(x, baseY)
                    fillPath.close()
                }
            }
            drawPath(
                path = fillPath,
                color = CutlinePalette.WorkAreaAccent.copy(alpha = 0.16f),
            )
            drawPath(
                path = linePath,
                color = CutlinePalette.WorkAreaAccent,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        points.forEachIndexed { idx, pt ->
            val x = pad + pt.sourceProgress * plotW
            val y = pad + (1f - speedToYNorm(pt.speed)) * plotH
            val isSel = idx == selectedIdx
            drawCircle(
                color = if (isSel) CutlinePalette.AccentPrimary else CutlinePalette.WorkAreaAccent,
                radius = if (isSel) 9.dp.toPx() else 7.dp.toPx(),
                center = Offset(x, y),
            )
            drawCircle(
                color = CutlinePalette.BgCanvas,
                radius = if (isSel) 4.dp.toPx() else 3.dp.toPx(),
                center = Offset(x, y),
            )
        }
    }
}
