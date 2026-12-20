package app.linkpoint.viewer.world.gles

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.ResolvedStudioLight
import app.linkpoint.core.scene.StudioLightState
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.LitMaterial
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/** Material texture slot tracked on [GlesDrawItem] for incremental GPU texture rebinding. */
enum class GlesTextureSlot {
    DIFFUSE,
    NORMAL,
    METALLIC_ROUGHNESS,
    EMISSIVE,
}

/**
 * Policy describing how a newly uploaded diffuse texture's alpha channel affects a [GlesDrawItem]
 * during incremental in-place rebinding.
 */
enum class GlesDiffuseAlphaPolicy {
    /** Texture alpha does not alter bucket membership or `alphaCutoff`. */
    FIXED,

    /** Prim/attachment face whose opaque/transparent bucket follows diffuse texture alpha. */
    BLEND_ON_ALPHA,

    /** Classic avatar body face whose `alphaCutoff` switches to `0.5f` when diffuse has alpha. */
    AVATAR_MASK_ON_ALPHA,

    /** Debug highlight-transparent face that must rebuild if diffuse texture introduces alpha. */
    REBUILD_ON_ALPHA,
}

/**
 * Pure-Kotlin snapshot of a resident GLES texture's binding metadata used to update [GlesDrawItem]
 * handles in place without requiring an active EGL/GL context.
 */
data class GlesResolvedTextureBinding(
    val glId: Int,
    val isTopDown: Boolean = false,
    val hasAlpha: Boolean = false,
    val isFullyTransparent: Boolean = false,
    val isSrgb: Boolean = false,
)

/** Summary of an incremental texture-binding pass over a draw-item list. */
data class GlesTextureRebindResult(
    val updatedCount: Int = 0,
    val requiresFullRebuild: Boolean = false,
    val bucketChanged: Boolean = false,
    val opaqueSortKeyChanged: Boolean = false,
)

/** One dynamic point/spot light packed for OpenGL ES shader uniforms. */
data class GlesLightUniform(
    val x: Float,
    val y: Float,
    val z: Float,
    val radius: Float,
    val r: Float,
    val g: Float,
    val b: Float,
    val intensity: Float,
)

/**
 * Map the resolved client-only studio light onto the GLES point-light
 * uniform array. The GLES shaders attenuate point lights by
 * (1 - d / radius)^2 scaled by the uniform intensity, where prim lights
 * carry SL intensity (1.0 = full). The studio light's candela scale is
 * normalized so the default intensity equals one full prim light; the
 * thermal cap and the user maximum then read as fractions/multiples of
 * that. Radius is the resolver's falloff distance.
 */
internal fun glesStudioLightUniform(resolved: ResolvedStudioLight): GlesLightUniform = GlesLightUniform(
    x = resolved.position.x,
    y = resolved.position.y,
    z = resolved.position.z,
    radius = resolved.falloffMeters,
    r = resolved.colorR,
    g = resolved.colorG,
    b = resolved.colorB,
    intensity = resolved.intensityCandela / StudioLightState.DEFAULT_INTENSITY_CANDELA,
)

/**
 * Merge the studio light into the budgeted prim-light selection. The
 * studio light is the user's own portrait light, so it reserves the
 * first slot and prim lights fill the rest; the result never exceeds
 * [maxLights], and a zero budget yields no lights at all (the caller
 * must not claim a thermal cap for a light that was not emitted).
 */
internal fun mergeGlesStudioLight(
    selected: List<GlesLightUniform>,
    studio: GlesLightUniform?,
    maxLights: Int,
): List<GlesLightUniform> {
    if (maxLights <= 0) return emptyList()
    if (studio == null) return selected.take(maxLights)
    return (listOf(studio) + selected).take(maxLights)
}

/**
 * One surface face scheduled for rendering in the OpenGL ES opaque or alpha pass.
 *
 * Generic over [T] (the GPU mesh buffer handle) so [GlesDrawListPlanner] stays 100% pure-Kotlin
 * and unit-testable on the JVM without requiring a live EGL/GL context.
 */
data class GlesDrawItem<T>(
    val localId: Long,
    val mesh: T,
    val modelMatrix: FloatArray,
    val textureGlId: Int,
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    val colorA: Float,
    val repeatU: Float = 1f,
    val repeatV: Float = 1f,
    val offsetU: Float = 0f,
    val offsetV: Float = 0f,
    val cosRot: Float = 1f,
    val sinRot: Float = 0f,
    /**
     * Second Life `FaceAppearance.texGen` mode (`TEX_GEN_DEFAULT` or `TEX_GEN_PLANAR`).
     * Retained for draw-item metadata; [app.linkpoint.core.scene.PlanarUvProjector] bakes
     * planar UVs at geometry build time rather than in shaders.
     */
    val texGen: Int = FaceAppearance.TEX_GEN_DEFAULT,
    val shininess: Int = 0,
    val bumpiness: Int = 0,
    val alphaCutoff: Float = 0f,
    val glow: Float = 0f,
    val fullbright: Boolean = false,
    val isTransparent: Boolean = false,
    val isRigged: Boolean = false,
    val boneMatrices: FloatArray? = null,
    val boneCount: Int = 0,
    var distSq: Float = 0f,
    /** Groups rigged faces sharing the same avatar/animesh skeleton so BoneUniforms UBO uploads once. */
    val skeletonGroupKey: Long = 0L,
    /** True when this face uses the ES 3.0 PBR linear path (explicit glTF 2.0 PBR or legacy dielectric PBR). */
    val isPbr: Boolean = false,
    val metallic: Float = 0f,
    val roughness: Float = 0.85f,
    val emissiveR: Float = 0f,
    val emissiveG: Float = 0f,
    val emissiveB: Float = 0f,
    val normalScale: Float = 1f,
    val occlusionStrength: Float = 0f,
    val doubleSided: Boolean = false,
    val normalTexGlId: Int = 0,
    val mrTexGlId: Int = 0,
    val emissiveTexGlId: Int = 0,
    val hasNormalMap: Boolean = false,
    val hasMrMap: Boolean = false,
    val hasEmissiveMap: Boolean = false,
    val textureFlipY: Boolean = false,
    val normalTexFlipY: Boolean = false,
    val mrTexFlipY: Boolean = false,
    val emissiveTexFlipY: Boolean = false,
    val textureIsSrgb: Boolean = false,
    val emissiveTexIsSrgb: Boolean = false,
    val baseKhr: TextureTransform? = null,
    val normalKhr: TextureTransform? = null,
    val mrKhr: TextureTransform? = null,
    val emissiveKhr: TextureTransform? = null,
    /** True when this face evaluates legacy RenderMaterials specular channels on ES 3.0. */
    val legacySpecularMode: Boolean = false,
    /** True when this face samples a legacy RenderMaterials NormMap with Second Life teUv math. */
    val legacyNormalUv: Boolean = false,
    /** True when PRIM_ALPHA_MODE_EMISSIVE routes diffuse texture alpha into emissive output. */
    val emissiveMask: Boolean = false,
    val specColorR: Float = 1f,
    val specColorG: Float = 1f,
    val specColorB: Float = 1f,
    /** Normalized legacy SpecExp in [0f, 1f]. */
    val specExp: Float = 0f,
    /** Normalized legacy EnvIntensity in [0f, 1f]. */
    val envIntensity: Float = 0f,
    val textureAnim: TextureAnimParams? = null,
    val faceIndex: Int = -1,
    val baseRotation: Float = 0f,
    /** World-space bounding sphere radius in meters (`POSITIVE_INFINITY` = bounds unknown). */
    val worldBoundingRadius: Float = Float.POSITIVE_INFINITY,
    /** True when this draw item renders an avatar loading/reveal Fresnel silhouette shell. */
    val isSilhouette: Boolean = false,
    /** World-space Z sweep height for feet-up reveal (`-1e6f` while loading). */
    val silhouetteRevealHeight: Float = -1_000_000f,
    /** True when Battery Saver, CONSERVE tier, or Simple Silhouette mode requires flat translucent fallback. */
    val silhouetteLightweight: Boolean = false,
    /** Subtle breathing pulse phase in radians while loading. */
    val silhouettePulsePhase: Float = 0f,
    /** Small outward normal push in meters during reveal sweep to prevent Z-fighting. */
    val silhouetteNormalOffset: Float = 0f,
    /** Asset UUID bound or pending for the diffuse/base-color texture slot, if any. */
    val diffuseTextureId: UUID? = null,
    /** Asset UUID bound or pending for the tangent-space normal map slot, if any. */
    val normalTextureId: UUID? = null,
    /** Asset UUID bound or pending for the metallic-roughness or legacy specular map slot, if any. */
    val mrTextureId: UUID? = null,
    /** Asset UUID bound or pending for the PBR emissive map slot, if any. */
    val emissiveTextureId: UUID? = null,
    /** How newly uploaded diffuse texture alpha affects bucket membership or alpha masking. */
    val diffuseAlphaPolicy: GlesDiffuseAlphaPolicy = GlesDiffuseAlphaPolicy.FIXED,
    /** True when an avatar body face is currently tinted with the skin placeholder color until its baked texture arrives. */
    val usesAvatarPlaceholderTint: Boolean = false,
)

