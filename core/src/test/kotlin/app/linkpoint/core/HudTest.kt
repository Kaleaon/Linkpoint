package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.HudExtents
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPickPrim
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * HUD support (Lumiya parity): the attachment-point decode of the ObjectUpdate
 * State byte, the linkset extents + screen fit, the touch conversion, the ray
 * pick, and the ObjectGrab/ObjectDeGrab wire layout.
 */
class HudTest {
    private val agent = UUID.fromString("0a0a0a0a-0000-4000-8000-000000000001")
    private val session = UUID.fromString("0b0b0b0b-0000-4000-8000-000000000002")

    // --- Attachment points -------------------------------------------------

    @Test fun stateByteDecodesByNibbleSwap() {
        // Point 35 (Center, 0x23) travels as 0x32; point 32 (0x20) as 0x02.
        assertEquals(35, AttachmentPoint.fromState(0x32))
        assertEquals(32, AttachmentPoint.fromState(0x02))
        assertEquals(38, AttachmentPoint.fromState(0x62))
        assertEquals(0, AttachmentPoint.fromState(0x00))
        assertEquals(1, AttachmentPoint.fromState(0x10))
    }

    @Test fun hudPointsAreExactly31To38() {
        val hud = AttachmentPoint.ALL.filter { it.isHud }.map { it.id }.toSet()
        assertEquals((31..38).toSet(), hud)
        assertTrue(AttachmentPoint.isHud(AttachmentPoint.HUD_CENTER))
        assertTrue(!AttachmentPoint.isHud(30))
        assertTrue(!AttachmentPoint.isHud(0))
        assertNull(AttachmentPoint.of(0))
        assertEquals("Top Left", AttachmentPoint.of(34)?.name)
        assertEquals(0.5f, AttachmentPoint.of(34)!!.anchorY, 1e-6f)
        assertEquals(0.5f, AttachmentPoint.of(34)!!.anchorZ, 1e-6f)
        assertEquals(-0.5f, AttachmentPoint.of(38)!!.anchorY, 1e-6f)
    }

    // --- Extents + fit ------------------------------------------------------

    private fun prim(localId: Long, pos: Vec3, scale: Vec3, rot: Quat = Quat.IDENTITY) = HudPrimPlacement(SimObject(localId = localId, scale = scale, position = pos, rotation = rot), pos, rot)

    @Test fun extentsAccumulateOverTheLinkset() {
        // A 0.4 x 0.2 panel at the origin plus a 0.1 cube offset +0.3 in y (left).
        val e = HudLayout.extents(
            listOf(
                prim(1, Vec3.ZERO, Vec3(0.05f, 0.4f, 0.2f)),
                prim(2, Vec3(0f, 0.3f, 0f), Vec3(0.1f, 0.1f, 0.1f)),
            ),
        )!!
        assertEquals(-0.2f, e.min.y, 1e-6f)
        assertEquals(0.35f, e.max.y, 1e-6f)
        assertEquals(-0.1f, e.min.z, 1e-6f)
        assertEquals(0.1f, e.max.z, 1e-6f)
        assertEquals(0.55f, e.largest, 1e-6f)
        assertNull(HudLayout.extents(emptyList()))
    }

    @Test fun fitCentresTheHudAndScalesYAndZOnly() {
        val e = HudExtents(Vec3(0.02f, -0.2f, -0.1f), Vec3(0.06f, 0.35f, 0.1f))
        val m = HudLayout.fitMatrix(e, userScale = 1f, offsetH = 0f, offsetV = 0f)
        // The bounds centre lands at the view origin, the nearest face at depth 0.
        val centre = HudLayout.applyMatrix(m, Vec3(0.04f, e.centreY, e.centreZ))
        assertEquals(0f, centre.x, 1e-6f)
        assertEquals(0f, centre.y, 1e-6f)
        val nearest = HudLayout.applyMatrix(m, Vec3(e.min.x, e.centreY, e.centreZ))
        assertEquals(0f, nearest.z, 1e-6f)
        // The largest dimension (y, 0.55) spans exactly 1.0 view units at scale 1:
        // its far edge sits at +0.5, and min y (the SL-right edge) maps to +x.
        val top = HudLayout.applyMatrix(m, Vec3(0.04f, e.centreY, e.max.z))
        assertEquals((0.1f / 0.55f), top.y, 1e-5f)
        val left = HudLayout.applyMatrix(m, Vec3(0.04f, e.min.y, e.centreZ))
        assertEquals(0.5f, left.x, 1e-5f)
    }

