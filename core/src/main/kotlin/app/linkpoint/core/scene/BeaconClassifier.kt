package app.linkpoint.core.scene

import java.util.Collections
import java.util.EnumSet

/**
 * Diagnostic 3D beacon categories matching Firestorm Viewer and the Official Second Life Viewer
 * (`World > Show > Beacons`).
 */
enum class BeaconCategory(
    val r: Float,
    val g: Float,
    val b: Float,
    val a: Float,
) {
    /** Touch-interactive scripted objects (`FLAGS_HANDLE_TOUCH`, `0x80`). */
    TOUCH_SCRIPTED(1.0f, 0.58f, 0.12f, 0.78f),

    /** Scripted objects (`FLAGS_SCRIPTED`, `0x04`). */
    SCRIPTED(1.0f, 0.22f, 0.22f, 0.78f),

    /** Physical objects (`FLAGS_USE_PHYSICS`, `0x01`). */
    PHYSICAL(0.20f, 0.92f, 0.35f, 0.78f),

    /** Active sound emitters (`sound != null && !sound.stopped`). */
    SOUND(0.98f, 0.90f, 0.18f, 0.78f),

    /** Particle emitters (`particles != null`). */
    PARTICLE(0.25f, 0.68f, 1.0f, 0.78f),

    /** Media-on-a-Prim / shared media objects. */
    MEDIA(0.88f, 0.30f, 0.98f, 0.78f),
    ;

    /** Unique bit flag representing this category in a compact `Int` bitmask. */
    val bit: Int get() = 1 shl ordinal

    companion object {
        private val ALL_MASK: Int = (1 shl entries.size) - 1

        /** Precomputed unmodifiable [Set] for every possible category bitmask (64 entries). */
        private val CACHED_SETS_BY_MASK: Array<Set<BeaconCategory>> = Array(1 shl entries.size) { mask ->
            if (mask == 0) {
                emptySet()
            } else {
                val set = EnumSet.noneOf(BeaconCategory::class.java)
                for (cat in entries) {
                    if ((mask and cat.bit) != 0) set.add(cat)
                }
                Collections.unmodifiableSet(set)
            }
        }

        /** Returns a cached, unmodifiable [Set] for [mask] without allocating. */
        fun categorySetForMask(mask: Int): Set<BeaconCategory> = CACHED_SETS_BY_MASK[mask and ALL_MASK]

        /** Converts a [Set] of [BeaconCategory] values into a compact bitmask. */
        fun maskOf(categories: Set<BeaconCategory>): Int {
            var mask = 0
            for (cat in categories) {
                mask = mask or cat.bit
            }
            return mask
        }
    }
}

/** A single world-space category beacon emitted by [BeaconClassifier.collectCategoryBeacons]. */
data class CategoryBeacon(
    val localId: Long,
    val category: BeaconCategory,
    val position: Vec3,
    val distanceSq: Float,
)

/**
 * Pure client-side classifier for Second Life diagnostic 3D beacons.
 *
 * Uses only already-replicated [SimObject] fields (`updateFlags`, `sound`, `particles`,
 * `mediaTextureIds`, `mediaEntries`, `mediaVersion`) without issuing extra network requests.
 */
object BeaconClassifier {
    /** Bit `0x00000001` in ObjectUpdate `UpdateFlags` (`FLAGS_USE_PHYSICS`). */
    const val FLAG_PHYSICAL: Long = 0x00000001L

    /** Bit `0x00000004` in ObjectUpdate `UpdateFlags` (`FLAGS_SCRIPTED`). */
    const val FLAG_SCRIPTED: Long = 0x00000004L

    /** Bit `0x00000080` in ObjectUpdate `UpdateFlags` (`FLAGS_HANDLE_TOUCH`). */
    const val FLAG_HANDLE_TOUCH: Long = 0x00000080L

    /** Bounded pool cap so crowded regions stay within mobile GPU budgets. */
    const val DEFAULT_MAX_BEACONS: Int = 64

    /** Default Filament beacon sky-column height in meters. */
    const val DEFAULT_COLUMN_HEIGHT_METERS: Float = 48f

