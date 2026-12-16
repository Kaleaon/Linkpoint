package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HudPaddingLayoutTest {

    @Test
    fun zeroPaddingAlignsEdgeAndCornerAnchorsWithViewportEdges() {
        val aspect = 1.6f
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        val (ax, ay) = HudLayout.anchorViewPosition(topLeft.anchorY, topLeft.anchorZ, aspect = aspect)
        assertEquals(-topLeft.anchorY * HudLayout.NATIVE_HUD_SCALE * aspect, ax, 1e-6f)
        assertEquals(topLeft.anchorZ * HudLayout.NATIVE_HUD_SCALE, ay, 1e-6f)
        assertEquals(-aspect, ax, 1e-6f)
        assertEquals(1.0f, ay, 1e-6f)

        val center = AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!
        val center2 = AttachmentPoint.of(AttachmentPoint.HUD_CENTER_2)!!
        assertEquals(0f to 0f, HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect = aspect))
        assertEquals(0f to 0f, HudLayout.anchorViewPosition(center2.anchorY, center2.anchorZ, aspect = aspect))

        // Non-finite anchor inputs guard cleanly to 0f.
        val (nanX, infY) = HudLayout.anchorViewPosition(Float.NaN, Float.POSITIVE_INFINITY, aspect = aspect)
        assertEquals(0f, nanX, 1e-6f)
        assertEquals(0f, infY, 1e-6f)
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
        assertEquals(0.70f, tlY, 1e-5f)
        assertEquals(-1.00f, brY, 1e-5f)
        assertEquals(-0.15f, cY, 1e-5f)

        // Bottom-only padding pushes Bottom-Right upward, gently shifts Center upward, leaves Top-Left unchanged.
        val (_, tlYBottom) = HudLayout.anchorViewPosition(topLeft.anchorY, topLeft.anchorZ, aspect, paddingBottom = 0.20f)
        val (_, brYBottom) = HudLayout.anchorViewPosition(bottomRight.anchorY, bottomRight.anchorZ, aspect, paddingBottom = 0.20f)
        val (_, cYBottom) = HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect, paddingBottom = 0.20f)
        assertEquals(1.00f, tlYBottom, 1e-5f)
        assertEquals(-0.60f, brYBottom, 1e-5f)
        assertEquals(0.20f, cYBottom, 1e-5f)

        // Horizontal padding pulls Left rightward (+X) and Right leftward (-X), leaving Center at 0.
        val (tlX, _) = HudLayout.anchorViewPosition(topLeft.anchorY, topLeft.anchorZ, aspect, paddingH = 0.10f)
        val (brX, _) = HudLayout.anchorViewPosition(bottomRight.anchorY, bottomRight.anchorZ, aspect, paddingH = 0.10f)
        val (cX, _) = HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect, paddingH = 0.10f)
        assertEquals(-0.80f * aspect, tlX, 1e-5f)
        assertEquals(0.80f * aspect, brX, 1e-5f)
        assertTrue("Top-Left X should move inward toward 0", tlX > -aspect && tlX < 0f)
        assertTrue("Bottom-Right X should move inward toward 0", brX < aspect && brX > 0f)
        assertEquals(0f, cX, 1e-6f)
    }

    @Test
    fun highEdgePaddingAboveTwentyFivePercentNeverInvertsOppositeEdges() {
        val aspect = 1.8f
        val topLeft = AttachmentPoint.of(AttachmentPoint.HUD_TOP_LEFT)!!
        val topRight = AttachmentPoint.of(AttachmentPoint.HUD_TOP_RIGHT)!!
        val top = AttachmentPoint.of(AttachmentPoint.HUD_TOP)!!
        val center = AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!
        val bottom = AttachmentPoint.of(AttachmentPoint.HUD_BOTTOM)!!

        for (padding in listOf(0.26f, 0.30f, 0.35f)) {
            val (leftX, _) = HudLayout.anchorViewPosition(topLeft.anchorY, topLeft.anchorZ, aspect, paddingH = padding)
            val (centerX, _) = HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect, paddingH = padding)
            val (rightX, _) = HudLayout.anchorViewPosition(topRight.anchorY, topRight.anchorZ, aspect, paddingH = padding)
            assertTrue("Expected left ($leftX) < center ($centerX) at paddingH=$padding", leftX < centerX)
            assertTrue("Expected center ($centerX) < right ($rightX) at paddingH=$padding", centerX < rightX)

            val (_, bottomY) = HudLayout.anchorViewPosition(
                bottom.anchorY,
                bottom.anchorZ,
                aspect,
                paddingTop = padding,
                paddingBottom = padding,
            )
            val (_, centerY) = HudLayout.anchorViewPosition(
                center.anchorY,
                center.anchorZ,
                aspect,
                paddingTop = padding,
                paddingBottom = padding,
            )
            val (_, topY) = HudLayout.anchorViewPosition(
                top.anchorY,
                top.anchorZ,
                aspect,
                paddingTop = padding,
                paddingBottom = padding,
            )
            assertTrue("Expected bottom ($bottomY) < center ($centerY) at padding=$padding", bottomY < centerY)
            assertTrue("Expected center ($centerY) < top ($topY) at padding=$padding", centerY < topY)
            if (padding == HudLayout.MAX_EDGE_PADDING) {
                assertEquals(-0.30f * aspect, leftX, 1e-5f)
                assertEquals(0.30f * aspect, rightX, 1e-5f)
                assertEquals(-0.30f, bottomY, 1e-5f)
                assertEquals(0.30f, topY, 1e-5f)
            }

            // Single-edge high padding leaves opposing edge unchanged and maintains strict ordering.
            val (_, topOnlyBottomY) = HudLayout.anchorViewPosition(bottom.anchorY, bottom.anchorZ, aspect, paddingTop = padding)
            val (_, topOnlyCenterY) = HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect, paddingTop = padding)
            val (_, topOnlyTopY) = HudLayout.anchorViewPosition(top.anchorY, top.anchorZ, aspect, paddingTop = padding)
            assertEquals(-1.0f, topOnlyBottomY, 1e-6f)
            assertTrue(topOnlyBottomY < topOnlyCenterY && topOnlyCenterY < topOnlyTopY)

            val (_, bottomOnlyBottomY) = HudLayout.anchorViewPosition(bottom.anchorY, bottom.anchorZ, aspect, paddingBottom = padding)
            val (_, bottomOnlyCenterY) = HudLayout.anchorViewPosition(center.anchorY, center.anchorZ, aspect, paddingBottom = padding)
            val (_, bottomOnlyTopY) = HudLayout.anchorViewPosition(top.anchorY, top.anchorZ, aspect, paddingBottom = padding)
            assertEquals(1.0f, bottomOnlyTopY, 1e-6f)
            assertTrue(bottomOnlyBottomY < bottomOnlyCenterY && bottomOnlyCenterY < bottomOnlyTopY)
        }
    }

    @Test
    fun pickRayAnalyticallyInvertsFitMatrixAtMaximumEdgePadding() {
        val extents = HudExtents(Vec3(-0.05f, -0.25f, -0.15f), Vec3(0.05f, 0.25f, 0.15f))
        val aspect = 2.1f
        val sampleHudPt = Vec3(0f, -0.09f, 0.08f)
        val hudPoints = listOf(
            AttachmentPoint.HUD_TOP_LEFT,
            AttachmentPoint.HUD_TOP,
            AttachmentPoint.HUD_TOP_RIGHT,
            AttachmentPoint.HUD_CENTER,
            AttachmentPoint.HUD_BOTTOM_LEFT,
            AttachmentPoint.HUD_BOTTOM,
            AttachmentPoint.HUD_BOTTOM_RIGHT,
        )

        for (padding in listOf(0.26f, 0.30f, 0.35f)) {
            for (pointId in hudPoints) {
                val pt = AttachmentPoint.of(pointId)!!
                val fit = HudLayout.fitMatrix(
                    extents = extents,
                    userScale = 1.25f,
                    offsetH = -0.05f,
                    offsetV = 0.07f,
                    anchorY = pt.anchorY,
                    anchorZ = pt.anchorZ,
                    aspect = aspect,
                    paddingH = padding,
                    paddingTop = padding,
                    paddingBottom = padding,
                )
                val viewPt = HudLayout.applyMatrix(fit, sampleHudPt)
                val (rayOrigin, rayDir) = HudLayout.pickRay(
                    ndcX = viewPt.x / aspect,
                    ndcY = viewPt.y,
                    aspect = aspect,
                    extents = extents,
                    userScale = 1.25f,
                    offsetH = -0.05f,
                    offsetV = 0.07f,
                    anchorY = pt.anchorY,
                    anchorZ = pt.anchorZ,
                    paddingH = padding,
                    paddingTop = padding,
                    paddingBottom = padding,
                )
                assertEquals("HUD y inversion mismatch at padding=$padding for ${pt.name}", sampleHudPt.y, rayOrigin.y, 1e-4f)
                assertEquals("HUD z inversion mismatch at padding=$padding for ${pt.name}", sampleHudPt.z, rayOrigin.z, 1e-4f)
                assertEquals(1f, rayDir.x, 1e-6f)
            }
        }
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