    @Test fun fitCompressesThickStackedHudsIntoDisjointZSlabs() {
        val zStep = 0.02f
        val maxDepth = 0.015f
        val thick = HudExtents(Vec3(-0.25f, -0.2f, -0.1f), Vec3(0.75f, 0.2f, 0.1f))
        val backHud = HudLayout.fitMatrix(thick, userScale = 1f, offsetH = 0f, offsetV = 0f, zOffset = 0f, maxDepth = maxDepth)
        val frontHud = HudLayout.fitMatrix(thick, userScale = 1f, offsetH = 0f, offsetV = 0f, zOffset = zStep, maxDepth = maxDepth)

        val backNear = HudLayout.applyMatrix(backHud, Vec3(thick.min.x, thick.centreY, thick.centreZ))
        val backMid = HudLayout.applyMatrix(backHud, Vec3(0.25f, thick.centreY, thick.centreZ))
        val backFar = HudLayout.applyMatrix(backHud, Vec3(thick.max.x, thick.centreY, thick.centreZ))
        assertEquals(0f, backNear.z, 1e-6f)
        assertEquals(-0.0075f, backMid.z, 1e-6f)
        assertEquals(-maxDepth, backFar.z, 1e-6f)

        val frontNear = HudLayout.applyMatrix(frontHud, Vec3(thick.min.x, thick.centreY, thick.centreZ))
        val frontFar = HudLayout.applyMatrix(frontHud, Vec3(thick.max.x, thick.centreY, thick.centreZ))
        assertEquals(zStep, frontNear.z, 1e-6f)
        assertEquals(zStep - maxDepth, frontFar.z, 1e-6f)
        assertTrue(
            "Front HUD farthest face (${frontFar.z}) must stay strictly in front of back HUD nearest face (${backNear.z})",
            frontFar.z > backNear.z,
        )
        assertEquals(0.005f, frontFar.z - backNear.z, 1e-6f)

        // Thin prims (sizeX < maxDepth) and zero-depth quads keep unit X scale with no division by zero.
        val thin = HudExtents(Vec3(0.01f, -0.2f, -0.1f), Vec3(0.018f, 0.2f, 0.1f))
        val thinMat = HudLayout.fitMatrix(thin, userScale = 1f, offsetH = 0f, offsetV = 0f, zOffset = zStep, maxDepth = maxDepth)
        assertEquals(-1f, thinMat[2], 1e-6f)
        assertEquals(zStep, HudLayout.applyMatrix(thinMat, Vec3(thin.min.x, 0f, 0f)).z, 1e-6f)
        assertEquals(zStep - thin.sizeX, HudLayout.applyMatrix(thinMat, Vec3(thin.max.x, 0f, 0f)).z, 1e-6f)

        val flat = HudExtents(Vec3(0.05f, -0.2f, -0.1f), Vec3(0.05f, 0.2f, 0.1f))
        val flatMat = HudLayout.fitMatrix(flat, userScale = 1f, offsetH = 0f, offsetV = 0f, zOffset = zStep, maxDepth = maxDepth)
        assertEquals(-1f, flatMat[2], 1e-6f)
        assertEquals(zStep, HudLayout.applyMatrix(flatMat, Vec3(flat.min.x, 0f, 0f)).z, 1e-6f)
    }

    @Test fun fitMapsSlAxesToScreenAxes() {
        // Unit extents already centred: pure axis map at scale 1.
        val e = HudExtents(Vec3(0f, -0.5f, -0.5f), Vec3(0f, 0.5f, 0.5f))
        val m = HudLayout.fitMatrix(e, 1f, 0f, 0f)
        // SL +y is LEFT, so a point at +y appears at negative screen x; +z is up.
        val p = HudLayout.applyMatrix(m, Vec3(0f, 0.5f, 0.5f))
        assertEquals(-0.5f, p.x, 1e-6f)
        assertEquals(0.5f, p.y, 1e-6f)
        assertEquals(0f, p.z, 1e-6f)
        // User offsets move the HUD: offsetH feeds screen x through -y, offsetV feeds screen y through z.
        val m2 = HudLayout.fitMatrix(e, 1f, offsetH = 0.25f, offsetV = -0.5f)
        val q = HudLayout.applyMatrix(m2, Vec3(0f, e.centreY, e.centreZ))
        assertEquals(-0.25f, q.x, 1e-6f)
        assertEquals(-0.5f, q.y, 1e-6f)
    }

