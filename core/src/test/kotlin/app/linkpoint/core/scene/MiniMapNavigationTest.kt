package app.linkpoint.core.scene

import app.linkpoint.core.model.ParcelOverlayFlags
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.net.GridServerLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
