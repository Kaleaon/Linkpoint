package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
