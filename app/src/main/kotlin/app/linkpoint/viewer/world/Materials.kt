package app.linkpoint.viewer.world

import android.content.Context
import android.os.Handler
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PlanarMirrorBindingState
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SpotProjector
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrimRender
import com.google.android.filament.Engine
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.filamat.MaterialBuilder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-Kotlin safety guard and state coordinator for oriented box reflection probe parallax
 * uniforms (`uLocalProbeWeight`, `uLocalProbeCenter`, `uLocalProbeAxisX/Y/Z`,
 * `uLocalProbeHalfExtents`, `uLocalProbeParams`, `uLocalProbeMap`) on lit prim materials.
 *
 * Ensures every newly created lit prim `MaterialInstance` defaults `uLocalProbeMap` to
 * `Materials.whiteCubemap` and `uLocalProbeWeight` to `0f`, and rebinds all active and retired
 * `MaterialInstance`s back to `whiteCubemap` before any local probe cubemap is retired so
 * Filament 1.81 never aborts in `FMaterialInstance::commit()` on a dangling sampler handle.
 */
internal object LocalBoxProbeBindingLogic {
    const val PARAM_WEIGHT = "uLocalProbeWeight"
    const val PARAM_CENTER = "uLocalProbeCenter"
    const val PARAM_AXIS_X = "uLocalProbeAxisX"
    const val PARAM_AXIS_Y = "uLocalProbeAxisY"
    const val PARAM_AXIS_Z = "uLocalProbeAxisZ"
    const val PARAM_HALF_EXTENTS = "uLocalProbeHalfExtents"
    const val PARAM_PARAMS = "uLocalProbeParams"
    const val PARAM_MAP = "uLocalProbeMap"

    data class BoxProbeParamCaps(
        val hasWeight: Boolean,
        val hasCenter: Boolean,
        val hasAxisX: Boolean,
        val hasAxisY: Boolean,
        val hasAxisZ: Boolean,
        val hasHalfExtents: Boolean,
        val hasParams: Boolean,
        val hasMap: Boolean,
    ) {
        val hasBoxProbeParams: Boolean
            get() = hasWeight && hasCenter && hasAxisX && hasAxisY && hasAxisZ && hasHalfExtents && hasParams && hasMap

        companion object {
            inline fun resolve(hasParameter: (String) -> Boolean): BoxProbeParamCaps = BoxProbeParamCaps(
                hasWeight = hasParameter(PARAM_WEIGHT),
                hasCenter = hasParameter(PARAM_CENTER),
                hasAxisX = hasParameter(PARAM_AXIS_X),
                hasAxisY = hasParameter(PARAM_AXIS_Y),
                hasAxisZ = hasParameter(PARAM_AXIS_Z),
                hasHalfExtents = hasParameter(PARAM_HALF_EXTENTS),
                hasParams = hasParameter(PARAM_PARAMS),
                hasMap = hasParameter(PARAM_MAP),
            )
        }
    }

    data class BoxProbeUniforms(
        val center: Vec3,
        val axisX: Vec3,
        val axisY: Vec3,
        val axisZ: Vec3,
        val halfExtents: Vec3,
        val maxMipLevel: Float,
        val iblIntensity: Float,
        val weight: Float,
    ) {
        companion object {
            fun fromTransform(
                center: Vec3,
                rotation: Quat,
                halfExtents: Vec3,
                maxMipLevel: Float,
                iblIntensity: Float,
                weight: Float,
            ): BoxProbeUniforms = BoxProbeUniforms(
                center = center,
                axisX = rotation.rotate(Vec3(1f, 0f, 0f)).normalized(),
                axisY = rotation.rotate(Vec3(0f, 1f, 0f)).normalized(),
                axisZ = rotation.rotate(Vec3(0f, 0f, 1f)).normalized(),
                halfExtents = Vec3(
                    kotlin.math.abs(halfExtents.x).coerceAtLeast(0.01f),
                    kotlin.math.abs(halfExtents.y).coerceAtLeast(0.01f),
                    kotlin.math.abs(halfExtents.z).coerceAtLeast(0.01f),
                ),
                maxMipLevel = if (maxMipLevel.isFinite()) maxMipLevel.coerceAtLeast(0f) else 0f,
                iblIntensity = if (iblIntensity.isFinite()) iblIntensity.coerceAtLeast(0f) else 0f,
                weight = if (weight.isFinite()) weight.coerceIn(0f, 1f) else 0f,
            )
        }
    }

    inline fun <T : Any> applyBoxProbeParams(
        probeTexture: T?,
        fallbackCubemap: T,
        uniforms: BoxProbeUniforms?,
        caps: BoxProbeParamCaps,
        setFloat: (String, Float) -> Unit,
        setFloat3: (String, Float, Float, Float) -> Unit,
        setFloat4: (String, Float, Float, Float, Float) -> Unit,
        setCubemap: (String, T) -> Unit,
    ) {
        if (!caps.hasBoxProbeParams) return
        val active = probeTexture != null && uniforms != null && uniforms.weight > 1e-4f
        if (active) {
            setCubemap(PARAM_MAP, probeTexture)
            setFloat(PARAM_WEIGHT, uniforms.weight)
            setFloat3(PARAM_CENTER, uniforms.center.x, uniforms.center.y, uniforms.center.z)
            setFloat3(PARAM_AXIS_X, uniforms.axisX.x, uniforms.axisX.y, uniforms.axisX.z)
            setFloat3(PARAM_AXIS_Y, uniforms.axisY.x, uniforms.axisY.y, uniforms.axisY.z)
            setFloat3(PARAM_AXIS_Z, uniforms.axisZ.x, uniforms.axisZ.y, uniforms.axisZ.z)
            setFloat3(PARAM_HALF_EXTENTS, uniforms.halfExtents.x, uniforms.halfExtents.y, uniforms.halfExtents.z)
            setFloat4(PARAM_PARAMS, uniforms.maxMipLevel, uniforms.iblIntensity, 0f, 0f)
        } else {
            setCubemap(PARAM_MAP, fallbackCubemap)
            setFloat(PARAM_WEIGHT, 0f)
            setFloat3(PARAM_CENTER, 0f, 0f, 0f)
            setFloat3(PARAM_AXIS_X, 1f, 0f, 0f)
            setFloat3(PARAM_AXIS_Y, 0f, 1f, 0f)
            setFloat3(PARAM_AXIS_Z, 0f, 0f, 1f)
            setFloat3(PARAM_HALF_EXTENTS, 1f, 1f, 1f)
            setFloat4(PARAM_PARAMS, 0f, 0f, 0f, 0f)
        }
    }

    /**
     * Unbind every live and retired lit prim [MaterialInstance] back to [fallbackCubemap] and
     * `uLocalProbeWeight = 0f` before retiring/destroying any local probe cubemap.
     */
    inline fun <MI, T : Any> unbindAllInstancesToFallback(
        activeInstances: Iterable<MI>,
        retiredInstances: Iterable<MI>,
        fallbackCubemap: T,
        isInstanceAlive: (MI) -> Boolean,
        capsFor: (MI) -> BoxProbeParamCaps,
        setFloat: (MI, String, Float) -> Unit,
        setCubemap: (MI, String, T) -> Unit,
    ): Int {
        var unbound = 0
        for (mi in activeInstances) {
            if (!isInstanceAlive(mi)) continue
            if (!capsFor(mi).hasBoxProbeParams) continue
            setCubemap(mi, PARAM_MAP, fallbackCubemap)
            setFloat(mi, PARAM_WEIGHT, 0f)
            unbound++
        }
        for (mi in retiredInstances) {
            if (!isInstanceAlive(mi)) continue
            if (!capsFor(mi).hasBoxProbeParams) continue
            setCubemap(mi, PARAM_MAP, fallbackCubemap)
            setFloat(mi, PARAM_WEIGHT, 0f)
            unbound++
        }
        return unbound
    }
}

/** Pure-Kotlin deduplicating binding state for [Materials.bindLocalBoxProbe]. */
internal class LocalBoxProbeBindingState<T : Any> {
    var currentTexture: T? = null
        private set
    var currentUniforms: LocalBoxProbeBindingLogic.BoxProbeUniforms? = null
        private set

    val hasBoundProbe: Boolean get() = currentTexture != null && (currentUniforms?.weight ?: 0f) > 1e-4f

    fun update(
        texture: T?,
        uniforms: LocalBoxProbeBindingLogic.BoxProbeUniforms?,
    ): Boolean {
        val effectiveTex = if (texture != null && uniforms != null && uniforms.weight > 1e-4f) texture else null
        val effectiveUniforms = if (effectiveTex != null) uniforms else null
        if (effectiveTex === currentTexture && uniformsClose(effectiveUniforms, currentUniforms)) {
            return false
        }
        currentTexture = effectiveTex
        currentUniforms = effectiveUniforms
        return true
    }

    fun clear(): Boolean {
        if (currentTexture == null && currentUniforms == null) return false
        currentTexture = null
        currentUniforms = null
        return true
    }

    fun referencesAny(textures: Collection<T>): Boolean {
        val current = currentTexture ?: return false
        return textures.any { it === current }
    }

    private fun uniformsClose(
        a: LocalBoxProbeBindingLogic.BoxProbeUniforms?,
        b: LocalBoxProbeBindingLogic.BoxProbeUniforms?,
    ): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return kotlin.math.abs(a.weight - b.weight) <= 1e-3f &&
            kotlin.math.abs(a.maxMipLevel - b.maxMipLevel) <= 1e-3f &&
            kotlin.math.abs(a.iblIntensity - b.iblIntensity) <= 1e-3f &&
            vecClose(a.center, b.center) &&
            vecClose(a.axisX, b.axisX) &&
            vecClose(a.axisY, b.axisY) &&
            vecClose(a.axisZ, b.axisZ) &&
            vecClose(a.halfExtents, b.halfExtents)
    }

    private fun vecClose(a: Vec3, b: Vec3): Boolean = kotlin.math.abs(a.x - b.x) <= 1e-3f &&
        kotlin.math.abs(a.y - b.y) <= 1e-3f &&
        kotlin.math.abs(a.z - b.z) <= 1e-3f
}

/**
 * Pure-Kotlin safety guard for binding spot-projector shadow-map uniforms (`uUseProjShadowMap`,
 * `uProjLightSpaceMatrix`, `uProjShadowMap`, `uProjShadow`). Checks [hasParameter] before writing
 * each uniform so a material variant or stale `.filamat` missing shadow-map uniforms never crashes
 * Filament's native `MaterialInstance.setParameter` precondition on `doFrame`.
 */
internal object ProjectorShadowBindingLogic {
    const val PARAM_USE_SHADOW_MAP = "uUseProjShadowMap"
    const val PARAM_LIGHT_SPACE_MATRIX = "uProjLightSpaceMatrix"
    const val PARAM_SHADOW_MAP = "uProjShadowMap"
    const val PARAM_SHADOW_FALLBACK = "uProjShadow"

    data class ShadowParamCaps(
        val hasUseShadowMap: Boolean,
        val hasLightSpaceMatrix: Boolean,
        val hasShadowMap: Boolean,
        val hasShadowFallback: Boolean,
    ) {
        val hasShadowMapParams: Boolean
            get() = hasUseShadowMap && hasLightSpaceMatrix && hasShadowMap

        companion object {
            inline fun resolve(hasParameter: (String) -> Boolean): ShadowParamCaps = ShadowParamCaps(
                hasUseShadowMap = hasParameter(PARAM_USE_SHADOW_MAP),
                hasLightSpaceMatrix = hasParameter(PARAM_LIGHT_SPACE_MATRIX),
                hasShadowMap = hasParameter(PARAM_SHADOW_MAP),
                hasShadowFallback = hasParameter(PARAM_SHADOW_FALLBACK),
            )
        }
    }

    /**
     * Delta mask describing which projector shadow uniforms need to be written for a broadcast.
     * `uProjShadow` is constant (`1f`) and initialized once at `MaterialInstance` creation.
     */
    data class ShadowUpdateDelta(
        val writeUseShadowMap: Boolean = false,
        val writeLightSpaceMatrix: Boolean = false,
        val writeShadowMap: Boolean = false,
        val writeShadowFallback: Boolean = false,
    ) {
        val hasChanges: Boolean
            get() = writeUseShadowMap || writeLightSpaceMatrix || writeShadowMap || writeShadowFallback

        companion object {
            val NONE = ShadowUpdateDelta()

            /** Used once at MaterialInstance creation to initialize all shadow uniforms including `uProjShadow = 1f`. */
            val INITIALIZE = ShadowUpdateDelta(
                writeUseShadowMap = true,
                writeLightSpaceMatrix = false,
                writeShadowMap = true,
                writeShadowFallback = true,
            )

            /** Used when syncing a newly created instance to an active projector (skips constant `uProjShadow`). */
            val FULL_SYNC = ShadowUpdateDelta(
                writeUseShadowMap = true,
                writeLightSpaceMatrix = true,
                writeShadowMap = true,
                writeShadowFallback = false,
            )

            /** Used when disabling projector shadows on existing instances (skips mat4 and constant `uProjShadow`). */
            val DISABLE = ShadowUpdateDelta(
                writeUseShadowMap = true,
                writeLightSpaceMatrix = false,
                writeShadowMap = true,
                writeShadowFallback = false,
            )

            /** Legacy full write including `uProjShadow = 1f` for callers that omit [delta]. */
            val FULL_WITH_FALLBACK = ShadowUpdateDelta(
                writeUseShadowMap = true,
                writeLightSpaceMatrix = true,
                writeShadowMap = true,
                writeShadowFallback = true,
            )
        }
    }

    inline fun <T> applyShadowParams(
        shadowTexture: T?,
        fallbackTexture: T,
        lightSpaceMatrix: FloatArray?,
        caps: ShadowParamCaps,
        delta: ShadowUpdateDelta = ShadowUpdateDelta.FULL_WITH_FALLBACK,
        setFloat: (String, Float) -> Unit,
        setMat4: (String, FloatArray) -> Unit,
        setTexture: (String, T) -> Unit,
    ) {
        if (caps.hasShadowMapParams) {
            if (shadowTexture != null && lightSpaceMatrix != null && lightSpaceMatrix.size >= 16) {
                if (delta.writeUseShadowMap) {
                    setFloat(PARAM_USE_SHADOW_MAP, 1f)
                }
                if (delta.writeLightSpaceMatrix) {
                    setMat4(PARAM_LIGHT_SPACE_MATRIX, lightSpaceMatrix)
                }
                if (delta.writeShadowMap) {
                    setTexture(PARAM_SHADOW_MAP, shadowTexture)
                }
            } else {
                if (delta.writeUseShadowMap) {
                    setFloat(PARAM_USE_SHADOW_MAP, 0f)
                }
                if (delta.writeShadowMap) {
                    setTexture(PARAM_SHADOW_MAP, fallbackTexture)
                }
            }
        }
        if (caps.hasShadowFallback && delta.writeShadowFallback) {
            setFloat(PARAM_SHADOW_FALLBACK, 1f)
        }
    }

    inline fun <T> applyShadowParams(
        shadowTexture: T?,
        fallbackTexture: T,
        lightSpaceMatrix: FloatArray?,
        hasParameter: (String) -> Boolean,
        delta: ShadowUpdateDelta = ShadowUpdateDelta.FULL_WITH_FALLBACK,
        setFloat: (String, Float) -> Unit,
        setMat4: (String, FloatArray) -> Unit,
        setTexture: (String, T) -> Unit,
    ) {
        applyShadowParams(
            shadowTexture = shadowTexture,
            fallbackTexture = fallbackTexture,
            lightSpaceMatrix = lightSpaceMatrix,
            caps = ShadowParamCaps.resolve(hasParameter),
            delta = delta,
            setFloat = setFloat,
            setMat4 = setMat4,
            setTexture = setTexture,
        )
    }
}

/**
 * Pure-Kotlin safety guard for binding planar mirror uniforms (`uUseMirrorMap`, `uMirrorMatrix`,
 * `uMirrorMap`, `uMirrorStrength`). Checks [hasParameter] before writing each uniform so a
 * fallback material lacking mirror parameters never crashes Filament's native
 * `MaterialInstance.setParameter` precondition.
 */
internal object MirrorBindingLogic {
    const val PARAM_USE_MIRROR_MAP = "uUseMirrorMap"
    const val PARAM_MIRROR_MATRIX = "uMirrorMatrix"
    const val PARAM_MIRROR_MAP = "uMirrorMap"
    const val PARAM_MIRROR_STRENGTH = "uMirrorStrength"

    data class MirrorParamCaps(
        val hasUseMirrorMap: Boolean,
        val hasMirrorMatrix: Boolean,
        val hasMirrorMap: Boolean,
        val hasMirrorStrength: Boolean,
    ) {
        val hasMirrorParams: Boolean
            get() = hasUseMirrorMap && hasMirrorMatrix && hasMirrorMap

        companion object {
            inline fun resolve(hasParameter: (String) -> Boolean): MirrorParamCaps = MirrorParamCaps(
                hasUseMirrorMap = hasParameter(PARAM_USE_MIRROR_MAP),
                hasMirrorMatrix = hasParameter(PARAM_MIRROR_MATRIX),
                hasMirrorMap = hasParameter(PARAM_MIRROR_MAP),
                hasMirrorStrength = hasParameter(PARAM_MIRROR_STRENGTH),
            )
        }
    }

    inline fun <T> applyMirrorParams(
        mirrorTexture: T?,
        fallbackTexture: T,
        mirrorMatrix: FloatArray?,
        strength: Float,
        caps: MirrorParamCaps,
        setFloat: (String, Float) -> Unit,
        setMat4: (String, FloatArray) -> Unit,
        setTexture: (String, T) -> Unit,
    ) {
        if (caps.hasMirrorParams) {
            if (mirrorTexture != null && mirrorMatrix != null && mirrorMatrix.size >= 16) {
                setFloat(PARAM_USE_MIRROR_MAP, 1f)
                setMat4(PARAM_MIRROR_MATRIX, mirrorMatrix)
                setTexture(PARAM_MIRROR_MAP, mirrorTexture)
            } else {
                setFloat(PARAM_USE_MIRROR_MAP, 0f)
                setTexture(PARAM_MIRROR_MAP, fallbackTexture)
            }
        }
        if (caps.hasMirrorStrength) {
            setFloat(PARAM_MIRROR_STRENGTH, strength.coerceIn(0f, 2f))
        }
    }

    inline fun <T> applyMirrorParams(
        mirrorTexture: T?,
        fallbackTexture: T,
        mirrorMatrix: FloatArray?,
        strength: Float,
        hasParameter: (String) -> Boolean,
        setFloat: (String, Float) -> Unit,
        setMat4: (String, FloatArray) -> Unit,
        setTexture: (String, T) -> Unit,
    ) {
        applyMirrorParams(
            mirrorTexture = mirrorTexture,
            fallbackTexture = fallbackTexture,
            mirrorMatrix = mirrorMatrix,
            strength = strength,
            caps = MirrorParamCaps.resolve(hasParameter),
            setFloat = setFloat,
            setMat4 = setMat4,
            setTexture = setTexture,
        )
    }
}

/**
 * Pure-Kotlin safety guard for binding avatar Fresnel silhouette & feet-up reveal uniforms
 * (`uSilhouetteColor`, `uFillColor`, `uFresnelPower`, `uRimIntensity`, `uRevealHeight`,
 * `uRevealEdgeWidth`, `uNormalOffset`, `uLightweightMode`, `uPulsePhase`).
 * Checks [hasParameter] before writing each uniform so devices with limited uniforms or fallback
 * materials never crash Filament's native `MaterialInstance.setParameter` precondition.
 */
internal object AvatarSilhouetteBindingLogic {
    const val PARAM_SILHOUETTE_COLOR = "uSilhouetteColor"
    const val PARAM_FILL_COLOR = "uFillColor"
    const val PARAM_FRESNEL_POWER = "uFresnelPower"
    const val PARAM_RIM_INTENSITY = "uRimIntensity"
    const val PARAM_REVEAL_HEIGHT = "uRevealHeight"
    const val PARAM_REVEAL_EDGE_WIDTH = "uRevealEdgeWidth"
    const val PARAM_NORMAL_OFFSET = "uNormalOffset"
    const val PARAM_LIGHTWEIGHT_MODE = "uLightweightMode"
    const val PARAM_PULSE_PHASE = "uPulsePhase"

    const val DEFAULT_SILHOUETTE_R = 0.32f
    const val DEFAULT_SILHOUETTE_G = 0.78f
    const val DEFAULT_SILHOUETTE_B = 1.0f
    const val DEFAULT_SILHOUETTE_A = 0.90f

    const val DEFAULT_FILL_R = 0.10f
    const val DEFAULT_FILL_G = 0.24f
    const val DEFAULT_FILL_B = 0.38f
    const val DEFAULT_FILL_A = 0.22f

    private fun srgbChannelToLinear(channel: Float): Float = DynamicSH.srgbToLinear(channel.coerceIn(0f, 1f).toDouble()).toFloat()

    // Linear-space RGB equivalents of the display-sRGB defaults above for Filament's linear
    // material.baseColor, matching LitMaterial.resolveBeaconColor while keeping alpha linear.
    val DEFAULT_SILHOUETTE_LINEAR_R = srgbChannelToLinear(DEFAULT_SILHOUETTE_R)
    val DEFAULT_SILHOUETTE_LINEAR_G = srgbChannelToLinear(DEFAULT_SILHOUETTE_G)
    val DEFAULT_SILHOUETTE_LINEAR_B = srgbChannelToLinear(DEFAULT_SILHOUETTE_B)

