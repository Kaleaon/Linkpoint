package app.linkpoint.viewer.world.shared

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.env.Water
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshLod
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrimRender
import app.linkpoint.core.scene.WaterPrimSettings
import java.util.UUID

/**
 * Pure-Kotlin dirty-gated water prim plan cache and culler shared by Filament (`WorldRenderer`)
 * and OpenGL ES (`GlesWorldRenderer`).
 *
 * Responsibilities:
 * - Caches per-UUID [WaterPrimRender.Plan], [WaterPrimRender.SurfaceGeometry],
 *   [WaterPrimRender.WallGeometry], [WaterPrimRender.DisplacerCutGeometry], and world-space AABB
 *   keyed by a lightweight value fingerprint ([WaterPrimFingerprint]) so static water prims
 *   trigger zero CPU mesh builds or geometry allocations across repeated scene sync ticks.
 * - Rejects water prims beyond `drawDistanceMeters` or outside the camera frustum (with a
 *   near-camera proximity guard for exact `isEyeInsideVolume` and reflection bounds) before
 *   building meshes, while keeping marked non-displacer local IDs in `hiddenLocalIds` so
 *   [SharedSceneCuller] never flashes their placeholder prim faces.
 * - Skips displacer entries immediately when [includeDisplacers] is `false` (OpenGL ES).
 * - Throttles non-structural reconciliation according to [DeviceTier],
 *   [AdaptiveFrameGovernor.BudgetTier], and battery saver while allowing immediate updates on
 *   `waterPrims` map changes, `structuralVersion` changes, asset decode completions, tracked
 *   water/linkset motion, EEP water changes, or camera entry/exit of any cached water AABB.
 */
