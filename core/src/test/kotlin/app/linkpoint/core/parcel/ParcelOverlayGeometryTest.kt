package app.linkpoint.core.parcel

import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainPatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParcelOverlayGeometryTest {

    private fun buildHeightmapWithConstant(height: Float): Heightmap {
        val hm = Heightmap()
        val patchHeights = FloatArray(256) { height }
        for (py in 0 until Heightmap.PATCHES_PER_EDGE) {
            for (px in 0 until Heightmap.PATCHES_PER_EDGE) {
                hm.put(TerrainPatch(px, py, patchHeights))
            }
        }
        return hm
    }

    @Test
    fun emitsWestAndSouthPropertyLineRibbonsUsingHeightmap() {
        val hm = buildHeightmapWithConstant(32.5f)
        val grid = ParcelOverlayGrid()
        val chunk0 = ByteArray(ParcelOverlayGrid.CHUNK_SIZE)
        // Cell (5, 4): west line (0x40) + south line (0x80).
        chunk0[4 * ParcelOverlayGrid.GRID_SIZE + 5] =
            (ParcelOverlayFlags.FLAG_WEST_LINE or ParcelOverlayFlags.FLAG_SOUTH_LINE).toByte()
        val _ = grid.applyChunk(0, chunk0)

        val meshes = ParcelOverlayGeometry.build(
            snapshot = grid.snapshot(),
            heightmap = hm,
            showPropertyLines = true,
            showLandOwners = false,
            banLineMode = BanLineMode.HIDE,
        )

        val propLayer = meshes.propertyLines
        assertNotNull("Expected property line mesh for 0x40 and 0x80 flags", propLayer)
        // 2 quads (west + south) => 8 vertices, 12 indices.
        assertEquals(8, propLayer!!.face.vertexCount)
        assertEquals(12, propLayer.face.indices.size)
        assertTrue(meshes.ownershipLayers.isEmpty())
        assertNull(meshes.noEntryBanLines)
        assertNull(meshes.payToEnterBanLines)

        // All Z coordinates must be terrain height + ground offset (0.13m).
        val expectedZ = 32.5f + ParcelOverlayGeometry.DEFAULT_PROPERTY_LINE_OFFSET_METERS
        for (v in 0 until propLayer.face.vertexCount) {
            assertEquals(expectedZ, propLayer.face.positions[v * 3 + 2], 0.001f)
        }
    }

    @Test
    fun emitsOwnershipQuadsForAllOwnershipCodes() {
        val hm = buildHeightmapWithConstant(25f)
        val grid = ParcelOverlayGrid()
        val chunk0 = ByteArray(ParcelOverlayGrid.CHUNK_SIZE)
        for (code in ParcelOverlayFlags.OWNER_PUBLIC..ParcelOverlayFlags.OWNER_AUCTION) {
            chunk0[code] = code.toByte()
        }
        val _ = grid.applyChunk(0, chunk0)

        val meshes = ParcelOverlayGeometry.build(
            snapshot = grid.snapshot(),
            heightmap = hm,
            showPropertyLines = false,
            showLandOwners = true,
            banLineMode = BanLineMode.HIDE,
        )

        assertNull(meshes.propertyLines)
        for (code in ParcelOverlayFlags.OWNER_PUBLIC..ParcelOverlayFlags.OWNER_AUCTION) {
            val layer = meshes.ownershipLayers[code]
            assertNotNull("Expected ownership mesh for code $code", layer)
            assertTrue("Expected at least 1 quad for code $code", layer!!.face.vertexCount >= 4)
            val expectedZ = 25f + ParcelOverlayGeometry.DEFAULT_OWNERSHIP_OFFSET_METERS
            assertEquals(expectedZ, layer.face.positions[2], 0.001f)
        }
    }

    @Test
    fun emits40mVerticalBanLinesRespectingBanLineModes() {
        val hm = buildHeightmapWithConstant(21f)
        val grid = ParcelOverlayGrid()
        // Restricted single 4m x 4m cell at (10, 10) => world [40..44, 40..44].
        val _ = grid.updateRestrictedParcel(
            localId = 7,
            banLineKind = BanLineKind.NO_ENTRY_YELLOW,
            aabbMin = Vec3(40f, 40f, 0f),
            aabbMax = Vec3(44f, 44f, 0f),
        )
        // Pay-to-enter cell at (20, 10) => world [80..84, 40..44].
        val _ = grid.updateRestrictedParcel(
            localId = 8,
            banLineKind = BanLineKind.PAY_TO_ENTER_GREEN,
            aabbMin = Vec3(80f, 40f, 0f),
            aabbMax = Vec3(84f, 44f, 0f),
        )
        val snap = grid.snapshot()

        // 1. HIDE emits no ban lines.
        val hidden = ParcelOverlayGeometry.build(
            snapshot = snap,
            heightmap = hm,
            showPropertyLines = false,
            showLandOwners = false,
            banLineMode = BanLineMode.HIDE,
            avatarPos = Vec3(42f, 42f, 22f),
        )
        assertNull(hidden.noEntryBanLines)
        assertNull(hidden.payToEnterBanLines)

        // 2. ON_PROXIMITY near cell (10, 10) emits yellow 40m walls (4 exterior edges = 16 verts), not distant green cell.
        val nearYellow = ParcelOverlayGeometry.build(
            snapshot = snap,
            heightmap = hm,
            showPropertyLines = false,
            showLandOwners = false,
            banLineMode = BanLineMode.ON_PROXIMITY,
            avatarPos = Vec3(38f, 42f, 22f),
        )
        val yellowLayer = nearYellow.noEntryBanLines
        assertNotNull(yellowLayer)
        assertNull(nearYellow.payToEnterBanLines)
        assertEquals(16, yellowLayer!!.face.vertexCount)

        // Check vertical extent is 40m above ground offset.
        var minZ = Float.POSITIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (v in 0 until yellowLayer.face.vertexCount) {
            val z = yellowLayer.face.positions[v * 3 + 2]
            if (z < minZ) minZ = z
            if (z > maxZ) maxZ = z
        }
        assertEquals(21f + ParcelOverlayGeometry.DEFAULT_BAN_LINE_GROUND_OFFSET_METERS, minZ, 0.001f)
        assertEquals(minZ + ParcelOverlayGeometry.DEFAULT_BAN_LINE_HEIGHT_METERS, maxZ, 0.001f)

        // 3. ON_COLLISION at 10m away emits nothing, but at 1m from border emits fence.
        val farCollision = ParcelOverlayGeometry.build(
            snapshot = snap,
            heightmap = hm,
            showPropertyLines = false,
            showLandOwners = false,
            banLineMode = BanLineMode.ON_COLLISION,
            avatarPos = Vec3(30f, 42f, 22f),
        )
        assertNull(farCollision.noEntryBanLines)

        val closeCollision = ParcelOverlayGeometry.build(
            snapshot = snap,
            heightmap = hm,
            showPropertyLines = false,
            showLandOwners = false,
            banLineMode = BanLineMode.ON_COLLISION,
            avatarPos = Vec3(79f, 42f, 22f),
        )
        assertNotNull(closeCollision.payToEnterBanLines)
    }

    @Test
    fun collisionQuantizationInvalidatesWithinSingle4mParcelCell() {
        // Avatar enters cell cx=9 ([36..40)) at x=36.1 (3.9m from x=40 border, outside 3.5m radius)
        // and walks to x=36.6 (3.4m from border, inside 3.5m radius) without leaving the 4m cell.
        val outsideBucket = ParcelOverlayGeometry.quantizeAvatarCoord(36.1f, BanLineMode.ON_COLLISION)
        val insideBucket = ParcelOverlayGeometry.quantizeAvatarCoord(36.6f, BanLineMode.ON_COLLISION)
        assertTrue(
            "Expected distinct collision quantization buckets within a 4m cell ($outsideBucket vs $insideBucket)",
            outsideBucket != insideBucket,
        )
        assertTrue(
            ParcelOverlayGeometry.avatarQuantizationStepMeters(BanLineMode.ON_COLLISION) <
                ParcelOverlayGeometry.DEFAULT_COLLISION_RADIUS_METERS,
        )
        assertEquals(-1, ParcelOverlayGeometry.quantizeAvatarCoord(36.6f, BanLineMode.HIDE))
    }
}
