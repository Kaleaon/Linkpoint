package app.linkpoint.viewer.ui

import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.UUID

class ObjectBuyRootResolutionTest {

    private fun pickHit(
        obj: SimObject,
        fullId: UUID? = obj.fullId,
        faceIndex: Int = 2,
        isAvatar: Boolean = obj.isAvatar,
    ): PickHit = PickHit(
        obj = obj,
        distance = 3.0f,
        worldPoint = Vec3(128f, 128f, 25f),
        localPoint = Vec3.ZERO,
        faceIndex = faceIndex,
        uv = Vec3.ZERO,
        isAvatar = isAvatar,
        fullId = fullId,
    )

    @Test
    fun resolveLinksetRootHitResolvesChildPrimToLinksetRoot() {
        val scene = SceneStore()
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000006001")
        val childId = UUID.fromString("00000000-0000-4000-8000-000000006002")
        val root = SimObject(localId = 6001L, fullId = rootId, pcode = PCode.PRIM)
        val child = SimObject(localId = 6002L, fullId = childId, parentId = root.localId, pcode = PCode.PRIM)
        scene.putForTest(root)
        scene.putForTest(child)

        val childHit = pickHit(obj = child, faceIndex = 4)
        val resolved = resolveLinksetRootHit(scene, childHit, child)

        assertEquals(root.localId, resolved.obj.localId)
        assertEquals(rootId, resolved.fullId)
        assertEquals(-1, resolved.faceIndex)
    }

    @Test
    fun resolveLinksetRootHitKeepsRootPrimHitUnchanged() {
        val scene = SceneStore()
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000006011")
        val root = SimObject(localId = 6011L, fullId = rootId, pcode = PCode.PRIM)
        scene.putForTest(root)

        val rootHit = pickHit(obj = root, faceIndex = 3)
        val resolved = resolveLinksetRootHit(scene, rootHit, root)

        assertSame(rootHit, resolved)
        assertEquals(3, resolved.faceIndex)
    }

    @Test
    fun resolveLinksetRootHitKeepsTappedHitWhenParentChainMissing() {
        val scene = SceneStore()
        val orphanId = UUID.fromString("00000000-0000-4000-8000-000000006021")
        val orphan = SimObject(localId = 6021L, fullId = orphanId, parentId = 99999L, pcode = PCode.PRIM)
        scene.putForTest(orphan)

        val orphanHit = pickHit(obj = orphan, faceIndex = 1)
        val resolved = resolveLinksetRootHit(scene, orphanHit, orphan)

        assertSame(orphanHit, resolved)
        assertEquals(orphan.localId, resolved.obj.localId)
        assertEquals(orphanId, resolved.fullId)
    }

    @Test
    fun resolveLinksetRootHitKeepsAvatarHitUnchanged() {
        val scene = SceneStore()
        val avatarId = UUID.fromString("00000000-0000-4000-8000-000000006031")
        val avatar = SimObject(localId = 6031L, fullId = avatarId, pcode = PCode.AVATAR)
        scene.putForTest(avatar)

        val avatarHit = pickHit(obj = avatar, isAvatar = true, faceIndex = 0)
        val resolved = resolveLinksetRootHit(scene, avatarHit, avatar)

        assertSame(avatarHit, resolved)
    }
}