internal const val DRAW_UV_REPEAT_U = 0
internal const val DRAW_UV_REPEAT_V = 1
internal const val DRAW_UV_OFFSET_U = 2
internal const val DRAW_UV_OFFSET_V = 3
internal const val DRAW_UV_COS_ROT = 4
internal const val DRAW_UV_SIN_ROT = 5
internal const val DRAW_UV_SCRATCH_SIZE = 6

/** Returns [anim] only when it actively applies to [faceIndex], otherwise `null`. */
internal fun resolveFaceTextureAnim(
    anim: TextureAnimParams?,
    faceIndex: Int,
): TextureAnimParams? = anim?.takeIf { it.appliesToFace(faceIndex) }

/**
 * Evaluates draw-time UV uniforms `[repeatU, repeatV, offsetU, offsetV, cosRot, sinRot]` for
 * [item] at [elapsedSeconds] into [outUv] (length >= [DRAW_UV_SCRATCH_SIZE]) without allocating.
 */
internal fun <T> evaluateDrawItemUv(
    item: GlesDrawItem<T>,
    elapsedSeconds: Float,
    outUv: FloatArray,
) {
    require(outUv.size >= DRAW_UV_SCRATCH_SIZE) {
        "outUv array must have length >= $DRAW_UV_SCRATCH_SIZE, got ${outUv.size}"
    }
    val anim = item.textureAnim
    if (anim != null) {
        anim.evaluateUv(
            baseRepeatU = item.repeatU,
            baseRepeatV = item.repeatV,
            baseOffsetU = item.offsetU,
            baseOffsetV = item.offsetV,
            baseRotation = item.baseRotation,
            faceIndex = item.faceIndex,
            timeSeconds = elapsedSeconds,
            out = outUv,
        )
        val rot = outUv[TextureAnimParams.UV_ROTATION]
        outUv[DRAW_UV_COS_ROT] = cos(rot)
        outUv[DRAW_UV_SIN_ROT] = sin(rot)
    } else {
        outUv[DRAW_UV_REPEAT_U] = item.repeatU
        outUv[DRAW_UV_REPEAT_V] = item.repeatV
        outUv[DRAW_UV_OFFSET_U] = item.offsetU
        outUv[DRAW_UV_OFFSET_V] = item.offsetV
        outUv[DRAW_UV_COS_ROT] = item.cosRot
        outUv[DRAW_UV_SIN_ROT] = item.sinRot
    }
}

/** Partitioned and sorted draw queues for one frame, following Lumiya's opaque -> alpha passes. */
data class GlesDrawListBuckets<T>(
    val opaque: List<GlesDrawItem<T>>,
    val transparent: List<GlesDrawItem<T>>,
)

/**
 * Pure-Kotlin draw-list planner modeled on Lumiya's `DrawList` pipeline:
 * - Opaque faces are sorted by resolved shader program ([resolveProgramId]), rigging/skeleton group
 *   (`isRigged`, `skeletonGroupKey`), alpha-masking (`alphaCutoff > 0f`), coarse quantized depth
 *   bucket ([quantizeOpaqueDepthBucket]) for early-Z efficiency, bound `textureGlId` for texture
 *   batching within each depth band, and exact `distSq` as a front-to-back tie-breaker.
 * - Transparent faces are sorted strictly back-to-front (`distSq` descending) for accurate alpha blending.
 * - Up to [GlesShaderCatalog.MAX_POINT_LIGHTS] nearest active lights are selected per frame.
 */
object GlesDrawListPlanner {
    private const val DEPTH_BUCKET_0_MAX_DIST_SQ = 64f // < 8 m
    private const val DEPTH_BUCKET_1_MAX_DIST_SQ = 256f // 8..16 m
    private const val DEPTH_BUCKET_2_MAX_DIST_SQ = 1024f // 16..32 m
    private const val DEPTH_BUCKET_3_MAX_DIST_SQ = 4096f // 32..64 m
    private const val DEPTH_BUCKET_4_MAX_DIST_SQ = 16384f // 64..128 m
    private const val DEPTH_BUCKET_5_MAX_DIST_SQ = 65536f // 128..256 m
    private const val DEPTH_BUCKET_FAR = 6
    private const val DEPTH_BUCKET_NAN = 7

    /**
     * Returns true when a fullbright face needs `PRIM_LIT` (with `uFullbright = 1.0`) instead of
     * `PRIM_UNLIT` so glTF 2.0 PBR KHR UV transforms and emissive maps/factors remain active.
     */
    fun <T> requiresLitFullbright(item: GlesDrawItem<T>): Boolean = item.isPbr ||
        item.emissiveMask ||
        item.hasEmissiveMap ||
        item.emissiveR > 0f ||
        item.emissiveG > 0f ||
        item.emissiveB > 0f ||
        item.baseKhr != null ||
        item.emissiveKhr != null

