package app.linkpoint.viewer.world

import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.SceneCullingResult
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SharedSceneCullerMouselookHeadRiggedTest {
    private fun primAttachment(
        localId: Long,
        parentId: Long,
        attachmentPoint: Int = 0,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = parentId,
        pcode = PCode.PRIM,
        position = Vec3.ZERO,
        rotation = Quat.IDENTITY,
        scale = Vec3(0.15f, 0.15f, 0.15f),
        params = PrimParams(),
        sculpt = null,
        attachmentPoint = attachmentPoint,
    )

    private fun meshAttachment(
        localId: Long,
        parentId: Long,
        meshAssetId: UUID,
        attachmentPoint: Int,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = parentId,
        pcode = PCode.PRIM,
        position = Vec3.ZERO,
        rotation = Quat.IDENTITY,
        scale = Vec3(0.3f, 0.3f, 0.3f),
        params = PrimParams(),
        sculpt = SculptInfo(assetId = meshAssetId, type = 5),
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
    fun bothCullerOverloadsHideSelfHeadRiggedMeshesOnNonHeadSlotsInHideHeadOnlyMouselook() {
        val selfAv = avatar(localId = 1L)
        val otherAv = avatar(localId = 2L, pos = Vec3(130f, 128f, 25f))

        val headMeshId = UUID(10L, 1L)
        val hairMeshId = UUID(10L, 2L)
        val bodyMeshId = UUID(10L, 3L)

        // Self rigged mesh head on Avatar Center (40) and hair on Pelvis (10)
        val selfHeadOnCenter = meshAttachment(localId = 10L, parentId = selfAv.localId, meshAssetId = headMeshId, attachmentPoint = 40)
        val selfHairOnPelvis = meshAttachment(localId = 11L, parentId = selfAv.localId, meshAssetId = hairMeshId, attachmentPoint = 10)
        // Self mesh body on Avatar Center (40) - not head-rigged, must stay visible
        val selfBodyOnCenter = meshAttachment(localId = 12L, parentId = selfAv.localId, meshAssetId = bodyMeshId, attachmentPoint = 40)
        // Other avatar's rigged mesh head on Avatar Center (40) - must stay visible
        val otherHeadOnCenter = meshAttachment(localId = 20L, parentId = otherAv.localId, meshAssetId = headMeshId, attachmentPoint = 40)

        val scene = SceneStore().apply {
            putForTest(selfAv)
            putForTest(otherAv)
            putForTest(selfHeadOnCenter)
            putForTest(selfHairOnPelvis)
            putForTest(selfBodyOnCenter)
            putForTest(otherHeadOnCenter)
        }

        val headRiggedIds = setOf(headMeshId, hairMeshId)
        val isHeadRigged: (UUID) -> Boolean = { it in headRiggedIds }
        val hideHead = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.HIDE_HEAD_ONLY)
        val showAll = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.SHOW_ALL)
        val isolatedHead = hideHead.copy(isolatedLocalId = selfHeadOnCenter.localId)

        fun collectBoth(filter: RenderDebugFilter, isMouselook: Boolean): Pair<Set<Long>, Set<Long>> {
            val indexed = SharedSceneCuller.collectCandidates(
                scene = scene,
                camX = 126f,
                camY = 128f,
                camZ = 26f,
                drawDistanceMeters = 128f,
                culler = null,
                filter = filter,
                selfLocalId = selfAv.localId,
                isMouselook = isMouselook,
                waterHiddenLocalIds = emptySet(),
                isJellyDolled = { false },
                isHeadRiggedMesh = isHeadRigged,
            ).candidates.map { it.obj.localId }.toSet()

            val linear = SharedSceneCuller.collectCandidates(
                all = scene.snapshot(),
                scene = scene,
                camX = 126f,
                camY = 128f,
                camZ = 26f,
                drawDistanceMeters = 128f,
                culler = null,
                filter = filter,
                selfLocalId = selfAv.localId,
                isMouselook = isMouselook,
                waterHiddenLocalIds = emptySet(),
                isJellyDolled = { false },
                isHeadRiggedMesh = isHeadRigged,
            ).candidates.map { it.obj.localId }.toSet()

            return indexed to linear
        }

        // HIDE_HEAD_ONLY in mouselook: hide self rigged head/hair, keep self body and other avatar's head.
        val (indexedHide, linearHide) = collectBoth(hideHead, isMouselook = true)
        for (ids in listOf(indexedHide, linearHide)) {
            assertFalse("Self head-rigged mesh on Avatar Center must be hidden", selfHeadOnCenter.localId in ids)
            assertFalse("Self head-rigged hair on Pelvis must be hidden", selfHairOnPelvis.localId in ids)
            assertTrue("Self non-head mesh body on Avatar Center must stay visible", selfBodyOnCenter.localId in ids)
            assertTrue("Other avatar's head-rigged mesh must stay visible", otherHeadOnCenter.localId in ids)
        }

        // Outside mouselook: self rigged head/hair stay visible.
        val (indexedThirdPerson, linearThirdPerson) = collectBoth(hideHead, isMouselook = false)
        for (ids in listOf(indexedThirdPerson, linearThirdPerson)) {
            assertTrue(selfHeadOnCenter.localId in ids)
            assertTrue(selfHairOnPelvis.localId in ids)
            assertTrue(selfBodyOnCenter.localId in ids)
        }

        // SHOW_ALL in mouselook: self rigged head/hair stay visible.
        val (indexedShowAll, linearShowAll) = collectBoth(showAll, isMouselook = true)
        for (ids in listOf(indexedShowAll, linearShowAll)) {
            assertTrue(selfHeadOnCenter.localId in ids)
            assertTrue(selfHairOnPelvis.localId in ids)
            assertTrue(selfBodyOnCenter.localId in ids)
        }

        // isolatedLocalId overrides HIDE_HEAD_ONLY even for self head-rigged mesh in mouselook.
        val (indexedIsolated, linearIsolated) = collectBoth(isolatedHead, isMouselook = true)
        for (ids in listOf(indexedIsolated, linearIsolated)) {
            assertTrue(selfHeadOnCenter.localId in ids)
            assertFalse(selfBodyOnCenter.localId in ids)
        }
    }

    @Test
    fun backgroundFramePrepWorkerInvalidatesCacheWhenMeshDecodeVersionAdvances() {
        val cam = Vec3(128f, 128f, 25f)
        val filter = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.HIDE_HEAD_ONLY)
        val prepared = BackgroundFramePrepWorker.PreparedScene(
            sceneVersion = 10L,
            camPos = cam,
            drawDistanceMeters = 128f,
            isMouselook = true,
            filter = filter,
            selfLocalId = 1L,
            meshDecodeVersion = 5L,
            culling = SceneCullingResult(emptyList(), 0, 0, 0, emptySet()),
        )
        assertTrue(prepared.matches(10L, cam, 128f, true, filter, 1L, meshDecodeVersion = 5L))
        assertFalse(prepared.matches(10L, cam, 128f, true, filter, 1L, meshDecodeVersion = 6L))

        val selfAv = avatar(localId = 1L)
        val headMeshId = UUID(20L, 1L)
        val selfHead = meshAttachment(localId = 10L, parentId = selfAv.localId, meshAssetId = headMeshId, attachmentPoint = 40)
        val scene = SceneStore().apply {
            putForTest(selfAv)
            putForTest(selfHead)
        }
        val worker = BackgroundFramePrepWorker("test-head-rigged-prep")
        try {
            worker.schedule(
                scene = scene,
                camPos = cam,
                drawDistanceMeters = 128f,
                culler = null,
                filter = filter,
                selfLocalId = selfAv.localId,
                isMouselook = true,
                waterHiddenLocalIds = emptySet(),
                isJellyDolledSnapshot = emptySet(),
                meshDecodeVersion = 1L,
                isHeadRiggedMesh = { it == headMeshId },
            )
            assertTrue(worker.awaitIdleForTest(2_000L))
            val fresh = worker.consumeIfFresh(
                sceneVersion = scene.structuralVersion,
                camPos = cam,
                drawDistanceMeters = 128f,
                isMouselook = true,
                filter = filter,
                selfLocalId = selfAv.localId,
                meshDecodeVersion = 1L,
            )
            assertNotNull("Expected prepared scene to be consumable at matching meshDecodeVersion", fresh)
            assertFalse(
                "Background worker must forward isHeadRiggedMesh and hide self head-rigged mesh",
                fresh!!.candidates.any { it.obj.localId == selfHead.localId },
            )

            // Reschedule at version 1 and verify consumeIfFresh rejects version 2.
            worker.schedule(
                scene = scene,
                camPos = cam,
                drawDistanceMeters = 128f,
                culler = null,
                filter = filter,
                selfLocalId = selfAv.localId,
                isMouselook = true,
                waterHiddenLocalIds = emptySet(),
                isJellyDolledSnapshot = emptySet(),
                meshDecodeVersion = 1L,
                isHeadRiggedMesh = { false },
            )
            assertTrue(worker.awaitIdleForTest(2_000L))
            assertNull(
                "Advancing meshDecodeVersion must invalidate cached prepared scene",
                worker.consumeIfFresh(
                    sceneVersion = scene.structuralVersion,
                    camPos = cam,
                    drawDistanceMeters = 128f,
                    isMouselook = true,
                    filter = filter,
                    selfLocalId = selfAv.localId,
                    meshDecodeVersion = 2L,
                ),
            )
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun headRiggedAttachmentRootIdsClassifiesMultiPrimLinksetsAndRespectsMouselook() {
        val selfAv = avatar(localId = 1L)
        val headMeshId = UUID(30L, 1L)
        val eyeMeshId = UUID(30L, 2L)
        val bodyMeshId = UUID(30L, 3L)

        // Linkset 1: rigged root + unrigged prim child + unrigged mesh child on Avatar Center (40)
        val riggedRoot = meshAttachment(localId = 100L, parentId = selfAv.localId, meshAssetId = headMeshId, attachmentPoint = 40)
        val unriggedPrimChild = primAttachment(localId = 101L, parentId = riggedRoot.localId)
        val unriggedMeshChild = meshAttachment(localId = 102L, parentId = riggedRoot.localId, meshAssetId = eyeMeshId, attachmentPoint = 0)

        // Linkset 2: unrigged prim root + rigged mesh child + unrigged sibling on Chest (1)
        val unriggedRoot = primAttachment(localId = 200L, parentId = selfAv.localId, attachmentPoint = 1)
        val riggedChild = meshAttachment(localId = 201L, parentId = unriggedRoot.localId, meshAssetId = headMeshId, attachmentPoint = 0)
        val unriggedSibling = primAttachment(localId = 202L, parentId = unriggedRoot.localId)

        // Linkset 3: separate non-head linkset on Avatar Center (40)
        val bodyRoot = meshAttachment(localId = 300L, parentId = selfAv.localId, meshAssetId = bodyMeshId, attachmentPoint = 40)
        val bodyChild = primAttachment(localId = 301L, parentId = bodyRoot.localId)

        val scene = SceneStore().apply {
            putForTest(selfAv)
            putForTest(riggedRoot)
            putForTest(unriggedPrimChild)
            putForTest(unriggedMeshChild)
            putForTest(unriggedRoot)
            putForTest(riggedChild)
            putForTest(unriggedSibling)
            putForTest(bodyRoot)
            putForTest(bodyChild)
        }

        val bodyAtts = scene.bodyAttachmentsOf(selfAv.localId)
        val isHeadRigged: (UUID) -> Boolean = { it == headMeshId }

        assertEquals(
            "Outside mouselook, helper must return emptySet",
            emptySet<Long>(),
            SharedSceneCuller.headRiggedAttachmentRootIds(
                bodyAttachments = bodyAtts,
                scene = scene,
                isMouselook = false,
                isHeadRiggedMesh = isHeadRigged,
            ),
        )

        assertEquals(
            "When no mesh is head-rigged, helper must return emptySet",
            emptySet<Long>(),
            SharedSceneCuller.headRiggedAttachmentRootIds(
                bodyAttachments = bodyAtts,
                scene = scene,
                isMouselook = true,
                isHeadRiggedMesh = { false },
            ),
        )

        assertEquals(
            "Helper must return root IDs for both rigged-root and rigged-child linksets only",
            setOf(riggedRoot.localId, unriggedRoot.localId),
            SharedSceneCuller.headRiggedAttachmentRootIds(
                bodyAttachments = bodyAtts,
                scene = scene,
                isMouselook = true,
                isHeadRiggedMesh = isHeadRigged,
            ),
        )
    }

    @Test
    fun bothCullerOverloadsPropagateHeadRiggedStatusAcrossMultiPrimLinksets() {
        val selfAv = avatar(localId = 1L)
        val otherAv = avatar(localId = 2L, pos = Vec3(130f, 128f, 25f))

        val headMeshId = UUID(40L, 1L)
        val unriggedEyeMeshId = UUID(40L, 2L)
        val bodyMeshId = UUID(40L, 3L)

        // Self linkset A (Avatar Center = 40): rigged root + unrigged prim child + unrigged mesh child
        val riggedRoot = meshAttachment(localId = 100L, parentId = selfAv.localId, meshAssetId = headMeshId, attachmentPoint = 40)
        val riggedRootPrimChild = primAttachment(localId = 101L, parentId = riggedRoot.localId)
        val riggedRootMeshChild = meshAttachment(localId = 102L, parentId = riggedRoot.localId, meshAssetId = unriggedEyeMeshId, attachmentPoint = 0)

        // Self linkset B (Chest = 1): unrigged prim root + rigged child + unrigged sibling
        val unriggedRoot = primAttachment(localId = 200L, parentId = selfAv.localId, attachmentPoint = 1)
        val riggedChild = meshAttachment(localId = 201L, parentId = unriggedRoot.localId, meshAssetId = headMeshId, attachmentPoint = 0)
        val unriggedSibling = primAttachment(localId = 202L, parentId = unriggedRoot.localId)

        // Self separate non-head linkset on same slot (Avatar Center = 40): must stay visible
        val bodyRoot = meshAttachment(localId = 300L, parentId = selfAv.localId, meshAssetId = bodyMeshId, attachmentPoint = 40)
        val bodyChild = primAttachment(localId = 301L, parentId = bodyRoot.localId)

        // Other avatar's multi-prim head-rigged linkset on Avatar Center (40): must stay visible
        val otherHeadRoot = primAttachment(localId = 400L, parentId = otherAv.localId, attachmentPoint = 40)
        val otherHeadChild = meshAttachment(localId = 401L, parentId = otherHeadRoot.localId, meshAssetId = headMeshId, attachmentPoint = 0)
        val otherHeadSibling = primAttachment(localId = 402L, parentId = otherHeadRoot.localId)

        val scene = SceneStore().apply {
            putForTest(selfAv)
            putForTest(otherAv)
            putForTest(riggedRoot)
            putForTest(riggedRootPrimChild)
            putForTest(riggedRootMeshChild)
            putForTest(unriggedRoot)
            putForTest(riggedChild)
            putForTest(unriggedSibling)
            putForTest(bodyRoot)
            putForTest(bodyChild)
            putForTest(otherHeadRoot)
            putForTest(otherHeadChild)
            putForTest(otherHeadSibling)
        }

        val isHeadRigged: (UUID) -> Boolean = { it == headMeshId }
        val hideHead = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.HIDE_HEAD_ONLY)
        val showAll = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.SHOW_ALL)

        fun collectBoth(filter: RenderDebugFilter, isMouselook: Boolean): Pair<Set<Long>, Set<Long>> {
            val indexed = SharedSceneCuller.collectCandidates(
                scene = scene,
                camX = 126f,
                camY = 128f,
                camZ = 26f,
                drawDistanceMeters = 128f,
                culler = null,
                filter = filter,
                selfLocalId = selfAv.localId,
                isMouselook = isMouselook,
                waterHiddenLocalIds = emptySet(),
                isJellyDolled = { false },
                isHeadRiggedMesh = isHeadRigged,
            ).candidates.map { it.obj.localId }.toSet()

            val linear = SharedSceneCuller.collectCandidates(
                all = scene.snapshot(),
                scene = scene,
                camX = 126f,
                camY = 128f,
                camZ = 26f,
                drawDistanceMeters = 128f,
                culler = null,
                filter = filter,
                selfLocalId = selfAv.localId,
                isMouselook = isMouselook,
                waterHiddenLocalIds = emptySet(),
                isJellyDolled = { false },
                isHeadRiggedMesh = isHeadRigged,
            ).candidates.map { it.obj.localId }.toSet()

            return indexed to linear
        }

        // HIDE_HEAD_ONLY in mouselook: hide all prims of both self head-rigged linksets,
        // keep separate non-head attachment on same slot and other avatar's linkset.
        val (indexedHide, linearHide) = collectBoth(hideHead, isMouselook = true)
        for (ids in listOf(indexedHide, linearHide)) {
            assertFalse("Rigged root must be hidden", riggedRoot.localId in ids)
            assertFalse("Unrigged prim child of rigged root must be hidden", riggedRootPrimChild.localId in ids)
            assertFalse("Unrigged mesh child of rigged root must be hidden", riggedRootMeshChild.localId in ids)

            assertFalse("Unrigged root of rigged-child linkset must be hidden", unriggedRoot.localId in ids)
            assertFalse("Rigged child must be hidden", riggedChild.localId in ids)
            assertFalse("Unrigged sibling of rigged child must be hidden", unriggedSibling.localId in ids)

            assertTrue("Separate non-head root on same slot must stay visible", bodyRoot.localId in ids)
            assertTrue("Separate non-head child on same slot must stay visible", bodyChild.localId in ids)

            assertTrue("Other avatar's linkset root must stay visible", otherHeadRoot.localId in ids)
            assertTrue("Other avatar's rigged child must stay visible", otherHeadChild.localId in ids)
            assertTrue("Other avatar's unrigged sibling must stay visible", otherHeadSibling.localId in ids)
        }

        // Outside mouselook: all self linkset prims stay visible.
        val (indexedThirdPerson, linearThirdPerson) = collectBoth(hideHead, isMouselook = false)
        for (ids in listOf(indexedThirdPerson, linearThirdPerson)) {
            assertTrue(riggedRoot.localId in ids)
            assertTrue(riggedRootPrimChild.localId in ids)
            assertTrue(riggedRootMeshChild.localId in ids)
            assertTrue(unriggedRoot.localId in ids)
            assertTrue(riggedChild.localId in ids)
            assertTrue(unriggedSibling.localId in ids)
        }

        // SHOW_ALL in mouselook: all self linkset prims stay visible.
        val (indexedShowAll, linearShowAll) = collectBoth(showAll, isMouselook = true)
        for (ids in listOf(indexedShowAll, linearShowAll)) {
            assertTrue(riggedRoot.localId in ids)
            assertTrue(riggedRootPrimChild.localId in ids)
            assertTrue(riggedRootMeshChild.localId in ids)
            assertTrue(unriggedRoot.localId in ids)
            assertTrue(riggedChild.localId in ids)
            assertTrue(unriggedSibling.localId in ids)
        }

        // isolatedLocalId overrides HIDE_HEAD_ONLY even for an unrigged sibling in a head-rigged linkset.
        val isolatedSibling = hideHead.copy(isolatedLocalId = unriggedSibling.localId)
        val (indexedIsolated, linearIsolated) = collectBoth(isolatedSibling, isMouselook = true)
        for (ids in listOf(indexedIsolated, linearIsolated)) {
            assertEquals(setOf(unriggedSibling.localId), ids)
        }
    }
}
