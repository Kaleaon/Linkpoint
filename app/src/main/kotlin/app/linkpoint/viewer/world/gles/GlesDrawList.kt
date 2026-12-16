package app.linkpoint.viewer.world.gles

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.LitMaterial
import kotlin.math.cos
import kotlin.math.sin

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
    val alphaCutoff: Float = 0f,
    val glow: Float = 0f,
    val fullbright: Boolean = false,
    val isTransparent: Boolean = false,
    val isRigged: Boolean = false,
    val boneMatrices: FloatArray? = null,
    val boneCount: Int = 0,
    val distSq: Float = 0f,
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
    /** World-space bounding center X/Y/Z for shadow-volume culling (`NaN` = bounds unknown). */
    val worldCenterX: Float = Float.NaN,
    val worldCenterY: Float = Float.NaN,
    val worldCenterZ: Float = Float.NaN,
    /** World-space bounding sphere radius in meters (`POSITIVE_INFINITY` = bounds unknown). */
    val worldBoundingRadius: Float = Float.POSITIVE_INFINITY,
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
 * - Opaque faces are sorted by shader path (`isRigged`, `skeletonGroupKey`, `fullbright`),
 *   front-to-back distance (early-Z efficiency), and bound texture ID to minimize GL state churn.
 * - Transparent faces are sorted strictly back-to-front (`distSq` descending) for accurate alpha blending.
 * - Up to [GlesShaderCatalog.MAX_POINT_LIGHTS] nearest active lights are selected per frame.
 */
object GlesDrawListPlanner {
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
        item.isRigged && item.boneMatrices != null -> GlesShaderProgramId.RIGGED_MESH
        item.fullbright && !requiresLitFullbright(item) -> GlesShaderProgramId.PRIM_UNLIT
        else -> GlesShaderProgramId.PRIM_LIT
    }

    /** Resolve the diagnostic shader path label aligned with [resolveProgramId] and [requiresLitFullbright]. */
    fun <T> resolveShaderPathLabel(item: GlesDrawItem<T>): String = when (resolveProgramId(item)) {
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
            var cmp = a.isRigged.compareTo(b.isRigged)
            if (cmp != 0) return@Comparator cmp
            cmp = java.lang.Long.compare(a.skeletonGroupKey, b.skeletonGroupKey)
            if (cmp != 0) return@Comparator cmp
            cmp = (a.alphaCutoff > 0f).compareTo(b.alphaCutoff > 0f)
            if (cmp != 0) return@Comparator cmp
            cmp = a.fullbright.compareTo(b.fullbright)
            if (cmp != 0) return@Comparator cmp
            cmp = java.lang.Float.compare(a.distSq, b.distSq)
            if (cmp != 0) return@Comparator cmp
            Integer.compare(a.textureGlId, b.textureGlId)
        }

    private val TRANSPARENT_COMPARATOR =
        Comparator<GlesDrawItem<*>> { a, b ->
            java.lang.Float.compare(b.distSq, a.distSq)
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
            if (count == limit && java.lang.Float.compare(score, scores[count - 1]) >= 0) {
                continue
            }
            var pos =
                if (count < limit) {
                    selected += light
                    count
                } else {
                    count - 1
                }
            while (pos > 0 && java.lang.Float.compare(score, scores[pos - 1]) < 0) {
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
                )
            }
    }
    return updated
}

/**
 * Retained dirty-invalidated draw-list cache that skips redundant per-frame `GlesDrawItem`
 * reconstruction & sorting whenever scene state, textures, and camera cell haven't changed.
 */
class RetainedGlesDrawCache<T>(
    private val cameraCellMeters: Float = DEFAULT_CAMERA_CELL_METERS,
) {
    private var cachedBuckets: GlesDrawListBuckets<T>? = null
    private var cachedOpaque: MutableList<GlesDrawItem<T>>? = null
    private var cachedTransparent: MutableList<GlesDrawItem<T>>? = null
    private val referencedTextureIds = HashSet<Int>()
    private var lastSceneVersion: Long = -1L
    private var lastGlowOn: Boolean = true
    private var lastCamCellX: Int = Int.MIN_VALUE
    private var lastCamCellY: Int = Int.MIN_VALUE
    private var lastCamCellZ: Int = Int.MIN_VALUE
    private var dirty: Boolean = true
    private var building: Boolean = false
    private var invalidatedDuringBuild: Boolean = false

    var reuseHits: Long = 0L
        private set
    var rebuildCount: Long = 0L
        private set

    internal val isDirty: Boolean
        get() = dirty

    internal fun isTextureReferenced(glId: Int): Boolean = referencedTextureIds.contains(glId)

    fun invalidate() {
        dirty = true
        if (building) {
            invalidatedDuringBuild = true
        }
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
    ) {
        if (oldGlId == 0 || !referencedTextureIds.contains(oldGlId)) return
        val replacement = replacementGlId?.takeIf { it != 0 }
        if (replacement == oldGlId) return

        var matched = false
        cachedOpaque?.let { opaque ->
            if (rebindOrClearDrawItemsTexture(opaque, oldGlId, replacement, whiteTextureId, replacementFlipY)) {
                matched = true
            }
        }
        cachedTransparent?.let { transparent ->
            if (rebindOrClearDrawItemsTexture(transparent, oldGlId, replacement, whiteTextureId, replacementFlipY)) {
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

    fun getOrRebuild(
        sceneVersion: Long,
        glowOn: Boolean,
        camX: Float,
        camY: Float,
        camZ: Float,
        hasPendingTextures: Boolean,
        builder: () -> List<GlesDrawItem<T>>,
    ): GlesDrawListBuckets<T> {
        val cellSize = cameraCellMeters.coerceAtLeast(0.1f)
        val cx = kotlin.math.floor((camX / cellSize).toDouble()).toInt()
        val cy = kotlin.math.floor((camY / cellSize).toDouble()).toInt()
        val cz = kotlin.math.floor((camZ / cellSize).toDouble()).toInt()

        val existing = cachedBuckets
        if (!dirty &&
            existing != null &&
            !hasPendingTextures &&
            sceneVersion == lastSceneVersion &&
            glowOn == lastGlowOn &&
            cx == lastCamCellX &&
            cy == lastCamCellY &&
            cz == lastCamCellZ
        ) {
            reuseHits++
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
        dirty = hasPendingTextures || invalidatedDuringBuild
        invalidatedDuringBuild = false
        rebuildCount++
        return planned
    }

    fun clear() {
        cachedBuckets = null
        cachedOpaque = null
        cachedTransparent = null
        referencedTextureIds.clear()
        lastSceneVersion = -1L
        lastCamCellX = Int.MIN_VALUE
        lastCamCellY = Int.MIN_VALUE
        lastCamCellZ = Int.MIN_VALUE
        dirty = true
        invalidatedDuringBuild = false
    }

    private fun rebuildReferencedTextureIds(buckets: GlesDrawListBuckets<T>) {
        referencedTextureIds.clear()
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
        }
    }

    companion object {
        const val DEFAULT_CAMERA_CELL_METERS = 0.5f
    }
}
