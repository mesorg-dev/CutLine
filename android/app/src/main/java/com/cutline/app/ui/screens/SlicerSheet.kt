package com.cutline.app.ui.screens

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.cutline.app.logging.CutlineLogger
import com.cutline.app.media.ThumbnailCache
import com.cutline.app.ui.theme.CutlineRadius
import com.cutline.app.ui.timeline.TimelineMath
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import uniffi.cutline_ffi.FfiClipSegment
import uniffi.cutline_ffi.FfiMediaAsset
import java.io.File
import java.util.Locale

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlicerSheet(
    videoAssets: List<FfiMediaAsset>,
    segments: List<FfiClipSegment>,
    useProxies: Boolean,
    thumbnailCache: ThumbnailCache,
    onImportVideo: () -> Unit,
    onAddSegment: (assetId: String, name: String, inMs: ULong, outMs: ULong) -> Result<String>,
    onAddSegmentToTimeline: (segmentId: String) -> Unit,
    onDeleteSegment: (segmentId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedAssetId by remember(videoAssets) {
        mutableStateOf(videoAssets.firstOrNull()?.id)
    }
    val activeAsset = remember(videoAssets, selectedAssetId) {
        videoAssets.firstOrNull { it.id == selectedAssetId } ?: videoAssets.firstOrNull()
    }

    val player = remember(context) { ExoPlayer.Builder(context.applicationContext).build() }
    var isPlayerReleased by remember(player) { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var inMs by remember(activeAsset?.id) { mutableLongStateOf(0L) }
    var outMs by remember(activeAsset?.id) {
        mutableLongStateOf(activeAsset?.durationMs?.toLong()?.coerceAtLeast(100L) ?: 1000L)
    }
    var segmentName by remember(segments.size) {
        mutableStateOf("Клип ${segments.size + 1}")
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val playbackPath = remember(activeAsset, useProxies) {
        if (activeAsset == null) {
            null
        } else {
            val proxy = activeAsset.proxyPath
            if (useProxies && !proxy.isNullOrBlank() && File(proxy).exists()) {
                proxy
            } else {
                activeAsset.sourcePath
            }
        }
    }

    LaunchedEffect(playbackPath) {
        if (isPlayerReleased) return@LaunchedEffect
        if (playbackPath != null && File(playbackPath).exists()) {
            runCatching {
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(playbackPath))))
                player.prepare()
                player.playWhenReady = false
                isPlaying = false
                currentPosMs = 0L
                errorMessage = null
            }.onFailure { err ->
                CutlineLogger.e("SlicerSheet", "Failed to load media $playbackPath", err)
                errorMessage = "Не удалось загрузить видео для предпросмотра"
            }
        } else {
            runCatching {
                player.clearMediaItems()
            }
            isPlaying = false
            currentPosMs = 0L
            if (playbackPath != null) {
                errorMessage = "Файл видео не найден на устройстве"
            }
        }
    }

    LaunchedEffect(player) {
        while (isActive && !isPlayerReleased) {
            runCatching {
                isPlaying = player.isPlaying
                currentPosMs = player.currentPosition.coerceAtLeast(0L)
            }
            delay(50)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!isPlayerReleased && playbackState == Player.STATE_ENDED) {
                    player.playWhenReady = false
                    isPlaying = false
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                CutlineLogger.e("SlicerSheet", "ExoPlayer error in SlicerSheet", error)
                isPlaying = false
                errorMessage = "Ошибка воспроизведения: ${error.errorCodeName}"
            }
        }
        player.addListener(listener)
        onDispose {
            isPlayerReleased = true
            runCatching {
                player.removeListener(listener)
                player.setVideoSurface(null)
                player.release()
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
                    text = "Нарезчик (Slicer)",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = onImportVideo,
                    shape = RoundedCornerShape(CutlineRadius.Pill),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Импорт видео",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            if (videoAssets.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(videoAssets, key = { it.id }) { asset ->
                        FilterChip(
                            selected = asset.id == activeAsset?.id,
                            onClick = {
                                selectedAssetId = asset.id
                                errorMessage = null
                            },
                            label = {
                                Text(
                                    text = TimelineMath.formatClipDisplayName(asset.displayName, fallback = "Видео"),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
            }

            if (activeAsset == null) {
                Surface(
                    shape = RoundedCornerShape(CutlineRadius.Card),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Импортируйте длинное видео, чтобы нарезать из него отдельные клипы.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                val durationMs = activeAsset.durationMs.toLong().coerceAtLeast(100L)
                val rawFps = activeAsset.fps ?: 30f
                val fps = if (rawFps.isFinite() && rawFps >= 1f) rawFps else 30f
                val rawW = activeAsset.width?.toFloat()?.takeIf { it.isFinite() && it > 0f } ?: 16f
                val rawH = activeAsset.height?.toFloat()?.takeIf { it.isFinite() && it > 0f } ?: 9f
                val aspectRatio = (rawW / rawH).coerceIn(0.4f, 2.5f)

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .background(Color.Black, RoundedCornerShape(10.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
                ) {
                    Box(
                        modifier = Modifier
                            .aspectRatio(aspectRatio, matchHeightConstraintsFirst = true)
                            .fillMaxSize(),
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                TextureView(ctx).apply {
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        private var surface: Surface? = null
                                        override fun onSurfaceTextureAvailable(
                                            st: SurfaceTexture,
                                            w: Int,
                                            h: Int,
                                        ) {
                                            if (isPlayerReleased) return
                                            runCatching {
                                                surface?.release()
                                                val created = Surface(st)
                                                surface = created
                                                player.setVideoSurface(created)
                                            }.onFailure { err ->
                                                CutlineLogger.e("SlicerSheet", "Surface attach failed", err)
                                            }
                                        }

                                        override fun onSurfaceTextureSizeChanged(
                                            st: SurfaceTexture,
                                            w: Int,
                                            h: Int,
                                        ) = Unit

                                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                            runCatching {
                                                if (!isPlayerReleased) {
                                                    player.setVideoSurface(null)
                                                }
                                                surface?.release()
                                            }
                                            surface = null
                                            return true
                                        }

                                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Slider(
                        value = currentPosMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                        onValueChange = { next ->
                            val target = next.toLong().coerceIn(0L, durationMs)
                            currentPosMs = target
                            player.seekTo(target)
                        },
                        valueRange = 0f..durationMs.toFloat(),
                    )
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "${formatSliceTimecode(currentPosMs, fps)} / ${formatSliceTimecode(durationMs, fps)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (isPlayerReleased) return@OutlinedButton
                                    player.pause()
                                    val target = TimelineMath.stepFrameTimeMs(
                                        currentMs = currentPosMs,
                                        deltaFrames = -1,
                                        fps = fps.toDouble(),
                                        maxDurationMs = durationMs,
                                    )
                                    currentPosMs = target
                                    player.seekTo(target)
                                },
                                shape = RoundedCornerShape(CutlineRadius.Pill),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Outlined.ChevronLeft, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("1к", maxLines = 1, softWrap = false)
                            }
                            Button(
                                onClick = {
                                    if (isPlayerReleased) return@Button
                                    if (player.isPlaying) {
                                        player.pause()
                                    } else {
                                        if (currentPosMs >= durationMs - 20L) {
                                            player.seekTo(0L)
                                        }
                                        player.play()
                                    }
                                },
                                shape = RoundedCornerShape(CutlineRadius.Pill),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    if (isPlayerReleased) return@OutlinedButton
                                    player.pause()
                                    val target = TimelineMath.stepFrameTimeMs(
                                        currentMs = currentPosMs,
                                        deltaFrames = 1,
                                        fps = fps.toDouble(),
                                        maxDurationMs = durationMs,
                                    )
                                    currentPosMs = target
                                    player.seekTo(target)
                                },
                                shape = RoundedCornerShape(CutlineRadius.Pill),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("1к", maxLines = 1, softWrap = false)
                                Icon(Icons.Outlined.ChevronRight, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                // One-handed In/Out buttons + Segment Name
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FilledTonalButton(
                        onClick = {
                            inMs = currentPosMs
                            if (outMs <= inMs) {
                                outMs = durationMs
                            }
                            errorMessage = null
                        },
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "[ Начало (In)",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = formatSliceTimecode(inMs, fps),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    FilledTonalButton(
                        onClick = {
                            outMs = currentPosMs
                            errorMessage = null
                        },
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Конец (Out) ]",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = formatSliceTimecode(outMs, fps),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = segmentName,
                        onValueChange = { segmentName = it },
                        label = { Text("Название") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val res = onAddSegment(
                                activeAsset.id,
                                segmentName.ifBlank { "Клип ${segments.size + 1}" },
                                inMs.toULong(),
                                outMs.toULong(),
                            )
                            res.onSuccess {
                                errorMessage = null
                                val prevOut = outMs
                                inMs = prevOut.coerceAtMost(durationMs - 100L).coerceAtLeast(0L)
                                outMs = durationMs
                                segmentName = "Клип ${segments.size + 2}"
                            }.onFailure { err ->
                                errorMessage = err.message ?: "Неверный интервал"
                            }
                        },
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                    ) {
                        Text(
                            text = "+ В пул",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                val visibleSegments = remember(segments, activeAsset.id) {
                    segments.filter { it.assetId == activeAsset.id }
                }
                Text(
                    text = "Пул нарезок (${visibleSegments.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (visibleSegments.isEmpty()) {
                    Text(
                        text = "Отметьте начало и конец клипа и нажмите «+ В пул».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp),
                    ) {
                        items(visibleSegments, key = { it.id }) { seg ->
                            SegmentCard(
                                segment = seg,
                                asset = activeAsset,
                                useProxies = useProxies,
                                thumbnailCache = thumbnailCache,
                                onAddToTimeline = { onAddSegmentToTimeline(seg.id) },
                                onDelete = { onDeleteSegment(seg.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentCard(
    segment: FfiClipSegment,
    asset: FfiMediaAsset,
    useProxies: Boolean,
    thumbnailCache: ThumbnailCache,
    onAddToTimeline: () -> Unit,
    onDelete: () -> Unit,
) {
    val effectivePath = remember(asset, useProxies) {
        val proxy = asset.proxyPath
        if (useProxies && !proxy.isNullOrBlank() && File(proxy).exists()) proxy else asset.sourcePath
    }
    var thumb by remember(segment.id, effectivePath) {
        mutableStateOf<Bitmap?>(
            thumbnailCache.getCachedThumbnails(asset.id, segment.sourceInMs, segment.sourceOutMs, 3)
                .firstOrNull { it != null },
        )
    }
    LaunchedEffect(segment.id, effectivePath) {
        thumb = thumbnailCache.loadClipThumbnails(
            assetId = asset.id,
            sourcePath = effectivePath,
            sourceInMs = segment.sourceInMs,
            sourceOutMs = segment.sourceOutMs,
            count = 3,
        ).firstOrNull { it != null }
    }

    val durMs = (segment.sourceOutMs - segment.sourceInMs).toLong()
    val fps = asset.fps ?: 30f

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 56.dp, height = 42.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1A1D22)),
            ) {
                thumb?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = segment.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${formatSliceTimecode(segment.sourceInMs.toLong(), fps)} → ${formatSliceTimecode(segment.sourceOutMs.toLong(), fps)} (${durMs / 1000.0}с)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            TextButton(
                onClick = onAddToTimeline,
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(
                    text = "+ На таймлайн",
                    maxLines = 1,
                    softWrap = false,
                )
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Удалить нарезку",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun formatSliceTimecode(ms: Long, fps: Float): String {
    val safeMs = ms.coerceAtLeast(0L)
    val safeFps = if (fps.isFinite() && fps >= 1f) fps else 30f
    val totalSec = safeMs / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val frame = ((safeMs % 1000L) * safeFps / 1000f).toInt()
    return String.format(Locale.US, "%02d:%02d.%02d", mins, secs, frame)
}
