package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.unit.dp
import com.cutline.app.effects.InstalledEffectPackage
import uniffi.cutline_ffi.FfiEffectKind
import uniffi.cutline_ffi.FfiTimelineClip
import java.util.Locale
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClipTransitionSheet(
    clip: FfiTimelineClip,
    installedPackages: List<InstalledEffectPackage>,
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
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp)
                .navigationBarsPadding(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Входной переход",
                    style = MaterialTheme.typography.titleLarge,
                )
                TextButton(
                    onClick = onOpenStore,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Icon(Icons.Outlined.Storefront, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Магазин")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = selectedTransitionId == null,
                    onClick = {
                        selectedTransitionId = null
                        onClearTransition()
                    },
                    label = { Text("Нет перехода") },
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
                        label = { Text(pkg.manifest.name) },
                    )
                }
            }

            if (availableTransitions.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(12.dp),
                    ) {
                        Text(
                            text = "Нет скачанных переходов. Скачайте готовые переходы (Белая вспышка, Зум-удар, Тряска и др.) в магазине.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = onOpenStore) {
                            Text("Открыть магазин переходов →")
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
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Длительность перехода",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f с", durationSec),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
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
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Готово")
                }
            }
        }
    }
}
