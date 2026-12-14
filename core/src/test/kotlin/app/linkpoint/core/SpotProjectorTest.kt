package app.linkpoint.core

import app.linkpoint.core.scene.FilamentLightSpec
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.ProjectedTc
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SpotProjector
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.ambientRadialFalloff
import app.linkpoint.core.scene.diffuseEdgeFade
import app.linkpoint.core.scene.focusLodFor
import app.linkpoint.core.scene.insideCone
import app.linkpoint.core.scene.projectToTc
import app.linkpoint.core.scene.projectorLod
import app.linkpoint.core.scene.projectorOrigin
import app.linkpoint.core.scene.projectorRange
import app.linkpoint.core.scene.resolveSpotProjector
import java.util.UUID
import kotlin.math.PI
import org.junit.Assert.*
import org.junit.Test

/**
 * Hand-computed vectors for the spot projector (design §6, E-3), derived
 * from the viewer's `setupSpotLight` frustum math and the deferredUtil
 * helpers — not from the trunk's own code, so a wrong resolver fails.
 */
class SpotProjectorTest {

    private val texId = UUID(0x1234L, 0x5678L)

    // 90° about Y: (0, sin45°, 0, cos45°); maps (0,0,−1) → (−1,0,0).
    private val rotY90 = Quat(0f, 0.70710678f, 0f, 0.70710678f)

    private fun projector(
        origin: Vec3 = Vec3(0f, 0f, -1f),
        axis: Vec3 = Vec3(0f, 0f, -1f),
        right: Vec3 = Vec3(1f, 0f, 0f),
        up: Vec3 = Vec3(0f, 1f, 0f),
        tanHalfFov: Float = 1f,
        aspect: Float = 1f,
        near: Float = 2f,
        far: Float = 11f,
        range: Float = 9f,
        size: Float = 15f,
        center: Vec3 = Vec3(0f, 0f, 0f),
    ) = SpotProjector(
        localId = 1L,
        texture = texId,
        origin = origin,
        axis = axis,
        right = right,
        up = up,
        tanHalfFov = tanHalfFov,
        aspect = aspect,
        near = near,
        far = far,
        range = range,
        focus = 2f,
        ambiance = 0.25f,
        projLod = 8f,
        colorR = 0.5f, colorG = 0.5f, colorB = 0.5f,
        falloff = 0.375f,
        size = size,
        center = center,
    )

    private fun assertVec(expected: Vec3, actual: Vec3, delta: Float = 1e-5f) {
        assertEquals(expected.x, actual.x, delta)
        assertEquals(expected.y, actual.y, delta)
        assertEquals(expected.z, actual.z, delta)
    }

    // ---- origin ----

    @Test fun `origin identity case`() {
        // at = (0,0,−3), np = (0,0,−3), dist = (4/2)/tan(π/4) = 2,
        // origin = np − axis·dist = (0,0,−3) − (0,0,−1)·2 = (0,0,−1).
        val o = projectorOrigin(Vec3(0f, 0f, 0f), Quat.IDENTITY, Vec3(2f, 4f, 6f), (PI / 2).toFloat())
        assertVec(Vec3(0f, 0f, -1f), o)
    }

    @Test fun `origin narrow fov`() {
        // fov π/3, scaleY 2: dist = 1/tan(π/6) = √3 ≈ 1.7320508;
        // at = (0,0,−1), np = (0,0,−1), origin = (0,0,−1) + (0,0,√3).
        val o = projectorOrigin(Vec3(0f, 0f, 0f), Quat.IDENTITY, Vec3(2f, 2f, 2f), (PI / 3).toFloat())
        assertEquals(0.7320508f, o.z, 1e-6f)
        assertEquals(0f, o.x, 1e-6f)
        assertEquals(0f, o.y, 1e-6f)
    }

    @Test fun `origin rotated 90 about Y`() {
        // at = rotate((0,0,−3)) = (−3,0,0); np = (−3,0,0); dist = 2;
        // origin = (−3,0,0) − (−1,0,0)·2 = (−1,0,0).
        val o = projectorOrigin(Vec3(0f, 0f, 0f), rotY90, Vec3(2f, 4f, 6f), (PI / 2).toFloat())
        assertVec(Vec3(-1f, 0f, 0f), o)
    }

    // ---- range ----

    @Test fun `range is radius x1_5 minus scaleZ`() {
        // s = 15, near = 2, far = 11, range = 9.
        assertEquals(9f, projectorRange(10f, 6f), 1e-6f)
    }

