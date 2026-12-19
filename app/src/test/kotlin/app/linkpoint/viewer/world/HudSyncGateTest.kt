package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.HudExtents
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.SharedHudPassCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.util.UUID

class HudSyncGateTest {

    private class SimulatedHudMember(
        val localId: Long,
        faceCount: Int = 1,
    ) {
        val desiredBase = arrayOfNulls<UUID>(faceCount)
        val desiredNormal = arrayOfNulls<UUID>(faceCount)
        val desiredMr = arrayOfNulls<UUID>(faceCount)
        val desiredEmissive = arrayOfNulls<UUID>(faceCount)
        val appliedPreview = BooleanArray(faceCount)
        val appliedPbrPreview = BooleanArray(faceCount)
    }

    private class SimulatedHudSlot(
        val hudId: Long,
        val members: HashMap<Long, SimulatedHudMember> = HashMap(),
        var extents: HudExtents? = null,
        var fingerprint: Int = 0,
        var incomplete: Boolean = false,
        var hasPendingTextures: Boolean = false,
        var motionDirty: Boolean = false,
        val layoutState: HudSlotLayoutState = HudSlotLayoutState(),
    )

    private class SyncCounters {
        var membersWalks = 0
        var fingerprintCalls = 0
        var rebuilds = 0
        var setTransformCalls = 0
        var refreshTextureCalls = 0
        var snapshotPublishes = 0

        fun reset() {
            membersWalks = 0
            fingerprintCalls = 0
            rebuilds = 0
            setTransformCalls = 0
            refreshTextureCalls = 0
            snapshotPublishes = 0
        }
    }