    /** Resolve the shader program for a draw item while preserving PBR/emissive fullbright faces. */
    fun <T> resolveProgramId(item: GlesDrawItem<T>): GlesShaderProgramId = when {
        item.isSilhouette -> GlesShaderProgramId.AVATAR_SILHOUETTE
        item.isRigged && item.boneMatrices != null -> GlesShaderProgramId.RIGGED_MESH
        item.fullbright && !requiresLitFullbright(item) -> GlesShaderProgramId.PRIM_UNLIT
        else -> GlesShaderProgramId.PRIM_LIT
    }

    /** Stable opaque pass ordering for resolved draw-item shader programs. */
    private fun programSortOrder(programId: GlesShaderProgramId): Int = when (programId) {
        GlesShaderProgramId.PRIM_LIT -> 0
        GlesShaderProgramId.PRIM_UNLIT -> 1
        GlesShaderProgramId.RIGGED_MESH -> 2
        GlesShaderProgramId.AVATAR_SILHOUETTE -> 3
        else -> 4 + programId.ordinal
    }

    /**
     * Quantizes squared camera distance into coarse power-of-2 depth bands (`<8m`, `8..16m`,
     * `16..32m`, `32..64m`, `64..128m`, `128..256m`, `>=256m`, `NaN`).
     *
     * Coarse buckets preserve front-to-back early-Z rejection across depth bands while allowing
     * items at different distances within the same band to batch shared textures.
     */
    internal fun quantizeOpaqueDepthBucket(distSq: Float): Int = when {
        distSq.isNaN() -> DEPTH_BUCKET_NAN
        distSq < DEPTH_BUCKET_0_MAX_DIST_SQ -> 0
        distSq < DEPTH_BUCKET_1_MAX_DIST_SQ -> 1
        distSq < DEPTH_BUCKET_2_MAX_DIST_SQ -> 2
        distSq < DEPTH_BUCKET_3_MAX_DIST_SQ -> 3
        distSq < DEPTH_BUCKET_4_MAX_DIST_SQ -> 4
        distSq < DEPTH_BUCKET_5_MAX_DIST_SQ -> 5
        else -> DEPTH_BUCKET_FAR
    }

    /** Resolve the diagnostic shader path label aligned with [resolveProgramId] and [requiresLitFullbright]. */
    fun <T> resolveShaderPathLabel(item: GlesDrawItem<T>): String = when (resolveProgramId(item)) {
        GlesShaderProgramId.AVATAR_SILHOUETTE -> GlesShaderProgramId.AVATAR_SILHOUETTE.programName
        GlesShaderProgramId.RIGGED_MESH -> GlesShaderProgramId.RIGGED_MESH.programName
        GlesShaderProgramId.PRIM_UNLIT -> GlesShaderProgramId.PRIM_UNLIT.programName
        else -> if (item.isPbr) "gles_prim_pbr" else GlesShaderProgramId.PRIM_LIT.programName
    }

    /**
     * Resolve the directional sun shadow-map shader program for an opaque/masked caster.
     *
     * Falls back cleanly to unmasked shadow shaders when deferred masked programs have not
     * finished compiling during early frame warmup.
     */
    fun <T> resolveShadowProgramId(
        item: GlesDrawItem<T>,
        riggedAvailable: Boolean = true,
        maskedStaticAvailable: Boolean = true,
        maskedRiggedAvailable: Boolean = true,
    ): GlesShaderProgramId {
        val isRiggedCandidate = item.isRigged && item.boneMatrices != null && item.boneCount > 0
        val isMasked = item.alphaCutoff > 0f
        return when {
            isRiggedCandidate && isMasked -> when {
                maskedRiggedAvailable -> GlesShaderProgramId.SHADOW_RIGGED_MASKED
                riggedAvailable -> GlesShaderProgramId.SHADOW_RIGGED
                maskedStaticAvailable -> GlesShaderProgramId.SHADOW_DEPTH_MASKED
                else -> GlesShaderProgramId.SHADOW_DEPTH
            }

            isRiggedCandidate -> if (riggedAvailable) GlesShaderProgramId.SHADOW_RIGGED else GlesShaderProgramId.SHADOW_DEPTH

            isMasked -> if (maskedStaticAvailable) GlesShaderProgramId.SHADOW_DEPTH_MASKED else GlesShaderProgramId.SHADOW_DEPTH

            else -> GlesShaderProgramId.SHADOW_DEPTH
        }
    }

    private val OPAQUE_COMPARATOR =
        Comparator<GlesDrawItem<*>> { a, b ->
            var cmp = programSortOrder(resolveProgramId(a)).compareTo(programSortOrder(resolveProgramId(b)))
            if (cmp != 0) return@Comparator cmp
            cmp = a.isRigged.compareTo(b.isRigged)
            if (cmp != 0) return@Comparator cmp
            cmp = a.skeletonGroupKey.compareTo(b.skeletonGroupKey)
            if (cmp != 0) return@Comparator cmp
            cmp = (a.alphaCutoff > 0f).compareTo(b.alphaCutoff > 0f)
            if (cmp != 0) return@Comparator cmp
            cmp = quantizeOpaqueDepthBucket(a.distSq).compareTo(quantizeOpaqueDepthBucket(b.distSq))
            if (cmp != 0) return@Comparator cmp
            cmp = a.textureGlId.compareTo(b.textureGlId)
            if (cmp != 0) return@Comparator cmp
            a.distSq.compareTo(b.distSq)
        }

    private val TRANSPARENT_COMPARATOR =
        Comparator<GlesDrawItem<*>> { a, b ->
            b.distSq.compareTo(a.distSq)
        }

    fun <T> planDrawLists(items: List<GlesDrawItem<T>>): GlesDrawListBuckets<T> {
        if (items.isEmpty()) return GlesDrawListBuckets(emptyList(), emptyList())
        val opaque = ArrayList<GlesDrawItem<T>>(items.size)
        val transparent = ArrayList<GlesDrawItem<T>>(items.size / 4)
        for (i in items.indices) {
            val item = items[i]
            if (item.isTransparent) {
                transparent += item
            } else {
                opaque += item
            }
        }
        opaque.sortWith(OPAQUE_COMPARATOR)
        transparent.sortWith(TRANSPARENT_COMPARATOR)
        return GlesDrawListBuckets(opaque = opaque, transparent = transparent)
    }

    internal fun <T> sortOpaqueInPlace(items: MutableList<GlesDrawItem<T>>) {
        items.sortWith(OPAQUE_COMPARATOR)
    }

    internal fun <T> sortTransparentInPlace(items: MutableList<GlesDrawItem<T>>) {
        items.sortWith(TRANSPARENT_COMPARATOR)
    }