    /** Default beacon column half-width in meters for frustum AABB testing. */
    const val DEFAULT_COLUMN_HALF_WIDTH_METERS: Float = 0.22f

    /** Deterministic priority order when an object matches multiple enabled categories. */
    private val PRIORITY_ORDER: Array<BeaconCategory> = arrayOf(
        BeaconCategory.SOUND,
        BeaconCategory.PARTICLE,
        BeaconCategory.MEDIA,
        BeaconCategory.PHYSICAL,
        BeaconCategory.TOUCH_SCRIPTED,
        BeaconCategory.SCRIPTED,
    )

    /** Bitmask of categories backed by dedicated O(emitters) SceneStore indices. */
    private val INDEXED_ONLY_CATEGORY_MASK: Int =
        BeaconCategory.SOUND.bit or BeaconCategory.PARTICLE.bit

    private val DISTANCE_COMPARATOR = Comparator<CategoryBeacon> { a, b ->
        val cmp = a.distanceSq.compareTo(b.distanceSq)
        if (cmp != 0) cmp else a.localId.compareTo(b.localId)
    }

    /** Returns all [BeaconCategory] values matched by [obj]. */
    fun classify(obj: SimObject): Set<BeaconCategory> {
        var mask = 0
        if ((obj.updateFlags and FLAG_SCRIPTED) != 0L) {
            mask = mask or BeaconCategory.SCRIPTED.bit
        }
        if ((obj.updateFlags and FLAG_HANDLE_TOUCH) != 0L) {
            mask = mask or BeaconCategory.TOUCH_SCRIPTED.bit
        }
        if ((obj.updateFlags and FLAG_PHYSICAL) != 0L) {
            mask = mask or BeaconCategory.PHYSICAL.bit
        }
        val sound = obj.sound
        if (sound != null && !sound.stopped) {
            mask = mask or BeaconCategory.SOUND.bit
        }
        if (obj.particles != null) {
            mask = mask or BeaconCategory.PARTICLE.bit
        }
        if (hasMedia(obj)) {
            mask = mask or BeaconCategory.MEDIA.bit
        }
        return BeaconCategory.categorySetForMask(mask)
    }

    /** Returns true when [obj] carries shared media textures, entries, or a media version marker. */
    fun hasMedia(obj: SimObject): Boolean = obj.mediaTextureIds.any { it != FaceAppearance.NULL_ID } ||
        obj.mediaEntries.any { it != null } ||
        !obj.mediaVersion.isNullOrBlank()

    /**
     * Returns the highest-priority [BeaconCategory] matched by [obj] whose bit is set in
     * [enabledCategoryMask], or null if [obj] does not match any enabled category.
     */
    fun primaryCategory(obj: SimObject, enabledCategoryMask: Int): BeaconCategory? {
        if (enabledCategoryMask == 0) return null
        for (i in PRIORITY_ORDER.indices) {
            val cat = PRIORITY_ORDER[i]
            if ((enabledCategoryMask and cat.bit) == 0) continue
            val matches = when (cat) {
                BeaconCategory.SCRIPTED -> (obj.updateFlags and FLAG_SCRIPTED) != 0L
                BeaconCategory.TOUCH_SCRIPTED -> (obj.updateFlags and FLAG_HANDLE_TOUCH) != 0L
                BeaconCategory.PHYSICAL -> (obj.updateFlags and FLAG_PHYSICAL) != 0L
                BeaconCategory.SOUND -> obj.sound?.let { !it.stopped } == true
                BeaconCategory.PARTICLE -> obj.particles != null
                BeaconCategory.MEDIA -> hasMedia(obj)
            }
            if (matches) return cat
        }
        return null
    }

    /**
     * Returns the highest-priority [BeaconCategory] matched by [obj] that is present in
     * [enabledCategories], or null if [obj] does not match any enabled category.
     */
    fun primaryCategory(obj: SimObject, enabledCategories: Set<BeaconCategory>): BeaconCategory? {
        if (enabledCategories.isEmpty()) return null
        return primaryCategory(obj, BeaconCategory.maskOf(enabledCategories))
    }

