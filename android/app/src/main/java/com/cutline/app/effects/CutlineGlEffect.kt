package com.cutline.app.effects

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.cutline.app.logging.CutlineLogger
import com.cutline.app.ui.timeline.KeyframeEvaluator
import uniffi.cutline_ffi.FfiClipTransform
import uniffi.cutline_ffi.FfiEasingCurve
import uniffi.cutline_ffi.FfiEffectManifest
import uniffi.cutline_ffi.FfiEffectParamSpec
import uniffi.cutline_ffi.FfiKeyframeTrack
import uniffi.cutline_ffi.FfiTimelineClip
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

fun FfiEasingCurve.toEvaluatorCurve(): KeyframeEvaluator.Curve = when (this) {
    FfiEasingCurve.Linear -> KeyframeEvaluator.Curve.Linear
    FfiEasingCurve.EaseIn -> KeyframeEvaluator.Curve.EaseIn
    FfiEasingCurve.EaseOut -> KeyframeEvaluator.Curve.EaseOut
    FfiEasingCurve.EaseInOut -> KeyframeEvaluator.Curve.EaseInOut
    FfiEasingCurve.EaseOutExpo -> KeyframeEvaluator.Curve.EaseOutExpo
    FfiEasingCurve.EaseInExpo -> KeyframeEvaluator.Curve.EaseInExpo
    FfiEasingCurve.Overshoot -> KeyframeEvaluator.Curve.Overshoot
    is FfiEasingCurve.CubicBezier -> KeyframeEvaluator.Curve.CubicBezier(x1, y1, x2, y2)
}

fun List<FfiKeyframeTrack>.toKeyframePointMap(): Map<String, List<KeyframeEvaluator.Point>> =
    associate { tr ->
        tr.property to tr.points.map { p ->
            KeyframeEvaluator.Point(
                timeMs = p.timeMs.toLong(),
                value = p.value,
                curve = p.easing.toEvaluatorCurve(),
            )
        }
    }

/**
 * Built-in Media3 [GlEffect] applying spatial transform (`offsetX`, `offsetY`, `scale`,
 * `rotationDeg`) and `opacity` with keyframe interpolation, aspect-ratio compensation, and clean black/transparent borders.
 */
@OptIn(UnstableApi::class)
class TransformOpacityGlEffect(
    private val clipId: String,
    private val transformRef: AtomicReference<FfiClipTransform>,
    private val keyframesRef: AtomicReference<Map<String, List<KeyframeEvaluator.Point>>> =
        AtomicReference(emptyMap()),
    private val clipSpeed: Float = 1f,
    private val clipDurationTimelineMs: Long = 1L,
    private val segmentSourceOffsetMs: Long = 0L,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return TransformOpacityShaderProgram(
            useHdr = useHdr,
            clipId = clipId,
            transformRef = transformRef,
            keyframesRef = keyframesRef,
            clipSpeed = clipSpeed,
            clipDurationTimelineMs = clipDurationTimelineMs,
            segmentSourceOffsetMs = segmentSourceOffsetMs,
        )
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false
}

