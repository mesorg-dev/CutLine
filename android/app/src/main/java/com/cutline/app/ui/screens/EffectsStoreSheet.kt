package com.cutline.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cutline.app.effects.EffectsRepository
import com.cutline.app.ui.theme.CutlineRadius
import kotlinx.coroutines.launch
import uniffi.cutline_ffi.FfiCatalogEntry
import uniffi.cutline_ffi.FfiCatalogIndex
import uniffi.cutline_ffi.FfiEffectKind
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EffectsStoreSheet(
    repository: EffectsRepository,
    initialTab: FfiEffectKind = FfiEffectKind.EFFECT,
    onPackagesChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedTab by remember(initialTab) {
        mutableIntStateOf(if (initialTab == FfiEffectKind.EFFECT) 0 else 1)
    }
    var catalog by remember { mutableStateOf<FfiCatalogIndex?>(repository.loadCachedCatalog()) }
    var isFromCache by remember { mutableStateOf(catalog != null) }
    var isLoadingCatalog by remember { mutableStateOf(false) }
    var catalogError by remember { mutableStateOf<String?>(null) }

    var installedIds by remember {
        mutableStateOf(repository.listInstalledPackages().map { it.manifest.id }.toSet())
    }
    var totalBytes by remember { mutableStateOf(repository.getTotalInstalledBytes()) }
    var busyIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showUrlSettings by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf(repository.getCatalogBaseUrl()) }

    fun refreshCatalog() {
        scope.launch {
            isLoadingCatalog = true
            catalogError = null
            repository.fetchCatalog(forceRefresh = true)
                .onSuccess { res ->
                    catalog = res.index
                    isFromCache = res.fromCache
                }
                .onFailure { err ->
                    catalogError = err.message ?: "Не удалось загрузить каталог"
                }
            isLoadingCatalog = false
        }
    }

    LaunchedEffect(Unit) {
        refreshCatalog()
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Магазин эффектов",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Занято на устройстве: ${formatStorageBytes(totalBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showUrlSettings = !showUrlSettings }) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "URL каталога",
                        )
                    }
                    FilledTonalButton(
                        onClick = { refreshCatalog() },
                        enabled = !isLoadingCatalog,
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = " Обновить",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            AnimatedVisibility(visible = showUrlSettings) {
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
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("URL каталога (effects-catalog)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            TextButton(
                                onClick = {
                                    repository.resetCatalogBaseUrl()
                                    urlInput = repository.getCatalogBaseUrl()
                                    refreshCatalog()
                                },
                            ) {
                                Text("По умолчанию")
                            }
                            Button(
                                onClick = {
                                    repository.setCatalogBaseUrl(urlInput)
                                    urlInput = repository.getCatalogBaseUrl()
                                    showUrlSettings = false
                                    refreshCatalog()
                                },
                            ) {
                                Text("Применить")
                            }
                        }
                    }
                }
            }

            val tabs = listOf("Эффекты", "Переходы")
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
                        )
                    }
                }
            }

            if (isLoadingCatalog) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (isFromCache && catalog != null) {
                Text(
                    text = "Показан кэшированный каталог (оффлайн-режим)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            catalogError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            val targetKind = if (selectedTab == 0) FfiEffectKind.EFFECT else FfiEffectKind.TRANSITION
            val filteredEntries = remember(catalog, targetKind) {
                catalog?.packages?.filter { it.kind == targetKind }.orEmpty()
            }
            val missingEntries = remember(filteredEntries, installedIds) {
                filteredEntries.filter { it.id !in installedIds }
            }
            val isBatchBusy = remember(missingEntries, busyIds) {
                missingEntries.any { it.id in busyIds }
            }

            if (missingEntries.isNotEmpty()) {
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            catalogError = null
                            for (entry in missingEntries) {
                                busyIds = busyIds + entry.id
                                repository.downloadPackage(entry)
                                    .onSuccess {
                                        installedIds = repository
                                            .listInstalledPackages()
                                            .map { it.manifest.id }
                                            .toSet()
                                        totalBytes = repository.getTotalInstalledBytes()
                                        onPackagesChanged()
                                    }
                                    .onFailure { err ->
                                        catalogError = "Ошибка загрузки ${entry.name}: ${err.message}"
                                    }
                                busyIds = busyIds - entry.id
                            }
                        }
                    },
                    enabled = !isBatchBusy && !isLoadingCatalog,
                    shape = RoundedCornerShape(CutlineRadius.Pill),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (isBatchBusy) {
                            " Скачивание…"
                        } else {
                            " Скачать всё в категории (${missingEntries.size})"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            if (filteredEntries.isEmpty() && !isLoadingCatalog) {
                Surface(
                    shape = RoundedCornerShape(CutlineRadius.Card),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Пакеты не найдены. Проверьте подключение или нажмите «Обновить».",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    filteredEntries.forEach { entry ->
                        val isInstalled = entry.id in installedIds
                        val isBusy = entry.id in busyIds
                        CatalogPackageCard(
                            entry = entry,
                            isInstalled = isInstalled,
                            isBusy = isBusy,
                            onDownload = {
                                scope.launch {
                                    busyIds = busyIds + entry.id
                                    catalogError = null
                                    repository.downloadPackage(entry)
                                        .onSuccess {
                                            installedIds = repository
                                                .listInstalledPackages()
                                                .map { it.manifest.id }
                                                .toSet()
                                            totalBytes = repository.getTotalInstalledBytes()
                                            onPackagesChanged()
                                        }
                                        .onFailure { err ->
                                            catalogError = "Ошибка загрузки ${entry.name}: ${err.message}"
                                        }
                                    busyIds = busyIds - entry.id
                                }
                            },
                            onDelete = {
                                repository.deletePackage(entry.id)
                                installedIds = repository
                                    .listInstalledPackages()
                                    .map { it.manifest.id }
                                    .toSet()
                                totalBytes = repository.getTotalInstalledBytes()
                                onPackagesChanged()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogPackageCard(
    entry: FfiCatalogEntry,
    isInstalled: Boolean,
    isBusy: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val categoryLabel = when (entry.kind) {
        FfiEffectKind.EFFECT -> "Эффект"
        FfiEffectKind.TRANSITION -> "Переход"
    }
    Surface(
        shape = RoundedCornerShape(CutlineRadius.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            text = categoryLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "v${entry.version} · ${formatStorageBytes(entry.sizeBytes.toLong())}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = entry.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isBusy) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp),
                )
            } else if (isInstalled) {
                OutlinedButton(
                    onClick = onDelete,
                    shape = RoundedCornerShape(CutlineRadius.Pill),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = " Удалить",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onDownload,
                    shape = RoundedCornerShape(CutlineRadius.Pill),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = " Скачать",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private fun formatStorageBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return if (safe < 1024L * 1024L) {
        String.format(Locale.US, "%.1f КБ", safe / 1024.0)
    } else {
        String.format(Locale.US, "%.2f МБ", safe / (1024.0 * 1024.0))
    }
}