    fun selectNearestLights(
        candidates: List<GlesLightUniform>,
        eyePos: Vec3,
        maxLights: Int = GlesShaderCatalog.MAX_POINT_LIGHTS,
    ): List<GlesLightUniform> {
        if (candidates.isEmpty() || maxLights <= 0) return emptyList()
        val limit = minOf(maxLights, candidates.size)
        val scores = FloatArray(limit)
        val selected = ArrayList<GlesLightUniform>(limit)
        for (i in candidates.indices) {
            val light = candidates[i]
            if (!(light.radius > 0.05f && light.intensity > 0.01f)) continue
            val dx = light.x - eyePos.x
            val dy = light.y - eyePos.y
            val dz = light.z - eyePos.z
            val distSq = dx * dx + dy * dy + dz * dz
            // Prefer lights closer to the camera and larger in radius.
            val score = distSq / (light.radius * light.radius).coerceAtLeast(1f)
            val count = selected.size
            if (count == limit && score.compareTo(scores[count - 1]) >= 0) {
                continue
            }
            var pos =
                if (count < limit) {
                    selected += light
                    count
                } else {
                    count - 1
                }
            while (pos > 0 && score.compareTo(scores[pos - 1]) < 0) {
                scores[pos] = scores[pos - 1]
                selected[pos] = selected[pos - 1]
                pos--
            }
            scores[pos] = score
            selected[pos] = light
        }
        return selected
    }
}

/**
 * Pure-Kotlin color-space bridge between CPU draw items and OpenGL ES 3.0 / ES 2.0 shaders.
 *
 * Keeps [GlesDrawItem] backend-agnostic so [RetainedGlesDrawCache] stays valid across frames:
 * PBR faces store linear RGB (matching [LitMaterial.resolveLitColor]), non-PBR/jelly faces stay in
 * display-sRGB, and alpha stays linear on all paths. Display-space ES 2.0 shaders receive
 * CPU-encoded sRGB uniforms at upload time without adding fragment shader ALU transfer functions.
 */
object GlesPbrColorSpace {
    private val JELLY_TINT_SRGB = floatArrayOf(0.55f, 0.62f, 0.72f, 1f)
    private val DEFAULT_WHITE_RGBA = floatArrayOf(1f, 1f, 1f, 1f)

    fun resolveDrawColor(
        app: FaceAppearance?,
        pbr: ResolvedPbr?,
        isJelly: Boolean,
        legacyMaterial: LegacyMaterial? = null,
    ): FloatArray {
        if (isJelly) return JELLY_TINT_SRGB.copyOf()
        val effectivePbr = pbr ?: legacyMaterial?.toDielectricPbr()
        if (effectivePbr != null) {
            if (app != null) {
                return LitMaterial.resolveLitColor(app, effectivePbr)
            }
            val linearWhite = DynamicSH.srgbToLinear(1.0).toFloat()
            return floatArrayOf(
                linearWhite * effectivePbr.baseColor.getOrElse(0) { 1f },
                linearWhite * effectivePbr.baseColor.getOrElse(1) { 1f },
                linearWhite * effectivePbr.baseColor.getOrElse(2) { 1f },
                effectivePbr.baseColor.getOrElse(3) { 1f },
            )
        }
        val rgba = app?.color ?: DEFAULT_WHITE_RGBA
        return floatArrayOf(
            rgba.getOrElse(0) { 1f },
            rgba.getOrElse(1) { 1f },
            rgba.getOrElse(2) { 1f },
            rgba.getOrElse(3) { 1f },
        )
    }

    fun <T> resolveColorUniform(
        item: GlesDrawItem<T>,
        isEs3Shader: Boolean,
        outRgba: FloatArray,
    ) {
        if (!isEs3Shader && (item.isPbr || item.legacySpecularMode)) {
            outRgba[0] = linearChannelToSrgb(item.colorR)
            outRgba[1] = linearChannelToSrgb(item.colorG)
            outRgba[2] = linearChannelToSrgb(item.colorB)
        } else {
            outRgba[0] = item.colorR
            outRgba[1] = item.colorG
            outRgba[2] = item.colorB
        }
        outRgba[3] = item.colorA
    }

    fun <T> resolveEmissiveUniform(
        item: GlesDrawItem<T>,
        isEs3Shader: Boolean,
        outRgb: FloatArray,
    ) {
        if (!isEs3Shader && (item.emissiveR > 0f || item.emissiveG > 0f || item.emissiveB > 0f)) {
            outRgb[0] = linearChannelToSrgb(item.emissiveR)
            outRgb[1] = linearChannelToSrgb(item.emissiveG)
            outRgb[2] = linearChannelToSrgb(item.emissiveB)
        } else {
            outRgb[0] = item.emissiveR
            outRgb[1] = item.emissiveG
            outRgb[2] = item.emissiveB
        }
    }

    private fun linearChannelToSrgb(channel: Float): Float = if (!(channel > 0f)) 0f else DynamicSH.linearToSrgb(channel.toDouble()).toFloat()
}

/**
 * Rebinds or clears [oldGlId] across all diffuse and PBR texture slots in [items] in place,
 * keeping `textureFlipY`, `normalTexFlipY`, `mrTexFlipY`, and `emissiveTexFlipY` synchronized
 * with [replacementFlipY] on replacement and resetting matched flip flags to `false` on clear.
 *
 * Returns `true` if at least one item in [items] referenced [oldGlId].
 */
fun <T> rebindOrClearDrawItemsTexture(
    items: MutableList<GlesDrawItem<T>>,
    oldGlId: Int,
    replacementGlId: Int?,
    whiteTextureId: Int,
    replacementFlipY: Boolean = false,
    replacementIsSrgb: Boolean = false,
): Boolean {
    if (oldGlId == 0) return false
    val replacement = replacementGlId?.takeIf { it != 0 }
    if (replacement == oldGlId) return false
    var updated = false
    for (i in items.indices) {
        val item = items[i]
        val matchDiffuse = item.textureGlId == oldGlId
        val matchNormal = item.normalTexGlId == oldGlId
        val matchMr = item.mrTexGlId == oldGlId
        val matchEmissive = item.emissiveTexGlId == oldGlId
        if (!matchDiffuse && !matchNormal && !matchMr && !matchEmissive) continue
        updated = true
        items[i] =
            if (replacement != null) {
                item.copy(
                    textureGlId = if (matchDiffuse) replacement else item.textureGlId,
                    normalTexGlId = if (matchNormal) replacement else item.normalTexGlId,
                    mrTexGlId = if (matchMr) replacement else item.mrTexGlId,
                    emissiveTexGlId = if (matchEmissive) replacement else item.emissiveTexGlId,
                    textureFlipY = if (matchDiffuse) replacementFlipY else item.textureFlipY,
                    normalTexFlipY = if (matchNormal) replacementFlipY else item.normalTexFlipY,
                    mrTexFlipY = if (matchMr) replacementFlipY else item.mrTexFlipY,
                    emissiveTexFlipY = if (matchEmissive) replacementFlipY else item.emissiveTexFlipY,
                    textureIsSrgb = if (matchDiffuse) replacementIsSrgb else item.textureIsSrgb,
                    emissiveTexIsSrgb = if (matchEmissive) replacementIsSrgb else item.emissiveTexIsSrgb,
                )
            } else {
                item.copy(
                    textureGlId = if (matchDiffuse) whiteTextureId else item.textureGlId,
                    normalTexGlId = if (matchNormal) 0 else item.normalTexGlId,
                    mrTexGlId = if (matchMr) 0 else item.mrTexGlId,
                    emissiveTexGlId = if (matchEmissive) 0 else item.emissiveTexGlId,
                    hasNormalMap = if (matchNormal) false else item.hasNormalMap,
                    hasMrMap = if (matchMr) false else item.hasMrMap,
                    hasEmissiveMap = if (matchEmissive) false else item.hasEmissiveMap,
                    textureFlipY = if (matchDiffuse) false else item.textureFlipY,
                    normalTexFlipY = if (matchNormal) false else item.normalTexFlipY,
                    mrTexFlipY = if (matchMr) false else item.mrTexFlipY,
                    emissiveTexFlipY = if (matchEmissive) false else item.emissiveTexFlipY,
                    textureIsSrgb = if (matchDiffuse) false else item.textureIsSrgb,
                    emissiveTexIsSrgb = if (matchEmissive) false else item.emissiveTexIsSrgb,
                )
            }
    }
    return updated
}

