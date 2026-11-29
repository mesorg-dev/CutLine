package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cutline.app.data.ProjectBitrateEstimate
import uniffi.cutline_ffi.FfiProjectMeta
import uniffi.cutline_ffi.FfiProxyQuality
import uniffi.cutline_ffi.FfiProxyResolution
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorPlaceholderScreen(
    project: FfiProjectMeta,
    bitrateEstimate: ProjectBitrateEstimate,
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "Назад",
                            )
                        }
                    },
                    title = {
                        Text(
                            text = project.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            SectionCard(title = "Параметры проекта") {
                InfoRow(label = "Разрешение", value = "${project.width}×${project.height}")
                InfoRow(label = "Частота кадров", value = "${project.fps} FPS")
                InfoRow(label = "ID", value = project.id)
            }

            SectionCard(title = "Прокси для монтажа") {
                InfoRow(
                    label = "Статус",
                    value = if (project.proxy.enabled) "Включены" else "Отключены",
                )
                InfoRow(
                    label = "Пресет",
                    value = when (project.proxy.resolutionPreset) {
                        FfiProxyResolution.P360 -> "360p"
                        FfiProxyResolution.P540 -> "540p"
                        FfiProxyResolution.P720 -> "720p"
                    },
                )
                InfoRow(
                    label = "Качество",
                    value = when (project.proxy.quality) {
                        FfiProxyQuality.LOW -> "Low"
                        FfiProxyQuality.MEDIUM -> "Medium"
                        FfiProxyQuality.HIGH -> "High"
                    },
                )
                InfoRow(
                    label = "Ключевые кадры",
                    value = "${project.proxy.keyframeIntervalMs} мс",
                )
            }

            SectionCard(title = "Авто-битрейт для экспорта (cutline-core)") {
                InfoRow(
                    label = "H.264 (MP4 / MKV)",
                    value = formatBitrate(bitrateEstimate.h264Kbps),
                )
                InfoRow(
                    label = "H.265 / HEVC",
                    value = formatBitrate(bitrateEstimate.h265Kbps),
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Таймлайн редактора",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Здесь на следующем этапе появятся дорожки видео/аудио, бит-маркеры и превью-рендерер.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            content()
        }
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}

private fun formatBitrate(kbps: UInt): String {
    val mbps = kbps.toDouble() / 1000.0
    return String.format(Locale.US, "%.1f Mbps (%d kbps)", mbps, kbps.toInt())
}
