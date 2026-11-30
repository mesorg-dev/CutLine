package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.cutline.app.ui.theme.CutlinePalette
import com.cutline.app.ui.theme.CutlineRadius
import com.cutline.app.ui.timeline.KeyframeEvaluator
import uniffi.cutline_ffi.FfiEasingCurve
import java.util.Locale
import kotlin.math.abs

private data class CurvePresetItem(
    val label: String,
    val curve: FfiEasingCurve,
    val p1x: Float,
    val p1y: Float,
    val p2x: Float,
    val p2y: Float,
)

private val CURVE_PRESETS = listOf(
    CurvePresetItem("Линейный", FfiEasingCurve.Linear, 0.25f, 0.25f, 0.75f, 0.75f),
    CurvePresetItem("Ease Out", FfiEasingCurve.EaseOut, 0.0f, 0.0f, 0.58f, 1.0f),
    CurvePresetItem("Ease In", FfiEasingCurve.EaseIn, 0.42f, 0.0f, 1.0f, 1.0f),
    CurvePresetItem("Ease In-Out", FfiEasingCurve.EaseInOut, 0.42f, 0.0f, 0.58f, 1.0f),
    CurvePresetItem("Expo Out", FfiEasingCurve.EaseOutExpo, 0.16f, 1.0f, 0.30f, 1.0f),
    CurvePresetItem("Expo In", FfiEasingCurve.EaseInExpo, 0.70f, 0.0f, 0.84f, 0.0f),
    CurvePresetItem("Overshoot", FfiEasingCurve.Overshoot, 0.34f, 1.56f, 0.64f, 1.0f),
)