/**
 * Incrementally updates texture bindings on [items] in place for textures that finished uploading.
 *
 * - When [uploadedIds] is non-null, only slots whose tracked UUID is contained in [uploadedIds]
 *   are queried via [resolveBinding].
 * - When [uploadedIds] is `null` (used after predictive preload warmups where individual warmed
 *   UUIDs are not enumerated), only currently unbound slots (`textureGlId == whiteTextureId` or
 *   `isSilhouette` for diffuse; `0` for normal/MR/emissive) are queried via [resolveBinding].
 *
 * Returns a [GlesTextureRebindResult] indicating how many items changed, whether any item flipped
 * from opaque to transparent (`bucketChanged`), whether an opaque sort key (`alphaCutoff > 0f`)
 * changed, or whether a structural change (`isSilhouette`, `isFullyTransparent`, or
 * [GlesDiffuseAlphaPolicy.REBUILD_ON_ALPHA]) requires a full draw-list rebuild.
 */
fun <T> applyUploadedTexturesToDrawItems(
    items: MutableList<GlesDrawItem<T>>,
    uploadedIds: Set<UUID>?,
    whiteTextureId: Int = 0,
    resolveBinding: (UUID, GlesTextureSlot) -> GlesResolvedTextureBinding?,
    onGlIdBound: ((Int) -> Unit)? = null,
    onItemBecameTransparent: ((Long) -> Unit)? = null,
): GlesTextureRebindResult {
    if (items.isEmpty()) return GlesTextureRebindResult()
    if (uploadedIds != null && uploadedIds.isEmpty()) return GlesTextureRebindResult()

    var updatedCount = 0
    var requiresFullRebuild = false
    var bucketChanged = false
    var opaqueSortKeyChanged = false

    for (i in items.indices) {
        val item = items[i]
        val diffId = item.diffuseTextureId
        val normId = item.normalTextureId
        val mrId = item.mrTextureId
        val emisId = item.emissiveTextureId

        val checkDiffuse =
            diffId != null &&
                if (uploadedIds != null) {
                    diffId in uploadedIds
                } else {
                    item.textureGlId == whiteTextureId || item.isSilhouette
                }
        val checkNormal =
            normId != null &&
                if (uploadedIds != null) {
                    normId in uploadedIds
                } else {
                    item.normalTexGlId == 0
                }
        val checkMr =
            mrId != null &&
                if (uploadedIds != null) {
                    mrId in uploadedIds
                } else {
                    item.mrTexGlId == 0
                }
        val checkEmissive =
            emisId != null &&
                if (uploadedIds != null) {
                    emisId in uploadedIds
                } else {
                    item.emissiveTexGlId == 0
                }

        if (!checkDiffuse && !checkNormal && !checkMr && !checkEmissive) continue

        var newTexGlId = item.textureGlId
        var newTexFlipY = item.textureFlipY
        var newTexIsSrgb = item.textureIsSrgb
        var newColorR = item.colorR
        var newColorG = item.colorG
        var newColorB = item.colorB
        var newAlphaCutoff = item.alphaCutoff
        var newIsTransparent = item.isTransparent
        var newUsesAvatarPlaceholder = item.usesAvatarPlaceholderTint
        var newNormalGlId = item.normalTexGlId
        var newHasNormalMap = item.hasNormalMap
        var newNormalFlipY = item.normalTexFlipY
        var newMrGlId = item.mrTexGlId
        var newHasMrMap = item.hasMrMap
        var newMrFlipY = item.mrTexFlipY
        var newEmissiveGlId = item.emissiveTexGlId
        var newHasEmissiveMap = item.hasEmissiveMap
        var newEmissiveFlipY = item.emissiveTexFlipY
        var newEmissiveIsSrgb = item.emissiveTexIsSrgb
        var itemChanged = false

        if (checkDiffuse) {
            val binding = resolveBinding(diffId, GlesTextureSlot.DIFFUSE)
            if (binding != null && binding.glId != 0) {
                if (item.isSilhouette || binding.isFullyTransparent) {
                    requiresFullRebuild = true
                } else {
                    if (newTexGlId != binding.glId || newTexFlipY != binding.isTopDown || newTexIsSrgb != binding.isSrgb) {
                        newTexGlId = binding.glId
                        newTexFlipY = binding.isTopDown
                        newTexIsSrgb = binding.isSrgb
                        itemChanged = true
                    }
                    onGlIdBound?.invoke(binding.glId)
                    if (newUsesAvatarPlaceholder) {
                        newColorR = 1f
                        newColorG = 1f
                        newColorB = 1f
                        newUsesAvatarPlaceholder = false
                        itemChanged = true
                    }
                    if (binding.hasAlpha) {
                        when (item.diffuseAlphaPolicy) {
                            GlesDiffuseAlphaPolicy.FIXED -> Unit

                            GlesDiffuseAlphaPolicy.BLEND_ON_ALPHA -> {
                                if (!newIsTransparent) {
                                    newIsTransparent = true
                                    bucketChanged = true
                                    itemChanged = true
                                    onItemBecameTransparent?.invoke(item.localId)
                                }
                            }

                            GlesDiffuseAlphaPolicy.AVATAR_MASK_ON_ALPHA -> {
                                if (newAlphaCutoff <= 0f) {
                                    newAlphaCutoff = 0.5f
                                    opaqueSortKeyChanged = true
                                    itemChanged = true
                                }
                            }

                            GlesDiffuseAlphaPolicy.REBUILD_ON_ALPHA -> {
                                requiresFullRebuild = true
                            }
                        }
                    }
                }
            }
        }

        if (checkNormal) {
            val binding = resolveBinding(normId, GlesTextureSlot.NORMAL)
            if (binding != null && binding.glId != 0) {
                if (newNormalGlId != binding.glId || !newHasNormalMap || newNormalFlipY != binding.isTopDown) {
                    newNormalGlId = binding.glId
                    newHasNormalMap = true
                    newNormalFlipY = binding.isTopDown
                    itemChanged = true
                }
                onGlIdBound?.invoke(binding.glId)
            }
        }

        if (checkMr) {
            val binding = resolveBinding(mrId, GlesTextureSlot.METALLIC_ROUGHNESS)
            if (binding != null && binding.glId != 0) {
                if (newMrGlId != binding.glId || !newHasMrMap || newMrFlipY != binding.isTopDown) {
                    newMrGlId = binding.glId
                    newHasMrMap = true
                    newMrFlipY = binding.isTopDown
                    itemChanged = true
                }
                onGlIdBound?.invoke(binding.glId)
            }
        }

        if (checkEmissive) {
            val binding = resolveBinding(emisId, GlesTextureSlot.EMISSIVE)
            if (binding != null && binding.glId != 0) {
                if (
                    newEmissiveGlId != binding.glId ||
                    !newHasEmissiveMap ||
                    newEmissiveFlipY != binding.isTopDown ||
                    newEmissiveIsSrgb != binding.isSrgb
                ) {
                    newEmissiveGlId = binding.glId
                    newHasEmissiveMap = true
                    newEmissiveFlipY = binding.isTopDown
                    newEmissiveIsSrgb = binding.isSrgb
                    itemChanged = true
                }
                onGlIdBound?.invoke(binding.glId)
            }
        }

        if (itemChanged) {
            updatedCount++
            items[i] =
                item.copy(
                    textureGlId = newTexGlId,
                    colorR = newColorR,
                    colorG = newColorG,
                    colorB = newColorB,
                    alphaCutoff = newAlphaCutoff,
                    isTransparent = newIsTransparent,
                    normalTexGlId = newNormalGlId,
                    mrTexGlId = newMrGlId,
                    emissiveTexGlId = newEmissiveGlId,
                    hasNormalMap = newHasNormalMap,
                    hasMrMap = newHasMrMap,
                    hasEmissiveMap = newHasEmissiveMap,
                    textureFlipY = newTexFlipY,
                    normalTexFlipY = newNormalFlipY,
                    mrTexFlipY = newMrFlipY,
                    emissiveTexFlipY = newEmissiveFlipY,
                    textureIsSrgb = newTexIsSrgb,
                    emissiveTexIsSrgb = newEmissiveIsSrgb,
                    usesAvatarPlaceholderTint = newUsesAvatarPlaceholder,
                )
        }
    }

    return GlesTextureRebindResult(
        updatedCount = updatedCount,
        requiresFullRebuild = requiresFullRebuild,
        bucketChanged = bucketChanged,
        opaqueSortKeyChanged = opaqueSortKeyChanged,
    )
}