    /** Returns true when [obj] is worn on a HUD attachment point (either root or child prim). */
    fun isHudAttachment(scene: SceneStore, obj: SimObject): Boolean {
        if (AttachmentPoint.isHud(obj.attachmentPoint)) return true
        val attachRoot = scene.attachmentRoot(obj) ?: return false
        return AttachmentPoint.isHud(attachRoot.attachmentPoint)
    }

    /**
     * Allocation-free frustum visibility test for a vertical beacon column anchored at `(x, y, z)`
     * extending upward by [heightMeters] with horizontal half-width [halfWidthMeters].
     */
    fun isColumnVisible(
        frustumCuller: FrustumCuller,
        x: Float,
        y: Float,
        z: Float,
        halfWidthMeters: Float = DEFAULT_COLUMN_HALF_WIDTH_METERS,
        heightMeters: Float = DEFAULT_COLUMN_HEIGHT_METERS,
    ): Boolean {
        val hw = halfWidthMeters.coerceAtLeast(0.01f)
        val h = heightMeters.coerceAtLeast(0f)
        return frustumCuller.intersectsAabb(
            minX = x - hw,
            minY = y - hw,
            minZ = z,
            maxX = x + hw,
            maxY = y + hw,
            maxZ = z + h,
        )
    }

    /**
     * Collects up to [maxBeacons] nearest world objects matching [enabledCategories], sorted by
     * ascending squared distance from [cameraPos]. Excludes avatars, worn HUD attachments, and
     * (when [frustumCuller] is provided) off-frustum beacon columns.
     */
    fun collectCategoryBeacons(
        scene: SceneStore,
        cameraPos: Vec3,
        enabledCategories: Set<BeaconCategory>,
        maxRangeMeters: Float = Float.POSITIVE_INFINITY,
        maxBeacons: Int = DEFAULT_MAX_BEACONS,
        frustumCuller: FrustumCuller? = null,
        columnHeightMeters: Float = DEFAULT_COLUMN_HEIGHT_METERS,
        columnHalfWidthMeters: Float = DEFAULT_COLUMN_HALF_WIDTH_METERS,
    ): List<CategoryBeacon> {
        val mask = BeaconCategory.maskOf(enabledCategories)
        if (mask == 0 || maxBeacons <= 0) return emptyList()
        val matches = ArrayList<CategoryBeacon>()
        collectCategoryBeaconsInto(
            scene = scene,
            cameraPosX = cameraPos.x,
            cameraPosY = cameraPos.y,
            cameraPosZ = cameraPos.z,
            enabledCategoryMask = mask,
            maxRangeMeters = maxRangeMeters,
            maxBeacons = maxBeacons,
            out = matches,
            posScratch = FloatArray(3),
            frustumCuller = frustumCuller,
            columnHeightMeters = columnHeightMeters,
            columnHalfWidthMeters = columnHalfWidthMeters,
        )
        return matches
    }

