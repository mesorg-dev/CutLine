package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cutline.app.effects.InstalledEffectPackage
import com.cutline.app.ui.theme.CutlineRadius
import uniffi.cutline_ffi.FfiEffectInstance
import uniffi.cutline_ffi.FfiEffectKind
import uniffi.cutline_ffi.FfiEffectParamSpec
import uniffi.cutline_ffi.FfiTimelineClip
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipEffectsSheet(
    clip: FfiTimelineClip,
    installedPackages: List<InstalledEffectPackage>,
    onAddEffect: (effectId: String, defaultParams: Map<String, Float>) -> Unit,
    onToggleEffect: (instanceId: String) -> Unit,
    onRemoveEffect: (instanceId: String) -> Unit,
    onBeginParamDrag: () -> Unit,
    onChangeParam: (effectId: String, instanceId: String, key: String, value: Float, allParams: Map<String, Float>) -> Unit,
    onFinishParamDrag: () -> Unit,
    onOpenStore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val packagesById = remember(installedPackages) { installedPackages.associateBy { it.manifest.id } }
    val availableEffects = remember(installedPackages) {
        installedPackages.filter { it.manifest.kind == FfiEffectKind.EFFECT }
    }
    var showAddPicker by remember { mutableStateOf(clip.effects.isEmpty()) }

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
                Text(
                    text = "Эффекты клипа (${clip.effects.size})",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onOpenStore) {
                        Icon(Icons.Outlined.Storefront, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Магазин",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    FilledTonalButton(
                        onClick = { showAddPicker = !showAddPicker },
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = " Добавить",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            if (showAddPicker) {
                Surface(
                    shape = RoundedCornerShape(CutlineRadius.Card),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(12.dp),
                    ) {
                        Text(
                            text = "Доступные эффекты",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (availableEffects.isEmpty()) {
                            Text(
                                text = "Нет скачанных эффектов. Нажмите «Магазин», чтобы загрузить нужные пакеты.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                availableEffects.forEach { pkg ->
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            val defaults = pkg.manifest.params.associate {
                                                it.key to it.defaultValue
                                            }
                                            onAddEffect(pkg.manifest.id, defaults)
                                            showAddPicker = false
                                        },
                                        label = {
                                            Text(
                                                text = "+ ${pkg.manifest.name}",
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = onOpenStore,
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Скачать ещё в магазине →",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            if (clip.effects.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(CutlineRadius.Card),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "На этом клипе пока нет эффектов.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    clip.effects.forEach { instance ->
                        AppliedEffectCard(
                            instance = instance,
                            pkg = packagesById[instance.effectId],
                            onToggle = { onToggleEffect(instance.id) },
                            onRemove = { onRemoveEffect(instance.id) },
                            onBeginDrag = onBeginParamDrag,
                            onParamChange = { key, value, updatedMap ->
                                onChangeParam(instance.effectId, instance.id, key, value, updatedMap)
                            },
                            onFinishDrag = onFinishParamDrag,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppliedEffectCard(
    instance: FfiEffectInstance,
    pkg: InstalledEffectPackage?,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
    onBeginDrag: () -> Unit,
    onParamChange: (key: String, value: Float, updatedMap: Map<String, Float>) -> Unit,
    onFinishDrag: () -> Unit,
) {
    var dragStarted by remember(instance.id) { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(CutlineRadius.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pkg?.manifest?.name ?: instance.effectId,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (pkg == null) {
                        Text(
                            text = "Пакет не установлен локально — скачайте в магазине",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Switch(
                        checked = instance.enabled,
                        onCheckedChange = { onToggle() },
                    )
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Удалить эффект",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (pkg != null && pkg.manifest.params.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                pkg.manifest.params.forEach { spec ->
                    val currentValue = (instance.params[spec.key] ?: spec.defaultValue)
                        .coerceIn(spec.minValue, spec.maxValue)
                    EffectParamSliderRow(
                        spec = spec,
                        value = currentValue,
                        enabled = instance.enabled,
                        onValueChange = { nextVal ->
                            if (!dragStarted) {
                                dragStarted = true
                                onBeginDrag()
                            }
                            val updatedMap = instance.params.toMutableMap().apply {
                                put(spec.key, nextVal)
                            }
                            onParamChange(spec.key, nextVal, updatedMap)
                        },
                        onValueChangeFinished = {
                            dragStarted = false
                            onFinishDrag()
                        },
                        onReset = {
                            onBeginDrag()
                            val updatedMap = instance.params.toMutableMap().apply {
                                put(spec.key, spec.defaultValue)
                            }
                            onParamChange(spec.key, spec.defaultValue, updatedMap)
                            onFinishDrag()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun EffectParamSliderRow(
    spec: FfiEffectParamSpec,
    value: Float,
    enabled: Boolean,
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
                text = spec.label,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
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
                    text = formatParamValue(value, spec.step),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
                if (abs(value - spec.defaultValue) > spec.step * 0.25f) {
                    IconButton(
                        onClick = onReset,
                        enabled = enabled,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestartAlt,
                            contentDescription = "Сбросить параметр",
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
        Slider(
            value = value.coerceIn(spec.minValue, spec.maxValue),
            enabled = enabled,
            onValueChange = { raw ->
                val stepped = quantizeStep(raw, spec.minValue, spec.maxValue, spec.step)
                onValueChange(stepped)
            },
            onValueChangeFinished = onValueChangeFinished,
            valueRange = spec.minValue..spec.maxValue,
        )
    }
}

internal fun quantizeStep(raw: Float, minVal: Float, maxVal: Float, step: Float): Float {
    val safeStep = if (step.isFinite() && step > 0f) step else 0.01f
    val steps = ((raw - minVal) / safeStep).roundToInt()
    return (minVal + steps * safeStep).coerceIn(minVal, maxVal)
}

internal fun formatParamValue(value: Float, step: Float): String {
    return when {
        step >= 1.0f -> String.format(Locale.US, "%.0f", value)
        step >= 0.05f -> String.format(Locale.US, "%.2f", value)
        else -> String.format(Locale.US, "%.3f", value)
    }
}
