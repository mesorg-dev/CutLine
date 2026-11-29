package com.cutline.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cutline.app.media.ProxyJobStatus
import uniffi.cutline_ffi.FfiMediaAsset
import uniffi.cutline_ffi.FfiProxyConfig
import uniffi.cutline_ffi.FfiProxyQuality
import uniffi.cutline_ffi.FfiProxyResolution
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProxySheet(
    proxyConfig: FfiProxyConfig,
    useProxiesInPreview: Boolean,
    videoAssets: List<FfiMediaAsset>,
    statuses: Map<String, ProxyJobStatus>,
    cacheSizeBytes: Long,
    onToggleUseProxiesInPreview: (Boolean) -> Unit,
    onUpdateProxyConfig: (FfiProxyConfig) -> Unit,
    onRebuildProxy: (FfiMediaAsset) -> Unit,
    onClearProxyCache: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
        ) {
            Text(
                text = "Прокси-клипы",
                style = MaterialTheme.typography.titleLarge,
            )

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Использовать прокси в превью",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "Мгновенно переключает превью между прокси и оригиналом",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = useProxiesInPreview,
                            onCheckedChange = onToggleUseProxiesInPreview,
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Авто-создание при импорте",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(
                            checked = proxyConfig.enabled,
                            onCheckedChange = { enabled ->
                                onUpdateProxyConfig(proxyConfig.copy(enabled = enabled))
                            },
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                            resOptions.forEach { (res, label) ->
                                FilterChip(
                                    selected = proxyConfig.resolutionPreset == res,
                                    onClick = {
                                        onUpdateProxyConfig(proxyConfig.copy(resolutionPreset = res))
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Качество",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val qualOptions = listOf(
                            FfiProxyQuality.LOW to "Low",
                            FfiProxyQuality.MEDIUM to "Medium",
                            FfiProxyQuality.HIGH to "High",
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            qualOptions.forEach { (qual, label) ->
                                FilterChip(
                                    selected = proxyConfig.quality == qual,
                                    onClick = {
                                        onUpdateProxyConfig(proxyConfig.copy(quality = qual))
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = "Видеоассеты (${videoAssets.size})",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (videoAssets.isEmpty()) {
                Text(
                    text = "Импортируйте видео на таймлайн или в нарезчик.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp),
                ) {
                    items(videoAssets, key = { it.id }) { asset ->
                        val jobStatus = statuses[asset.id]
                        val hasReadyFile = !asset.proxyPath.isNullOrBlank() &&
                            File(asset.proxyPath!!).exists()
                        val statusLabel = when (jobStatus) {
                            is ProxyJobStatus.Generating -> "Генерация ${jobStatus.progressPercent}%"
                            is ProxyJobStatus.Ready -> "Готов"
                            is ProxyJobStatus.Failed -> "Ошибка: ${jobStatus.message}"
                            else -> if (hasReadyFile) "Готов" else "Нет прокси"
                        }
                        val isBusy = jobStatus is ProxyJobStatus.Generating

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = asset.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = statusLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(
                                    onClick = { onRebuildProxy(asset) },
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) {
                                    Text(if (hasReadyFile) "Пересобрать" else "Создать")
                                }
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val sizeMb = cacheSizeBytes.toDouble() / (1024.0 * 1024.0)
                Text(
                    text = String.format(Locale.US, "Кэш прокси: %.1f МБ", sizeMb),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onClearProxyCache,
                    enabled = cacheSizeBytes > 0L,
                ) {
                    Text("Очистить кэш прокси")
                }
            }
        }
    }
}