@OptIn(UnstableApi::class)
private class TransformOpacityShaderProgram(
    useHdr: Boolean,
    private val clipId: String,
    private val transformRef: AtomicReference<FfiClipTransform>,
    private val keyframesRef: AtomicReference<Map<String, List<KeyframeEvaluator.Point>>>,
    private val clipSpeed: Float,
    private val clipDurationTimelineMs: Long,
    private val segmentSourceOffsetMs: Long,
) : BaseGlShaderProgram(useHdr, 1) {

    private var program: GlProgram? = null
    private var passthroughProgram: GlProgram? = null
    private var compileAttempted = false
    private var currentWidth = 1
    private var currentHeight = 1

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        currentWidth = inputWidth.coerceAtLeast(1)
        currentHeight = inputHeight.coerceAtLeast(1)
        if (!compileAttempted) {
            compileAttempted = true
            passthroughProgram = runCatching {
                GlProgram(VERTEX_SHADER_ES3, PASSTHROUGH_FRAGMENT_ES3)
            }.onFailure { err ->
                CutlineLogger.e("TransformGlEffect", "Passthrough compile failed", err)
            }.getOrNull()

            program = runCatching {
                GlProgram(VERTEX_SHADER_ES3, TRANSFORM_FRAGMENT_ES3)
            }.onFailure { err ->
                CutlineLogger.e(
                    "TransformGlEffect",
                    "Transform GLSL compile failed for '$clipId'; passing through",
                    err,
                )
            }.getOrNull()
        }
        return Size(currentWidth, currentHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val base = transformRef.get()
        val kfMap = keyframesRef.get()
        val xform = if (kfMap.isEmpty()) {
            base
        } else {
            val localMs = KeyframeEvaluator.computeLocalTimelineMs(
                presentationTimeUs = presentationTimeUs,
                segmentSourceOffsetMs = segmentSourceOffsetMs,
                speed = clipSpeed,
                maxClipDurationMs = clipDurationTimelineMs,
            )
            FfiClipTransform(
                offsetX = kfMap[KeyframeEvaluator.PROP_OFFSET_X]
                    ?.let { KeyframeEvaluator.evaluateTrack(it, localMs, base.offsetX) }
                    ?: base.offsetX,
                offsetY = kfMap[KeyframeEvaluator.PROP_OFFSET_Y]
                    ?.let { KeyframeEvaluator.evaluateTrack(it, localMs, base.offsetY) }
                    ?: base.offsetY,
                scale = kfMap[KeyframeEvaluator.PROP_SCALE]
                    ?.let { KeyframeEvaluator.evaluateTrack(it, localMs, base.scale) }
                    ?: base.scale,
                rotationDeg = kfMap[KeyframeEvaluator.PROP_ROTATION]
                    ?.let { KeyframeEvaluator.evaluateTrack(it, localMs, base.rotationDeg) }
                    ?: base.rotationDeg,
                opacity = kfMap[KeyframeEvaluator.PROP_OPACITY]
                    ?.let { KeyframeEvaluator.evaluateTrack(it, localMs, base.opacity) }
                    ?: base.opacity,
            )
        }
        val isIdentity = EffectChainBuilder.isIdentityTransform(xform)
        val activeProgram = if (!isIdentity) program ?: passthroughProgram else passthroughProgram
        if (activeProgram == null) return

        try {
            activeProgram.use()
            activeProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            activeProgram.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )

            if (!isIdentity && activeProgram === program) {
                val ox = if (xform.offsetX.isFinite()) xform.offsetX.coerceIn(-2f, 2f) else 0f
                val oy = if (xform.offsetY.isFinite()) xform.offsetY.coerceIn(-2f, 2f) else 0f
                val sc = if (xform.scale.isFinite()) xform.scale.coerceIn(0.1f, 5f) else 1f
                val rot = if (xform.rotationDeg.isFinite()) xform.rotationDeg.coerceIn(-360f, 360f) else 0f
                val op = if (xform.opacity.isFinite()) xform.opacity.coerceIn(0f, 1f) else 1f

                activeProgram.setFloatsUniformIfPresent("uOffset", floatArrayOf(ox, oy))
                activeProgram.setFloatsUniformIfPresent("uScale", floatArrayOf(sc))
                activeProgram.setFloatsUniformIfPresent("uRotationDeg", floatArrayOf(rot))
                activeProgram.setFloatsUniformIfPresent("uOpacity", floatArrayOf(op))
                activeProgram.setFloatsUniformIfPresent(
                    "uResolution",
                    floatArrayOf(currentWidth.toFloat(), currentHeight.toFloat()),
                )
            }

            activeProgram.bindAttributesAndUniforms()
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: Exception) {
            CutlineLogger.e("TransformGlEffect", "drawFrame error for '$clipId'", e)
            throw VideoFrameProcessingException.from(e)
        }
    }

    override fun release() {
        super.release()
        runCatching { program?.delete() }
        runCatching { passthroughProgram?.delete() }
        program = null
        passthroughProgram = null
    }

    private companion object {
        const val VERTEX_SHADER_ES3 = """#version 300 es
in vec4 aFramePosition;
out vec2 vTexSamplingCoord;
void main() {
    gl_Position = aFramePosition;
    vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
}
"""

        const val PASSTHROUGH_FRAGMENT_ES3 = """#version 300 es
precision mediump float;
in vec2 vTexSamplingCoord;
out vec4 outColor;
uniform sampler2D uTexSampler;
void main() {
    outColor = texture(uTexSampler, clamp(vTexSamplingCoord, 0.0, 1.0));
}
"""

        const val TRANSFORM_FRAGMENT_ES3 = """#version 300 es
precision highp float;
in vec2 vTexSamplingCoord;
out vec4 outColor;
uniform sampler2D uTexSampler;
uniform vec2 uOffset;
uniform float uScale;
uniform float uRotationDeg;
uniform float uOpacity;
uniform vec2 uResolution;

void main() {
    float aspect = max(uResolution.x, 1.0) / max(uResolution.y, 1.0);
    vec2 centered = (vTexSamplingCoord - 0.5) - vec2(uOffset.x, uOffset.y);
    vec2 metric = vec2(centered.x * aspect, centered.y);

    float rad = radians(uRotationDeg);
    float c = cos(rad);
    float s = sin(rad);
    vec2 rotated = vec2(
        metric.x * c - metric.y * s,
        metric.x * s + metric.y * c
    );

    float safeScale = max(uScale, 0.05);
    vec2 scaled = rotated / safeScale;
    vec2 srcUv = vec2(scaled.x / aspect, scaled.y) + 0.5;

    float inBounds = step(0.0, srcUv.x) * step(srcUv.x, 1.0) *
                     step(0.0, srcUv.y) * step(srcUv.y, 1.0);
    vec4 tex = texture(uTexSampler, clamp(srcUv, 0.0, 1.0));
    float op = clamp(uOpacity, 0.0, 1.0);
    outColor = vec4(tex.rgb * inBounds * op, tex.a * inBounds * op);
}
"""
    }
}

