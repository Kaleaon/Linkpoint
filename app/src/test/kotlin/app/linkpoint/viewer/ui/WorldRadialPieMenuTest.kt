package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class WorldRadialPieMenuTest {

    @Test
    fun computeRadialMenuAnchorClampsTo115MarginOnAllEdges() {
        val margin = RADIAL_PIE_VIEWPORT_MARGIN_DP
        val width = 400f
        val height = 800f

        // Top-left corner clamps to (115, 115)
        assertEquals(margin to margin, computeRadialMenuAnchor(10f, 12f, width, height, margin))
        // Bottom-right corner clamps to (width - 115, height - 115)
        assertEquals(
            (width - margin) to (height - margin),
            computeRadialMenuAnchor(395f, 790f, width, height, margin),
        )
        // Interior tap stays exact
        assertEquals(210f to 420f, computeRadialMenuAnchor(210f, 420f, width, height, margin))
    }

    @Test
    fun computeRadialMenuAnchorDefaultsToViewportCenterWhenTapIsNullOrNonFinite() {
        val margin = RADIAL_PIE_VIEWPORT_MARGIN_DP
        assertEquals(200f to 400f, computeRadialMenuAnchor(null, null, 400f, 800f, margin))
        assertEquals(200f to 400f, computeRadialMenuAnchor(Float.NaN, Float.POSITIVE_INFINITY, 400f, 800f, margin))
    }

    @Test
    fun computeRadialMenuAnchorCentersSafelyOnCompactViewportSmallerThanDoubleMargin() {
        val margin = RADIAL_PIE_VIEWPORT_MARGIN_DP
        assertEquals(100f to 110f, computeRadialMenuAnchor(5f, 215f, 200f, 220f, margin))
    }

    @Test
    fun hitTestRadialPieMapsAllEightCanonicalSlicesAtCenterAngles() {
        val inner = 46f
        val outer = 108f
        val mid = 77f
        val expectedOrder = listOf(
            RadialPieAction.TOUCH,
            RadialPieAction.PAY,
            RadialPieAction.PROFILE,
            RadialPieAction.MUTE,
            RadialPieAction.INSPECT,
            RadialPieAction.TRACK,
            RadialPieAction.TAKE,
            RadialPieAction.SIT,
        )

        expectedOrder.forEachIndexed { index, expectedAction ->
            val centerAngleDeg = RADIAL_PIE_START_OFFSET_DEG + (index + 0.5f) * RADIAL_PIE_SLICE_SWEEP_DEG
            val rad = centerAngleDeg * PI / 180.0
            val dx = (mid * cos(rad)).toFloat()
            val dy = (mid * sin(rad)).toFloat()
            val result = hitTestRadialPie(dx, dy, inner, outer)
            assertEquals(
                "Expected $expectedAction at index $index ($centerAngleDeg deg)",
                RadialPieHitResult.Slice(index, expectedAction),
                result,
            )
        }
    }

    @Test
    fun hitTestRadialPieDistinguishesCenterCancelAndOutsideScrim() {
        val inner = 46f
        val outer = 108f
        assertEquals(RadialPieHitResult.CenterCancel, hitTestRadialPie(0f, 0f, inner, outer))
        assertEquals(RadialPieHitResult.CenterCancel, hitTestRadialPie(30f, 30f, inner, outer))
        assertEquals(RadialPieHitResult.Outside, hitTestRadialPie(0f, -120f, inner, outer))
        assertEquals(RadialPieHitResult.Outside, hitTestRadialPie(Float.NaN, 0f, inner, outer))
    }

    @Test
    fun resolveRadialPieSlicesPreservesAllEightWedgesAndGatesRlvaOnObjects() {
        val slices = resolveRadialPieSlices(
            isAvatar = false,
            hasTargetId = true,
            isSelfAvatar = false,
            hasOwnerProfileId = true,
            canPerformWorldInventoryActions = true,
            isMuted = false,
            touchBlockedByRlva = true,
            sitBlockedByRlva = true,
        )

        assertEquals(8, slices.size)
        assertEquals(RadialPieAction.entries, slices.map { it.action })

        val byAction = slices.associateBy { it.action }
        assertFalse(byAction.getValue(RadialPieAction.TOUCH).enabled)
        assertEquals("Blocked by RLVa", byAction.getValue(RadialPieAction.TOUCH).stateDescription)
        assertFalse(byAction.getValue(RadialPieAction.SIT).enabled)
        assertEquals("Blocked by RLVa", byAction.getValue(RadialPieAction.SIT).stateDescription)

        assertTrue(byAction.getValue(RadialPieAction.PAY).enabled)
        assertTrue(byAction.getValue(RadialPieAction.PROFILE).enabled)
        assertTrue(byAction.getValue(RadialPieAction.MUTE).enabled)
        assertTrue(byAction.getValue(RadialPieAction.INSPECT).enabled)
        assertTrue(byAction.getValue(RadialPieAction.TRACK).enabled)
        assertTrue(byAction.getValue(RadialPieAction.TAKE).enabled)
    }

    @Test
    fun resolveRadialPieSlicesDisablesObjectOnlySlicesOnAvatarsWithoutRemovingWedges() {
        val otherAvatarSlices = resolveRadialPieSlices(
            isAvatar = true,
            hasTargetId = true,
            isSelfAvatar = false,
            hasOwnerProfileId = false,
            canPerformWorldInventoryActions = false,
            isMuted = true,
            touchBlockedByRlva = false,
            sitBlockedByRlva = false,
        ).associateBy { it.action }

        assertEquals(8, otherAvatarSlices.size)
        assertFalse(otherAvatarSlices.getValue(RadialPieAction.TOUCH).enabled)
        assertFalse(otherAvatarSlices.getValue(RadialPieAction.TAKE).enabled)
        assertFalse(otherAvatarSlices.getValue(RadialPieAction.SIT).enabled)
        assertTrue(otherAvatarSlices.getValue(RadialPieAction.PAY).enabled)
        assertTrue(otherAvatarSlices.getValue(RadialPieAction.PROFILE).enabled)
        assertTrue(otherAvatarSlices.getValue(RadialPieAction.MUTE).enabled)
        assertEquals("UNMUTE", otherAvatarSlices.getValue(RadialPieAction.MUTE).label)
        assertTrue(otherAvatarSlices.getValue(RadialPieAction.INSPECT).enabled)
        assertTrue(otherAvatarSlices.getValue(RadialPieAction.TRACK).enabled)
        assertNull(otherAvatarSlices.getValue(RadialPieAction.INSPECT).stateDescription)

        // Self-avatar also disables PAY and MUTE
        val selfAvatarSlices = resolveRadialPieSlices(
            isAvatar = true,
            hasTargetId = true,
            isSelfAvatar = true,
            hasOwnerProfileId = false,
            canPerformWorldInventoryActions = false,
            isMuted = false,
            touchBlockedByRlva = false,
            sitBlockedByRlva = false,
        ).associateBy { it.action }
        assertFalse(selfAvatarSlices.getValue(RadialPieAction.PAY).enabled)
        assertFalse(selfAvatarSlices.getValue(RadialPieAction.MUTE).enabled)
        assertTrue(selfAvatarSlices.getValue(RadialPieAction.PROFILE).enabled)
    }

    @Test
    fun nextRadialSliceIndexSkipsDisabledSlicesAndWrapsCleanly() {
        val avatarSlices = resolveRadialPieSlices(
            isAvatar = true,
            hasTargetId = true,
            isSelfAvatar = false,
            hasOwnerProfileId = false,
            canPerformWorldInventoryActions = false,
            isMuted = false,
            touchBlockedByRlva = false,
            sitBlockedByRlva = false,
        )
        // Starting at TRACK (index 5), TAKE (6), SIT (7), TOUCH (0) are disabled -> wraps to PAY (1)
        assertEquals(1, nextRadialSliceIndex(currentIndex = 5, delta = +1, slices = avatarSlices))
        // Stepping backwards from PAY (index 1) skips TOUCH (0), SIT (7), TAKE (6) -> TRACK (5)
        assertEquals(5, nextRadialSliceIndex(currentIndex = 1, delta = -1, slices = avatarSlices))
    }

    @Test
    fun resolveWorldPickPresentationRespectsRadialPiePreference() {
        assertEquals(WorldPickPresentation.RADIAL_PIE, resolveWorldPickPresentation(radialPieMenuEnabled = true))
        assertEquals(WorldPickPresentation.ACTION_SHEET, resolveWorldPickPresentation(radialPieMenuEnabled = false))
    }
}