class SharedWaterPrimSyncCache(
    private val includeDisplacers: Boolean,
    private val computeUnderwater: Boolean,
    private val buildParametricMesh: (PrimParams) -> PrimMesh = PrimVolume::build,
    private val triangulateMesh: (List<MeshFace>) -> PrimMesh = { faces -> PrimMesh(faces).triangulated() },
    private val planWater: (SimObject, WaterPrimSettings, PrimMesh, Water, Vec3, Quat) -> WaterPrimRender.Plan =
        WaterPrimRender::planFor,
    private val buildSurfaceFootprint: (
        WaterPrimRender.Plan.Water,
        PrimMesh,
        Vec3,
        Quat,
        Vec3,
    ) -> WaterPrimRender.SurfaceGeometry = WaterPrimRender::surfaceFootprint,
    private val buildWallGeometry: (
        WaterPrimRender.Plan.Water,
        PrimMesh,
        Vec3,
        Quat,
        Vec3,
    ) -> WaterPrimRender.WallGeometry = WaterPrimRender::wallGeometry,
    private val buildDisplacerCut: (
        SimObject,
        WaterPrimSettings,
        PrimMesh,
        Vec3,
        Quat,
        Vec3,
    ) -> WaterPrimRender.DisplacerCutGeometry? = WaterPrimRender::displacerCut,
    private val checkEyeInsideVolume: (
        PrimMesh,
        Vec3,
        Float,
        Vec3,
        Quat,
        Vec3,
        FloatArray?,
    ) -> Boolean = WaterPrimRender::isEyeInsideVolume,
) {
    /** Value-comparable snapshot of EEP [Water] parameters consumed by [WaterPrimRender.resolveParams]. */
    data class EepWaterKey(
        val fogMod: Double,
        val normalScaleX: Double,
        val normalScaleY: Double,
        val normalScaleZ: Double,
        val wave1X: Double,
        val wave1Y: Double,
        val wave2X: Double,
        val wave2Y: Double,
        val fresnelScale: Double,
        val fresnelOffset: Double,
        val scaleAbove: Double,
        val scaleBelow: Double,
        val blurMultiplier: Double,
        val normalMap: UUID,
    ) {
        companion object {
            fun from(water: Water): EepWaterKey = EepWaterKey(
                fogMod = water.fogMod,
                normalScaleX = water.normalScale.getOrElse(0) { 0.0 },
                normalScaleY = water.normalScale.getOrElse(1) { 0.0 },
                normalScaleZ = water.normalScale.getOrElse(2) { 0.0 },
                wave1X = water.wave1Direction.getOrElse(0) { 0.0 },
                wave1Y = water.wave1Direction.getOrElse(1) { 0.0 },
                wave2X = water.wave2Direction.getOrElse(0) { 0.0 },
                wave2Y = water.wave2Direction.getOrElse(1) { 0.0 },
                fresnelScale = water.fresnelScale,
                fresnelOffset = water.fresnelOffset,
                scaleAbove = water.scaleAbove,
                scaleBelow = water.scaleBelow,
                blurMultiplier = water.blurMultiplier,
                normalMap = water.normalMap,
            )
        }
    }

    /** Lightweight state fingerprint determining when a water prim's cached geometry must rebuild. */
    data class WaterPrimFingerprint(
        val worldPosX: Float,
        val worldPosY: Float,
        val worldPosZ: Float,
        val worldRotX: Float,
        val worldRotY: Float,
        val worldRotZ: Float,
        val worldRotW: Float,
        val scaleX: Float,
        val scaleY: Float,
        val scaleZ: Float,
        val params: PrimParams,
        val sculpt: SculptInfo?,
        val hasFlexible: Boolean,
        val face0TextureId: UUID?,
        val face0R: Float,
        val face0G: Float,
        val face0B: Float,
        val face0A: Float,
        val settings: WaterPrimSettings,
        val resolvedAssetLod: String?,
        val resolvedAssetVersion: Long,
        val eepWater: EepWaterKey?,
    )

    /** One reconciled water prim ready for either Filament or OpenGL ES upload/rendering. */
    data class PlannedWaterEntry(
        val plan: WaterPrimRender.Plan.Water,
        val geometry: WaterPrimRender.SurfaceGeometry,
        val rotation: Quat,
        val walls: WaterPrimRender.WallGeometry,
        val underwater: Boolean,
    )

    /** Result of a [reconcile] tick: either throttled (no-op) or freshly reconciled outputs. */
    sealed interface ReconcileResult {
        data object Throttled : ReconcileResult

        data class Updated(
            val waterEntries: List<PlannedWaterEntry>,
            val displacers: List<WaterPrimRender.DisplacerCutGeometry>,
            val hiddenLocalIds: Set<Long>,
        ) : ReconcileResult
    }

    private class CachedEntry(
        val fingerprint: WaterPrimFingerprint,
        val sculptKind: SculptKind,
        val plan: WaterPrimRender.Plan,
        val surfaceGeometry: WaterPrimRender.SurfaceGeometry?,
        val wallGeometry: WaterPrimRender.WallGeometry?,
        val displacerCut: WaterPrimRender.DisplacerCutGeometry?,
        val worldAabb: FloatArray?,
        val worldPosition: Vec3,
        val worldRotation: Quat,
        val scale: Vec3,
        val mesh: PrimMesh?,
    )

    private val entries = HashMap<UUID, CachedEntry>()
    private val trackedMotionLocalIds = HashSet<Long>()

    private var dirty: Boolean = true
    private var lastReconcileMs: Long = Long.MIN_VALUE
    private var lastWaterPrimsRef: Map<UUID, WaterPrimSettings>? = null
    private var lastStructuralVersion: Long = Long.MIN_VALUE
    private var lastMeshDecodeVersion: Long = Long.MIN_VALUE
    private var lastSculptDecodeVersion: Long = Long.MIN_VALUE
    private var lastDrawDistanceMeters: Float = Float.NaN
    private var lastEepWaterKey: EepWaterKey? = null
    private var lastEyeInsideAnyCachedAabb: Boolean = false

    /** Number of currently cached water prim plans. */
    val cachedCount: Int get() = entries.size

    /** Mark the cache dirty so the next [reconcile] runs immediately without throttling. */
    fun markDirty() {
        dirty = true
    }

    /**
     * Notify the cache of motion-only object updates. Marks dirty immediately only when the motion
     * batch overflowed or touches a tracked water prim or one of its linkset ancestors.
     */
    fun noteMotionDirty(movedLocalIds: LongArray, overflowed: Boolean) {
        if (overflowed) {
            dirty = true
            return
        }
        if (trackedMotionLocalIds.isEmpty() || movedLocalIds.isEmpty()) return
        for (localId in movedLocalIds) {
            if (localId in trackedMotionLocalIds) {
                dirty = true
                return
            }
        }
    }

    /** Evict all cached plans and reset reconciliation tracking (e.g. on destroy or water disable). */
    fun clear() {
        entries.clear()
        trackedMotionLocalIds.clear()
        dirty = true
        lastReconcileMs = Long.MIN_VALUE
        lastWaterPrimsRef = null
        lastStructuralVersion = Long.MIN_VALUE
        lastMeshDecodeVersion = Long.MIN_VALUE
        lastSculptDecodeVersion = Long.MIN_VALUE
        lastDrawDistanceMeters = Float.NaN
        lastEepWaterKey = null
        lastEyeInsideAnyCachedAabb = false
    }

    /**
     * Reconcile active water prims and displacers against [waterPrims] and [scene], reusing cached
     * geometry whenever a prim's [WaterPrimFingerprint] is unchanged and skipping out-of-range or
     * off-screen prims before CPU mesh construction.
     */
    fun reconcile(
        nowMs: Long,
        waterPrims: Map<UUID, WaterPrimSettings>,
        scene: SceneStore,
        structuralVersion: Long,
        meshDecodeVersion: Long,
        sculptDecodeVersion: Long,
        eepWater: Water,
        eye: Vec3,
        drawDistanceMeters: Float,
        frustumCuller: FrustumCuller?,
        lodFactor: Float,
        deviceTier: DeviceTier,
        budgetTier: AdaptiveFrameGovernor.BudgetTier,
        batterySaver: Boolean,
        resolveAssetFaces: (SimObject, Float) -> List<MeshFace>?,
        force: Boolean = false,
    ): ReconcileResult {
        // Evict sculpt/mesh cache entries immediately when new assets finish decoding so memory
        // stays bounded and newly decoded assets appear on the very next sync.
        val meshDecodedChanged = lastMeshDecodeVersion != Long.MIN_VALUE && meshDecodeVersion != lastMeshDecodeVersion
        val sculptDecodedChanged = lastSculptDecodeVersion != Long.MIN_VALUE && sculptDecodeVersion != lastSculptDecodeVersion
        if (meshDecodedChanged || sculptDecodedChanged) {
            evictBySculptKind(
                evictMeshes = meshDecodedChanged,
                evictSculpts = sculptDecodedChanged,
            )
            dirty = true
        }

        // Evict entries for objects that left session.waterPrims immediately.
        val waterMapChanged = waterPrims !== lastWaterPrimsRef
        if (waterMapChanged && entries.isNotEmpty()) {
            val it = entries.entries.iterator()
            while (it.hasNext()) {
                val (id, _) = it.next()
                if (id !in waterPrims) {
                    it.remove()
                }
            }
        }

        val eepWaterKey = EepWaterKey.from(eepWater)
        val eyeInsideAnyCachedAabb = isEyeInsideAnyCachedWaterAabb(eye)
        val immediate = force ||
            dirty ||
            waterMapChanged ||
            structuralVersion != lastStructuralVersion ||
            drawDistanceMeters != lastDrawDistanceMeters ||
            eepWaterKey != lastEepWaterKey ||
            eyeInsideAnyCachedAabb ||
            lastEyeInsideAnyCachedAabb

        val intervalMs = resolveReconcileIntervalMs(deviceTier, budgetTier, batterySaver)
        if (!immediate && lastReconcileMs != Long.MIN_VALUE && nowMs - lastReconcileMs < intervalMs) {
            return ReconcileResult.Throttled
        }

        lastReconcileMs = nowMs
        lastWaterPrimsRef = waterPrims
        lastStructuralVersion = structuralVersion
        lastMeshDecodeVersion = meshDecodeVersion
        lastSculptDecodeVersion = sculptDecodeVersion
        lastDrawDistanceMeters = drawDistanceMeters
        lastEepWaterKey = eepWaterKey
        dirty = false

        trackedMotionLocalIds.clear()

        if (waterPrims.isEmpty()) {
            entries.clear()
            lastEyeInsideAnyCachedAabb = false
            return ReconcileResult.Updated(emptyList(), emptyList(), emptySet())
        }

        val outEntries = ArrayList<PlannedWaterEntry>(waterPrims.size)
        val outDisplacers = if (includeDisplacers) ArrayList<WaterPrimRender.DisplacerCutGeometry>() else emptyList()
        val hidden = HashSet<Long>(waterPrims.size * 2)

        for ((id, settings) in waterPrims) {
            // OpenGL ES does not render displacer cuts — skip before scene/mesh work.
            if (settings.isDisplacer && !includeDisplacers) {
                val _ = entries.remove(id)
                continue
            }

            val obj = scene.findByFullId(id)
            if (obj == null || obj.isAvatar || scene.attachmentRoot(obj) != null) {
                val _ = entries.remove(id)
                continue
            }

            recordMotionAncestors(obj, scene)

            val wt = scene.worldTransform(obj) ?: continue
            val worldPos = wt.first
            val worldRot = wt.second

            val existing = entries[id]
            val radius = (0.5f * obj.scale.length()).coerceAtLeast(1f)
            val dx = worldPos.x - eye.x
            val dy = worldPos.y - eye.y
            val dz = worldPos.z - eye.z
            val distSq = dx * dx + dy * dy + dz * dz

            // 1. Distance culling beyond effectiveDrawDistanceMeters (+ prim radius).
            val reach = drawDistanceMeters + radius
            if (distSq > reach * reach) {
                if (!settings.isDisplacer && existing?.plan !is WaterPrimRender.Plan.NotWater) {
                    val _ = hidden.add(obj.localId)
                }
                continue
            }

            // 2. Frustum culling for distant prims, exempting prims within camera proximity so
            //    isEyeInsideVolume and nearby reflection bounds stay exact.
            val proximityGuard = NEAR_CAMERA_PROXIMITY_METERS + radius
            if (frustumCuller != null &&
                distSq > proximityGuard * proximityGuard &&
                !frustumCuller.intersectsSphere(worldPos, radius)
            ) {
                if (!settings.isDisplacer && existing?.plan !is WaterPrimRender.Plan.NotWater) {
                    val _ = hidden.add(obj.localId)
                }
                continue
            }

            val sculpt = obj.sculpt
            val sculptKind = sculpt?.kind ?: SculptKind.NONE
            val distance = kotlin.math.sqrt(distSq.toDouble()).toFloat()
            val assetLod = if (sculptKind == SculptKind.MESH) {
                MeshLod.selectLodName(distance, SharedWorldPickingSupport.meshRadius(obj), lodFactor)
            } else {
                null
            }
            val assetVersion = when (sculptKind) {
                SculptKind.NONE -> 0L
                SculptKind.SCULPT -> sculptDecodeVersion
                SculptKind.MESH -> meshDecodeVersion
            }

            val face0 = obj.textures?.face(0)
            val face0Color = face0?.color
            val fingerprint = WaterPrimFingerprint(
                worldPosX = worldPos.x,
                worldPosY = worldPos.y,
                worldPosZ = worldPos.z,
                worldRotX = worldRot.x,
                worldRotY = worldRot.y,
                worldRotZ = worldRot.z,
                worldRotW = worldRot.w,
                scaleX = obj.scale.x,
                scaleY = obj.scale.y,
                scaleZ = obj.scale.z,
                params = obj.params,
                sculpt = sculpt,
                hasFlexible = obj.hasFlexible,
                face0TextureId = face0?.textureId,
                face0R = face0Color?.getOrNull(0) ?: 1f,
                face0G = face0Color?.getOrNull(1) ?: 1f,
                face0B = face0Color?.getOrNull(2) ?: 1f,
                face0A = face0Color?.getOrNull(3) ?: 1f,
                settings = settings,
                resolvedAssetLod = assetLod,
                resolvedAssetVersion = assetVersion,
                eepWater = if (settings.isDisplacer) null else eepWaterKey,
            )

            val cached = if (existing != null && existing.fingerprint == fingerprint) {
                existing
            } else {
                val mesh = if (sculpt != null) {
                    val faces = resolveAssetFaces(obj, distance) ?: continue
                    triangulateMesh(faces)
                } else {
                    buildParametricMesh(obj.params)
                }
                val plan = planWater(obj, settings, mesh, eepWater, worldPos, worldRot)
                val built = when (plan) {
                    is WaterPrimRender.Plan.Displacer -> {
                        val cut = buildDisplacerCut(obj, settings, mesh, worldPos, worldRot, obj.scale)
                        CachedEntry(
                            fingerprint = fingerprint,
                            sculptKind = sculptKind,
                            plan = plan,
                            surfaceGeometry = null,
                            wallGeometry = null,
                            displacerCut = cut,
                            worldAabb = null,
                            worldPosition = worldPos,
                            worldRotation = worldRot,
                            scale = obj.scale,
                            mesh = null,
                        )
                    }

                    is WaterPrimRender.Plan.Water -> {
                        val geometry = buildSurfaceFootprint(plan, mesh, worldPos, worldRot, obj.scale)
                        val walls = buildWallGeometry(plan, mesh, worldPos, worldRot, obj.scale)
                        val worldAabb = plan.boxBounds ?: WaterPrimRender.worldBounds(mesh, obj.scale, worldPos, worldRot)
                        CachedEntry(
                            fingerprint = fingerprint,
                            sculptKind = sculptKind,
                            plan = plan,
                            surfaceGeometry = geometry,
                            wallGeometry = walls,
                            displacerCut = null,
                            worldAabb = worldAabb,
                            worldPosition = worldPos,
                            worldRotation = worldRot,
                            scale = obj.scale,
                            mesh = if (computeUnderwater) mesh else null,
                        )
                    }

                    WaterPrimRender.Plan.NotWater -> CachedEntry(
                        fingerprint = fingerprint,
                        sculptKind = sculptKind,
                        plan = WaterPrimRender.Plan.NotWater,
                        surfaceGeometry = null,
                        wallGeometry = null,
                        displacerCut = null,
                        worldAabb = null,
                        worldPosition = worldPos,
                        worldRotation = worldRot,
                        scale = obj.scale,
                        mesh = null,
                    )
                }
                entries[id] = built
                built
            }

            when (val plan = cached.plan) {
                is WaterPrimRender.Plan.Displacer -> {
                    if (includeDisplacers && outDisplacers is ArrayList) {
                        cached.displacerCut?.let { outDisplacers += it }
                    }
                }

                is WaterPrimRender.Plan.Water -> {
                    val geometry = cached.surfaceGeometry ?: continue
                    val walls = cached.wallGeometry ?: EMPTY_WALLS
                    val underwater = if (computeUnderwater && cached.mesh != null) {
                        val aabb = cached.worldAabb
                        if (aabb != null && !WaterPrimRender.isPointInsideAabb(eye, aabb)) {
                            false
                        } else {
                            checkEyeInsideVolume(
                                cached.mesh,
                                eye,
                                plan.waterLevel,
                                cached.worldPosition,
                                cached.worldRotation,
                                cached.scale,
                                aabb,
                            )
                        }
                    } else {
                        false
                    }
                    outEntries += PlannedWaterEntry(
                        plan = plan,
                        geometry = geometry,
                        rotation = cached.worldRotation,
                        walls = walls,
                        underwater = underwater,
                    )
                    val _ = hidden.add(obj.localId)
                }

                WaterPrimRender.Plan.NotWater -> {}
            }
        }

        lastEyeInsideAnyCachedAabb = isEyeInsideAnyCachedWaterAabb(eye)
        return ReconcileResult.Updated(
            waterEntries = outEntries,
            displacers = outDisplacers,
            hiddenLocalIds = hidden,
        )
    }

    private fun evictBySculptKind(evictMeshes: Boolean, evictSculpts: Boolean) {
        if (entries.isEmpty()) return
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val kind = it.next().value.sculptKind
            if ((evictMeshes && kind == SculptKind.MESH) || (evictSculpts && kind == SculptKind.SCULPT)) {
                it.remove()
            }
        }
    }

    private fun isEyeInsideAnyCachedWaterAabb(eye: Vec3): Boolean {
        for (entry in entries.values) {
            if (entry.plan !is WaterPrimRender.Plan.Water) continue
            val aabb = entry.worldAabb ?: continue
            if (WaterPrimRender.isPointInsideAabb(eye, aabb)) return true
        }
        return false
    }

    private fun recordMotionAncestors(obj: SimObject, scene: SceneStore) {
        var cur: SimObject? = obj
        var depth = 0
        while (cur != null && depth < MAX_LINKSET_DEPTH) {
            val _ = trackedMotionLocalIds.add(cur.localId)
            val parentId = cur.parentId
            if (parentId == 0L) break
            cur = scene.get(parentId)
            depth++
        }
    }

    companion object {
        /** Camera proximity guard (meters) added to prim radius to exempt nearby prims from frustum culling. */
        const val NEAR_CAMERA_PROXIMITY_METERS: Float = 8f

        const val INTERVAL_HIGH_END_MS: Long = 200L
        const val INTERVAL_STANDARD_MS: Long = 250L
        const val INTERVAL_CONSTRAINED_OR_BALANCED_MS: Long = 500L
        const val INTERVAL_CONSERVE_OR_BATTERY_SAVER_MS: Long = 1_000L

        private const val MAX_LINKSET_DEPTH: Int = 16

        private val EMPTY_WALLS = WaterPrimRender.WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0)

        /** Resolve non-structural water prim reconciliation interval for the current tier and governor state. */
        fun resolveReconcileIntervalMs(
            deviceTier: DeviceTier,
            budgetTier: AdaptiveFrameGovernor.BudgetTier,
            batterySaver: Boolean = false,
        ): Long = when {
            batterySaver || budgetTier == AdaptiveFrameGovernor.BudgetTier.CONSERVE -> INTERVAL_CONSERVE_OR_BATTERY_SAVER_MS

            deviceTier == DeviceTier.CONSTRAINED || budgetTier == AdaptiveFrameGovernor.BudgetTier.BALANCED ->
                INTERVAL_CONSTRAINED_OR_BALANCED_MS

            deviceTier == DeviceTier.STANDARD -> INTERVAL_STANDARD_MS

            else -> INTERVAL_HIGH_END_MS
        }
    }
}