/**
 * Runs a single [buildDrawItems] pass into [scratchItems], optionally drains foreground texture
 * uploads when pending textures remain, and patches [scratchItems] in place instead of running a
 * second full [buildDrawItems] pass in the same frame.
 *
 * Returns `true` when textures remain pending after the pass. If an incremental patch encounters a
 * structural change (avatar loading silhouette reveal, fully transparent hide, or debug highlight
 * transition), [onRequiresNextFrameRebuild] is invoked so the cache refreshes on the next frame
 * without re-running [buildDrawItems] twice in the same frame.
 */
internal fun <T> buildDrawItemsSinglePassWithPostUploadPatch(
    scratchItems: MutableList<GlesDrawItem<T>>,
    buildDrawItems: () -> Boolean,
    canAcceptForegroundUpload: () -> Boolean,
    drainPostUploads: () -> Set<UUID>,
    resolveBinding: (UUID, GlesTextureSlot) -> GlesResolvedTextureBinding?,
    onItemBecameTransparent: ((Long) -> Unit)? = null,
    onRequiresNextFrameRebuild: () -> Unit,
): Boolean {
    val pending = buildDrawItems()
    if (pending && canAcceptForegroundUpload()) {
        val postUploaded = drainPostUploads()
        if (postUploaded.isNotEmpty()) {
            val result =
                applyUploadedTexturesToDrawItems(
                    items = scratchItems,
                    uploadedIds = postUploaded,
                    resolveBinding = resolveBinding,
                    onItemBecameTransparent = onItemBecameTransparent,
                )
            if (result.requiresFullRebuild) {
                onRequiresNextFrameRebuild()
            }
        }
    }
    return pending
}

/**
 * Retained dirty-invalidated draw-list cache that decouples cheap in-place camera-distance
 * re-sorting from full `GlesDrawItem` reconstruction:
 * - Fine tier ([cameraCellMeters], default 0.5 m): updates `distSq` and re-sorts transparent
 *   faces back-to-front in place without invoking `builder`.
 * - Medium tier ([opaqueResortDistanceMeters], default 4.0 m): updates `distSq` and re-sorts
 *   opaque faces front-to-back (early-Z) in place without invoking `builder`.
 * - Coarse tier ([fullRebuildDistanceMeters], default 8.0 m): triggers a full `builder` rebuild
 *   to refresh distance-based texture LOD and secondary material map bindings.
 */
