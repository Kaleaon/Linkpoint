package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.scene.DisplacerCut
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrim
import app.linkpoint.core.scene.WaterPrimRender
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs

/**
 * Killer Frost water prims, rendering rules (studio-plan/water-prims-format.md
 * §4; Phase 5 track, steps (c)+(d)): the :core render decision — surface
 * faces, water level, untortured yaw-only box, displacers, and the
 * description-over-EEP parameter resolution. The app renderer consumes the
 * plan; nothing on screen changes from this file alone, and the plan stays
 * labelled unverified until a device/CI run proves it.
 */
class WaterPrimRenderTest {
    private val idA = UUID.fromString("11111111-2222-3333-4444-555555555555")

    private fun boxObj(
        scale: Vec3 = Vec3(2f, 4f, 1f),
        position: Vec3 = Vec3(10f, 20f, 30f),
        rotation: Quat = Quat.IDENTITY,
        params: PrimParams = PrimParams(),
    ) = SimObject(localId = 1, fullId = idA, scale = scale, position = position, rotation = rotation, params = params)

    // Untortured yaw-only box detection.

    @Test fun defaultBoxIsUntortured() {
        assertTrue(WaterPrimRender.isUntorturedBox(PrimParams()))
    }

    @Test fun torturedBoxIsNotUntortured() {
        assertFalse(WaterPrimRender.isUntorturedBox(PrimParams(twist = 0.5f)))
        assertFalse(WaterPrimRender.isUntorturedBox(PrimParams(taperX = 0.5f)))
        assertFalse(WaterPrimRender.isUntorturedBox(PrimParams(profileHollow = 0.5f)))
        assertFalse(WaterPrimRender.isUntorturedBox(PrimParams(profileCurve = 0)))
        assertFalse(WaterPrimRender.isUntorturedBox(PrimParams(pathCurve = 0x20)))
    }

    @Test fun yawOnlyRotation() {
        assertTrue(WaterPrimRender.isYawOnly(Quat.IDENTITY))
        assertTrue(WaterPrimRender.isYawOnly(Quat.aroundZ((PI / 4).toFloat())))
        assertFalse(WaterPrimRender.isYawOnly(Quat(0.1f, 0f, 0f, 0.995f)))
        assertFalse(WaterPrimRender.isYawOnly(Quat(0f, 0.1f, 0f, 0.995f)))
    }

    // Surface faces + water level for a box.