    /**
     * Populates [out] with up to [maxBeacons] nearest matching world beacons using primitive camera
     * coordinates, a category bitmask, and a caller-owned [posScratch] array (`size >= 3`) to avoid
     * per-object `Pair<Vec3, Quat>` and collection copy allocations.
     *
     * Uses indexed `SceneStore` buckets (`withSound`, `particleObjects`, and `queryVisibleWorldObjects`
     * + `bodyAttachmentsOf`) whenever possible, and maintains an in-place bounded binary max-heap
     * of size [maxBeacons] ($O(M \log K)$) to avoid allocating [CategoryBeacon] instances for
     * candidates farther than the current $K$-th nearest beacon.
     */
    fun collectCategoryBeaconsInto(
        scene: SceneStore,
        cameraPosX: Float,
        cameraPosY: Float,
        cameraPosZ: Float,
        enabledCategoryMask: Int,
        maxRangeMeters: Float = Float.POSITIVE_INFINITY,
        maxBeacons: Int = DEFAULT_MAX_BEACONS,
        out: MutableList<CategoryBeacon>,
        posScratch: FloatArray,
        frustumCuller: FrustumCuller? = null,
        columnHeightMeters: Float = DEFAULT_COLUMN_HEIGHT_METERS,
        columnHalfWidthMeters: Float = DEFAULT_COLUMN_HALF_WIDTH_METERS,
        candidatesScratch: MutableList<SimObject>? = null,
    ) {
        out.clear()
        if (enabledCategoryMask == 0 || maxBeacons <= 0) return
        if (maxRangeMeters <= 0f) return
        val useRange = maxRangeMeters.isFinite()
        val maxDistSq = if (useRange) maxRangeMeters * maxRangeMeters else Float.POSITIVE_INFINITY
        val halfW = columnHalfWidthMeters.coerceAtLeast(0.01f)
        val colH = columnHeightMeters.coerceAtLeast(0f)

        if ((enabledCategoryMask and INDEXED_ONLY_CATEGORY_MASK.inv()) == 0) {
            val wantSound = (enabledCategoryMask and BeaconCategory.SOUND.bit) != 0
            val wantParticle = (enabledCategoryMask and BeaconCategory.PARTICLE.bit) != 0
            if (wantSound) {
                val soundObjects = scene.withSound()
                for (i in soundObjects.indices) {
                    considerCandidate(
                        scene = scene,
                        obj = soundObjects[i],
                        cameraPosX = cameraPosX,
                        cameraPosY = cameraPosY,
                        cameraPosZ = cameraPosZ,
                        enabledCategoryMask = enabledCategoryMask,
                        maxDistSq = maxDistSq,
                        maxBeacons = maxBeacons,
                        out = out,
                        posScratch = posScratch,
                        frustumCuller = frustumCuller,
                        halfW = halfW,
                        colH = colH,
                    )
                }
            }
            if (wantParticle) {
                val particleObjects = scene.particleObjects()
                for (i in particleObjects.indices) {
                    val obj = particleObjects[i]
                    if (wantSound && obj.sound != null) continue
                    considerCandidate(
                        scene = scene,
                        obj = obj,
                        cameraPosX = cameraPosX,
                        cameraPosY = cameraPosY,
                        cameraPosZ = cameraPosZ,
                        enabledCategoryMask = enabledCategoryMask,
                        maxDistSq = maxDistSq,
                        maxBeacons = maxBeacons,
                        out = out,
                        posScratch = posScratch,
                        frustumCuller = frustumCuller,
                        halfW = halfW,
                        colH = colH,
                    )
                }
            }
        } else if (useRange) {
            val worldCandidates = candidatesScratch ?: ArrayList(256)
            worldCandidates.clear()
            try {
                scene.queryVisibleWorldObjects(
                    camX = cameraPosX,
                    camY = cameraPosY,
                    camZ = cameraPosZ,
                    maxDistanceMeters = maxRangeMeters,
                    culler = null,
                    outObjects = worldCandidates,
                )
                for (i in worldCandidates.indices) {
                    considerCandidate(
                        scene = scene,
                        obj = worldCandidates[i],
                        cameraPosX = cameraPosX,
                        cameraPosY = cameraPosY,
                        cameraPosZ = cameraPosZ,
                        enabledCategoryMask = enabledCategoryMask,
                        maxDistSq = maxDistSq,
                        maxBeacons = maxBeacons,
                        out = out,
                        posScratch = posScratch,
                        frustumCuller = frustumCuller,
                        halfW = halfW,
                        colH = colH,
                    )
                }
            } finally {
                worldCandidates.clear()
            }
            val avatars = scene.avatars()
            for (i in avatars.indices) {
                val attachments = scene.bodyAttachmentsOf(avatars[i].localId)
                for (j in attachments.indices) {
                    considerCandidate(
                        scene = scene,
                        obj = attachments[j],
                        cameraPosX = cameraPosX,
                        cameraPosY = cameraPosY,
                        cameraPosZ = cameraPosZ,
                        enabledCategoryMask = enabledCategoryMask,
                        maxDistSq = maxDistSq,
                        maxBeacons = maxBeacons,
                        out = out,
                        posScratch = posScratch,
                        frustumCuller = frustumCuller,
                        halfW = halfW,
                        colH = colH,
                    )
                }
            }
        } else {
            scene.forEachObject { obj ->
                considerCandidate(
                    scene = scene,
                    obj = obj,
                    cameraPosX = cameraPosX,
                    cameraPosY = cameraPosY,
                    cameraPosZ = cameraPosZ,
                    enabledCategoryMask = enabledCategoryMask,
                    maxDistSq = maxDistSq,
                    maxBeacons = maxBeacons,
                    out = out,
                    posScratch = posScratch,
                    frustumCuller = frustumCuller,
                    halfW = halfW,
                    colH = colH,
                )
            }
        }

        if (out.size > 1) {
            out.sortWith(DISTANCE_COMPARATOR)
        }
    }