    /**
     * Pure-JVM harness that runs the exact [HudSyncGate] + [HudSlotLayoutState] sync loop used by
     * [HudRenderer.sync] against a real [SceneStore] and [SharedHudPassCoordinator].
     */
    private class HudSyncHarness(
        val scene: SceneStore,
        val hudState: MultiHudState,
        val resolvedMaterials: MutableSet<UUID> = HashSet(),
        val incompleteHudIds: MutableSet<Long> = HashSet(),
    ) {
        val gate = HudSyncGate()
        val slots = LinkedHashMap<Long, SimulatedHudSlot>()
        val counters = SyncCounters()
        var aspect: Float = 16f / 9f

        private val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = { null },
            touchObject = { _, _, _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { _, _ -> null },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { 2.0f },
            geometrySignature = { it.params.hashCode() },
        )

        var onRefreshTextures: (SimulatedHudMember, SimObject) -> Unit = { _, _ -> }

        fun sync(
            structuralVersion: Long = scene.structuralVersion,
            motionBatch: SceneStore.MotionDirtyBatch = SceneStore.MotionDirtyBatch.EMPTY,
            mediaFrameCreated: Boolean = false,
            allowStreamPoll: Boolean = false,
        ) {
            val visibleIds = hudState.visibleHudIds
            val hudStateRevision = hudState.stateRevision
            if (visibleIds.isEmpty()) {
                if (slots.isNotEmpty()) {
                    slots.clear()
                    counters.snapshotPublishes++
                }
                gate.recordIdleEmpty(structuralVersion, hudStateRevision, aspect)
                return
            }

            val motionOverflow = motionBatch.overflowed
            var anyMotionHit = false
            if (!motionOverflow && motionBatch.localIds.isNotEmpty() && slots.isNotEmpty()) {
                val dirtyIds = motionBatch.localIds
                for (i in dirtyIds.indices) {
                    val dirtyId = dirtyIds[i]
                    for (slot in slots.values) {
                        if (!slot.motionDirty && (slot.hudId == dirtyId || slot.members.containsKey(dirtyId))) {
                            slot.motionDirty = true
                            anyMotionHit = true
                        }
                    }
                }
            }

            if (!gate.shouldRunSync(
                    structuralVersion = structuralVersion,
                    hudStateRevision = hudStateRevision,
                    aspect = aspect,
                    mediaFrameCreated = mediaFrameCreated,
                    allowStreamPoll = allowStreamPoll,
                    motionOverflow = motionOverflow,
                    anyMotionHit = anyMotionHit,
                )
            ) {
                return
            }

            var snapshotsDirty = gate.hudStateChanged && visibleIds != gate.lastVisibleIds
            if (gate.hudStateChanged || gate.structuralChanged) {
                val visibleSet = visibleIds.toHashSet()
                val iter = slots.entries.iterator()
                while (iter.hasNext()) {
                    val (id, _) = iter.next()
                    if (id !in visibleSet || scene.get(id) == null) {
                        iter.remove()
                        snapshotsDirty = true
                    }
                }
            }

            var anyPendingHudAssets = false
            for ((orderIndex, id) in visibleIds.withIndex()) {
                val rootObj = scene.get(id) ?: continue
                val existing = slots[id]
                val slotExisted = existing != null
                val slot = existing ?: SimulatedHudSlot(id).also {
                    slots[id] = it
                    snapshotsDirty = true
                }
                val slotMotionDirty = slot.motionDirty
                slot.motionDirty = false

                var slotRebuilt = false
                if (gate.shouldInspectSlotStructure(
                        slotExisted = slotExisted,
                        slotIncomplete = slot.incomplete,
                        slotHasExtents = slot.extents != null,
                        slotMotionDirty = slotMotionDirty,
                    )
                ) {
                    counters.membersWalks++
                    val ms = scene.members(rootObj)
                    counters.fingerprintCalls++
                    val fp = coordinator.fingerprint(rootObj, ms)
                    if (fp != slot.fingerprint || slot.incomplete || slot.extents == null) {
                        counters.rebuilds++
                        slot.members.clear()
                        slot.layoutState.invalidate()
                        val placements = ms.mapNotNull { o ->
                            scene.relativeTransform(o, rootObj)?.let { (p, r) -> HudPrimPlacement(o, p, r) }
                        }
                        slot.extents = HudLayout.extents(placements)
                        for (p in placements) {
                            slot.members[p.obj.localId] = SimulatedHudMember(p.obj.localId)
                        }
                        slot.incomplete = id in incompleteHudIds
                        slot.fingerprint = fp
                        slotRebuilt = true
                        snapshotsDirty = true
                    }
                }

                val ext = slot.extents ?: continue
                val updatedMatrix = slot.layoutState.updateIfNeeded(
                    extents = ext,
                    transform = hudState.transformFor(id),
                    attachmentPoint = rootObj.attachmentPoint,
                    aspect = aspect,
                    orderIndex = orderIndex,
                )
                if (updatedMatrix != null) {
                    counters.setTransformCalls++
                }

                if (gate.shouldRefreshSlotTextures(slotRebuilt, slot.hasPendingTextures)) {
                    var slotPendingTextures = false
                    for ((localId, member) in slot.members) {
                        val memberObj = scene.get(localId) ?: continue
                        counters.refreshTextureCalls++
                        onRefreshTextures(member, memberObj)
                        if (!slotPendingTextures && HudSyncGate.hasPendingTextures(
                                desiredBase = member.desiredBase,
                                desiredNormal = member.desiredNormal,
                                desiredMr = member.desiredMr,
                                desiredEmissive = member.desiredEmissive,
                                appliedPreview = member.appliedPreview,
                                appliedPbrPreview = member.appliedPbrPreview,
                                materialIds = memberObj.materialIds,
                                isMaterialPresent = { it in resolvedMaterials },
                            )
                        ) {
                            slotPendingTextures = true
                        }
                    }
                    slot.hasPendingTextures = slotPendingTextures
                }

                if (slot.incomplete || slot.hasPendingTextures) {
                    anyPendingHudAssets = true
                }
            }

            if (snapshotsDirty) {
                counters.snapshotPublishes++
            }

            gate.finishSync(
                structuralVersion = structuralVersion,
                hudStateRevision = hudStateRevision,
                aspect = aspect,
                visibleIds = visibleIds,
                anyPendingHudAssets = anyPendingHudAssets,
            )
        }
    }

