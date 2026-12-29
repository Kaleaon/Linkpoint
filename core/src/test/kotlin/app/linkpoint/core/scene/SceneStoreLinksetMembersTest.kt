package app.linkpoint.core.scene

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SceneStoreLinksetMembersTest {

    private fun prim(
        localId: Long,
        parentId: Long = 0L,
        isAvatar: Boolean = false,
        attachmentPoint: Int = 0,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = parentId,
        pcode = if (isAvatar) 47 else 9,
        attachmentPoint = attachmentPoint,
        position = Vec3(localId.toFloat(), 0f, 0f),
        scale = Vec3(1f, 1f, 1f),
        rotation = Quat.IDENTITY,
    )

    @Test
    fun unlinkedPrimReturnsSelfAsRootAndSingleMember() {
        val store = SceneStore()
        val single = prim(localId = 10L)
        store.putForTest(single)

        assertEquals(10L, store.linksetRoot(single)?.localId)
        assertEquals(listOf(10L), store.linksetMembers(single).map { it.localId })
    }

    @Test
    fun multiPrimLinksetReturnsRootFirstThenDescendantsSortedByLocalIdAscending() {
        val store = SceneStore()
        val root = prim(localId = 500L)
        val childHigh = prim(localId = 900L, parentId = 500L)
        val childLow = prim(localId = 200L, parentId = 500L)
        val childMid = prim(localId = 600L, parentId = 500L)
        val grandChild = prim(localId = 350L, parentId = 900L)

        // Insert in non-sorted order
        store.putForTest(childHigh)
        store.putForTest(root)
        store.putForTest(grandChild)
        store.putForTest(childLow)
        store.putForTest(childMid)

        val expectedOrder = listOf(500L, 200L, 350L, 600L, 900L)
        assertEquals(500L, store.linksetRoot(root)?.localId)
        assertEquals(500L, store.linksetRoot(childHigh)?.localId)
        assertEquals(500L, store.linksetRoot(grandChild)?.localId)

        assertEquals(expectedOrder, store.linksetMembers(root).map { it.localId })
        assertEquals(expectedOrder, store.linksetMembers(childLow).map { it.localId })
        assertEquals(expectedOrder, store.linksetMembers(grandChild).map { it.localId })
    }

    @Test
    fun wornAttachmentResolvesAttachmentRootAndNeverSelectsAvatar() {
        val store = SceneStore()
        val avatar = prim(localId = 1L, isAvatar = true)
        val attachRoot = prim(localId = 40L, parentId = 1L, attachmentPoint = 2)
        val attachChildB = prim(localId = 80L, parentId = 40L)
        val attachChildA = prim(localId = 25L, parentId = 40L)
        val otherAttachment = prim(localId = 99L, parentId = 1L, attachmentPoint = 5)

        store.putForTest(avatar)
        store.putForTest(attachRoot)
        store.putForTest(attachChildB)
        store.putForTest(attachChildA)
        store.putForTest(otherAttachment)

        assertEquals(40L, store.linksetRoot(attachChildB)?.localId)
        assertEquals(40L, store.linksetRoot(attachRoot)?.localId)
        assertNull(store.linksetRoot(avatar))
        assertEquals(emptyList<Long>(), store.linksetMembers(avatar).map { it.localId })
        assertEquals(listOf(40L, 25L, 80L), store.linksetMembers(attachChildB).map { it.localId })
        assertEquals(listOf(40L, 25L, 80L), store.linksetMembers(attachRoot).map { it.localId })
    }

    @Test
    fun seatedAvatarAndItsAttachmentsAreExcludedFromLinksetMembers() {
        val store = SceneStore()
        val chairRoot = prim(localId = 100L)
        val chairBack = prim(localId = 102L, parentId = 100L)
        val seatedAvatar = prim(localId = 101L, parentId = 100L, isAvatar = true)
        val avatarHat = prim(localId = 103L, parentId = 101L, attachmentPoint = 2)

        store.putForTest(chairRoot)
        store.putForTest(chairBack)
        store.putForTest(seatedAvatar)
        store.putForTest(avatarHat)

        assertEquals(listOf(100L, 102L), store.linksetMembers(chairRoot).map { it.localId })
        assertEquals(listOf(100L, 102L), store.linksetMembers(chairBack).map { it.localId })
    }

    @Test
    fun brokenParentChainFallsBackToSingleSelectedPrim() {
        val store = SceneStore()
        val orphanChild = prim(localId = 77L, parentId = 999L)
        store.putForTest(orphanChild)

        assertNull(store.linksetRoot(orphanChild))
        assertEquals(listOf(77L), store.linksetMembers(orphanChild).map { it.localId })
    }

    @Test
    fun multiPrimAnimeshIndexesMeshChildAtRootWithMaxLinksetRadiusAndKeepsNonMeshChildAtOwnOffset() {
        val store = SceneStore()
        val meshId = UUID(0xB001L, 1L)
        val root = SimObject(
            localId = 500L,
            fullId = UUID(0xB001L, 500L),
            pcode = PCode.PRIM,
            isAnimesh = true,
            position = Vec3(128f, 145f, 25f),
            scale = Vec3(1f, 1f, 1f),
            sculpt = SculptInfo(meshId, type = 5),
        )
        // Mesh child has large scale (6m) and sits at a 40m offset behind the camera.
        val meshChild = SimObject(
            localId = 501L,
            fullId = UUID(0xB001L, 501L),
            parentId = 500L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            position = Vec3(0f, -40f, 0f),
            scale = Vec3(6f, 6f, 6f),
            sculpt = SculptInfo(meshId, type = 5),
        )
        // Non-mesh child prim at the same off-frustum offset stays indexed at its own child transform.
        val boxChild = SimObject(
            localId = 502L,
            fullId = UUID(0xB001L, 502L),
            parentId = 500L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            position = Vec3(0f, -40f, 0f),
            scale = Vec3(1f, 1f, 1f),
        )
        store.putForTest(root)
        store.putForTest(meshChild)
        store.putForTest(boxChild)

        // Spatial bounding radius for root and mesh child reflects max extent of root + children (0.5 * sqrt(108) ~= 5.196m).
        val expectedRadius = 0.5f * meshChild.scale.length()
        assertEquals(expectedRadius, store.spatialBoundingRadius(root), 1e-4f)
        assertEquals(expectedRadius, store.spatialBoundingRadius(meshChild), 1e-4f)
        assertEquals(1f, store.spatialBoundingRadius(boxChild), 1e-4f)

        val camPose = CameraPose(
            eye = Vec3(128f, 128f, 25f),
            center = Vec3(128f, 145f, 25f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        )
        val culler = FrustumCuller.fromCamera(camPose, aspect = 16f / 9f, near = 0.1f, far = 128f)
        val visible = ArrayList<SimObject>()
        store.queryVisibleWorldObjects(
            camX = camPose.eye.x,
            camY = camPose.eye.y,
            camZ = camPose.eye.z,
            maxDistanceMeters = 128f,
            culler = culler,
            outObjects = visible,
        )
        val visibleIds = visible.map { it.localId }.toSet()
        assertTrue("Animesh root must be in visible spatial query", 500L in visibleIds)
        assertTrue("Offset Animesh mesh child must stay indexed at animeshRoot and remain visible", 501L in visibleIds)
        assertFalse("Non-mesh child prim behind camera must be culled at its own offset", 502L in visibleIds)
    }

    @Test
    fun motionAttachmentChangeRemovesObjectAndDescendantsFromSpatialIndex() {
        val store = SceneStore()
        val root = SimObject(
            localId = 600L,
            fullId = UUID(0xC001L, 600L),
            parentId = 0L,
            pcode = PCode.PRIM,
            position = Vec3(128f, 140f, 25f),
            scale = Vec3(1f, 1f, 1f),
            attachmentPoint = 0,
        )
        val child = SimObject(
            localId = 601L,
            fullId = UUID(0xC001L, 601L),
            parentId = 600L,
            pcode = PCode.PRIM,
            position = Vec3(0.5f, 0f, 0f),
            scale = Vec3(1f, 1f, 1f),
            attachmentPoint = 0,
        )
        store.putForTest(root)
        store.putForTest(child)

        assertEquals("Both unattached prims must be in worldSpatialIndex initially", 2, store.spatialIndexSize())

        // Motion update moves root onto an attachment point (Right Hand = 6).
        val attachState = ((6 and 0x0F) shl 4) or ((6 ushr 4) and 0x0F)
        assertTrue(
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(
                        localId = 600L,
                        pos = Vec3(0.1f, 0f, 0f),
                        state = attachState,
                    ),
                ),
            ).isEmpty(),
        )
        assertEquals(6, store.get(600L)?.attachmentPoint)

        assertEquals(
            "Newly attached root and its child must be removed from worldSpatialIndex immediately",
            0,
            store.spatialIndexSize(),
        )
        val visible = ArrayList<SimObject>()
        store.queryVisibleWorldObjects(
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            maxDistanceMeters = 256f,
            culler = null,
            outObjects = visible,
        )
        assertTrue("No newly attached prims should remain in spatial queries", visible.isEmpty())
    }
}