    private fun considerCandidate(
        scene: SceneStore,
        obj: SimObject,
        cameraPosX: Float,
        cameraPosY: Float,
        cameraPosZ: Float,
        enabledCategoryMask: Int,
        maxDistSq: Float,
        maxBeacons: Int,
        out: MutableList<CategoryBeacon>,
        posScratch: FloatArray,
        frustumCuller: FrustumCuller?,
        halfW: Float,
        colH: Float,
    ) {
        if (obj.isAvatar) return
        if (isHudAttachment(scene, obj)) return
        val category = primaryCategory(obj, enabledCategoryMask) ?: return
        if (!scene.worldPosition(obj, posScratch, 0)) return
        val wx = posScratch[0]
        val wy = posScratch[1]
        val wz = posScratch[2]
        val dx = wx - cameraPosX
        val dy = wy - cameraPosY
        val dz = wz - cameraPosZ
        val distSq = dx * dx + dy * dy + dz * dz
        if (!(distSq <= maxDistSq)) return
        if (out.size == maxBeacons) {
            val worst = out[0]
            if (!isFarther(worst.distanceSq, worst.localId, distSq, obj.localId)) return
        }
        if (frustumCuller != null &&
            !frustumCuller.intersectsAabb(
                minX = wx - halfW,
                minY = wy - halfW,
                minZ = wz,
                maxX = wx + halfW,
                maxY = wy + halfW,
                maxZ = wz + colH,
            )
        ) {
            return
        }
        val beacon = CategoryBeacon(
            localId = obj.localId,
            category = category,
            position = Vec3(wx, wy, wz),
            distanceSq = distSq,
        )
        if (out.size < maxBeacons) {
            out.add(beacon)
            siftUpMaxHeap(out, out.size - 1)
        } else {
            out[0] = beacon
            siftDownMaxHeap(out, 0, maxBeacons)
        }
    }

    private fun isFarther(aDistSq: Float, aLocalId: Long, bDistSq: Float, bLocalId: Long): Boolean = aDistSq > bDistSq || (aDistSq == bDistSq && aLocalId > bLocalId)

    private fun siftUpMaxHeap(heap: MutableList<CategoryBeacon>, startIdx: Int) {
        var idx = startIdx
        val item = heap[idx]
        while (idx > 0) {
            val parentIdx = (idx - 1) ushr 1
            val parent = heap[parentIdx]
            if (!isFarther(item.distanceSq, item.localId, parent.distanceSq, parent.localId)) break
            heap[idx] = parent
            idx = parentIdx
        }
        heap[idx] = item
    }

    private fun siftDownMaxHeap(heap: MutableList<CategoryBeacon>, startIdx: Int, size: Int) {
        var idx = startIdx
        val item = heap[idx]
        val half = size ushr 1
        while (idx < half) {
            var childIdx = (idx shl 1) + 1
            var child = heap[childIdx]
            val rightIdx = childIdx + 1
            if (rightIdx < size) {
                val right = heap[rightIdx]
                if (isFarther(right.distanceSq, right.localId, child.distanceSq, child.localId)) {
                    childIdx = rightIdx
                    child = right
                }
            }
            if (!isFarther(child.distanceSq, child.localId, item.distanceSq, item.localId)) break
            heap[idx] = child
            idx = childIdx
        }
        heap[idx] = item
    }
}
