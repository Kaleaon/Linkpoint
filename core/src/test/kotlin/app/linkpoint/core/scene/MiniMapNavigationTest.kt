package app.linkpoint.core.scene

import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.ParcelOverlayFlags
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.net.GridServerLimits
import app.linkpoint.core.tools.ContactSet
import app.linkpoint.core.tools.ContactSetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI

class MiniMapNavigationTest {

    @Test
    fun resolveChatRangesUsesDefaultsWhenLimitsMissingOrInvalid() {
        val defaultRanges = MiniMapNavigation.resolveChatRanges(null)
        assertEquals(10f, defaultRanges.whisperMeters, 1e-4f)
        assertEquals(20f, defaultRanges.sayMeters, 1e-4f)
        assertEquals(100f, defaultRanges.shoutMeters, 1e-4f)

        val invalidRanges = MiniMapNavigation.resolveChatRanges(
            GridServerLimits(
                whisperRange = 0f,
                sayRange = -5f,
                shoutRange = Float.NaN,
            ),
        )
        assertEquals(10f, invalidRanges.whisperMeters, 1e-4f)
        assertEquals(20f, invalidRanges.sayMeters, 1e-4f)
        assertEquals(100f, invalidRanges.shoutMeters, 1e-4f)
    }

    @Test
    fun resolveChatRangesAndMetersToPixelsScaleAccuratelyAcrossZooms() {
        val customRanges = MiniMapNavigation.resolveChatRanges(
            GridServerLimits(
                whisperRange = 12f,
                sayRange = 30f,
                shoutRange = 120f,
            ),
        )
        assertEquals(12f, customRanges.whisperMeters, 1e-4f)
        assertEquals(30f, customRanges.sayMeters, 1e-4f)
        assertEquals(120f, customRanges.shoutMeters, 1e-4f)

        val canvasPx = 160f
        // CLOSE_48M (48m span): 12m -> 40px, 30m -> 100px, 120m -> 400px
        assertEquals(40f, MiniMapNavigation.metersToPixels(customRanges.whisperMeters, canvasPx, MiniMapZoom.CLOSE_48M), 1e-3f)
        assertEquals(100f, MiniMapNavigation.metersToPixels(customRanges.sayMeters, canvasPx, MiniMapZoom.CLOSE_48M), 1e-3f)
        assertEquals(400f, MiniMapNavigation.metersToPixels(customRanges.shoutMeters, canvasPx, MiniMapZoom.CLOSE_48M), 1e-3f)

        // STANDARD_128M (128m span): 10m -> 12.5px, 20m -> 25px, 100m -> 125px
        assertEquals(12.5f, MiniMapNavigation.metersToPixels(10f, canvasPx, MiniMapZoom.STANDARD_128M), 1e-3f)
        assertEquals(25f, MiniMapNavigation.metersToPixels(20f, canvasPx, MiniMapZoom.STANDARD_128M), 1e-3f)
        assertEquals(125f, MiniMapNavigation.metersToPixels(100f, canvasPx, MiniMapZoom.STANDARD_128M), 1e-3f)

        // REGION_256M (256m span): 10m -> 6.25px, 20m -> 12.5px, 100m -> 62.5px
        assertEquals(6.25f, MiniMapNavigation.metersToPixels(10f, canvasPx, MiniMapZoom.REGION_256M), 1e-3f)
        assertEquals(12.5f, MiniMapNavigation.metersToPixels(20f, canvasPx, MiniMapZoom.REGION_256M), 1e-3f)
        assertEquals(62.5f, MiniMapNavigation.metersToPixels(100f, canvasPx, MiniMapZoom.REGION_256M), 1e-3f)
    }

