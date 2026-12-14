package app.linkpoint.viewer.world.gles

import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3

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
    /** True when this face carries a resolved glTF 2.0 PBR material asset or override. */
    val isPbr: Boolean = false,
    val metallic: Float = 0f,
    val roughness: Float = 0.85f,
    val emissiveR: Float = 0f,
    val emissiveG: Float = 0f,
    val emissiveB: Float = 0f,
    val doubleSided: Boolean = false,
    val normalTexGlId: Int = 0,
    val mrTexGlId: Int = 0,
    val emissiveTexGlId: Int = 0,
    val hasNormalMap: Boolean = false,
    val hasMrMap: Boolean = false,
    val hasEmissiveMap: Boolean = false,
    val baseKhr: TextureTransform? = null,
    val normalKhr: TextureTransform? = null,
    val mrKhr: TextureTransform? = null,
    val emissiveKhr: TextureTransform? = null,
)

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

    fun <T> planDrawLists(items: List<GlesDrawItem<T>>): GlesDrawListBuckets<T> {
        if (items.isEmpty()) return GlesDrawListBuckets(emptyList(), emptyList())
        val opaque = ArrayList<GlesDrawItem<T>>(items.size)
        val transparent = ArrayList<GlesDrawItem<T>>(items.size / 4)
        for (item in items) {
            if (item.isTransparent) {
                transparent += item
            } else {
                opaque += item
            }
        }
        opaque.sortWith(
            compareBy<GlesDrawItem<T>> { it.isRigged }
                .thenBy { it.skeletonGroupKey }
                .thenBy { it.fullbright }
                .thenBy { it.distSq }
                .thenBy { it.textureGlId },
        )
        transparent.sortByDescending { it.distSq }
        return GlesDrawListBuckets(opaque = opaque, transparent = transparent)
    }

    fun selectNearestLights(
        candidates: List<GlesLightUniform>,
        eyePos: Vec3,
        maxLights: Int = GlesShaderCatalog.MAX_POINT_LIGHTS,
    ): List<GlesLightUniform> {
        if (candidates.isEmpty() || maxLights <= 0) return emptyList()
        return candidates
            .asSequence()
            .filter { it.radius > 0.05f && it.intensity > 0.01f }
            .sortedBy { light ->
                val dx = light.x - eyePos.x
                val dy = light.y - eyePos.y
                val dz = light.z - eyePos.z
                val distSq = dx * dx + dy * dy + dz * dz
                // Prefer lights closer to the camera and larger in radius.
                distSq / (light.radius * light.radius).coerceAtLeast(1f)
            }
            .take(maxLights)
            .toList()
    }
}

/**
 * Rebinds or clears [oldGlId] across all diffuse and PBR texture slots in [items] in place.
 *
 * Returns `true` if at least one item in [items] referenced [oldGlId].
 */
fun <T> rebindOrClearDrawItemsTexture(
    items: MutableList<GlesDrawItem<T>>,
    oldGlId: Int,
    replacementGlId: Int?,
    whiteTextureId: Int,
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
     *   diffuse and PBR texture handles are rebound in place without invalidating the cache.
     * - If [replacementGlId] is `null` or `0` (LRU eviction or media pruning), matching diffuse
     *   handles fall back to [whiteTextureId], matching PBR map handles reset to `0` with their
     *   corresponding map flags cleared, and the cache is marked dirty so the next frame rebuilds.
     */
    fun onBeforeDestroyTexture(
        oldGlId: Int,
        replacementGlId: Int?,
        whiteTextureId: Int,
    ) {
        if (oldGlId == 0 || !referencedTextureIds.contains(oldGlId)) return
        val replacement = replacementGlId?.takeIf { it != 0 }
        if (replacement == oldGlId) return

        var matched = false
        cachedOpaque?.let { opaque ->
            if (rebindOrClearDrawItemsTexture(opaque, oldGlId, replacement, whiteTextureId)) {
                matched = true
            }
        }
        cachedTransparent?.let { transparent ->
            if (rebindOrClearDrawItemsTexture(transparent, oldGlId, replacement, whiteTextureId)) {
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