    @Test fun boxSurfaceIsTopFaceOnly() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        assertEquals(listOf(0), WaterPrimRender.surfaceFaceIndices(mesh, obj.scale))
    }

    @Test fun boxWaterLevelIsTopOfTopFace() {
        val obj = boxObj() // position z 30, scale z 1 → top at 30.5
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER)
        val water = plan as WaterPrimRender.Plan.Water
        assertEquals(listOf(0), water.surfaceFaceIndices)
        assertEquals(30.5f, water.waterLevel, 1e-4f)
        assertTrue(water.isFiniteBox)
        assertNotNull(water.boxBounds)
        // Yaw-only box bounds are the scaled box, centred on the position.
        val b = water.boxBounds!!
        assertEquals(9f, b[0], 1e-4f)
        assertEquals(18f, b[1], 1e-4f)
        assertEquals(29.5f, b[2], 1e-4f)
        assertEquals(11f, b[3], 1e-4f)
        assertEquals(22f, b[4], 1e-4f)
        assertEquals(30.5f, b[5], 1e-4f)
        assertFalse(water.isFlexible)
    }

    @Test fun yawRotatedBoxStaysFiniteWithSameLevel() {
        val obj = boxObj(rotation = Quat.aroundZ((PI / 4).toFloat()))
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER)
        val water = plan as WaterPrimRender.Plan.Water
        assertTrue(water.isFiniteBox)
        assertEquals(30.5f, water.waterLevel, 1e-4f)
        // A 45° yaw widens the AABB in x/y (2×4 box → half-extents (1+2)/√2 each way).
        val b = water.boxBounds!!
        assertEquals(10f - 3f / sqrt(2f), b[0], 1e-4f)
        assertEquals(10f + 3f / sqrt(2f), b[3], 1e-4f)
    }

    @Test fun pitchedBoxIsWaterButNotFinite() {
        // 30° pitch about X: local top face still points up in the local frame,
        // so it is still the surface — but the box is no longer a finite water box.
        val pitch = Quat(0.25881905f, 0f, 0f, 0.9659258f)
        val obj = boxObj(rotation = pitch)
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER)
        val water = plan as WaterPrimRender.Plan.Water
        assertEquals(listOf(0), water.surfaceFaceIndices)
        assertFalse(water.isFiniteBox)
        assertNull(water.boxBounds)
    }

    // "Camera inside" (ray parity + below the level) — the underwater test.

    private fun eyeInside(obj: SimObject, eye: Vec3): Boolean {
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        return WaterPrimRender.isEyeInsideVolume(mesh, eye, plan.waterLevel, obj.position, obj.rotation, obj.scale)
    }

    @Test fun eyeInsideBoxBelowLevel() {
        assertTrue(eyeInside(boxObj(), Vec3(10f, 20f, 30f)))
    }

    @Test fun eyeAboveLevelIsNotInside() {
        assertFalse(eyeInside(boxObj(), Vec3(10f, 20f, 31f)))
    }

    @Test fun eyeOutsideFootprintBelowLevelIsNotInside() {
        assertFalse(eyeInside(boxObj(), Vec3(13f, 20f, 30f)))
    }

    @Test fun eyeInsideYawRotatedBoxButNotAabbCorner() {
        val obj = boxObj(rotation = Quat.aroundZ((PI / 4).toFloat()))
        assertTrue(eyeInside(obj, Vec3(10f, 20f, 30f)))
        // Inside the yawed box's AABB (half-extent 3/√2 ≈ 2.12) but
        // outside the box itself (local x 2.12 > half-width 1 after
        // rotating back) — the test is parity, not an AABB test.
        assertFalse(eyeInside(obj, Vec3(11.5f, 21.5f, 30f)))
    }

    @Test fun eyeInHollowCoreIsNotInside() {
        // The hollow core is outside the solid: the ray crosses the
        // inner wall and the outer wall (even parity).
        val obj = boxObj(params = PrimParams(profileHollow = 0.5f))
        assertFalse(eyeInside(obj, Vec3(10f, 20f, 30f)))
    }

    @Test fun eyeInsidePitchedBoxBelowLevel() {
        val pitch = Quat(0.25881905f, 0f, 0f, 0.9659258f) // 30° about X
        val obj = boxObj(rotation = pitch)
        assertTrue(eyeInside(obj, Vec3(10f, 20f, 30f)))
    }

    @Test fun isPointInsideAabbChecksInclusiveBoundsAndRejectsOutside() {
        val aabb = floatArrayOf(9f, 18f, 29.5f, 11f, 22f, 30.5f)
        assertTrue(WaterPrimRender.isPointInsideAabb(Vec3(10f, 20f, 30f), aabb))
        assertTrue(WaterPrimRender.isPointInsideAabb(Vec3(9f, 18f, 29.5f), aabb))
        assertTrue(WaterPrimRender.isPointInsideAabb(Vec3(11f, 22f, 30.5f), aabb))
        assertFalse(WaterPrimRender.isPointInsideAabb(Vec3(8.99f, 20f, 30f), aabb))
        assertFalse(WaterPrimRender.isPointInsideAabb(Vec3(11.01f, 20f, 30f), aabb))
        assertFalse(WaterPrimRender.isPointInsideAabb(Vec3(10f, 17.99f, 30f), aabb))
        assertFalse(WaterPrimRender.isPointInsideAabb(Vec3(10f, 22.01f, 30f), aabb))
        assertFalse(WaterPrimRender.isPointInsideAabb(Vec3(10f, 20f, 29.49f), aabb))
        assertFalse(WaterPrimRender.isPointInsideAabb(Vec3(10f, 20f, 30.51f), aabb))
        assertFalse(WaterPrimRender.isPointInsideAabb(Vec3(10f, 20f, 30f), floatArrayOf(0f, 0f)))
    }

    @Test fun eyeOutsideExplicitWorldAabbSkipsTriangleIterationInConstantTime() {
        // Sentinel mesh with an out-of-bounds vertex index: if isEyeInsideVolume iterated
        // triangles instead of rejecting on worldAabb, indexing positions would throw.
        val sentinelFace = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(0f, 0f, 0f),
            normals = floatArrayOf(0f, 0f, 1f),
            uvs = floatArrayOf(0f, 0f),
            indices = intArrayOf(0, 1, 2),
        )
        val sentinelMesh = PrimMesh(listOf(sentinelFace))
        val obj = boxObj()
        val aabb = floatArrayOf(9f, 18f, 29.5f, 11f, 22f, 30.5f)
        assertFalse(
            WaterPrimRender.isEyeInsideVolume(
                mesh = sentinelMesh,
                eye = Vec3(50f, 20f, 30f),
                waterLevel = 30.5f,
                worldPosition = obj.position,
                worldRotation = obj.rotation,
                scale = obj.scale,
                worldAabb = aabb,
            ),
        )
    }

    @Test fun eyeInsideWithExplicitWorldAabbMatchesParityResults() {
        val yawed = boxObj(rotation = Quat.aroundZ((PI / 4).toFloat()))
        val yawedMesh = PrimVolume.build(yawed.params)
        val yawedPlan = WaterPrimRender.planFor(yawed, WaterPrim.parseDescription(""), yawedMesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        val yawedAabb = yawedPlan.boxBounds!!
        assertTrue(
            WaterPrimRender.isEyeInsideVolume(yawedMesh, Vec3(10f, 20f, 30f), yawedPlan.waterLevel, yawed.position, yawed.rotation, yawed.scale, yawedAabb),
        )
        // Inside the AABB corner but outside the rotated box -> parity still rejects.
        assertFalse(
            WaterPrimRender.isEyeInsideVolume(yawedMesh, Vec3(11.5f, 21.5f, 30f), yawedPlan.waterLevel, yawed.position, yawed.rotation, yawed.scale, yawedAabb),
        )

        val hollow = boxObj(params = PrimParams(profileHollow = 0.5f))
        val hollowMesh = PrimVolume.build(hollow.params)
        val hollowPlan = WaterPrimRender.planFor(hollow, WaterPrim.parseDescription(""), hollowMesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        val hollowAabb = WaterPrimRender.worldBounds(hollowMesh, hollow.scale, hollow.position, hollow.rotation)!!
        assertFalse(
            WaterPrimRender.isEyeInsideVolume(hollowMesh, Vec3(10f, 20f, 30f), hollowPlan.waterLevel, hollow.position, hollow.rotation, hollow.scale, hollowAabb),
        )
    }

    // Cylinder: flat top face, same surface rule.

    @Test fun cylinderSurfaceIsTopFaceOnly() {
        val obj = boxObj(params = PrimParams(profileCurve = 0))
        val mesh = PrimVolume.build(obj.params)
        assertEquals(listOf(0), WaterPrimRender.surfaceFaceIndices(mesh, obj.scale))
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER)
        val water = plan as WaterPrimRender.Plan.Water
        assertEquals(30.5f, water.waterLevel, 1e-4f)
        assertFalse(water.isFiniteBox) // not a square profile
    }

    // Non-uniform scale: the inverse-transpose keeps the top face selected.

    @Test fun flatWideBoxKeepsTopFace() {
        val obj = boxObj(scale = Vec3(20f, 20f, 0.1f))
        val mesh = PrimVolume.build(obj.params)
        assertEquals(listOf(0), WaterPrimRender.surfaceFaceIndices(mesh, obj.scale))
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER)
        val water = plan as WaterPrimRender.Plan.Water
        assertEquals(30.05f, water.waterLevel, 1e-4f)
    }

    // Displacers.

    @Test fun displacerPlan() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription("d xp k2.5"), mesh, Env.DEFAULT_WATER)
        val d = plan as WaterPrimRender.Plan.Displacer
        assertEquals(DisplacerCut.PRIMS, d.cut)
        assertEquals(2.5f, d.wakeStrength!!, 1e-4f)
    }

    @Test fun displacerDefaultsToBoth() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription("d"), mesh, Env.DEFAULT_WATER)
        assertEquals(DisplacerCut.BOTH, (plan as WaterPrimRender.Plan.Displacer).cut)
        assertNull(plan.wakeStrength)
    }

    // Displacer cuts: world-space footprint + Z range, and the per-level selection.

    @Test fun displacerCutIsWorldAabb() {
        val obj = boxObj() // scale (2,4,1), position (10,20,30)
        val mesh = PrimVolume.build(obj.params)
        val cut = WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d xr k2.5"), mesh)!!
        assertEquals(DisplacerCut.REGION, cut.cut)
        assertEquals(2.5f, cut.wakeStrength, 1e-4f)
        assertEquals(9f, cut.rect[0], 1e-4f)
        assertEquals(18f, cut.rect[1], 1e-4f)
        assertEquals(11f, cut.rect[2], 1e-4f)
        assertEquals(22f, cut.rect[3], 1e-4f)
        assertEquals(29.5f, cut.zMin, 1e-4f)
        assertEquals(30.5f, cut.zMax, 1e-4f)
    }

    @Test fun displacerCutDefaultsWakeZero() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        val cut = WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d"), mesh)!!
        assertEquals(DisplacerCut.BOTH, cut.cut)
        assertEquals(0f, cut.wakeStrength, 0f)
    }

    @Test fun displacerCutYawRotatedBoxWidensRect() {
        val obj = boxObj(rotation = Quat.aroundZ((PI / 4).toFloat()))
        val mesh = PrimVolume.build(obj.params)
        val cut = WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d"), mesh)!!
        // Same AABB widening as the water box bounds: a 45° yaw on a 2×4 box.
        assertEquals(10f - 3f / sqrt(2f), cut.rect[0], 1e-4f)
        assertEquals(20f - 3f / sqrt(2f), cut.rect[1], 1e-4f)
        assertEquals(10f + 3f / sqrt(2f), cut.rect[2], 1e-4f)
        assertEquals(20f + 3f / sqrt(2f), cut.rect[3], 1e-4f)
        assertEquals(29.5f, cut.zMin, 1e-4f)
        assertEquals(30.5f, cut.zMax, 1e-4f)
    }

    @Test fun displacerCutNullWithoutBounds() {
        val obj = boxObj()
        assertNull(WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d"), app.linkpoint.core.scene.PrimMesh(emptyList())))
    }

    private fun cutAt(
        rect: FloatArray = floatArrayOf(0f, 0f, 2f, 2f),
        zMin: Float = 29.5f,
        zMax: Float = 30.5f,
        cut: DisplacerCut = DisplacerCut.BOTH,
        wake: Float = 0f,
    ) = WaterPrimRender.DisplacerCutGeometry(rect, zMin, zMax, cut, wake)

    @Test fun cutsForLevelNeedsStraddlingZ() {
        val cuts = listOf(cutAt())
        assertEquals(1, WaterPrimRender.cutsForLevel(cuts, 30f, DisplacerCut.REGION).size)
        assertEquals(0, WaterPrimRender.cutsForLevel(cuts, 31f, DisplacerCut.REGION).size) // above the top
        assertEquals(0, WaterPrimRender.cutsForLevel(cuts, 29f, DisplacerCut.REGION).size) // below the bottom
        assertEquals(0, WaterPrimRender.cutsForLevel(cuts, 30.5f, DisplacerCut.REGION).size) // exactly at the top: no straddle
        assertEquals(0, WaterPrimRender.cutsForLevel(cuts, 29.5f, DisplacerCut.REGION).size) // exactly at the bottom: no straddle
    }

    @Test fun cutsForLevelFiltersByKind() {
        val cuts = listOf(
            cutAt(cut = DisplacerCut.REGION),
            cutAt(cut = DisplacerCut.PRIMS),
            cutAt(cut = DisplacerCut.BOTH),
            cutAt(cut = DisplacerCut.NONE),
        )
        val region = WaterPrimRender.cutsForLevel(cuts, 30f, DisplacerCut.REGION)
        assertEquals(listOf(DisplacerCut.REGION, DisplacerCut.BOTH), region.map { it.cut })
        val prims = WaterPrimRender.cutsForLevel(cuts, 30f, DisplacerCut.PRIMS)
        assertEquals(listOf(DisplacerCut.PRIMS, DisplacerCut.BOTH), prims.map { it.cut })
    }

    @Test fun cutsForLevelLargestFirstAndCapped() {
        // Six straddling displacers, areas 1, 4, 9, 16, 25, 36 — the four
        // largest come back, largest first; the two smallest are dropped.
        val cuts = (1..6).map { n ->
            cutAt(rect = floatArrayOf(0f, 0f, n.toFloat(), n.toFloat()))
        }
        val picked = WaterPrimRender.cutsForLevel(cuts, 30f, DisplacerCut.REGION)
        assertEquals(4, picked.size)
        assertEquals(listOf(36f, 25f, 16f, 9f), picked.map { (it.rect[2] - it.rect[0]) * (it.rect[3] - it.rect[1]) })
    }

    // Parameter resolution: description over EEP, face 0 colour/clarity.

    @Test fun emptyDescriptionFallsBackToEep() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER)
        val p = (plan as WaterPrimRender.Plan.Water).params
        val eep = Env.DEFAULT_WATER
        assertEquals(1f, p.colour.r, 1e-4f) // no texture entry → white face 0
        assertEquals(WaterPrim.clarityFromFaceAlpha(1f), p.clarity, 1e-4f)
        assertEquals(eep.fogMod.toFloat(), p.fogModifier, 1e-4f)
        assertEquals(eep.fresnelScale.toFloat(), p.fresnelScale, 1e-4f)
        assertEquals(eep.fresnelOffset.toFloat(), p.fresnelOffset, 1e-4f)
        assertEquals(eep.scaleAbove.toFloat(), p.refractionAbove, 1e-4f)
        assertEquals(eep.scaleBelow.toFloat(), p.refractionBelow, 1e-4f)
        assertEquals(eep.blurMultiplier.toFloat(), p.blurMultiplier, 1e-4f)
        assertEquals(eep.normalMap, p.normalMapId)
        assertEquals(eep.normalScale[0].toFloat(), p.waveletNormalScale[0], 1e-4f)
        assertEquals(eep.wave1Direction[0].toFloat(), p.largeWaveDirection[0], 1e-4f)
        assertEquals(eep.wave2Direction[0].toFloat(), p.smallWaveDirection[0], 1e-4f)
        assertNull(p.refractionMode)
        assertNull(p.windSpeed)
    }

    @Test fun descriptionOverridesEep() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        val settings = WaterPrim.parseDescription("w0.5,-0.3 v1.2,0.8 a0.04 b0.2 C1.5 Ri D2.5")
        val plan = WaterPrimRender.planFor(obj, settings, mesh, Env.DEFAULT_WATER)
        val p = (plan as WaterPrimRender.Plan.Water).params
        assertEquals(0.5f, p.largeWaveDirection[0], 1e-4f)
        assertEquals(-0.3f, p.largeWaveDirection[1], 1e-4f)
        assertEquals(1.2f, p.smallWaveDirection[0], 1e-4f)
        assertEquals(0.04f, p.refractionAbove, 1e-4f)
        assertEquals(0.2f, p.refractionBelow, 1e-4f)
        assertEquals(1.5f, p.caustics!!, 1e-4f)
        assertEquals(app.linkpoint.core.scene.RefractionMode.IOR, p.refractionMode)
        assertEquals(2.5f, p.refractionDepth!!, 1e-4f)
    }

    // Surface footprint: the surface faces' triangles in world XY at z = 0.

    @Test fun boxFootprintIsTopFaceAtZeroZ() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        val geo = WaterPrimRender.surfaceFootprint(plan, mesh, obj.position, obj.rotation, obj.scale)
        // The top face is a swept grid, not one quad: assert the shape, not
        // the triangle count — a non-empty triangle soup at z = 0 covering
        // the box top.
        assertTrue(geo.indexCount > 0)
        assertEquals(0, geo.indexCount % 3)
        assertEquals(geo.indexCount * 3, geo.positions.size)
        val p = geo.positions
        for (i in 0 until geo.indexCount) assertEquals(0f, p[i * 3 + 2], 0f)
        val xs = (0 until geo.indexCount).map { p[it * 3] }
        val ys = (0 until geo.indexCount).map { p[it * 3 + 1] }
        assertEquals(9f, xs.min(), 1e-4f)
        assertEquals(11f, xs.max(), 1e-4f)
        assertEquals(18f, ys.min(), 1e-4f)
        assertEquals(22f, ys.max(), 1e-4f)
    }

    @Test fun yawRotatedBoxFootprintRotates() {
        val obj = boxObj(rotation = Quat.aroundZ((PI / 2).toFloat()))
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        val geo = WaterPrimRender.surfaceFootprint(plan, mesh, obj.position, obj.rotation, obj.scale)
        // A 90° yaw swaps the 2×4 footprint: x spans ±2, y spans ±1 around the centre.
        val p = geo.positions
        val xs = (0 until geo.indexCount).map { p[it * 3] }
        val ys = (0 until geo.indexCount).map { p[it * 3 + 1] }
        assertEquals(8f, xs.min(), 1e-4f)
        assertEquals(12f, xs.max(), 1e-4f)
        assertEquals(19f, ys.min(), 1e-4f)
        assertEquals(21f, ys.max(), 1e-4f)
    }

    // Side walls: the finite water box's four vertical faces, bottom to level.

    @Test fun boxWallsSpanBottomToLevel() {
        val obj = boxObj()
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        val walls = WaterPrimRender.wallGeometry(plan, mesh, obj.position, obj.rotation, obj.scale)
        assertEquals(24, walls.indexCount)
        assertEquals(72, walls.positions.size)
        assertEquals(72, walls.normals.size)
        assertEquals(48, walls.uvs.size)
        val p = walls.positions
        val zs = (0 until walls.indexCount).map { p[it * 3 + 2] }
        assertEquals(29.5f, zs.min(), 1e-4f)
        assertEquals(30.5f, zs.max(), 1e-4f)
        assertEquals(plan.waterLevel, zs.max(), 1e-4f)
        val xs = (0 until walls.indexCount).map { p[it * 3] }
        val ys = (0 until walls.indexCount).map { p[it * 3 + 1] }
        assertEquals(9f, xs.min(), 1e-4f)
        assertEquals(11f, xs.max(), 1e-4f)
        assertEquals(18f, ys.min(), 1e-4f)
        assertEquals(22f, ys.max(), 1e-4f)
        // Normals are outward, horizontal, unit; every wall's 6 vertices share one.
        for (i in 0 until walls.indexCount) {
            assertEquals(0f, walls.normals[i * 3 + 2], 0f)
            assertEquals(1f, sqrt(walls.normals[i * 3] * walls.normals[i * 3] + walls.normals[i * 3 + 1] * walls.normals[i * 3 + 1]), 1e-4f)
        }
        for (w in 0 until 4) {
            for (v in 1 until 6) {
                assertEquals(walls.normals[w * 18], walls.normals[(w * 6 + v) * 3], 1e-4f)
                assertEquals(walls.normals[w * 18 + 1], walls.normals[(w * 6 + v) * 3 + 1], 1e-4f)
            }
        }
        // The four outward normals are -Y, +Y, +X, -X, in wall order.
        val dirs = (0 until 4).map { w -> walls.normals[w * 18] to walls.normals[w * 18 + 1] }
        assertEquals(listOf(0f to -1f, 0f to 1f, 1f to 0f, -1f to 0f), dirs)
        // UVs stay in [0,1]; each wall runs 0→1 across and 0→1 bottom→top.
        for (u in walls.uvs) assertTrue(u in 0f..1f)
        for (w in 0 until 4) {
            val u = walls.uvs
            assertEquals(0f, u[w * 12], 0f)
            assertEquals(1f, u[w * 12 + 2], 0f)
            assertEquals(0f, u[w * 12 + 1], 0f)
            assertEquals(1f, u[w * 12 + 5], 0f)
        }
    }

    @Test fun yawRotatedBoxWallsFollowTheBoxNotTheAabb() {
        val obj = boxObj(rotation = Quat.aroundZ((PI / 4).toFloat()))
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        val walls = WaterPrimRender.wallGeometry(plan, mesh, obj.position, obj.rotation, obj.scale)
        assertEquals(24, walls.indexCount)
        // Every wall vertex lies on the rotated box's boundary: rotate back
        // by -45° and it must sit on local x = ±1 or y = ±2 (the box's
        // half-extents). An AABB wall would put vertices strictly inside
        // that rectangle.
        val back = Quat.aroundZ((-PI / 4).toFloat())
        val p = walls.positions
        for (i in 0 until walls.indexCount) {
            val local = back.rotate(Vec3(p[i * 3] - 10f, p[i * 3 + 1] - 20f, 0f))
            val onX = abs(abs(local.x) - 1f) < 1e-4f
            val onY = abs(abs(local.y) - 2f) < 1e-4f
            assertTrue("vertex $i local=(${local.x}, ${local.y}) is not on the box boundary", onX || onY)
        }
        val zs = (0 until walls.indexCount).map { p[it * 3 + 2] }
        assertEquals(29.5f, zs.min(), 1e-4f)
        assertEquals(30.5f, zs.max(), 1e-4f)
    }

    @Test fun pitchedBoxHasNoWalls() {
        val pitch = Quat(0.25881905f, 0f, 0f, 0.9659258f)
        val obj = boxObj(rotation = pitch)
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        assertEquals(0, WaterPrimRender.wallGeometry(plan, mesh, obj.position, obj.rotation, obj.scale).indexCount)
    }

    @Test fun cylinderHasNoWalls() {
        val obj = boxObj(params = PrimParams(profileCurve = 0))
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        assertEquals(0, WaterPrimRender.wallGeometry(plan, mesh, obj.position, obj.rotation, obj.scale).indexCount)
    }

    @Test fun wallAlphaComesFromFaceZero() {
        val te = TextureEntry(
            FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(0.2f, 0.4f, 0.6f, 0.5f), 1f, 1f, 0f),
            emptyMap(),
        )
        val obj = boxObj().copy(textures = te)
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        assertEquals(0.2f, plan.params.colour.r, 1e-4f)
        assertEquals(0.4f, plan.params.colour.g, 1e-4f)
        assertEquals(0.6f, plan.params.colour.b, 1e-4f)
        assertEquals(0.5f, plan.params.wallAlpha, 1e-4f)
        assertEquals(WaterPrim.clarityFromFaceAlpha(0.5f), plan.params.clarity, 1e-4f)
    }

    // Mesh/sculpt supply: triangulated LlMesh/Sculpt geometry.

    /**
     * One MeshFace holding every triangle of a box — the shape
     * [app.linkpoint.core.scene.Sculpt.build]'s single grid face has (one
     * face spans the whole shape, so its mean normal is meaningless).
     */
    private fun singleFaceBoxMesh(): PrimMesh {
        val faces = PrimVolume.build(PrimParams()).faces
        val pos = ArrayList<Float>()
        val nor = ArrayList<Float>()
        val uv = ArrayList<Float>()
        val idx = ArrayList<Int>()
        for (f in faces) {
            val base = pos.size / 3
            for (v in f.positions) pos += v
            for (v in f.normals) nor += v
            for (v in f.uvs) uv += v
            val fi = if (f.indices.isNotEmpty()) f.indices else IntArray(f.vertexCount) { it }
            for (i in fi) idx += base + i
        }
        return PrimMesh(listOf(MeshFace(0, pos.toFloatArray(), nor.toFloatArray(), uv.toFloatArray(), idx.toIntArray())))
    }

    @Test fun triangulatedSplitsOneFaceIntoTriangles() {
        val src = singleFaceBoxMesh()
        val mesh = src.triangulated()
        // One face per source triangle, each with a fresh sequential id.
        val expected = src.faces.sumOf { (if (it.indices.isNotEmpty()) it.indices else IntArray(it.vertexCount) { i -> i }).size / 3 }
        assertEquals(expected, mesh.faces.size)
        assertEquals((0 until expected).toList(), mesh.faces.map { it.faceIndex })
        for (f in mesh.faces) {
            assertEquals(3, f.vertexCount)
            assertArrayEquals(intArrayOf(0, 1, 2), f.indices)
        }
        assertArrayEquals(src.bounds()!!, mesh.bounds()!!, 1e-6f)
    }

    @Test fun triangulatedDropsOutOfRangeTriangles() {
        val bad = MeshFace(
            0,
            floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f),
            floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
            floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
            intArrayOf(0, 1, 7, 0, 1, 2),
        )
        assertEquals(1, PrimMesh(listOf(bad)).triangulated().faces.size)
    }

    @Test fun sculptPrimIsWaterFromTriangulatedMesh() {
        // Sculpt type 1 → SculptKind.SCULPT: the drawn shape is the sculpt
        // map, supplied as one triangulated grid face. Only the top face's
        // triangles point up; the level is the box top; a sculpt is never
        // a finite box (its shape is the asset, not the parametric volume).
        val sculpt = SculptInfo(UUID.fromString("22222222-3333-4444-5555-666666666666"), 1)
        val obj = boxObj().copy(sculpt = sculpt)
        val mesh = singleFaceBoxMesh().triangulated()
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        val topTriangles = PrimVolume.build(PrimParams()).faces[0].indices.size / 3
        assertEquals(topTriangles, plan.surfaceFaceIndices.size)
        assertEquals(30.5f, plan.waterLevel, 1e-4f)
        assertFalse(plan.isFiniteBox)
        assertNull(plan.boxBounds)
        // The footprint is exactly the top triangles (3 vertices each, z = 0).
        val fp = WaterPrimRender.surfaceFootprint(plan, mesh, obj.position, obj.rotation, obj.scale)
        assertEquals(topTriangles * 3, fp.indexCount)
    }

    @Test fun meshPrimIsWaterNotFiniteBox() {
        // Mesh type 5 → SculptKind.MESH, supplied as LlMesh submesh faces
        // (here the parametric box's faces, triangulated). Default params
        // look like an untortured box, but the shape is the asset — so no
        // finite-box walls, even though the params would say otherwise.
        val sculpt = SculptInfo(UUID.fromString("22222222-3333-4444-5555-666666666666"), 5)
        val obj = boxObj().copy(sculpt = sculpt)
        val mesh = PrimMesh(PrimVolume.build(obj.params).faces).triangulated()
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, Env.DEFAULT_WATER) as WaterPrimRender.Plan.Water
        assertEquals(30.5f, plan.waterLevel, 1e-4f)
        assertFalse(plan.isFiniteBox)
        assertNull(plan.boxBounds)
    }

    @Test fun sculptPrimWithNoSurfaceIsNotWater() {
        // A single vertical quad: no triangle points up.
        val quad = MeshFace(
            0,
            floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f, 0f, 0f, 1f),
            floatArrayOf(0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f),
            floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
            intArrayOf(0, 1, 2, 0, 2, 3),
        )
        val sculpt = SculptInfo(UUID.fromString("22222222-3333-4444-5555-666666666666"), 1)
        val obj = boxObj().copy(sculpt = sculpt)
        val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), PrimMesh(listOf(quad)).triangulated(), Env.DEFAULT_WATER)
        assertEquals(WaterPrimRender.Plan.NotWater, plan)
    }

    @Test fun sculptDisplacerCutFromTriangulatedMesh() {
        val sculpt = SculptInfo(UUID.fromString("22222222-3333-4444-5555-666666666666"), 5)
        val obj = boxObj().copy(sculpt = sculpt)
        val mesh = PrimMesh(PrimVolume.build(obj.params).faces).triangulated()
        val cut = WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d xp k2"), mesh)
        assertNotNull(cut)
        // Box bounds in world space: x 9..11, y 18..22, z 29.5..30.5.
        assertArrayEquals(floatArrayOf(9f, 18f, 11f, 22f), cut!!.rect, 1e-4f)
        assertEquals(29.5f, cut.zMin, 1e-4f)
        assertEquals(30.5f, cut.zMax, 1e-4f)
        assertEquals(DisplacerCut.PRIMS, cut.cut)
        assertEquals(2f, cut.wakeStrength, 1e-4f)
    }

    private fun sqrt(x: Float): Float = kotlin.math.sqrt(x.toDouble()).toFloat()
}
