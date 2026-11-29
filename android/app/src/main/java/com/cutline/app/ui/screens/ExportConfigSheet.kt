package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import uniffi.cutline_ffi.FfiExportConfig
import uniffi.cutline_ffi.FfiExportFormat
import uniffi.cutline_ffi.FfiProjectMeta
import uniffi.cutline_ffi.FfiVideoCodec
import uniffi.cutline_ffi.calcRecommendedBitrate
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportConfigSheet(
    meta: FfiProjectMeta,
    initialConfig: FfiExportConfig,
    onApplyConfig: (FfiExportConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var format by remember(initialConfig) { mutableStateOf(initialConfig.format) }
    var codec by remember(initialConfig) { mutableStateOf(initialConfig.codec) }
    var isManualBitrate by remember(initialConfig) {
        mutableStateOf(initialConfig.manualBitrateKbps != null)
    }
    val recommendedKbps = remember(meta.width, meta.height, meta.fps, codec) {
        calcRecommendedBitrate(meta.width, meta.height, meta.fps, codec)
    }
    var manualBitrateMbps by remember(initialConfig, recommendedKbps) {
        val initialKbps = initialConfig.manualBitrateKbps ?: recommendedKbps
        mutableFloatStateOf((initialKbps.toFloat() / 1000f).coerceIn(1f, 50f))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
        ) {
            Text(
                text = "Параметры экспорта",
                style = MaterialTheme.typography.titleLarge,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Контейнер",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val formats = listOf(FfiExportFormat.MP4 to "MP4", FfiExportFormat.MKV to "MKV")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    formats.forEachIndexed { idx, (item, label) ->
                        SegmentedButton(
                            selected = format == item,
                            onClick = { format = item },
                            shape = SegmentedButtonDefaults.itemShape(idx, formats.size),
                        ) {
                            Text(label)
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Видеокодек",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val codecs = listOf(FfiVideoCodec.H264 to "H.264", FfiVideoCodec.H265 to "H.265 / HEVC")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    codecs.forEachIndexed { idx, (item, label) ->
                        SegmentedButton(
                            selected = codec == item,
                            onClick = { codec = item },
                            shape = SegmentedButtonDefaults.itemShape(idx, codecs.size),
                        ) {
                            Text(label)
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Битрейт видео",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val modes = listOf(false to "Авто", true to "Вручную")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { idx, (manual, label) ->
                        SegmentedButton(
                            selected = isManualBitrate == manual,
                            onClick = { isManualBitrate = manual },
                            shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                        ) {
                            Text(label)
                        }
                    }
                }

                if (isManualBitrate) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Целевой битрейт",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f Mbps", manualBitrateMbps),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = manualBitrateMbps,
                        onValueChange = { manualBitrateMbps = it },
                        valueRange = 1f..50f,
                    )
                } else {
                    Text(
                        text = String.format(
                            Locale.US,
                            "Автоматически для %dx%d · %d FPS: %.1f Mbps (%d kbps)",
                            meta.width.toInt(),
                            meta.height.toInt(),
                            meta.fps.toInt(),
                            recommendedKbps.toDouble() / 1000.0,
                            recommendedKbps.toInt(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Настройки сохраняются в проект. Полноценный рендер видео подключится на Этапе 5.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }

            Button(
                onClick = {
                    val manualKbps = if (isManualBitrate) {
                        (manualBitrateMbps * 1000f).roundToInt().coerceAtLeast(500).toUInt()
                    } else {
                        null
                    }
                    onApplyConfig(
                        FfiExportConfig(
                            format = format,
                            codec = codec,
                            manualBitrateKbps = manualKbps,
                            audioBitrateKbps = initialConfig.audioBitrateKbps,
                        ),
                    )
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Сохранить настройки экспорта")
            }
        }
    }
}