    @Test fun `range clamps degenerate far below near`() {
        assertEquals(1e-3f, projectorRange(10f, 20f), 1e-6f)
        assertEquals(1e-3f, projectorRange(0f, 6f), 1e-6f)
    }

    // ---- projection ----

    @Test fun `on-axis point projects to centre`() {
        val tc = projectToTc(projector(), Vec3(0f, 0f, -5f))
        assertFalse(tc.clipped)
        assertEquals(0.5f, tc.u, 1e-6f)
        assertEquals(0.5f, tc.v, 1e-6f)
        assertTrue(insideCone(tc))
    }

    @Test fun `off-axis point projects to u 0_75`() {
        // rel = (2,0,−4), z = 4: u = 0.5 + 0.5·(2/4) = 0.75.
        val tc = projectToTc(projector(), Vec3(2f, 0f, -5f))
        assertFalse(tc.clipped)
        assertEquals(0.75f, tc.u, 1e-6f)
        assertEquals(0.5f, tc.v, 1e-6f)
        assertTrue(insideCone(tc))
    }

    @Test fun `aspect widens u`() {
        // aspect 0.5 (scale.x/scale.y = 2/4): u = 0.5 + 0.5·(2/(4·0.5)) = 1.0 — on the edge.
        val tc = projectToTc(projector(aspect = 0.5f), Vec3(2f, 0f, -5f))
        assertFalse(tc.clipped)
        assertEquals(1f, tc.u, 1e-6f)
        assertFalse(insideCone(tc))
    }

    @Test fun `point behind near plane is clipped`() {
        // The light center itself sits behind the projector apex.
        val tc = projectToTc(projector(), Vec3(0f, 0f, 0f))
        assertTrue(tc.clipped)
        assertFalse(insideCone(tc))
    }

    @Test fun `point beyond size is clipped`() {
        assertTrue(projectToTc(projector(), Vec3(0f, 0f, -16f)).clipped)
        // Exactly at size is clipped too (viewer: dist >= size).
        assertTrue(projectToTc(projector(), Vec3(0f, 0f, -15f)).clipped)
    }

    @Test fun `cone test is strict on 0 and 1`() {
        assertFalse(insideCone(ProjectedTc(0f, 0.5f, false)))
        assertFalse(insideCone(ProjectedTc(1f, 0.5f, false)))
        assertFalse(insideCone(ProjectedTc(0.5f, 0f, false)))
        assertFalse(insideCone(ProjectedTc(0.5f, 1f, false)))
        assertTrue(insideCone(ProjectedTc(0.999f, 0.001f, false)))
        assertFalse(insideCone(ProjectedTc(0.5f, 0.5f, true)))
    }

    // ---- focus ramp ----

    @Test fun `focus lod is 0 at focus and projLod at focus plus range`() {
        assertEquals(0f, focusLodFor(2f, 2f, 9f, 8f), 1e-6f)
        assertEquals(8f, focusLodFor(11f, 2f, 9f, 8f), 1e-6f)
        assertEquals(4f, focusLodFor(6.5f, 2f, 9f, 8f), 1e-6f)
        assertEquals(0f, focusLodFor(0f, 2f, 9f, 8f), 1e-6f)
        assertEquals(8f, focusLodFor(99f, 2f, 9f, 8f), 1e-6f)
    }

    @Test fun `focus lod degenerate range takes the limit`() {
        assertEquals(8f, focusLodFor(5f, 2f, 0f, 8f), 1e-6f)
        assertEquals(0f, focusLodFor(1f, 2f, 0f, 8f), 1e-6f)
    }

    // ---- edge fade / radial falloff ----

    @Test fun `diffuse edge fade`() {
        assertEquals(1f, diffuseEdgeFade(0.5f, 0.5f, 8f, 8f), 1e-6f)
        assertEquals(1f, diffuseEdgeFade(0.5f, 0.5f, 0f, 8f), 1e-6f)
        assertEquals(0.2f, diffuseEdgeFade(0.05f, 0.5f, 8f, 8f), 1e-6f)
        assertEquals(0f, diffuseEdgeFade(0f, 0.5f, 8f, 8f), 1e-6f)
        assertEquals(1f, diffuseEdgeFade(0.05f, 0.5f, 8f, 0f), 1e-6f)
        // det saturates at 1 once lod >= projLod/2: lod 4 → edge 0.25, d 0.05 → 0.2.
        assertEquals(0.2f, diffuseEdgeFade(0.05f, 0.5f, 4f, 8f), 1e-6f)
        // Quarter lod: det 0.5, edge 0.125, d 0.05 → 0.4.
        assertEquals(0.4f, diffuseEdgeFade(0.05f, 0.5f, 2f, 8f), 1e-6f)
    }