    private fun buildHudLinkset(
        scene: SceneStore,
        rootLocalId: Long,
        childCount: Int,
        attachmentPoint: Int = AttachmentPoint.HUD_CENTER,
        materialIds: List<UUID> = emptyList(),
    ): SimObject {
        val tex = TextureEntry(
            default = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
            faces = emptyMap(),
        )
        val root = SimObject(
            localId = rootLocalId,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = attachmentPoint,
            position = Vec3(0f, 0f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.05f, 0.4f, 0.4f),
            textures = tex,
            materialIds = materialIds,
        )
        scene.putForTest(root)
        for (i in 1..childCount) {
            val child = SimObject(
                localId = rootLocalId + i,
                fullId = UUID.randomUUID(),
                parentId = rootLocalId,
                pcode = PCode.PRIM,
                position = Vec3(0f, (i % 10) * 0.05f - 0.25f, (i / 10) * 0.05f - 0.25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(0.02f, 0.04f, 0.04f),
                textures = tex,
            )
            scene.putForTest(child)
        }
        return root
    }

    @Test
    fun `steady-state frames perform zero sync work after initial build`() {
        val scene = SceneStore()
        buildHudLinkset(scene, rootLocalId = 1000L, childCount = 15)
        val hudState = MultiHudState().apply { reconcileWornHuds(listOf(1000L)) }
        val harness = HudSyncHarness(scene, hudState)

        // Initial build frame
        harness.sync(structuralVersion = 1L)
        assertEquals(1, harness.counters.membersWalks)
        assertEquals(1, harness.counters.rebuilds)
        assertEquals(1, harness.counters.setTransformCalls)
        assertEquals(16, harness.counters.refreshTextureCalls)
        assertEquals(1, harness.counters.snapshotPublishes)

        // Consecutive steady-state frames must do zero work
        harness.counters.reset()
        repeat(20) {
            harness.sync(structuralVersion = 1L, allowStreamPoll = (it % 4 == 0))
        }
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.fingerprintCalls)
        assertEquals(0, harness.counters.rebuilds)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(0, harness.counters.refreshTextureCalls)
        assertEquals(0, harness.counters.snapshotPublishes)
    }

    @Test
    fun `each dirty trigger wakes only the intended sync lane`() {
        val scene = SceneStore()
        buildHudLinkset(scene, rootLocalId = 1000L, childCount = 3, attachmentPoint = AttachmentPoint.HUD_TOP_LEFT)
        buildHudLinkset(scene, rootLocalId = 2000L, childCount = 2, attachmentPoint = AttachmentPoint.HUD_BOTTOM_RIGHT)
        val hudState = MultiHudState().apply { reconcileWornHuds(listOf(1000L, 2000L)) }
        val harness = HudSyncHarness(scene, hudState)

        // Initial build
        harness.sync(structuralVersion = 1L)
        harness.counters.reset()

        // 1. MultiHudState.stateRevision (pan/zoom active HUD 2000L): updates ONLY 2000L transform, no members/textures
        hudState.adjustScale(0.25f)
        harness.sync(structuralVersion = 1L)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(1, harness.counters.setTransformCalls)
        assertEquals(0, harness.counters.refreshTextureCalls)
        assertEquals(0, harness.counters.snapshotPublishes)
        harness.counters.reset()

        // 2. Viewport aspect change: updates BOTH slots' transforms, no members/textures
        harness.aspect = 0.5625f
        harness.sync(structuralVersion = 1L)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(2, harness.counters.setTransformCalls)
        assertEquals(0, harness.counters.refreshTextureCalls)
        harness.counters.reset()

        // 3. Unrelated world motionBatch (ID 9999L not in any HUD): O(1) early return, zero work
        harness.sync(
            structuralVersion = 1L,
            motionBatch = SceneStore.MotionDirtyBatch(longArrayOf(9999L), overflowed = false),
        )
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(0, harness.counters.refreshTextureCalls)

        // 4. Child motionBatch hit on HUD 1000L child (1002L): inspects ONLY slot 1000L
        val movedChild = scene.get(1002L)!!.copy(position = Vec3(0f, 0.35f, 0.1f))
        scene.putForTest(movedChild)
        harness.sync(
            structuralVersion = 1L,
            motionBatch = SceneStore.MotionDirtyBatch(longArrayOf(1002L), overflowed = false),
        )
        assertEquals(1, harness.counters.membersWalks)
        assertEquals(1, harness.counters.rebuilds)
        assertEquals(1, harness.counters.setTransformCalls)
        assertEquals(4, harness.counters.refreshTextureCalls) // only the 4 prims of rebuilt slot 1000L
        assertEquals(1, harness.counters.snapshotPublishes)
        harness.counters.reset()

        // 5. motionBatch.overflowed: inspects BOTH slots (no rebuild when fingerprint unchanged)
        harness.sync(
            structuralVersion = 1L,
            motionBatch = SceneStore.MotionDirtyBatch.OVERFLOW,
        )
        assertEquals(2, harness.counters.membersWalks)
        assertEquals(0, harness.counters.rebuilds)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(0, harness.counters.refreshTextureCalls)
        harness.counters.reset()

        // 6. structuralVersion change: inspects structure and refreshes textures, skips unchanged transforms
        harness.sync(structuralVersion = 2L)
        assertEquals(2, harness.counters.membersWalks)
        assertEquals(0, harness.counters.rebuilds)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(7, harness.counters.refreshTextureCalls)
        harness.counters.reset()

        // 7. invalidateAppliedTexture() -> markTexturesDirty(): refreshes textures only, skips members & transforms
        harness.gate.markTexturesDirty()
        harness.sync(structuralVersion = 2L)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(7, harness.counters.refreshTextureCalls)
        harness.counters.reset()

        // 8. mediaFrameCreated: refreshes textures only, skips members & transforms
        harness.sync(structuralVersion = 2L, mediaFrameCreated = true)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(7, harness.counters.refreshTextureCalls)
        harness.counters.reset()

        // 9. Reordering visible HUDs triggers transform update and snapshot publish
        hudState.setVisible(1000L, false)
        hudState.setVisible(1000L, true)
        assertEquals(listOf(2000L, 1000L), hudState.visibleHudIds)
        harness.sync(structuralVersion = 2L)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(2, harness.counters.setTransformCalls) // orderIndex changed for both slots
        assertEquals(1, harness.counters.snapshotPublishes)
    }