class RetainedGlesDrawCache<T>(
    private val cameraCellMeters: Float = DEFAULT_CAMERA_CELL_METERS,
    private val opaqueResortDistanceMeters: Float = DEFAULT_OPAQUE_RESORT_METERS,
    private val fullRebuildDistanceMeters: Float = DEFAULT_FULL_REBUILD_METERS,
) {
    private var cachedBuckets: GlesDrawListBuckets<T>? = null
    private var cachedOpaque: MutableList<GlesDrawItem<T>>? = null
    private var cachedTransparent: MutableList<GlesDrawItem<T>>? = null
    private val referencedTextureIds = HashSet<Int>()
    private val referencedTextureUuids = HashSet<UUID>()
    private var lastSceneVersion: Long = -1L
    private var lastGlowOn: Boolean = true
    private var lastCamCellX: Int = Int.MIN_VALUE
    private var lastCamCellY: Int = Int.MIN_VALUE
    private var lastCamCellZ: Int = Int.MIN_VALUE
    private var lastOpaqueSortCamX: Float = Float.NaN
    private var lastOpaqueSortCamY: Float = Float.NaN
    private var lastOpaqueSortCamZ: Float = Float.NaN
    private var lastRebuildCamX: Float = Float.NaN
    private var lastRebuildCamY: Float = Float.NaN
    private var lastRebuildCamZ: Float = Float.NaN
    private var dirty: Boolean = true
    private var transparentResortPending: Boolean = false
    private var building: Boolean = false
    private var invalidatedDuringBuild: Boolean = false

    var reuseHits: Long = 0L
        private set
    var distanceResortHits: Long = 0L
        private set
    var transparentResortCount: Long = 0L
        private set
    var opaqueResortCount: Long = 0L
        private set
    var rebuildCount: Long = 0L
        private set

    internal val isDirty: Boolean
        get() = dirty

    internal val isTransparentSortDirty: Boolean
        get() = transparentResortPending

    internal fun isTextureReferenced(glId: Int): Boolean = referencedTextureIds.contains(glId)

    internal fun isTextureUuidReferenced(id: UUID): Boolean = referencedTextureUuids.contains(id)

    fun invalidate() {
        dirty = true
        if (building) {
            invalidatedDuringBuild = true
        }
    }

    /**
     * Marks cached transparent draw items as needing an in-place distance update and back-to-front
     * re-sort on the next [getOrRebuild] call without triggering a full draw-list rebuild.
     */
    fun invalidateTransparentSort() {
        transparentResortPending = true
    }

    /**
     * Synchronously rebinds or clears [oldGlId] in cached draw buckets before the GL texture
     * handle is deleted.
     *
     * - If [oldGlId] is not referenced by any cached draw item, this is an O(1) no-op and [dirty]
     *   remains unchanged.
     * - If [replacementGlId] is non-zero (preview-mip promotion or media replacement), matching
     *   diffuse and PBR texture handles and their flip-Y flags are rebound in place to
     *   [replacementFlipY] without invalidating the cache.
     * - If [replacementGlId] is `null` or `0` (LRU eviction or media pruning), matching diffuse
     *   handles fall back to [whiteTextureId], matching PBR map handles reset to `0` with their
     *   corresponding map flags and flip-Y flags cleared to `false`, and the cache is marked dirty
     *   so the next frame rebuilds.
     */
    fun onBeforeDestroyTexture(
        oldGlId: Int,
        replacementGlId: Int?,
        whiteTextureId: Int,
        replacementFlipY: Boolean = false,
        replacementIsSrgb: Boolean = false,
    ) {
        if (oldGlId == 0 || !referencedTextureIds.contains(oldGlId)) return
        val replacement = replacementGlId?.takeIf { it != 0 }
        if (replacement == oldGlId) return

        var matched = false
        cachedOpaque?.let { opaque ->
            if (rebindOrClearDrawItemsTexture(opaque, oldGlId, replacement, whiteTextureId, replacementFlipY, replacementIsSrgb)) {
                matched = true
            }
        }
        cachedTransparent?.let { transparent ->
            if (rebindOrClearDrawItemsTexture(transparent, oldGlId, replacement, whiteTextureId, replacementFlipY, replacementIsSrgb)) {
                matched = true
            }
        }

        val _ = referencedTextureIds.remove(oldGlId)
        if (!matched) return

        if (replacement != null) {
            val _ = referencedTextureIds.add(replacement)
        } else {
            if (whiteTextureId != 0) {
                val _ = referencedTextureIds.add(whiteTextureId)
            }
            invalidate()
        }
    }

    /**
     * Incrementally binds newly uploaded textures ([uploadedIds]) into cached draw buckets without
     * invalidating the draw list.
     *
     * - If the cache is empty/dirty or none of [uploadedIds] are referenced by any cached draw
     *   item, this is an O([uploadedIds].size) no-op and returns `false`.
     * - If a diffuse texture with alpha flips an opaque item to transparent, the item is moved in
     *   place from `cachedOpaque` into `cachedTransparent` and transparent sorting is refreshed.
     * - Returns `true` only when a structural change (avatar loading silhouette reveal, fully
     *   transparent face hide, or debug highlight-transparent alpha transition) requires a full
     *   rebuild on this frame.
     */
    fun applyUploadedTextures(
        uploadedIds: Set<UUID>,
        resolveBinding: (UUID, GlesTextureSlot) -> GlesResolvedTextureBinding?,
        onItemBecameTransparent: ((Long) -> Unit)? = null,
    ): Boolean {
        if (dirty || cachedBuckets == null || uploadedIds.isEmpty() || referencedTextureUuids.isEmpty()) {
            return false
        }
        var anyReferenced = false
        for (id in uploadedIds) {
            if (id in referencedTextureUuids) {
                anyReferenced = true
                break
            }
        }
        if (!anyReferenced) return false
        return applyIncrementalTextureUpdates(
            uploadedIds = uploadedIds,
            whiteTextureId = 0,
            resolveBinding = resolveBinding,
            onItemBecameTransparent = onItemBecameTransparent,
        )
    }

    /**
     * Scans currently unbound texture slots in cached draw buckets and binds any that became
     * resident (e.g. after predictive preload warmup) without invalidating the draw list.
     *
     * Returns `true` only when a structural change requires a full rebuild.
     */
    fun rebindPendingResidentTextures(
        whiteTextureId: Int,
        resolveBinding: (UUID, GlesTextureSlot) -> GlesResolvedTextureBinding?,
        onItemBecameTransparent: ((Long) -> Unit)? = null,
    ): Boolean {
        if (dirty || cachedBuckets == null || referencedTextureUuids.isEmpty()) {
            return false
        }
        return applyIncrementalTextureUpdates(
            uploadedIds = null,
            whiteTextureId = whiteTextureId,
            resolveBinding = resolveBinding,
            onItemBecameTransparent = onItemBecameTransparent,
        )
    }

    private fun applyIncrementalTextureUpdates(
        uploadedIds: Set<UUID>?,
        whiteTextureId: Int,
        resolveBinding: (UUID, GlesTextureSlot) -> GlesResolvedTextureBinding?,
        onItemBecameTransparent: ((Long) -> Unit)?,
    ): Boolean {
        val opaque = cachedOpaque
        val transparent = cachedTransparent
        val recordGlId: (Int) -> Unit = { glId ->
            if (glId != 0) {
                val _ = referencedTextureIds.add(glId)
            }
        }
        var requiresFullRebuild = false
        var opaqueSortKeyChanged = false
        var movedToTransparent = false

        if (transparent != null && transparent.isNotEmpty()) {
            val res =
                applyUploadedTexturesToDrawItems(
                    items = transparent,
                    uploadedIds = uploadedIds,
                    whiteTextureId = whiteTextureId,
                    resolveBinding = resolveBinding,
                    onGlIdBound = recordGlId,
                    onItemBecameTransparent = onItemBecameTransparent,
                )
            if (res.requiresFullRebuild) requiresFullRebuild = true
        }

        if (opaque != null && opaque.isNotEmpty()) {
            val res =
                applyUploadedTexturesToDrawItems(
                    items = opaque,
                    uploadedIds = uploadedIds,
                    whiteTextureId = whiteTextureId,
                    resolveBinding = resolveBinding,
                    onGlIdBound = recordGlId,
                    onItemBecameTransparent = onItemBecameTransparent,
                )
            if (res.requiresFullRebuild) requiresFullRebuild = true
            if (res.opaqueSortKeyChanged) opaqueSortKeyChanged = true
            if (res.bucketChanged) {
                if (transparent != null) {
                    var writeIdx = 0
                    for (readIdx in opaque.indices) {
                        val item = opaque[readIdx]
                        if (item.isTransparent) {
                            transparent += item
                            movedToTransparent = true
                        } else {
                            if (writeIdx != readIdx) {
                                opaque[writeIdx] = item
                            }
                            writeIdx++
                        }
                    }
                    for (trimIdx in opaque.size - 1 downTo writeIdx) {
                        val _ = opaque.removeAt(trimIdx)
                    }
                } else {
                    requiresFullRebuild = true
                }
            }
        }

        if (movedToTransparent && transparent != null && transparent.isNotEmpty()) {
            GlesDrawListPlanner.sortTransparentInPlace(transparent)
            transparentResortPending = true
        }
        if (opaqueSortKeyChanged && opaque != null && opaque.isNotEmpty()) {
            GlesDrawListPlanner.sortOpaqueInPlace(opaque)
        }
        return requiresFullRebuild
    }

    fun getOrRebuild(
        sceneVersion: Long,
        glowOn: Boolean,
        camX: Float,
        camY: Float,
        camZ: Float,
        hasPendingTextures: Boolean,
        builder: () -> List<GlesDrawItem<T>>,
    ): GlesDrawListBuckets<T> {
        val cellSize =
            if (cameraCellMeters.isFinite()) cameraCellMeters.coerceAtLeast(0.1f) else DEFAULT_CAMERA_CELL_METERS
        val cx = kotlin.math.floor((camX / cellSize).toDouble()).toInt()
        val cy = kotlin.math.floor((camY / cellSize).toDouble()).toInt()
        val cz = kotlin.math.floor((camZ / cellSize).toDouble()).toInt()

        val coarseThreshold =
            if (fullRebuildDistanceMeters.isFinite()) {
                fullRebuildDistanceMeters.coerceAtLeast(0.1f)
            } else {
                DEFAULT_FULL_REBUILD_METERS
            }
        val coarseThresholdSq = coarseThreshold * coarseThreshold
        val rebuildDx = camX - lastRebuildCamX
        val rebuildDy = camY - lastRebuildCamY
        val rebuildDz = camZ - lastRebuildCamZ
        val rebuildDistSq = rebuildDx * rebuildDx + rebuildDy * rebuildDy + rebuildDz * rebuildDz

        val existing = cachedBuckets
        if (!dirty &&
            existing != null &&
            !hasPendingTextures &&
            sceneVersion == lastSceneVersion &&
            glowOn == lastGlowOn &&
            rebuildDistSq < coarseThresholdSq
        ) {
            val fineCellChanged = cx != lastCamCellX || cy != lastCamCellY || cz != lastCamCellZ
            val opaqueThreshold =
                if (opaqueResortDistanceMeters.isFinite()) {
                    opaqueResortDistanceMeters.coerceAtLeast(0.1f)
                } else {
                    DEFAULT_OPAQUE_RESORT_METERS
                }
            val opaqueThresholdSq = opaqueThreshold * opaqueThreshold
            val opaqueDx = camX - lastOpaqueSortCamX
            val opaqueDy = camY - lastOpaqueSortCamY
            val opaqueDz = camZ - lastOpaqueSortCamZ
            val opaqueDistSq = opaqueDx * opaqueDx + opaqueDy * opaqueDy + opaqueDz * opaqueDz
            val mediumThresholdReached = !(opaqueDistSq < opaqueThresholdSq)

            var resorted = false
            val transparent = cachedTransparent
            if (fineCellChanged || transparentResortPending) {
                if (transparent != null && transparent.isNotEmpty()) {
                    updateDistancesInPlace(transparent, camX, camY, camZ)
                    GlesDrawListPlanner.sortTransparentInPlace(transparent)
                    transparentResortCount++
                    resorted = true
                }
                lastCamCellX = cx
                lastCamCellY = cy
                lastCamCellZ = cz
                transparentResortPending = false
            }

            if (mediumThresholdReached) {
                val opaque = cachedOpaque
                if (opaque != null && opaque.isNotEmpty()) {
                    updateDistancesInPlace(opaque, camX, camY, camZ)
                    GlesDrawListPlanner.sortOpaqueInPlace(opaque)
                    opaqueResortCount++
                    resorted = true
                }
                lastOpaqueSortCamX = camX
                lastOpaqueSortCamY = camY
                lastOpaqueSortCamZ = camZ
            }

            if (resorted) {
                distanceResortHits++
            } else {
                reuseHits++
            }
            return existing
        }

        building = true
        invalidatedDuringBuild = false
        val items =
            try {
                builder()
            } finally {
                building = false
            }
        val planned = GlesDrawListPlanner.planDrawLists(items)
        cachedBuckets = planned
        cachedOpaque = planned.opaque as? MutableList<GlesDrawItem<T>>
        cachedTransparent = planned.transparent as? MutableList<GlesDrawItem<T>>
        rebuildReferencedTextureIds(planned)
        lastSceneVersion = sceneVersion
        lastGlowOn = glowOn
        lastCamCellX = cx
        lastCamCellY = cy
        lastCamCellZ = cz
        lastOpaqueSortCamX = camX
        lastOpaqueSortCamY = camY
        lastOpaqueSortCamZ = camZ
        lastRebuildCamX = camX
        lastRebuildCamY = camY
        lastRebuildCamZ = camZ
        dirty = hasPendingTextures || invalidatedDuringBuild
        invalidatedDuringBuild = false
        transparentResortPending = false
        rebuildCount++
        return planned
    }

    fun clear() {
        cachedBuckets = null
        cachedOpaque = null
        cachedTransparent = null
        referencedTextureIds.clear()
        referencedTextureUuids.clear()
        lastSceneVersion = -1L
        lastCamCellX = Int.MIN_VALUE
        lastCamCellY = Int.MIN_VALUE
        lastCamCellZ = Int.MIN_VALUE
        lastOpaqueSortCamX = Float.NaN
        lastOpaqueSortCamY = Float.NaN
        lastOpaqueSortCamZ = Float.NaN
        lastRebuildCamX = Float.NaN
        lastRebuildCamY = Float.NaN
        lastRebuildCamZ = Float.NaN
        dirty = true
        transparentResortPending = false
        invalidatedDuringBuild = false
    }

    private fun updateDistancesInPlace(
        items: MutableList<GlesDrawItem<T>>,
        camX: Float,
        camY: Float,
        camZ: Float,
    ) {
        for (i in items.indices) {
            val item = items[i]
            val m = item.modelMatrix
            if (m.size >= 16) {
                val dx = m[12] - camX
                val dy = m[13] - camY
                val dz = m[14] - camZ
                item.distSq = dx * dx + dy * dy + dz * dz
            }
        }
    }

    private fun rebuildReferencedTextureIds(buckets: GlesDrawListBuckets<T>) {
        referencedTextureIds.clear()
        referencedTextureUuids.clear()
        recordTextureIds(buckets.opaque)
        recordTextureIds(buckets.transparent)
    }

    private fun recordTextureIds(items: List<GlesDrawItem<T>>) {
        for (i in items.indices) {
            val item = items[i]
            if (item.textureGlId != 0) {
                val _ = referencedTextureIds.add(item.textureGlId)
            }
            if (item.normalTexGlId != 0) {
                val _ = referencedTextureIds.add(item.normalTexGlId)
            }
            if (item.mrTexGlId != 0) {
                val _ = referencedTextureIds.add(item.mrTexGlId)
            }
            if (item.emissiveTexGlId != 0) {
                val _ = referencedTextureIds.add(item.emissiveTexGlId)
            }
            item.diffuseTextureId?.let { val _ = referencedTextureUuids.add(it) }
            item.normalTextureId?.let { val _ = referencedTextureUuids.add(it) }
            item.mrTextureId?.let { val _ = referencedTextureUuids.add(it) }
            item.emissiveTextureId?.let { val _ = referencedTextureUuids.add(it) }
        }
    }

    companion object {
        const val DEFAULT_CAMERA_CELL_METERS = 0.5f
        const val DEFAULT_OPAQUE_RESORT_METERS = 4.0f
        const val DEFAULT_FULL_REBUILD_METERS = 8.0f
    }
}