private fun initialControlPoints(curve: FfiEasingCurve): FloatArray = when (curve) {
    FfiEasingCurve.Linear -> floatArrayOf(0.25f, 0.25f, 0.75f, 0.75f)
    FfiEasingCurve.EaseIn -> floatArrayOf(0.42f, 0f, 1f, 1f)
    FfiEasingCurve.EaseOut -> floatArrayOf(0f, 0f, 0.58f, 1f)
    FfiEasingCurve.EaseInOut -> floatArrayOf(0.42f, 0f, 0.58f, 1f)
    FfiEasingCurve.EaseOutExpo -> floatArrayOf(0.16f, 1f, 0.3f, 1f)
    FfiEasingCurve.EaseInExpo -> floatArrayOf(0.7f, 0f, 0.84f, 0f)
    FfiEasingCurve.Overshoot -> floatArrayOf(0.34f, 1.56f, 0.64f, 1f)
    is FfiEasingCurve.CubicBezier -> floatArrayOf(
        curve.x1.coerceIn(0f, 1f),
        curve.y1.coerceIn(-0.6f, 1.8f),
        curve.x2.coerceIn(0f, 1f),
        curve.y2.coerceIn(-0.6f, 1.8f),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurveEditorSheet(
    propertyLabel: String,
    initialCurve: FfiEasingCurve,
    onSelectCurve: (FfiEasingCurve) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val initPts = remember(initialCurve) { initialControlPoints(initialCurve) }

    var activeCurve by remember(initialCurve) { mutableStateOf(initialCurve) }
    var x1 by remember(initialCurve) { mutableFloatStateOf(initPts[0]) }
    var y1 by remember(initialCurve) { mutableFloatStateOf(initPts[1]) }
    var x2 by remember(initialCurve) { mutableFloatStateOf(initPts[2]) }
    var y2 by remember(initialCurve) { mutableFloatStateOf(initPts[3]) }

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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "График · $propertyLabel",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = String.format(Locale.US, "(%.2f, %.2f) (%.2f, %.2f)", x1, y1, x2, y2),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            // Presets row
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                CURVE_PRESETS.forEach { preset ->
                    val isSelected = activeCurve == preset.curve
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            activeCurve = preset.curve
                            x1 = preset.p1x
                            y1 = preset.p1y
                            x2 = preset.p2x
                            y2 = preset.p2y
                            onSelectCurve(preset.curve)
                        },
                        label = {
                            Text(
                                text = preset.label,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                    )
                }
            }

            // Interactive Cubic-Bezier graph with overshoot margin (-0.4 .. +1.4)
            Surface(
                shape = RoundedCornerShape(CutlineRadius.Card),
                color = CutlinePalette.BgCanvas,
                border = BorderStroke(1.dp, CutlinePalette.BorderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
            ) {
                var draggingHandle by remember { mutableStateOf(0) } // 1 = P1, 2 = P2

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .padding(18.dp)
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { startPos ->
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val yMin = -0.35f
                                    val ySpan = 1.7f
                                    val p1px = Offset(x1 * w, h * (1f - (y1 - yMin) / ySpan))
                                    val p2px = Offset(x2 * w, h * (1f - (y2 - yMin) / ySpan))
                                    val d1 = (startPos - p1px).getDistance()
                                    val d2 = (startPos - p2px).getDistance()
                                    draggingHandle = if (d1 <= d2) 1 else 2
                                },
                                onDrag = { change, drag ->
                                    change.consume()
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val ySpan = 1.7f
                                    if (draggingHandle == 1) {
                                        x1 = (x1 + drag.x / w).coerceIn(0f, 1f)
                                        y1 = (y1 - (drag.y / h) * ySpan).coerceIn(-0.4f, 1.55f)
                                    } else if (draggingHandle == 2) {
                                        x2 = (x2 + drag.x / w).coerceIn(0f, 1f)
                                        y2 = (y2 - (drag.y / h) * ySpan).coerceIn(-0.4f, 1.55f)
                                    }
                                    val custom = FfiEasingCurve.CubicBezier(x1, y1, x2, y2)
                                    activeCurve = custom
                                },
                                onDragEnd = {
                                    draggingHandle = 0
                                    onSelectCurve(FfiEasingCurve.CubicBezier(x1, y1, x2, y2))
                                },
                                onDragCancel = {
                                    draggingHandle = 0
                                },
                            )
                        },
                ) {
                    val w = size.width
                    val h = size.height
                    val yMin = -0.35f
                    val ySpan = 1.7f

                    fun mapPt(nx: Float, ny: Float): Offset =
                        Offset(nx * w, h * (1f - (ny - yMin) / ySpan))

                    // Grid lines at X = 0, 0.25, 0.5, 0.75, 1.0 and Y = 0, 0.5, 1.0
                    val gridCol = CutlinePalette.BorderSubtle.copy(alpha = 0.7f)
                    for (step in 0..4) {
                        val gx = (step / 4f) * w
                        drawLine(gridCol, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1.dp.toPx())
                    }
                    listOf(0f, 0.5f, 1f).forEach { gyNorm ->
                        val gy = mapPt(0f, gyNorm).y
                        drawLine(gridCol, Offset(0f, gy), Offset(w, gy), strokeWidth = 1.dp.toPx())
                    }

                    val p0 = mapPt(0f, 0f)
                    val p3 = mapPt(1f, 1f)
                    val p1 = mapPt(x1, y1)
                    val p2 = mapPt(x2, y2)

                    // Reference diagonal
                    drawLine(
                        color = CutlinePalette.TextMuted.copy(alpha = 0.5f),
                        start = p0,
                        end = p3,
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
                    )

                    // Tangent lines
                    val handleLineColor = CutlinePalette.WorkAreaAccent.copy(alpha = 0.75f)
                    drawLine(handleLineColor, p0, p1, strokeWidth = 1.5.dp.toPx())
                    drawLine(handleLineColor, p3, p2, strokeWidth = 1.5.dp.toPx())

                    // Evaluated curve polyline (handles both Expo and CubicBezier accurately)
                    val curveSpec = when (val c = activeCurve) {
                        FfiEasingCurve.Linear -> KeyframeEvaluator.Curve.Linear
                        FfiEasingCurve.EaseIn -> KeyframeEvaluator.Curve.EaseIn
                        FfiEasingCurve.EaseOut -> KeyframeEvaluator.Curve.EaseOut
                        FfiEasingCurve.EaseInOut -> KeyframeEvaluator.Curve.EaseInOut
                        FfiEasingCurve.EaseOutExpo -> KeyframeEvaluator.Curve.EaseOutExpo
                        FfiEasingCurve.EaseInExpo -> KeyframeEvaluator.Curve.EaseInExpo
                        FfiEasingCurve.Overshoot -> KeyframeEvaluator.Curve.Overshoot
                        is FfiEasingCurve.CubicBezier -> KeyframeEvaluator.Curve.CubicBezier(
                            c.x1,
                            c.y1,
                            c.x2,
                            c.y2,
                        )
                    }
                    val path = Path()
                    val samples = 48
                    for (i in 0..samples) {
                        val t = i / samples.toFloat()
                        val v = KeyframeEvaluator.evaluateCurve(curveSpec, t)
                        val pt = mapPt(t, v)
                        if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                    }
                    drawPath(
                        path = path,
                        color = CutlinePalette.AccentPrimary,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                    )

                    // Anchors (0,0) and (1,1)
                    drawCircle(CutlinePalette.TextSecondary, radius = 4.dp.toPx(), center = p0)
                    drawCircle(CutlinePalette.TextSecondary, radius = 4.dp.toPx(), center = p3)

                    // Draggable Bezier handles
                    val p1Color = if (draggingHandle == 1) Color(0xFFFFFFFF) else CutlinePalette.WorkAreaAccent
                    val p2Color = if (draggingHandle == 2) Color(0xFFFFFFFF) else Color(0xFF7EC898)
                    drawCircle(p1Color, radius = 9.dp.toPx(), center = p1)
                    drawCircle(CutlinePalette.BgCanvas, radius = 4.dp.toPx(), center = p1)
                    drawCircle(p2Color, radius = 9.dp.toPx(), center = p2)
                    drawCircle(CutlinePalette.BgCanvas, radius = 4.dp.toPx(), center = p2)
                }
            }

            Button(
                onClick = {
                    val finalCurve = if (
                        activeCurve is FfiEasingCurve.CubicBezier ||
                        abs(x1 - initialControlPoints(activeCurve)[0]) > 0.005f
                    ) {
                        FfiEasingCurve.CubicBezier(x1, y1, x2, y2)
                    } else {
                        activeCurve
                    }
                    onSelectCurve(finalCurve)
                    onDismiss()
                },
                shape = RoundedCornerShape(CutlineRadius.Pill),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Готово",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