    @Test
    fun `changing rootObj attachmentPoint triggers slot rebuild and marks snapshots dirty on structural sync`() {
        val scene = SceneStore()
        buildHudLinkset(scene, rootLocalId = 4000L, childCount = 2, attachmentPoint = AttachmentPoint.HUD_TOP_LEFT)
        val hudState = MultiHudState().apply { reconcileWornHuds(listOf(4000L)) }
        val harness = HudSyncHarness(scene, hudState)

        // Initial build at HUD_TOP_LEFT
        harness.sync(structuralVersion = 1L)
        assertEquals(1, harness.counters.rebuilds)
        assertEquals(1, harness.counters.snapshotPublishes)
        harness.counters.reset()

        // Reattach HUD to HUD_BOTTOM_RIGHT with identical localId, transform, and geometry
        val movedRoot = scene.get(4000L)!!.copy(attachmentPoint = AttachmentPoint.HUD_BOTTOM_RIGHT)
        scene.putForTest(movedRoot)

        // Next structural sync must detect fingerprint change, rebuild slot, update transform, and publish snapshots
        harness.sync(structuralVersion = 2L)
        assertEquals(1, harness.counters.membersWalks)
        assertEquals(1, harness.counters.fingerprintCalls)
        assertEquals(1, harness.counters.rebuilds)
        assertEquals(1, harness.counters.setTransformCalls)
        assertEquals(1, harness.counters.snapshotPublishes)
        harness.counters.reset()

        // Subsequent steady-state frames return to zero-work fast path
        harness.sync(structuralVersion = 2L)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.rebuilds)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(0, harness.counters.snapshotPublishes)
    }

    @Test
    fun `incomplete slots and pending textures retry only on allowStreamPoll and settle cleanly`() {
        val scene = SceneStore()
        val pendingMatId = UUID.randomUUID()
        buildHudLinkset(scene, rootLocalId = 3000L, childCount = 1, materialIds = listOf(pendingMatId))
        val hudState = MultiHudState().apply { reconcileWornHuds(listOf(3000L)) }
        val harness = HudSyncHarness(scene, hudState)
        harness.incompleteHudIds.add(3000L)

        var stillWaitingOnTexture = true
        val pendingTexId = UUID.randomUUID()
        harness.onRefreshTextures = { member, obj ->
            if (obj.localId == 3001L) {
                member.desiredBase[0] = if (stillWaitingOnTexture) pendingTexId else null
                member.appliedPreview[0] = stillWaitingOnTexture
            }
        }

        // Initial build: slot is incomplete AND has pending textures & unresolved material
        harness.sync(structuralVersion = 1L)
        assertTrue(harness.gate.hasPendingHudAssets)
        assertTrue(harness.slots[3000L]!!.incomplete)
        assertTrue(harness.slots[3000L]!!.hasPendingTextures)
        harness.counters.reset()

        // Frame without allowStreamPoll stays O(1)
        harness.sync(structuralVersion = 1L, allowStreamPoll = false)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.refreshTextureCalls)

        // Mesh finishes downloading; allowStreamPoll retries rebuild, textures still pending
        harness.incompleteHudIds.remove(3000L)
        harness.sync(structuralVersion = 1L, allowStreamPoll = true)
        assertEquals(1, harness.counters.membersWalks)
        assertEquals(1, harness.counters.rebuilds)
        assertFalse(harness.slots[3000L]!!.incomplete)
        assertTrue(harness.slots[3000L]!!.hasPendingTextures)
        assertTrue(harness.gate.hasPendingHudAssets)
        harness.counters.reset()

        // Textures & material resolve; allowStreamPoll refreshes textures WITHOUT walking members()
        stillWaitingOnTexture = false
        harness.resolvedMaterials.add(pendingMatId)
        harness.sync(structuralVersion = 1L, allowStreamPoll = true)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(2, harness.counters.refreshTextureCalls)
        assertFalse(harness.slots[3000L]!!.hasPendingTextures)
        assertFalse(harness.gate.hasPendingHudAssets)
        harness.counters.reset()

        // Settled: even allowStreamPoll = true now returns in O(1)
        harness.sync(structuralVersion = 1L, allowStreamPoll = true)
        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.refreshTextureCalls)
    }

    @Test
    fun `HudSlotLayoutState writes into pre-allocated scratch buffer and skips setTransform when unchanged`() {
        val state = HudSlotLayoutState()
        val extents = HudExtents(Vec3(-0.05f, -0.25f, -0.25f), Vec3(0.05f, 0.25f, 0.25f))
        val transform = HudLayoutTransform(scaleFactor = 1.25f, offsetX = 0.1f, offsetY = -0.2f)

        val first = state.updateIfNeeded(
            extents = extents,
            transform = transform,
            attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
            aspect = 1.777f,
            orderIndex = 0,
        )
        assertNotNull(first)
        assertSame("fitMatrix must write into the pre-allocated scratch buffer", state.fitMatrixScratch, first)

        // Exact match with standalone HudLayout.fitMatrix()
        val point = AttachmentPoint.of(AttachmentPoint.HUD_TOP_RIGHT)!!
        val expected = HudLayout.fitMatrix(
            extents = extents,
            userScale = transform.scaleFactor,
            offsetH = transform.offsetX,
            offsetV = transform.offsetY,
            anchorY = point.anchorY,
            anchorZ = point.anchorZ,
            aspect = 1.777f,
            zOffset = 0f,
            maxDepth = SharedHudPassCoordinator.HUD_LAYER_MAX_DEPTH,
        )
        for (i in 0 until 16) {
            assertEquals(expected[i], first!![i], 1e-6f)
        }

        // Identical inputs -> returns null (caller skips tm.setTransform)
        assertNull(
            state.updateIfNeeded(
                extents = extents,
                transform = transform,
                attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                aspect = 1.777f,
                orderIndex = 0,
            ),
        )

        // Changing any key field recomputes into the SAME FloatArray(16) buffer
        val afterOrderChange = state.updateIfNeeded(
            extents = extents,
            transform = transform,
            attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
            aspect = 1.777f,
            orderIndex = 1,
        )
        assertSame(state.fitMatrixScratch, afterOrderChange)
    }

    @Test
    fun `hasPendingTextures detects every pending texture preview and unresolved material condition`() {
        val id = UUID.randomUUID()
        val emptyUuids = arrayOfNulls<UUID>(2)
        val emptyFlags = BooleanArray(2)

        assertFalse(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = emptyUuids,
                desiredMr = emptyUuids,
                desiredEmissive = emptyUuids,
                appliedPreview = emptyFlags,
                appliedPbrPreview = emptyFlags,
                materialIds = listOf(FaceAppearance.NULL_ID),
                isMaterialPresent = { false },
            ),
        )

        assertTrue(
            HudSyncGate.hasPendingTextures(
                desiredBase = arrayOf(null, id),
                desiredNormal = emptyUuids,
                desiredMr = emptyUuids,
                desiredEmissive = emptyUuids,
                appliedPreview = emptyFlags,
                appliedPbrPreview = emptyFlags,
                materialIds = emptyList(),
                isMaterialPresent = { true },
            ),
        )
        assertTrue(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = arrayOf(id, null),
                desiredMr = emptyUuids,
                desiredEmissive = emptyUuids,
                appliedPreview = emptyFlags,
                appliedPbrPreview = emptyFlags,
                materialIds = emptyList(),
                isMaterialPresent = { true },
            ),
        )
        assertTrue(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = emptyUuids,
                desiredMr = arrayOf(id, null),
                desiredEmissive = emptyUuids,
                appliedPreview = emptyFlags,
                appliedPbrPreview = emptyFlags,
                materialIds = emptyList(),
                isMaterialPresent = { true },
            ),
        )
        assertTrue(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = emptyUuids,
                desiredMr = emptyUuids,
                desiredEmissive = arrayOf(null, id),
                appliedPreview = emptyFlags,
                appliedPbrPreview = emptyFlags,
                materialIds = emptyList(),
                isMaterialPresent = { true },
            ),
        )
        assertTrue(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = emptyUuids,
                desiredMr = emptyUuids,
                desiredEmissive = emptyUuids,
                appliedPreview = booleanArrayOf(false, true),
                appliedPbrPreview = emptyFlags,
                materialIds = emptyList(),
                isMaterialPresent = { true },
            ),
        )
        assertTrue(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = emptyUuids,
                desiredMr = emptyUuids,
                desiredEmissive = emptyUuids,
                appliedPreview = emptyFlags,
                appliedPbrPreview = booleanArrayOf(true, false),
                materialIds = emptyList(),
                isMaterialPresent = { true },
            ),
        )
        assertTrue(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = emptyUuids,
                desiredMr = emptyUuids,
                desiredEmissive = emptyUuids,
                appliedPreview = emptyFlags,
                appliedPbrPreview = emptyFlags,
                materialIds = listOf(id),
                isMaterialPresent = { false },
            ),
        )
        assertFalse(
            HudSyncGate.hasPendingTextures(
                desiredBase = emptyUuids,
                desiredNormal = emptyUuids,
                desiredMr = emptyUuids,
                desiredEmissive = emptyUuids,
                appliedPreview = emptyFlags,
                appliedPbrPreview = emptyFlags,
                materialIds = listOf(id),
                isMaterialPresent = { it == id },
            ),
        )
    }

    @Test
    fun `microbenchmark 600 frames of 200-prim static HUD drops sync cost by over 75 percent with zero allocations`() {
        val scene = SceneStore()
        buildHudLinkset(scene, rootLocalId = 5000L, childCount = 199)
        val hudState = MultiHudState().apply { reconcileWornHuds(listOf(5000L)) }
        val harness = HudSyncHarness(scene, hudState)
        val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = { null },
            touchObject = { _, _, _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { _, _ -> null },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { 2.0f },
            geometrySignature = { o ->
                // Mirrors WorldRenderer.signature()'s explicitFaces.sorted() work
                var h = o.params.hashCode()
                val te = o.textures
                if (te != null) {
                    h = h * 31 + te.explicitFaces.sorted().hashCode()
                }
                h
            },
        )

        // Initial build
        harness.sync(structuralVersion = 1L)
        val slot = harness.slots[5000L]!!
        assertEquals(200, slot.members.size)

        val frames = 600
        var blackhole = 0L

        fun runLegacyFrame() {
            val visibleIds = hudState.visibleHudIds
            val visibleSet = visibleIds.toHashSet()
            for (id in visibleSet) {
                val rootObj = scene.get(id) ?: continue
                val ms = scene.members(rootObj)
                val fp = coordinator.fingerprint(rootObj, ms)
                val ext = slot.extents ?: continue
                val transform = hudState.transformFor(id)
                val point = AttachmentPoint.of(rootObj.attachmentPoint)
                val m = HudLayout.fitMatrix(
                    extents = ext,
                    userScale = transform.scaleFactor,
                    offsetH = transform.offsetX,
                    offsetV = transform.offsetY,
                    anchorY = point?.anchorY ?: 0f,
                    anchorZ = point?.anchorZ ?: 0f,
                    aspect = harness.aspect,
                    zOffset = 0f,
                )
                blackhole += fp.toLong() + m[12].toBits().toLong()
                for ((localId, _) in slot.members) {
                    val memberObj = scene.get(localId) ?: continue
                    blackhole += memberObj.localId
                }
            }
        }

        // Warmup both paths
        repeat(200) {
            runLegacyFrame()
            harness.sync(structuralVersion = 1L)
        }
        harness.counters.reset()

        val trials = 5
        val legacyNs = LongArray(trials)
        val gatedNs = LongArray(trials)
        val threadBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val currentThreadId = Thread.currentThread().threadId()
        var allocatedBytes = -1L

        for (trial in 0 until trials) {
            val legacyStartNs = System.nanoTime()
            repeat(frames) {
                runLegacyFrame()
            }
            legacyNs[trial] = System.nanoTime() - legacyStartNs

            val allocBefore = threadBean?.getThreadAllocatedBytes(currentThreadId) ?: -1L
            val gatedStartNs = System.nanoTime()
            repeat(frames) {
                harness.sync(structuralVersion = 1L)
            }
            val gatedElapsedNs = System.nanoTime() - gatedStartNs
            val allocAfter = threadBean?.getThreadAllocatedBytes(currentThreadId) ?: -1L
            gatedNs[trial] = gatedElapsedNs

            if (allocBefore >= 0L && allocAfter >= allocBefore) {
                val trialAllocated = allocAfter - allocBefore
                allocatedBytes = if (allocatedBytes < 0L) trialAllocated else allocatedBytes + trialAllocated
            }
        }

        val trialRatios = DoubleArray(trials) { i ->
            gatedNs[i].toDouble() / legacyNs[i].coerceAtLeast(1L).toDouble()
        }
        val medianRatio = trialRatios.sortedArray()[trials / 2]
        val reductionPct = (1.0 - medianRatio) * 100.0
        val trialSummary = (0 until trials).joinToString(", ") { i ->
            "t${i + 1}=${legacyNs[i] / 1_000}us/${gatedNs[i] / 1_000}us"
        }
        println(
            "HUD 200-prim 600-frame benchmark ($trials trials): medianReduction=${"%.2f".format(reductionPct)}%, " +
                "trials(legacy/gated)=[$trialSummary], gatedAllocBytes=$allocatedBytes, blackhole=$blackhole",
        )

        assertEquals(0, harness.counters.membersWalks)
        assertEquals(0, harness.counters.setTransformCalls)
        assertEquals(0, harness.counters.refreshTextureCalls)
        assertTrue(
            "Expected >75% median steady-state sync time reduction across $trials trials, " +
                "measured ${"%.2f".format(reductionPct)}% (trials legacy/gated: $trialSummary)",
            reductionPct > 75.0,
        )
        if (allocatedBytes >= 0L) {
            assertEquals(
                "Expected zero heap allocations across ${frames * trials} steady-state gated frames",
                0L,
                allocatedBytes,
            )
        }
    }

    @Test
    fun `regression guard verifies WorldRenderer passes dirty state to HudRenderer and HudRenderer keeps O(1) early return`() {
        val worldSrc = readWorldFile("WorldRenderer.kt")
        val hudSrc = readWorldFile("HudRenderer.kt")

        assertFalse(
            "WorldRenderer must not call hudRenderer.sync() without dirty-state arguments",
            worldSrc.contains("hudRenderer.sync()"),
        )
        assertTrue(
            "WorldRenderer must pass structuralVersion, motionBatch, mediaFrameCreated, and allowStreamPoll to hudRenderer.sync",
            worldSrc.contains("hudRenderer.sync(") &&
                worldSrc.contains("structuralVersion = structuralVer") &&
                worldSrc.contains("motionBatch = motionBatch") &&
                worldSrc.contains("mediaFrameCreated = mediaFrameCreated") &&
                worldSrc.contains("allowStreamPoll = shouldSyncNow"),
        )
        assertTrue(
            "HudRenderer.sync must gate on syncGate.shouldRunSync(...) for steady-state O(1) early return",
            hudSrc.contains("if (!syncGate.shouldRunSync(") &&
                hudSrc.contains("syncGate.shouldInspectSlotStructure(") &&
                hudSrc.contains("syncGate.shouldRefreshSlotTextures(") &&
                hudSrc.contains("slot.layoutState.updateIfNeeded("),
        )
    }

    private fun readWorldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }
}