    @Test fun `ambient radial falloff`() {
        assertEquals(1f, ambientRadialFalloff(0.5f, 0.5f), 1e-6f)
        assertEquals(0f, ambientRadialFalloff(0.5f, 1f), 1e-6f)
        assertEquals(0f, ambientRadialFalloff(0f, 0f), 1e-6f)
        assertEquals(0.75f, ambientRadialFalloff(0.75f, 0.5f), 1e-6f)
    }

    // ---- lod from width ----

    @Test fun `projector lod is log2 of width`() {
        assertEquals(8f, projectorLod(256), 1e-6f)
        assertEquals(10f, projectorLod(1024), 1e-6f)
        assertEquals(0f, projectorLod(1), 1e-6f)
        assertEquals(0f, projectorLod(0), 1e-6f)
    }

    // ---- resolve ----

    private fun spotSpec() = FilamentLightSpec(
        localId = 7L,
        isSpot = true,
        position = Vec3(0f, 0f, 0f),
        direction = Vec3(0f, 0f, -1f),
        colorR = 1f, colorG = 1f, colorB = 1f,
        intensityCandela = 10f,
        falloff = 15f,
        radius = 10f,
        spotInner = 0.785f, spotOuter = 0.785f,
        projectionTexture = texId,
        colorA = 0.5f,
        lightFalloff = 0.375f,
    )

    private fun image() = LightImageParams(texId, (PI / 2).toFloat(), 2f, 0.25f)

    @Test fun `resolve identity spot`() {
        val p = resolveSpotProjector(spotSpec(), image(), Quat.IDENTITY, Vec3(2f, 4f, 6f), 256)
        assertNotNull(p)
        p!!
        assertEquals(7L, p.localId)
        assertEquals(texId, p.texture)
        assertVec(Vec3(0f, 0f, -1f), p.origin)
        assertVec(Vec3(0f, 0f, -1f), p.axis)
        assertVec(Vec3(1f, 0f, 0f), p.right)
        assertVec(Vec3(0f, 1f, 0f), p.up)
        assertEquals(1f, p.tanHalfFov, 1e-6f)
        assertEquals(0.5f, p.aspect, 1e-6f)
        assertEquals(2f, p.near, 1e-6f)
        assertEquals(11f, p.far, 1e-6f)
        assertEquals(9f, p.range, 1e-6f)
        assertEquals(2f, p.focus, 1e-6f)
        assertEquals(0.25f, p.ambiance, 1e-6f)
        assertEquals(8f, p.projLod, 1e-6f)
        assertEquals(0.5f, p.colorR, 1e-6f)
        assertEquals(0.5f, p.colorG, 1e-6f)
        assertEquals(0.5f, p.colorB, 1e-6f)
        assertEquals(0.375f, p.falloff, 1e-6f)
        assertEquals(15f, p.size, 1e-6f)
        assertVec(Vec3(0f, 0f, 0f), p.center)
    }

    @Test fun `resolve rotated spot`() {
        val p = resolveSpotProjector(spotSpec(), image(), rotY90, Vec3(2f, 4f, 6f), 256)
        assertNotNull(p)
        p!!
        assertVec(Vec3(-1f, 0f, 0f), p.origin)
        assertVec(Vec3(-1f, 0f, 0f), p.axis)
        assertVec(Vec3(0f, 0f, -1f), p.right)
        assertVec(Vec3(0f, 1f, 0f), p.up)
    }

    @Test fun `resolve returns null without spot texture or width`() {
        assertNull(resolveSpotProjector(spotSpec().copy(isSpot = false), image(), Quat.IDENTITY, Vec3(2f, 4f, 6f), 256))
        assertNull(resolveSpotProjector(spotSpec().copy(projectionTexture = null), image(), Quat.IDENTITY, Vec3(2f, 4f, 6f), 256))
        assertNull(resolveSpotProjector(spotSpec(), image(), Quat.IDENTITY, Vec3(2f, 4f, 6f), null))
    }
}