/**
 * Media3 [GlEffect] executing a downloaded OpenGL ES 3.0 fragment shader (`shader.glsl`).
 *
 * Reads live parameters from [paramsRef] on every frame so UI slider drags update the
 * hardware preview in real time without rebuilding the GL pipeline.
 * If shader compilation fails on any GPU, it logs the GLSL error and safely passes frames through.
 */
@OptIn(UnstableApi::class)
class CutlineGlEffect(
    private val effectId: String,
    private val shaderGlsl: String,
    private val paramsRef: AtomicReference<FloatArray>,
    private val clipDurationSec: Float,
    private val isTransition: Boolean = false,
    private val transitionWindowStartSec: Float = 0f,
    private val transitionDurationSec: Float = 0f,
    private val isOutgoingTransition: Boolean = false,
    private val instanceId: String = "",
    private val manifestParams: List<FfiEffectParamSpec> = emptyList(),
    private val keyframesRef: AtomicReference<Map<String, List<KeyframeEvaluator.Point>>>? = null,
    private val clipSpeed: Float = 1f,
    private val clipDurationTimelineMs: Long = 1L,
    private val segmentSourceOffsetMs: Long = 0L,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return CutlineGlShaderProgram(
            useHdr = useHdr,
            effectId = effectId,
            shaderGlsl = shaderGlsl,
            paramsRef = paramsRef,
            clipDurationSec = clipDurationSec.coerceAtLeast(0.01f),
            isTransition = isTransition,
            transitionWindowStartSec = transitionWindowStartSec.coerceAtLeast(0f),
            transitionDurationSec = transitionDurationSec.coerceAtLeast(0.01f),
            isOutgoingTransition = isOutgoingTransition,
            instanceId = instanceId,
            manifestParams = manifestParams,
            keyframesRef = keyframesRef,
            clipSpeed = clipSpeed,
            clipDurationTimelineMs = clipDurationTimelineMs,
            segmentSourceOffsetMs = segmentSourceOffsetMs,
        )
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false
}

