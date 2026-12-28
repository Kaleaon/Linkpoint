package app.linkpoint.core

import app.linkpoint.core.scene.AssetBlacklistCodec
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AssetBlacklistStoreTest {
    private fun prim(
        localId: Long,
        fullId: UUID = UUID(0L, localId),
        parentId: Long = 0L,
        pos: Vec3 = Vec3(10f, 10f, 25f),
        attachmentPoint: Int = 0,
    ): SimObject = SimObject(
        localId = localId,
        fullId = fullId,
        parentId = parentId,
        pcode = PCode.PRIM,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = Vec3(2f, 2f, 2f),
        params = PrimParams(),
        attachmentPoint = attachmentPoint,
    )

    private fun avatar(
        localId: Long,
        fullId: UUID = UUID(1L, localId),
        pos: Vec3 = Vec3(10f, 10f, 25f),
    ): SimObject = SimObject(
        localId = localId,
        fullId = fullId,
        parentId = 0L,
        pcode = PCode.AVATAR,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = Vec3(0.5f, 0.5f, 1.8f),
        params = PrimParams(),
    )

    @Test
    fun temporaryVsPermanentSemanticsAndSelfAvatarGuard() {
        val selfId = UUID.randomUUID()
        val objA = UUID.randomUUID()
        val objB = UUID.randomUUID()
        val store = AssetBlacklistStore()

        // Guardrail: never allow derendering own avatar or ZERO_UUID.
        assertFalse(
            store.addTemporary(
                AssetBlacklistEntry(selfId, "Me", AssetBlacklistType.AVATAR, "Home", 100L),
                selfAvatarId = selfId,
            ),
        )
        assertFalse(
            store.addPermanent(
                AssetBlacklistEntry(selfId, "Me", AssetBlacklistType.AVATAR, "Home", 100L),
                selfAvatarId = selfId,
            ),
        )
        assertFalse(
            store.addPermanent(
                AssetBlacklistEntry(AssetBlacklistStore.ZERO_UUID, "Null", AssetBlacklistType.OBJECT, "Home", 100L),
                selfAvatarId = selfId,
            ),
        )
        assertTrue(store.state.value.isEmpty)

        // Add temporary entry.
        assertTrue(
            store.addTemporary(
                AssetBlacklistEntry(objA, "Sign", AssetBlacklistType.OBJECT, "Photo Studio", 200L),
                selfAvatarId = selfId,
            ),
        )
        assertTrue(store.state.value.isTemporary(objA))
        assertFalse(store.state.value.isPermanent(objA))
        assertTrue(objA in store.state.value)

        // Add permanent entry.
        assertTrue(
            store.addPermanent(
                AssetBlacklistEntry(objB, "Spammer", AssetBlacklistType.OBJECT, "Sandbox", 300L),
                selfAvatarId = selfId,
            ),
        )
        assertTrue(store.state.value.isPermanent(objB))
        assertFalse(store.state.value.isTemporary(objB))

        // Promoting temporary -> permanent moves it out of temporary without duplicating.
        assertTrue(
            store.addPermanent(
                AssetBlacklistEntry(objA, "Sign", AssetBlacklistType.OBJECT, "Photo Studio", 400L),
                selfAvatarId = selfId,
            ),
        )
        assertFalse(store.state.value.isTemporary(objA))
        assertTrue(store.state.value.isPermanent(objA))
        assertEquals(0, store.state.value.temporaryEntries.size)
        assertEquals(2, store.state.value.permanentEntries.size)

        // Re-adding a temporary entry for an already-permanent UUID is a no-op.
        assertFalse(
            store.addTemporary(
                AssetBlacklistEntry(objA, "Sign", AssetBlacklistType.OBJECT, "Photo Studio", 500L),
                selfAvatarId = selfId,
            ),
        )

        // Add a fresh temp entry and verify clearTemporary() leaves permanent entries intact.
        val tempAvatar = UUID.randomUUID()
        assertTrue(
            store.addTemporary(
                AssetBlacklistEntry(tempAvatar, "Passerby", AssetBlacklistType.AVATAR, "Photo Studio", 600L),
                selfAvatarId = selfId,
            ),
        )
        assertTrue(store.clearTemporary())
        assertFalse(tempAvatar in store.state.value)
        assertTrue(objA in store.state.value)
        assertTrue(objB in store.state.value)

        // Removing a permanent entry restores it immediately.
        assertTrue(store.remove(objB))
        assertFalse(objB in store.state.value)
    }

    @Test
    fun childPrimsAndAvatarAttachmentsFollowDerenderedRoots() {
        val selfId = UUID.randomUUID()
        val selfAv = avatar(localId = 1L, fullId = selfId)
        val otherAvId = UUID.randomUUID()
        val otherAv = avatar(localId = 2L, fullId = otherAvId)
        val attRoot = prim(localId = 20L, fullId = UUID.randomUUID(), parentId = otherAv.localId, attachmentPoint = 2)
        val attChild = prim(localId = 21L, fullId = UUID.randomUUID(), parentId = attRoot.localId)

        val rootId = UUID.randomUUID()
        val linkRoot = prim(localId = 100L, fullId = rootId, parentId = 0L)
        val linkChild = prim(localId = 101L, fullId = UUID.randomUUID(), parentId = linkRoot.localId)
        val linkGrandChild = prim(localId = 102L, fullId = UUID.randomUUID(), parentId = linkChild.localId)
        val unrelated = prim(localId = 200L, fullId = UUID.randomUUID(), parentId = 0L)

        val scene = SceneStore().apply {
            putForTest(selfAv)
            putForTest(otherAv)
            putForTest(attRoot)
            putForTest(attChild)
            putForTest(linkRoot)
            putForTest(linkChild)
            putForTest(linkGrandChild)
            putForTest(unrelated)
        }

        val store = AssetBlacklistStore()
        store.addTemporary(AssetBlacklistEntry(rootId, "Grief Prim", AssetBlacklistType.OBJECT, "Plaza", 10L), selfId)
        store.addPermanent(AssetBlacklistEntry(otherAvId, "Bot", AssetBlacklistType.AVATAR, "Plaza", 20L), selfId)

        // Linkset root + all descendants are derendered.
        assertTrue(store.isObjectDerendered(linkRoot, scene, selfId))
        assertTrue(store.isObjectDerendered(linkChild, scene, selfId))
        assertTrue(store.isObjectDerendered(linkGrandChild, scene, selfId))

        // Derendered avatar + its attachment root + attachment child prim are derendered.
        assertTrue(store.isObjectDerendered(otherAv, scene, selfId))
        assertTrue(store.isObjectDerendered(attRoot, scene, selfId))
        assertTrue(store.isObjectDerendered(attChild, scene, selfId))

        // Unrelated object and self avatar remain visible.
        assertFalse(store.isObjectDerendered(unrelated, scene, selfId))
        assertFalse(store.isObjectDerendered(selfAv, scene, selfId))

        // Even if someone passes selfId directly in a raw set, static guard refuses to derender self.
        assertFalse(AssetBlacklistStore.isObjectDerendered(selfAv, scene, setOf(selfId), selfId))

        // Removing root restores root + children immediately.
        assertTrue(store.remove(rootId))
        assertFalse(store.isObjectDerendered(linkRoot, scene, selfId))
        assertFalse(store.isObjectDerendered(linkChild, scene, selfId))
        assertFalse(store.isObjectDerendered(linkGrandChild, scene, selfId))
    }

    @Test
    fun codecRoundTripsAllTypesAndIgnoresMalformedOrZeroEntries() {
        val e1 = AssetBlacklistEntry(UUID.randomUUID(), "Prim \"A\"\nLine2", AssetBlacklistType.OBJECT, "Region Alpha", 1_700_000_001L)
        val e2 = AssetBlacklistEntry(UUID.randomUUID(), "Resident B", AssetBlacklistType.AVATAR, "Region Beta", 1_700_000_002L)
        val e3 = AssetBlacklistEntry(UUID.randomUUID(), "Tex C", AssetBlacklistType.TEXTURE, "Region Gamma", 1_700_000_003L)
        val e4 = AssetBlacklistEntry(UUID.randomUUID(), "Sound D", AssetBlacklistType.SOUND, "Region Delta", 1_700_000_004L)

        val encoded = AssetBlacklistCodec.encode(listOf(e1, e2, e3, e4))
        val decoded = AssetBlacklistCodec.decode(encoded)
        assertEquals(listOf(e1, e2, e3, e4), decoded)

        // Malformed JSON degrades gracefully to empty list.
        assertTrue(AssetBlacklistCodec.decode("not-json").isEmpty())
        assertTrue(AssetBlacklistCodec.decode(null).isEmpty())

        // Zero UUIDs and duplicate UUIDs are filtered out on decode.
        val dupEncoded = AssetBlacklistCodec.encode(
            listOf(
                AssetBlacklistEntry(AssetBlacklistStore.ZERO_UUID, "Bad", AssetBlacklistType.OBJECT, "R", 1L),
                e1,
                e1.copy(name = "Duplicate"),
            ),
        )
        val dupDecoded = AssetBlacklistCodec.decode(dupEncoded)
        assertEquals(listOf(e1), dupDecoded)
    }

    @Test
    fun worldPickerSkipsDerenderedObjectsChildrenAndAvatars() {
        val frontRootId = UUID.randomUUID()
        val frontRoot = prim(localId = 10L, fullId = frontRootId, pos = Vec3(5f, 0f, 25f))
        val frontChild = prim(localId = 11L, fullId = UUID.randomUUID(), parentId = frontRoot.localId, pos = Vec3(0f, 0f, 0f))
        val backObj = prim(localId = 12L, fullId = UUID.randomUUID(), pos = Vec3(10f, 0f, 25f))

        val scene = SceneStore().apply {
            putForTest(frontRoot)
            putForTest(frontChild)
            putForTest(backObj)
        }
        val ray = Ray3(origin = Vec3(0f, 0f, 25f), dir = Vec3(1f, 0f, 0f))

        // Without blacklist, ray hits the closer front linkset.
        val initialHit = WorldPicker.pick(ray = ray, scene = scene)
        assertNotNull(initialHit)
        assertTrue(initialHit!!.obj.localId == frontRoot.localId || initialHit.obj.localId == frontChild.localId)

        // With frontRootId derendered, both frontRoot and frontChild are skipped and ray hits backObj.
        val filteredHit = WorldPicker.pick(ray = ray, scene = scene, derenderedIds = setOf(frontRootId))
        assertNotNull(filteredHit)
        assertEquals(backObj.localId, filteredHit!!.obj.localId)

        // With backObj also derendered, ray hits nothing.
        val emptyHit = WorldPicker.pick(ray = ray, scene = scene, derenderedIds = setOf(frontRootId, backObj.fullId!!))
        assertNull(emptyHit)
    }
}