    val DEFAULT_FILL_LINEAR_R = srgbChannelToLinear(DEFAULT_FILL_R)
    val DEFAULT_FILL_LINEAR_G = srgbChannelToLinear(DEFAULT_FILL_G)
    val DEFAULT_FILL_LINEAR_B = srgbChannelToLinear(DEFAULT_FILL_B)

    const val DEFAULT_FRESNEL_POWER = 2.6f
    const val DEFAULT_RIM_INTENSITY = 1.45f
    const val DEFAULT_REVEAL_EDGE_WIDTH = 0.14f

    data class SilhouetteParamCaps(
        val hasSilhouetteColor: Boolean,
        val hasFillColor: Boolean,
        val hasFresnelPower: Boolean,
        val hasRimIntensity: Boolean,
        val hasRevealHeight: Boolean,
        val hasRevealEdgeWidth: Boolean,
        val hasNormalOffset: Boolean,
        val hasLightweightMode: Boolean,
        val hasPulsePhase: Boolean,
    ) {
        companion object {
            inline fun resolve(hasParameter: (String) -> Boolean): SilhouetteParamCaps = SilhouetteParamCaps(
                hasSilhouetteColor = hasParameter(PARAM_SILHOUETTE_COLOR),
                hasFillColor = hasParameter(PARAM_FILL_COLOR),
                hasFresnelPower = hasParameter(PARAM_FRESNEL_POWER),
                hasRimIntensity = hasParameter(PARAM_RIM_INTENSITY),
                hasRevealHeight = hasParameter(PARAM_REVEAL_HEIGHT),
                hasRevealEdgeWidth = hasParameter(PARAM_REVEAL_EDGE_WIDTH),
                hasNormalOffset = hasParameter(PARAM_NORMAL_OFFSET),
                hasLightweightMode = hasParameter(PARAM_LIGHTWEIGHT_MODE),
                hasPulsePhase = hasParameter(PARAM_PULSE_PHASE),
            )
        }
    }

    inline fun applySilhouetteParams(
        caps: SilhouetteParamCaps,
        revealHeight: Float,
        lightweightMode: Boolean,
        normalOffset: Float,
        pulsePhase: Float,
        revealEdgeWidth: Float = DEFAULT_REVEAL_EDGE_WIDTH,
        fresnelPower: Float = DEFAULT_FRESNEL_POWER,
        rimIntensity: Float = DEFAULT_RIM_INTENSITY,
        setFloat: (String, Float) -> Unit,
        setFloat4: (String, Float, Float, Float, Float) -> Unit,
    ) {
        if (caps.hasSilhouetteColor) {
            setFloat4(
                PARAM_SILHOUETTE_COLOR,
                DEFAULT_SILHOUETTE_LINEAR_R,
                DEFAULT_SILHOUETTE_LINEAR_G,
                DEFAULT_SILHOUETTE_LINEAR_B,
                DEFAULT_SILHOUETTE_A,
            )
        }
        if (caps.hasFillColor) {
            setFloat4(
                PARAM_FILL_COLOR,
                DEFAULT_FILL_LINEAR_R,
                DEFAULT_FILL_LINEAR_G,
                DEFAULT_FILL_LINEAR_B,
                DEFAULT_FILL_A,
            )
        }
        if (caps.hasFresnelPower) {
            setFloat(PARAM_FRESNEL_POWER, fresnelPower.coerceIn(0.5f, 8.0f))
        }
        if (caps.hasRimIntensity) {
            setFloat(PARAM_RIM_INTENSITY, rimIntensity.coerceIn(0.0f, 4.0f))
        }
        if (caps.hasRevealHeight) {
            setFloat(PARAM_REVEAL_HEIGHT, revealHeight)
        }
        if (caps.hasRevealEdgeWidth) {
            setFloat(PARAM_REVEAL_EDGE_WIDTH, revealEdgeWidth.coerceIn(0.02f, 1.0f))
        }
        if (caps.hasNormalOffset) {
            setFloat(PARAM_NORMAL_OFFSET, normalOffset.coerceIn(0.0f, 0.05f))
        }
        if (caps.hasLightweightMode) {
            setFloat(PARAM_LIGHTWEIGHT_MODE, if (lightweightMode) 1.0f else 0.0f)
        }
        if (caps.hasPulsePhase) {
            setFloat(PARAM_PULSE_PHASE, pulsePhase)
        }
    }

    inline fun applySilhouetteParams(
        hasParameter: (String) -> Boolean,
        revealHeight: Float,
        lightweightMode: Boolean,
        normalOffset: Float,
        pulsePhase: Float,
        revealEdgeWidth: Float = DEFAULT_REVEAL_EDGE_WIDTH,
        fresnelPower: Float = DEFAULT_FRESNEL_POWER,
        rimIntensity: Float = DEFAULT_RIM_INTENSITY,
        setFloat: (String, Float) -> Unit,
        setFloat4: (String, Float, Float, Float, Float) -> Unit,
    ) {
        applySilhouetteParams(
            caps = SilhouetteParamCaps.resolve(hasParameter),
            revealHeight = revealHeight,
            lightweightMode = lightweightMode,
            normalOffset = normalOffset,
            pulsePhase = pulsePhase,
            revealEdgeWidth = revealEdgeWidth,
            fresnelPower = fresnelPower,
            rimIntensity = rimIntensity,
            setFloat = setFloat,
            setFloat4 = setFloat4,
        )
    }
}

/**
 * Pure-Kotlin state machine for [Materials.reproject] and [Materials.bindProjectorShadowMap].
 * Decouples projector frustum/texture updates from shadow-map bindings so calling
 * `reproject(projector, texture)` on stationary frames preserves the active shadow map and
 * skips all lit-instance broadcasts, while shadow redraws write only changed uniforms.
 */
internal class ProjectorUniformState<T : Any> {
    var hasAppliedProjector: Boolean = false
        private set
    var lastAppliedProjector: SpotProjector? = null
        private set
    var currentProjectorTexture: T? = null
        private set
    var currentProjectorRequiresShaderSrgbDecode: Boolean = false
        private set
    var currentProjectorShadowTexture: T? = null
        private set
    var hasProjectorShadowMatrix: Boolean = false
        private set
    val currentProjectorLightSpaceMatrix: FloatArray = FloatArray(16)
    var lastShadowDelta: ProjectorShadowBindingLogic.ShadowUpdateDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
        private set

    enum class ReprojectAction {
        NONE,
        APPLY_PROJECTOR_ONLY,
        APPLY_PROJECTOR_AND_SHADOW,
        APPLY_SHADOW_ONLY,
    }

    val hasBoundShadow: Boolean
        get() = currentProjectorShadowTexture != null && hasProjectorShadowMatrix

    fun boundLightSpaceMatrixOrNull(): FloatArray? = if (hasProjectorShadowMatrix) currentProjectorLightSpaceMatrix else null

    fun updateProjector(
        projector: SpotProjector?,
        validTexture: T?,
        updateShadow: Boolean = false,
        validShadowTexture: T? = null,
        lightSpaceMatrix: FloatArray? = null,
        isTextureValid: (T) -> Boolean = { true },
        requiresShaderSrgbDecode: Boolean = false,
    ): ReprojectAction {
        val active = projector != null && validTexture != null
        val effectiveProjector = if (active) projector else null
        val effectiveTexture = if (active) validTexture else null
        val effectiveRequiresShaderSrgbDecode = active && requiresShaderSrgbDecode
        val projectorChanged = !hasAppliedProjector ||
            lastAppliedProjector != effectiveProjector ||
            currentProjectorTexture !== effectiveTexture ||
            currentProjectorRequiresShaderSrgbDecode != effectiveRequiresShaderSrgbDecode

        if (!active) {
            val shadowWasBound = currentProjectorShadowTexture != null || hasProjectorShadowMatrix
            if (!projectorChanged && !shadowWasBound) {
                lastShadowDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
                return ReprojectAction.NONE
            }
            hasAppliedProjector = true
            lastAppliedProjector = null
            currentProjectorTexture = null
            currentProjectorRequiresShaderSrgbDecode = false
            currentProjectorShadowTexture = null
            hasProjectorShadowMatrix = false
            lastShadowDelta = if (shadowWasBound) {
                ProjectorShadowBindingLogic.ShadowUpdateDelta.DISABLE
            } else {
                ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
            }
            return ReprojectAction.APPLY_PROJECTOR_AND_SHADOW
        }

        if (!updateShadow) {
            val staleShadow = currentProjectorShadowTexture?.let { !isTextureValid(it) } == true
            if (staleShadow) {
                currentProjectorShadowTexture = null
                hasProjectorShadowMatrix = false
                lastShadowDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.DISABLE
            } else {
                lastShadowDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
            }
            if (!projectorChanged) {
                return if (staleShadow) ReprojectAction.APPLY_SHADOW_ONLY else ReprojectAction.NONE
            }
            hasAppliedProjector = true
            lastAppliedProjector = effectiveProjector
            currentProjectorTexture = effectiveTexture
            currentProjectorRequiresShaderSrgbDecode = effectiveRequiresShaderSrgbDecode
            return if (staleShadow) ReprojectAction.APPLY_PROJECTOR_AND_SHADOW else ReprojectAction.APPLY_PROJECTOR_ONLY
        }

        val effectiveShadow = if (lightSpaceMatrix != null && lightSpaceMatrix.size >= 16) {
            validShadowTexture
        } else {
            null
        }
        val effectiveMatrix = if (effectiveShadow != null) lightSpaceMatrix else null
        val delta = computeShadowDelta(effectiveShadow, effectiveMatrix)
        lastShadowDelta = delta

        if (!projectorChanged && !delta.hasChanges) {
            return ReprojectAction.NONE
        }

        hasAppliedProjector = true
        lastAppliedProjector = effectiveProjector
        currentProjectorTexture = effectiveTexture
        currentProjectorRequiresShaderSrgbDecode = effectiveRequiresShaderSrgbDecode
        applyShadowState(effectiveShadow, effectiveMatrix)
        return if (projectorChanged) {
            ReprojectAction.APPLY_PROJECTOR_AND_SHADOW
        } else {
            ReprojectAction.APPLY_SHADOW_ONLY
        }
    }

    fun updateShadowMapDelta(
        validShadowTexture: T?,
        lightSpaceMatrix: FloatArray?,
    ): ProjectorShadowBindingLogic.ShadowUpdateDelta {
        val effectiveShadow = if (
            lastAppliedProjector != null &&
            currentProjectorTexture != null &&
            lightSpaceMatrix != null &&
            lightSpaceMatrix.size >= 16
        ) {
            validShadowTexture
        } else {
            null
        }
        val effectiveMatrix = if (effectiveShadow != null) lightSpaceMatrix else null
        val delta = computeShadowDelta(effectiveShadow, effectiveMatrix)
        lastShadowDelta = delta
        if (!delta.hasChanges) return delta

        applyShadowState(effectiveShadow, effectiveMatrix)
        return delta
    }

    fun updateShadowMap(
        validShadowTexture: T?,
        lightSpaceMatrix: FloatArray?,
    ): Boolean = updateShadowMapDelta(validShadowTexture, lightSpaceMatrix).hasChanges

    private fun computeShadowDelta(
        effectiveShadow: T?,
        effectiveMatrix: FloatArray?,
    ): ProjectorShadowBindingLogic.ShadowUpdateDelta {
        val wasEnabled = hasBoundShadow
        val nowEnabled = effectiveShadow != null && effectiveMatrix != null
        val enabledChanged = nowEnabled != wasEnabled
        val textureChanged = effectiveShadow !== currentProjectorShadowTexture
        val matrixChanged = nowEnabled && (
            !hasProjectorShadowMatrix ||
                !matricesClose(currentProjectorLightSpaceMatrix, effectiveMatrix)
            )
        return ProjectorShadowBindingLogic.ShadowUpdateDelta(
            writeUseShadowMap = enabledChanged,
            writeLightSpaceMatrix = matrixChanged,
            writeShadowMap = textureChanged || enabledChanged,
            writeShadowFallback = false,
        )
    }

    private fun applyShadowState(
        effectiveShadow: T?,
        effectiveMatrix: FloatArray?,
    ) {
        currentProjectorShadowTexture = effectiveShadow
        if (effectiveMatrix != null) {
            effectiveMatrix.copyInto(currentProjectorLightSpaceMatrix, destinationOffset = 0, startIndex = 0, endIndex = 16)
            hasProjectorShadowMatrix = true
        } else {
            hasProjectorShadowMatrix = false
        }
    }

    fun onProjectorTextureReplaced(
        validReplacement: T?,
        replacementRequiresShaderSrgbDecode: Boolean = false,
    ) {
        currentProjectorTexture = validReplacement
        currentProjectorRequiresShaderSrgbDecode = validReplacement != null && replacementRequiresShaderSrgbDecode
        if (validReplacement == null) {
            lastAppliedProjector = null
            currentProjectorShadowTexture = null
            hasProjectorShadowMatrix = false
            lastShadowDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
        }
    }

    fun clear() {
        hasAppliedProjector = false
        lastAppliedProjector = null
        currentProjectorTexture = null
        currentProjectorRequiresShaderSrgbDecode = false
        currentProjectorShadowTexture = null
        hasProjectorShadowMatrix = false
        lastShadowDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
    }

    companion object {
        fun matricesClose(a: FloatArray, b: FloatArray): Boolean {
            for (i in 0 until 16) {
                if (kotlin.math.abs(a[i] - b[i]) > 1e-5f) return false
            }
            return true
        }
    }
}

/** How the world is lit. Replaced by the region's environment when one is known. */
class Lighting(
    /** Direction towards the light, world space (Z up). */
    var lightDir: FloatArray = floatArrayOf(0.4f, 0.3f, 0.85f),
    var lightColor: FloatArray = floatArrayOf(0.8f, 0.78f, 0.72f),
    var ambient: FloatArray = floatArrayOf(0.35f, 0.38f, 0.45f),
    var sky: FloatArray = floatArrayOf(0.36f, 0.56f, 0.86f),
    /**
     * Water-fog colour, sRGB as parsed from the water settings (design §6,
     * underwater bullet; session 247, E-4) — the shaders linearise it, as the
     * viewer does (`srgb_to_linear(kc.rgb)`, `waterFogF.glsl:73`). Default is
     * `Env.DEFAULT_WATER.fogColor`.
     */
    var fogColor: FloatArray = floatArrayOf(0.0156f, 0.149f, 0.2509f),
    /**
     * Water-fog density, already modified for the underwater state
     * (`WaterFog.modifiedWaterFogDensity` — the viewer's
     * `getModifiedWaterFogDensity`, `llsettingswater.cpp:378-401`). Default is
     * `Env.DEFAULT_WATER.fogDensity` (2.0; the default fogMod 0.25 only
     * changes it underwater).
     */
    var fogDensity: Float = 2.0f,
    /** `waterFogKS = 1 / max(lightDir.z, 0.3)` (`llsettingsvo.cpp:1123`). */
    var fogKS: Float = 1.0f / 0.85f,
    /** Region water height (RegionHandshake, default 20). */
    var waterHeight: Float = 20.0f,
)

/**
 * Pure-Kotlin dirty cache for the four environment water-fog uniforms
 * (`uWaterFogColor`, `uWaterFogDensity`, `uWaterFogKS`, `uWaterHeight`).
 * Eye position is read directly in-shader via Filament's `getWorldCameraPosition()`,
 * so camera movement never invalidates this cache.
 */
internal class WaterFogStateCache {
    var ready: Boolean = false
        private set
    val color = FloatArray(3)
    var density: Float = 0f
        private set
    var ks: Float = 0f
        private set
    var waterHeight: Float = 0f
        private set

    /** Returns `true` and updates cached values if any fog uniform changed beyond epsilon. */
    fun updateIfChanged(l: Lighting): Boolean {
        if (ready &&
            kotlin.math.abs(color[0] - l.fogColor[0]) < 1e-4f &&
            kotlin.math.abs(color[1] - l.fogColor[1]) < 1e-4f &&
            kotlin.math.abs(color[2] - l.fogColor[2]) < 1e-4f &&
            kotlin.math.abs(density - l.fogDensity) < 1e-4f &&
            kotlin.math.abs(ks - l.fogKS) < 1e-4f &&
            kotlin.math.abs(waterHeight - l.waterHeight) < 1e-4f
        ) {
            return false
        }
        ready = true
        color[0] = l.fogColor[0]
        color[1] = l.fogColor[1]
        color[2] = l.fogColor[2]
        density = l.fogDensity
        ks = l.fogKS
        waterHeight = l.waterHeight
        return true
    }
}

/**
 * The lit-material selection rule (design §6, Lumiya P3 s31 splice step 5, step 6):
 * which faces the Filament `lit` material serves and which stay on the hand-rolled
 * unlit model. Pure Kotlin over [FaceAppearance] + the resolved alpha mode, so it is
 * unit-tested on the JVM (LitMaterialTest).
 *
 * A face takes the lit path only when the unlit model has nothing it needs: not
 * fullbright (lighting must not touch it). Glow is an emissive term now, not an
 * exclusion (design §6, E-5 emissive-alpha + PASS_GLOW, session 258): a glowing
 * opaque face stays lit — the viewer's both-passes shape, normal pool plus
 * `PASS_GLOW`/`PASS_GLTF_GLOW` (`llvovolume.cpp:6940–6950`) — with the TE glow
 * as an emissive additive in `prim_lit.mat` (`uGlow`), so the fragment exceeds
 * 1.0 and the Filament bloom threshold fires. A glowing MASK face cannot take
 * the masked variant (`canRenderAsMask` fails on glow, `llface.cpp:1192–1194` —
 * "glowing masks are hard to implement - don't mask"): the viewer routes it to
 * the alpha list, and the trunk routes it UNLIT, where `prim_blend` already
 * carries `uGlow` — the trunk analogue of the alpha pool's second draw.
 * The alpha mode then picks the variant (design §6, step 6; pinned official viewer
 * cf58687, llvovolume.cpp:5932–5935 forces OPAQUE and MASK into the opaque PBR pool,
 * BLEND keeps the alpha pool): MASK takes the masked lit variant regardless of the
 * TE alpha (the viewer's pool forcing); BLEND stays unlit (no lit blend variant —
 * the viewer's own BLEND shader, pbralphaF.glsl, is a magenta debug stub at this
 * commit); OPAQUE takes the opaque lit variant only when the face is actually opaque
 * (the old rule). Avatar placeholders are routed to the unlit path by the caller,
 * not by this rule.
 */
object LitMaterial {
    /**
     * Roughness until a PBR material asset or override supplies a real value.
     * Pinned by spec-capture (session 182): the official viewer's LLGLTFMaterial
     * constructor sets mMetallicFactor = mRoughnessFactor = 1.f (indra/llprimitive/
     * llgltfmaterial.cpp, pinned commit cf5868712b8a6cad93f7bdca550206a318f6c7fa;
     * the getDefault* accessors "MUST match the GLTF specification"). Base colour
     * (1,1,1,1), emissive (0,0,0), alpha cutoff 0.5, alpha mode OPAQUE,
     * double-sided false, texture transform identity — same source.
     */
    const val ROUGHNESS_DEFAULT = 1.0f

    /** Metallic until a PBR material asset or override supplies a real value (same pinned source as [ROUGHNESS_DEFAULT]). */
    const val METALLIC_DEFAULT = 1.0f

    /**
     * Matte dielectric fallback for legacy (non-PBR) Second Life prims rendered
     * through the lit Filament shaders when no glTF material asset or override is
     * present (`pbr == null`). Keeps `metallic = 0.0f` so non-PBR wood, stone,
     * buildings, and foliage do not render as solid metal (glTF `sDefault` has
     * `metallic = 1.0f`).
     */
    val LEGACY_PRIM_PBR = ResolvedPbr(
        baseColor = floatArrayOf(1f, 1f, 1f, 1f),
        metallic = 0.0f,
        roughness = 0.85f,
        emissive = floatArrayOf(0f, 0f, 0f),
        alphaMode = AlphaMode.OPAQUE,
        alphaCutoff = 0.5f,
        doubleSided = false,
        textures = emptyMap(),
        transforms = emptyMap(),
    )

    /**
     * Matte dielectric fallback for non-PBR BoM / GPU-skinned avatar skin and clothing faces
     * (`metallic = 0.0f`, slightly smoother than raw prims).
     */
    val AVATAR_SKIN_PBR = ResolvedPbr(
        baseColor = floatArrayOf(1f, 1f, 1f, 1f),
        metallic = 0.0f,
        roughness = 0.78f,
        emissive = floatArrayOf(0f, 0f, 0f),
        alphaMode = AlphaMode.OPAQUE,
        alphaCutoff = 0.5f,
        doubleSided = false,
        textures = emptyMap(),
        transforms = emptyMap(),
    )

    const val OCCLUSION_MODE_NONE: Float = 0f
    const val OCCLUSION_MODE_PACKED_ORM: Float = 1f
    const val OCCLUSION_MODE_SEPARATE: Float = 2f