@OptIn(UnstableApi::class)
private class CutlineGlShaderProgram(
    useHdr: Boolean,
    private val effectId: String,
    private val shaderGlsl: String,
    private val paramsRef: AtomicReference<FloatArray>,
    private val clipDurationSec: Float,
    private val isTransition: Boolean,
    private val transitionWindowStartSec: Float,
    private val transitionDurationSec: Float,
    private val isOutgoingTransition: Boolean,
    private val instanceId: String,
    private val manifestParams: List<FfiEffectParamSpec>,
    private val keyframesRef: AtomicReference<Map<String, List<KeyframeEvaluator.Point>>>?,
    private val clipSpeed: Float,
    private val clipDurationTimelineMs: Long,
    private val segmentSourceOffsetMs: Long,
) : BaseGlShaderProgram(useHdr, 1) {

    private var mainProgram: GlProgram? = null
    private var passthroughProgram: GlProgram? = null
    private var compileAttempted = false
    private var currentWidth = 1
    private var currentHeight = 1

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        currentWidth = inputWidth.coerceAtLeast(1)
        currentHeight = inputHeight.coerceAtLeast(1)
        if (!compileAttempted) {
            compileAttempted = true
            passthroughProgram = runCatching {
                GlProgram(VERTEX_SHADER_ES3, PASSTHROUGH_FRAGMENT_ES3)
            }.onFailure { err ->
                CutlineLogger.e("CutlineGlEffect", "Passthrough shader compile failed", err)
            }.getOrNull()

            mainProgram = runCatching {
                GlProgram(VERTEX_SHADER_ES3, shaderGlsl)
            }.onFailure { err ->
                CutlineLogger.e(
                    "CutlineGlEffect",
                    "GLSL compile failed for '$effectId'; using pass-through",
                    err,
                )
            }.getOrNull()
        }
        return Size(currentWidth, currentHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val tSec = (presentationTimeUs.coerceAtLeast(0L) / 1_000_000.0).toFloat()
        val windowEndSec = transitionWindowStartSec + transitionDurationSec
        val withinTransitionWindow = !isTransition ||
            (tSec >= transitionWindowStartSec - 0.001f && tSec <= windowEndSec + 0.001f)

        val customProgram = if (withinTransitionWindow) mainProgram else null
        val program = customProgram ?: passthroughProgram
        if (program == null) {
            return
        }

        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )

            if (customProgram != null) {
                val progress = if (isTransition) {
                    ((tSec - transitionWindowStartSec) / transitionDurationSec).coerceIn(0f, 1f)
                } else {
                    (tSec / clipDurationSec).coerceIn(0f, 1f)
                }
                val baseParams = paramsRef.get()
                val kfMap = if (!isTransition) keyframesRef?.get() else null
                val localMs = if (!kfMap.isNullOrEmpty() && manifestParams.isNotEmpty() && instanceId.isNotEmpty()) {
                    KeyframeEvaluator.computeLocalTimelineMs(
                        presentationTimeUs = presentationTimeUs,
                        segmentSourceOffsetMs = segmentSourceOffsetMs,
                        speed = clipSpeed,
                        maxClipDurationMs = clipDurationTimelineMs,
                    )
                } else {
                    0L
                }
                customProgram.setFloatsUniformIfPresent("uTimeSec", floatArrayOf(tSec))
                customProgram.setFloatsUniformIfPresent("uDurationSec", floatArrayOf(clipDurationSec))
                customProgram.setFloatsUniformIfPresent("uProgress", floatArrayOf(progress))
                customProgram.setFloatsUniformIfPresent(
                    "uIsOutgoing",
                    floatArrayOf(if (isOutgoingTransition) 1f else 0f),
                )
                customProgram.setFloatsUniformIfPresent(
                    "uResolution",
                    floatArrayOf(currentWidth.toFloat(), currentHeight.toFloat()),
                )
                for (idx in 0 until MAX_PARAMS) {
                    val baseV = baseParams.getOrElse(idx) { 0f }
                    val spec = manifestParams.getOrNull(idx)
                    val animatedV = if (!kfMap.isNullOrEmpty() && spec != null && instanceId.isNotEmpty()) {
                        val pts = kfMap[KeyframeEvaluator.effectParamKey(instanceId, spec.key)]
                        if (!pts.isNullOrEmpty()) {
                            KeyframeEvaluator.evaluateTrack(pts, localMs, baseV)
                                .coerceIn(spec.minValue, spec.maxValue)
                        } else {
                            baseV
                        }
                    } else {
                        baseV
                    }
                    val safeV = if (animatedV.isFinite()) animatedV else 0f
                    customProgram.setFloatsUniformIfPresent("uParam$idx", floatArrayOf(safeV))
                }
            }

            program.bindAttributesAndUniforms()
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: Exception) {
            CutlineLogger.e("CutlineGlEffect", "drawFrame error for '$effectId'", e)
            throw VideoFrameProcessingException.from(e)
        }
    }

    override fun release() {
        super.release()
        runCatching { mainProgram?.delete() }
        runCatching { passthroughProgram?.delete() }
        mainProgram = null
        passthroughProgram = null
    }

    private companion object {
        const val MAX_PARAMS = 8

        const val VERTEX_SHADER_ES3 = """#version 300 es
in vec4 aFramePosition;
out vec2 vTexSamplingCoord;
void main() {
    gl_Position = aFramePosition;
    vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
}
"""

        const val PASSTHROUGH_FRAGMENT_ES3 = """#version 300 es
precision mediump float;
in vec2 vTexSamplingCoord;
out vec4 outColor;
uniform sampler2D uTexSampler;
void main() {
    outColor = texture(uTexSampler, clamp(vTexSamplingCoord, 0.0, 1.0));
}
"""
    }
}

