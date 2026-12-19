package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.SceneCullingResult
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SharedSceneCullerBlacklistTest {
    private fun prim(
        localId: Long,
        fullId: UUID = UUID(0L, localId),
        parentId: Long = 0L,
        pos: Vec3 = Vec3(128f, 128f, 25f),
        attachmentPoint: Int = 0,
    ): SimObject = SimObject(
        localId = localId,
        fullId = fullId,
        parentId = parentId,
        pcode = PCode.PRIM,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = Vec3(1f, 1f, 1f),
        params = PrimParams(),
        attachmentPoint = attachmentPoint,
    )

    private fun avatar(
        localId: Long,
        fullId: UUID = UUID(1L, localId),
        pos: Vec3 = Vec3(128f, 128f, 25f),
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
    fun bothCullerOverloadsExcludeDerenderedObjectsChildrenAndAvatarsAndRestoreImmediately() {
        val selfId = UUID.randomUUID()
        val selfAv = avatar(localId = 1L, fullId = selfId)
        val otherAvId = UUID.randomUUID()
        val otherAv = avatar(localId = 2L, fullId = otherAvId, pos = Vec3(130f, 128f, 25f))
        val otherAtt = prim(localId = 3L, fullId = UUID.randomUUID(), parentId = otherAv.localId, pos = Vec3.ZERO, attachmentPoint = 2)

        val rootId = UUID.randomUUID()
        val worldRoot = prim(localId = 10L, fullId = rootId, pos = Vec3(132f, 128f, 25f))
        val worldChild = prim(localId = 11L, fullId = UUID.randomUUID(), parentId = worldRoot.localId, pos = Vec3(0f, 1f, 0f))
        val visibleObj = prim(localId = 12L, fullId = UUID.randomUUID(), pos = Vec3(134f, 128f, 25f))

        val scene = SceneStore().apply {
            putForTest(selfAv)
            putForTest(otherAv)
            putForTest(otherAtt)
            putForTest(worldRoot)
            putForTest(worldChild)
            putForTest(visibleObj)
        }
        val filter = RenderDebugFilter()
        val derendered = setOf(rootId, otherAvId, selfId) // selfId must be ignored by guardrail

        // Indexed octree overload
        val indexed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 126f,
            camY = 128f,
            camZ = 26f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = selfAv.localId,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            derenderedIds = derendered,
            selfAvatarId = selfId,
        )
        val indexedIds = indexed.candidates.map { it.obj.localId }.toSet()
        assertTrue(selfAv.localId in indexedIds)
        assertTrue(visibleObj.localId in indexedIds)
        assertFalse(otherAv.localId in indexedIds)
        assertFalse(otherAtt.localId in indexedIds)
        assertFalse(worldRoot.localId in indexedIds)
        assertFalse(worldChild.localId in indexedIds)

        // List-scan overload
        val scanned = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 126f,
            camY = 128f,
            camZ = 26f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = selfAv.localId,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            derenderedIds = derendered,
            selfAvatarId = selfId,
        )
        val scannedIds = scanned.candidates.map { it.obj.localId }.toSet()
        assertTrue(selfAv.localId in scannedIds)
        assertTrue(visibleObj.localId in scannedIds)
        assertFalse(otherAv.localId in scannedIds)
        assertFalse(otherAtt.localId in scannedIds)
        assertFalse(worldRoot.localId in scannedIds)
        assertFalse(worldChild.localId in scannedIds)

        // Removing from blacklist restores visibility immediately on next pass.
        val restored = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 126f,
            camY = 128f,
            camZ = 26f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = selfAv.localId,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            derenderedIds = emptySet(),
            selfAvatarId = selfId,
        )
        val restoredIds = restored.candidates.map { it.obj.localId }.toSet()
        assertTrue(otherAv.localId in restoredIds)
        assertTrue(otherAtt.localId in restoredIds)
        assertTrue(worldRoot.localId in restoredIds)
        assertTrue(worldChild.localId in restoredIds)
    }

    @Test
    fun preparedSceneCacheInvalidatesWhenBlacklistVersionChanges() {
        val cam = Vec3(128f, 128f, 25f)
        val filter = RenderDebugFilter()
        val prepared = BackgroundFramePrepWorker.PreparedScene(
            sceneVersion = 42L,
            camPos = cam,
            drawDistanceMeters = 128f,
            isMouselook = false,
            filter = filter,
            selfLocalId = 1L,
            blacklistVersion = 3L,
            culling = SceneCullingResult(emptyList(), 0, 0, 0, emptySet()),
        )
        assertTrue(prepared.matches(42L, cam, 128f, false, filter, 1L, blacklistVersion = 3L))
        assertFalse(prepared.matches(42L, cam, 128f, false, filter, 1L, blacklistVersion = 4L))
    }
}