    @Test fun tinyHudIsLeftUnscaled() {
        val e = HudExtents(Vec3(0f, -0.0002f, -0.0002f), Vec3(0f, 0.0002f, 0.0002f))
        assertEquals(1f, HudLayout.fitScale(e, userScale = 2f), 0f)
        val big = HudExtents(Vec3(0f, -1f, -1f), Vec3(0f, 1f, 1f))
        assertEquals(0.75f, HudLayout.fitScale(big, userScale = 1.5f), 1e-6f)
    }

    // --- Touch conversion ---------------------------------------------------

    @Test fun touchPositionNormalizesHorizontalByWidthAndVerticalByHeight() {
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        // Portrait 400x800: viewport center (200, 400) reports the exact attach anchor.
        val portraitCenter = HudLayout.touchPosition(topLeft, 200f, 400f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(0f, portraitCenter.x, 1e-6f)
        assertEquals(0.5f, portraitCenter.y, 1e-6f)
        assertEquals(0.5f, portraitCenter.z, 1e-6f)
        // Top-left corner (0, 0) adds +0.5 on both axes, and bottom-right (400, 800) subtracts 0.5.
        val portraitTopLeft = HudLayout.touchPosition(topLeft, 0f, 0f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(1.0f, portraitTopLeft.y, 1e-6f)
        assertEquals(1.0f, portraitTopLeft.z, 1e-6f)
        val portraitBottom = HudLayout.touchPosition(topLeft, 200f, 800f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(0.5f, portraitBottom.y, 1e-6f)
        assertEquals(0.0f, portraitBottom.z, 1e-6f)

        // Landscape 1600x900: center (800, 450) reports anchor, and quarter-height (800, 225) adds +0.25 vertically.
        val bottomRight = AttachmentPoint.of(AttachmentPoint.HUD_BOTTOM_RIGHT)!!
        val landscapeCenter = HudLayout.touchPosition(bottomRight, 800f, 450f, viewportWidth = 1600f, viewportHeight = 900f)
        assertEquals(-0.5f, landscapeCenter.y, 1e-6f)
        assertEquals(-0.5f, landscapeCenter.z, 1e-6f)
        val landscapeUpper = HudLayout.touchPosition(bottomRight, 800f, 225f, viewportWidth = 1600f, viewportHeight = 900f)
        assertEquals(-0.5f, landscapeUpper.y, 1e-6f)
        assertEquals(-0.25f, landscapeUpper.z, 1e-6f)
    }

    @Test fun fitMatrixAndPickRayApplyAttachmentPointAnchorsOnPortraitAndLandscape() {
        val e = HudExtents(Vec3(-0.025f, -0.2f, -0.1f), Vec3(0.025f, 0.2f, 0.1f))
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        val topRight = AttachmentPoint.of(AttachmentPoint.HUD_TOP_RIGHT)!!

        // Landscape (aspect = 16/9): Top Left anchor sits at (-0.5 * aspect, +0.5), Top Right at (+0.5 * aspect, +0.5).
        val landscapeAspect = 16f / 9f
        val tlMatrix = HudLayout.fitMatrix(e, userScale = 0.5f, offsetH = 0.1f, offsetV = -0.05f, anchorY = topLeft.anchorY, anchorZ = topLeft.anchorZ, aspect = landscapeAspect)
        val tlCenterView = HudLayout.applyMatrix(tlMatrix, Vec3(e.min.x, e.centreY, e.centreZ))
        assertEquals(-0.1f - topLeft.anchorY * landscapeAspect, tlCenterView.x, 1e-5f)
        assertEquals(-0.05f + topLeft.anchorZ, tlCenterView.y, 1e-5f)

        // Pick ray at the projected NDC of the anchored centre must invert back to (centreY, centreZ).
        val ndcX = tlCenterView.x / landscapeAspect
        val ndcY = tlCenterView.y
        val (rayOrigin, rayDir) = HudLayout.pickRay(ndcX, ndcY, landscapeAspect, e, 0.5f, 0.1f, -0.05f, topLeft.anchorY, topLeft.anchorZ)
        assertEquals(1f, rayDir.x, 0f)
        assertEquals(e.centreY, rayOrigin.y, 1e-5f)
        assertEquals(e.centreZ, rayOrigin.z, 1e-5f)

        // Portrait (aspect = 0.5): Top Right anchor sits on the right (+0.25 viewX, +0.5 viewY).
        val portraitAspect = 0.5f
        val trMatrix = HudLayout.fitMatrix(e, userScale = 0.6f, offsetH = 0f, offsetV = 0f, anchorY = topRight.anchorY, anchorZ = topRight.anchorZ, aspect = portraitAspect)
        val trCenterView = HudLayout.applyMatrix(trMatrix, Vec3(e.min.x, e.centreY, e.centreZ))
        assertEquals(0.25f, trCenterView.x, 1e-5f)
        assertEquals(0.5f, trCenterView.y, 1e-5f)
        val (pOrigin, _) = HudLayout.pickRay(trCenterView.x / portraitAspect, trCenterView.y, portraitAspect, e, 0.6f, 0f, 0f, topRight.anchorY, topRight.anchorZ)
        assertEquals(e.centreY, pOrigin.y, 1e-5f)
        assertEquals(e.centreZ, pOrigin.z, 1e-5f)
    }

    @Test fun stackedThickHudsOccupyDisjointZSlabsAndPreserveIntraHudOrder() {
        // Two 0.5m-thick HUDs placed at consecutive LAYER_Z_STEP layers.
        val thickHud = HudExtents(Vec3(-0.25f, -0.3f, -0.2f), Vec3(0.25f, 0.3f, 0.2f))
        val backMatrix = HudLayout.fitMatrix(
            extents = thickHud,
            userScale = 1f,
            offsetH = 0f,
            offsetV = 0f,
            zOffset = 0f * HudLayout.LAYER_Z_STEP,
            maxDepth = HudLayout.LAYER_Z_SLAB,
        )
        val frontMatrix = HudLayout.fitMatrix(
            extents = thickHud,
            userScale = 1f,
            offsetH = 0f,
            offsetV = 0f,
            zOffset = 1f * HudLayout.LAYER_Z_STEP,
            maxDepth = HudLayout.LAYER_Z_SLAB,
        )

        val backNearestZ = HudLayout.applyMatrix(backMatrix, Vec3(thickHud.min.x, 0f, 0f)).z
        val backFarthestZ = HudLayout.applyMatrix(backMatrix, Vec3(thickHud.max.x, 0f, 0f)).z
        val frontNearestZ = HudLayout.applyMatrix(frontMatrix, Vec3(thickHud.min.x, 0f, 0f)).z
        val frontFarthestZ = HudLayout.applyMatrix(frontMatrix, Vec3(thickHud.max.x, 0f, 0f)).z

        // Intra-HUD ordering: nearest prim (min.x) is strictly in front of backing panel (max.x).
        assertTrue("Intra-HUD front must sit in front of back", backNearestZ > backFarthestZ)
        assertTrue("Intra-HUD front must sit in front of back", frontNearestZ > frontFarthestZ)
        // Inter-HUD disjointness: every prim of layer 1 sits strictly in front of every prim of layer 0.
        assertTrue(
            "Layer 1 farthest Z ($frontFarthestZ) must sit strictly in front of layer 0 nearest Z ($backNearestZ)",
            frontFarthestZ > backNearestZ,
        )
        assertEquals(HudLayout.LAYER_Z_SLAB, backNearestZ - backFarthestZ, 1e-6f)
        assertEquals(HudLayout.LAYER_Z_SLAB, frontNearestZ - frontFarthestZ, 1e-6f)

        // Up to 20 simultaneously visible HUDs stay well inside both Filament [-8.0, 1.9] and GLES [-10, 10].
        val topLayerMatrix = HudLayout.fitMatrix(
            extents = thickHud,
            userScale = 1f,
            offsetH = 0f,
            offsetV = 0f,
            zOffset = 19f * HudLayout.LAYER_Z_STEP,
            maxDepth = HudLayout.LAYER_Z_SLAB,
        )
        val minZ = backFarthestZ
        val maxZ = HudLayout.applyMatrix(topLayerMatrix, Vec3(thickHud.min.x, 0f, 0f)).z
        assertTrue("Min Z ($minZ) must stay inside Filament far plane (-8.0)", minZ > -8.0f)
        assertTrue("Max Z ($maxZ) must stay inside Filament near plane (+1.9)", maxZ < 1.9f)
        assertTrue("Stacked Z range [$minZ, $maxZ] must stay inside GLES [-10, 10]", minZ > -10f && maxZ < 10f)
    }

    @Test fun scalingWithNonZeroOffsetsKeepsCenterFixedAndPickRayInvertsAcrossExtents() {
        val compactHud = HudExtents(Vec3(-0.01f, -0.025f, -0.025f), Vec3(0.01f, 0.025f, 0.025f))
        val largeHud = HudExtents(Vec3(-0.25f, -1.0f, -0.6f), Vec3(0.25f, 1.0f, 0.6f))
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        val aspect = 16f / 9f
        val offsetH = 0.35f
        val offsetV = -0.22f

        for (extents in listOf(compactHud, largeHud)) {
            val smallScaleMat = HudLayout.fitMatrix(
                extents = extents,
                userScale = 0.5f,
                offsetH = offsetH,
                offsetV = offsetV,
                anchorY = topLeft.anchorY,
                anchorZ = topLeft.anchorZ,
                aspect = aspect,
            )
            val largeScaleMat = HudLayout.fitMatrix(
                extents = extents,
                userScale = 2.0f,
                offsetH = offsetH,
                offsetV = offsetV,
                anchorY = topLeft.anchorY,
                anchorZ = topLeft.anchorZ,
                aspect = aspect,
            )
            val centerAtSmall = HudLayout.applyMatrix(smallScaleMat, Vec3(extents.min.x, extents.centreY, extents.centreZ))
            val centerAtLarge = HudLayout.applyMatrix(largeScaleMat, Vec3(extents.min.x, extents.centreY, extents.centreZ))
            assertEquals("Center X must not drift when userScale changes", centerAtSmall.x, centerAtLarge.x, 1e-6f)
            assertEquals("Center Y must not drift when userScale changes", centerAtSmall.y, centerAtLarge.y, 1e-6f)

            // Verify pickRay analytically inverts fitMatrix at off-center HUD points for multiple scales.
            val samplePoint = Vec3(extents.min.x, extents.min.y + extents.sizeY * 0.25f, extents.min.z + extents.sizeZ * 0.75f)
            for (scale in floatArrayOf(0.5f, 1.0f, 2.0f)) {
                val mat = HudLayout.fitMatrix(
                    extents = extents,
                    userScale = scale,
                    offsetH = offsetH,
                    offsetV = offsetV,
                    anchorY = topLeft.anchorY,
                    anchorZ = topLeft.anchorZ,
                    aspect = aspect,
                )
                val projected = HudLayout.applyMatrix(mat, samplePoint)
                val (rayOrigin, _) = HudLayout.pickRay(
                    ndcX = projected.x / aspect,
                    ndcY = projected.y,
                    aspect = aspect,
                    extents = extents,
                    userScale = scale,
                    offsetH = offsetH,
                    offsetV = offsetV,
                    anchorY = topLeft.anchorY,
                    anchorZ = topLeft.anchorZ,
                )
                assertEquals(samplePoint.y, rayOrigin.y, 1e-5f)
                assertEquals(samplePoint.z, rayOrigin.z, 1e-5f)
            }
        }
    }

    // --- Picking --------------------------------------------------------------

    /** A unit box face on the +z... the front face (x = -0.5 in unit space faces the viewer after the axis map). */
    private fun frontFace(): MeshFace {
        // Two triangles covering the x=-0.5 plane, u along y, v along z.
        val positions = floatArrayOf(
            -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f,
            -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, -0.5f, 0.5f,
        )
        val uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f)
        val normals = FloatArray(18) { if (it % 3 == 0) -1f else 0f }
        return MeshFace(0, positions, normals, uvs, intArrayOf(0, 1, 2, 3, 4, 5))
    }

    @Test fun pickRayInvertsTheFit() {
        // Panel 0.4 wide (y), 0.2 high (z) at the origin: NDC (0,0) is its centre.
        val e = HudExtents(Vec3(-0.025f, -0.2f, -0.1f), Vec3(0.025f, 0.2f, 0.1f))
        val (origin, dir) = HudLayout.pickRay(0f, 0f, aspect = 2f, e, 1f, 0f, 0f)
        assertEquals(1f, dir.x, 0f)
        assertEquals(e.min.x - 1f, origin.x, 1e-6f)
        assertEquals(0f, origin.y, 1e-5f)
        assertEquals(0f, origin.z, 1e-5f)
        // NDC x = +0.5 at aspect 2 is view x = 1.0; inverting the fit gives SL y = -1.0 / 2.5.
        val (o2, _) = HudLayout.pickRay(0.5f, 0f, 2f, e, 1f, 0f, 0f)
        assertEquals(-0.4f, o2.y, 1e-5f)
    }

    @Test fun pickHitsTheFrontFaceWithInterpolatedUv() {
        val placement = HudPrimPlacement(
            SimObject(localId = 7, scale = Vec3(0.05f, 0.4f, 0.2f)),
            Vec3.ZERO,
            Quat.IDENTITY,
        )
        val prim = HudPickPrim(7, placement, Vec3(0.05f, 0.4f, 0.2f), listOf(frontFace()))
        val e = HudExtents(Vec3(-0.025f, -0.2f, -0.1f), Vec3(0.025f, 0.2f, 0.1f))
        val (origin, dir) = HudLayout.pickRay(0f, 0f, 2f, e, 1f, 0f, 0f)
        val hit = HudLayout.pick(origin, dir, listOf(prim))
        assertNotNull(hit)
        assertEquals(7L, hit!!.localId)
        assertEquals(0, hit.faceIndex)
        assertEquals(-0.025f, hit.position.x, 1e-5f)
        assertEquals(0.5f, hit.uv.x, 1e-5f)
        assertEquals(0.5f, hit.uv.y, 1e-5f)
        // A tap off the panel (above it) misses.
        val (o2, d2) = HudLayout.pickRay(0f, 0.9f, 2f, e, 1f, 0f, 0f)
        assertNull(HudLayout.pick(o2, d2, listOf(prim)))
    }

    // --- Wire -----------------------------------------------------------------

    @Test fun objectGrabCarriesOneSurfaceInfoBlock() {
        val out = Messages.objectGrab(agent, session, 4242, 3, Vec3(0f, 0.25f, -0.5f), Vec3(0.1f, 0.2f, 0f), Vec3(0.3f, 0.4f, 0f))
        assertEquals(Msg.ObjectGrab, out.id)
        assertTrue(out.reliable)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertEquals(4242L, r.u32())
        r.vec3() // grab offset
        assertEquals(1, r.u8())
        assertEquals(3, r.s32())
        val pos = r.vec3()
        assertEquals(0.25f, pos[1], 1e-6f)
        assertEquals(-0.5f, pos[2], 1e-6f)
        val uv = r.vec3()
        assertEquals(0.1f, uv[0], 1e-6f)
        assertEquals(0.2f, uv[1], 1e-6f)
        val st = r.vec3()
        assertEquals(0.3f, st[0], 1e-6f)
        assertEquals(0.4f, st[1], 1e-6f)
        r.vec3()
        r.vec3() // normal, binormal
    }

    @Test fun objectDeGrabMirrorsTheGrabWithoutTheOffset() {
        val out = Messages.objectDeGrab(agent, session, 99, 0, Vec3(0f, 0f, 0f), Vec3(0f, 0f, 0f), Vec3(0f, 0f, 0f))
        assertEquals(Msg.ObjectDeGrab, out.id)
        val r = WireReader(out.body)
        r.uuid()
        r.uuid()
        assertEquals(99L, r.u32())
        assertEquals(1, r.u8()) // SurfaceInfo count follows the local id directly
    }

    @Test fun objectGrabUpdateEncodesObjectDataAndSurfaceInfo() {
        val objId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val out = Messages.objectGrabUpdate(
            agentId = agent,
            sessionId = session,
            objectId = objId,
            faceIndex = 2,
            position = Vec3(0f, 0.15f, -0.35f),
            uv = Vec3(0.4f, 0.6f, 0f),
            st = Vec3(0.8f, 0.2f, 0f),
            timeSinceLastMs = 64L,
        )
        assertEquals(Msg.ObjectGrabUpdate, out.id)
        assertTrue(out.reliable)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertEquals(objId, r.uuid())
        r.vec3() // GrabOffsetInitial
        val grabPos = r.vec3()
        assertEquals(0.15f, grabPos[1], 1e-6f)
        assertEquals(-0.35f, grabPos[2], 1e-6f)
        assertEquals(64L, r.u32())
        assertEquals(1, r.u8())
        assertEquals(2, r.s32())
        val pos = r.vec3()
        assertEquals(0.15f, pos[1], 1e-6f)
        assertEquals(-0.35f, pos[2], 1e-6f)
        val uv = r.vec3()
        assertEquals(0.4f, uv[0], 1e-6f)
        assertEquals(0.6f, uv[1], 1e-6f)
        val st = r.vec3()
        assertEquals(0.8f, st[0], 1e-6f)
        assertEquals(0.2f, st[1], 1e-6f)
        r.vec3()
        r.vec3()
    }

    @Test fun objectDetachEncodesLocalIds() {
        val out = Messages.objectDetach(agent, session, listOf(501L, 502L))
        assertEquals(Msg.ObjectDetach, out.id)
        assertTrue(out.reliable)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertEquals(2, r.u8())
        assertEquals(501L, r.u32())
        assertEquals(502L, r.u32())
    }

    @Test fun viewerSessionDragGrabSendsGrabThrottledUpdatesAndDeGrabIncludingCancel() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Test Resident", "pw", deviceId = "hud-grab-test"),
                )
                s.connect(login)
                val pillar = s.scene.awaitObject(2L)
                val basePos = Vec3(0f, 0.2f, 0.3f)
                assertTrue(s.beginTouchObject(pillar.localId, 0, basePos, Vec3(0.2f, 0.3f, 0f), Vec3(0.2f, 0.3f, 0f), nowMs = 1000L))
                // Within 50ms throttle window -> suppressed.
                assertFalse(s.updateTouchObject(pillar.localId, 0, Vec3(0f, 0.25f, 0.35f), Vec3(0.25f, 0.35f, 0f), Vec3(0.25f, 0.35f, 0f), nowMs = 1020L))
                // At 55ms -> sent.
                assertTrue(s.updateTouchObject(pillar.localId, 0, Vec3(0f, 0.3f, 0.4f), Vec3(0.3f, 0.4f, 0f), Vec3(0.3f, 0.4f, 0f), nowMs = 1055L))
                // Gesture release / cancel -> ObjectDeGrab sent.
                assertTrue(s.endTouchObject(pillar.localId, 0, Vec3(0f, 0.3f, 0.4f), Vec3(0.3f, 0.4f, 0f), Vec3(0.3f, 0.4f, 0f)))

                val touches = grid.awaitState(what = "ObjectGrab, ObjectGrabUpdate, ObjectDeGrab") {
                    it.touchesReceived.takeIf { t -> t.size >= 3 }
                }
                assertFalse(touches[0].isUpdate)
                assertFalse(touches[0].isDeGrab)
                assertEquals(2L, touches[0].localId)
                assertTrue(touches[1].isUpdate)
                assertEquals(pillar.fullId, touches[1].objectId)
                assertEquals(55L, touches[1].timeSinceLastMs)
                assertEquals(0.3f, touches[1].uv.x, 1e-5f)
                assertTrue(touches[2].isDeGrab)
                assertEquals(2L, touches[2].localId)
            } finally {
                s.logout()
                scope.cancel()
            }
        }
    }

    @Test fun viewerSessionDetachWornObjectRespectsRlvaAndSendsObjectDetach() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Test Resident", "pw", deviceId = "hud-detach-test"),
                )
                s.connect(login)
                val _ = s.scene.awaitObject(2L)
                // Allowed when no RLVa detach restriction is active.
                assertTrue(s.detachWornObject(777L, "Top Right"))
                val detached = grid.awaitState(what = "ObjectDetach packet") {
                    it.detachedObjectsReceived.takeIf { d -> 777L in d }
                }
                assertTrue(777L in detached)

                // Blocked when RLVa sets @detach=n.
                s.rlva.enabled = true
                s.rlva.processCommand(UUID.randomUUID(), "HUD Lock", "@detach=n")
                assertFalse(s.detachWornObject(778L, "Top Left"))
                assertFalse(778L in grid.detachedObjectsReceived)
            } finally {
                s.logout()
                scope.cancel()
            }
        }
    }
}
