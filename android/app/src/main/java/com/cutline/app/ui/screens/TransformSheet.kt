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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RestartAlt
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
import com.cutline.app.effects.EffectChainBuilder
import com.cutline.app.ui.theme.CutlinePalette
import com.cutline.app.ui.theme.CutlineRadius
import uniffi.cutline_ffi.FfiClipTransform
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Compact docked transform & opacity inspector that keeps the video preview above
 * completely unobscured and interactive for live drag/pinch/rotate gestures.
 */
@Composable
fun TransformSheet(
    transform: FfiClipTransform,
    isPlayheadInsideClip: Boolean,
    onBeginDrag: () -> Unit,
    onTransformChange: (FfiClipTransform) -> Unit,
    onFinishDrag: () -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var dragStarted by remember { mutableStateOf(false) }
    val isIdentity = EffectChainBuilder.isIdentityTransform(transform)

    fun dispatchSliderChange(updated: FfiClipTransform) {
        if (!dragStarted) {
            dragStarted = true
            onBeginDrag()
        }
        onTransformChange(updated)
    }

    fun dispatchSliderFinish() {
        if (dragStarted) {
            dragStarted = false
            onFinishDrag()
        }
    }

    fun dispatchSingleReset(updated: FfiClipTransform) {
        onBeginDrag()
        onTransformChange(updated)
        onFinishDrag()
    }

    Surface(
        shape = CutlineRadius.SheetTopShape,
        color = CutlinePalette.SurfacePanel,
        border = BorderStroke(1.dp, CutlinePalette.BorderSubtle),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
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

            if (!isPlayheadInsideClip) {
                Text(
                    text = "Переместите курсор на этот клип, чтобы видеть изменения в превью.",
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
                    valueText = String.format(Locale.US, "%d%%", (transform.scale * 100f).roundToInt()),
                    value = transform.scale.coerceIn(0.1f, 4.0f),
                    defaultValue = 1.0f,
                    valueRange = 0.1f..4.0f,
                    onValueChange = { next ->
                        val q = (next * 100f).roundToInt() / 100f
                        dispatchSliderChange(transform.copy(scale = q.coerceIn(0.1f, 4.0f)))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = { dispatchSingleReset(transform.copy(scale = 1.0f)) },
                )

                TransformSliderRow(
                    label = "Поворот",
                    valueText = String.format(Locale.US, "%d°", transform.rotationDeg.roundToInt()),
                    value = transform.rotationDeg.coerceIn(-180f, 180f),
                    defaultValue = 0.0f,
                    valueRange = -180f..180f,
                    onValueChange = { next ->
                        dispatchSliderChange(transform.copy(rotationDeg = next.roundToInt().toFloat()))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = { dispatchSingleReset(transform.copy(rotationDeg = 0.0f)) },
                )

                TransformSliderRow(
                    label = "Позиция X",
                    valueText = String.format(Locale.US, "%+d%%", (transform.offsetX * 100f).roundToInt()),
                    value = transform.offsetX.coerceIn(-1f, 1f),
                    defaultValue = 0.0f,
                    valueRange = -1f..1f,
                    onValueChange = { next ->
                        val q = (next * 100f).roundToInt() / 100f
                        dispatchSliderChange(transform.copy(offsetX = q.coerceIn(-1f, 1f)))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = { dispatchSingleReset(transform.copy(offsetX = 0.0f)) },
                )

                TransformSliderRow(
                    label = "Позиция Y",
                    valueText = String.format(Locale.US, "%+d%%", (transform.offsetY * 100f).roundToInt()),
                    value = transform.offsetY.coerceIn(-1f, 1f),
                    defaultValue = 0.0f,
                    valueRange = -1f..1f,
                    onValueChange = { next ->
                        val q = (next * 100f).roundToInt() / 100f
                        dispatchSliderChange(transform.copy(offsetY = q.coerceIn(-1f, 1f)))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = { dispatchSingleReset(transform.copy(offsetY = 0.0f)) },
                )
            } else {
                TransformSliderRow(
                    label = "Прозрачность",
                    valueText = String.format(Locale.US, "%d%%", (transform.opacity * 100f).roundToInt()),
                    value = transform.opacity.coerceIn(0f, 1f),
                    defaultValue = 1.0f,
                    valueRange = 0f..1f,
                    onValueChange = { next ->
                        val q = (next * 100f).roundToInt() / 100f
                        dispatchSliderChange(transform.copy(opacity = q.coerceIn(0f, 1f)))
                    },
                    onValueChangeFinished = ::dispatchSliderFinish,
                    onReset = { dispatchSingleReset(transform.copy(opacity = 1.0f)) },
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    listOf(0.25f, 0.5f, 0.75f, 1.0f).forEach { preset ->
                        FilterChip(
                            selected = abs(transform.opacity - preset) < 0.02f,
                            onClick = { dispatchSingleReset(transform.copy(opacity = preset)) },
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
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    onReset: () -> Unit,
) {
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