/**
 * Shared helper building the ordered Media3 GPU [Effect] list for any clip,
 * ensuring identical rendering across live ExoPlayer preview, Work Area prerender, and final export.
 */
object EffectChainBuilder {

    const val ADJACENT_CUT_TOLERANCE_MS: Long = 60L

    fun isIdentityTransform(transform: FfiClipTransform): Boolean {
        return abs(transform.offsetX) < 1e-4f &&
            abs(transform.offsetY) < 1e-4f &&
            abs(transform.scale - 1f) < 1e-4f &&
            abs(transform.rotationDeg) < 1e-4f &&
            abs(transform.opacity - 1f) < 1e-4f
    }

    @OptIn(UnstableApi::class)
    fun buildClipEffects(
        clip: FfiTimelineClip,
        nextClipOnTrack: FfiTimelineClip?,
        installedPackages: Map<String, InstalledEffectPackage>,
        liveParamsOverride: Map<String, AtomicReference<FloatArray>> = emptyMap(),
        liveTransformOverride: Map<String, AtomicReference<FfiClipTransform>> = emptyMap(),
        liveKeyframesOverride: Map<String, AtomicReference<Map<String, List<KeyframeEvaluator.Point>>>> = emptyMap(),
        segmentSourceOffsetMs: Long = 0L,
        segmentSourceDurationMs: Long? = null,
    ): List<Effect> {
        val effects = mutableListOf<Effect>()
        val rawSpeed = clip.speed
        val speed = if (rawSpeed.isFinite()) rawSpeed.coerceIn(0.25f, 4.0f) else 1.0f
        val clipDurationTimelineMs = clip.timelineDurationMs.toLong().coerceAtLeast(1L)
        val fullClipSourceSpanMs = (clip.sourceOutMs.toLong() - clip.sourceInMs.toLong()).coerceAtLeast(1L)
        val segSpanMs = (segmentSourceDurationMs ?: fullClipSourceSpanMs).coerceAtLeast(1L)
        val clipDurationSec = segSpanMs / 1000f
        val kfRef = liveKeyframesOverride[clip.id]
            ?: AtomicReference(clip.keyframes.toKeyframePointMap())

        // 0. Built-in spatial transform & opacity first in the video chain when non-identity or keyframed
        val liveXformRef = liveTransformOverride[clip.id]
        val activeTransform = liveXformRef?.get() ?: clip.transform
        val hasTransformKeyframes = kfRef.get().keys.any { it.startsWith("transform.") }
        if (!isIdentityTransform(activeTransform) || hasTransformKeyframes) {
            effects.add(
                TransformOpacityGlEffect(
                    clipId = clip.id,
                    transformRef = liveXformRef ?: AtomicReference(clip.transform),
                    keyframesRef = kfRef,
                    clipSpeed = speed,
                    clipDurationTimelineMs = clipDurationTimelineMs,
                    segmentSourceOffsetMs = segmentSourceOffsetMs,
                ),
            )
        }

        // 1. Incoming transition on the start of this clip
        clip.transitionIn?.let { tr ->
            val pkg = installedPackages[tr.transitionId]
            if (pkg != null) {
                val transSourceDurSec = (tr.durationMs.toFloat() * speed) / 1000f
                val segStartSec = segmentSourceOffsetMs / 1000f
                if (segStartSec < transSourceDurSec) {
                    val windowStartInSeg = -segStartSec
                    val paramsRef = AtomicReference(packParams(pkg.manifest, tr.params))
                    effects.add(
                        CutlineGlEffect(
                            effectId = tr.transitionId,
                            shaderGlsl = pkg.glslSource,
                            paramsRef = paramsRef,
                            clipDurationSec = clipDurationSec,
                            isTransition = true,
                            transitionWindowStartSec = windowStartInSeg,
                            transitionDurationSec = transSourceDurSec,
                            isOutgoingTransition = false,
                        ),
                    )
                }
            }
        }

        // 2. Enabled color/stylization effects in stack order
        for (inst in clip.effects) {
            if (!inst.enabled) continue
            val pkg = installedPackages[inst.effectId] ?: continue
            val paramsRef = liveParamsOverride[inst.id]
                ?: AtomicReference(packParams(pkg.manifest, inst.params))
            effects.add(
                CutlineGlEffect(
                    effectId = inst.effectId,
                    shaderGlsl = pkg.glslSource,
                    paramsRef = paramsRef,
                    clipDurationSec = clipDurationSec,
                    isTransition = false,
                    instanceId = inst.id,
                    manifestParams = pkg.manifest.params,
                    keyframesRef = kfRef,
                    clipSpeed = speed,
                    clipDurationTimelineMs = clipDurationTimelineMs,
                    segmentSourceOffsetMs = segmentSourceOffsetMs,
                ),
            )
        }

        // 3. Mirror outgoing transition pulse at the end of clip A when adjacent clip B has transitionIn
        val nextTr = nextClipOnTrack?.transitionIn
        if (nextClipOnTrack != null && nextTr != null) {
            val clipEndMs = clip.timelineStartMs.toLong() + clip.timelineDurationMs.toLong()
            val gapMs = abs(nextClipOnTrack.timelineStartMs.toLong() - clipEndMs)
            if (gapMs <= ADJACENT_CUT_TOLERANCE_MS) {
                val pkg = installedPackages[nextTr.transitionId]
                if (pkg != null) {
                    val transSourceDurSec = ((nextTr.durationMs.toFloat() * speed) / 1000f)
                        .coerceAtMost((fullClipSourceSpanMs / 2f) / 1000f)
                    val fullStartSec = (fullClipSourceSpanMs / 1000f) - transSourceDurSec
                    val segStartSec = segmentSourceOffsetMs / 1000f
                    val segEndSec = segStartSec + clipDurationSec
                    if (segEndSec > fullStartSec && transSourceDurSec > 0.01f) {
                        val paramsRef = AtomicReference(packParams(pkg.manifest, nextTr.params))
                        effects.add(
                            CutlineGlEffect(
                                effectId = "${nextTr.transitionId}:outgoing",
                                shaderGlsl = pkg.glslSource,
                                paramsRef = paramsRef,
                                clipDurationSec = clipDurationSec,
                                isTransition = true,
                                transitionWindowStartSec = fullStartSec - segStartSec,
                                transitionDurationSec = transSourceDurSec,
                                isOutgoingTransition = true,
                            ),
                        )
                    }
                }
            }
        }

        return effects
    }

