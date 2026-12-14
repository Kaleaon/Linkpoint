package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HudPaddingLayoutTest {

    @Test
    fun zeroPaddingMatchesLegacyAnchorPositionExactly() {
        val aspect = 1.6f
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        val (ax, ay) = HudLayout.anchorViewPosition(topLeft.anchorY, topLeft.anchorZ, aspect = aspect)
        assertEquals(-topLeft.anchorY * aspect, ax, 1e-6f)
        assertEquals(topLeft.anchorZ, ay, 1e-6f)
    }

    @Test
    fun paddingShiftsEdgeAnchoredHudsInwardWithoutPushingOpposingEdgesOutward() {
        val aspect = 2.0f
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        val bottomRight = AttachmentPoint.of(AttachmentPoint.HUD_BOTTOM_RIGHT)!!
        val center = AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!

        // Top-only padding pushes Top-Left downward, gently shifts Center downward, leaves Bottom-Right unchanged.
        val (_, tlY) = HudLayout.anchorViewPosition(topLeft.anchorY, topLeft.anchorZ, aspect, paddingTop = 0.15f)
        val (_, brY) = HudLayout.anchorViewPosition(bottomRight.anchorY, bottomRight.anchorZ, aspect, paddingTop = 0.15f)
        val (_, cY) = HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect, paddingTop = 0.15f)
        assertEquals(0.20f, tlY, 1e-5f)
        assertEquals(-0.50f, brY, 1e-5f)
        assertEquals(-0.15f, cY, 1e-5f)

        // Horizontal padding pulls Left rightward (+X) and Right leftward (-X), leaving Center at 0.
        val (tlX, _) = HudLayout.anchorViewPosition(topLeft.anchorY, topLeft.anchorZ, aspect, paddingH = 0.10f)
        val (brX, _) = HudLayout.anchorViewPosition(bottomRight.anchorY, bottomRight.anchorZ, aspect, paddingH = 0.10f)
        val (cX, _) = HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect, paddingH = 0.10f)
        assertTrue("Top-Left X should move inward toward 0", tlX > -0.5f * aspect && tlX < 0f)
        assertTrue("Bottom-Right X should move inward toward 0", brX < 0.5f * aspect && brX > 0f)
        assertEquals(0f, cX, 1e-6f)
    }

    @Test
    fun pickRayAnalyticallyInvertsFitMatrixWithGlobalScaleAndPadding() {
        val extents = HudExtents(Vec3(-0.05f, -0.25f, -0.15f), Vec3(0.05f, 0.25f, 0.15f))
        val aspect = 1.75f
        val userScale = 1.35f
        val offsetH = 0.08f
        val offsetV = -0.12f
        val paddingH = 0.12f
        val paddingTop = 0.14f
        val paddingBottom = 0.18f

        val hudPoints = listOf(
            AttachmentPoint.HUD_TOP_LEFT,
            AttachmentPoint.HUD_TOP,
            AttachmentPoint.HUD_TOP_RIGHT,
            AttachmentPoint.HUD_CENTER,
            AttachmentPoint.HUD_BOTTOM_LEFT,
            AttachmentPoint.HUD_BOTTOM,
            AttachmentPoint.HUD_BOTTOM_RIGHT,
        )

        val sampleHudPt = Vec3(0f, 0.11f, -0.07f)
        for (pointId in hudPoints) {
            val pt = AttachmentPoint.of(pointId)!!
            val fit = HudLayout.fitMatrix(
                extents = extents,
                userScale = userScale,
                offsetH = offsetH,
                offsetV = offsetV,
                anchorY = pt.anchorY,
                anchorZ = pt.anchorZ,
                aspect = aspect,
                paddingH = paddingH,
                paddingTop = paddingTop,
                paddingBottom = paddingBottom,
            )
            val viewPt = HudLayout.applyMatrix(fit, sampleHudPt)
            val ndcX = viewPt.x / aspect
            val ndcY = viewPt.y
            val (rayOrigin, rayDir) = HudLayout.pickRay(
                ndcX = ndcX,
                ndcY = ndcY,
                aspect = aspect,
                extents = extents,
                userScale = userScale,
                offsetH = offsetH,
                offsetV = offsetV,
                anchorY = pt.anchorY,
                anchorZ = pt.anchorZ,
                paddingH = paddingH,
                paddingTop = paddingTop,
                paddingBottom = paddingBottom,
            )
            assertEquals("HUD y inversion mismatch for ${pt.name}", sampleHudPt.y, rayOrigin.y, 1e-4f)
            assertEquals("HUD z inversion mismatch for ${pt.name}", sampleHudPt.z, rayOrigin.z, 1e-4f)
            assertEquals(1f, rayDir.x, 1e-6f)
        }
    }
}