    /**
     * Resolve the 3-mode `uUseOcclusionMap` flag for Filament lit prim shaders:
     * - `0f` ([OCCLUSION_MODE_NONE]): no occlusion texture, legacy specular mode, or zero strength.
     * - `1f` ([OCCLUSION_MODE_PACKED_ORM]): occlusion shares the bound MR texture and KHR transform
     *   (reuses `mr.r` with zero extra texture fetches).
     * - `2f` ([OCCLUSION_MODE_SEPARATE]): separate or standalone occlusion texture/transform bound
     *   on `uOcclusionMap`.
     */
    fun resolveOcclusionMode(
        hasLegacySpecular: Boolean,
        occlusionStrength: Float,
        mrNative: Long,
        khrMr: TextureTransform,
        occlusionNative: Long,
        khrOcclusion: TextureTransform,
    ): Float {
        if (hasLegacySpecular || occlusionNative == 0L || occlusionStrength <= 0f) {
            return OCCLUSION_MODE_NONE
        }
        if (mrNative != 0L && occlusionNative == mrNative && khrOcclusion == khrMr) {
            return OCCLUSION_MODE_PACKED_ORM
        }
        return OCCLUSION_MODE_SEPARATE
    }

    /** Which material serves a face: unlit hand-rolled, opaque lit, masked lit, or transparent lit blend. */
    enum class LitVariant { UNLIT, OPAQUE, MASKED, BLEND }

    fun litVariant(
        app: FaceAppearance,
        blend: Boolean,
        alphaMode: AlphaMode = AlphaMode.OPAQUE,
        allowLitBlend: Boolean = true,
    ): LitVariant {
        if (app.fullbright) return LitVariant.UNLIT
        return when (alphaMode) {
            // prim_lit_mask carries uGlow as an emissive additive, so glowing MASK faces
            // retain PBR lighting and trigger bloom without falling back to prim_blend.
            AlphaMode.MASK -> LitVariant.MASKED

            AlphaMode.BLEND -> if (allowLitBlend) LitVariant.BLEND else LitVariant.UNLIT

            AlphaMode.OPAQUE -> when {
                !blend && app.color[3] >= 0.99f -> LitVariant.OPAQUE
                allowLitBlend -> LitVariant.BLEND
                else -> LitVariant.UNLIT
            }
        }
    }

    /**
     * The viewer's `minimum_alpha` uniform for a resolved material (design §6,
     * step 6; pinned llfetchedgltfmaterial.cpp bind, :88–94): the cutoff, but
     * ONLY for MASK — OPAQUE and BLEND get −1.0, which can never discard (alpha
     * ≥ 0). The trunk's masked variant does the discard with Filament's own
     * masked blending instead of a uniform, so this is the documented mapping
     * (and the JVM-tested pin of it), not a shader input.
     */
    fun minimumAlpha(alphaMode: AlphaMode, alphaCutoff: Float): Float = if (alphaMode == AlphaMode.MASK) alphaCutoff else -1.0f

    fun shouldUseLit(app: FaceAppearance, blend: Boolean): Boolean = litVariant(app, blend) != LitVariant.UNLIT

    private fun srgbChannelToLinear(channel: Float): Float = DynamicSH.srgbToLinear(channel.coerceIn(0f, 1f).toDouble()).toFloat()

    /**
     * Computes the effective linear-space RGBA `uColor` uniform for a lit face by
     * linearizing the display-sRGB TextureEntry face colour (`app.color[0..2]`,
     * clamped to `0f..1f`) with the IEC 61966-2-1 sRGB EOTF via
     * [DynamicSH.srgbToLinear] before multiplying with the linear resolved PBR
     * `baseColorFactor` (`resolved.baseColor[0..2]`). Alpha (`app.color[3]` and
     * `resolved.baseColor[3]`) stays linear so masked and blended glTF materials
     * honour exact alpha math.
     */
    fun resolveLitColor(app: FaceAppearance, resolved: ResolvedPbr): FloatArray = floatArrayOf(
        srgbChannelToLinear(app.color[0]) * resolved.baseColor[0],
        srgbChannelToLinear(app.color[1]) * resolved.baseColor[1],
        srgbChannelToLinear(app.color[2]) * resolved.baseColor[2],
        app.color[3] * resolved.baseColor.getOrElse(3) { 1f },
    )

    /**
     * Computes the effective linear-space RGBA `uColor` uniform for an opaque
     * planar mirror face (`prim_mirror.mat`) by linearizing the display-sRGB
     * TextureEntry face colour (`app.color[0..2]`, clamped to `0f..1f`) with
     * the IEC 61966-2-1 sRGB EOTF via [DynamicSH.srgbToLinear] and fixing
     * alpha to `1f` for opaque blending.
     */
    fun resolveMirrorColor(app: FaceAppearance): FloatArray = floatArrayOf(
        srgbChannelToLinear(app.color[0]),
        srgbChannelToLinear(app.color[1]),
        srgbChannelToLinear(app.color[2]),
        1f,
    )

    /**
     * Computes the linear-space RGBA `beamColor` uniform for `beacon.mat` by
     * linearizing display-sRGB RGB channels (clamped to `0f..1f`) with the
     * IEC 61966-2-1 sRGB EOTF via [DynamicSH.srgbToLinear] while keeping alpha
     * linear (clamped to `0f..1f`).
     */
    fun resolveBeaconColor(r: Float, g: Float, b: Float, a: Float): FloatArray = floatArrayOf(
        srgbChannelToLinear(r),
        srgbChannelToLinear(g),
        srgbChannelToLinear(b),
        a.coerceIn(0f, 1f),
    )

    /**
     * Computes the effective linear-space RGB `uEmissive` uniform by multiplying
     * `resolved.emissive` by `resolved.emissiveStrength` (from
     * `KHR_materials_emissive_strength`) on the CPU so HDR values > 1.0 trigger
     * Filament bloom without adding a separate shader uniform.
     */
    fun resolveLitEmissive(resolved: ResolvedPbr): FloatArray {
        val strength = resolved.emissiveStrength.coerceAtLeast(0f)
        return floatArrayOf(
            resolved.emissive.getOrElse(0) { 0f } * strength,
            resolved.emissive.getOrElse(1) { 0f } * strength,
            resolved.emissive.getOrElse(2) { 0f } * strength,
        )
    }
}

/**
 * Return the native Filament pointer for [mi], or `0L` if it has already been destroyed.
 *
 * Filament's `RenderableManager.getMaterialInstanceAt(ri, i)` allocates a fresh Java
 * `MaterialInstance` wrapper around the same native handle on every call, so active-set
 * membership must compare native pointers (`Long`) rather than Java object identity (`===`).
 */
internal fun safeMaterialNativeObject(mi: MaterialInstance?): Long {
    if (mi == null) return 0L
    return try {
        mi.nativeObject
    } catch (_: IllegalStateException) {
        0L
    }
}

/** Return the native Filament pointer for [texture], or `0L` if null or already destroyed. */
internal fun safeTextureNativeObject(texture: Texture?): Long {
    if (texture == null) return 0L
    return try {
        texture.nativeObject
    } catch (_: IllegalStateException) {
        0L
    }
}

/**
 * Pure-Kotlin reclamation policy for retired [MaterialInstance]s, matching against active
 * renderable bindings by native handle (`Long`) rather than Java wrapper reference identity.
 */
internal object MaterialRetirementLogic {
    /**
     * Destroy every retired item whose native handle is not in [activeNativeObjects].
     *
     * [onDestroy] returns true when the native destroy succeeded. A failed destroy
     * (Filament precondition: instance still bound to a renderable the active-set
     * scan missed — issue #71) keeps the item retired for the next pass instead of
     * crashing the frame: leaking one instance until it detaches beats dying.
     * [onRemoveRetired] runs only for items actually leaving retirement, so
     * texture-binding tracking stays intact for failed destroys.
     */
    fun <T> reclaimUnused(
        retired: MutableCollection<T>,
        activeNativeObjects: Set<Long>,
        nativeObjectOf: (T) -> Long,
        onRemoveRetired: (T) -> Unit = {},
        onDestroy: (T) -> Boolean,
    ): Int {
        if (retired.isEmpty()) return 0
        var reclaimed = 0
        val it = retired.iterator()
        while (it.hasNext()) {
            val item = it.next()
            val handle = nativeObjectOf(item)
            when {
                handle == 0L -> {
                    // Already destroyed natively: purge from tracking without double-destroying.
                    it.remove()
                    onRemoveRetired(item)
                }

                handle !in activeNativeObjects -> {
                    if (onDestroy(item)) {
                        it.remove()
                        onRemoveRetired(item)
                        reclaimed++
                    }
                    // Destroy refused (still in use somewhere the scan missed):
                    // keep retired and retry on a later pass.
                }
                // Still bound to at least one live renderable primitive: keep retired until detached.
            }
        }
        return reclaimed
    }
}

/**
 * Pure-Kotlin anisotropic filtering update helper for [Materials.setAnisotropy].
 * Clamps the requested anisotropy level to `[MIN_ANISOTROPY, MAX_ANISOTROPY]`, skips work when
 * unchanged, and rebinds every alive `(texture, slot)` pair in `textureBindings`.
 */
internal object SamplerAnisotropyLogic {
    const val MIN_ANISOTROPY = 0f
    const val MAX_ANISOTROPY = 8f

    fun clamp(level: Float): Float = if (level.isNaN()) MIN_ANISOTROPY else level.coerceIn(MIN_ANISOTROPY, MAX_ANISOTROPY)

    inline fun <TEX, MI, SLOT> applyAnisotropy(
        currentLevel: Float,
        requestedLevel: Float,
        textureBindings: Map<TEX, List<SLOT>>,
        isTextureAlive: (TEX) -> Boolean,
        instanceOf: (SLOT) -> MI,
        isInstanceAlive: (MI) -> Boolean,
        onAnisotropyChanged: (Float) -> Unit,
        rebindSlot: (TEX, SLOT) -> Unit,
    ): Float? {
        val clamped = clamp(requestedLevel)
        if (clamped == currentLevel) return null
        onAnisotropyChanged(clamped)
        for ((texture, slots) in textureBindings) {
            if (!isTextureAlive(texture)) continue
            for (i in 0 until slots.size) {
                val slot = slots[i]
                if (!isInstanceAlive(instanceOf(slot))) continue
                rebindSlot(texture, slot)
            }
        }
        return clamped
    }
}

/**
 * Pure-Kotlin texture-rebind policy executed before `engine.destroyTexture(oldTexture)` so no live
 * or retired [MaterialInstance] ever retains a destroyed texture handle at `commit()` time.
 */
internal object TextureRebindLogic {
    fun resolveLitColorUseFlag(
        hasTexture: Boolean,
        requiresShaderSrgbDecode: Boolean,
    ): Float = when {
        !hasTexture -> 0f
        requiresShaderSrgbDecode -> 2f
        else -> 1f
    }

    fun resolveRebindUseFlag(
        hasReplacement: Boolean,
        isLitMaterial: Boolean,
        useFlagParam: String?,
        replacementRequiresShaderSrgbDecode: Boolean,
    ): Float? {
        if (useFlagParam == null) return null
        if (!hasReplacement) return 0f
        if (useFlagParam == "uUseTexture" || useFlagParam == "uUseEmissiveMap") {
            return if (replacementRequiresShaderSrgbDecode) 2f else 1f
        }
        return null
    }

    fun <MI, SLOT> rebindSlots(
        slots: List<SLOT>?,
        hasReplacement: Boolean,
        instanceOf: (SLOT) -> MI,
        isInstanceAlive: (MI) -> Boolean,
        rebindSlot: (SLOT) -> Unit,
        trackReplacement: (SLOT) -> Unit,
        retireSlot: (SLOT) -> Unit,
    ): Int {
        if (slots.isNullOrEmpty()) return 0
        var rebound = 0
        for (slot in slots) {
            val mi = instanceOf(slot)
            if (!isInstanceAlive(mi)) continue
            rebindSlot(slot)
            if (hasReplacement) {
                trackReplacement(slot)
            }
            retireSlot(slot)
            rebound++
        }
        return rebound
    }
}

/**
 * Pure-Kotlin bidirectional index maintenance between bound textures (`textureBindings`) and
 * material instances (`instanceTextures`), eliminating quadratic full-map scans when reclaiming
 * retired [MaterialInstance]s.
 */
internal object TextureBindingIndexLogic {
    fun <TEX, MI, SLOT> addBinding(
        textureBindings: MutableMap<TEX, ArrayList<SLOT>>,
        instanceTextures: MutableMap<MI, ArrayList<TEX>>,
        texture: TEX,
        instance: MI,
        slot: SLOT,
    ) {
        textureBindings.getOrPut(texture) { ArrayList(4) }.add(slot)
        val boundTextures = instanceTextures.getOrPut(instance) { ArrayList(4) }
        if (!containsIdentity(boundTextures, texture)) {
            boundTextures.add(texture)
        }
    }

    fun <TEX, MI, SLOT> removeInstances(
        textureBindings: MutableMap<TEX, ArrayList<SLOT>>,
        instanceTextures: MutableMap<MI, ArrayList<TEX>>,
        removedInstances: Set<MI>,
        instanceOf: (SLOT) -> MI,
    ) {
        if (removedInstances.isEmpty()) return
        val affectedTextures: MutableSet<TEX> = Collections.newSetFromMap(IdentityHashMap())
        for (mi in removedInstances) {
            val boundTextures = instanceTextures.remove(mi) ?: continue
            for (i in 0 until boundTextures.size) {
                affectedTextures.add(boundTextures[i])
            }
        }
        for (tex in affectedTextures) {
            val slots = textureBindings[tex] ?: continue
            slots.removeAll { instanceOf(it) in removedInstances }
            if (slots.isEmpty()) {
                textureBindings.remove(tex)
            }
        }
    }

    fun <TEX, MI, SLOT> removeTexture(
        textureBindings: MutableMap<TEX, ArrayList<SLOT>>,
        instanceTextures: MutableMap<MI, ArrayList<TEX>>,
        texture: TEX,
        instanceOf: (SLOT) -> MI,
    ): ArrayList<SLOT>? {
        val slots = textureBindings.remove(texture) ?: return null
        for (i in 0 until slots.size) {
            val mi = instanceOf(slots[i])
            val boundTextures = instanceTextures[mi] ?: continue
            removeIdentity(boundTextures, texture)
            if (boundTextures.isEmpty()) {
                instanceTextures.remove(mi)
            }
        }
        return slots
    }

    fun <TEX, MI, SLOT> clear(
        textureBindings: MutableMap<TEX, ArrayList<SLOT>>,
        instanceTextures: MutableMap<MI, ArrayList<TEX>>,
    ) {
        textureBindings.clear()
        instanceTextures.clear()
    }

    private fun <T> containsIdentity(list: ArrayList<T>, target: T): Boolean {
        for (i in 0 until list.size) {
            if (list[i] === target) return true
        }
        return false
    }

    private fun <T> removeIdentity(list: ArrayList<T>, target: T) {
        for (i in list.size - 1 downTo 0) {
            if (list[i] === target) {
                list.removeAt(i)
            }
        }
    }
}

/**
 * Pure-Kotlin coordinator for background Filament `Material.compile(...)` shader variant warmups.
 *
 * Tracks scheduled and completed warmup counts thread-safely, targets only active scene variant
 * bits (directional lighting, dynamic lighting, shadow receiver, fog, plus skinning for
 * `prim_lit_skinned*` / `prim_unlit_skinned`), and guarantees that pending callbacks are removed
 * and late-firing native callbacks become no-ops once cancelled or disposed.
 */
internal class MaterialVariantWarmupCoordinator {
    private data class PendingEntry(
        val runnable: Runnable,
        val cancelAction: (Runnable) -> Unit,
    )

    private val lock = Any()
    private val cancelled = AtomicBoolean(false)
    private val scheduledCounter = AtomicInteger(0)
    private val completedCounter = AtomicInteger(0)
    private val pendingEntries = ArrayList<PendingEntry>()

    val scheduledCount: Int get() = scheduledCounter.get()
    val completedCount: Int get() = completedCounter.get()
    val isCancelled: Boolean get() = cancelled.get()

    /**
     * Schedule a background variant compile for [name] with [variantMask].
     *
     * Returns `true` when [enqueueCompile] succeeded, or `false` if the coordinator is already
     * cancelled or [enqueueCompile] threw (e.g., material already destroyed).
     */
    fun schedule(
        name: String,
        variantMask: Int,
        cancelAction: (Runnable) -> Unit = {},
        enqueueCompile: (variantMask: Int, callback: Runnable) -> Unit,
        onCompleted: ((completed: Int, scheduled: Int) -> Unit)? = null,
        onError: ((name: String, error: Throwable) -> Unit)? = null,
    ): Boolean {
        if (cancelled.get()) return false
        val entryRef = arrayOfNulls<PendingEntry>(1)
        val callback = Runnable {
            val removed = synchronized(lock) {
                val entry = entryRef[0]
                if (entry != null) {
                    pendingEntries.remove(entry)
                } else {
                    false
                }
            }
            if (!removed || cancelled.get()) return@Runnable
            val completed = completedCounter.incrementAndGet()
            onCompleted?.invoke(completed, scheduledCounter.get())
        }
        val entry = PendingEntry(callback, cancelAction)
        entryRef[0] = entry
        synchronized(lock) {
            if (cancelled.get()) return false
            pendingEntries.add(entry)
        }
        val _ = scheduledCounter.incrementAndGet()
        return try {
            enqueueCompile(variantMask, callback)
            true
        } catch (e: IllegalStateException) {
            val _ = scheduledCounter.decrementAndGet()
            synchronized(lock) {
                val _ = pendingEntries.remove(entry)
            }
            onError?.invoke(name, e)
            false
        }
    }

    /**
     * Cancel all pending warmup callbacks and mark the coordinator disposed so any late native
     * callback is ignored.
     */
    fun cancelAll() {
        cancelled.set(true)
        val snapshot = synchronized(lock) {
            if (pendingEntries.isEmpty()) {
                emptyList()
            } else {
                ArrayList(pendingEntries).also { pendingEntries.clear() }
            }
        }
        for (entry in snapshot) {
            entry.cancelAction(entry.runnable)
        }
    }

    companion object {
        /** Active non-skinned lit scene variant mask (directional + dynamic lighting, shadow receiver, fog). */
        val SCENE_VARIANT_MASK: Int =
            Material.UserVariantFilterBit.DIRECTIONAL_LIGHTING or
                Material.UserVariantFilterBit.DYNAMIC_LIGHTING or
                Material.UserVariantFilterBit.SHADOW_RECEIVER or
                Material.UserVariantFilterBit.FOG

        /** Active GPU-skinned lit scene variant mask (adds `SKINNING` to [SCENE_VARIANT_MASK]). */
        val SKINNED_SCENE_VARIANT_MASK: Int =
            SCENE_VARIANT_MASK or Material.UserVariantFilterBit.SKINNING

        /** Unlit sky-dome / self-scattering material variant mask (base variant only: no lighting, shadow, or fog). */
        const val UNLIT_BASE_VARIANT_MASK: Int = 0

        /** Unlit non-skinned world material variant mask (opt-in Filament fog only). */
        val UNLIT_FOG_VARIANT_MASK: Int = Material.UserVariantFilterBit.FOG

        /** Unlit GPU-skinned prim variant mask (opt-in Filament fog + GPU skinning). */
        val UNLIT_SKINNED_VARIANT_MASK: Int =
            Material.UserVariantFilterBit.FOG or Material.UserVariantFilterBit.SKINNING

        /** Core materials warmed immediately after `Materials` builds their `.filamat` payloads. */
        val CORE_WARMUP_MATERIAL_NAMES: List<String> = listOf(
            "prim_lit",
            "prim_lit_mask",
            "prim_lit_blend",
            "prim_lit_blend_2pass",
            "prim",
            "prim_mask",
            "prim_blend",
            "prim_blend_2pass",
            "terrain",
            "sky",
            "water",
            RenderTierPolicy.MATERIAL_WATER_LIT,
            "clouds",
            "prim_mirror",
        )

        /**
         * Return the targeted Filament variant mask for [name], matching its `shadingModel`,
         * skinning support, fog participation, and active [ssrEnabled] / [vsmEnabled] settings.
         *
         * When [allowShadows] is `false`, `SHADOW_RECEIVER` and `VSM` bits are masked out; when
         * [allowSkinning] is `false`, `SKINNING` is masked out. This ensures warmup masks never
         * request variants that the active backend/driver has gated off.
         */
        fun variantMaskFor(
            name: String,
            ssrEnabled: Boolean = false,
            vsmEnabled: Boolean = false,
            allowShadows: Boolean = true,
            allowSkinning: Boolean = true,
        ): Int {
            val ssrBit = if (ssrEnabled) Material.UserVariantFilterBit.SSR else 0
            val vsmBit = if (vsmEnabled && allowShadows) Material.UserVariantFilterBit.VSM else 0
            val baseMask = when (name) {
                "prim_lit",
                "prim_lit_mask",
                "prim_lit_blend",
                "prim_lit_blend_2pass",
                -> SKINNED_SCENE_VARIANT_MASK or ssrBit or vsmBit

                "terrain",
                "prim_mirror",
                "water_lit",
                -> SCENE_VARIANT_MASK or ssrBit or vsmBit

                "prim",
                "prim_mask",
                "prim_blend",
                "prim_blend_2pass",
                "avatar_silhouette",
                -> UNLIT_SKINNED_VARIANT_MASK

                "sky",
                "clouds",
                "stars",
                "aurora_sky",
                "god_rays",
                "underwater",
                "probe_ggx_prefilter",
                -> UNLIT_BASE_VARIANT_MASK

                "water",
                "weather_precip",
                "beacon",
                "particle",
                "particle_add",
                "flat",
                -> UNLIT_FOG_VARIANT_MASK

                else -> SCENE_VARIANT_MASK or ssrBit or vsmBit
            }
            var filteredMask = baseMask
            if (!allowShadows) {
                filteredMask = filteredMask and (
                    Material.UserVariantFilterBit.SHADOW_RECEIVER or
                        Material.UserVariantFilterBit.VSM
                    ).inv()
            }
            if (!allowSkinning) {
                filteredMask = filteredMask and Material.UserVariantFilterBit.SKINNING.inv()
            }
            return filteredMask
        }
    }
}