    @Test
    fun applyDragPanMovesViewportInLockstepForNorthUpAndRotatedCameraModes() {
        val self = Vec3(128f, 128f, 25f)
        val canvasPx = 160f

        // North-up: dragging right by 40px (quarter of 128m = 32m) pulls map East so center moves West (-32m)
        val (panXNorth, panYNorth) = MiniMapNavigation.applyDragPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            dragDeltaPxX = 40f,
            dragDeltaPxY = 20f,
            canvasWidthPx = canvasPx,
            canvasHeightPx = canvasPx,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        assertEquals(-32f, panXNorth, 1e-3f)
        assertEquals(16f, panYNorth, 1e-3f)

        // Camera-up facing East (yaw = 0): forward is +X (East), right is -Y (South).
        // Dragging down by 40px (+32m along forward) shifts viewport center +32m East (+X).
        // Dragging right by 40px (-32m along right) shifts viewport center +32m North (+Y).
        val (panXEast, panYEast) = MiniMapNavigation.applyDragPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            dragDeltaPxX = 40f,
            dragDeltaPxY = 40f,
            canvasWidthPx = canvasPx,
            canvasHeightPx = canvasPx,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = 0f,
        )
        assertEquals(32f, panXEast, 1e-3f)
        assertEquals(32f, panYEast, 1e-3f)

