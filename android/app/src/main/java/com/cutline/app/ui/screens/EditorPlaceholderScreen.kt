package com.cutline.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cutline.app.data.CachedAudioProbe
import com.cutline.app.data.ProjectBitrateEstimate
import com.cutline.app.data.ProjectRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.cutline_ffi.EditorSession
import uniffi.cutline_ffi.FfiBeatFocus
import uniffi.cutline_ffi.FfiBeatMarker
import uniffi.cutline_ffi.FfiProxyQuality
import uniffi.cutline_ffi.FfiProxyResolution
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorPlaceholderScreen(
    projectId: String,
    repository: ProjectRepository,
    onBack: () -> Unit,
) {
    val sessionResult = remember(projectId) { repository.openSession(projectId) }
    val session = sessionResult.getOrNull()

    if (session == null) {
        SessionErrorScreen(
            errorMessage = sessionResult.exceptionOrNull()?.message ?: "Не удалось открыть проект",
            onBack = onBack,
        )
        return
    }

    var cachedAudio by remember(projectId) { mutableStateOf<CachedAudioProbe?>(null) }

    DisposableEffect(session) {
        onDispose {
            cachedAudio?.file?.delete()
            session.close()
        }
    }

    val initialSnapshot = remember(session) { session.getSnapshot() }
    val project = initialSnapshot.meta
    val bitrateEstimate: ProjectBitrateEstimate = remember(project) {
        repository.getRecommendedBitrates(project)
    }

    var beatFocus by remember { mutableStateOf(FfiBeatFocus.BASS) }
    var sensitivity by remember(session) { mutableFloatStateOf(initialSnapshot.beatSensitivity) }
    var activeBeats by remember(session) { mutableStateOf(initialSnapshot.activeBeats) }
    var estimatedBpm by remember(session) { mutableStateOf(initialSnapshot.estimatedBpm) }
    var audioDurationMs by remember(session) {
        mutableStateOf(
            initialSnapshot.activeBeats.maxOfOrNull { it.timeMs } ?: 0uL,
        )
    }
    var waveformPeaks by remember { mutableStateOf<List<Float>>(emptyList()) }
    var audioSourceName by remember(session) { mutableStateOf(initialSnapshot.beatSourceAssetId) }
    var isAnalyzing by remember { mutableStateOf(false) }
    var analyzerError by remember { mutableStateOf<String?>(null) }
    var saveStatus by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()

    fun runAnalysis(probe: CachedAudioProbe, focus: FfiBeatFocus) {
        scope.launch {
            isAnalyzing = true
            analyzerError = null
            saveStatus = null
            val result = withContext(Dispatchers.IO) {
                repository.analyzeCachedAudio(probe.file, focus, peaksPerSecond = 40u)
            }
            isAnalyzing = false
            result
                .onSuccess { analysis ->
                    session.setBeatAnalysis(
                        sourceAssetId = probe.displayName,
                        estimatedBpm = analysis.estimatedBpm,
                        rawBeats = analysis.rawBeats,
                    )
                    val refreshed = session.getSnapshot()
                    activeBeats = refreshed.activeBeats
                    estimatedBpm = refreshed.estimatedBpm
                    sensitivity = refreshed.beatSensitivity
                    audioDurationMs = analysis.durationMs
                    waveformPeaks = analysis.waveformPeaks
                    audioSourceName = probe.displayName
                }
                .onFailure { err ->
                    analyzerError = err.message ?: "Ошибка анализа аудио"
                }
        }
    }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isAnalyzing = true
            analyzerError = null
            saveStatus = null
            val probeResult = withContext(Dispatchers.IO) {
                repository.copyAudioUriToCache(uri)
            }
            probeResult
                .onSuccess { newProbe ->
                    cachedAudio?.file?.delete()
                    cachedAudio = newProbe
                    isAnalyzing = false
                    runAnalysis(newProbe, beatFocus)
                }
                .onFailure { err ->
                    isAnalyzing = false
                    analyzerError = err.message ?: "Не удалось прочитать аудиофайл"
                }
        }
    }

    fun saveSessionToDisk() {
        runCatching {
            val json = session.exportJson()
            repository.saveProjectJson(projectId, json).getOrThrow()
        }.onSuccess {
            saveStatus = "Сохранено в .cutline.json"
        }.onFailure { err ->
            saveStatus = err.message ?: "Ошибка сохранения"
        }
    }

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
                    actions = {
                        IconButton(onClick = { saveSessionToDisk() }) {
                            Icon(
                                imageVector = Icons.Outlined.Save,
                                contentDescription = "Сохранить проект",
                            )
                        }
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
            SectionCard(title = "Детектор битов (тест ядра)") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Button(
                        onClick = { audioPicker.launch(arrayOf("audio/*")) },
                        enabled = !isAnalyzing,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AudioFile,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Выбрать аудио")
                    }

                    FilledTonalButton(
                        onClick = { saveSessionToDisk() },
                        enabled = !isAnalyzing,
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Сохранить")
                    }
                }

                val focusOptions = listOf(
                    FfiBeatFocus.BASS to "Бас (эдиты)",
                    FfiBeatFocus.ALL to "Весь спектр",
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    focusOptions.forEachIndexed { index, (focus, label) ->
                        SegmentedButton(
                            selected = beatFocus == focus,
                            enabled = !isAnalyzing,
                            onClick = {
                                if (beatFocus != focus) {
                                    beatFocus = focus
                                    cachedAudio?.let { runAnalysis(it, focus) }
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = focusOptions.size,
                            ),
                        ) {
                            Text(label)
                        }
                    }
                }

                if (isAnalyzing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (audioSourceName != null) {
                    InfoRow(label = "Трек", value = audioSourceName ?: "")
                }
                InfoRow(
                    label = "Длительность",
                    value = if (audioDurationMs > 0uL) formatDuration(audioDurationMs) else "—",
                )
                InfoRow(
                    label = "Темп (BPM)",
                    value = estimatedBpm?.let { "${it.roundToInt()} BPM" } ?: "—",
                )
                InfoRow(
                    label = "Найдено битов",
                    value = "${activeBeats.size}",
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Чувствительность",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f", sensitivity),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Slider(
                        value = sensitivity,
                        onValueChange = { next ->
                            sensitivity = next
                            activeBeats = session.setBeatSensitivity(next)
                            saveStatus = null
                        },
                        valueRange = 0f..1f,
                    )
                }

                WaveformBeatPreview(
                    waveformPeaks = waveformPeaks,
                    beats = activeBeats,
                    durationMs = audioDurationMs,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp),
                )

                if (analyzerError != null) {
                    Text(
                        text = analyzerError ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (saveStatus != null) {
                    Text(
                        text = saveStatus ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            SectionCard(title = "Параметры проекта") {
                InfoRow(label = "Разрешение", value = "${project.width}×${project.height}")
                InfoRow(label = "Частота кадров", value = "${project.fps} FPS")
                InfoRow(
                    label = "Дорожки",
                    value = "${initialSnapshot.tracks.size} (${initialSnapshot.tracks.sumOf { it.clips.size }} клипов)",
                )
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
        }
    }
}

@Composable
private fun WaveformBeatPreview(
    waveformPeaks: List<Float>,
    beats: List<FfiBeatMarker>,
    durationMs: ULong,
    modifier: Modifier = Modifier,
) {
    val waveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val beatColor = MaterialTheme.colorScheme.primary
    val centerLineColor = MaterialTheme.colorScheme.outlineVariant

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier,
    ) {
        if (waveformPeaks.isEmpty() && beats.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                Text(
                    text = "Выберите аудио для превью волны и битов",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                val width = size.width
                val height = size.height
                val midY = height / 2f

                drawLine(
                    color = centerLineColor,
                    start = Offset(0f, midY),
                    end = Offset(width, midY),
                    strokeWidth = 1.dp.toPx(),
                )

                if (waveformPeaks.isNotEmpty()) {
                    val count = waveformPeaks.size
                    val step = width / count.coerceAtLeast(1)
                    val barStroke = (step * 0.65f).coerceIn(1.dp.toPx(), 3.dp.toPx())
                    waveformPeaks.forEachIndexed { idx, amp ->
                        val x = idx * step + step * 0.5f
                        val halfBar = (amp.coerceIn(0f, 1f) * midY * 0.88f).coerceAtLeast(1.dp.toPx())
                        drawLine(
                            color = waveColor,
                            start = Offset(x, midY - halfBar),
                            end = Offset(x, midY + halfBar),
                            strokeWidth = barStroke,
                            cap = StrokeCap.Round,
                        )
                    }
                }

                val effectiveDuration = durationMs.toFloat().coerceAtLeast(1f)
                beats.forEach { beat ->
                    val ratio = (beat.timeMs.toFloat() / effectiveDuration).coerceIn(0f, 1f)
                    val x = ratio * width
                    val alpha = (0.45f + 0.55f * beat.strength).coerceIn(0.35f, 1f)
                    drawLine(
                        color = beatColor.copy(alpha = alpha),
                        start = Offset(x, 0f),
                        end = Offset(x, height),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionErrorScreen(
    errorMessage: String,
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Назад",
                        )
                    }
                },
                title = { Text("Ошибка проекта") },
            )
        },
    ) { innerPadding ->
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
        ) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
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

private fun formatDuration(durationMs: ULong): String {
    val totalSeconds = (durationMs / 1000uL).toLong()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
