package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.MeshLod
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import com.google.android.filament.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/**
 * Verifies coordinated fixes across:
 * 1. [SharedSceneCuller] bounding-sphere radius reach in both `collectCandidates` overloads.
 * 2. [WorldRenderer] adaptive LOD coordination between `syncObjects` and `facesFor`.
 * 3. [MaterialCacheKey] / [BoundedMaterialCache] / [Materials] per-object `isolationKey` isolation
 *    and deferred retirement on prim destruction or animation disable.
 * 4. [WorldRenderer] flexi prim AABB merging and minimum half-extent clamping.
 */
class SceneCullingLodMaterialsFlexiBoundsTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun worldPrim(
        localId: Long,
        pos: Vec3,
        scale: Vec3 = Vec3(1f, 1f, 1f),
        textureAnim: TextureAnimParams? = null,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = 0L,
        pcode = PCode.PRIM,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = scale,
        params = PrimParams(),
        textureAnim = textureAnim,
    )

    // ---- 1. SharedSceneCuller bounding-sphere radius culling -----------------------------------

    @Test
    fun bothCullerOverloadsRetainLargeStructureIntersectingDrawDistance() {
        val drawDist = 64f
        // 64m cube: radius = 0.5 * sqrt(64^2 * 3) ~= 55.43m, so reach ~= 119.43m.
        // Center at distance 95m is beyond drawDist (64m) but well within drawDist + radius.
        val largeBuilding = worldPrim(
            localId = 100L,
            pos = Vec3(100f + 95f, 128f, 25f),
            scale = Vec3(64f, 64f, 64f),
        )
        // Center at distance 130m is beyond drawDist + radius (~119.43m) and must be culled.
        val tooFarBuilding = worldPrim(
            localId = 101L,
            pos = Vec3(100f + 130f, 128f, 25f),
            scale = Vec3(64f, 64f, 64f),
        )
        // Small 1m prim at distance 70m has radius 1m -> reach 65m -> culled.
        val smallFarPrim = worldPrim(
            localId = 102L,
            pos = Vec3(100f + 70f, 128f, 25f),
            scale = Vec3(1f, 1f, 1f),
        )

        val scene = SceneStore().apply {
            putForTest(largeBuilding)
            putForTest(tooFarBuilding)
            putForTest(smallFarPrim)
        }
        val filter = RenderDebugFilter()

        val indexed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 100f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = drawDist,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        )
        val indexedIds = indexed.candidates.map { it.obj.localId }.toSet()
        assertTrue("Indexed overload must retain 64m object within drawDist + radius", largeBuilding.localId in indexedIds)
        assertFalse("Indexed overload must cull 64m object beyond drawDist + radius", tooFarBuilding.localId in indexedIds)
        assertFalse("Indexed overload must cull small prim beyond drawDist + radius", smallFarPrim.localId in indexedIds)

        val scanned = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 100f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = drawDist,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
        )
        val scannedIds = scanned.candidates.map { it.obj.localId }.toSet()
        assertTrue("List-scan overload must retain 64m object within drawDist + radius", largeBuilding.localId in scannedIds)
        assertFalse("List-scan overload must cull 64m object beyond drawDist + radius", tooFarBuilding.localId in scannedIds)
        assertFalse("List-scan overload must cull small prim beyond drawDist + radius", smallFarPrim.localId in scannedIds)
    }

    // ---- 2. WorldRenderer adaptive LOD coordination --------------------------------------------

    @Test
    fun adaptiveLodThrottlingSelectsMatchingMeshLodWithoutSteadyStateChurn() {
        val lodFactor = 1.0f
        val radius = 2.0f
        val dist = 20.0f
        val unscaledLod = MeshLod.selectLodName(dist, radius, lodFactor)

        // Under adaptive throttling (lodScaleMultiplier < 1f), effectiveLodFactor scales down.
        val throttledMultiplier = 0.4f
        val effectiveLod = effectiveWorldLodFactor(lodFactor, throttledMultiplier)
        val syncObjectsLod = MeshLod.selectLodName(dist, radius, effectiveLod)
        assertNotEquals(
            "Throttled effectiveLodFactor should select a lower LOD than unscaled lodFactor at mid-distance",
            unscaledLod,
            syncObjectsLod,
        )

        // facesFor receives preferredLod = syncObjectsLod and selects the exact same LOD.
        val facesForLod = resolveWorldMeshLod(
            distance = dist,
            radius = radius,
            lodFactor = lodFactor,
            preferredLod = syncObjectsLod,
        )
        assertEquals(syncObjectsLod, facesForLod)

        // Steady-state frame with unchanged budget/distance produces the same LOD (no rebuild churn).
        val nextFrameSyncLod = MeshLod.selectLodName(dist, radius, effectiveWorldLodFactor(lodFactor, throttledMultiplier))
        val nextFrameFacesLod = resolveWorldMeshLod(dist, radius, lodFactor, preferredLod = nextFrameSyncLod)
        assertEquals(syncObjectsLod, nextFrameSyncLod)
        assertEquals(facesForLod, nextFrameFacesLod)

        // HudRenderer callers omit preferredLod (null) and fall back to distance=0 highest LOD.
        val hudLod = resolveWorldMeshLod(0f, radius, lodFactor, preferredLod = null)
        assertEquals(MeshLod.selectLodName(0f, radius, lodFactor), hudLod)

        // Verify source wiring in WorldRenderer and HudRenderer.
        val worldRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(
            "WorldRenderer.facesFor must accept optional lodOverride: String? = null",
            worldRendererSrc.contains("internal fun facesFor(o: SimObject, distance: Float, lodOverride: String? = null)"),
        )
        assertTrue(
            "WorldRenderer.syncObjects must pass lodOverride = meshLod into facesFor",
            worldRendererSrc.contains("facesFor(o, dist, lodOverride = meshLod)"),
        )
        val hudRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/HudRenderer.kt")
        assertTrue(
            "HudRenderer must keep its existing facesFor(p.obj, 0f) call",
            hudRendererSrc.contains("host.facesFor(p.obj, 0f)"),
        )
    }

    // ---- 3. MaterialCacheKeys & Materials isolationKey isolation -------------------------------

    @Test
    fun materialCacheKeysIsolateAnimatedFacesFromStaticAndOtherAnimatedPrims() {
        val app = FaceAppearance(UUID.randomUUID(), floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val pbr = ResolvedPbr.resolve(null, null)
        val xform = TextureTransform()

        // UnlitMaterialKey
        val unlitStaticA = UnlitMaterialKey.of(app, 100L, blend = false)
        val unlitStaticB = UnlitMaterialKey.of(app, 100L, blend = false, isolationKey = 0L)
        val unlitAnim1 = UnlitMaterialKey.of(app, 100L, blend = false, isolationKey = 42L)
        val unlitAnim2 = UnlitMaterialKey.of(app, 100L, blend = false, isolationKey = 99L)
        assertEquals(unlitStaticA, unlitStaticB)
        assertNotEquals(unlitStaticA, unlitAnim1)
        assertNotEquals(unlitAnim1, unlitAnim2)

        // LitMaterialKey (opaque, masked, blend)
        val litStatic = LitMaterialKey.ofOpaque(app, 100L, pbr, xform, 0L, xform, 0L, xform, 0L, xform)
        val litAnim1 = LitMaterialKey.ofOpaque(app, 100L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, isolationKey = 42L)
        val litAnim2 = LitMaterialKey.ofOpaque(app, 100L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, isolationKey = 99L)
        assertNotEquals(litStatic, litAnim1)
        assertNotEquals(litAnim1, litAnim2)

        val litMaskStatic = LitMaterialKey.ofMasked(app, 100L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, cutoff = 0.5f)
        val litMaskAnim = LitMaterialKey.ofMasked(app, 100L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, cutoff = 0.5f, isolationKey = 42L)
        assertNotEquals(litMaskStatic, litMaskAnim)

        val litBlendStatic = LitMaterialKey.ofBlend(app, 100L, pbr, xform, 0L, xform, 0L, xform, 0L, xform)
        val litBlendAnim = LitMaterialKey.ofBlend(app, 100L, pbr, xform, 0L, xform, 0L, xform, 0L, xform, isolationKey = 42L)
        assertNotEquals(litBlendStatic, litBlendAnim)

        // UnlitMaterialKey doubleSided + isolationKey
        val unlitDoubleSidedStatic = UnlitMaterialKey.of(app, 100L, blend = false, doubleSided = true)
        val unlitDoubleSidedAnim = UnlitMaterialKey.of(app, 100L, blend = false, doubleSided = true, isolationKey = 42L)
        assertNotEquals(unlitStaticA, unlitDoubleSidedStatic)
        assertNotEquals(unlitDoubleSidedStatic, unlitDoubleSidedAnim)

        // WorldRenderer.materialIsolationKey: isolates affected faces on both world and HUD prims.
        val face0Anim = TextureAnimParams(
            mode = TextureAnimParams.ANIM_ON or TextureAnimParams.SMOOTH or TextureAnimParams.LOOP,
            face = 0,
            sizeX = 1,
            sizeY = 1,
            start = 0f,
            length = 1f,
            rate = 1f,
        )
        val animatedPrim = worldPrim(localId = 42L, pos = Vec3.ZERO, textureAnim = face0Anim)
        assertEquals(42L, materialIsolationKeyForFace(animatedPrim, faceIndex = 0, hud = false))
        assertEquals(0L, materialIsolationKeyForFace(animatedPrim, faceIndex = 1, hud = false))
        assertEquals(42L, materialIsolationKeyForFace(animatedPrim, faceIndex = 0, hud = true))
        assertEquals(0L, materialIsolationKeyForFace(animatedPrim, faceIndex = 1, hud = true))

        val staticPrim = worldPrim(localId = 43L, pos = Vec3.ZERO, textureAnim = null)
        assertEquals(0L, materialIsolationKeyForFace(staticPrim, faceIndex = 0, hud = false))
        assertEquals(0L, materialIsolationKeyForFace(staticPrim, faceIndex = 0, hud = true))
    }

    // ---- 4. Signature transition & isolated material retirement --------------------------------

    @Test
    fun textureAnimSignatureTransitionsAndIsolatedMaterialsRetireWithoutLeakingOrEvictingShared() {
        val disabledAnim = TextureAnimParams(mode = 0, face = TextureAnimParams.ALL_SIDES, sizeX = 1, sizeY = 1, start = 0f, length = 1f, rate = 1f)
        val allSidesAnim = disabledAnim.copy(mode = TextureAnimParams.ANIM_ON or TextureAnimParams.SMOOTH)
        val face0Anim = allSidesAnim.copy(face = 0)
        val face1Anim = allSidesAnim.copy(face = 1)
        val face1FasterAnim = face1Anim.copy(rate = 5f)

        assertEquals(
            "Null and disabled textureAnim should produce the same signature part",
            textureAnimSignaturePart(null),
            textureAnimSignaturePart(disabledAnim),
        )
        assertNotEquals(
            "Enabling textureAnim must change signature to transition from shared to isolated materials",
            textureAnimSignaturePart(null),
            textureAnimSignaturePart(allSidesAnim),
        )
        assertNotEquals(
            "Changing target face mask must change signature",
            textureAnimSignaturePart(allSidesAnim),
            textureAnimSignaturePart(face0Anim),
        )
        assertNotEquals(
            "Changing target face index must change signature",
            textureAnimSignaturePart(face0Anim),
            textureAnimSignaturePart(face1Anim),
        )
        assertEquals(
            "Rate changes with same enabled state and target face must not trigger entity rebuilds",
            textureAnimSignaturePart(face1Anim),
            textureAnimSignaturePart(face1FasterAnim),
        )

        // Verify BoundedMaterialCache.evictWhere retires only targeted isolationKey entries and
        // preserves deferred destruction until detached from active Filament renderables.
        data class FakeMi(val nativeHandle: Long, var destroyed: Boolean = false)

        val retired: MutableSet<FakeMi> = Collections.newSetFromMap(IdentityHashMap())
        val cache = BoundedMaterialCache<UnlitMaterialKey, FakeMi>(maxEntries = 16) { _, mi ->
            retired.add(mi)
        }
        val app = FaceAppearance(UUID.randomUUID(), floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val sharedKey = UnlitMaterialKey.of(app, 77L, blend = false, isolationKey = 0L)
        val prim42Key = UnlitMaterialKey.of(app, 77L, blend = false, isolationKey = 42L)
        val prim99Key = UnlitMaterialKey.of(app, 77L, blend = false, isolationKey = 99L)

        val sharedMi = cache.getOrPut(sharedKey) { FakeMi(1001L) }
        val prim42Mi = cache.getOrPut(prim42Key) { FakeMi(1002L) }
        val prim99Mi = cache.getOrPut(prim99Key) { FakeMi(1003L) }

        val evictedCount = cache.evictWhere { it.isolationKey == 42L }
        assertEquals(1, evictedCount)
        assertNotNull("Shared static entry must remain cached", cache[sharedKey])
        assertNull("Retired prim 42 entry must be removed from active cache", cache[prim42Key])
        assertNotNull("Other animated prim 99 entry must remain cached", cache[prim99Key])
        assertTrue("Prim 42 instance must enter retired set", prim42Mi in retired)
        assertFalse(sharedMi in retired)
        assertFalse(prim99Mi in retired)

        // While prim 42's handle is still in activeNativeObjects, reclamation must defer destruction.
        val reclaimedWhileActive = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = setOf(1001L, 1002L, 1003L),
            nativeObjectOf = { it.nativeHandle },
            onRemoveRetired = {},
            onDestroy = {
                it.destroyed = true
                true
            },
        )
        assertEquals(0, reclaimedWhileActive)
        assertFalse(prim42Mi.destroyed)
        assertTrue(prim42Mi in retired)

        // Once detached from renderables, reclamation destroys prim 42's handle cleanly.
        val reclaimedAfterDetach = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = setOf(1001L, 1003L),
            nativeObjectOf = { it.nativeHandle },
            onRemoveRetired = {},
            onDestroy = {
                it.destroyed = true
                true
            },
        )
        assertEquals(1, reclaimedAfterDetach)
        assertTrue(prim42Mi.destroyed)
        assertTrue(retired.isEmpty())

        // Verify source wiring in Materials and WorldRenderer.
        val materialsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        assertTrue("Materials must expose retireIsolated(isolationKey: Long)", materialsSrc.contains("fun retireIsolated(isolationKey: Long)"))
        val worldRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(
            "WorldRenderer.destroyDrawn must retire isolated materials",
            worldRendererSrc.contains("materials.retireIsolated(d.isolatedMaterialKey)"),
        )
    }

    // ---- 5. Flexi prim deformed AABB merging & clamping ----------------------------------------

    @Test
    fun flexiDeformationBoundsUnionEnclosesAllBentFacesAndClampsDegenerateHalfExtents() {
        val primFaces = PrimVolume.build(PrimParams()).faces
        val flex = FlexibleParams(
            softness = 3,
            gravity = 1.5f,
            drag = 1.0f,
            wind = 2.0f,
            tension = 1.0f,
            force = Vec3(0.8f, 0.4f, 0f),
        )
        val deformedBoxes = primFaces.map { face ->
            val deformed = flex.deformFace(face, timeSeconds = 1.25f)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            val pos = deformed.positions
            var idx = 0
            while (idx + 2 < pos.size) {
                val x = pos[idx]
                val y = pos[idx + 1]
                val z = pos[idx + 2]
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (z < minZ) minZ = z
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
                if (z > maxZ) maxZ = z
                idx += 3
            }
            Box(
                (minX + maxX) / 2f,
                (minY + maxY) / 2f,
                (minZ + maxZ) / 2f,
                ((maxX - minX) / 2f).coerceAtLeast(1e-4f),
                ((maxY - minY) / 2f).coerceAtLeast(1e-4f),
                ((maxZ - minZ) / 2f).coerceAtLeast(1e-4f),
            )
        }

        val merged = mergeFlexiFaceBounds(deformedBoxes)
        assertNotNull(merged)
        val mergedCenter = merged!!.center
        val mergedHalf = merged.halfExtent
        val mergedMinX = mergedCenter[0] - mergedHalf[0]
        val mergedMinY = mergedCenter[1] - mergedHalf[1]
        val mergedMinZ = mergedCenter[2] - mergedHalf[2]
        val mergedMaxX = mergedCenter[0] + mergedHalf[0]
        val mergedMaxY = mergedCenter[1] + mergedHalf[1]
        val mergedMaxZ = mergedCenter[2] + mergedHalf[2]

        for (box in deformedBoxes) {
            val c = box.center
            val h = box.halfExtent
            assertTrue(mergedMinX <= c[0] - h[0] + 1e-5f)
            assertTrue(mergedMinY <= c[1] - h[1] + 1e-5f)
            assertTrue(mergedMinZ <= c[2] - h[2] + 1e-5f)
            assertTrue(mergedMaxX >= c[0] + h[0] - 1e-5f)
            assertTrue(mergedMaxY >= c[1] + h[1] - 1e-5f)
            assertTrue(mergedMaxZ >= c[2] + h[2] - 1e-5f)
        }

        // Degenerate zero-thickness face bounds must clamp half-extents to >= 1e-3f.
        val flatBox = Box(2f, 3f, 4f, 0f, 1e-5f, 0f)
        val clamped = mergeFlexiFaceBounds(listOf(null, flatBox))
        assertNotNull(clamped)
        assertEquals(2f, clamped!!.center[0], 1e-6f)
        assertEquals(3f, clamped.center[1], 1e-6f)
        assertEquals(4f, clamped.center[2], 1e-6f)
        assertTrue(clamped.halfExtent[0] >= 1e-3f)
        assertTrue(clamped.halfExtent[1] >= 1e-3f)
        assertTrue(clamped.halfExtent[2] >= 1e-3f)
        assertNull(mergeFlexiFaceBounds(listOf(null)))

        val worldRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(
            "WorldRenderer.stepDynamicEffects must update Filament AABB for deformed flexi prims",
            worldRendererSrc.contains("rm.setAxisAlignedBoundingBox(ri, buildClampedFlexiAabb(minX, minY, minZ, maxX, maxY, maxZ))"),
        )
    }
}