    fun packParams(manifest: FfiEffectManifest, overrides: Map<String, Float>): FloatArray {
        val arr = FloatArray(8)
        manifest.params.forEachIndexed { idx, spec ->
            if (idx < 8) {
                val raw = overrides[spec.key] ?: spec.defaultValue
                val safe = if (raw.isFinite()) raw.coerceIn(spec.minValue, spec.maxValue) else spec.defaultValue
                arr[idx] = safe
            }
        }
        return arr
    }

    fun clipEffectSignature(
        clip: FfiTimelineClip,
        nextClipOnTrack: FfiTimelineClip?,
        installedPackageVersions: Map<String, String>,
        hasLiveTransform: Boolean = false,
        hasLiveTransformKeyframes: Boolean = false,
    ): String {
        val hasTransform = hasLiveTransform ||
            hasLiveTransformKeyframes ||
            !isIdentityTransform(clip.transform) ||
            clip.keyframes.any { it.property.startsWith("transform.") }
        val fxSig = clip.effects.joinToString(",") { inst ->
            val ver = installedPackageVersions[inst.effectId] ?: "missing"
            "${inst.id}:${inst.effectId}:${inst.enabled}:$ver"
        }
        val trInSig = clip.transitionIn?.let { tr ->
            val ver = installedPackageVersions[tr.transitionId] ?: "missing"
            val p = tr.params.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
            "${tr.transitionId}:${tr.durationMs}:$ver:$p"
        } ?: "none"
        val outSig = nextClipOnTrack?.let { next ->
            val clipEnd = clip.timelineStartMs.toLong() + clip.timelineDurationMs.toLong()
            val gap = abs(next.timelineStartMs.toLong() - clipEnd)
            if (gap <= ADJACENT_CUT_TOLERANCE_MS) {
                next.transitionIn?.let { tr ->
                    val ver = installedPackageVersions[tr.transitionId] ?: "missing"
                    val p = tr.params.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
                    "${tr.transitionId}:${tr.durationMs}:$ver:$p"
                }
            } else {
                null
            }
        } ?: "none"
        return "$hasTransform|$fxSig|$trInSig|$outSig"
    }
}
