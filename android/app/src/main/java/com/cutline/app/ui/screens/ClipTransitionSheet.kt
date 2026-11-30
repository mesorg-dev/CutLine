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
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import uniffi.cutline_ffi.FfiEffectKind
import uniffi.cutline_ffi.FfiTimelineClip
import java.util.Locale
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipTransitionSheet(
    clip: FfiTimelineClip,
    installedPackages: List<InstalledEffectPackage>,
    title: String = "Входной переход",
    onApplyTransition: (transitionId: String, durationMs: ULong, params: Map<String, Float>) -> Unit,
    onClearTransition: () -> Unit,
    onOpenStore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val availableTransitions = remember(installedPackages) {
        installedPackages.filter { it.manifest.kind == FfiEffectKind.TRANSITION }
    }
    val packagesById = remember(availableTransitions) {
        availableTransitions.associateBy { it.manifest.id }
    }

    val maxAllowedSec = remember(clip.timelineDurationMs) {
        val halfSec = (clip.timelineDurationMs.toFloat() / 2000f)
        halfSec.coerceIn(0.1f, 1.0f)
    }

    var selectedTransitionId by remember(clip.id, clip.transitionIn?.transitionId) {
        mutableStateOf(clip.transitionIn?.transitionId)
    }
    var durationSec by remember(clip.id, clip.transitionIn?.durationMs) {
        val initSec = (clip.transitionIn?.durationMs?.toFloat() ?: 300f) / 1000f
        mutableFloatStateOf(initSec.coerceIn(0.1f, maxAllowedSec))
    }
    val paramValues = remember(clip.id, selectedTransitionId) {
        mutableStateMapOf<String, Float>().apply {
            val pkg = selectedTransitionId?.let { packagesById[it] }
            pkg?.manifest?.params?.forEach { spec ->
                val existing = if (clip.transitionIn?.transitionId == selectedTransitionId) {
                    clip.transitionIn?.params?.get(spec.key)
                } else {
                    null
                }
                put(spec.key, (existing ?: spec.defaultValue).coerceIn(spec.minValue, spec.maxValue))
            }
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
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpenStore,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Icon(Icons.Outlined.Storefront, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Магазин",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                FilterChip(
                    selected = selectedTransitionId == null,
                    onClick = {
                        selectedTransitionId = null
                        onClearTransition()
                    },
                    label = {
                        Text(
                            text = "Нет перехода",
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                )
                availableTransitions.forEach { pkg ->
                    FilterChip(
                        selected = selectedTransitionId == pkg.manifest.id,
                        onClick = {
                            selectedTransitionId = pkg.manifest.id
                            paramValues.clear()
                            pkg.manifest.params.forEach { spec ->
                                paramValues[spec.key] = spec.defaultValue
                            }
                            onApplyTransition(
                                pkg.manifest.id,
                                (durationSec * 1000f).roundToLong().coerceAtLeast(50L).toULong(),
                                paramValues.toMap(),
                            )
                        },
                        label = {
                            Text(
                                text = pkg.manifest.name,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            if (availableTransitions.isEmpty()) {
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
                            text = "Нет скачанных переходов. Загрузите набор переходов (Зум с размытием, Вращение, Глитч-удар и др.) в магазине.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FilledTonalButton(
                            onClick = onOpenStore,
                            shape = RoundedCornerShape(CutlineRadius.Pill),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Storefront, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Скачать переходы из магазина",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            val activePkg = selectedTransitionId?.let { packagesById[it] }
            if (selectedTransitionId != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Длительность перехода",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f с", durationSec),
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        listOf(0.15f, 0.25f, 0.4f, 0.6f, 1.0f).forEach { presetSec ->
                            val enabledPreset = presetSec <= maxAllowedSec + 0.01f
                            val effectiveSec = presetSec.coerceIn(0.1f, maxAllowedSec)
                            val selectedPreset = kotlin.math.abs(durationSec - effectiveSec) < 0.02f && enabledPreset
                            FilterChip(
                                selected = selectedPreset,
                                enabled = enabledPreset,
                                onClick = {
                                    durationSec = effectiveSec
                                    selectedTransitionId?.let { tid ->
                                        onApplyTransition(
                                            tid,
                                            (effectiveSec * 1000f).roundToLong().coerceAtLeast(50L).toULong(),
                                            paramValues.toMap(),
                                        )
                                    }
                                },
                                label = {
                                    Text(
                                        text = if (presetSec == 1.0f) "1.0s" else "${presetSec}s",
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                },
                            )
                        }
                    }
                    Slider(
                        value = durationSec.coerceIn(0.1f, maxAllowedSec),
                        onValueChange = { next ->
                            durationSec = quantizeStep(next, 0.1f, maxAllowedSec, 0.05f)
                        },
                        onValueChangeFinished = {
                            selectedTransitionId?.let { tid ->
                                onApplyTransition(
                                    tid,
                                    (durationSec * 1000f).roundToLong().coerceAtLeast(50L).toULong(),
                                    paramValues.toMap(),
                                )
                            }
                        },
                        valueRange = 0.1f..maxAllowedSec.coerceAtLeast(0.15f),
                    )
                }

                if (activePkg != null && activePkg.manifest.params.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Параметры перехода",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                        TextButton(
                            onClick = {
                                activePkg.manifest.params.forEach { spec ->
                                    paramValues[spec.key] = spec.defaultValue
                                }
                                onApplyTransition(
                                    activePkg.manifest.id,
                                    (durationSec * 1000f).roundToLong().coerceAtLeast(50L).toULong(),
                                    paramValues.toMap(),
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Сбросить параметры",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    activePkg.manifest.params.forEach { spec ->
                        val valNow = (paramValues[spec.key] ?: spec.defaultValue)
                            .coerceIn(spec.minValue, spec.maxValue)
                        EffectParamSliderRow(
                            spec = spec,
                            value = valNow,
                            enabled = true,
                            onValueChange = { nextVal ->
                                paramValues[spec.key] = nextVal
                            },
                            onValueChangeFinished = {
                                onApplyTransition(
                                    activePkg.manifest.id,
                                    (durationSec * 1000f).roundToLong().coerceAtLeast(50L).toULong(),
                                    paramValues.toMap(),
                                )
                            },
                            onReset = {
                                paramValues[spec.key] = spec.defaultValue
                                onApplyTransition(
                                    activePkg.manifest.id,
                                    (durationSec * 1000f).roundToLong().coerceAtLeast(50L).toULong(),
                                    paramValues.toMap(),
                                )
                            },
                        )
                    }
                }

                Button(
                    onClick = {
                        selectedTransitionId?.let { tid ->
                            onApplyTransition(
                                tid,
                                (durationSec * 1000f).roundToLong().coerceAtLeast(50L).toULong(),
                                paramValues.toMap(),
                            )
                        }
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
}
