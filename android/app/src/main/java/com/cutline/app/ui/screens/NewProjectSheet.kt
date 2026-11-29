package com.cutline.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import uniffi.cutline_ffi.FfiProxyConfig
import uniffi.cutline_ffi.FfiProxyQuality
import uniffi.cutline_ffi.FfiProxyResolution
import uniffi.cutline_ffi.ResolutionPresetInfo

private const val CUSTOM_PRESET_ID = "custom"
private val FPS_OPTIONS = listOf(24u, 30u, 60u)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewProjectSheet(
    presets: List<ResolutionPresetInfo>,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onCreateProject: (
        name: String,
        width: UInt,
        height: UInt,
        fps: UInt,
        proxy: FfiProxyConfig,
    ) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var projectName by remember { mutableStateOf("") }
    var selectedPresetId by remember(presets) {
        mutableStateOf(presets.firstOrNull()?.id ?: CUSTOM_PRESET_ID)
    }
    var customWidthText by remember { mutableStateOf("1080") }
    var customHeightText by remember { mutableStateOf("1920") }
    var selectedFps by remember { mutableStateOf(30u) }

    var proxyExpanded by remember { mutableStateOf(false) }
    var proxyEnabled by remember { mutableStateOf(true) }
    var proxyResolution by remember { mutableStateOf(FfiProxyResolution.P540) }
    var proxyQuality by remember { mutableStateOf(FfiProxyQuality.MEDIUM) }
    var localValidationError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Новый проект",
                style = MaterialTheme.typography.titleLarge,
            )

            OutlinedTextField(
                value = projectName,
                onValueChange = {
                    projectName = it
                    localValidationError = null
                },
                label = { Text("Название проекта") },
                placeholder = { Text("Например: Summer Reels") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Формат кадра",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    presets.forEach { preset ->
                        val chipLabel = if (preset.id == "vertical_720") {
                            "720p 9:16"
                        } else {
                            preset.aspectRatio
                        }
                        FilterChip(
                            selected = selectedPresetId == preset.id,
                            onClick = {
                                selectedPresetId = preset.id
                                localValidationError = null
                            },
                            label = { Text(chipLabel) },
                        )
                    }
                    FilterChip(
                        selected = selectedPresetId == CUSTOM_PRESET_ID,
                        onClick = {
                            selectedPresetId = CUSTOM_PRESET_ID
                            localValidationError = null
                        },
                        label = { Text("Свой") },
                    )
                }

                if (selectedPresetId == CUSTOM_PRESET_ID) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedTextField(
                            value = customWidthText,
                            onValueChange = {
                                customWidthText = it.filter(Char::isDigit)
                                localValidationError = null
                            },
                            label = { Text("Ширина") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = customHeightText,
                            onValueChange = {
                                customHeightText = it.filter(Char::isDigit)
                                localValidationError = null
                            },
                            label = { Text("Высота") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    val activePreset = presets.firstOrNull { it.id == selectedPresetId }
                    if (activePreset != null) {
                        Text(
                            text = "Разрешение: ${activePreset.width}×${activePreset.height} px",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Частота кадров (FPS)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    FPS_OPTIONS.forEachIndexed { index, fpsValue ->
                        SegmentedButton(
                            selected = selectedFps == fpsValue,
                            onClick = { selectedFps = fpsValue },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = FPS_OPTIONS.size,
                            ),
                        ) {
                            Text("$fpsValue FPS")
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { proxyExpanded = !proxyExpanded }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Column {
                            Text(
                                text = "Настройки прокси",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = formatProxyStatus(
                                    FfiProxyConfig(
                                        enabled = proxyEnabled,
                                        resolutionPreset = proxyResolution,
                                        fpsLimit = null,
                                        keyframeIntervalMs = 500u,
                                        quality = proxyQuality,
                                    ),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            imageVector = if (proxyExpanded) {
                                Icons.Outlined.ExpandLess
                            } else {
                                Icons.Outlined.ExpandMore
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    AnimatedVisibility(visible = proxyExpanded) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Использовать прокси",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Switch(
                                    checked = proxyEnabled,
                                    onCheckedChange = { proxyEnabled = it },
                                )
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "Разрешение прокси",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val resOptions = listOf(
                                    FfiProxyResolution.P360 to "360p",
                                    FfiProxyResolution.P540 to "540p",
                                    FfiProxyResolution.P720 to "720p",
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    resOptions.forEach { (preset, label) ->
                                        FilterChip(
                                            selected = proxyResolution == preset,
                                            enabled = proxyEnabled,
                                            onClick = { proxyResolution = preset },
                                            label = { Text(label) },
                                        )
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "Качество прокси",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val qualityOptions = listOf(
                                    FfiProxyQuality.LOW to "Low",
                                    FfiProxyQuality.MEDIUM to "Medium",
                                    FfiProxyQuality.HIGH to "High",
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    qualityOptions.forEach { (quality, label) ->
                                        FilterChip(
                                            selected = proxyQuality == quality,
                                            enabled = proxyEnabled,
                                            onClick = { proxyQuality = quality },
                                            label = { Text(label) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val displayedError = localValidationError ?: errorMessage
            if (displayedError != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = displayedError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }

            Button(
                onClick = {
                    val (width, height) = if (selectedPresetId == CUSTOM_PRESET_ID) {
                        val w = customWidthText.toUIntOrNull()
                        val h = customHeightText.toUIntOrNull()
                        if (w == null || h == null) {
                            localValidationError = "Укажите корректные числовые ширину и высоту."
                            return@Button
                        }
                        w to h
                    } else {
                        val preset = presets.firstOrNull { it.id == selectedPresetId }
                        if (preset == null) {
                            localValidationError = "Выберите пресет разрешения."
                            return@Button
                        }
                        preset.width to preset.height
                    }

                    onCreateProject(
                        projectName,
                        width,
                        height,
                        selectedFps,
                        FfiProxyConfig(
                            enabled = proxyEnabled,
                            resolutionPreset = proxyResolution,
                            fpsLimit = null,
                            keyframeIntervalMs = 500u,
                            quality = proxyQuality,
                        ),
                    )
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text("Создать")
            }
        }
    }
}