        // Verify lockstep: a world point dragged by (dragDeltaPxX, dragDeltaPxY) shifts on screen by exact delta!
        val yaw = (PI / 3.0).toFloat()
        val worldPtX = 140f
        val worldPtY = 115f
        val (u0, v0) = MiniMapNavigation.projectToNormalized(
            worldX = worldPtX,
            worldY = worldPtY,
            centerX = self.x,
            centerY = self.y,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = yaw,
        )
        val dragX = 24f
        val dragY = -16f
        val (panXRot, panYRot) = MiniMapNavigation.applyDragPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            dragDeltaPxX = dragX,
            dragDeltaPxY = dragY,
            canvasWidthPx = canvasPx,
            canvasHeightPx = canvasPx,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = yaw,
        )
        val (vcX, vcY) = MiniMapNavigation.viewportCenter(self, panXRot, panYRot)
        val (u1, v1) = MiniMapNavigation.projectToNormalized(
            worldX = worldPtX,
            worldY = worldPtY,
            centerX = vcX,
            centerY = vcY,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = yaw,
        )
        assertEquals(dragX, (u1 - u0) * canvasPx, 1e-2f)
        assertEquals(dragY, (v1 - v0) * canvasPx, 1e-2f)
    }

    @Test
    fun applyDragPanAndViewportCenterClampToRegionBounds() {
        val self = Vec3(240f, 12f, 25f)
        val (panXMax, panYMin) = MiniMapNavigation.applyDragPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            dragDeltaPxX = -500f,
            dragDeltaPxY = -500f,
            canvasWidthPx = 160f,
            canvasHeightPx = 160f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        val (clampedX, clampedY) = MiniMapNavigation.viewportCenter(self, panXMax, panYMin)
        assertEquals(256f, clampedX, 1e-4f)
        assertEquals(0f, clampedY, 1e-4f)
        assertEquals(16f, panXMax, 1e-4f)
        assertEquals(-12f, panYMin, 1e-4f)
    }

    @Test
    fun applyStepPanStepsByQuarterSpanAcrossZoomsAndRotatesWithCamera() {
        val self = Vec3(128f, 128f, 25f)

        // North-up: 25% of spanMeters per step (48m -> 12m, 128m -> 32m, 256m -> 64m)
        val (closeX, closeY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            stepRight = 0f,
            stepUp = 1f,
            zoom = MiniMapZoom.CLOSE_48M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        assertEquals(0f, closeX, 1e-4f)
        assertEquals(12f, closeY, 1e-4f)

        val (stdEastX, stdEastY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = closeX,
            currentPanOffsetY = closeY,
            stepRight = 1f,
            stepUp = 0f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        assertEquals(32f, stdEastX, 1e-4f)
        assertEquals(12f, stdEastY, 1e-4f)

        val (regionWestX, regionWestY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            stepRight = -1f,
            stepUp = 0f,
            zoom = MiniMapZoom.REGION_256M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        assertEquals(-64f, regionWestX, 1e-4f)
        assertEquals(0f, regionWestY, 1e-4f)

        // Camera-up facing East (yaw = 0): screen-up is +X (East), screen-right is -Y (South).
        val (camUpX, camUpY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            stepRight = 0f,
            stepUp = 1f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = 0f,
        )
        assertEquals(32f, camUpX, 1e-3f)
        assertEquals(0f, camUpY, 1e-3f)

        val (camRightX, camRightY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            stepRight = 1f,
            stepUp = 0f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = 0f,
        )
        assertEquals(0f, camRightX, 1e-3f)
        assertEquals(-32f, camRightY, 1e-3f)

        // Arbitrary yaw lockstep: stepping screen-up by 25% moves a projected world point screen-down (+v) by 0.25 with 0 horizontal drift.
        val yaw = (PI / 3.0).toFloat()
        val worldPtX = 140f
        val worldPtY = 115f
        val (u0, v0) = MiniMapNavigation.projectToNormalized(
            worldX = worldPtX,
            worldY = worldPtY,
            centerX = self.x,
            centerY = self.y,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = yaw,
        )
        val (rotPanX, rotPanY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            stepRight = 0f,
            stepUp = 1f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = yaw,
        )
        val (vcX, vcY) = MiniMapNavigation.viewportCenter(self, rotPanX, rotPanY)
        val (u1, v1) = MiniMapNavigation.projectToNormalized(
            worldX = worldPtX,
            worldY = worldPtY,
            centerX = vcX,
            centerY = vcY,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = yaw,
        )
        assertEquals(0f, u1 - u0, 1e-3f)
        assertEquals(MiniMapNavigation.DEFAULT_STEP_PAN_FRACTION, v1 - v0, 1e-3f)
    }

    @Test
    fun applyStepPanClampsAtRegionBoundsAndGuardsNonFiniteInputs() {
        val nearEdge = Vec3(244f, 10f, 25f)
        val (clampedEastX, clampedSouthY) = MiniMapNavigation.applyStepPan(
            selfPos = nearEdge,
            currentPanOffsetX = 0f,
            currentPanOffsetY = 0f,
            stepRight = 1f,
            stepUp = -1f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        val (centerX, centerY) = MiniMapNavigation.viewportCenter(nearEdge, clampedEastX, clampedSouthY)
        assertEquals(256f, centerX, 1e-4f)
        assertEquals(0f, centerY, 1e-4f)
        assertEquals(12f, clampedEastX, 1e-4f)
        assertEquals(-10f, clampedSouthY, 1e-4f)

        // Non-finite current pan offsets are sanitized to 0f before stepping.
        val self = Vec3(128f, 128f, 25f)
        val (sanitizedX, sanitizedY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = Float.NaN,
            currentPanOffsetY = Float.POSITIVE_INFINITY,
            stepRight = 1f,
            stepUp = 0f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        assertEquals(32f, sanitizedX, 1e-4f)
        assertEquals(0f, sanitizedY, 1e-4f)

        // Non-finite step or yaw leaves valid offsets unchanged.
        val (unchangedX, unchangedY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = 16f,
            currentPanOffsetY = -8f,
            stepRight = Float.NaN,
            stepUp = 1f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        assertEquals(16f, unchangedX, 1e-4f)
        assertEquals(-8f, unchangedY, 1e-4f)

        val (badYawX, badYawY) = MiniMapNavigation.applyStepPan(
            selfPos = self,
            currentPanOffsetX = 16f,
            currentPanOffsetY = -8f,
            stepRight = 0f,
            stepUp = 1f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = Float.NaN,
        )
        assertEquals(16f, badYawX, 1e-4f)
        assertEquals(-8f, badYawY, 1e-4f)
    }

    @Test
    fun parcelOverlayBitmaskDecodingAndGeometryBuildMergesBordersAndFindsForSaleCells() {
        val q0 = ByteArray(ParcelOverlayGrid.QUADRANT_SIZE)
        // Row y=2 (8m..12m), cells x=3 and x=4 have SOUTH_LINE; cell x=3 is FOR_SALE
        q0[2 * 64 + 3] = (ParcelOverlayFlags.OWNERSHIP_FOR_SALE or ParcelOverlayFlags.SOUTH_LINE or ParcelOverlayFlags.WEST_LINE).toByte()
        q0[2 * 64 + 4] = (ParcelOverlayFlags.OWNERSHIP_OWNED or ParcelOverlayFlags.SOUTH_LINE).toByte()
        // Row y=3 (12m..16m), cell x=3 also has WEST_LINE and is AUCTION
        q0[3 * 64 + 3] = (ParcelOverlayFlags.OWNERSHIP_AUCTION or ParcelOverlayFlags.WEST_LINE).toByte()

        val grid = ParcelOverlayGrid.EMPTY.withQuadrant(0, q0)
        assertTrue(grid.hasAnyData)
        assertEquals(ParcelOverlayFlags.OWNERSHIP_FOR_SALE, grid.ownershipAt(3, 2))
        assertEquals(ParcelOverlayFlags.OWNERSHIP_AUCTION, grid.ownershipAt(3, 3))
        assertTrue(grid.hasSouthBorder(3, 2))
        assertTrue(grid.hasSouthBorder(4, 2))
        assertTrue(grid.hasWestBorder(3, 2))
        assertTrue(grid.hasWestBorder(3, 3))
        assertFalse(grid.hasWestBorder(4, 2))

        val geom = MiniMapNavigation.buildParcelGeometry(grid)
        assertEquals(grid.revision, geom.revision)
        // Contiguous south line merged into one 8m segment: (12, 8) -> (20, 8)
        assertTrue(
            geom.boundarySegments.any {
                it.x1 == 12f && it.y1 == 8f && it.x2 == 20f && it.y2 == 8f
            },
        )
        // Contiguous west line merged into one 8m segment: (12, 8) -> (12, 16)
        assertTrue(
            geom.boundarySegments.any {
                it.x1 == 12f && it.y1 == 8f && it.x2 == 12f && it.y2 == 16f
            },
        )
        assertEquals(2, geom.boundarySegments.size)
        assertEquals(2, geom.forSaleCells.size)
        assertTrue(geom.forSaleCells.any { it.westX == 12f && it.southY == 8f && !it.isAuction })
        assertTrue(geom.forSaleCells.any { it.westX == 12f && it.southY == 12f && it.isAuction })
    }

    @Test
    fun extractSceneObjectDotsFiltersAvatarsChildPrimsAndHudAttachments() {
        val objects = listOf(
            SimObject(localId = 1L, fullId = UUID.randomUUID(), pcode = 9, position = Vec3(50f, 60f, 25f), parentId = 0L),
            SimObject(localId = 2L, fullId = UUID.randomUUID(), pcode = 47, position = Vec3(70f, 80f, 25f), parentId = 0L), // avatar
            SimObject(localId = 3L, fullId = UUID.randomUUID(), pcode = 9, position = Vec3(51f, 61f, 25f), parentId = 1L), // child prim
            SimObject(localId = 4L, fullId = UUID.randomUUID(), pcode = 9, position = Vec3(10f, 10f, 0f), parentId = 0L, attachmentPoint = 31), // HUD center 2
            SimObject(localId = 5L, fullId = UUID.randomUUID(), pcode = 9, position = Vec3(300f, 60f, 25f), parentId = 0L), // out of region
            SimObject(localId = 6L, fullId = UUID.randomUUID(), pcode = 9, position = Vec3(120f, 200f, 30f), parentId = 0L),
        )

        val dots = MiniMapNavigation.extractSceneObjectDots(objects)
        assertEquals(listOf(1L, 6L), dots.map { it.localId })
        assertEquals(50f, dots[0].x, 1e-4f)
        assertEquals(60f, dots[0].y, 1e-4f)
    }

    @Test
    fun buildAvatarPipsResolvesColorPrecedenceBlockedOverMarkOverContactSetAndPreservesAltitude() {
        val selfId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val markedFriendId = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val contactSetFriendId = UUID.fromString("00000000-0000-0000-0000-000000000003")
        val blockedWithMarkAndSetId = UUID.fromString("00000000-0000-0000-0000-000000000004")
        val markedResidentAboveId = UUID.fromString("00000000-0000-0000-0000-000000000005")
        val plainResidentBelowId = UUID.fromString("00000000-0000-0000-0000-000000000006")

        val contactSetColor = 0xFFEF6C00L
        val contactSetState = ContactSetState(
            sets = listOf(
                ContactSet(
                    id = "set-amber",
                    name = "VIP",
                    colorArgb = contactSetColor,
                    memberIds = listOf(
                        markedFriendId.toString(),
                        contactSetFriendId.toString(),
                        blockedWithMarkAndSetId.toString(),
                    ),
                ),
            ),
        )
        val avatarMarkColors = mapOf(
            markedFriendId to MiniMapMarkColor.PURPLE,
            blockedWithMarkAndSetId to MiniMapMarkColor.RED,
            markedResidentAboveId to MiniMapMarkColor.GREEN,
        )

        val nearby = listOf(
            NearbyAvatar(id = selfId, name = "Self", x = 128, y = 128, z = 25, distance = 0.0),
            NearbyAvatar(id = markedFriendId, name = "Aria Vance", x = 134, y = 132, z = 25, distance = 7.2),
            NearbyAvatar(id = contactSetFriendId, name = "Bryn Vale", x = 120, y = 122, z = 25, distance = 10.0),
            NearbyAvatar(id = blockedWithMarkAndSetId, name = "Muted User", x = 118, y = 135, z = 30, distance = 12.2),
            NearbyAvatar(id = markedResidentAboveId, name = "High Flyer", x = 140, y = 140, z = 32, distance = 17.0),
            NearbyAvatar(id = plainResidentBelowId, name = "Cellar Guest", x = 115, y = 115, z = 18, distance = 18.4),
        )

        val pips = MiniMapNavigation.buildAvatarPips(
            nearby = nearby,
            selfId = selfId,
            selfZ = 25f,
            friendIds = setOf(markedFriendId, contactSetFriendId, blockedWithMarkAndSetId),
            mutedIds = setOf(blockedWithMarkAndSetId),
            contactSetState = contactSetState,
            avatarMarkColors = avatarMarkColors,
        ).associateBy { it.id }

        assertEquals(5, pips.size)
        assertFalse(selfId in pips)

        // Mark color overrides Contact Set color while keeping FRIEND role and LEVEL altitude
        val markedFriend = pips.getValue(markedFriendId)
        assertEquals(MiniMapRelationshipKind.FRIEND, markedFriend.relationship)
        assertEquals(AltitudeRelation.LEVEL, markedFriend.altitude)
        assertEquals(MiniMapMarkColor.PURPLE, markedFriend.markColor)
        assertEquals(MiniMapMarkColor.PURPLE.argb, markedFriend.customColorArgb)

        // Contact Set fallback when no Mark color is set
        val setFriend = pips.getValue(contactSetFriendId)
        assertEquals(MiniMapRelationshipKind.FRIEND, setFriend.relationship)
        assertEquals(AltitudeRelation.LEVEL, setFriend.altitude)
        assertNull(setFriend.markColor)
        assertEquals(contactSetColor, setFriend.customColorArgb)

        // BLOCKED always clears customColorArgb and markColor even when both Mark and Contact Set exist
        val blocked = pips.getValue(blockedWithMarkAndSetId)
        assertEquals(MiniMapRelationshipKind.BLOCKED, blocked.relationship)
        assertEquals(AltitudeRelation.ABOVE, blocked.altitude)
        assertNull(blocked.markColor)
        assertNull(blocked.customColorArgb)

        // Marked non-friend resident keeps RESIDENT role and ABOVE altitude
        val markedAbove = pips.getValue(markedResidentAboveId)
        assertEquals(MiniMapRelationshipKind.RESIDENT, markedAbove.relationship)
        assertEquals(AltitudeRelation.ABOVE, markedAbove.altitude)
        assertEquals(MiniMapMarkColor.GREEN, markedAbove.markColor)
        assertEquals(MiniMapMarkColor.GREEN.argb, markedAbove.customColorArgb)

        // Unmarked resident without Contact Set falls back to null customColorArgb and preserves BELOW altitude
        val plainBelow = pips.getValue(plainResidentBelowId)
        assertEquals(MiniMapRelationshipKind.RESIDENT, plainBelow.relationship)
        assertEquals(AltitudeRelation.BELOW, plainBelow.altitude)
        assertNull(plainBelow.markColor)
        assertNull(plainBelow.customColorArgb)
    }
}
