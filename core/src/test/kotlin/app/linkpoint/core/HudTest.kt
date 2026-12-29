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
import app.linkpoint.core.scene.FaceAppearance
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

    @Test fun fitPreservesNativeSlRootOriginAndScaleWithoutBoundsNormalization() {
        val e = HudExtents(Vec3(0.02f, -0.2f, -0.1f), Vec3(0.06f, 0.35f, 0.1f))
        val m = HudLayout.fitMatrix(e, userScale = 1f, offsetH = 0f, offsetV = 0f)
        // Native SL origin (0, 0) lands at the attachment anchor (0, 0), and nearest face at depth 0.
        val origin = HudLayout.applyMatrix(m, Vec3(0.04f, 0f, 0f))
        assertEquals(0f, origin.x, 1e-6f)
        assertEquals(0f, origin.y, 1e-6f)
        val nearest = HudLayout.applyMatrix(m, Vec3(e.min.x, 0f, 0f))
        assertEquals(0f, nearest.z, 1e-6f)
        // At userScale = 1f, 1.0 SL HUD meter = 2.0 view units (full ±1 vertical viewport).
        val top = HudLayout.applyMatrix(m, Vec3(0.04f, 0f, e.max.z))
        assertEquals(0.2f, top.y, 1e-5f)
        val rightEdge = HudLayout.applyMatrix(m, Vec3(0.04f, e.min.y, 0f))
        assertEquals(0.4f, rightEdge.x, 1e-5f)
        val leftEdge = HudLayout.applyMatrix(m, Vec3(0.04f, e.max.y, 0f))
        assertEquals(-0.7f, leftEdge.x, 1e-5f)
    }

    @Test fun scriptedLlSetPosAndLlSetScaleShiftAndResizeProjectedBoundsAndRayPicksProportionally() {
        val aspect = 16f / 9f
        // Full-size HUD panel at origin: 0.4m wide (y) x 0.2m tall (z).
        val fullPos = Vec3.ZERO
        val fullScale = Vec3(0.05f, 0.4f, 0.2f)
        val fullPlacement = HudPrimPlacement(
            SimObject(localId = 10, position = fullPos, scale = fullScale),
            fullPos,
            Quat.IDENTITY,
        )
        val fullExtents = HudLayout.extents(listOf(fullPlacement))!!
        val fullMat = HudLayout.fitMatrix(fullExtents, userScale = 1f, offsetH = 0f, offsetV = 0f, aspect = aspect)
        val fullTop = HudLayout.applyMatrix(fullMat, Vec3(0f, fullPos.y, fullPos.z + fullScale.z * 0.5f))
        val fullBottom = HudLayout.applyMatrix(fullMat, Vec3(0f, fullPos.y, fullPos.z - fullScale.z * 0.5f))
        val fullHeightView = fullTop.y - fullBottom.y
        assertEquals(0.4f, fullHeightView, 1e-5f)

        // Script calls llSetPos(<0, 0.25, -0.3>) and llSetScale(<0.05, 0.1, 0.05>) to minimize into corner.
        val minPos = Vec3(0f, 0.25f, -0.3f)
        val minScale = Vec3(0.05f, 0.1f, 0.05f)
        val minPlacement = HudPrimPlacement(
            SimObject(localId = 10, position = minPos, scale = minScale),
            minPos,
            Quat.IDENTITY,
        )
        val minExtents = HudLayout.extents(listOf(minPlacement))!!
        val minMat = HudLayout.fitMatrix(minExtents, userScale = 1f, offsetH = 0f, offsetV = 0f, aspect = aspect)

        // Projected center shifts proportionally by (-2 * Δy, +2 * Δz).
        val shiftedCenter = HudLayout.applyMatrix(minMat, minPos)
        assertEquals(-0.5f, shiftedCenter.x, 1e-5f)
        assertEquals(-0.6f, shiftedCenter.y, 1e-5f)

        // Projected height shrinks by 4x (0.2m -> 0.05m => 0.4 -> 0.1 view units).
        val minTop = HudLayout.applyMatrix(minMat, Vec3(0f, minPos.y, minPos.z + minScale.z * 0.5f))
        val minBottom = HudLayout.applyMatrix(minMat, Vec3(0f, minPos.y, minPos.z - minScale.z * 0.5f))
        assertEquals(fullHeightView * 0.25f, minTop.y - minBottom.y, 1e-5f)

        // Ray pick at the new minimized center hits; tapping the old center (0, 0) now misses.
        val minPickPrim = HudPickPrim(10, minPlacement, minScale, listOf(frontFace()))
        val (hitOrigin, hitDir) = HudLayout.pickRay(
            ndcX = shiftedCenter.x / aspect,
            ndcY = shiftedCenter.y,
            aspect = aspect,
            extents = minExtents,
            userScale = 1f,
            offsetH = 0f,
            offsetV = 0f,
        )
        val hit = HudLayout.pick(hitOrigin, hitDir, listOf(minPickPrim))
        assertNotNull("Expected ray at minimized HUD center to hit", hit)
        assertEquals(10L, hit!!.localId)

        val (oldOrigin, oldDir) = HudLayout.pickRay(
            ndcX = 0f,
            ndcY = 0f,
            aspect = aspect,
            extents = minExtents,
            userScale = 1f,
            offsetH = 0f,
            offsetV = 0f,
        )
        assertNull("Old HUD center must miss after llSetPos + llSetScale minimize", HudLayout.pick(oldOrigin, oldDir, listOf(minPickPrim)))
    }

    @Test fun extremeAndNonFiniteScriptedHudValuesClampSafelyWithoutNaN() {
        val extreme = listOf(
            prim(1, Vec3(Float.NaN, 1e9f, Float.POSITIVE_INFINITY), Vec3(Float.NEGATIVE_INFINITY, 1e8f, 0f)),
        )
        val ext = HudLayout.extents(extreme)!!
        assertTrue(ext.min.x.isFinite() && ext.min.y.isFinite() && ext.min.z.isFinite())
        assertTrue(ext.max.x.isFinite() && ext.max.y.isFinite() && ext.max.z.isFinite())

        val mat = HudLayout.fitMatrix(ext, userScale = 0f, offsetH = Float.NaN, offsetV = Float.POSITIVE_INFINITY, aspect = 0f)
        for (v in mat) {
            assertTrue("Matrix entry must be finite", v.isFinite())
        }
        val (origin, dir) = HudLayout.pickRay(
            ndcX = Float.NaN,
            ndcY = Float.NEGATIVE_INFINITY,
            aspect = Float.NaN,
            extents = ext,
            userScale = -5f,
            offsetH = Float.NaN,
            offsetV = Float.NaN,
        )
        assertTrue(origin.x.isFinite() && origin.y.isFinite() && origin.z.isFinite())
        assertTrue(dir.x.isFinite() && dir.y.isFinite() && dir.z.isFinite())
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
        // Unit extents already centred: native SL scale maps 0.5m to 1.0 view unit at userScale 1.
        val e = HudExtents(Vec3(0f, -0.5f, -0.5f), Vec3(0f, 0.5f, 0.5f))
        val m = HudLayout.fitMatrix(e, 1f, 0f, 0f)
        // SL +y is LEFT, so a point at +y appears at negative screen x; +z is up.
        val p = HudLayout.applyMatrix(m, Vec3(0f, 0.5f, 0.5f))
        assertEquals(-1.0f, p.x, 1e-6f)
        assertEquals(1.0f, p.y, 1e-6f)
        assertEquals(0f, p.z, 1e-6f)
        // User offsets move the HUD: offsetH feeds screen x through -y, offsetV feeds screen y through z.
        val m2 = HudLayout.fitMatrix(e, 1f, offsetH = 0.25f, offsetV = -0.5f)
        val q = HudLayout.applyMatrix(m2, Vec3(0f, 0f, 0f))
        assertEquals(-0.25f, q.x, 1e-6f)
        assertEquals(-0.5f, q.y, 1e-6f)
    }

    @Test fun nativeScaleDependsOnlyOnUserScaleAndClampsSafely() {
        val tiny = HudExtents(Vec3(0f, -0.0002f, -0.0002f), Vec3(0f, 0.0002f, 0.0002f))
        val big = HudExtents(Vec3(0f, -1f, -1f), Vec3(0f, 1f, 1f))
        assertEquals(4f, HudLayout.fitScale(tiny, userScale = 2f), 1e-6f)
        assertEquals(3f, HudLayout.fitScale(big, userScale = 1.5f), 1e-6f)
        assertEquals(HudLayout.MIN_USER_SCALE * HudLayout.NATIVE_HUD_SCALE, HudLayout.nativeScale(0f), 1e-6f)
        assertEquals(HudLayout.MAX_USER_SCALE * HudLayout.NATIVE_HUD_SCALE, HudLayout.nativeScale(100f), 1e-6f)
    }

    // --- Touch conversion ---------------------------------------------------

    @Test fun touchPositionNormalizesBothAxesByHeightAndMatchesPickRay() {
        val center = AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        val bottomRight = AttachmentPoint.of(AttachmentPoint.HUD_BOTTOM_RIGHT)!!

        // Portrait 400x800 (aspect = 0.5): HUD_CENTER origin is at (200, 400); left edge (0, 400) is 0.25 * h left.
        val portraitCenter = HudLayout.touchPosition(center, 200f, 400f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(0f, portraitCenter.x, 1e-6f)
        assertEquals(0f, portraitCenter.y, 1e-6f)
        assertEquals(0f, portraitCenter.z, 1e-6f)
        val portraitLeftEdge = HudLayout.touchPosition(center, 0f, 400f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(0.25f, portraitLeftEdge.y, 1e-6f)
        assertEquals(0f, portraitLeftEdge.z, 1e-6f)

        // HUD_TOP_LEFT anchor (0.5, 0.5) projects to view (-0.5, +1.0) -> pixel (0, 0) on 400x800 (aspect = 0.5).
        val portraitTopLeftAnchor = HudLayout.touchPosition(topLeft, 0f, 0f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(topLeft.anchorY * 0.5f, portraitTopLeftAnchor.y, 1e-6f)
        assertEquals(0.5f, portraitTopLeftAnchor.z, 1e-6f)
        // Pixel (100, 200) is 100px = 0.125*h right and 200px = 0.25*h below the Top Left anchor.
        val portraitTopLeftInset = HudLayout.touchPosition(topLeft, 100f, 200f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(0.125f, portraitTopLeftInset.y, 1e-6f)
        assertEquals(0.25f, portraitTopLeftInset.z, 1e-6f)
        // Under default transform, HUD_CENTER and HUD_TOP_LEFT agree on horizontal y at the same screen pixel.
        val portraitCenterAtInset = HudLayout.touchPosition(center, 100f, 200f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(portraitCenterAtInset.y, portraitTopLeftInset.y, 1e-6f)
        val portraitTopLeftAtLeftEdge = HudLayout.touchPosition(topLeft, 0f, 400f, viewportWidth = 400f, viewportHeight = 800f)
        assertEquals(portraitLeftEdge.y, portraitTopLeftAtLeftEdge.y, 1e-6f)

        // Landscape 1600x900 (aspect = 16/9): horizontal offset normalizes by viewportHeight (900), not width (1600).
        val landscapeAspect = 1600f / 900f
        val landscapeHalfHeightLeft = HudLayout.touchPosition(center, 350f, 450f, viewportWidth = 1600f, viewportHeight = 900f)
        assertEquals(0.5f, landscapeHalfHeightLeft.y, 1e-6f)
        assertEquals(0f, landscapeHalfHeightLeft.z, 1e-6f)
        val landscapeTopLeftHalfHeightLeft = HudLayout.touchPosition(topLeft, 350f, 450f, viewportWidth = 1600f, viewportHeight = 900f)
        assertEquals(landscapeHalfHeightLeft.y, landscapeTopLeftHalfHeightLeft.y, 1e-6f)
        // HUD_BOTTOM_RIGHT anchor (-0.5, -0.5) projects to pixel (1600, 900); quarter-height up is (1600, 675).
        val landscapeAnchor = HudLayout.touchPosition(bottomRight, 1600f, 900f, viewportWidth = 1600f, viewportHeight = 900f)
        assertEquals(bottomRight.anchorY * landscapeAspect, landscapeAnchor.y, 1e-6f)
        assertEquals(-0.5f, landscapeAnchor.z, 1e-6f)
        val landscapeUpper = HudLayout.touchPosition(bottomRight, 1600f, 675f, viewportWidth = 1600f, viewportHeight = 900f)
        assertEquals(bottomRight.anchorY * landscapeAspect, landscapeUpper.y, 1e-6f)
        assertEquals(-0.25f, landscapeUpper.z, 1e-6f)
    }

    @Test fun touchPositionIsInvariantUnderScalePanPaddingAndGuardsNonFiniteInputs() {
        val extents = HudExtents(Vec3(-0.025f, -0.25f, -0.2f), Vec3(0.025f, 0.25f, 0.2f))
        val sampleLocal = Vec3(extents.min.x, 0.18f, -0.12f)
        val userScale = 1.6f
        val offsetH = 0.22f
        val offsetV = -0.15f
        val paddingH = 0.1f
        val paddingTop = 0.08f
        val paddingBottom = 0.06f

        for (point in listOf(
            AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!,
            AttachmentPoint.of(AttachmentPoint.HUD_BOTTOM_RIGHT)!!,
            AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!,
        )) {
            for ((w, h) in listOf(400f to 800f, 1600f to 900f)) {
                val aspect = w / h
                val mat = HudLayout.fitMatrix(
                    extents = extents,
                    userScale = userScale,
                    offsetH = offsetH,
                    offsetV = offsetV,
                    anchorY = point.anchorY,
                    anchorZ = point.anchorZ,
                    aspect = aspect,
                    paddingH = paddingH,
                    paddingTop = paddingTop,
                    paddingBottom = paddingBottom,
                )
                val projected = HudLayout.applyMatrix(mat, sampleLocal)
                val ndcX = projected.x / aspect
                val ndcY = projected.y
                val touchX = (ndcX + 1f) * 0.5f * w
                val touchY = (1f - ndcY) * 0.5f * h

                val pos = HudLayout.touchPosition(
                    point = point,
                    touchX = touchX,
                    touchY = touchY,
                    viewportWidth = w,
                    viewportHeight = h,
                    userScale = userScale,
                    offsetH = offsetH,
                    offsetV = offsetV,
                    paddingH = paddingH,
                    paddingTop = paddingTop,
                    paddingBottom = paddingBottom,
                )
                val (rayOrigin, _) = HudLayout.pickRay(
                    ndcX = ndcX,
                    ndcY = ndcY,
                    aspect = aspect,
                    extents = extents,
                    userScale = userScale,
                    offsetH = offsetH,
                    offsetV = offsetV,
                    anchorY = point.anchorY,
                    anchorZ = point.anchorZ,
                    paddingH = paddingH,
                    paddingTop = paddingTop,
                    paddingBottom = paddingBottom,
                )
                assertEquals(0f, pos.x, 1e-6f)
                assertEquals(point.anchorY * aspect + sampleLocal.y, pos.y, 1e-5f)
                assertEquals(point.anchorZ + sampleLocal.z, pos.z, 1e-5f)
                assertEquals(point.anchorY * aspect + rayOrigin.y, pos.y, 1e-5f)
                assertEquals(point.anchorZ + rayOrigin.z, pos.z, 1e-5f)
            }
        }

        val guarded = HudLayout.touchPosition(
            point = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!,
            touchX = Float.NaN,
            touchY = Float.POSITIVE_INFINITY,
            viewportWidth = 0f,
            viewportHeight = -10f,
            userScale = Float.NaN,
            offsetH = Float.NEGATIVE_INFINITY,
            offsetV = Float.NaN,
            paddingH = Float.NaN,
            paddingTop = Float.POSITIVE_INFINITY,
            paddingBottom = -5f,
        )
        assertTrue(guarded.x.isFinite() && guarded.y.isFinite() && guarded.z.isFinite())

        val guardedAnchor = HudLayout.touchPosition(
            point = AttachmentPoint(
                id = 999,
                name = "NonFinite",
                isHud = true,
                anchorY = Float.NaN,
                anchorZ = Float.POSITIVE_INFINITY,
            ),
            touchX = 200f,
            touchY = 400f,
            viewportWidth = 400f,
            viewportHeight = 800f,
        )
        assertTrue(guardedAnchor.x.isFinite() && guardedAnchor.y.isFinite() && guardedAnchor.z.isFinite())
    }

    @Test fun fitMatrixAndPickRayApplyAttachmentPointAnchorsOnPortraitAndLandscape() {
        val e = HudExtents(Vec3(-0.025f, -0.2f, -0.1f), Vec3(0.025f, 0.2f, 0.1f))
        val allHudPoints = listOf(
            AttachmentPoint.HUD_CENTER_2,
            AttachmentPoint.HUD_TOP_RIGHT,
            AttachmentPoint.HUD_TOP,
            AttachmentPoint.HUD_TOP_LEFT,
            AttachmentPoint.HUD_CENTER,
            AttachmentPoint.HUD_BOTTOM_LEFT,
            AttachmentPoint.HUD_BOTTOM,
            AttachmentPoint.HUD_BOTTOM_RIGHT,
        ).map { AttachmentPoint.of(it)!! }

        // Landscape (aspect = 16/9): edge/corner anchors align with (±aspect, ±1.0) via NATIVE_HUD_SCALE.
        val landscapeAspect = 16f / 9f
        for (point in allHudPoints) {
            val matrix = HudLayout.fitMatrix(
                e,
                userScale = 0.5f,
                offsetH = 0.1f,
                offsetV = -0.05f,
                anchorY = point.anchorY,
                anchorZ = point.anchorZ,
                aspect = landscapeAspect,
            )
            val centerView = HudLayout.applyMatrix(matrix, Vec3(e.min.x, e.centreY, e.centreZ))
            assertEquals(
                "Landscape viewX mismatch for ${point.name}",
                -0.1f - point.anchorY * HudLayout.NATIVE_HUD_SCALE * landscapeAspect,
                centerView.x,
                1e-5f,
            )
            assertEquals(
                "Landscape viewY mismatch for ${point.name}",
                -0.05f + point.anchorZ * HudLayout.NATIVE_HUD_SCALE,
                centerView.y,
                1e-5f,
            )

            // Pick ray at the projected NDC of the anchored centre must invert back to (centreY, centreZ).
            val ndcX = centerView.x / landscapeAspect
            val ndcY = centerView.y
            val (rayOrigin, rayDir) = HudLayout.pickRay(
                ndcX,
                ndcY,
                landscapeAspect,
                e,
                0.5f,
                0.1f,
                -0.05f,
                point.anchorY,
                point.anchorZ,
            )
            assertEquals(1f, rayDir.x, 0f)
            assertEquals("Landscape pickRay y mismatch for ${point.name}", e.centreY, rayOrigin.y, 1e-5f)
            assertEquals("Landscape pickRay z mismatch for ${point.name}", e.centreZ, rayOrigin.z, 1e-5f)
        }

        // Portrait (aspect = 0.5): edge/corner anchors sit on (±0.5 viewX, ±1.0 viewY), centers at (0, 0).
        val portraitAspect = 0.5f
        for (point in allHudPoints) {
            val matrix = HudLayout.fitMatrix(
                e,
                userScale = 0.6f,
                offsetH = 0f,
                offsetV = 0f,
                anchorY = point.anchorY,
                anchorZ = point.anchorZ,
                aspect = portraitAspect,
            )
            val centerView = HudLayout.applyMatrix(matrix, Vec3(e.min.x, e.centreY, e.centreZ))
            assertEquals(
                "Portrait viewX mismatch for ${point.name}",
                -point.anchorY * HudLayout.NATIVE_HUD_SCALE * portraitAspect,
                centerView.x,
                1e-5f,
            )
            assertEquals(
                "Portrait viewY mismatch for ${point.name}",
                point.anchorZ * HudLayout.NATIVE_HUD_SCALE,
                centerView.y,
                1e-5f,
            )
            val (pOrigin, _) = HudLayout.pickRay(
                centerView.x / portraitAspect,
                centerView.y,
                portraitAspect,
                e,
                0.6f,
                0f,
                0f,
                point.anchorY,
                point.anchorZ,
            )
            assertEquals("Portrait pickRay y mismatch for ${point.name}", e.centreY, pOrigin.y, 1e-5f)
            assertEquals("Portrait pickRay z mismatch for ${point.name}", e.centreZ, pOrigin.z, 1e-5f)
        }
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
        // NDC x = +0.5 at aspect 2 is view x = 1.0; inverting native scale (2.0) gives SL y = -1.0 / 2.0.
        val (o2, _) = HudLayout.pickRay(0.5f, 0f, 2f, e, 1f, 0f, 0f)
        assertEquals(-0.5f, o2.y, 1e-5f)
    }

    @Test fun pickHitsTheFrontFaceWithInterpolatedUv() {
        val placement = HudPrimPlacement(
            SimObject(localId = 7, scale = Vec3(0.05f, 0.4f, 0.2f)),
            Vec3.ZERO,
            Quat.IDENTITY,
        )
        val appearance = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2f,
            repeatV = 3f,
            glow = 0f,
            offsetU = 0.25f,
            offsetV = -0.1f,
        )
        val prim = HudPickPrim(7, placement, Vec3(0.05f, 0.4f, 0.2f), listOf(frontFace()), listOf(appearance))
        val e = HudExtents(Vec3(-0.025f, -0.2f, -0.1f), Vec3(0.025f, 0.2f, 0.1f))
        val (origin, dir) = HudLayout.pickRay(0f, 0f, 2f, e, 1f, 0f, 0f)
        val hit = HudLayout.pick(origin, dir, listOf(prim))
        assertNotNull(hit)
        assertEquals(7L, hit!!.localId)
        assertEquals(0, hit.faceIndex)
        assertEquals(-0.025f, hit.position.x, 1e-5f)
        // Raw surface coordinates belong in st; TE-transformed coordinates belong in uv.
        assertEquals(0.5f, hit.st.x, 1e-5f)
        assertEquals(0.5f, hit.st.y, 1e-5f)
        val expectedUv = HudLayout.stCoords(hit.st.x, hit.st.y, appearance)
        assertEquals(expectedUv.x, hit.uv.x, 1e-5f)
        assertEquals(expectedUv.y, hit.uv.y, 1e-5f)
        assertEquals(-1f, hit.normal.x, 1e-5f)
        assertEquals(0f, hit.normal.y, 1e-5f)
        assertEquals(0f, hit.normal.z, 1e-5f)
        assertEquals(0f, hit.binormal.x, 1e-5f)
        assertEquals(0f, hit.binormal.y, 1e-5f)
        assertEquals(1f, hit.binormal.z, 1e-5f)
        // A tap off the panel (above it) misses.
        val (o2, d2) = HudLayout.pickRay(0f, 0.9f, 2f, e, 1f, 0f, 0f)
        assertNull(HudLayout.pick(o2, d2, listOf(prim)))
    }

    @Test fun pickComputesGeometricNormalAndOrthogonalBinormalWhenNormalsMissingAndUvsDegenerate() {
        val face = frontFace()
        val missingNormalsDegenerateUvFace = MeshFace(
            faceIndex = 0,
            positions = face.positions,
            normals = FloatArray(0),
            uvs = FloatArray(face.uvs.size) { 0.5f },
            indices = face.indices,
        )
        val placement = HudPrimPlacement(
            SimObject(localId = 8, scale = Vec3(0.05f, 0.4f, 0.2f)),
            Vec3.ZERO,
            Quat.IDENTITY,
        )
        val prim = HudPickPrim(8, placement, Vec3(0.05f, 0.4f, 0.2f), listOf(missingNormalsDegenerateUvFace))
        val e = HudExtents(Vec3(-0.025f, -0.2f, -0.1f), Vec3(0.025f, 0.2f, 0.1f))
        val (origin, dir) = HudLayout.pickRay(0f, 0f, 2f, e, 1f, 0f, 0f)
        val hit = HudLayout.pick(origin, dir, listOf(prim))!!
        assertEquals(1f, hit.normal.length(), 1e-5f)
        assertEquals(1f, hit.binormal.length(), 1e-5f)
        assertEquals(0f, hit.normal.dot(hit.binormal), 1e-5f)
    }

    // --- Wire -----------------------------------------------------------------

    @Test fun objectGrabCarriesOneSurfaceInfoBlock() {
        val normal = Vec3(-1f, 0f, 0f)
        val binormal = Vec3(0f, 0f, 1f)
        val out = Messages.objectGrab(
            agent,
            session,
            4242,
            3,
            Vec3(0f, 0.25f, -0.5f),
            Vec3(0.1f, 0.2f, 0f),
            Vec3(0.3f, 0.4f, 0f),
            normal,
            binormal,
        )
        assertEquals(Msg.ObjectGrab, out.id)
        assertTrue(out.reliable)
        // AgentData (32) + ObjectData (4 + 12 = 16) + count (1) + SurfaceInfo (64) = 113 bytes.
        assertEquals(113, out.body.size)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertEquals(4242L, r.u32())
        r.vec3() // grab offset
        assertEquals(1, r.u8())
        // Official SurfaceInfo order: UVCoord, STCoord, FaceIndex, Position, Normal, Binormal.
        val uv = r.vec3()
        assertEquals(0.1f, uv[0], 1e-6f)
        assertEquals(0.2f, uv[1], 1e-6f)
        assertEquals(0f, uv[2], 1e-6f)
        val st = r.vec3()
        assertEquals(0.3f, st[0], 1e-6f)
        assertEquals(0.4f, st[1], 1e-6f)
        assertEquals(0f, st[2], 1e-6f)
        assertEquals(3, r.s32())
        val pos = r.vec3()
        assertEquals(0f, pos[0], 1e-6f)
        assertEquals(0.25f, pos[1], 1e-6f)
        assertEquals(-0.5f, pos[2], 1e-6f)
        val n = r.vec3()
        assertEquals(-1f, n[0], 1e-6f)
        assertEquals(0f, n[1], 1e-6f)
        assertEquals(0f, n[2], 1e-6f)
        val b = r.vec3()
        assertEquals(0f, b[0], 1e-6f)
        assertEquals(0f, b[1], 1e-6f)
        assertEquals(1f, b[2], 1e-6f)
    }

    @Test fun objectDeGrabMirrorsTheGrabWithoutTheOffset() {
        val out = Messages.objectDeGrab(
            agent,
            session,
            99,
            4,
            Vec3(1f, 2f, 3f),
            Vec3(0.25f, 0.75f, 0f),
            Vec3(0.5f, 0.6f, 0f),
            Vec3(0f, 1f, 0f),
            Vec3(0f, 0f, 1f),
        )
        assertEquals(Msg.ObjectDeGrab, out.id)
        // AgentData (32) + ObjectData (4) + count (1) + SurfaceInfo (64) = 101 bytes.
        assertEquals(101, out.body.size)
        val r = WireReader(out.body)
        r.uuid()
        r.uuid()
        assertEquals(99L, r.u32())
        assertEquals(1, r.u8()) // SurfaceInfo count follows the local id directly
        val uv = r.vec3()
        assertEquals(0.25f, uv[0], 1e-6f)
        assertEquals(0.75f, uv[1], 1e-6f)
        val st = r.vec3()
        assertEquals(0.5f, st[0], 1e-6f)
        assertEquals(0.6f, st[1], 1e-6f)
        assertEquals(4, r.s32())
        val pos = r.vec3()
        assertEquals(1f, pos[0], 1e-6f)
        assertEquals(2f, pos[1], 1e-6f)
        assertEquals(3f, pos[2], 1e-6f)
        val n = r.vec3()
        assertEquals(0f, n[0], 1e-6f)
        assertEquals(1f, n[1], 1e-6f)
        assertEquals(0f, n[2], 1e-6f)
        val b = r.vec3()
        assertEquals(0f, b[0], 1e-6f)
        assertEquals(0f, b[1], 1e-6f)
        assertEquals(1f, b[2], 1e-6f)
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
            normal = Vec3(0f, -1f, 0f),
            binormal = Vec3(0f, 0f, 1f),
        )
        assertEquals(Msg.ObjectGrabUpdate, out.id)
        assertTrue(out.reliable)
        // AgentData (32) + ObjectData (16 + 12 + 12 + 4 = 44) + count (1) + SurfaceInfo (64) = 141 bytes.
        assertEquals(141, out.body.size)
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
        val uv = r.vec3()
        assertEquals(0.4f, uv[0], 1e-6f)
        assertEquals(0.6f, uv[1], 1e-6f)
        val st = r.vec3()
        assertEquals(0.8f, st[0], 1e-6f)
        assertEquals(0.2f, st[1], 1e-6f)
        assertEquals(2, r.s32())
        val pos = r.vec3()
        assertEquals(0.15f, pos[1], 1e-6f)
        assertEquals(-0.35f, pos[2], 1e-6f)
        val n = r.vec3()
        assertEquals(0f, n[0], 1e-6f)
        assertEquals(-1f, n[1], 1e-6f)
        assertEquals(0f, n[2], 1e-6f)
        val b = r.vec3()
        assertEquals(0f, b[0], 1e-6f)
        assertEquals(0f, b[1], 1e-6f)
        assertEquals(1f, b[2], 1e-6f)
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
                val n = Vec3(-1f, 0f, 0f)
                val b = Vec3(0f, 0f, 1f)
                assertTrue(s.beginTouchObject(pillar.localId, 0, basePos, Vec3(0.2f, 0.3f, 0f), Vec3(0.2f, 0.3f, 0f), n, b, nowMs = 1000L))
                // Within 50ms throttle window -> suppressed.
                assertFalse(s.updateTouchObject(pillar.localId, 0, Vec3(0f, 0.25f, 0.35f), Vec3(0.25f, 0.35f, 0f), Vec3(0.25f, 0.35f, 0f), n, b, nowMs = 1020L))
                // At 55ms -> sent.
                assertTrue(s.updateTouchObject(pillar.localId, 0, Vec3(0f, 0.3f, 0.4f), Vec3(0.3f, 0.4f, 0f), Vec3(0.3f, 0.4f, 0f), n, b, nowMs = 1055L))
                // Gesture release / cancel -> ObjectDeGrab sent.
                assertTrue(s.endTouchObject(pillar.localId, 0, Vec3(0f, 0.3f, 0.4f), Vec3(0.3f, 0.4f, 0f), Vec3(0.3f, 0.4f, 0f), n, b))

                val touches = grid.awaitState(what = "ObjectGrab, ObjectGrabUpdate, ObjectDeGrab") {
                    it.touchesReceived.takeIf { t -> t.size >= 3 }
                }
                assertFalse(touches[0].isUpdate)
                assertFalse(touches[0].isDeGrab)
                assertEquals(2L, touches[0].localId)
                assertEquals(n, touches[0].normal)
                assertEquals(b, touches[0].binormal)
                assertTrue(touches[1].isUpdate)
                assertEquals(pillar.fullId, touches[1].objectId)
                assertEquals(55L, touches[1].timeSinceLastMs)
                assertEquals(0.3f, touches[1].uv.x, 1e-5f)
                assertEquals(n, touches[1].normal)
                assertEquals(b, touches[1].binormal)
                assertTrue(touches[2].isDeGrab)
                assertEquals(2L, touches[2].localId)
                assertEquals(n, touches[2].normal)
                assertEquals(b, touches[2].binormal)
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

                // Blocked when RLVa sets global @remattach=n.
                s.rlva.enabled = true
                val _ = s.rlva.processCommand(UUID.randomUUID(), "HUD Lock", "@remattach=n")
                assertFalse(s.detachWornObject(778L, "Top Left"))
                assertFalse(778L in grid.detachedObjectsReceived)
            } finally {
                s.logout()
                scope.cancel()
            }
        }
    }
}
