package com.cutline.app.ui.screens

import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FilterCenterFocus
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.MovieFilter
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Transform
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.cutline.app.data.ProjectRepository
import com.cutline.app.effects.EffectsRepository
import com.cutline.app.effects.toEvaluatorCurve
import com.cutline.app.logging.CutlineLogger
import com.cutline.app.media.ClipTimeProcessor
import com.cutline.app.media.ExportEngine
import com.cutline.app.media.MediaImporter
import com.cutline.app.media.PrerenderState
import com.cutline.app.media.ProxyGenerator
import com.cutline.app.media.ThumbnailCache
import com.cutline.app.media.WorkAreaPrerenderer
import com.cutline.app.playback.TimelinePlaybackController
import com.cutline.app.ui.theme.CutlinePalette
import com.cutline.app.ui.theme.CutlineRadius
import com.cutline.app.ui.timeline.KeyframeEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.cutline_ffi.FfiBeatFocus
import uniffi.cutline_ffi.FfiClipTransform
import uniffi.cutline_ffi.FfiEasingCurve
import uniffi.cutline_ffi.FfiEffectKind
import uniffi.cutline_ffi.FfiException
import uniffi.cutline_ffi.FfiMediaKind
import uniffi.cutline_ffi.FfiTimelineClip
import uniffi.cutline_ffi.FfiTrackKind
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    projectId: String,
    repository: ProjectRepository,
    onOpenLogs: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val sessionResult = remember(projectId) { repository.openSession(projectId) }
    val session = sessionResult.getOrNull()

    if (session == null) {
        SessionErrorScreen(
            errorMessage = sessionResult.exceptionOrNull()?.message ?: "Не удалось открыть проект",
            onBack = onBack,
        )
        return
    }

    val mediaImporter = remember(context) { MediaImporter(context.applicationContext) }
    val effectsRepository = remember(context) { EffectsRepository(context.applicationContext) }
    val thumbnailCache = remember { ThumbnailCache() }
    val clipTimeProcessor = remember(session, projectId) {
        ClipTimeProcessor(context.applicationContext, scope, projectId)
    }
    val playbackController = remember(session, clipTimeProcessor) {
        TimelinePlaybackController(context.applicationContext, scope, effectsRepository, clipTimeProcessor)
    }
    val prerenderer = remember(session, projectId, clipTimeProcessor) {
        WorkAreaPrerenderer(context.applicationContext, scope, projectId, effectsRepository, clipTimeProcessor)
    }
    val exportEngine = remember(session, projectId, clipTimeProcessor) {
        ExportEngine(context.applicationContext, scope, effectsRepository, clipTimeProcessor)
    }

    var installedEffects by remember(effectsRepository) {
        mutableStateOf(effectsRepository.listInstalledPackages())
    }

    var snapshot by remember(session) { mutableStateOf(session.getSnapshot()) }
    var selectedClipId by remember { mutableStateOf<String?>(null) }
    var snapEnabled by remember { mutableStateOf(true) }
    var useProxies by remember(session) { mutableStateOf(snapshot.meta.proxy.enabled) }
    var beatFocus by remember { mutableStateOf(FfiBeatFocus.BASS) }

    var isImporting by remember { mutableStateOf(false) }
    var importToTimeline by remember { mutableStateOf(true) }
    var isAnalyzingBeats by remember { mutableStateOf(false) }
    var beatError by remember { mutableStateOf<String?>(null) }

    var showBeatSheet by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var showSlicerSheet by remember { mutableStateOf(false) }
    var showProxySheet by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showTrackMenu by remember { mutableStateOf(false) }
    var showEditorMenu by remember { mutableStateOf(false) }
    var showEffectsStoreSheet by remember { mutableStateOf(false) }
    var effectsStoreInitialTab by remember { mutableStateOf(FfiEffectKind.EFFECT) }
    var showClipEffectsSheet by remember { mutableStateOf(false) }
    var showClipTransitionSheet by remember { mutableStateOf(false) }
    var transitionTargetClipId by remember { mutableStateOf<String?>(null) }
    var transitionOpenedFromSeam by remember { mutableStateOf(false) }
    var returnToTransitionAfterStore by remember { mutableStateOf(false) }
    var showTransformSheet by remember { mutableStateOf(false) }
    var curveEditorTarget by remember { mutableStateOf<CurveEditTarget?>(null) }
    var liveTransformOverride by remember { mutableStateOf<Pair<String, FfiClipTransform>?>(null) }
    var isDraggingPreviewTransform by remember { mutableStateOf(false) }
    var previewSnapGuideX by remember { mutableStateOf(false) }
    var previewSnapGuideY by remember { mutableStateOf(false) }
    var isSessionDisposed by remember(session) { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    fun autosaveAsync() {
        if (isSessionDisposed) return
        val jsonResult = runCatching { session.exportJson() }
        jsonResult.onSuccess { json ->
            scope.launch(Dispatchers.IO) {
                repository.saveProjectJson(projectId, json)
            }
        }.onFailure { err ->
            CutlineLogger.logFfiError("EditorScreen", "exportJson", err)
        }
    }

    fun refreshSnapshot(saveAfter: Boolean = false) {
        if (isSessionDisposed) return
        runCatching {
            snapshot = session.getSnapshot()
        }.onFailure { err ->
            CutlineLogger.logFfiError("EditorScreen", "getSnapshot", err)
        }
        if (saveAfter) {
            autosaveAsync()
        }
    }

    fun evaluateTransformAtLocalMs(
        clip: FfiTimelineClip,
        baseTransform: FfiClipTransform,
        localMs: Long,
    ): FfiClipTransform {
        if (clip.keyframes.isEmpty()) return baseTransform
        val tracksByProp = clip.keyframes.associateBy { it.property }
        fun eval(prop: String, fallback: Float): Float {
            val pts = tracksByProp[prop]?.points ?: return fallback
            if (pts.isEmpty()) return fallback
            return KeyframeEvaluator.evaluateTrack(
                points = pts.map { KeyframeEvaluator.Point(it.timeMs.toLong(), it.value, it.easing.toEvaluatorCurve()) },
                localMs = localMs,
                fallback = fallback,
            )
        }
        return FfiClipTransform(
            offsetX = eval(KeyframeEvaluator.PROP_OFFSET_X, baseTransform.offsetX),
            offsetY = eval(KeyframeEvaluator.PROP_OFFSET_Y, baseTransform.offsetY),
            scale = eval(KeyframeEvaluator.PROP_SCALE, baseTransform.scale),
            rotationDeg = eval(KeyframeEvaluator.PROP_ROTATION, baseTransform.rotationDeg),
            opacity = eval(KeyframeEvaluator.PROP_OPACITY, baseTransform.opacity),
        )
    }

    fun upsertClipKeyframe(
        clip: FfiTimelineClip,
        property: String,
        localMs: Long,
        value: Float,
        easing: FfiEasingCurve,
        recordHistory: Boolean,
    ) {
        runCatching {
            val safeMs = localMs.coerceIn(0L, clip.timelineDurationMs.toLong()).toULong()
            session.upsertKeyframe(clip.id, property, safeMs, value, easing, recordHistory)
            val updatedSnap = session.getSnapshot()
            snapshot = updatedSnap
            updatedSnap.tracks.asSequence().flatMap { it.clips.asSequence() }
                .firstOrNull { it.id == clip.id }
                ?.let { updatedClip ->
                    playbackController.updateLiveClipKeyframes(updatedClip.id, updatedClip.keyframes)
                }
            if (recordHistory) {
                autosaveAsync()
            }
        }.onFailure { err ->
            CutlineLogger.logFfiError("EditorScreen", "upsertKeyframe", err)
        }
    }

    fun deleteClipKeyframe(clip: FfiTimelineClip, property: String, localMs: Long) {
        runCatching {
            val safeMs = localMs.coerceIn(0L, clip.timelineDurationMs.toLong()).toULong()
            session.deleteKeyframe(clip.id, property, safeMs)
            val updatedSnap = session.getSnapshot()
            snapshot = updatedSnap
            updatedSnap.tracks.asSequence().flatMap { it.clips.asSequence() }
                .firstOrNull { it.id == clip.id }
                ?.let { updatedClip ->
                    playbackController.updateLiveClipKeyframes(updatedClip.id, updatedClip.keyframes)
                }
            autosaveAsync()
        }.onFailure { err ->
            CutlineLogger.logFfiError("EditorScreen", "deleteKeyframe", err)
        }
    }

    val proxyGenerator = remember(session, projectId) {
        ProxyGenerator(
            context = context.applicationContext,
            scope = scope,
            projectId = projectId,
            onProxyReady = { assetId, proxyPath ->
                runCatching {
                    session.setAssetProxyPath(assetId, proxyPath)
                    refreshSnapshot(saveAfter = true)
                }
            },
        )
    }

    val playheadMs by playbackController.playheadMs.collectAsState()
    val isPlaying by playbackController.isPlaying.collectAsState()
    val previewBitmap by playbackController.previewBitmap.collectAsState()
    val isVideoVisible by playbackController.isVideoVisible.collectAsState()
    val videoSurfaceReady by playbackController.videoSurfaceReady.collectAsState()
    val prerenderState by prerenderer.state.collectAsState()
    val exportState by exportEngine.state.collectAsState()
    val proxyStatuses by proxyGenerator.statuses.collectAsState()
    val timeJobs by clipTimeProcessor.states.collectAsState()

    LaunchedEffect(prerenderState) {
        val failed = prerenderState as? PrerenderState.Failed ?: return@LaunchedEffect
        snackbarHostState.showSnackbar("Ошибка предрендера: ${failed.message}")
    }

    LaunchedEffect(snapshot, useProxies, prerenderState) {
        prerenderer.invalidateIfNeeded(snapshot.timelineRevision, snapshot.workArea)
        val area = snapshot.workArea
        val ready = (prerenderState as? PrerenderState.Ready)?.takeIf {
            it.revision == snapshot.timelineRevision &&
                area != null &&
                it.startMs == area.startMs.toLong() &&
                it.endMs == area.endMs.toLong()
        }
        playbackController.updatePlaybackContext(
            nextSnapshot = snapshot,
            proxiesEnabled = useProxies,
            readyPrerender = ready,
        )
        proxyGenerator.syncInitialAssets(snapshot.assets)

        val assetsMap = snapshot.assets.associateBy { it.id }
        snapshot.tracks
            .filter { it.kind == FfiTrackKind.VIDEO }
            .flatMap { it.clips }
            .forEach { clip ->
                val asset = assetsMap[clip.assetId]
                if (clipTimeProcessor.needsProcessing(clip, asset)) {
                    clipTimeProcessor.ensureProcessed(clip, asset) {
                        playbackController.updatePlaybackContext(
                            nextSnapshot = snapshot,
                            proxiesEnabled = useProxies,
                            readyPrerender = ready,
                        )
                    }
                }
            }

        if (selectedClipId != null &&
            snapshot.tracks.none { track -> track.clips.any { it.id == selectedClipId } }
        ) {
            selectedClipId = null
        }
    }

    DisposableEffect(session) {
        onDispose {
            isSessionDisposed = true
            playbackController.release()
            prerenderer.release()
            exportEngine.release()
            proxyGenerator.release()
            clipTimeProcessor.release()
            thumbnailCache.clear()
            runCatching { session.close() }
        }
    }

    fun showError(err: Throwable) {
        CutlineLogger.e("EditorScreen", "Operation error: ${err.message}", err)
        val msg = when (err) {
            is FfiException.Validation -> err.reason
            is FfiException.Serialization -> err.reason
            is FfiException.Audio -> err.reason
            else -> err.message ?: "Ошибка операции"
        }
        scope.launch {
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun handleBackWithAutosave() {
        playbackController.pause()
        prerenderer.cancel()
        runCatching {
            val json = session.exportJson()
            repository.saveProjectJson(projectId, json)
        }
        onBack()
    }

    BackHandler {
        handleBackWithAutosave()
    }

    fun importUri(uri: Uri, kind: FfiMediaKind, placeOnTimeline: Boolean) {
        playbackController.pause()
        scope.launch {
            isImporting = true
            val imported = withContext(Dispatchers.IO) {
                mediaImporter.importMedia(projectId, uri, kind, beatFocus)
            }
            isImporting = false

            imported
                .onSuccess { media ->
                    runCatching {
                        val assetId = session.addMediaAsset(
                            kind = media.kind,
                            displayName = media.displayName,
                            sourcePath = media.localPath,
                            durationMs = media.durationMs,
                            width = media.width,
                            height = media.height,
                            fps = media.fps,
                            waveformPeaks = media.waveformPeaks,
                        )

                        if (placeOnTimeline) {
                            val targetKind = if (media.kind == FfiMediaKind.VIDEO) {
                                FfiTrackKind.VIDEO
                            } else {
                                FfiTrackKind.AUDIO
                            }
                            val currentSnap = session.getSnapshot()
                            val targetTrackId = currentSnap.tracks
                                .firstOrNull { it.kind == targetKind }
                                ?.id
                                ?: session.addTrack(targetKind)

                            val clipId = session.addClip(
                                trackId = targetTrackId,
                                assetId = assetId,
                                requestedStartMs = null,
                                sourceInMs = 0uL,
                                sourceOutMs = media.durationMs,
                                speed = 1.0f,
                            )
                            selectedClipId = clipId
                        }

                        val snapAfterAdd = session.getSnapshot()
                        val analysis = media.audioAnalysis
                        if (analysis != null && snapAfterAdd.activeBeats.isEmpty()) {
                            session.setBeatAnalysis(
                                sourceAssetId = assetId,
                                estimatedBpm = analysis.estimatedBpm,
                                rawBeats = analysis.rawBeats,
                            )
                        }

                        refreshSnapshot(saveAfter = true)

                        if (media.kind == FfiMediaKind.VIDEO && snapAfterAdd.meta.proxy.enabled) {
                            snapAfterAdd.assets.firstOrNull { it.id == assetId }?.let { createdAsset ->
                                proxyGenerator.enqueue(createdAsset, snapAfterAdd.meta.proxy)
                            }
                        }
                    }.onFailure { err ->
                        showError(err)
                    }
                }
                .onFailure { err ->
                    showError(err)
                }
        }
    }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importUri(uri, FfiMediaKind.VIDEO, placeOnTimeline = importToTimeline)
        }
    }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importUri(uri, FfiMediaKind.AUDIO, placeOnTimeline = true)
        }
    }

    val selectedClip: FfiTimelineClip? = remember(snapshot, selectedClipId) {
        if (selectedClipId == null) {
            null
        } else {
            snapshot.tracks.firstNotNullOfOrNull { track ->
                track.clips.firstOrNull { it.id == selectedClipId }
            }
        }
    }

    val selectedClipIsVideo = remember(snapshot, selectedClipId) {
        if (selectedClipId == null) {
            false
        } else {
            snapshot.tracks.any { track ->
                track.kind == FfiTrackKind.VIDEO && track.clips.any { it.id == selectedClipId }
            }
        }
    }

    val canSplitAtPlayhead = remember(selectedClip, playheadMs, snapshot.meta.fps) {
        val clip = selectedClip ?: return@remember false
        val frameMs = (1000.0 / snapshot.meta.fps.toDouble().coerceAtLeast(1.0)).toLong().coerceAtLeast(1L)
        val start = clip.timelineStartMs.toLong()
        val end = start + clip.timelineDurationMs.toLong()
        playheadMs >= start + frameMs && playheadMs <= end - frameMs
    }

    val audioAssets = remember(snapshot.assets) {
        snapshot.assets.filter { it.kind == FfiMediaKind.AUDIO }
    }
    val videoAssets = remember(snapshot.assets) {
        snapshot.assets.filter { it.kind == FfiMediaKind.VIDEO }
    }

    val isPrerenderReady = prerenderState is PrerenderState.Ready &&
        (prerenderState as PrerenderState.Ready).revision == snapshot.timelineRevision &&
        snapshot.workArea != null

    val isPlayheadInsideSelectedVideoClip = remember(selectedClip, selectedClipIsVideo, playheadMs) {
        val clip = selectedClip ?: return@remember false
        if (!selectedClipIsVideo) return@remember false
        val start = clip.timelineStartMs.toLong()
        val end = start + clip.timelineDurationMs.toLong()
        playheadMs in start until end
    }

    LaunchedEffect(selectedClipId, selectedClipIsVideo) {
        if (selectedClipId == null || !selectedClipIsVideo) {
            showTransformSheet = false
            liveTransformOverride = null
        }
    }

    BackHandler(enabled = showTransformSheet) {
        showTransformSheet = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Surface(color = CutlinePalette.BgCanvas) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .height(52.dp)
                            .padding(horizontal = 4.dp),
                    ) {
                        IconButton(
                            onClick = { handleBackWithAutosave() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "Назад",
                                modifier = Modifier.size(21.dp),
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp),
                        ) {
                            Text(
                                text = snapshot.meta.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${snapshot.meta.width}×${snapshot.meta.height} · ${snapshot.meta.fps} FPS",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = {
                                playbackController.pause()
                                runCatching {
                                    if (session.undo()) {
                                        refreshSnapshot(saveAfter = true)
                                    }
                                }.onFailure { showError(it) }
                            },
                            enabled = snapshot.canUndo,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Undo,
                                contentDescription = "Отменить",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                playbackController.pause()
                                runCatching {
                                    if (session.redo()) {
                                        refreshSnapshot(saveAfter = true)
                                    }
                                }.onFailure { showError(it) }
                            },
                            enabled = snapshot.canRedo,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Redo,
                                contentDescription = "Повторить",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = { showProxySheet = true },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.HighQuality,
                                contentDescription = "Прокси",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        TextButton(
                            onClick = {
                                playbackController.pause()
                                showExportSheet = true
                            },
                            shape = RoundedCornerShape(CutlineRadius.Pill),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Экспорт",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showEditorMenu = true },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MoreVert,
                                    contentDescription = "Меню",
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showEditorMenu,
                                onDismissRequest = { showEditorMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Биты и темп", maxLines = 1, softWrap = false) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.GraphicEq,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        showEditorMenu = false
                                        showBeatSheet = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Магазин эффектов", maxLines = 1, softWrap = false) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Storefront,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        showEditorMenu = false
                                        effectsStoreInitialTab = FfiEffectKind.EFFECT
                                        showEffectsStoreSheet = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Логи и диагностика", maxLines = 1, softWrap = false) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Terminal,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        showEditorMenu = false
                                        onOpenLogs()
                                    },
                                )
                            }
                        }
                    }
                    if (isImporting) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        },
        bottomBar = {
            val selectedAssetIsStill = selectedClip?.let { sel ->
                snapshot.assets.firstOrNull { it.id == sel.assetId }?.isStillImage == true
            } ?: false
            EditorBottomToolbar(
                selectedClip = selectedClip,
                selectedClipIsVideo = selectedClipIsVideo,
                canSplit = canSplitAtPlayhead,
                canFreeze = isPlayheadInsideSelectedVideoClip && !selectedAssetIsStill,
                showTrackMenu = showTrackMenu,
                onDismissTrackMenu = { showTrackMenu = false },
                onAddVideo = {
                    importToTimeline = true
                    videoPicker.launch(arrayOf("video/*"))
                },
                onAddAudio = { audioPicker.launch(arrayOf("audio/*")) },
                onOpenTrackMenu = { showTrackMenu = true },
                onAddTrack = { kind ->
                    showTrackMenu = false
                    runCatching {
                        session.addTrack(kind)
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onOpenSlicer = {
                    playbackController.pause()
                    showSlicerSheet = true
                },
                onOpenBeats = { showBeatSheet = true },
                onOpenStore = {
                    effectsStoreInitialTab = FfiEffectKind.EFFECT
                    showEffectsStoreSheet = true
                },
                onOpenClipEffects = {
                    showTransformSheet = false
                    installedEffects = effectsRepository.listInstalledPackages()
                    showClipEffectsSheet = true
                },
                onOpenClipTransition = {
                    showTransformSheet = false
                    transitionTargetClipId = selectedClip?.id
                    transitionOpenedFromSeam = false
                    installedEffects = effectsRepository.listInstalledPackages()
                    showClipTransitionSheet = true
                },
                onOpenTransform = {
                    showTransformSheet = !showTransformSheet
                },
                onSplitClip = {
                    val clip = selectedClip ?: return@EditorBottomToolbar
                    playbackController.pause()
                    runCatching {
                        val parts = session.splitClip(clip.id, playheadMs.toULong())
                        selectedClipId = parts.lastOrNull()
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onOpenSpeed = { showSpeedDialog = true },
                onFreezeFrame = {
                    val clip = selectedClip ?: return@EditorBottomToolbar
                    val asset = snapshot.assets.firstOrNull { it.id == clip.assetId }
                        ?: return@EditorBottomToolbar
                    playbackController.pause()
                    val atPlayheadMs = playheadMs
                    val localMs = (atPlayheadMs - clip.timelineStartMs.toLong())
                        .coerceIn(0L, clip.timelineDurationMs.toLong())
                    scope.launch {
                        runCatching {
                            val srcMs = session.mapClipTimelineToSourceMs(clip.id, localMs.toULong()).toLong()
                            val pngResult = clipTimeProcessor.extractFreezeFramePng(asset.sourcePath, srcMs)
                            val pngFile = pngResult.getOrThrow()
                            val freezeId = session.insertFreezeFrame(
                                clipId = clip.id,
                                timelineAtMs = atPlayheadMs.toULong(),
                                stillImagePath = pngFile.absolutePath,
                                durationMs = 2000uL,
                            )
                            selectedClipId = freezeId
                            refreshSnapshot(saveAfter = true)
                        }.onFailure { showError(it) }
                    }
                },
                onDuplicateClip = {
                    val clip = selectedClip ?: return@EditorBottomToolbar
                    playbackController.pause()
                    runCatching {
                        val copyId = session.duplicateClip(clip.id)
                        selectedClipId = copyId
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onDeleteClip = {
                    val clip = selectedClip ?: return@EditorBottomToolbar
                    playbackController.pause()
                    runCatching {
                        session.deleteClip(clip.id)
                        selectedClipId = null
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onClearSelection = { selectedClipId = null },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 1. Preview Area (~36% height)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.36f)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                val aspectRatio = (snapshot.meta.width.toFloat() / snapshot.meta.height.toFloat().coerceAtLeast(1f))
                    .coerceIn(0.25f, 4.0f)

                val gestureClip = selectedClip?.takeIf { selectedClipIsVideo }
                val canDragInPreview = gestureClip != null &&
                    (isPlayheadInsideSelectedVideoClip || showTransformSheet)
                val currentGestureClip by rememberUpdatedState(gestureClip)
                val currentGestureTransform by rememberUpdatedState(
                    gestureClip?.let { clip ->
                        val localMs = (playheadMs - clip.timelineStartMs.toLong())
                            .coerceIn(0L, clip.timelineDurationMs.toLong())
                        liveTransformOverride?.takeIf { it.first == clip.id }?.second
                            ?: evaluateTransformAtLocalMs(clip, clip.transform, localMs)
                    },
                )
                val currentPlayheadMs by rememberUpdatedState(playheadMs)

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(aspectRatio, matchHeightConstraintsFirst = true)
                        .clip(RoundedCornerShape(CutlineRadius.Pill))
                        .background(Color.Black, RoundedCornerShape(CutlineRadius.Pill))
                        .border(1.dp, CutlinePalette.BorderSubtle, RoundedCornerShape(CutlineRadius.Pill))
                        .pointerInput(gestureClip?.id, canDragInPreview) {
                            if (!canDragInPreview) return@pointerInput
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                val targetClip = currentGestureClip ?: return@awaitEachGesture
                                val initialTransform = currentGestureTransform ?: targetClip.transform
                                var gestureStarted = false
                                var rawX = initialTransform.offsetX
                                var rawY = initialTransform.offsetY
                                var scaleVal = initialTransform.scale
                                var rotVal = initialTransform.rotationDeg
                                val opacityVal = initialTransform.opacity
                                var wasSnappedX = false
                                var wasSnappedY = false

                                do {
                                    val event = awaitPointerEvent()
                                    val pan = event.calculatePan()
                                    val zoom = event.calculateZoom()
                                    val rot = event.calculateRotation()
                                    val moved = abs(pan.x) > 0.5f ||
                                        abs(pan.y) > 0.5f ||
                                        abs(zoom - 1f) > 0.002f ||
                                        abs(rot) > 0.1f

                                    if (moved || gestureStarted) {
                                        if (!gestureStarted) {
                                            gestureStarted = true
                                            isDraggingPreviewTransform = true
                                            playbackController.pause()
                                            runCatching { session.beginGesture() }
                                                .onFailure {
                                                    CutlineLogger.logFfiError("EditorScreen", "beginTransformGesture", it)
                                                }
                                        }
                                        val w = size.width.toFloat().coerceAtLeast(1f)
                                        val h = size.height.toFloat().coerceAtLeast(1f)
                                        rawX = (rawX + pan.x / w).coerceIn(-2f, 2f)
                                        rawY = (rawY - pan.y / h).coerceIn(-2f, 2f)
                                        if (zoom.isFinite() && zoom > 0f) {
                                            scaleVal = (scaleVal * zoom).coerceIn(0.1f, 5f)
                                        }
                                        if (rot.isFinite()) {
                                            rotVal = (rotVal + rot).coerceIn(-360f, 360f)
                                        }

                                        val snapThresh = 0.03f
                                        val snappedX = if (abs(rawX) < snapThresh) 0f else rawX
                                        val snappedY = if (abs(rawY) < snapThresh) 0f else rawY
                                        val nowSnapX = abs(rawX) < snapThresh
                                        val nowSnapY = abs(rawY) < snapThresh
                                        if ((nowSnapX && !wasSnappedX) || (nowSnapY && !wasSnappedY)) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        wasSnappedX = nowSnapX
                                        wasSnappedY = nowSnapY
                                        previewSnapGuideX = nowSnapX
                                        previewSnapGuideY = nowSnapY

                                        val updated = FfiClipTransform(
                                            offsetX = snappedX,
                                            offsetY = snappedY,
                                            scale = scaleVal,
                                            rotationDeg = rotVal,
                                            opacity = opacityVal,
                                        )
                                        liveTransformOverride = targetClip.id to updated
                                        playbackController.updateLiveClipTransform(targetClip.id, updated)
                                        val gesturePlayhead = currentPlayheadMs
                                        val gestureStart = targetClip.timelineStartMs.toLong()
                                        val gestureEnd = gestureStart + targetClip.timelineDurationMs.toLong()
                                        val gestureLocalMs = (gesturePlayhead - gestureStart)
                                            .coerceIn(0L, targetClip.timelineDurationMs.toLong())
                                        val insideClip = gesturePlayhead in gestureStart until gestureEnd
                                        val keyTracks = targetClip.keyframes.associateBy { it.property }
                                        val animatedPairs = if (insideClip) {
                                            listOf(
                                                KeyframeEvaluator.PROP_OFFSET_X to snappedX,
                                                KeyframeEvaluator.PROP_OFFSET_Y to snappedY,
                                                KeyframeEvaluator.PROP_SCALE to scaleVal,
                                                KeyframeEvaluator.PROP_ROTATION to rotVal,
                                            ).filter { (prop, _) -> keyTracks[prop]?.points?.isNotEmpty() == true }
                                        } else {
                                            emptyList()
                                        }
                                        if (animatedPairs.isNotEmpty()) {
                                            animatedPairs.forEach { (prop, propVal) ->
                                                val pts = keyTracks[prop]?.points.orEmpty()
                                                val evalPts = pts.map {
                                                    KeyframeEvaluator.Point(
                                                        it.timeMs.toLong(),
                                                        it.value,
                                                        it.easing.toEvaluatorCurve(),
                                                    )
                                                }
                                                val nearIdx = KeyframeEvaluator.findNearestPointIndex(evalPts, gestureLocalMs)
                                                val easing = nearIdx?.let { pts[it].easing } ?: FfiEasingCurve.Linear
                                                upsertClipKeyframe(
                                                    clip = targetClip,
                                                    property = prop,
                                                    localMs = gestureLocalMs,
                                                    value = propVal,
                                                    easing = easing,
                                                    recordHistory = false,
                                                )
                                            }
                                        }
                                        runCatching {
                                            session.setClipTransform(targetClip.id, updated, false)
                                        }.onFailure {
                                            CutlineLogger.logFfiError("EditorScreen", "setClipTransform", it)
                                        }
                                        event.changes.forEach { it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })

                                if (gestureStarted) {
                                    isDraggingPreviewTransform = false
                                    previewSnapGuideX = false
                                    previewSnapGuideY = false
                                    liveTransformOverride = null
                                    refreshSnapshot(saveAfter = true)
                                }
                            }
                        },
                ) {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                isOpaque = false
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    private var surface: Surface? = null
                                    override fun onSurfaceTextureAvailable(
                                        st: SurfaceTexture,
                                        w: Int,
                                        h: Int,
                                    ) {
                                        runCatching {
                                            surface?.release()
                                            val created = Surface(st)
                                            surface = created
                                            playbackController.attachVideoSurface(created)
                                        }.onFailure { err ->
                                            CutlineLogger.e("EditorScreen", "Surface attach failed", err)
                                        }
                                    }

                                    override fun onSurfaceTextureSizeChanged(
                                        st: SurfaceTexture,
                                        w: Int,
                                        h: Int,
                                    ) = Unit

                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                        playbackController.detachVideoSurface()
                                        runCatching { surface?.release() }
                                        surface = null
                                        return true
                                    }

                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = if (isVideoVisible && videoSurfaceReady) 1f else 0f
                            },
                    )

                    val bmp = previewBitmap
                    if (isVideoVisible && !videoSurfaceReady && bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    if (!isVideoVisible) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black),
                        )
                    }

                    if (isDraggingPreviewTransform && (previewSnapGuideX || previewSnapGuideY)) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val guideColor = Color(0xBBFFFFFF)
                            val strokeW = 1.dp.toPx()
                            if (previewSnapGuideX) {
                                drawLine(
                                    color = guideColor,
                                    start = Offset(size.width / 2f, 0f),
                                    end = Offset(size.width / 2f, size.height),
                                    strokeWidth = strokeW,
                                )
                            }
                            if (previewSnapGuideY) {
                                drawLine(
                                    color = guideColor,
                                    start = Offset(0f, size.height / 2f),
                                    end = Offset(size.width, size.height / 2f),
                                    strokeWidth = strokeW,
                                )
                            }
                        }
                    }
                }
            }

            // 2. Transport Bar + Work Area Pre-render Controls
            TransportAndWorkAreaBar(
                playheadMs = playheadMs,
                totalDurationMs = snapshot.totalDurationMs.toLong(),
                fps = snapshot.meta.fps,
                isPlaying = isPlaying,
                snapEnabled = snapEnabled,
                hasWorkArea = snapshot.workArea != null,
                prerenderState = prerenderState,
                isPrerenderReady = isPrerenderReady,
                onStepBack = { playbackController.stepFrames(-1) },
                onTogglePlay = { playbackController.togglePlayPause() },
                onStepForward = { playbackController.stepFrames(1) },
                onToggleSnap = { snapEnabled = !snapEnabled },
                onSetWorkAreaStart = {
                    val existingEnd = snapshot.workArea?.endMs?.toLong()
                    val start = playheadMs.coerceAtLeast(0L)
                    val end = if (existingEnd != null && existingEnd > start + 100L) {
                        existingEnd
                    } else {
                        maxOf(start + 2000L, snapshot.totalDurationMs.toLong().coerceAtLeast(start + 1000L))
                    }
                    runCatching {
                        session.setWorkArea(start.toULong(), end.toULong())
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onSetWorkAreaEnd = {
                    val existingStart = snapshot.workArea?.startMs?.toLong()
                    val end = playheadMs.coerceAtLeast(200L)
                    val start = if (existingStart != null && existingStart < end - 100L) {
                        existingStart
                    } else {
                        (end - 2000L).coerceAtLeast(0L)
                    }
                    runCatching {
                        session.setWorkArea(start.toULong(), end.toULong())
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onClearWorkArea = {
                    prerenderer.cancel()
                    runCatching {
                        session.clearWorkArea()
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onPrerenderAction = {
                    if (prerenderState is PrerenderState.Rendering) {
                        prerenderer.cancel()
                    } else {
                        playbackController.pause()
                        prerenderer.startPrerender(snapshot, useProxies)
                    }
                },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // 3. Multi-track Interactive Timeline (~64% height)
            TimelineView(
                snapshot = snapshot,
                playheadMs = playheadMs,
                selectedClipId = selectedClipId,
                snapEnabled = snapEnabled,
                useProxies = useProxies,
                prerenderReady = isPrerenderReady,
                thumbnailCache = thumbnailCache,
                timeJobs = timeJobs,
                onScrubStart = { playbackController.pause() },
                onScrubTo = { ms -> playbackController.seekTo(ms) },
                onSelectClip = { clipId -> selectedClipId = clipId },
                onToggleTrackMute = { trackId ->
                    runCatching {
                        session.toggleTrackMute(trackId)
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onDeleteTrack = { trackId ->
                    playbackController.pause()
                    runCatching {
                        val trackClips = snapshot.tracks.firstOrNull { it.id == trackId }?.clips.orEmpty()
                        if (selectedClipId != null && trackClips.any { it.id == selectedClipId }) {
                            selectedClipId = null
                        }
                        session.deleteTrack(trackId)
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onUpdateWorkArea = { startMs, endMs ->
                    runCatching {
                        session.setWorkArea(startMs, endMs)
                        refreshSnapshot(saveAfter = false)
                    }
                },
                onBeginGesture = {
                    playbackController.pause()
                    runCatching { session.beginGesture() }
                        .onFailure { CutlineLogger.logFfiError("EditorScreen", "beginGesture", it) }
                },
                onMoveClip = { clipId, targetTrackId, reqStartMs, thresholdMs ->
                    runCatching {
                        val fb = session.moveClip(
                            clipId = clipId,
                            targetTrackId = targetTrackId,
                            requestedStartMs = reqStartMs,
                            snapThresholdMs = thresholdMs,
                            playheadMs = playheadMs.toULong(),
                            recordHistory = false,
                        )
                        refreshSnapshot(saveAfter = false)
                        fb
                    }.onFailure {
                        CutlineLogger.logFfiError("EditorScreen", "moveClip", it)
                    }.getOrNull()
                },
                onTrimClip = { clipId, edge, reqMs, thresholdMs ->
                    runCatching {
                        val fb = session.trimClip(
                            clipId = clipId,
                            edge = edge,
                            requestedMs = reqMs,
                            snapThresholdMs = thresholdMs,
                            playheadMs = playheadMs.toULong(),
                            recordHistory = false,
                        )
                        refreshSnapshot(saveAfter = false)
                        fb
                    }.onFailure {
                        CutlineLogger.logFfiError("EditorScreen", "trimClip", it)
                    }.getOrNull()
                },
                onEndGesture = {
                    refreshSnapshot(saveAfter = true)
                },
                onCancelGesture = {
                    runCatching {
                        session.cancelGesture()
                        refreshSnapshot(saveAfter = false)
                    }.onFailure { CutlineLogger.logFfiError("EditorScreen", "cancelGesture", it) }
                },
                onOpenClipTransition = { clipId ->
                    showTransformSheet = false
                    transitionTargetClipId = clipId
                    transitionOpenedFromSeam = true
                    installedEffects = effectsRepository.listInstalledPackages()
                    showClipTransitionSheet = true
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.64f),
            )
        }
    }

    AnimatedVisibility(
        visible = showTransformSheet && selectedClip != null && selectedClipIsVideo,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .heightIn(max = 330.dp),
    ) {
        val activeTransformClip = selectedClip
        if (activeTransformClip != null) {
            val activeTransform = liveTransformOverride
                ?.takeIf { it.first == activeTransformClip.id }
                ?.second
                ?: activeTransformClip.transform
            val activeLocalMs = (playheadMs - activeTransformClip.timelineStartMs.toLong())
                .coerceIn(0L, activeTransformClip.timelineDurationMs.toLong())

            TransformSheet(
                clip = activeTransformClip,
                transform = activeTransform,
                localPlayheadMs = activeLocalMs,
                isPlayheadInsideClip = isPlayheadInsideSelectedVideoClip,
                onBeginDrag = {
                    playbackController.pause()
                    runCatching { session.beginGesture() }
                        .onFailure { CutlineLogger.logFfiError("EditorScreen", "beginTransformSlider", it) }
                },
                onTransformChange = { nextTransform ->
                    liveTransformOverride = activeTransformClip.id to nextTransform
                    playbackController.updateLiveClipTransform(activeTransformClip.id, nextTransform)
                    runCatching {
                        session.setClipTransform(activeTransformClip.id, nextTransform, false)
                    }.onFailure { showError(it) }
                },
                onFinishDrag = {
                    liveTransformOverride = null
                    refreshSnapshot(saveAfter = true)
                },
                onUpsertKeyframe = { property, localMs, value, easing, recordHistory ->
                    upsertClipKeyframe(activeTransformClip, property, localMs, value, easing, recordHistory)
                },
                onDeleteKeyframe = { property, localMs ->
                    deleteClipKeyframe(activeTransformClip, property, localMs)
                },
                onJumpToLocalMs = { jumpLocalMs ->
                    playbackController.pause()
                    val targetGlobalMs = (activeTransformClip.timelineStartMs.toLong() + jumpLocalMs)
                        .coerceIn(0L, snapshot.totalDurationMs.toLong())
                    playbackController.seekTo(targetGlobalMs)
                },
                onOpenCurveEditor = { property, label, keyframeIndex, currentEasing ->
                    curveEditorTarget = CurveEditTarget(
                        clipId = activeTransformClip.id,
                        property = property,
                        label = label,
                        keyframeIndex = keyframeIndex,
                        initialEasing = currentEasing,
                    )
                },
                onResetAll = {
                    playbackController.pause()
                    val identity = FfiClipTransform(0f, 0f, 1f, 0f, 1f)
                    liveTransformOverride = null
                    playbackController.updateLiveClipTransform(activeTransformClip.id, identity)
                    runCatching {
                        session.resetClipTransform(activeTransformClip.id)
                        refreshSnapshot(saveAfter = true)
                    }.onFailure { showError(it) }
                },
                onDismiss = { showTransformSheet = false },
            )
        }
    }
    }

    if (showBeatSheet) {
        val targetAsset = audioAssets.firstOrNull { it.id == snapshot.beatSourceAssetId }
            ?: audioAssets.firstOrNull()

        BeatSettingsSheet(
            beatFocus = beatFocus,
            sensitivity = snapshot.beatSensitivity,
            minIntervalMs = snapshot.beatMinIntervalMs,
            estimatedBpm = snapshot.estimatedBpm,
            activeBeatCount = snapshot.activeBeats.size,
            hasAudioAsset = targetAsset != null,
            isAnalyzing = isAnalyzingBeats,
            errorMessage = beatError,
            onFocusChange = { nextFocus ->
                beatFocus = nextFocus
                if (targetAsset != null) {
                    scope.launch {
                        isAnalyzingBeats = true
                        beatError = null
                        val res = withContext(Dispatchers.IO) {
                            mediaImporter.reanalyzeAudio(
                                sourcePath = targetAsset.sourcePath,
                                focus = nextFocus,
                            )
                        }
                        isAnalyzingBeats = false
                        res.onSuccess { analysis ->
                            runCatching {
                                session.setAssetWaveformPeaks(targetAsset.id, analysis.waveformPeaks)
                                session.setBeatAnalysis(
                                    sourceAssetId = targetAsset.id,
                                    estimatedBpm = analysis.estimatedBpm,
                                    rawBeats = analysis.rawBeats,
                                )
                                refreshSnapshot(saveAfter = true)
                            }.onFailure { err -> beatError = err.message }
                        }.onFailure { err ->
                            beatError = err.message ?: "Ошибка анализа аудио"
                        }
                    }
                }
            },
            onSensitivityChange = { next ->
                runCatching {
                    session.setBeatSensitivity(next)
                    refreshSnapshot(saveAfter = false)
                }.onFailure { showError(it) }
            },
            onSensitivityChangeFinished = { autosaveAsync() },
            onMinIntervalChange = { nextMs ->
                runCatching {
                    session.setBeatMinInterval(nextMs)
                    refreshSnapshot(saveAfter = false)
                }.onFailure { showError(it) }
            },
            onMinIntervalChangeFinished = { autosaveAsync() },
            onDismiss = {
                beatError = null
                showBeatSheet = false
            },
        )
    }

    if (showSlicerSheet) {
        SlicerSheet(
            videoAssets = videoAssets,
            segments = snapshot.segments,
            useProxies = useProxies,
            thumbnailCache = thumbnailCache,
            onImportVideo = {
                importToTimeline = false
                videoPicker.launch(arrayOf("video/*"))
            },
            onAddSegment = { assetId, name, inMs, outMs ->
                runCatching {
                    val segId = session.addSegment(assetId, name, inMs, outMs)
                    refreshSnapshot(saveAfter = true)
                    segId
                }
            },
            onAddSegmentToTimeline = { segmentId ->
                runCatching {
                    val targetTrackId = snapshot.tracks
                        .firstOrNull { it.kind == FfiTrackKind.VIDEO }
                        ?.id
                        ?: session.addTrack(FfiTrackKind.VIDEO)
                    val placedClipId = session.addSegmentToTimeline(
                        segmentId = segmentId,
                        trackId = targetTrackId,
                        startMs = playheadMs.toULong(),
                    )
                    selectedClipId = placedClipId
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onDeleteSegment = { segmentId ->
                runCatching {
                    session.deleteSegment(segmentId)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onDismiss = { showSlicerSheet = false },
        )
    }

    if (showProxySheet) {
        ProxySheet(
            proxyConfig = snapshot.meta.proxy,
            useProxiesInPreview = useProxies,
            videoAssets = videoAssets,
            statuses = proxyStatuses,
            cacheSizeBytes = proxyGenerator.cacheSizeBytes(),
            onToggleUseProxiesInPreview = { next -> useProxies = next },
            onUpdateProxyConfig = { updated ->
                runCatching {
                    session.updateProxyConfig(updated)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onRebuildProxy = { asset ->
                proxyGenerator.enqueue(asset, snapshot.meta.proxy)
            },
            onClearProxyCache = {
                proxyGenerator.clearAllProxies()
                runCatching {
                    videoAssets.forEach { asset ->
                        session.setAssetProxyPath(asset.id, null)
                    }
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onDismiss = { showProxySheet = false },
        )
    }

    if (showExportSheet) {
        ExportConfigSheet(
            snapshot = snapshot,
            exportState = exportState,
            onSaveConfig = { newConfig ->
                runCatching {
                    session.setExportConfig(newConfig)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onStartExport = { cfg, workAreaOnly ->
                playbackController.pause()
                prerenderer.cancel()
                exportEngine.startExport(snapshot, cfg, workAreaOnly)
            },
            onCancelExport = { exportEngine.cancel() },
            onResetExportState = { exportEngine.resetState() },
            onDismiss = { showExportSheet = false },
        )
    }

    if (showSpeedDialog && selectedClip != null) {
        SpeedSheet(
            clip = selectedClip,
            isVideoClip = selectedClipIsVideo,
            onApplyConstantSpeed = { newSpeed ->
                playbackController.pause()
                runCatching {
                    session.setClipSpeed(selectedClip.id, newSpeed)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onApplySpeedRamp = { points ->
                playbackController.pause()
                runCatching {
                    session.setClipSpeedRamp(selectedClip.id, points, true)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onApplySpeedPreset = { preset ->
                playbackController.pause()
                runCatching {
                    session.applySpeedPreset(selectedClip.id, preset)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onToggleReversed = { rev ->
                playbackController.pause()
                runCatching {
                    session.setClipReversed(selectedClip.id, rev)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onDismiss = { showSpeedDialog = false },
        )
    }

    if (showClipEffectsSheet && selectedClip != null && selectedClipIsVideo) {
        val effectsLocalMs = (playheadMs - selectedClip.timelineStartMs.toLong())
            .coerceIn(0L, selectedClip.timelineDurationMs.toLong())
        ClipEffectsSheet(
            clip = selectedClip,
            installedPackages = installedEffects,
            localPlayheadMs = effectsLocalMs,
            isPlayheadInsideClip = isPlayheadInsideSelectedVideoClip,
            onAddEffect = { effectId, defaults ->
                runCatching {
                    session.addClipEffect(selectedClip.id, effectId, defaults)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onToggleEffect = { instanceId ->
                runCatching {
                    session.toggleClipEffect(selectedClip.id, instanceId)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onRemoveEffect = { instanceId ->
                runCatching {
                    session.removeClipEffect(selectedClip.id, instanceId)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onBeginParamDrag = {
                runCatching { session.beginGesture() }
                    .onFailure { CutlineLogger.logFfiError("EditorScreen", "beginGesture", it) }
            },
            onChangeParam = { effectId, instanceId, key, value, allParams ->
                playbackController.updateLiveEffectParam(effectId, instanceId, allParams)
                runCatching {
                    session.setClipEffectParam(selectedClip.id, instanceId, key, value, false)
                    refreshSnapshot(saveAfter = false)
                }.onFailure { showError(it) }
            },
            onFinishParamDrag = {
                refreshSnapshot(saveAfter = true)
            },
            onUpsertKeyframe = { property, localMs, value, easing, recordHistory ->
                upsertClipKeyframe(selectedClip, property, localMs, value, easing, recordHistory)
            },
            onDeleteKeyframe = { property, localMs ->
                deleteClipKeyframe(selectedClip, property, localMs)
            },
            onJumpToLocalMs = { jumpLocalMs ->
                playbackController.pause()
                val targetGlobalMs = (selectedClip.timelineStartMs.toLong() + jumpLocalMs)
                    .coerceIn(0L, snapshot.totalDurationMs.toLong())
                playbackController.seekTo(targetGlobalMs)
            },
            onOpenCurveEditor = { property, label, keyframeIndex, currentEasing ->
                curveEditorTarget = CurveEditTarget(
                    clipId = selectedClip.id,
                    property = property,
                    label = label,
                    keyframeIndex = keyframeIndex,
                    initialEasing = currentEasing,
                )
            },
            onOpenStore = {
                showClipEffectsSheet = false
                effectsStoreInitialTab = FfiEffectKind.EFFECT
                showEffectsStoreSheet = true
            },
            onDismiss = { showClipEffectsSheet = false },
        )
    }

    val activeCurveTarget = curveEditorTarget
    if (activeCurveTarget != null) {
        CurveEditorSheet(
            propertyLabel = activeCurveTarget.label,
            initialCurve = activeCurveTarget.initialEasing,
            onSelectCurve = { nextCurve ->
                runCatching {
                    session.setKeyframeEasing(
                        clipId = activeCurveTarget.clipId,
                        property = activeCurveTarget.property,
                        keyframeIndex = activeCurveTarget.keyframeIndex.toUInt(),
                        easing = nextCurve,
                    )
                    val updatedSnap = session.getSnapshot()
                    snapshot = updatedSnap
                    updatedSnap.tracks.asSequence().flatMap { it.clips.asSequence() }
                        .firstOrNull { it.id == activeCurveTarget.clipId }
                        ?.let { updatedClip ->
                            playbackController.updateLiveClipKeyframes(updatedClip.id, updatedClip.keyframes)
                        }
                    autosaveAsync()
                    curveEditorTarget = null
                }.onFailure { showError(it) }
            },
            onDismiss = { curveEditorTarget = null },
        )
    }

    val transitionClip = remember(snapshot, transitionTargetClipId, selectedClip) {
        val targetId = transitionTargetClipId ?: selectedClip?.id
        if (targetId == null) {
            null
        } else {
            snapshot.tracks.firstNotNullOfOrNull { track ->
                if (track.kind == FfiTrackKind.VIDEO) {
                    track.clips.firstOrNull { it.id == targetId }
                } else {
                    null
                }
            }
        }
    }

    if (showClipTransitionSheet && transitionClip != null) {
        ClipTransitionSheet(
            clip = transitionClip,
            title = if (transitionOpenedFromSeam) "Переход между клипами" else "Входной переход",
            installedPackages = installedEffects,
            onApplyTransition = { transitionId, durationMs, params ->
                runCatching {
                    session.setClipTransitionIn(transitionClip.id, transitionId, durationMs, params)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onClearTransition = {
                runCatching {
                    session.clearClipTransitionIn(transitionClip.id)
                    refreshSnapshot(saveAfter = true)
                }.onFailure { showError(it) }
            },
            onOpenStore = {
                showClipTransitionSheet = false
                returnToTransitionAfterStore = true
                effectsStoreInitialTab = FfiEffectKind.TRANSITION
                showEffectsStoreSheet = true
            },
            onDismiss = { showClipTransitionSheet = false },
        )
    }

    if (showEffectsStoreSheet) {
        EffectsStoreSheet(
            repository = effectsRepository,
            initialTab = effectsStoreInitialTab,
            onPackagesChanged = {
                installedEffects = effectsRepository.listInstalledPackages()
                playbackController.reloadInstalledEffects()
            },
            onDismiss = {
                showEffectsStoreSheet = false
                if (returnToTransitionAfterStore) {
                    returnToTransitionAfterStore = false
                    installedEffects = effectsRepository.listInstalledPackages()
                    showClipTransitionSheet = true
                }
            },
        )
    }
}

@Composable
private fun TransportAndWorkAreaBar(
    playheadMs: Long,
    totalDurationMs: Long,
    fps: UInt,
    isPlaying: Boolean,
    snapEnabled: Boolean,
    hasWorkArea: Boolean,
    prerenderState: PrerenderState,
    isPrerenderReady: Boolean,
    onStepBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onStepForward: () -> Unit,
    onToggleSnap: () -> Unit,
    onSetWorkAreaStart: () -> Unit,
    onSetWorkAreaEnd: () -> Unit,
    onClearWorkArea: () -> Unit,
    onPrerenderAction: () -> Unit,
) {
    var showWorkAreaBar by remember { mutableStateOf(hasWorkArea) }
    LaunchedEffect(hasWorkArea) {
        if (hasWorkArea) showWorkAreaBar = true
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Column {
                    Text(
                        text = formatTimecode(playheadMs, fps),
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = "/ ${formatTimecode(totalDurationMs, fps)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    StepFrameButton(onStep = onStepBack) {
                        Icon(
                            imageVector = Icons.Outlined.ChevronLeft,
                            contentDescription = "Назад на 1 кадр",
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "1к",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    Surface(
                        onClick = onTogglePlay,
                        shape = RoundedCornerShape(CutlineRadius.Pill),
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                contentDescription = if (isPlaying) "Пауза" else "Воспроизведение",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    StepFrameButton(onStep = onStepForward) {
                        Text(
                            text = "1к",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Icon(
                            imageVector = Icons.Outlined.ChevronRight,
                            contentDescription = "Вперёд на 1 кадр",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        onClick = onToggleSnap,
                        shape = RoundedCornerShape(8.dp),
                        color = if (snapEnabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (snapEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FilterCenterFocus,
                                contentDescription = "Магнит",
                                tint = if (snapEnabled) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = if (snapEnabled) "Snap" else "Off",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (snapEnabled) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    Surface(
                        onClick = { showWorkAreaBar = !showWorkAreaBar },
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            showWorkAreaBar || hasWorkArea -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            when {
                                isPrerenderReady -> Color(0xFF7EC898)
                                showWorkAreaBar || hasWorkArea -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                    ) {
                        Text(
                            text = "Зона",
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                isPrerenderReady -> Color(0xFF7EC898)
                                showWorkAreaBar || hasWorkArea -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            // Collapsible compact 36dp Work Area & Pre-render strip
            AnimatedVisibility(
                visible = showWorkAreaBar,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmallChipButton(label = "[ Начало", onClick = onSetWorkAreaStart)
                        SmallChipButton(label = "Конец ]", onClick = onSetWorkAreaEnd)
                        if (hasWorkArea) {
                            SmallChipButton(label = "Сброс", onClick = onClearWorkArea)
                        }
                    }

                    val prerenderText = when (prerenderState) {
                        is PrerenderState.Rendering -> "Рендер ${prerenderState.progressPercent}% ×"
                        is PrerenderState.Ready -> if (isPrerenderReady) "Готово" else "Предрендер"
                        is PrerenderState.Failed -> "Повтор"
                        PrerenderState.Idle -> "Предрендер"
                    }

                    Spacer(modifier = Modifier.size(8.dp))

                    Surface(
                        onClick = { if (hasWorkArea) onPrerenderAction() },
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            isPrerenderReady -> Color(0xFF1E3325)
                            hasWorkArea -> MaterialTheme.colorScheme.surfaceContainerHigh
                            else -> MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isPrerenderReady) Color(0xFF7EC898) else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = if (isPrerenderReady) {
                                    Icons.Outlined.CheckCircleOutline
                                } else {
                                    Icons.Outlined.Bolt
                                },
                                contentDescription = "Предрендер зоны",
                                tint = when {
                                    isPrerenderReady -> Color(0xFF7EC898)
                                    hasWorkArea -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                },
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = prerenderText,
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    isPrerenderReady -> Color(0xFF7EC898)
                                    hasWorkArea -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                },
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepFrameButton(
    onStep: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val currentOnStep by rememberUpdatedState(onStep)
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.pointerInput(Unit) {
            coroutineScope {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    currentOnStep()
                    val repeatJob = launch {
                        delay(300L)
                        while (true) {
                            currentOnStep()
                            delay(80L)
                        }
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        repeatJob.cancel()
                    }
                }
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
private fun SmallChipButton(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(7.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun EditorBottomToolbar(
    selectedClip: FfiTimelineClip?,
    selectedClipIsVideo: Boolean,
    canSplit: Boolean,
    canFreeze: Boolean,
    showTrackMenu: Boolean,
    onDismissTrackMenu: () -> Unit,
    onAddVideo: () -> Unit,
    onAddAudio: () -> Unit,
    onOpenTrackMenu: () -> Unit,
    onAddTrack: (FfiTrackKind) -> Unit,
    onOpenSlicer: () -> Unit,
    onOpenBeats: () -> Unit,
    onOpenStore: () -> Unit,
    onOpenClipEffects: () -> Unit,
    onOpenClipTransition: () -> Unit,
    onOpenTransform: () -> Unit,
    onSplitClip: () -> Unit,
    onOpenSpeed: () -> Unit,
    onFreezeFrame: () -> Unit,
    onDuplicateClip: () -> Unit,
    onDeleteClip: () -> Unit,
    onClearSelection: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            AnimatedContent(
                targetState = (selectedClip != null) to selectedClipIsVideo,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "BottomToolbarMode",
            ) { (hasSelection, isVideoClip) ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    if (!hasSelection) {
                        ToolbarActionItem(
                            icon = Icons.Outlined.Videocam,
                            label = "+ Видео",
                            onClick = onAddVideo,
                            modifier = Modifier.widthIn(min = 58.dp).padding(horizontal = 4.dp),
                        )
                        ToolbarActionItem(
                            icon = Icons.Outlined.Audiotrack,
                            label = "+ Аудио",
                            onClick = onAddAudio,
                            modifier = Modifier.widthIn(min = 58.dp).padding(horizontal = 4.dp),
                        )
                        Box(modifier = Modifier.widthIn(min = 64.dp).padding(horizontal = 4.dp)) {
                            ToolbarActionItem(
                                icon = Icons.Outlined.Layers,
                                label = "+ Дорожка",
                                onClick = onOpenTrackMenu,
                            )
                            DropdownMenu(
                                expanded = showTrackMenu,
                                onDismissRequest = onDismissTrackMenu,
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Видеодорожка", maxLines = 1, softWrap = false) },
                                    onClick = { onAddTrack(FfiTrackKind.VIDEO) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Аудиодорожка", maxLines = 1, softWrap = false) },
                                    onClick = { onAddTrack(FfiTrackKind.AUDIO) },
                                )
                            }
                        }
                        ToolbarActionItem(
                            icon = Icons.Outlined.MovieFilter,
                            label = "Нарезка",
                            onClick = onOpenSlicer,
                            modifier = Modifier.widthIn(min = 58.dp).padding(horizontal = 4.dp),
                        )
                        ToolbarActionItem(
                            icon = Icons.Outlined.GraphicEq,
                            label = "Биты",
                            onClick = onOpenBeats,
                            modifier = Modifier.widthIn(min = 54.dp).padding(horizontal = 4.dp),
                        )
                        ToolbarActionItem(
                            icon = Icons.Outlined.Storefront,
                            label = "Магазин",
                            onClick = onOpenStore,
                            modifier = Modifier.widthIn(min = 58.dp).padding(horizontal = 4.dp),
                        )
                    } else {
                        if (isVideoClip) {
                            ToolbarActionItem(
                                icon = Icons.Outlined.AutoFixHigh,
                                label = "Эффекты",
                                onClick = onOpenClipEffects,
                                modifier = Modifier.widthIn(min = 60.dp).padding(horizontal = 4.dp),
                            )
                            ToolbarActionItem(
                                icon = Icons.AutoMirrored.Outlined.CompareArrows,
                                label = "Переход",
                                onClick = onOpenClipTransition,
                                modifier = Modifier.widthIn(min = 60.dp).padding(horizontal = 4.dp),
                            )
                            ToolbarActionItem(
                                icon = Icons.Outlined.Transform,
                                label = "Трансформ",
                                onClick = onOpenTransform,
                                modifier = Modifier.widthIn(min = 64.dp).padding(horizontal = 4.dp),
                            )
                        }
                        ToolbarActionItem(
                            icon = Icons.Outlined.ContentCut,
                            label = "Разрезать",
                            enabled = canSplit,
                            onClick = onSplitClip,
                            modifier = Modifier.widthIn(min = 62.dp).padding(horizontal = 4.dp),
                        )
                        ToolbarActionItem(
                            icon = Icons.Outlined.Speed,
                            label = "Скорость",
                            onClick = onOpenSpeed,
                            modifier = Modifier.widthIn(min = 60.dp).padding(horizontal = 4.dp),
                        )
                        if (isVideoClip) {
                            ToolbarActionItem(
                                icon = Icons.Outlined.PhotoCamera,
                                label = "Стоп-кадр",
                                enabled = canFreeze,
                                onClick = onFreezeFrame,
                                modifier = Modifier.widthIn(min = 64.dp).padding(horizontal = 4.dp),
                            )
                        }
                        ToolbarActionItem(
                            icon = Icons.Outlined.ContentCopy,
                            label = "Дубль",
                            onClick = onDuplicateClip,
                            modifier = Modifier.widthIn(min = 54.dp).padding(horizontal = 4.dp),
                        )
                        ToolbarActionItem(
                            icon = Icons.Outlined.DeleteOutline,
                            label = "Удалить",
                            tint = MaterialTheme.colorScheme.error,
                            onClick = onDeleteClip,
                            modifier = Modifier.widthIn(min = 58.dp).padding(horizontal = 4.dp),
                        )
                        ToolbarActionItem(
                            icon = Icons.Outlined.Close,
                            label = "Снять",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = onClearSelection,
                            modifier = Modifier.widthIn(min = 52.dp).padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolbarActionItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val effectiveTint = if (enabled) tint else tint.copy(alpha = 0.35f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(CutlineRadius.Pill))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = effectiveTint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 13.sp),
            color = effectiveTint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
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

private data class CurveEditTarget(
    val clipId: String,
    val property: String,
    val label: String,
    val keyframeIndex: Int,
    val initialEasing: FfiEasingCurve,
)

private fun formatTimecode(ms: Long, fps: UInt): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val safeFps = fps.toLong().coerceAtLeast(1L)
    val frame = ((safeMs % 1000L) * safeFps) / 1000L
    return String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, frame)
}