/** Loads the precompiled materials from assets (built from the .mat files in android-kotlin/materials with matc). */
class Materials(
    private val engine: Engine,
    private val context: Context,
    private val preloadedCorePayloads: Map<String, PreparedMaterialPayload>? = null,
    deferOptionalMaterials: Boolean = preloadedCorePayloads != null,
    private val targetApi: MaterialBuilder.TargetApi = MaterialBuilder.TargetApi.OPENGL,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    private val isTexturePendingDestroy: (Texture) -> Boolean = { false },
) {
    private var activeDeviceTier: DeviceTier = deviceTier
    private var destroyed: Boolean = false
    private val warmupCoordinator = MaterialVariantWarmupCoordinator()

    /** Number of background Filament shader variant warmups that have completed. */
    val warmedVariantCount: Int get() = warmupCoordinator.completedCount

    /** Number of background Filament shader variant warmups scheduled on this [Materials] instance. */
    val scheduledWarmupCount: Int get() = warmupCoordinator.scheduledCount

    private fun load(name: String): Material {
        val preloaded = preloadedCorePayloads?.get(name)
        val preloadedBytes = preloaded?.bytes
        val preloadedCompatible = preloaded != null && (
            preloaded.source == MobileMaterialCompiler.SOURCE_ASSET ||
                preloaded.targetApiName.equals(targetApi.name, ignoreCase = true)
            )
        if (preloadedCompatible && preloadedBytes != null && preloadedBytes.isNotEmpty()) {
            val startNs = System.nanoTime()
            return MobileMaterialCompiler.buildMaterialFromBytes(engine, preloadedBytes).also {
                val buildMs = (System.nanoTime() - startNs) / 1_000_000L
                MobileMaterialCompiler.recordAssetLoad(name, preloadedBytes.size, preloaded.elapsedMs + buildMs)
            }
        }
        val startNs = System.nanoTime()
        val bytes = context.assets.open("materials/$name.filamat").use { it.readBytes() }
        return MobileMaterialCompiler.buildMaterialFromBytes(engine, bytes).also {
            MobileMaterialCompiler.recordAssetLoad(name, bytes.size, (System.nanoTime() - startNs) / 1_000_000L)
        }
    }

    private val initialTierPolicy: RenderTierPolicy = RenderTierPolicy.forTier(activeDeviceTier)

    val prim = load("prim")
    val primMask = load("prim_mask")
    val primBlend = load("prim_blend")
    var primBlend2Pass: Material? = if (initialTierPolicy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS)) {
        load(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS)
    } else {
        null
    }
        private set

    /** First lit material (design §6): Filament `lit`, metallic-roughness, compiled from materials/prim_lit.mat with matc 1.81.0 (same flags as prim). */
    val primLit = load("prim_lit")

    /**
     * Masked lit variant (design §6, step 6): the same shader as [primLit] with
     * `blending : masked`, compiled from materials/prim_lit_mask.mat — the MASK
     * alpha-mode faces. The discard threshold is set per instance
     * ([faceLitMasked]) from the resolved cutoff; the viewer's `minimum_alpha`
     * for OPAQUE/BLEND is −1.0 (never discards), which is the opaque [primLit]
     * having no discard at all.
     */
    val primLitMask = load("prim_lit_mask")

    /** Transparent lit variant compiled from materials/prim_lit_blend.mat for AlphaMode.BLEND PBR faces. */
    var primLitBlend: Material? = if (initialTierPolicy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND)) {
        load(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND)
    } else {
        null
    }
        private set

    /** Two-pass double-sided transparent lit variant compiled from materials/prim_lit_blend_2pass.mat. */
    var primLitBlend2Pass: Material? = if (initialTierPolicy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS)) {
        load(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS)
    } else {
        null
    }
        private set

    /** Whether the deferred lit single-pass blend material (`prim_lit_blend`) is loaded and ready. */
    val isPrimLitBlendReady: Boolean
        get() = !destroyed && primLitBlend != null

    /** Whether the deferred unlit two-pass blend material (`prim_blend_2pass`) is loaded and ready. */
    val isPrimBlend2PassReady: Boolean
        get() = !destroyed && primBlend2Pass != null

    /** Whether the deferred lit two-pass blend material (`prim_lit_blend_2pass`) is loaded and ready. */
    val isPrimLitBlend2PassReady: Boolean
        get() = !destroyed && primLitBlend2Pass != null
    val particle = load("particle")
    val particleAdd = load("particle_add")
    val flat = load("flat")

    /** Compiled from materials/terrain.mat (shared with the web renderer, same matc version and flags). */
    val terrain = load("terrain")

    /** Atmospheric sky dome (precompiled from materials/sky.mat with world-domain reversed-Z projection). */
    val sky = load("sky")

    /** Animated water surface (precompiled from materials/water.mat with premultiplied alpha and clamped refraction UVs). */
    val water = load("water")

    /** Directional shadow-receiving lit water surface (precompiled from materials/water_lit.mat, Standard/High tiers only). */
    var waterLit: Material? = if (shouldLoadWaterLitAtStartup(activeDeviceTier)) {
        MobileMaterialCompiler.loadOrCompile(engine, context, RenderTierPolicy.MATERIAL_WATER_LIT, targetApi = targetApi)
    } else {
        null
    }
        private set

    /** Water surface seen from below (precompiled from materials/underwater.mat with premultiplied alpha). */
    val underwater = load("underwater")

    /** Procedural cloud layer on the sky dome (precompiled from materials/clouds.mat with world-domain Z-up projection & premultiplied alpha). */
    val clouds = load("clouds")

    /** Star field on the sky dome (precompiled from materials/stars.mat with world-domain depth culling). */
    val stars = load("stars")

    /** Additive pulsing 3D beacon shader (precompiled .filamat asset, with runtime compiler fallback). */
    var beacon: Material? = if (deferOptionalMaterials || !initialTierPolicy.isMaterialEnabled("beacon")) {
        null
    } else {
        MobileMaterialCompiler.loadOrCompile(engine, context, "beacon", targetApi = targetApi)
    }
        private set

    /** Night/twilight sky aurora curtains (precompiled .filamat asset, with runtime compiler fallback). */
    var auroraSky: Material? = if (deferOptionalMaterials || !initialTierPolicy.isMaterialEnabled(RenderTierPolicy.MATERIAL_AURORA_SKY)) {
        null
    } else {
        MobileMaterialCompiler.loadOrCompile(engine, context, RenderTierPolicy.MATERIAL_AURORA_SKY, targetApi = targetApi)
    }
        private set

    /** Sun/moon screen-space radial god rays (precompiled .filamat asset, with runtime compiler fallback). */
    var godRays: Material? = if (deferOptionalMaterials || !initialTierPolicy.isMaterialEnabled(RenderTierPolicy.MATERIAL_GOD_RAYS)) {
        null
    } else {
        MobileMaterialCompiler.loadOrCompile(engine, context, RenderTierPolicy.MATERIAL_GOD_RAYS, targetApi = targetApi)
    }
        private set

    /** World-space GPU precipitation volume (rain/snow/sleet) (precompiled .filamat asset, with runtime compiler fallback). */
    var weatherPrecip: Material? = if (deferOptionalMaterials || !initialTierPolicy.isMaterialEnabled("weather_precip")) {
        null
    } else {
        MobileMaterialCompiler.loadOrCompile(engine, context, "weather_precip", targetApi = targetApi)
    }
        private set

    /** Dedicated planar mirror material (precompiled from materials/prim_mirror.mat, gated on [RenderTierPolicy.allowPlanarMirrors]). */
    var primMirror: Material? = if (shouldLoadPrimMirrorAtStartup(activeDeviceTier)) {
        MobileMaterialCompiler.loadOrCompile(engine, context, RenderTierPolicy.MATERIAL_PRIM_MIRROR, targetApi = targetApi)
    } else {
        null
    }
        private set

    /** Unlit GPU GGX prefilter material for local reflection probe cubemap mips (with hardware-mip fallback). */
    var probeGgxPrefilter: Material? = if (deferOptionalMaterials || !initialTierPolicy.isMaterialEnabled(RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER)) {
        null
    } else {
        MobileMaterialCompiler.loadOrCompile(engine, context, RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER, targetApi = targetApi)
    }
        private set

    /** Dedicated Fresnel silhouette & feet-up reveal wipe material for streaming avatars. */
    var avatarSilhouette: Material? = if (deferOptionalMaterials || !initialTierPolicy.isMaterialEnabled("avatar_silhouette")) {
        null
    } else {
        MobileMaterialCompiler.loadOrCompile(engine, context, "avatar_silhouette", targetApi = targetApi)
    }
        private set

    private val silhouetteParamCapsCache = IdentityHashMap<Material, AvatarSilhouetteBindingLogic.SilhouetteParamCaps>()

    /**
     * Attach a background-prepared optional or tier-deferred material on the Filament main thread.
     * Returns true when a new non-null [Material] was built and bound.
     */
    fun attachOptionalMaterial(name: String, payload: PreparedMaterialPayload): Boolean {
        if (destroyed) return false
        val alreadyLoaded = when (name) {
            "beacon" -> beacon != null
            RenderTierPolicy.MATERIAL_AURORA_SKY -> auroraSky != null
            RenderTierPolicy.MATERIAL_GOD_RAYS -> godRays != null
            "weather_precip" -> weatherPrecip != null
            RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER -> probeGgxPrefilter != null
            "avatar_silhouette" -> avatarSilhouette != null
            RenderTierPolicy.MATERIAL_PRIM_MIRROR -> primMirror != null
            RenderTierPolicy.MATERIAL_WATER_LIT -> waterLit != null
            RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS -> primBlend2Pass != null
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND -> primLitBlend != null
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS -> primLitBlend2Pass != null
            else -> return false
        }
        if (alreadyLoaded) return false
        val mat = MobileMaterialCompiler.buildPreparedMaterial(engine, payload) ?: return false
        when (name) {
            "beacon" -> beacon = mat
            RenderTierPolicy.MATERIAL_AURORA_SKY -> auroraSky = mat
            RenderTierPolicy.MATERIAL_GOD_RAYS -> godRays = mat
            "weather_precip" -> weatherPrecip = mat
            RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER -> probeGgxPrefilter = mat
            "avatar_silhouette" -> avatarSilhouette = mat
            RenderTierPolicy.MATERIAL_PRIM_MIRROR -> primMirror = mat
            RenderTierPolicy.MATERIAL_WATER_LIT -> waterLit = mat
            RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS -> primBlend2Pass = mat
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND -> primLitBlend = mat
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS -> primLitBlend2Pass = mat
        }
        return true
    }

    /**
     * Returns the ordered list of optional and tier-deferred materials enabled for [tier] that
     * have not yet been loaded on this [Materials] instance.
     */
    fun missingMaterialsForTier(tier: DeviceTier): List<String> {
        if (destroyed) return emptyList()
        val loaded = buildSet {
            if (beacon != null) add("beacon")
            if (auroraSky != null) add(RenderTierPolicy.MATERIAL_AURORA_SKY)
            if (godRays != null) add(RenderTierPolicy.MATERIAL_GOD_RAYS)
            if (weatherPrecip != null) add("weather_precip")
            if (probeGgxPrefilter != null) add(RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER)
            if (avatarSilhouette != null) add("avatar_silhouette")
            if (primMirror != null) add(RenderTierPolicy.MATERIAL_PRIM_MIRROR)
            if (waterLit != null) add(RenderTierPolicy.MATERIAL_WATER_LIT)
            if (primBlend2Pass != null) add(RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS)
            if (primLitBlend != null) add(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND)
            if (primLitBlend2Pass != null) add(RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS)
        }
        return RenderTierPolicy.forTier(tier).missingEnabledMaterials(
            candidateNames = TIER_STAGEABLE_MATERIAL_NAMES,
            loadedNames = loaded,
        )
    }

    /**
     * Pre-compile the most common core Filament shader variants (`primLit`, `primLitMask`,
     * `primLitBlend`, `prim`, `primMask`, `primBlend`, `terrain`, `sky`, `water`, `clouds`, and
     * `primMirror` / two-pass blend variants when permitted by [RenderTierPolicy] and
     * [allowTwoPassBlend]) in the background with [Material.CompilerPriorityQueue.HIGH] using
     * each material's active variant mask so Vulkan PSOs are ready before the first draw call.
     *
     * Returns the number of materials scheduled for background variant compilation.
     */
    fun warmCoreVariants(
        handler: Handler? = null,
        ssrEnabled: Boolean = false,
        vsmEnabled: Boolean = false,
        allowTwoPassBlend: Boolean = true,
        allowShadows: Boolean = true,
        allowSkinning: Boolean = true,
        onVariantWarmed: ((completed: Int, scheduled: Int) -> Unit)? = null,
    ): Int {
        if (destroyed) return 0
        val targetNames = selectCoreWarmupMaterialNames(
            deviceTier = activeDeviceTier,
            allowTwoPassBlend = allowTwoPassBlend,
            hasPrimMirror = primMirror != null,
            hasWaterLit = waterLit != null,
        )
        var scheduled = 0
        for (name in targetNames) {
            val material = coreWarmupMaterialForName(name) ?: continue
            if (
                scheduleMaterialWarmup(
                    name = name,
                    material = material,
                    ssrEnabled = ssrEnabled,
                    vsmEnabled = vsmEnabled,
                    allowShadows = allowShadows,
                    allowSkinning = allowSkinning,
                    handler = handler,
                    onVariantWarmed = onVariantWarmed,
                )
            ) {
                scheduled++
            }
        }
        return scheduled
    }

    private fun coreWarmupMaterialForName(name: String): Material? = when (name) {
        "prim_lit" -> primLit
        "prim_lit_mask" -> primLitMask
        "prim_lit_blend" -> primLitBlend
        RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS -> primLitBlend2Pass
        "prim" -> prim
        "prim_mask" -> primMask
        "prim_blend" -> primBlend
        RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS -> primBlend2Pass
        "terrain" -> terrain
        "sky" -> sky
        "water" -> water
        RenderTierPolicy.MATERIAL_WATER_LIT -> waterLit
        "clouds" -> clouds
        RenderTierPolicy.MATERIAL_PRIM_MIRROR -> primMirror
        else -> null
    }

    /**
     * Pre-compile the targeted scene variant mask for an attached optional or tier-deferred
     * material right after [attachOptionalMaterial] succeeds.
     */
    fun warmOptionalVariant(
        name: String,
        handler: Handler? = null,
        ssrEnabled: Boolean = false,
        vsmEnabled: Boolean = false,
        allowShadows: Boolean = true,
        allowSkinning: Boolean = true,
        onVariantWarmed: ((completed: Int, scheduled: Int) -> Unit)? = null,
    ): Boolean {
        if (destroyed) return false
        val material = when (name) {
            "beacon" -> beacon
            RenderTierPolicy.MATERIAL_AURORA_SKY -> auroraSky
            RenderTierPolicy.MATERIAL_GOD_RAYS -> godRays
            "weather_precip" -> weatherPrecip
            RenderTierPolicy.MATERIAL_PROBE_GGX_PREFILTER -> probeGgxPrefilter
            "avatar_silhouette" -> avatarSilhouette
            RenderTierPolicy.MATERIAL_PRIM_MIRROR -> primMirror
            RenderTierPolicy.MATERIAL_WATER_LIT -> waterLit
            RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS -> primBlend2Pass
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND -> primLitBlend
            RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS -> primLitBlend2Pass
            else -> null
        } ?: return false
        return scheduleMaterialWarmup(
            name = name,
            material = material,
            ssrEnabled = ssrEnabled,
            vsmEnabled = vsmEnabled,
            allowShadows = allowShadows,
            allowSkinning = allowSkinning,
            handler = handler,
            onVariantWarmed = onVariantWarmed,
        )
    }

    /** Cancel any pending background variant warmup callbacks (safe to call repeatedly). */
    fun cancelPendingWarmups() {
        warmupCoordinator.cancelAll()
    }

    private fun scheduleMaterialWarmup(
        name: String,
        material: Material,
        ssrEnabled: Boolean,
        vsmEnabled: Boolean = false,
        allowShadows: Boolean = true,
        allowSkinning: Boolean = true,
        handler: Handler?,
        onVariantWarmed: ((completed: Int, scheduled: Int) -> Unit)?,
    ): Boolean {
        if (destroyed) return false
        val variantMask = MaterialVariantWarmupCoordinator.variantMaskFor(
            name = name,
            ssrEnabled = ssrEnabled,
            vsmEnabled = vsmEnabled,
            allowShadows = allowShadows,
            allowSkinning = allowSkinning,
        )
        return warmupCoordinator.schedule(
            name = name,
            variantMask = variantMask,
            cancelAction = { runnable -> handler?.removeCallbacks(runnable) },
            enqueueCompile = { mask, callback ->
                material.compile(Material.CompilerPriorityQueue.HIGH, mask, handler, callback)
            },
            onCompleted = onVariantWarmed,
            onError = { matName, err ->
                android.util.Log.w("LinkpointMaterials", "Skipping shader variant warmup for $matName: material unavailable", err)
            },
        )
    }

    /** A 1x1 white texture bound to every sampler that has no real texture, so shaders can always sample. */
    val white: Texture = Texture.Builder().width(1).height(1).levels(1).sampler(Texture.Sampler.SAMPLER_2D)
        .format(Texture.InternalFormat.RGBA8).build(engine).also {
            val px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).put(byteArrayOf(-1, -1, -1, -1)).also { b -> b.flip() }
            it.uploadImage(engine, 0, px, Texture.Format.RGBA, Texture.Type.UBYTE)
        }

    /**
     * The cubemap twin of [white] (design §6, W-3, session 209): a 1x1 white
     * cubemap bound to `uEnvironmentMap` until the reflections texture lands,
     * so the sampler is never unbound — a 2D texture cannot stand in for a
     * samplerCubemap. Never sampled while the flag is 0; the flag, not the
     * placeholder, decides the reflection source.
     */
    val whiteCubemap: Texture = Texture.Builder().width(1).height(1).levels(1).sampler(Texture.Sampler.SAMPLER_CUBEMAP)
        .format(Texture.InternalFormat.RGBA8).build(engine).also { tex ->
            for (face in 0 until 6) {
                val px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).put(byteArrayOf(-1, -1, -1, -1)).also { b -> b.flip() }
                tex.uploadImage(engine, 0, 0, 0, face, 1, 1, 1, px, Texture.Format.RGBA, Texture.Type.UBYTE)
            }
        }
    val sampler = TextureSampler(TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.REPEAT)

    /** Current hardware anisotropic filtering level applied to [sampler] (`0f..8f`). */
    var currentAnisotropy: Float = 0f
        private set

    /**
     * Update hardware anisotropic filtering on the shared repeating [sampler] (clamped to `0f..8f`)
     * and rebind active texture parameters across cached and retired [MaterialInstance]s when the
     * effective level changes.
     *
     * Returns `true` when the anisotropy level changed and active samplers were rebound.
     */
    fun setAnisotropy(level: Float): Boolean {
        if (destroyed) return false
        val applied = SamplerAnisotropyLogic.applyAnisotropy(
            currentLevel = currentAnisotropy,
            requestedLevel = level,
            textureBindings = textureBindings,
            isTextureAlive = { safeTextureNativeObject(it) != 0L },
            instanceOf = { it.instance },
            isInstanceAlive = { safeMaterialNativeObject(it) != 0L },
            onAnisotropyChanged = { clamped ->
                currentAnisotropy = clamped
                sampler.anisotropy = clamped
            },
            rebindSlot = { texture, slot ->
                slot.instance.setParameter(slot.textureParam, texture, sampler)
            },
        ) ?: return false
        val projTex = projectorState.currentProjectorTexture?.takeIf { safeTextureNativeObject(it) != 0L }
        if (projTex != null) {
            forEachLitAndMaskedInstance { mi ->
                if (safeMaterialNativeObject(mi) != 0L) {
                    mi.setParameter("uProjMap", projTex, sampler)
                }
            }
        }
        return applied == currentAnisotropy
    }

    /**
     * Screen-space clamp sampler for single-level offscreen targets such as
     * [RefractionPass] (`uRefractionMap`): `CLAMP_TO_EDGE` prevents refracted
     * UVs near viewport edges from wrapping to the opposite side of the screen,
     * and `LINEAR` matches a 1-level target with no mipmap chain.
     */
    val clampLinearSampler = TextureSampler(TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE)

    /**
     * Nearest-neighbor clamp sampler for single-level depth shadow maps such as
     * [ProjectorShadowPass] (`uProjShadowMap`): `NEAREST` guarantees compatibility with
     * `DEPTH24` textures on both OpenGL ES 3.0 and Vulkan where linear depth filtering without
     * a compare mode is unsupported, while the shader performs 2x2 PCF comparison manually.
     */
    val shadowMapSampler = TextureSampler(TextureSampler.MinFilter.NEAREST, TextureSampler.MagFilter.NEAREST, TextureSampler.WrapMode.CLAMP_TO_EDGE)

    /** Trilinear clamp sampler for GGX-prefiltered local reflection probe cubemaps (`uLocalProbeMap`). */
    val cubemapClampSampler = TextureSampler(
        TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR,
        TextureSampler.MagFilter.LINEAR,
        TextureSampler.WrapMode.CLAMP_TO_EDGE,
    )

    private enum class CacheKind { UNLIT, LIT, LIT_MASKED, LIT_BLEND }

    private data class BoundTextureSlot(
        val instance: MaterialInstance,
        val cacheKind: CacheKind,
        val cacheKey: MaterialCacheKey,
        val textureParam: String,
        val useFlagParam: String?,
    )

    private var cacheCaps: MaterialCacheCaps = cacheCapsFor(activeDeviceTier)

    private val instances = BoundedMaterialCache<UnlitMaterialKey, MaterialInstance>(cacheCaps.maxUnlit) { key, mi ->
        retireFromCache(CacheKind.UNLIT, key, mi, alreadyRemoved = true)
    }

    /** Lit instances are cached separately from unlit ones: [relight] must never push the
     * hand-rolled light parameters into a lit instance (it has no such parameters). */
    private val litInstances = BoundedMaterialCache<LitMaterialKey, MaterialInstance>(cacheCaps.maxLit) { key, mi ->
        retireFromCache(CacheKind.LIT, key, mi, alreadyRemoved = true)
    }

    /** Masked lit instances are cached separately from opaque lit ones: a masked
     * instance carries its own threshold and must never be shared with an opaque face. */
    private val litMaskedInstances = BoundedMaterialCache<LitMaterialKey, MaterialInstance>(cacheCaps.maxLitMasked) { key, mi ->
        retireFromCache(CacheKind.LIT_MASKED, key, mi, alreadyRemoved = true)
    }

    /** Transparent lit instances backed by `prim_lit_blend.filamat` for AlphaMode.BLEND PBR faces. */
    private val litBlendInstances = BoundedMaterialCache<LitMaterialKey, MaterialInstance>(cacheCaps.maxLitBlend) { key, mi ->
        retireFromCache(CacheKind.LIT_BLEND, key, mi, alreadyRemoved = true)
    }

    /** Reverse index from each bound non-placeholder [Texture] to the [MaterialInstance] slots referencing it. */
    private val textureBindings = IdentityHashMap<Texture, ArrayList<BoundTextureSlot>>()

    /** Reverse index from each [MaterialInstance] to the unique non-placeholder [Texture]s bound to it. */
    private val instanceTextures = IdentityHashMap<MaterialInstance, ArrayList<Texture>>()

    /** Instances removed from lookup maps after a bound texture changed/evicted, reclaimed once detached from all renderables. */
    private val retiredInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
    private val retiredLitInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
    private val retiredLitMaskedInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
    private val retiredLitBlendInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
    private val retiredUnlitInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
    private val retiredUnlitBlendInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
    private val projectorState = ProjectorUniformState<Texture>()
    private val shadowParamCapsCache = IdentityHashMap<Material, ProjectorShadowBindingLogic.ShadowParamCaps>()
    private val localBoxProbeState = LocalBoxProbeBindingState<Texture>()
    private val localBoxProbeCapsCache = IdentityHashMap<Material, LocalBoxProbeBindingLogic.BoxProbeParamCaps>()
    private val mirrorInstances = HashMap<Long, MaterialInstance>()
    private val mirrorParamCapsCache = IdentityHashMap<Material, MirrorBindingLogic.MirrorParamCaps>()
    private val mirrorBindingState = PlanarMirrorBindingState<Texture>()

    /** True when a valid planar mirror reflection texture, matrix, and active mirror ID are currently bound. */
    val hasBoundPlanarMirror: Boolean get() = mirrorBindingState.hasBoundMirror

    /** True when a valid projector depth shadow map and light-space matrix are currently bound. */
    val hasBoundProjectorShadow: Boolean get() = projectorState.hasBoundShadow

    // Cached environment fog state so unchanged fog skips uniform broadcasts across all blend/masked instances.
    private val fogStateCache = WaterFogStateCache()
    private var lastLighting: Lighting = Lighting()

    // Cached amblit state applied automatically to newly created lit/masked instances.
    private var lastAmblitReady: Boolean = false
    private var lastAmblitGrey: Float = 0f
    private val lastAmblitDir = floatArrayOf(0f, 0f, 1f)
    private var lastAmblitWeight: Float = 0f

    /** Count of retired MaterialInstances waiting for safe reclamation. */
    val retiredInstanceCount: Int get() = retiredInstances.size

    private fun trackTextureBinding(
        texture: Texture?,
        mi: MaterialInstance,
        cacheKind: CacheKind,
        cacheKey: MaterialCacheKey,
        textureParam: String,
        useFlagParam: String?,
    ) {
        if (texture == null || texture === white || texture === whiteCubemap) return
        TextureBindingIndexLogic.addBinding(
            textureBindings = textureBindings,
            instanceTextures = instanceTextures,
            texture = texture,
            instance = mi,
            slot = BoundTextureSlot(mi, cacheKind, cacheKey, textureParam, useFlagParam),
        )
    }

    private fun retireFromCache(
        kind: CacheKind,
        key: MaterialCacheKey,
        mi: MaterialInstance,
        alreadyRemoved: Boolean = false,
    ) {
        val removed = if (alreadyRemoved) {
            true
        } else {
            when (kind) {
                CacheKind.UNLIT -> key is UnlitMaterialKey && instances.removeIfSame(key, mi)
                CacheKind.LIT -> key is LitMaterialKey && litInstances.removeIfSame(key, mi)
                CacheKind.LIT_MASKED -> key is LitMaterialKey && litMaskedInstances.removeIfSame(key, mi)
                CacheKind.LIT_BLEND -> key is LitMaterialKey && litBlendInstances.removeIfSame(key, mi)
            }
        }
        if (removed) {
            retiredInstances.add(mi)
            when (kind) {
                CacheKind.UNLIT -> {
                    if (key is UnlitMaterialKey && !key.hud) {
                        retiredUnlitInstances.add(mi)
                        if (key.blend) retiredUnlitBlendInstances.add(mi)
                    }
                }

                CacheKind.LIT -> retiredLitInstances.add(mi)

                CacheKind.LIT_MASKED -> retiredLitMaskedInstances.add(mi)

                CacheKind.LIT_BLEND -> retiredLitBlendInstances.add(mi)
            }
        }
    }

    /**
     * Retire all cached material instances isolated for [isolationKey] (typically an animated
     * prim's `localId`) into the deferred reclamation set so they are safely destroyed once
     * detached from all Filament renderables. Never retires shared (`isolationKey == 0L`) entries.
     */
    fun retireIsolated(isolationKey: Long): Int {
        if (isolationKey == 0L) return 0
        var retired = 0
        retired += instances.evictWhere { it.isolationKey == isolationKey }
        retired += litInstances.evictWhere { it.isolationKey == isolationKey }
        retired += litMaskedInstances.evictWhere { it.isolationKey == isolationKey }
        retired += litBlendInstances.evictWhere { it.isolationKey == isolationKey }
        return retired
    }

    /**
     * Updates the active [DeviceTier] and resizes all four Filament [MaterialInstance] caches
     * to match [RenderTierPolicy.forTier]. Unchanged tiers are no-ops.
     *
     * Must be invoked on the Filament render thread.
     */
    fun updateDeviceTier(tier: DeviceTier) {
        if (destroyed || tier == activeDeviceTier) return
        activeDeviceTier = tier
        val nextCaps = cacheCapsFor(tier)
        cacheCaps = nextCaps
        resizeCaches(
            maxUnlit = nextCaps.maxUnlit,
            maxLit = nextCaps.maxLit,
            maxLitMasked = nextCaps.maxLitMasked,
            maxLitBlend = nextCaps.maxLitBlend,
        )
    }

    /**
     * Retire the cached planar mirror [MaterialInstance] for [mirrorLocalId] into [retiredInstances]
     * so [reclaimUnusedRetired] destroys it safely once detached from all Filament renderables.
     * Unbinds any live planar mirror texture on the retired instance first so resizing or releasing
     * the offscreen mirror target never leaves a dangling texture reference.
     */
    fun retireMirror(mirrorLocalId: Long): Boolean {
        val removed = mirrorInstances.remove(mirrorLocalId) ?: return false
        if (safeMaterialNativeObject(removed) != 0L) {
            applyMirrorToInstance(removed, null, null, mirrorBindingState.currentStrength)
        }
        retiredInstances.add(removed)
        mirrorBindingState.onMirrorRetired(mirrorLocalId)
        return true
    }

    /**
     * Resize all four Filament [MaterialInstance] caches to match a new [app.linkpoint.viewer.MemoryBudgetProfile]
     * and retire excess oldest instances for safe reclamation by [reclaimUnusedRetired].
     *
     * Must be invoked on the Filament render thread.
     */
    fun resizeCaches(
        maxUnlit: Int,
        maxLit: Int,
        maxLitMasked: Int,
        maxLitBlend: Int,
    ) {
        val clamped = clampCacheCaps(
            deviceTier = activeDeviceTier,
            maxUnlit = maxUnlit,
            maxLit = maxLit,
            maxLitMasked = maxLitMasked,
            maxLitBlend = maxLitBlend,
        )
        instances.resize(clamped.maxUnlit)
        litInstances.resize(clamped.maxLit)
        litMaskedInstances.resize(clamped.maxLitMasked)
        litBlendInstances.resize(clamped.maxLitBlend)
    }

    /**
     * Evict cached [MaterialInstance] entries into the retired set so [reclaimUnusedRetired]
     * can safely destroy those no longer bound to any live world or HUD renderable.
     *
     * Must be invoked on the Filament render thread.
     */
    fun trimCaches(aggressive: Boolean) {
        if (aggressive) {
            instances.evictAll()
            litInstances.evictAll()
            litMaskedInstances.evictAll()
            litBlendInstances.evictAll()
        } else {
            instances.evictOldestTo(instances.maxEntries / 2)
            litInstances.evictOldestTo(litInstances.maxEntries / 2)
            litMaskedInstances.evictOldestTo(litMaskedInstances.maxEntries / 2)
            litBlendInstances.evictOldestTo(litBlendInstances.maxEntries / 2)
        }
    }

    /**
     * Safely destroy retired [MaterialInstance] objects that are no longer referenced by any live
     * renderable primitive in [activeNativeObjects] (matched by Filament native pointer `Long`,
     * because `RenderableManager.getMaterialInstanceAt` returns fresh Java wrapper objects),
     * preventing native heap growth across long sessions with texture eviction or preview-mip
     * promotion.
     */
    fun reclaimUnusedRetired(activeNativeObjects: Set<Long>): Int {
        if (retiredInstances.isEmpty()) return 0
        val removedInstances: MutableSet<MaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
        val reclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retiredInstances,
            activeNativeObjects = activeNativeObjects,
            nativeObjectOf = ::safeMaterialNativeObject,
            onRemoveRetired = { mi ->
                retiredLitInstances.remove(mi)
                retiredLitMaskedInstances.remove(mi)
                retiredLitBlendInstances.remove(mi)
                retiredUnlitInstances.remove(mi)
                retiredUnlitBlendInstances.remove(mi)
                removedInstances.add(mi)
            },
            onDestroy = { mi ->
                // Issue #71: destroyMaterialInstance throws IllegalArgumentException
                // when the instance is still bound to a renderable the active-set
                // scan did not enumerate. Never let that kill the frame — keep the
                // instance retired and retry once it detaches.
                try {
                    if (safeMaterialNativeObject(mi) != 0L) {
                        engine.destroyMaterialInstance(mi)
                    }
                    true
                } catch (e: IllegalArgumentException) {
                    if (!loggedRetiredDestroyRefusal) {
                        loggedRetiredDestroyRefusal = true
                        android.util.Log.w(
                            "LinkpointMaterials",
                            "Retired MaterialInstance still in use; keeping it retired for a later pass",
                            e,
                        )
                    }
                    false
                }
            },
        )
        TextureBindingIndexLogic.removeInstances(
            textureBindings = textureBindings,
            instanceTextures = instanceTextures,
            removedInstances = removedInstances,
            instanceOf = { it.instance },
        )
        return reclaimed
    }

    private var loggedRetiredDestroyRefusal = false

    private fun validBindableTexture(texture: Texture?): Texture? = texture?.takeIf {
        safeTextureNativeObject(it) != 0L && !isTexturePendingDestroy(it)
    }

    /**
     * Rebind every cached/retired [MaterialInstance] sampler that currently references [oldTexture]
     * to [replacement] (or [white] when evicted) BEFORE `engine.destroyTexture(oldTexture)` runs.
     *
     * Filament 1.81's `FMaterialInstance::commit()` validates every bound sampler on dirty/rendered
     * instances and aborts with `SIGABRT` if any sampler holds a destroyed texture handle.
     */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) {
        onBeforeDestroyTexture(oldTexture, replacement, replacementRequiresShaderSrgbDecode = false)
    }

    fun onBeforeDestroyTexture(
        oldTexture: Texture,
        replacement: Texture?,
        replacementRequiresShaderSrgbDecode: Boolean,
    ) {
        val validReplacement = validBindableTexture(replacement)
        val target = validReplacement ?: white
        val slots = TextureBindingIndexLogic.removeTexture(
            textureBindings = textureBindings,
            instanceTextures = instanceTextures,
            texture = oldTexture,
            instanceOf = { it.instance },
        )
        TextureRebindLogic.rebindSlots(
            slots = slots,
            hasReplacement = validReplacement != null && validReplacement !== white && validReplacement !== whiteCubemap,
            instanceOf = { it.instance },
            isInstanceAlive = { safeMaterialNativeObject(it) != 0L },
            rebindSlot = { slot ->
                slot.instance.setParameter(slot.textureParam, target, sampler)
                val updatedUseFlag = TextureRebindLogic.resolveRebindUseFlag(
                    hasReplacement = validReplacement != null,
                    isLitMaterial = slot.cacheKind != CacheKind.UNLIT,
                    useFlagParam = slot.useFlagParam,
                    replacementRequiresShaderSrgbDecode = replacementRequiresShaderSrgbDecode,
                )
                if (updatedUseFlag != null && slot.useFlagParam != null) {
                    slot.instance.setParameter(slot.useFlagParam, updatedUseFlag)
                }
            },
            trackReplacement = { slot ->
                trackTextureBinding(validReplacement, slot.instance, slot.cacheKind, slot.cacheKey, slot.textureParam, slot.useFlagParam)
            },
            retireSlot = { slot ->
                // Evict stale key embedding oldTexture.nativeObject to prevent ABA collisions on address reuse.
                retireFromCache(slot.cacheKind, slot.cacheKey, slot.instance)
            },
        )
        if (projectorState.currentProjectorTexture === oldTexture) {
            val shadowDisableDelta = if (validReplacement == null && projectorState.hasBoundShadow) {
                ProjectorShadowBindingLogic.ShadowUpdateDelta.DISABLE
            } else {
                ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
            }
            forEachLitAndMaskedInstance { mi ->
                if (safeMaterialNativeObject(mi) != 0L) {
                    mi.setParameter("uProjMap", target, sampler)
                    if (validReplacement == null) {
                        mi.setParameter("uUseProjector", 0f)
                        if (shadowDisableDelta.hasChanges) {
                            applyProjectorShadowToInstance(mi, null, null, shadowDisableDelta)
                        }
                    } else {
                        mi.setParameter(
                            "uUseProjector",
                            TextureRebindLogic.resolveLitColorUseFlag(
                                hasTexture = true,
                                requiresShaderSrgbDecode = replacementRequiresShaderSrgbDecode,
                            ),
                        )
                    }
                }
            }
            projectorState.onProjectorTextureReplaced(validReplacement, replacementRequiresShaderSrgbDecode)
        }
        if (projectorState.currentProjectorShadowTexture === oldTexture) {
            bindProjectorShadowMap(null, null)
        }
        if (localBoxProbeState.currentTexture === oldTexture) {
            unbindLocalBoxProbeToWhiteCubemap()
        }
    }

    private var terrainInstance: MaterialInstance? = null
    private var unlitTerrainInstance: MaterialInstance? = null

    /**
     * Register the shared lit terrain [MaterialInstance] so [reproject], [reamblit], [refog],
     * and [onBeforeDestroyTexture] keep terrain projector, amblit, and underwater-fog uniforms
     * synchronized with the rest of the lit world.
     */
    fun registerTerrainInstance(mi: MaterialInstance) {
        terrainInstance = mi
        mi.setParameter("uUseProjector", 0f)
        mi.setParameter("uProjMap", white, sampler)
        applyProjectorShadowToInstance(mi, null, null)
        mi.setParameter("uAmblitGrey", 0f)
        mi.setParameter("uAmblitLightDir", 0f, 0f, 1f)
        mi.setParameter("uAmblitWeight", 0f)
        mi.setParameter("uWaterFogColor", 0f, 0f, 0f)
        mi.setParameter("uWaterFogDensity", 0f)
        mi.setParameter("uWaterFogKS", 1f)
        mi.setParameter("uWaterHeight", -1e6f)
        applyCachedLitGlobals(mi, includeFog = true)
    }

    /** Unregister the terrain [MaterialInstance] prior to destroying it. */
    fun unregisterTerrainInstance(mi: MaterialInstance) {
        if (terrainInstance === mi) {
            terrainInstance = null
        }
    }

    /**
     * Create a caller-owned unlit opaque [MaterialInstance] (`prim.mat`) for software OpenGL ES
     * terrain chunks. Unlike [face], the returned instance is NOT inserted into [instances] and
     * cannot be evicted or destroyed by [trimCaches] or [reclaimUnusedRetired]; the caller owns
     * its lifetime and must unregister and destroy it in [TerrainRenderer.destroy].
     */
    fun createUnlitTerrainInstance(
        colorR: Float = 0.45f,
        colorG: Float = 0.52f,
        colorB: Float = 0.36f,
        colorA: Float = 1f,
        light: Lighting = lastLighting,
        outputLinear: Boolean = false,
    ): MaterialInstance = prim.createInstance().also { mi ->
        mi.setParameter("uColor", colorR, colorG, colorB, colorA)
        mi.setParameter("uBaseColorFactor", 1f, 1f, 1f, 1f)
        mi.setParameter("uGlow", 0f)
        mi.setParameter("uFullbright", 0f)
        mi.setParameter("uUseTexture", 0f)
        mi.setParameter("uUvXform", 1f, 1f, 0f, 0f)
        mi.setParameter("uRotation", 0f)
        mi.setParameter("uKhrXform", 0f, 0f, 1f, 1f)
        mi.setParameter("uKhrRotation", 0f)
        mi.setParameter("uOutputLinear", if (outputLinear) 1f else 0f)
        mi.setParameter("uTexture", white, sampler)
        mi.setDoubleSided(false)
        applyLight(mi, light)
    }

    /** Register a caller-owned unlit terrain [MaterialInstance] so [relight] keeps it in sync. */
    fun registerUnlitTerrainInstance(mi: MaterialInstance) {
        unlitTerrainInstance = mi
        applyLight(mi, lastLighting)
    }

    /** Unregister the caller-owned unlit terrain [MaterialInstance] prior to destroying it. */
    fun unregisterUnlitTerrainInstance(mi: MaterialInstance) {
        if (unlitTerrainInstance === mi) {
            unlitTerrainInstance = null
        }
    }

    private inline fun forEachLitPrimInstance(action: (MaterialInstance) -> Unit) {
        for (mi in litInstances.values) action(mi)
        for (mi in litMaskedInstances.values) action(mi)
        for (mi in litBlendInstances.values) action(mi)
        for (mi in retiredLitInstances) action(mi)
        for (mi in retiredLitMaskedInstances) action(mi)
        for (mi in retiredLitBlendInstances) action(mi)
    }

    private inline fun forEachLitAndMaskedInstance(action: (MaterialInstance) -> Unit) {
        forEachLitPrimInstance(action)
        terrainInstance?.let { mi ->
            if (safeMaterialNativeObject(mi) != 0L) action(mi)
        }
    }

    /** A shared material instance for one face appearance (colour, glow, texture, transform, PBR base color, KHR UV transform, mask cutoff, and culling). */
    fun face(
        app: FaceAppearance,
        texture: Texture?,
        blend: Boolean,
        light: Lighting,
        doubleSided: Boolean = false,
        isolationKey: Long = 0L,
        outputLinear: Boolean = true,
        hud: Boolean = false,
        pbr: ResolvedPbr? = null,
        khr: TextureTransform? = null,
        masked: Boolean = false,
        cutoff: Float = 0.5f,
        baseTextureRequiresShaderSrgbDecode: Boolean = false,
        allowTwoPassBlend: Boolean = true,
        emissiveTexture: Texture? = null,
        emissiveKhr: TextureTransform? = null,
        emissiveTextureRequiresShaderSrgbDecode: Boolean = false,
    ): MaterialInstance {
        val validTex = validBindableTexture(texture)
        val baseNeedsSrgbDecode = validTex != null && baseTextureRequiresShaderSrgbDecode
        val validEmissive = validBindableTexture(emissiveTexture)
        val emissiveNeedsSrgbDecode = validEmissive != null && emissiveTextureRequiresShaderSrgbDecode
        val k = khr ?: TextureTransform()
        val ke = emissiveKhr ?: TextureTransform()
        val twoPassMaterial = primBlend2Pass
        val useTwoPass = blend && !masked && !hud && doubleSided && allowTwoPassBlend && twoPassMaterial != null
        val key = UnlitMaterialKey.of(
            app = app,
            textureNative = safeTextureNativeObject(validTex),
            blend = blend,
            doubleSided = doubleSided,
            twoPassBlend = useTwoPass,
            outputLinear = outputLinear,
            hud = hud,
            isolationKey = isolationKey,
            pbr = pbr,
            khrBase = k,
            masked = masked,
            cutoff = cutoff,
            baseTextureRequiresShaderSrgbDecode = baseNeedsSrgbDecode,
            emissiveTextureNative = safeTextureNativeObject(validEmissive),
            khrEmissive = ke,
            emissiveTextureRequiresShaderSrgbDecode = emissiveNeedsSrgbDecode,
        )
        return instances.getOrPut(key) {
            val baseMaterial = when {
                masked -> primMask
                useTwoPass -> twoPassMaterial
                blend -> primBlend
                else -> prim
            }
            baseMaterial.createInstance().also { mi ->
                mi.setParameter("uColor", app.color[0], app.color[1], app.color[2], app.color[3])
                mi.setParameter(
                    "uBaseColorFactor",
                    key.baseColorR,
                    key.baseColorG,
                    key.baseColorB,
                    key.baseColorA,
                )
                mi.setParameter("uGlow", app.glow)
                mi.setParameter("uFullbright", if (hud || app.fullbright) 1f else 0f)
                mi.setParameter(
                    "uUseTexture",
                    TextureRebindLogic.resolveLitColorUseFlag(
                        hasTexture = validTex != null,
                        requiresShaderSrgbDecode = baseNeedsSrgbDecode,
                    ),
                )
                mi.setParameter("uUvXform", app.repeatU, app.repeatV, app.offsetU, app.offsetV)
                mi.setParameter("uRotation", app.rotation)
                mi.setParameter("uKhrXform", k.offsetU, k.offsetV, k.scaleU, k.scaleV)
                mi.setParameter("uKhrRotation", k.rotation)
                mi.setParameter("uOutputLinear", if (outputLinear) 1f else 0f)
                mi.setParameter("uTexture", validTex ?: white, sampler)
                mi.setParameter("uEmissive", key.emissiveR, key.emissiveG, key.emissiveB)
                mi.setParameter(
                    "uUseEmissiveMap",
                    TextureRebindLogic.resolveLitColorUseFlag(
                        hasTexture = validEmissive != null,
                        requiresShaderSrgbDecode = emissiveNeedsSrgbDecode,
                    ),
                )
                mi.setParameter("uKhrEmissiveXform", ke.offsetU, ke.offsetV, ke.scaleU, ke.scaleV)
                mi.setParameter("uKhrEmissiveRotation", ke.rotation)
                mi.setParameter("uEmissiveMap", validEmissive ?: white, sampler)
                if (!useTwoPass) {
                    mi.setDoubleSided(doubleSided)
                }
                if (masked) {
                    mi.setMaskThreshold(cutoff)
                }
                trackTextureBinding(validTex, mi, CacheKind.UNLIT, key, "uTexture", "uUseTexture")
                trackTextureBinding(validEmissive, mi, CacheKind.UNLIT, key, "uEmissiveMap", "uUseEmissiveMap")
                applyLight(mi, if (hud) HUD_NEUTRAL_LIGHTING else light)
                if (blend && !masked) {
                    if (hud) {
                        applyPrimWaterFog(mi, HUD_NO_FOG_COLOR, 0f, 1f, NO_WATER_FOG_HEIGHT)
                    } else if (fogStateCache.ready) {
                        applyPrimWaterFog(mi, fogStateCache.color, fogStateCache.density, fogStateCache.ks, fogStateCache.waterHeight)
                    }
                }
            }
        }
    }

    /**
     * A shared lit material instance for one face appearance. Lit faces need no
     * hand-rolled light parameters — the scene's IndirectLight and the directional sun
     * light them — so [applyLight] is never called on these.
     *
     * With no resolved PBR values the pinned sDefault factors apply (roughness/
     * metallic 1.0, base colour white — design §6, session 182). With [pbr], the
     * resolved asset + override values drive the instance (Phase 4 end-to-end,
     * step 2): roughness/metallic from the resolve, and the material base colour
     * multiplies the face colour.
     *
     * [texture] is the texture the face actually samples — the caller passes the
     * effective base-colour texture (design §6, step 4): the resolved material's
     * BASE_COLOR texture when it supplies one, else the face (TE) texture.
     * [khr] is that material texture's KHR_texture_transform, applied in the shader
     * after the TE transform (pinned textureUtilV.glsl order); null means identity.
     * The transform is only honoured when the material supplies the texture — the
     * caller passes null otherwise, so a face texture never picks up a stray
     * material transform.
     *
     * The other three PBR channels (design §6, step 5; pinned official viewer
     * cf58687, llfetchedgltfmaterial.cpp bind): [normalTexture] /
     * [mrTexture] / [emissiveTexture] are the resolved material's textures for
     * those slots, or null — there is no face-texture fallback for them. Each has
     * its own KHR transform ([normalKhr] / [mrKhr] / [emissiveKhr]), honoured only
     * when that slot's material texture is the sampled one, matching the viewer's
     * four separate transform uniforms (pbropaqueV.glsl: one varying per channel).
     * The resolved emissive factor multiplies the sampled emissive texture
     * (pbropaqueF.glsl:103–104); the MR texture's G channel multiplies roughness
     * and its B channel multiplies metallic (pbropaqueF.glsl:99–101), and its R
     * (occlusion) channel feeds Filament's `material.ambientOcclusion` in both lit
     * materials (design §6, occlusion bullet; the viewer carries R
     * unmultiplied into the G-buffer and has no occlusion factor at all).
     * A missing channel texture binds [white] and its use-flag stays
     * 0, which is the viewer's always-bound fallback (flat normal / white)
     * reduced to the factors alone: no normal map leaves material.normal at the
     * geometric normal, no MR/emissive map leaves the resolved factors.
     */
    fun faceLit(
        app: FaceAppearance,
        texture: Texture?,
        pbr: ResolvedPbr? = null,
        khr: TextureTransform? = null,
        normalTexture: Texture? = null,
        normalKhr: TextureTransform? = null,
        mrTexture: Texture? = null,
        mrKhr: TextureTransform? = null,
        emissiveTexture: Texture? = null,
        emissiveKhr: TextureTransform? = null,
        emissiveMask: Boolean = false,
        legacyNormalUv: Boolean = false,
        normalMapIsRg8: Boolean = false,
        baseTextureRequiresShaderSrgbDecode: Boolean = false,
        emissiveTextureRequiresShaderSrgbDecode: Boolean = false,
        isolationKey: Long = 0L,
        occlusionTexture: Texture? = null,
        occlusionKhr: TextureTransform? = null,
    ): MaterialInstance = resolveLitFaceInstance(
        material = primLit,
        cache = litInstances,
        cacheKind = CacheKind.LIT,
        app = app,
        texture = texture,
        resolved = pbr ?: LitMaterial.LEGACY_PRIM_PBR,
        khr = khr,
        normalTexture = normalTexture,
        normalKhr = normalKhr,
        mrTexture = mrTexture,
        mrKhr = mrKhr,
        emissiveTexture = emissiveTexture,
        emissiveKhr = emissiveKhr,
        emissiveMask = emissiveMask,
        legacyNormalUv = legacyNormalUv,
        normalMapIsRg8 = normalMapIsRg8,
        baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
        emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
        isolationKey = isolationKey,
        occlusionTexture = occlusionTexture,
        occlusionKhr = occlusionKhr,
    )

    /**
     * A shared MASKED lit material instance (design §6, step 6): the same
     * parameters as [faceLit] on the `blending : masked` material, with the
     * discard threshold set from the resolved alpha cutoff ([cutoff], the
     * viewer's `minimum_alpha` for MASK — pinned llfetchedgltfmaterial.cpp
     * bind; Filament discards fragments below the threshold, matching the
     * viewer's strict `<` in pbropaqueF.glsl). The caller passes the resolved
     * cutoff; the value is clamped to [0,1] by the resolve, like the viewer's
     * `setAlphaCutoff`. The threshold is part of the cache key, so faces with
     * different cutoffs never share an instance.
     */
    fun faceLitMasked(
        app: FaceAppearance,
        texture: Texture?,
        pbr: ResolvedPbr? = null,
        khr: TextureTransform? = null,
        normalTexture: Texture? = null,
        normalKhr: TextureTransform? = null,
        mrTexture: Texture? = null,
        mrKhr: TextureTransform? = null,
        emissiveTexture: Texture? = null,
        emissiveKhr: TextureTransform? = null,
        cutoff: Float = 0.5f,
        emissiveMask: Boolean = false,
        legacyNormalUv: Boolean = false,
        normalMapIsRg8: Boolean = false,
        baseTextureRequiresShaderSrgbDecode: Boolean = false,
        emissiveTextureRequiresShaderSrgbDecode: Boolean = false,
        isolationKey: Long = 0L,
        occlusionTexture: Texture? = null,
        occlusionKhr: TextureTransform? = null,
    ): MaterialInstance = resolveLitFaceInstance(
        material = primLitMask,
        cache = litMaskedInstances,
        cacheKind = CacheKind.LIT_MASKED,
        app = app,
        texture = texture,
        resolved = pbr ?: LitMaterial.LEGACY_PRIM_PBR,
        khr = khr,
        normalTexture = normalTexture,
        normalKhr = normalKhr,
        mrTexture = mrTexture,
        mrKhr = mrKhr,
        emissiveTexture = emissiveTexture,
        emissiveKhr = emissiveKhr,
        emissiveMask = emissiveMask,
        legacyNormalUv = legacyNormalUv,
        normalMapIsRg8 = normalMapIsRg8,
        baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
        emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
        isolationKey = isolationKey,
        occlusionTexture = occlusionTexture,
        occlusionKhr = occlusionKhr,
        cutoff = cutoff,
    )

    /**
     * A shared transparent lit material instance backed by `prim_lit_blend.filamat` for
     * Second Life `AlphaMode.BLEND` PBR faces (glass, tinted windows, translucent hair) so they
     * receive IBL reflections, normal maps, directional lighting, projector light, amblit, and
     * underwater fog.
     */
    fun faceLitBlend(
        app: FaceAppearance,
        texture: Texture?,
        pbr: ResolvedPbr? = null,
        khr: TextureTransform? = null,
        normalTexture: Texture? = null,
        normalKhr: TextureTransform? = null,
        mrTexture: Texture? = null,
        mrKhr: TextureTransform? = null,
        emissiveTexture: Texture? = null,
        emissiveKhr: TextureTransform? = null,
        emissiveMask: Boolean = false,
        legacyNormalUv: Boolean = false,
        normalMapIsRg8: Boolean = false,
        baseTextureRequiresShaderSrgbDecode: Boolean = false,
        emissiveTextureRequiresShaderSrgbDecode: Boolean = false,
        isolationKey: Long = 0L,
        occlusionTexture: Texture? = null,
        occlusionKhr: TextureTransform? = null,
        allowTwoPassBlend: Boolean = true,
    ): MaterialInstance {
        val resolved = pbr ?: LitMaterial.LEGACY_PRIM_PBR
        val twoPassMaterial = primLitBlend2Pass
        val singlePassMaterial = primLitBlend
        val useTwoPass = resolved.doubleSided && allowTwoPassBlend && twoPassMaterial != null
        val baseMaterial = if (useTwoPass) twoPassMaterial else singlePassMaterial
        if (baseMaterial == null) {
            return face(
                app = app,
                texture = texture,
                blend = true,
                light = lastLighting,
                doubleSided = resolved.doubleSided,
                isolationKey = isolationKey,
                outputLinear = true,
                hud = false,
                pbr = resolved,
                khr = khr,
                masked = false,
                baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
                allowTwoPassBlend = allowTwoPassBlend,
            )
        }
        return resolveLitFaceInstance(
            material = baseMaterial,
            cache = litBlendInstances,
            cacheKind = CacheKind.LIT_BLEND,
            app = app,
            texture = texture,
            resolved = resolved,
            khr = khr,
            normalTexture = normalTexture,
            normalKhr = normalKhr,
            mrTexture = mrTexture,
            mrKhr = mrKhr,
            emissiveTexture = emissiveTexture,
            emissiveKhr = emissiveKhr,
            emissiveMask = emissiveMask,
            legacyNormalUv = legacyNormalUv,
            normalMapIsRg8 = normalMapIsRg8,
            baseTextureRequiresShaderSrgbDecode = baseTextureRequiresShaderSrgbDecode,
            emissiveTextureRequiresShaderSrgbDecode = emissiveTextureRequiresShaderSrgbDecode,
            isolationKey = isolationKey,
            occlusionTexture = occlusionTexture,
            occlusionKhr = occlusionKhr,
            useTwoPass = useTwoPass,
        )
    }

    private fun resolveLitFaceInstance(
        material: Material,
        cache: BoundedMaterialCache<LitMaterialKey, MaterialInstance>,
        cacheKind: CacheKind,
        app: FaceAppearance,
        texture: Texture?,
        resolved: ResolvedPbr,
        khr: TextureTransform?,
        normalTexture: Texture?,
        normalKhr: TextureTransform?,
        mrTexture: Texture?,
        mrKhr: TextureTransform?,
        emissiveTexture: Texture?,
        emissiveKhr: TextureTransform?,
        emissiveMask: Boolean,
        legacyNormalUv: Boolean,
        normalMapIsRg8: Boolean,
        baseTextureRequiresShaderSrgbDecode: Boolean,
        emissiveTextureRequiresShaderSrgbDecode: Boolean,
        isolationKey: Long,
        occlusionTexture: Texture?,
        occlusionKhr: TextureTransform?,
        cutoff: Float = 0f,
        useTwoPass: Boolean = false,
    ): MaterialInstance {
        val validTex = validBindableTexture(texture)
        val validNormal = validBindableTexture(normalTexture)
        val validMr = validBindableTexture(mrTexture)
        val validOcclusion = validBindableTexture(occlusionTexture)
        val validEmissive = validBindableTexture(emissiveTexture)
        val k = khr ?: TextureTransform()
        val kn = normalKhr ?: TextureTransform()
        val km = mrKhr ?: TextureTransform()
        val ko = occlusionKhr ?: TextureTransform()
        val ke = emissiveKhr ?: TextureTransform()
        val isRg8Normal = validNormal != null && normalMapIsRg8
        val baseNeedsSrgbDecode = validTex != null && baseTextureRequiresShaderSrgbDecode
        val emissiveNeedsSrgbDecode = validEmissive != null && emissiveTextureRequiresShaderSrgbDecode
        val textureNative = safeTextureNativeObject(validTex)
        val normalNative = safeTextureNativeObject(validNormal)
        val mrNative = safeTextureNativeObject(validMr)
        val occlusionNative = safeTextureNativeObject(validOcclusion)
        val emissiveNative = safeTextureNativeObject(validEmissive)
        val key = when (cacheKind) {
            CacheKind.LIT -> LitMaterialKey.ofOpaque(
                app = app,
                textureNative = textureNative,
                resolved = resolved,
                khrBase = k,
                normalNative = normalNative,
                khrNormal = kn,
                mrNative = mrNative,
                khrMr = km,
                emissiveNative = emissiveNative,
                khrEmissive = ke,
                emissiveMask = emissiveMask,
                legacyNormalUv = legacyNormalUv,
                normalMapIsRg8 = isRg8Normal,
                baseTextureRequiresShaderSrgbDecode = baseNeedsSrgbDecode,
                emissiveTextureRequiresShaderSrgbDecode = emissiveNeedsSrgbDecode,
                isolationKey = isolationKey,
                occlusionNative = occlusionNative,
                khrOcclusion = ko,
            )

            CacheKind.LIT_MASKED -> LitMaterialKey.ofMasked(
                app = app,
                textureNative = textureNative,
                resolved = resolved,
                khrBase = k,
                normalNative = normalNative,
                khrNormal = kn,
                mrNative = mrNative,
                khrMr = km,
                emissiveNative = emissiveNative,
                khrEmissive = ke,
                cutoff = cutoff,
                emissiveMask = emissiveMask,
                legacyNormalUv = legacyNormalUv,
                normalMapIsRg8 = isRg8Normal,
                baseTextureRequiresShaderSrgbDecode = baseNeedsSrgbDecode,
                emissiveTextureRequiresShaderSrgbDecode = emissiveNeedsSrgbDecode,
                isolationKey = isolationKey,
                occlusionNative = occlusionNative,
                khrOcclusion = ko,
            )

            CacheKind.LIT_BLEND -> LitMaterialKey.ofBlend(
                app = app,
                textureNative = textureNative,
                resolved = resolved,
                khrBase = k,
                normalNative = normalNative,
                khrNormal = kn,
                mrNative = mrNative,
                khrMr = km,
                emissiveNative = emissiveNative,
                khrEmissive = ke,
                emissiveMask = emissiveMask,
                legacyNormalUv = legacyNormalUv,
                normalMapIsRg8 = isRg8Normal,
                baseTextureRequiresShaderSrgbDecode = baseNeedsSrgbDecode,
                emissiveTextureRequiresShaderSrgbDecode = emissiveNeedsSrgbDecode,
                isolationKey = isolationKey,
                occlusionNative = occlusionNative,
                khrOcclusion = ko,
                twoPassBlend = useTwoPass,
            )

            CacheKind.UNLIT -> error("resolveLitFaceInstance called with CacheKind.UNLIT")
        }
        return cache.getOrPut(key) {
            material.createInstance().also { mi ->
                applyLitParams(
                    mi,
                    cacheKind,
                    key,
                    app,
                    validTex,
                    resolved,
                    k,
                    kn,
                    km,
                    ko,
                    ke,
                    validNormal,
                    validMr,
                    validOcclusion,
                    validEmissive,
                    emissiveMask,
                    legacyNormalUv,
                    isRg8Normal,
                    baseNeedsSrgbDecode,
                    emissiveNeedsSrgbDecode,
                    skipDoubleSidedOverride = cacheKind == CacheKind.LIT_BLEND && useTwoPass,
                )
                mi.setParameter("uGlow", app.glow)
                if (cacheKind == CacheKind.LIT_MASKED) {
                    mi.setMaskThreshold(cutoff)
                }
                applyCachedLitGlobals(mi, includeFog = true)
            }
        }
    }

    /**
     * The shared lit-instance parameters (design §6, steps 2–6): the resolved
     * factors/textures/transforms, applied identically by [faceLit] and
     * [faceLitMasked]. Double-sided is per instance here (design §6, step 6;
     * pinned official viewer cf58687 — the viewer's pools disable GL_CULL_FACE
     * per batch when the material's `mDoubleSided` field is set, and Filament's
     * `setDoubleSided` is the same per-instance cull switch; Filament flips
     * back-face normals internally when it is on). The caller must fold
     * `resolved.doubleSided` into the cache key — a single-sided and a
     * double-sided face with otherwise identical parameters must not share an
     * instance.
     */
    private fun applyLitParams(
        mi: MaterialInstance,
        cacheKind: CacheKind,
        cacheKey: MaterialCacheKey,
        app: FaceAppearance,
        texture: Texture?,
        resolved: ResolvedPbr,
        khr: TextureTransform,
        kn: TextureTransform,
        km: TextureTransform,
        ko: TextureTransform,
        ke: TextureTransform,
        normalTexture: Texture?,
        mrTexture: Texture?,
        occlusionTexture: Texture?,
        emissiveTexture: Texture?,
        emissiveMask: Boolean,
        legacyNormalUv: Boolean,
        normalMapIsRg8: Boolean = false,
        baseTextureRequiresShaderSrgbDecode: Boolean = false,
        emissiveTextureRequiresShaderSrgbDecode: Boolean = false,
        skipDoubleSidedOverride: Boolean = false,
    ) {
        val uColor = LitMaterial.resolveLitColor(app, resolved)
        val uEmissive = LitMaterial.resolveLitEmissive(resolved)
        mi.setParameter("uColor", uColor[0], uColor[1], uColor[2], uColor[3])
        mi.setParameter("uRoughness", resolved.roughness)
        mi.setParameter("uMetallic", resolved.metallic)
        mi.setParameter("uEmissive", uEmissive[0], uEmissive[1], uEmissive[2])
        mi.setParameter("uEmissiveMask", if (emissiveMask) 1f else 0f)
        mi.setParameter(
            "uUseTexture",
            TextureRebindLogic.resolveLitColorUseFlag(texture != null, baseTextureRequiresShaderSrgbDecode),
        )
        mi.setParameter("uUvXform", app.repeatU, app.repeatV, app.offsetU, app.offsetV)
        mi.setParameter("uRotation", app.rotation)
        mi.setParameter("uKhrXform", khr.offsetU, khr.offsetV, khr.scaleU, khr.scaleV)
        mi.setParameter("uKhrRotation", khr.rotation)
        mi.setParameter("uTexture", texture ?: white, sampler)
        trackTextureBinding(texture, mi, cacheKind, cacheKey, "uTexture", "uUseTexture")
        val normalModeFlag = when {
            normalTexture == null -> 0f
            normalMapIsRg8 -> 2f
            else -> 1f
        }
        mi.setParameter("uUseNormalMap", normalModeFlag)
        mi.setParameter("uNormalScale", resolved.normalScale)
        mi.setParameter("uLegacyNormalUv", if (legacyNormalUv) 1f else 0f)
        mi.setParameter("uKhrNormalXform", kn.offsetU, kn.offsetV, kn.scaleU, kn.scaleV)
        mi.setParameter("uKhrNormalRotation", kn.rotation)
        mi.setParameter("uNormalMap", normalTexture ?: white, sampler)
        trackTextureBinding(normalTexture, mi, cacheKind, cacheKey, "uNormalMap", "uUseNormalMap")
        val legacySpec = resolved.legacySpecular
        val mrNative = safeTextureNativeObject(mrTexture)
        val occlusionNative = safeTextureNativeObject(occlusionTexture)
        val occlusionMode = LitMaterial.resolveOcclusionMode(
            hasLegacySpecular = legacySpec != null,
            occlusionStrength = resolved.occlusionStrength,
            mrNative = mrNative,
            khrMr = km,
            occlusionNative = occlusionNative,
            khrOcclusion = ko,
        )
        val separateOcclusionTex = if (occlusionMode == LitMaterial.OCCLUSION_MODE_SEPARATE) occlusionTexture else null
        mi.setParameter("uUseMetallicRoughnessMap", if (mrTexture != null) 1f else 0f)
        mi.setParameter("uUseOcclusionMap", occlusionMode)
        mi.setParameter("uOcclusionStrength", resolved.occlusionStrength)
        mi.setParameter("uLegacySpecularMode", if (legacySpec != null) 1f else 0f)
        mi.setParameter(
            "uSpecColor",
            legacySpec?.specColorR ?: 1f,
            legacySpec?.specColorG ?: 1f,
            legacySpec?.specColorB ?: 1f,
        )
        mi.setParameter("uSpecExp", legacySpec?.normalizedSpecExp ?: 0f)
        mi.setParameter("uEnvIntensity", legacySpec?.normalizedEnvIntensity ?: 0f)
        mi.setParameter("uKhrMrXform", km.offsetU, km.offsetV, km.scaleU, km.scaleV)
        mi.setParameter("uKhrMrRotation", km.rotation)
        mi.setParameter("uMetallicRoughnessMap", mrTexture ?: white, sampler)
        trackTextureBinding(mrTexture, mi, cacheKind, cacheKey, "uMetallicRoughnessMap", "uUseMetallicRoughnessMap")
        mi.setParameter("uKhrOcclusionXform", ko.offsetU, ko.offsetV, ko.scaleU, ko.scaleV)
        mi.setParameter("uKhrOcclusionRotation", ko.rotation)
        mi.setParameter("uOcclusionMap", separateOcclusionTex ?: white, sampler)
        trackTextureBinding(separateOcclusionTex, mi, cacheKind, cacheKey, "uOcclusionMap", "uUseOcclusionMap")
        mi.setParameter(
            "uUseEmissiveMap",
            TextureRebindLogic.resolveLitColorUseFlag(emissiveTexture != null, emissiveTextureRequiresShaderSrgbDecode),
        )
        mi.setParameter("uKhrEmissiveXform", ke.offsetU, ke.offsetV, ke.scaleU, ke.scaleV)
        mi.setParameter("uKhrEmissiveRotation", ke.rotation)
        mi.setParameter("uEmissiveMap", emissiveTexture ?: white, sampler)
        trackTextureBinding(emissiveTexture, mi, cacheKind, cacheKey, "uEmissiveMap", "uUseEmissiveMap")
        mi.setParameter("uUseProjector", 0f)
        applyProjectorShadowToInstance(mi, null, null)
        mi.setParameter("uProjMap", white, sampler)
        applyLocalBoxProbeToInstance(mi, null, null)
        if (!skipDoubleSidedOverride) {
            mi.setDoubleSided(resolved.doubleSided)
        }
    }

    fun applyLight(mi: MaterialInstance, l: Lighting) {
        mi.setParameter("uLightDir", l.lightDir[0], l.lightDir[1], l.lightDir[2])
        mi.setParameter("uLightColor", l.lightColor[0], l.lightColor[1], l.lightColor[2])
        mi.setParameter("uAmbientColor", l.ambient[0], l.ambient[1], l.ambient[2])
    }

    /** Re-apply the lighting to every cached world face instance (when the environment changes). */
    fun relight(l: Lighting) {
        lastLighting = l
        for ((key, mi) in instances.entries) {
            if (!key.hud) applyLight(mi, l)
        }
        for (mi in retiredUnlitInstances) applyLight(mi, l)
        unlitTerrainInstance?.let { mi ->
            if (safeMaterialNativeObject(mi) != 0L) applyLight(mi, l)
        }
    }

    /**
     * The water-fog uniforms (design §6, underwater bullet; session 247,
     * E-4): pushes the per-sync fog parameters into every cached unlit-blend,
     * lit (`prim_lit.mat`, `prim_lit_mask.mat`, `prim_lit_blend.mat`), and
     * terrain (`terrain.mat`) instance — all materials that carry the
     * per-material underwater fog term. Eye position is read directly in-shader
     * via Filament's built-in `getWorldCameraPosition()`, so camera movement
     * never triggers a uniform broadcast. `WorldRenderer.syncEnvironment` calls
     * this beside [relight] when environment fog state updates; newly created
     * instances inherit the cached values immediately via [fogStateCache]. The
     * `instances` map mixes opaque (`prim`) and blend (`primBlend`) instances,
     * so only non-HUD blend instances take the fog uniforms — setting a
     * parameter a material does not declare would spam Filament's log, and
     * opaque unlit/HUD `prim.mat` carries no water fog term.
     */
    private fun applyCachedLitGlobals(mi: MaterialInstance, includeFog: Boolean) {
        if (projectorState.hasAppliedProjector) {
            val shadowDelta = if (projectorState.hasBoundShadow) {
                ProjectorShadowBindingLogic.ShadowUpdateDelta.FULL_SYNC
            } else {
                ProjectorShadowBindingLogic.ShadowUpdateDelta.NONE
            }
            applyProjectorToInstance(
                mi,
                projectorState.lastAppliedProjector,
                projectorState.currentProjectorTexture,
                projectorState.currentProjectorShadowTexture,
                projectorState.boundLightSpaceMatrixOrNull(),
                applyShadow = shadowDelta.hasChanges,
                shadowDelta = shadowDelta,
                requiresShaderSrgbDecode = projectorState.currentProjectorRequiresShaderSrgbDecode,
            )
        }
        if (lastAmblitReady) {
            mi.setParameter("uAmblitGrey", lastAmblitGrey)
            mi.setParameter("uAmblitLightDir", lastAmblitDir[0], lastAmblitDir[1], lastAmblitDir[2])
            mi.setParameter("uAmblitWeight", lastAmblitWeight)
        }
        if (includeFog && fogStateCache.ready) {
            applyPrimWaterFog(mi, fogStateCache.color, fogStateCache.density, fogStateCache.ks, fogStateCache.waterHeight)
        }
        if (localBoxProbeState.hasBoundProbe) {
            applyLocalBoxProbeToInstance(mi, localBoxProbeState.currentTexture, localBoxProbeState.currentUniforms)
        }
    }

    fun refog(l: Lighting) {
        if (!fogStateCache.updateIfChanged(l)) {
            return
        }
        for ((key, mi) in instances.entries) {
            if (key.blend && !key.hud) applyFogParams(mi, l)
        }
        for (mi in retiredUnlitBlendInstances) applyFogParams(mi, l)
        forEachLitAndMaskedInstance { mi -> applyFogParams(mi, l) }
    }

    private fun applyFogParams(mi: MaterialInstance, l: Lighting) {
        applyPrimWaterFog(mi, fogStateCache.color, l.fogDensity, l.fogKS, l.waterHeight)
    }

    /**
     * The water-fog uniforms for one water prim's walls (studio-plan
     * water prims, Phase 5 track): unlike [applyFogParams], which takes the
     * region's [Lighting] fog, a prim's walls are fogged by the prim's OWN
     * water — its face-0 colour, its clarity-derived density, its water
     * level — because the eye→fragment ray passes through that prim's water.
     * `fogKS` is `1 / max(lightDir.z, 0.3)` (`llsettingsvo.cpp:1123`), the
     * same formula [Lighting.fogKS] uses; the caller passes the live light
     * direction's value.
     */
    fun applyPrimWaterFog(mi: MaterialInstance, fogColor: FloatArray, fogDensity: Float, fogKS: Float, waterHeight: Float) {
        mi.setParameter("uWaterFogColor", fogColor[0], fogColor[1], fogColor[2])
        mi.setParameter("uWaterFogDensity", fogDensity)
        mi.setParameter("uWaterFogKS", fogKS)
        mi.setParameter("uWaterHeight", waterHeight)
    }

    /**
     * The displacer-cut uniforms for one water.mat instance (Killer Frost
     * water prims, spec §3 `d`/`x`/`k`; Phase 5 track, step (c)+(d)): the
     * caller passes the cuts already selected for this water's level
     * ([WaterPrimRender.cutsForLevel]) — the Z-range straddle test is
     * CPU-side, so the shader tests XY only. The list is packed into the
     * [WaterPrimRender.MAX_DISPLACERS] slots in order; missing slots are
     * zeroed, and `uDisplacerCount` gates every slot in the shader, so a
     * stale slot is never read. Set unconditionally per sync, like the
     * other water uniforms — the same contract as [applyPrimWaterFog].
     */
    fun applyDisplacers(mi: MaterialInstance, cuts: List<WaterPrimRender.DisplacerCutGeometry>) {
        val n = minOf(cuts.size, WaterPrimRender.MAX_DISPLACERS)
        mi.setParameter("uDisplacerCount", n.toFloat())
        val rects = arrayOf("uDisplacerRect0", "uDisplacerRect1", "uDisplacerRect2", "uDisplacerRect3")
        val wakes = arrayOf("uDisplacerWake0", "uDisplacerWake1", "uDisplacerWake2", "uDisplacerWake3")
        for (i in 0 until WaterPrimRender.MAX_DISPLACERS) {
            val c = cuts.getOrNull(i)
            if (c != null && i < n) {
                mi.setParameter(rects[i], c.rect[0], c.rect[1], c.rect[2], c.rect[3])
                mi.setParameter(wakes[i], c.wakeStrength)
            } else {
                mi.setParameter(rects[i], 0f, 0f, 0f, 0f)
                mi.setParameter(wakes[i], 0f)
            }
        }
    }

    /**
     * The bound spot-light projector (design §6, E-3 material pass; session
     * 246): pushes one projector's frustum + texture into every cached lit,
     * lit-masked, and lit-blend instance, for the `postLighting` term in
     * prim_lit.mat / prim_lit_mask.mat / prim_lit_blend.mat. [projector] null
     * (or [texture] null) unbinds — `uUseProjector` 0, and clears any bound
     * shadow map. When called without explicit shadow arguments for an active
     * projector, any currently bound shadow texture and light-space matrix are
     * preserved so stationary frames return early with zero `setParameter` calls.
     */
    fun reproject(
        projector: SpotProjector?,
        texture: Texture?,
        requiresShaderSrgbDecode: Boolean = false,
    ) {
        reprojectInternal(
            projector = projector,
            texture = texture,
            updateShadow = false,
            shadowTexture = null,
            lightSpaceMatrix = null,
            requiresShaderSrgbDecode = requiresShaderSrgbDecode,
        )
    }

    /**
     * Explicit shadow-binding overload of [reproject]: when [shadowTexture] and
     * [lightSpaceMatrix] are supplied, the shader samples the dedicated 512x512
     * depth shadow map with 2x2 PCF; passing nulls clears the shadow binding and
     * falls back to `uProjShadow = 1f`.
     */
    fun reproject(
        projector: SpotProjector?,
        texture: Texture?,
        shadowTexture: Texture?,
        lightSpaceMatrix: FloatArray?,
        requiresShaderSrgbDecode: Boolean = false,
    ) {
        reprojectInternal(
            projector = projector,
            texture = texture,
            updateShadow = true,
            shadowTexture = shadowTexture,
            lightSpaceMatrix = lightSpaceMatrix,
            requiresShaderSrgbDecode = requiresShaderSrgbDecode,
        )
    }

    private fun reprojectInternal(
        projector: SpotProjector?,
        texture: Texture?,
        updateShadow: Boolean,
        shadowTexture: Texture?,
        lightSpaceMatrix: FloatArray?,
        requiresShaderSrgbDecode: Boolean = false,
    ) {
        val validTexture = validBindableTexture(texture)
        val validShadow = if (updateShadow) {
            validBindableTexture(shadowTexture)
        } else {
            null
        }
        val action = projectorState.updateProjector(
            projector = projector,
            validTexture = validTexture,
            updateShadow = updateShadow,
            validShadowTexture = validShadow,
            lightSpaceMatrix = lightSpaceMatrix,
            isTextureValid = { tex -> validBindableTexture(tex) != null },
            requiresShaderSrgbDecode = requiresShaderSrgbDecode,
        )
        when (action) {
            ProjectorUniformState.ReprojectAction.NONE -> return

            ProjectorUniformState.ReprojectAction.APPLY_PROJECTOR_ONLY -> {
                val boundProjector = projectorState.lastAppliedProjector
                val boundTexture = projectorState.currentProjectorTexture
                val boundRequiresShaderSrgbDecode = projectorState.currentProjectorRequiresShaderSrgbDecode
                forEachLitAndMaskedInstance { mi ->
                    applyProjectorToInstance(
                        mi = mi,
                        projector = boundProjector,
                        texture = boundTexture,
                        applyShadow = false,
                        requiresShaderSrgbDecode = boundRequiresShaderSrgbDecode,
                    )
                }
            }

            ProjectorUniformState.ReprojectAction.APPLY_PROJECTOR_AND_SHADOW -> {
                val boundProjector = projectorState.lastAppliedProjector
                val boundTexture = projectorState.currentProjectorTexture
                val boundRequiresShaderSrgbDecode = projectorState.currentProjectorRequiresShaderSrgbDecode
                val boundShadow = projectorState.currentProjectorShadowTexture
                val boundMatrix = projectorState.boundLightSpaceMatrixOrNull()
                val shadowDelta = projectorState.lastShadowDelta
                forEachLitAndMaskedInstance { mi ->
                    applyProjectorToInstance(
                        mi = mi,
                        projector = boundProjector,
                        texture = boundTexture,
                        shadowTexture = boundShadow,
                        lightSpaceMatrix = boundMatrix,
                        applyShadow = shadowDelta.hasChanges,
                        shadowDelta = shadowDelta,
                        requiresShaderSrgbDecode = boundRequiresShaderSrgbDecode,
                    )
                }
            }

            ProjectorUniformState.ReprojectAction.APPLY_SHADOW_ONLY -> {
                val boundShadow = projectorState.currentProjectorShadowTexture
                val boundMatrix = projectorState.boundLightSpaceMatrixOrNull()
                val shadowDelta = projectorState.lastShadowDelta
                if (!shadowDelta.hasChanges) return
                forEachLitAndMaskedInstance { mi ->
                    if (safeMaterialNativeObject(mi) != 0L) {
                        applyProjectorShadowToInstance(mi, boundShadow, boundMatrix, shadowDelta)
                    }
                }
            }
        }
    }

    /**
     * Update only the changed projector depth shadow map uniforms across all lit instances.
     * On stationary-spotlight ping-pong redraws this writes only `uProjShadowMap` (1 JNI call per
     * instance); on moving-spotlight redraws it writes `uProjLightSpaceMatrix` + `uProjShadowMap`
     * (2 JNI calls per instance). Passing nulls transitions `uUseProjShadowMap` to `0f` and
     * rebinds `uProjShadowMap` back to [white] when shadows are disabled or Battery Saver is active.
     */
    fun bindProjectorShadowMap(shadowTexture: Texture?, lightSpaceMatrix: FloatArray?) {
        val validShadow = validBindableTexture(shadowTexture)
        val delta = projectorState.updateShadowMapDelta(validShadow, lightSpaceMatrix)
        if (!delta.hasChanges) return
        val boundShadow = projectorState.currentProjectorShadowTexture
        val boundMatrix = projectorState.boundLightSpaceMatrixOrNull()
        forEachLitAndMaskedInstance { mi ->
            if (safeMaterialNativeObject(mi) != 0L) {
                applyProjectorShadowToInstance(mi, boundShadow, boundMatrix, delta)
            }
        }
    }

    private fun localBoxProbeCapsFor(mat: Material): LocalBoxProbeBindingLogic.BoxProbeParamCaps = localBoxProbeCapsCache.getOrPut(mat) {
        LocalBoxProbeBindingLogic.BoxProbeParamCaps.resolve { name -> mat.hasParameter(name) }
    }

    private fun applyLocalBoxProbeToInstance(
        mi: MaterialInstance,
        probeTexture: Texture?,
        uniforms: LocalBoxProbeBindingLogic.BoxProbeUniforms?,
    ) {
        val caps = localBoxProbeCapsFor(mi.material)
        LocalBoxProbeBindingLogic.applyBoxProbeParams(
            probeTexture = probeTexture,
            fallbackCubemap = whiteCubemap,
            uniforms = uniforms,
            caps = caps,
            setFloat = { name, value -> mi.setParameter(name, value) },
            setFloat3 = { name, x, y, z -> mi.setParameter(name, x, y, z) },
            setFloat4 = { name, x, y, z, w -> mi.setParameter(name, x, y, z, w) },
            setCubemap = { name, tex -> mi.setParameter(name, tex, cubemapClampSampler) },
        )
    }

    /**
     * Bind or unbind the active oriented box reflection probe cubemap and volume parameters across
     * all cached and retired lit prim [MaterialInstance]s. Passing `probeTexture = null`,
     * `uniforms = null`, or `weight <= 0` resets `uLocalProbeWeight` to `0f` and rebinds
     * `uLocalProbeMap` back to [whiteCubemap].
     */
    internal fun bindLocalBoxProbe(
        probeTexture: Texture?,
        uniforms: LocalBoxProbeBindingLogic.BoxProbeUniforms?,
    ) {
        val validTex = validBindableTexture(probeTexture)
        if (!localBoxProbeState.update(validTex, uniforms)) return
        val boundTex = localBoxProbeState.currentTexture
        val boundUniforms = localBoxProbeState.currentUniforms
        forEachLitPrimInstance { mi ->
            if (safeMaterialNativeObject(mi) != 0L) {
                applyLocalBoxProbeToInstance(mi, boundTex, boundUniforms)
            }
        }
    }

    /**
     * Unconditionally rebind all active and retired lit prim [MaterialInstance]s back to
     * [whiteCubemap] with `uLocalProbeWeight = 0f` before [LocalProbeCapturePass.releaseTargets]
     * or [LocalProbeCapturePass.destroy] retires any local probe cubemap.
     */
    fun unbindLocalBoxProbeToWhiteCubemap() {
        val _ = localBoxProbeState.clear()
        val _ = LocalBoxProbeBindingLogic.unbindAllInstancesToFallback(
            activeInstances = sequence {
                yieldAll(litInstances.values)
                yieldAll(litMaskedInstances.values)
                yieldAll(litBlendInstances.values)
            }.asIterable(),
            retiredInstances = sequence {
                yieldAll(retiredLitInstances)
                yieldAll(retiredLitMaskedInstances)
                yieldAll(retiredLitBlendInstances)
            }.asIterable(),
            fallbackCubemap = whiteCubemap,
            isInstanceAlive = { safeMaterialNativeObject(it) != 0L },
            capsFor = { localBoxProbeCapsFor(it.material) },
            setFloat = { mi, name, value -> mi.setParameter(name, value) },
            setCubemap = { mi, name, tex -> mi.setParameter(name, tex, cubemapClampSampler) },
        )
    }

    /**
     * Rebind all active and retired lit prim [MaterialInstance]s back to [whiteCubemap] if any
     * texture in [retiringTextures] is currently bound, preventing dangling cubemap handles in
     * Filament 1.81 `FMaterialInstance::commit()`.
     */
    fun unbindLocalBoxProbeIfRetiring(retiringTextures: Collection<Texture>) {
        if (retiringTextures.isEmpty()) return
        if (localBoxProbeState.referencesAny(retiringTextures)) {
            unbindLocalBoxProbeToWhiteCubemap()
        } else {
            // Defensive sweep on retired instances that may have been evicted while an earlier
            // probe cubemap was bound before localBoxProbeState switched to a newer probe.
            val _ = LocalBoxProbeBindingLogic.unbindAllInstancesToFallback(
                activeInstances = emptyList(),
                retiredInstances = sequence {
                    yieldAll(retiredLitInstances)
                    yieldAll(retiredLitMaskedInstances)
                    yieldAll(retiredLitBlendInstances)
                }.asIterable(),
                fallbackCubemap = whiteCubemap,
                isInstanceAlive = { safeMaterialNativeObject(it) != 0L },
                capsFor = { localBoxProbeCapsFor(it.material) },
                setFloat = { mi, name, value -> mi.setParameter(name, value) },
                setCubemap = { mi, name, tex -> mi.setParameter(name, tex, cubemapClampSampler) },
            )
        }
    }

    private fun shadowParamCapsFor(mat: Material): ProjectorShadowBindingLogic.ShadowParamCaps = shadowParamCapsCache.getOrPut(mat) {
        ProjectorShadowBindingLogic.ShadowParamCaps.resolve { name -> mat.hasParameter(name) }
    }

    private fun applyProjectorShadowToInstance(
        mi: MaterialInstance,
        shadowTexture: Texture?,
        lightSpaceMatrix: FloatArray?,
        delta: ProjectorShadowBindingLogic.ShadowUpdateDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.INITIALIZE,
    ) {
        if (!delta.hasChanges) return
        val caps = shadowParamCapsFor(mi.material)
        ProjectorShadowBindingLogic.applyShadowParams(
            shadowTexture = shadowTexture,
            fallbackTexture = white,
            lightSpaceMatrix = lightSpaceMatrix,
            caps = caps,
            delta = delta,
            setFloat = { name, value -> mi.setParameter(name, value) },
            setMat4 = { name, matrix -> mi.setParameter(name, MaterialInstance.FloatElement.MAT4, matrix, 0, 1) },
            setTexture = { name, tex -> mi.setParameter(name, tex, shadowMapSampler) },
        )
    }

    /**
     * Returns a dedicated [MaterialInstance] for a Second Life planar mirror prim (`isMirror == true`),
     * backed by `prim_mirror.filamat` (or falling back cleanly to [faceLit] if `prim_mirror` is unavailable).
     */
    fun faceMirror(
        app: FaceAppearance,
        mirrorLocalId: Long,
    ): MaterialInstance {
        val mat = primMirror ?: return faceLit(app, null)
        val mi = mirrorInstances.getOrPut(mirrorLocalId) {
            mat.createInstance().also { created ->
                if (mat.hasParameter("uRoughness")) created.setParameter("uRoughness", 0.05f)
                if (mat.hasParameter("uMetallic")) created.setParameter("uMetallic", 1.0f)
                val isActive = mirrorBindingState.isActiveFor(mirrorLocalId)
                applyMirrorToInstance(
                    mi = created,
                    mirrorTexture = if (isActive) mirrorBindingState.currentTexture else null,
                    mirrorMatrix = if (isActive) mirrorBindingState.currentMatrix else null,
                    strength = mirrorBindingState.currentStrength,
                )
            }
        }
        if (mat.hasParameter("uColor")) {
            val uColor = LitMaterial.resolveMirrorColor(app)
            mi.setParameter("uColor", uColor[0], uColor[1], uColor[2], uColor[3])
        }
        return mi
    }

    /**
     * Bind or unbind the dedicated planar mirror reflection texture and `proj * view` matrix,
     * scoping active sampling (`uUseMirrorMap = 1f`) strictly to [activeMirrorLocalId] while
     * unbinding all secondary entries in [mirrorInstances] to the glossy IBL fallback
     * (`uUseMirrorMap = 0f`). Passing `texture = null` or `activeMirrorLocalId = null` immediately
     * unbinds `uMirrorMap` on every live mirror instance (replacing it with [white]) so
     * [PlanarMirrorPass] can safely write to its `RenderTarget` without a read/write feedback loop.
     */
    fun bindPlanarMirrorMap(
        texture: Texture?,
        mirrorMatrix: FloatArray?,
        activeMirrorLocalId: Long? = null,
        strength: Float = 1f,
    ) {
        val validTexture = texture?.takeIf { safeTextureNativeObject(it) != 0L }
        val changed = mirrorBindingState.update(
            texture = validTexture,
            mirrorMatrix = mirrorMatrix,
            activeMirrorLocalId = activeMirrorLocalId,
            strength = strength,
        )
        if (!changed) return

        val effectiveActiveId = mirrorBindingState.activeMirrorLocalId
        val effectiveTexture = mirrorBindingState.currentTexture
        val effectiveMatrix = if (mirrorBindingState.hasCurrentMatrix) mirrorBindingState.currentMatrix else null
        val safeStrength = mirrorBindingState.currentStrength
        for ((localId, mi) in mirrorInstances) {
            if (safeMaterialNativeObject(mi) != 0L) {
                if (effectiveActiveId != null && localId == effectiveActiveId) {
                    applyMirrorToInstance(mi, effectiveTexture, effectiveMatrix, safeStrength)
                } else {
                    applyMirrorToInstance(mi, null, null, safeStrength)
                }
            }
        }
    }

    private fun mirrorParamCapsFor(mat: Material): MirrorBindingLogic.MirrorParamCaps = mirrorParamCapsCache.getOrPut(mat) {
        MirrorBindingLogic.MirrorParamCaps.resolve { name -> mat.hasParameter(name) }
    }

    private fun applyMirrorToInstance(
        mi: MaterialInstance,
        mirrorTexture: Texture?,
        mirrorMatrix: FloatArray?,
        strength: Float,
    ) {
        val caps = mirrorParamCapsFor(mi.material)
        MirrorBindingLogic.applyMirrorParams(
            mirrorTexture = mirrorTexture,
            fallbackTexture = white,
            mirrorMatrix = mirrorMatrix,
            strength = strength,
            caps = caps,
            setFloat = { name, value -> mi.setParameter(name, value) },
            setMat4 = { name, matrix -> mi.setParameter(name, MaterialInstance.FloatElement.MAT4, matrix, 0, 1) },
            setTexture = { name, tex -> mi.setParameter(name, tex, clampLinearSampler) },
        )
    }

    private fun applyProjectorToInstance(
        mi: MaterialInstance,
        projector: SpotProjector?,
        texture: Texture?,
        shadowTexture: Texture? = null,
        lightSpaceMatrix: FloatArray? = null,
        applyShadow: Boolean = true,
        shadowDelta: ProjectorShadowBindingLogic.ShadowUpdateDelta = ProjectorShadowBindingLogic.ShadowUpdateDelta.FULL_SYNC,
        requiresShaderSrgbDecode: Boolean = false,
    ) {
        if (projector == null || texture == null) {
            mi.setParameter("uUseProjector", 0f)
            mi.setParameter("uProjMap", white, sampler)
            if (applyShadow) {
                applyProjectorShadowToInstance(mi, null, null, shadowDelta)
            }
            return
        }
        mi.setParameter(
            "uUseProjector",
            TextureRebindLogic.resolveLitColorUseFlag(
                hasTexture = true,
                requiresShaderSrgbDecode = requiresShaderSrgbDecode,
            ),
        )
        mi.setParameter("uProjOrigin", projector.origin.x, projector.origin.y, projector.origin.z)
        mi.setParameter("uProjAxis", projector.axis.x, projector.axis.y, projector.axis.z)
        mi.setParameter("uProjRight", projector.right.x, projector.right.y, projector.right.z)
        mi.setParameter("uProjUp", projector.up.x, projector.up.y, projector.up.z)
        mi.setParameter("uProjTanHalfFov", projector.tanHalfFov)
        mi.setParameter("uProjAspect", projector.aspect)
        mi.setParameter("uProjNear", projector.near)
        mi.setParameter("uProjRange", projector.range)
        mi.setParameter("uProjFocus", projector.focus)
        mi.setParameter("uProjAmbiance", projector.ambiance)
        mi.setParameter("uProjLod", projector.projLod)
        mi.setParameter("uProjColor", projector.colorR, projector.colorG, projector.colorB)
        mi.setParameter("uProjFalloff", projector.falloff)
        mi.setParameter("uProjSize", projector.size)
        mi.setParameter("uProjCenter", projector.center.x, projector.center.y, projector.center.z)
        if (applyShadow) {
            applyProjectorShadowToInstance(mi, shadowTexture, lightSpaceMatrix, shadowDelta)
        }
        mi.setParameter("uProjMap", texture, sampler)
    }

    fun reamblit(grey: Float, lightDir: FloatArray, weight: Float) {
        if (lastAmblitReady &&
            kotlin.math.abs(lastAmblitGrey - grey) < 1e-4f &&
            kotlin.math.abs(lastAmblitDir[0] - lightDir[0]) < 1e-4f &&
            kotlin.math.abs(lastAmblitDir[1] - lightDir[1]) < 1e-4f &&
            kotlin.math.abs(lastAmblitDir[2] - lightDir[2]) < 1e-4f &&
            kotlin.math.abs(lastAmblitWeight - weight) < 1e-4f
        ) {
            return
        }
        lastAmblitReady = true
        lastAmblitGrey = grey
        lastAmblitDir[0] = lightDir[0]
        lastAmblitDir[1] = lightDir[1]
        lastAmblitDir[2] = lightDir[2]
        lastAmblitWeight = weight
        forEachLitAndMaskedInstance { mi ->
            mi.setParameter("uAmblitGrey", grey)
            mi.setParameter("uAmblitLightDir", lightDir[0], lightDir[1], lightDir[2])
            mi.setParameter("uAmblitWeight", weight)
        }
    }

    /** Create an animated sky-beam instance backed by the mobile-compiled `beacon.filamat` shader. */
    fun createBeaconInstance(r: Float = 0.15f, g: Float = 0.92f, b: Float = 1.0f, a: Float = 0.75f): MaterialInstance? {
        val mat = beacon ?: return null
        val linearColor = LitMaterial.resolveBeaconColor(r, g, b, a)
        return mat.createInstance().apply {
            setParameter("beamColor", linearColor[0], linearColor[1], linearColor[2], linearColor[3])
            setParameter("timeSeconds", 0f)
        }
    }

    /** Create a dedicated Fresnel silhouette instance backed by `avatar_silhouette.filamat`, or `null` if not yet attached. */
    fun createAvatarSilhouetteInstance(
        revealHeight: Float = app.linkpoint.viewer.world.shared.SharedAvatarRevealCoordinator.NO_CLIP_REVEAL_Z,
        lightweightMode: Boolean = false,
        normalOffset: Float = 0f,
        pulsePhase: Float = 0f,
    ): MaterialInstance? {
        val mat = avatarSilhouette ?: return null
        val mi = mat.createInstance()
        updateAvatarSilhouetteInstance(
            mi = mi,
            revealHeight = revealHeight,
            lightweightMode = lightweightMode,
            normalOffset = normalOffset,
            pulsePhase = pulsePhase,
        )
        return mi
    }

    /** Safely update silhouette uniforms on [mi] using [AvatarSilhouetteBindingLogic] parameter guards. */
    fun updateAvatarSilhouetteInstance(
        mi: MaterialInstance,
        revealHeight: Float,
        lightweightMode: Boolean,
        normalOffset: Float,
        pulsePhase: Float,
    ) {
        if (destroyed || safeMaterialNativeObject(mi) == 0L) return
        val mat = mi.material
        val caps = silhouetteParamCapsCache.getOrPut(mat) {
            AvatarSilhouetteBindingLogic.SilhouetteParamCaps.resolve { name -> mat.hasParameter(name) }
        }
        AvatarSilhouetteBindingLogic.applySilhouetteParams(
            caps = caps,
            revealHeight = revealHeight,
            lightweightMode = lightweightMode,
            normalOffset = normalOffset,
            pulsePhase = pulsePhase,
            setFloat = { name, v -> mi.setParameter(name, v) },
            setFloat4 = { name, x, y, z, w -> mi.setParameter(name, x, y, z, w) },
        )
    }

    fun destroy() {
        destroyed = true
        cancelPendingWarmups()
        terrainInstance = null
        unlitTerrainInstance = null
        TextureBindingIndexLogic.clear(textureBindings, instanceTextures)
        projectorState.clear()
        shadowParamCapsCache.clear()
        val allInstances = Collections.newSetFromMap(IdentityHashMap<MaterialInstance, Boolean>())
        allInstances.addAll(instances.values)
        allInstances.addAll(litInstances.values)
        allInstances.addAll(litMaskedInstances.values)
        allInstances.addAll(litBlendInstances.values)
        allInstances.addAll(retiredInstances)
        for (mi in allInstances) {
            if (safeMaterialNativeObject(mi) != 0L) {
                engine.destroyMaterialInstance(mi)
            }
        }
        instances.clear()
        litInstances.clear()
        litMaskedInstances.clear()
        litBlendInstances.clear()
        retiredInstances.clear()
        retiredLitInstances.clear()
        retiredLitMaskedInstances.clear()
        retiredLitBlendInstances.clear()
        retiredUnlitInstances.clear()
        retiredUnlitBlendInstances.clear()
        for (mi in mirrorInstances.values) {
            if (safeMaterialNativeObject(mi) != 0L) {
                engine.destroyMaterialInstance(mi)
            }
        }
        mirrorInstances.clear()
        mirrorParamCapsCache.clear()
        mirrorBindingState.clear()
        silhouetteParamCapsCache.clear()
        engine.destroyTexture(white)
        engine.destroyTexture(whiteCubemap)
        for (m in listOf(prim, primMask, primBlend, primLit, primLitMask, particle, particleAdd, flat, terrain, sky, water, underwater, clouds, stars)) engine.destroyMaterial(m)
        primBlend2Pass?.let { engine.destroyMaterial(it) }
        primLitBlend?.let { engine.destroyMaterial(it) }
        primLitBlend2Pass?.let { engine.destroyMaterial(it) }
        beacon?.let { engine.destroyMaterial(it) }
        auroraSky?.let { engine.destroyMaterial(it) }
        godRays?.let { engine.destroyMaterial(it) }
        weatherPrecip?.let { engine.destroyMaterial(it) }
        primMirror?.let { engine.destroyMaterial(it) }
        waterLit?.let { engine.destroyMaterial(it) }
        probeGgxPrefilter?.let { engine.destroyMaterial(it) }
        avatarSilhouette?.let { engine.destroyMaterial(it) }
        primBlend2Pass = null
        primLitBlend = null
        primLitBlend2Pass = null
        beacon = null
        auroraSky = null
        godRays = null
        weatherPrecip = null
        primMirror = null
        waterLit = null
        probeGgxPrefilter = null
        avatarSilhouette = null
    }

    companion object {
        /** Core materials required for first-frame world rendering. */
        val CORE_MATERIAL_NAMES: List<String> = listOf(
            "prim",
            "prim_mask",
            "prim_blend",
            "prim_blend_2pass",
            "prim_lit",
            "prim_lit_mask",
            "prim_lit_blend",
            "prim_lit_blend_2pass",
            "particle",
            "particle_add",
            "flat",
            "terrain",
            "sky",
            "water",
            "underwater",
            "clouds",
            "stars",
        )

        /**
         * Resolve the canonical unlit material name for [Materials.face], routing double-sided
         * non-HUD blended faces to `prim_blend_2pass` only when [allowTwoPassBlend] is true.
         */
        fun selectUnlitMaterialName(
            blend: Boolean,
            masked: Boolean,
            doubleSided: Boolean,
            allowTwoPassBlend: Boolean,
            hud: Boolean = false,
        ): String = when {
            masked -> "prim_mask"
            blend && !hud && doubleSided && allowTwoPassBlend -> WorldRenderOptimization.SHADER_PATH_PRIM_BLEND_2PASS
            blend -> WorldRenderOptimization.SHADER_PATH_PRIM_BLEND
            else -> "prim"
        }

        /**
         * Resolve the canonical lit-blend material name for [Materials.faceLitBlend], routing
         * double-sided blended faces to `prim_lit_blend_2pass` only when [allowTwoPassBlend] is true.
         */
        fun selectLitBlendMaterialName(
            doubleSided: Boolean,
            allowTwoPassBlend: Boolean,
        ): String = if (doubleSided && allowTwoPassBlend) {
            WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND_2PASS
        } else {
            WorldRenderOptimization.SHADER_PATH_PRIM_LIT_BLEND
        }

        /** Optional materials compiled/loaded asynchronously and attached incrementally. */
        val OPTIONAL_MATERIAL_NAMES: List<String> = listOf(
            "beacon",
            "aurora_sky",
            "god_rays",
            "weather_precip",
            "probe_ggx_prefilter",
            "avatar_silhouette",
        )

        /** Optional and tier-gated materials eligible for async staging on runtime tier upgrades. */
        val TIER_STAGEABLE_MATERIAL_NAMES: List<String> =
            OPTIONAL_MATERIAL_NAMES + listOf(
                RenderTierPolicy.MATERIAL_PRIM_MIRROR,
                RenderTierPolicy.MATERIAL_WATER_LIT,
                RenderTierPolicy.MATERIAL_PRIM_BLEND_2PASS,
                RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND,
                RenderTierPolicy.MATERIAL_PRIM_LIT_BLEND_2PASS,
            )

        /**
         * Resolve the ordered list of core materials to preload and build at startup for [deviceTier],
         * omitting disabled blend materials on constrained devices.
         */
        fun selectCoreStartupMaterialNames(deviceTier: DeviceTier): List<String> {
            val policy = RenderTierPolicy.forTier(deviceTier)
            return CORE_MATERIAL_NAMES.filter(policy::isMaterialEnabled)
        }

        /** Returns whether `prim_mirror` should be loaded eagerly during [Materials] construction. */
        fun shouldLoadPrimMirrorAtStartup(deviceTier: DeviceTier): Boolean = RenderTierPolicy.forTier(deviceTier).allowPlanarMirrors

        /** Returns whether `water_lit` should be loaded eagerly during [Materials] construction. */
        fun shouldLoadWaterLitAtStartup(deviceTier: DeviceTier): Boolean = RenderTierPolicy.forTier(deviceTier).isMaterialEnabled(RenderTierPolicy.MATERIAL_WATER_LIT)

        /**
         * Resolve the ordered list of core shader warmup targets for [deviceTier],
         * [allowTwoPassBlend], [hasPrimMirror], and [hasWaterLit], filtering through
         * [RenderTierPolicy.filterWarmupMaterialNames].
         */
        fun selectCoreWarmupMaterialNames(
            deviceTier: DeviceTier,
            allowTwoPassBlend: Boolean = true,
            hasPrimMirror: Boolean = shouldLoadPrimMirrorAtStartup(deviceTier),
            hasWaterLit: Boolean = shouldLoadWaterLitAtStartup(deviceTier),
        ): List<String> = RenderTierPolicy.forTier(deviceTier).filterWarmupMaterialNames(
            materialNames = MaterialVariantWarmupCoordinator.CORE_WARMUP_MATERIAL_NAMES,
            allowTwoPassBlend = allowTwoPassBlend,
        ).filter { name ->
            (name != RenderTierPolicy.MATERIAL_PRIM_MIRROR || hasPrimMirror) &&
                (name != RenderTierPolicy.MATERIAL_WATER_LIT || hasWaterLit)
        }

        const val DEFAULT_MAX_UNLIT_INSTANCES: Int = RenderTierPolicy.STANDARD_MAX_UNLIT_INSTANCES
        const val DEFAULT_MAX_LIT_INSTANCES: Int = RenderTierPolicy.STANDARD_MAX_LIT_INSTANCES
        const val DEFAULT_MAX_LIT_MASKED_INSTANCES: Int = RenderTierPolicy.STANDARD_MAX_LIT_MASKED_INSTANCES
        const val DEFAULT_MAX_LIT_BLEND_INSTANCES: Int = RenderTierPolicy.STANDARD_MAX_LIT_BLEND_INSTANCES

        /** Per-tier ceilings for the four [BoundedMaterialCache] maps owned by [Materials]. */
        data class MaterialCacheCaps(
            val maxUnlit: Int,
            val maxLit: Int,
            val maxLitMasked: Int,
            val maxLitBlend: Int,
        ) {
            val total: Int get() = maxUnlit + maxLit + maxLitMasked + maxLitBlend
        }

        fun cacheCapsFor(deviceTier: DeviceTier): MaterialCacheCaps {
            val policy = RenderTierPolicy.forTier(deviceTier)
            return MaterialCacheCaps(
                maxUnlit = policy.maxUnlitMaterialInstances,
                maxLit = policy.maxLitMaterialInstances,
                maxLitMasked = policy.maxLitMaskedMaterialInstances,
                maxLitBlend = policy.maxLitBlendMaterialInstances,
            )
        }

        fun clampCacheCaps(
            deviceTier: DeviceTier,
            maxUnlit: Int,
            maxLit: Int,
            maxLitMasked: Int,
            maxLitBlend: Int,
        ): MaterialCacheCaps {
            val tierCaps = cacheCapsFor(deviceTier)
            return MaterialCacheCaps(
                maxUnlit = minOf(maxUnlit, tierCaps.maxUnlit),
                maxLit = minOf(maxLit, tierCaps.maxLit),
                maxLitMasked = minOf(maxLitMasked, tierCaps.maxLitMasked),
                maxLitBlend = minOf(maxLitBlend, tierCaps.maxLitBlend),
            )
        }

        private const val NO_WATER_FOG_HEIGHT: Float = -1e6f
        private val HUD_NO_FOG_COLOR: FloatArray = floatArrayOf(0f, 0f, 0f)
        private val HUD_NEUTRAL_LIGHTING: Lighting = Lighting(
            lightDir = floatArrayOf(0f, 0f, 1f),
            lightColor = floatArrayOf(1f, 1f, 1f),
            ambient = floatArrayOf(1f, 1f, 1f),
        )
    }
}
