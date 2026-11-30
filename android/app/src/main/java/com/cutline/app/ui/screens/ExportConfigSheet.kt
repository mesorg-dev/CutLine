package com.cutline.app.ui.screens

import android.content.Intent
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
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cutline.app.logging.CutlineLogger
import com.cutline.app.media.ExportConfigBuilder
import com.cutline.app.media.ExportState
import com.cutline.app.ui.theme.CutlineRadius
import uniffi.cutline_ffi.FfiExportConfig
import uniffi.cutline_ffi.FfiExportFormat
import uniffi.cutline_ffi.FfiTimelineSnapshot
import uniffi.cutline_ffi.FfiVideoCodec
import uniffi.cutline_ffi.calcRecommendedBitrate
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportConfigSheet(
    snapshot: FfiTimelineSnapshot,
    exportState: ExportState,
    onSaveConfig: (FfiExportConfig) -> Unit,
    onStartExport: (config: FfiExportConfig, workAreaOnly: Boolean) -> Unit,
    onCancelExport: () -> Unit,
    onResetExportState: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val meta = snapshot.meta
    val initialConfig = snapshot.exportConfig
    val hasWorkArea = snapshot.workArea != null

    var format by remember(initialConfig) {
        mutableStateOf(
            if (initialConfig.format == FfiExportFormat.MKV) FfiExportFormat.MP4 else initialConfig.format,
        )
    }
    var codec by remember(initialConfig) { mutableStateOf(initialConfig.codec) }
    var isManualBitrate by remember(initialConfig) {
        mutableStateOf(initialConfig.manualBitrateKbps != null)
    }
    val recommendedKbps = remember(meta.width, meta.height, meta.fps, codec) {
        calcRecommendedBitrate(meta.width, meta.height, meta.fps, codec)
    }
    var manualBitrateMbps by remember(initialConfig, recommendedKbps) {
        val initialKbps = initialConfig.manualBitrateKbps ?: recommendedKbps
        mutableFloatStateOf((initialKbps.toFloat() / 1000f).coerceIn(2f, 50f))
    }
    var audioBitrateKbps by remember(initialConfig) {
        val raw = initialConfig.audioBitrateKbps.toInt()
        val matched = ExportConfigBuilder.SUPPORTED_AUDIO_BITRATES_KBPS
            .minByOrNull { kotlin.math.abs(it - raw) } ?: 192
        mutableIntStateOf(matched)
    }
    var exportWorkAreaOnly by remember(hasWorkArea) { mutableStateOf(false) }

    val targetDurationMs = remember(snapshot.totalDurationMs, snapshot.workArea, exportWorkAreaOnly) {
        val area = snapshot.workArea
        if (exportWorkAreaOnly && area != null) {
            (area.endMs.toLong() - area.startMs.toLong()).coerceAtLeast(0L)
        } else {
            snapshot.totalDurationMs.toLong().coerceAtLeast(0L)
        }
    }

    fun buildCurrentConfig(): FfiExportConfig {
        val manualKbps = if (isManualBitrate) {
            (manualBitrateMbps * 1000f).roundToInt().coerceIn(2_000, 50_000).toUInt()
        } else {
            null
        }
        return FfiExportConfig(
            format = format,
            codec = codec,
            manualBitrateKbps = manualKbps,
            audioBitrateKbps = audioBitrateKbps.toUInt(),
        )
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (exportState !is ExportState.Exporting) {
                onResetExportState()
                onDismiss()
            }
        },
        sheetState = sheetState,
        shape = CutlineRadius.SheetTopShape,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "Экспорт видео",
                style = MaterialTheme.typography.titleLarge,
            )

            Surface(
                shape = RoundedCornerShape(CutlineRadius.Card),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${meta.width}×${meta.height} · ${meta.fps} FPS · Длительность ${formatDurationMmSs(targetDurationMs)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }

            when (exportState) {
                is ExportState.Exporting -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Рендер видео… ${exportState.progressPercent}%",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = formatDurationMmSs(exportState.elapsedMs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { exportState.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "Рендерится с оригинальных исходников и GPU-эффектов.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onCancelExport,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Отмена")
                    }
                }

                is ExportState.Completed -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF1A2C21),
                        border = BorderStroke(1.dp, Color(0xFF7EC898)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(14.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircleOutline,
                                    contentDescription = null,
                                    tint = Color(0xFF7EC898),
                                )
                                Text(
                                    text = "Экспорт завершён!",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Color(0xFF7EC898),
                                )
                            }
                            Text(
                                text = "${exportState.displayName} · ${formatMb(exportState.fileSizeBytes)} (${formatDurationMmSs(exportState.elapsedMs)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Сохранено: ${exportState.locationLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val uri = exportState.shareUri
                                if (uri == null) return@FilledTonalButton
                                runCatching {
                                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "video/mp4")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(viewIntent, "Открыть видео"))
                                }.onFailure { err ->
                                    CutlineLogger.e("ExportSheet", "Failed to open video", err)
                                }
                            },
                            enabled = exportState.shareUri != null,
                            contentPadding = PaddingValues(vertical = 10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Открыть")
                        }

                        Button(
                            onClick = {
                                val uri = exportState.shareUri
                                if (uri == null) return@Button
                                runCatching {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "video/mp4"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Поделиться видео"))
                                }.onFailure { err ->
                                    CutlineLogger.e("ExportSheet", "Failed to share video", err)
                                }
                            },
                            enabled = exportState.shareUri != null,
                            contentPadding = PaddingValues(vertical = 10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Поделиться")
                        }
                    }

                    OutlinedButton(
                        onClick = onResetExportState,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Новый экспорт")
                    }
                }

                else -> {
                    if (exportState is ExportState.Failed) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = exportState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Контейнер",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = format == FfiExportFormat.MP4,
                                onClick = { format = FfiExportFormat.MP4 },
                                shape = SegmentedButtonDefaults.itemShape(0, 2),
                            ) {
                                Text("MP4", maxLines = 1, softWrap = false)
                            }
                            SegmentedButton(
                                selected = false,
                                enabled = false,
                                onClick = {},
                                shape = SegmentedButtonDefaults.itemShape(1, 2),
                            ) {
                                Text("MKV (ПК)", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Видеокодек",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val codecs = listOf(
                            FfiVideoCodec.H264 to "H.264 (AVC)",
                            FfiVideoCodec.H265 to "H.265 (HEVC)",
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            codecs.forEachIndexed { idx, (item, label) ->
                                SegmentedButton(
                                    selected = codec == item,
                                    onClick = { codec = item },
                                    shape = SegmentedButtonDefaults.itemShape(idx, codecs.size),
                                ) {
                                    Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                    Text(label, maxLines = 1, softWrap = false)
                                }
                            }
                        }

                        if (isManualBitrate) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Целевой битрейт",
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Text(
                                    text = String.format(Locale.US, "%.0f Мбит/с", manualBitrateMbps),
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Slider(
                                value = manualBitrateMbps,
                                onValueChange = { manualBitrateMbps = it.roundToInt().toFloat() },
                                valueRange = 2f..50f,
                            )
                        } else {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "Автоматически (cutline-core): %.1f Мбит/с",
                                    recommendedKbps.toDouble() / 1000.0,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Битрейт аудио",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            ExportConfigBuilder.SUPPORTED_AUDIO_BITRATES_KBPS.forEach { kbps ->
                                FilterChip(
                                    selected = audioBitrateKbps == kbps,
                                    onClick = { audioBitrateKbps = kbps },
                                    label = {
                                        Text(
                                            text = "$kbps kbps",
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Экспорт только выделенной зоны",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (hasWorkArea) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Text(
                                text = if (hasWorkArea) {
                                    "Экспортирует диапазон Work Area [Начало..Конец]"
                                } else {
                                    "Задайте Work Area на таймлайне, чтобы включить"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = exportWorkAreaOnly && hasWorkArea,
                            enabled = hasWorkArea,
                            onCheckedChange = { exportWorkAreaOnly = it },
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedButton(
                            onClick = {
                                onSaveConfig(buildCurrentConfig())
                                onDismiss()
                            },
                            shape = RoundedCornerShape(CutlineRadius.Pill),
                            modifier = Modifier.weight(0.45f),
                        ) {
                            Text("Сохранить", maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = {
                                val cfg = buildCurrentConfig()
                                onSaveConfig(cfg)
                                onStartExport(cfg, exportWorkAreaOnly && hasWorkArea)
                            },
                            shape = RoundedCornerShape(CutlineRadius.Pill),
                            modifier = Modifier.weight(0.55f),
                        ) {
                            Text("Экспортировать", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

private fun formatDurationMmSs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) + 500L) / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun formatMb(bytes: Long): String {
    val mb = bytes.coerceAtLeast(0L).toDouble() / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f МБ", mb)
}
