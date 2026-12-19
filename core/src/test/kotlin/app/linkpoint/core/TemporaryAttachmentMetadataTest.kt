package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectDecoder
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class TemporaryAttachmentMetadataTest {

    // ---- 1. SimObject.isTemporaryOnRez decoding (ObjectUpdate & ObjectUpdateCompressed) -----------

    @Test
    fun `SimObject isTemporaryOnRez decodes FLAGS_TEMPORARY_ON_REZ for ObjectUpdate and ObjectUpdateCompressed`() {
        val fullId = UUID.randomUUID()
        val tempFlags = SimObject.FLAGS_TEMPORARY_ON_REZ or 0x00000001L
        val nonTempFlags = 0x00000001L

        val fullTemp = (
            ObjectDecoder.decode(
                Msg.ObjectUpdate,
                encodeFullObjectUpdate(
                    localId = 1001L,
                    fullId = fullId,
                    parentId = 100L,
                    stateByte = encodeAttachmentState(1),
                    nameValue = "",
                    pcode = PCode.PRIM,
                    updateFlags = tempFlags,
                ),
            ).single() as ObjectChange.Full
            ).obj
        assertTrue(fullTemp.isTemporaryOnRez)
        assertEquals(tempFlags, fullTemp.updateFlags)

        val fullPersistent = (
            ObjectDecoder.decode(
                Msg.ObjectUpdate,
                encodeFullObjectUpdate(
                    localId = 1002L,
                    fullId = fullId,
                    parentId = 100L,
                    stateByte = encodeAttachmentState(1),
                    nameValue = "",
                    pcode = PCode.PRIM,
                    updateFlags = nonTempFlags,
                ),
            ).single() as ObjectChange.Full
            ).obj
        assertFalse(fullPersistent.isTemporaryOnRez)

        val compTemp = (
            ObjectDecoder.decode(
                Msg.ObjectUpdateCompressed,
                encodeCompressedObjectUpdate(
                    localId = 1003L,
                    fullId = fullId,
                    parentId = 100L,
                    stateByte = encodeAttachmentState(AttachmentPoint.HUD_CENTER),
                    updateFlags = tempFlags,
                ),
            ).single() as ObjectChange.Full
            ).obj
        assertTrue(compTemp.isTemporaryOnRez)
        assertEquals(tempFlags, compTemp.updateFlags)

        val compPersistent = (
            ObjectDecoder.decode(
                Msg.ObjectUpdateCompressed,
                encodeCompressedObjectUpdate(
                    localId = 1004L,
                    fullId = fullId,
                    parentId = 100L,
                    stateByte = encodeAttachmentState(AttachmentPoint.HUD_CENTER),
                    updateFlags = nonTempFlags,
                ),
            ).single() as ObjectChange.Full
            ).obj
        assertFalse(compPersistent.isTemporaryOnRez)
    }

    // ---- 2. SceneStore lifecycle events for temporary attachments (including null attachItemId) ----

    @Test
    fun `SceneStore emits Attached and Detached lifecycle events for temporary attachments with null attachItemId`() {
        val store = SceneStore()
        val selfId = UUID.randomUUID()
        val selfLocalId = 100L
        val tempLocalId = 501L
        val tempFullId = UUID.randomUUID()
        val killedTempLocalId = 502L
        val killedTempFullId = UUID.randomUUID()

        store.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))

        // Temporary attachment arrives without AttachItemID NameValue.
        val _ = store.process(
            Received(
                Msg.ObjectUpdate,
                encodeFullObjectUpdate(
                    localId = tempLocalId,
                    fullId = tempFullId,
                    parentId = selfLocalId,
                    stateByte = encodeAttachmentState(5),
                    nameValue = "",
                    pcode = PCode.PRIM,
                    updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                ),
            ),
        )
        val attachEvents = store.drainAttachmentLifecycleEvents(selfLocalId)
        assertEquals(1, attachEvents.size)
        val attached = attachEvents.single() as SceneStore.AttachmentLifecycleEvent.Attached
        assertTrue(attached.isTemporary)
        assertNull(attached.attachItemId)
        assertEquals(tempFullId, attached.fullId)
        assertEquals(5, attached.attachmentPoint)

        // Transition to attachmentPoint == 0 emits temporary Detached.
        val _ = store.process(
            Received(
                Msg.ObjectUpdate,
                encodeFullObjectUpdate(
                    localId = tempLocalId,
                    fullId = tempFullId,
                    parentId = selfLocalId,
                    stateByte = 0,
                    nameValue = "",
                    pcode = PCode.PRIM,
                    updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                ),
            ),
        )
        val updateDetachEvents = store.drainAttachmentLifecycleEvents(selfLocalId)
        assertEquals(1, updateDetachEvents.size)
        val updateDetached = updateDetachEvents.single() as SceneStore.AttachmentLifecycleEvent.Detached
        assertTrue(updateDetached.isTemporary)
        assertNull(updateDetached.attachItemId)
        assertEquals(tempFullId, updateDetached.fullId)

        // Temporary attachment killed via KillObject emits temporary Detached.
        val _ = store.process(
            Received(
                Msg.ObjectUpdate,
                encodeFullObjectUpdate(
                    localId = killedTempLocalId,
                    fullId = killedTempFullId,
                    parentId = selfLocalId,
                    stateByte = encodeAttachmentState(AttachmentPoint.HUD_CENTER),
                    nameValue = "",
                    pcode = PCode.PRIM,
                    updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                ),
            ),
        )
        val _ = store.drainAttachmentLifecycleEvents(selfLocalId)
        val _ = store.process(Received(Msg.KillObject, WireWriter().u8(1).u32(killedTempLocalId).toByteArray()))
        val killDetachEvents = store.drainAttachmentLifecycleEvents(selfLocalId)
        assertEquals(1, killDetachEvents.size)
        val killDetached = killDetachEvents.single() as SceneStore.AttachmentLifecycleEvent.Detached
        assertTrue(killDetached.isTemporary)
        assertNull(killDetached.attachItemId)
        assertEquals(killedTempFullId, killDetached.fullId)
    }

    // ---- 3. AttachmentStateReconciler exact world-attach matching & appearance/region filtering ----

    @Test
    fun `consumePendingWorldAttach requires exact localId or fullId match`() {
        var nowMs = 1_000L
        val reconciler = AttachmentStateReconciler(clock = { nowMs })
        val worldFullId = UUID.randomUUID()
        val otherFullId = UUID.randomUUID()

        reconciler.recordWorldAttach(localId = 42L, fullId = worldFullId)

        // Unrelated object must NOT consume the pending slot.
        assertFalse(reconciler.consumePendingWorldAttach(localId = 99L, fullId = otherFullId))
        assertFalse(reconciler.consumePendingWorldAttach(localId = 99L, fullId = null))

        // Exact localId or fullId match consumes the slot once.
        assertTrue(reconciler.consumePendingWorldAttach(localId = 999L, fullId = worldFullId))
        assertFalse(reconciler.consumePendingWorldAttach(localId = 42L, fullId = worldFullId))

        // Exact localId match also works when fullId is null.
        nowMs += 100L
        reconciler.recordWorldAttach(localId = 77L, fullId = null)
        assertFalse(reconciler.consumePendingWorldAttach(localId = 88L, fullId = otherFullId))
        assertTrue(reconciler.consumePendingWorldAttach(localId = 77L, fullId = null))
    }

    @Test
    fun `onAvatarAppearanceAttachments and region transition exclude temporary objects from worn state while releasing RLVa locks`() {
        val reconciler = AttachmentStateReconciler()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val selfLocalId = 100L
        val permItemId = UUID.randomUUID()
        val permFullId = UUID.randomUUID()
        val tempItemId = UUID.randomUUID()
        val tempFullId = UUID.randomUUID()
        val survivingTempItemId = UUID.randomUUID()
        val survivingTempFullId = UUID.randomUUID()

        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))
        scene.putForTest(
            SimObject(
                localId = 200L,
                fullId = permFullId,
                parentId = selfLocalId,
                attachmentPoint = 39,
                attachItemId = permItemId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 201L,
                fullId = tempFullId,
                parentId = selfLocalId,
                attachmentPoint = 5,
                attachItemId = tempItemId,
                updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 202L,
                fullId = survivingTempFullId,
                parentId = selfLocalId,
                attachmentPoint = 6,
                attachItemId = survivingTempItemId,
                updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
            ),
        )

        // AvatarAppearance carrying both persistent and temporary objects records only persistent.
        val _ = reconciler.onAvatarAppearanceAttachments(
            attachments = listOf(permFullId to 39, tempFullId to 5, tempItemId to 5, survivingTempFullId to 6),
            scene = scene,
            selfId = selfId,
            expandIds = { it },
        )
        assertEquals(setOf(permItemId), reconciler.snapshotAttachedItemIds())
        assertFalse(tempItemId in reconciler.wornAttachmentIds.value)
        assertFalse(tempFullId in reconciler.wornAttachmentIds.value)
        assertFalse(survivingTempItemId in reconciler.wornAttachmentIds.value)
        assertFalse(survivingTempFullId in reconciler.wornAttachmentIds.value)

        // Region transition snapshots prior state; lost temp releases RLVa, surviving temp keeps RLVa locks.
        val _ = reconciler.beginRegionTransition(scene = scene, selfId = selfId, expandIds = { it })
        scene.clear()
        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))
        scene.putForTest(
            SimObject(
                localId = 200L,
                fullId = permFullId,
                parentId = selfLocalId,
                attachmentPoint = 39,
                attachItemId = permItemId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 202L,
                fullId = survivingTempFullId,
                parentId = selfLocalId,
                attachmentPoint = 6,
                attachItemId = survivingTempItemId,
                updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
            ),
        )
        val outcome = reconciler.onAvatarAppearanceAttachments(
            attachments = listOf(permItemId to 39, survivingTempFullId to 6),
            scene = scene,
            selfId = selfId,
            expandIds = { it },
        )
        assertTrue(outcome.completed)
        assertTrue(outcome.prunedItemIds.isEmpty())
        assertTrue(tempFullId in outcome.rlvaReleaseIds)
        assertTrue(tempItemId in outcome.rlvaReleaseIds)
        assertFalse("Surviving temporary attachment fullId must NOT release RLVa locks", survivingTempFullId in outcome.rlvaReleaseIds)
        assertFalse("Surviving temporary attachment attachItemId must NOT release RLVa locks", survivingTempItemId in outcome.rlvaReleaseIds)
        assertFalse(permFullId in outcome.rlvaReleaseIds)
        assertEquals(setOf(permItemId), reconciler.snapshotAttachedItemIds())
    }

    // ---- 4. Temporary attachment arriving during pending attachWorldObject & detaching via Kill/Update ----

    @Test
    fun `temporary attachment during pending world attach does not consume slot or mutate COF, and releases RLVa on detach`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val worldObjFullId = UUID.randomUUID()
        val tempFullId = UUID.randomUUID()
        val tempAttachItemId = UUID.randomUUID()
        val temp2FullId = UUID.randomUUID()
        val selfLocalId = 100L
        val worldLocalId = 300L
        val tempLocalId = 301L
        val temp2LocalId = 302L

        val httpCalls = CopyOnWriteArrayList<String>()
        val trackingHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                httpCalls.add("GET $url")
                return HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                httpCalls.add("POST $url")
                return HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray(Charsets.UTF_8))
            }
        }

        RecordingSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(trackingHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                setInventory(
                    session,
                    items = mapOf(rootId to emptyList(), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                )
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(SimObject(localId = worldLocalId, fullId = worldObjFullId, parentId = 0L))
                session.setRlvaEnabled(true)

                // Wait for initial login wearables sync before capturing baseline counts.
                val _ = sim.awaitCondition("initial login AgentSetAppearance settled") {
                    sim.receivedPackets.any { it.messageId == Msg.AgentSetAppearance }
                }

                // User initiates attachWorldObject for an in-world object.
                assertTrue(session.attachWorldObject(worldLocalId, attachmentPt = 5, add = true))
                val initialLinkCount = sim.receivedPackets.count { it.messageId == Msg.LinkInventoryItem }
                val initialRemoveCount = sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem }
                val initialAppearanceCount = sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance }

                // Simulate AvatarAppearance arriving before ObjectUpdate (deferred unresolved IDs
                // must not pollute wornAttachmentIds) and seed stale tracker entries to verify
                // temporary Attached defensively purges wornAttachmentIds.
                val _ = session.attachmentStateReconciler.onAvatarAppearanceAttachments(
                    attachments = listOf(tempFullId to AttachmentPoint.HUD_CENTER, tempAttachItemId to AttachmentPoint.HUD_CENTER),
                    scene = session.scene,
                    selfId = agentId,
                    expandIds = { it },
                )
                assertFalse(tempFullId in session.wornAttachmentIds.value)
                assertFalse(tempAttachItemId in session.wornAttachmentIds.value)
                session.attachmentStateReconciler.recordBatchPendingAttach(listOf(tempFullId, tempAttachItemId))
                assertTrue(tempFullId in session.wornAttachmentIds.value)
                assertTrue(tempAttachItemId in session.wornAttachmentIds.value)

                // Simultaneously, a region script attaches a temporary object via llAttachToAvatarTemp.
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullObjectUpdate(
                            localId = tempLocalId,
                            fullId = tempFullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(AttachmentPoint.HUD_CENTER),
                            nameValue = "AttachItemID STRING RW SV $tempAttachItemId",
                            pcode = PCode.PRIM,
                            updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                        ),
                        true,
                    ),
                )
                val _ = session.scene.awaitSceneValue(what = "temp HUD attached") { it.get(tempLocalId) }
                val _ = session.wornAttachmentIds.awaitState(what = "provisional temp IDs purged on temporary Attached") {
                    tempFullId !in it && tempAttachItemId !in it
                }

                // Temporary attachment must NOT appear in wornAttachmentIds or link into COF.
                assertFalse(tempAttachItemId in session.wornAttachmentIds.value)
                assertFalse(tempFullId in session.wornAttachmentIds.value)
                assertEquals(initialLinkCount, sim.receivedPackets.count { it.messageId == Msg.LinkInventoryItem })

                // Pending world-attach slot must still be intact for the real world object.
                assertTrue(session.attachmentStateReconciler.consumePendingWorldAttach(worldLocalId, worldObjFullId))

                // Temp attachment sets an RLVa restriction via OwnerSay, then expires via KillObject.
                sim.inject(encodeOwnerSay(tempFullId, agentId, "Temp HUD", "@fly=n"))
                val _ = session.rlvaRestrictions.awaitState(what = "temp HUD @fly=n active") { !session.rlva.canFly() }

                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(tempLocalId).toByteArray(), true))
                val _ = session.rlvaRestrictions.awaitState(what = "temp HUD RLVa lock released after KillObject") {
                    session.rlva.canFly()
                }
                assertNull(session.scene.get(tempLocalId))
                assertTrue("Killed temporary attachment must release RLVa restriction", session.rlva.canFly())
                assertEquals(initialRemoveCount, sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem })
                assertEquals(initialAppearanceCount, sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance })

                // Second temporary attachment (null attachItemId) detaches via ObjectUpdate point -> 0.
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullObjectUpdate(
                            localId = temp2LocalId,
                            fullId = temp2FullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(1),
                            nameValue = "",
                            pcode = PCode.PRIM,
                            updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                        ),
                        true,
                    ),
                )
                val _ = session.scene.awaitSceneValue(what = "second temp prop attached") { it.get(temp2LocalId) }
                sim.inject(encodeOwnerSay(temp2FullId, agentId, "Temp Prop", "@sit=n"))
                val _ = session.rlvaRestrictions.awaitState(what = "second temp prop @sit=n active") { !session.rlva.canSit() }

                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullObjectUpdate(
                            localId = temp2LocalId,
                            fullId = temp2FullId,
                            parentId = selfLocalId,
                            stateByte = 0,
                            nameValue = "",
                            pcode = PCode.PRIM,
                            updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                        ),
                        true,
                    ),
                )
                val _ = session.rlvaRestrictions.awaitState(what = "second temp prop RLVa lock released after ObjectUpdate") {
                    session.rlva.canSit()
                }
                assertEquals(0, session.scene.get(temp2LocalId)?.attachmentPoint)
                assertTrue("ObjectUpdate-detached temporary attachment must release RLVa restriction", session.rlva.canSit())
                assertEquals(initialRemoveCount, sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem })
                assertEquals(initialAppearanceCount, sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    // ---- 5. wearOutfitFolderResult(replace = true) detaches temporary and null-attachItemId objects ----

    @Test
    fun `wearOutfitFolderResult replace detaches unlocked temporary and null-attachItemId objects via ObjectDetach`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val outfitFolderId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L

        val unlockedTempLocalId = 401L
        val unlockedTempFullId = UUID.randomUUID()
        val unlockedTempAttachId = UUID.randomUUID()

        val lockedTempLocalId = 402L
        val lockedTempFullId = UUID.randomUUID()

        val nullAttachItemLocalId = 403L
        val nullAttachItemFullId = UUID.randomUUID()

        val persistentOldLocalId = 404L
        val persistentOldFullId = UUID.randomUUID()
        val persistentOldItemId = UUID.randomUUID()

        val newOutfitAttachmentId = UUID.randomUUID()

        RecordingSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(InventoryFolder(outfitFolderId, rootId, "New Outfit", 47, 1)),
                    ),
                )
                val oldItem = InventoryItem(persistentOldItemId, rootId, "Old Ring", 6, 6, "", UUID.randomUUID())
                val newItem = InventoryItem(newOutfitAttachmentId, outfitFolderId, "New Hat", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(
                        rootId to listOf(oldItem),
                        outfitFolderId to listOf(newItem),
                        cofId to emptyList(),
                    ),
                    loaded = setOf(rootId, outfitFolderId, cofId),
                )

                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = unlockedTempLocalId,
                        fullId = unlockedTempFullId,
                        parentId = selfLocalId,
                        attachmentPoint = AttachmentPoint.HUD_CENTER,
                        attachItemId = unlockedTempAttachId,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = lockedTempLocalId,
                        fullId = lockedTempFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 5,
                        attachItemId = null,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = nullAttachItemLocalId,
                        fullId = nullAttachItemFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 6,
                        attachItemId = null,
                        updateFlags = 0L,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = persistentOldLocalId,
                        fullId = persistentOldFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 1,
                        attachItemId = persistentOldItemId,
                        updateFlags = 0L,
                    ),
                )

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(lockedTempFullId, "Locked Temp", "@detach=n")
                val _ = session.rlva.processCommand(unlockedTempFullId, "Unlocked Temp", "@fly=n")
                assertFalse(session.rlva.canFly())

                // Simulate AvatarAppearance having previously recorded scene-only fullIds in the reconciler.
                session.attachmentStateReconciler.recordAttach(
                    itemIds = listOf(unlockedTempFullId, lockedTempFullId, nullAttachItemFullId),
                    attachmentPt = 5,
                )
                assertTrue(unlockedTempFullId in session.wornAttachmentIds.value)
                assertTrue(nullAttachItemFullId in session.wornAttachmentIds.value)

                // Wait for initial login wearables sync so wearablesSyncedFromServer is true before replace.
                val _ = sim.awaitCondition("initial login AgentSetAppearance settled") {
                    sim.receivedPackets.any { it.messageId == Msg.AgentSetAppearance }
                }

                val result = session.wearOutfitFolderResult(outfitFolderId, replace = true)
                assertTrue("Expected Success, got $result", result is OutfitActionResult.Success)

                val _ = sim.awaitCondition("ObjectDetach and DetachAttachmentIntoInv received") {
                    val detachIds = sim.receivedPackets
                        .filter { it.messageId == Msg.ObjectDetach }
                        .flatMap { parseObjectDetachLocalIds(it.body) }
                        .toSet()
                    val invIds = sim.receivedPackets
                        .filter { it.messageId == Msg.DetachAttachmentIntoInv }
                        .map { parseDetachIntoInvItemId(it.body) }
                        .toSet()
                    unlockedTempLocalId in detachIds && nullAttachItemLocalId in detachIds && persistentOldItemId in invIds
                }

                val objectDetachLocalIds = sim.receivedPackets
                    .filter { it.messageId == Msg.ObjectDetach }
                    .flatMap { parseObjectDetachLocalIds(it.body) }
                    .toSet()
                val detachIntoInvItemIds = sim.receivedPackets
                    .filter { it.messageId == Msg.DetachAttachmentIntoInv }
                    .map { parseDetachIntoInvItemId(it.body) }
                    .toSet()

                assertTrue("Unlocked temporary attachment must be detached via ObjectDetach", unlockedTempLocalId in objectDetachLocalIds)
                assertTrue("Null attachItemId live attachment must be detached via ObjectDetach", nullAttachItemLocalId in objectDetachLocalIds)
                assertFalse("RLVa-locked temporary attachment must NOT be detached", lockedTempLocalId in objectDetachLocalIds)

                assertTrue("Persistent old attachment must be detached via DetachAttachmentIntoInv", persistentOldItemId in detachIntoInvItemIds)
                assertFalse("Temporary attachment must NEVER be detached via DetachAttachmentIntoInv", unlockedTempAttachId in detachIntoInvItemIds)
                assertFalse("Temporary obj.fullId must NEVER be detached via DetachAttachmentIntoInv", unlockedTempFullId in detachIntoInvItemIds)
                assertFalse("Locked temporary obj.fullId must NEVER be detached via DetachAttachmentIntoInv", lockedTempFullId in detachIntoInvItemIds)
                assertFalse("Null attachItemId obj.fullId must NEVER be detached via DetachAttachmentIntoInv", nullAttachItemFullId in detachIntoInvItemIds)
                assertFalse("Detached temporary obj.fullId must be cleared from wornAttachmentIds", unlockedTempFullId in session.wornAttachmentIds.value)
                assertFalse("Detached null-attachItemId obj.fullId must be cleared from wornAttachmentIds", nullAttachItemFullId in session.wornAttachmentIds.value)
                assertTrue("Detached unlocked temporary attachment must release its RLVa restriction", session.rlva.canFly())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    // ---- 6. detachSceneObjectInternal & detachAllAttachmentsResult for temporary attachments ----

    @Test
    fun `detachWornObjectResult and detachAllAttachmentsResult send ObjectDetach and skip COF sync for temporary-only detaches`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L

        val tempBodyLocalId = 601L
        val tempBodyFullId = UUID.randomUUID()
        val tempBodyAttachId = UUID.randomUUID()

        val tempHudLocalId = 602L
        val tempHudFullId = UUID.randomUUID()
        val tempHudAttachId = UUID.randomUUID()

        RecordingSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                setInventory(
                    session,
                    items = mapOf(rootId to emptyList(), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                )
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = tempBodyLocalId,
                        fullId = tempBodyFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 5,
                        attachItemId = tempBodyAttachId,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = tempHudLocalId,
                        fullId = tempHudFullId,
                        parentId = selfLocalId,
                        attachmentPoint = AttachmentPoint.HUD_CENTER,
                        attachItemId = tempHudAttachId,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(tempBodyFullId, "Temp Body", "@fly=n")
                val _ = session.rlva.processCommand(tempHudFullId, "Temp HUD", "@sit=n")
                assertFalse(session.rlva.canFly())
                assertFalse(session.rlva.canSit())

                // Wait for initial login wearables sync (if any) before capturing baseline counts.
                val _ = sim.awaitCondition("initial login AgentSetAppearance settled") {
                    sim.receivedPackets.any { it.messageId == Msg.AgentSetAppearance }
                }
                val baselineRemoveCount = sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem }
                val baselineAppearanceCount = sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance }

                // 1) detachWornObjectResult (routes to detachSceneObjectInternal) on temporary body attachment.
                val singleResult = session.detachWornObjectResult(tempBodyLocalId)
                assertTrue(singleResult is OutfitActionResult.Success)
                val _ = sim.awaitCondition("single ObjectDetach received") {
                    sim.receivedPackets
                        .filter { it.messageId == Msg.ObjectDetach }
                        .flatMap { parseObjectDetachLocalIds(it.body) }
                        .contains(tempBodyLocalId)
                }
                assertTrue("detachSceneObjectInternal must release temporary object RLVa lock", session.rlva.canFly())
                assertEquals(baselineRemoveCount, sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem })
                assertEquals(baselineAppearanceCount, sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance })

                // Remove body temp from scene so detachAllAttachmentsResult only sees the temporary HUD.
                val _ = session.scene.process(Received(Msg.KillObject, WireWriter().u8(1).u32(tempBodyLocalId).toByteArray()))

                // 2) detachAllAttachmentsResult(includeHuds = true) when only temporary HUD is worn.
                val allResult = session.detachAllAttachmentsResult(includeHuds = true)
                assertTrue(allResult is OutfitActionResult.Success)
                val _ = sim.awaitCondition("detach-all ObjectDetach received") {
                    sim.receivedPackets
                        .filter { it.messageId == Msg.ObjectDetach }
                        .flatMap { parseObjectDetachLocalIds(it.body) }
                        .contains(tempHudLocalId)
                }
                assertTrue(sim.receivedPackets.none { it.messageId == Msg.DetachAttachmentIntoInv })
                assertTrue("detachAllAttachmentsResult must release temporary HUD RLVa lock", session.rlva.canSit())
                assertEquals(baselineRemoveCount, sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem })
                assertEquals(baselineAppearanceCount, sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `detachInventoryItemResult routes temporary attachment through ObjectDetach, enforces RLVa, skips COF, and scopes to self avatar`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val otherAgentId = UUID.randomUUID()
        val selfLocalId = 100L
        val otherAvatarLocalId = 101L

        val tempLocalId = 701L
        val tempFullId = UUID.randomUUID()
        val tempAttachItemId = UUID.randomUUID()

        val sharedPersistentItemId = UUID.randomUUID()
        val otherAvatarTempLocalId = 702L
        val otherAvatarTempFullId = UUID.randomUUID()

        RecordingSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val persistentItem = InventoryItem(sharedPersistentItemId, rootId, "Shared Ring", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(rootId to listOf(persistentItem), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                )
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(SimObject(localId = otherAvatarLocalId, fullId = otherAgentId, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = tempLocalId,
                        fullId = tempFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 6, // Right Hand
                        attachItemId = tempAttachItemId,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )
                // Another avatar wearing a temporary attachment with the same attachItemId as our persistent item.
                session.scene.putForTest(
                    SimObject(
                        localId = otherAvatarTempLocalId,
                        fullId = otherAvatarTempFullId,
                        parentId = otherAvatarLocalId,
                        attachmentPoint = 5,
                        attachItemId = sharedPersistentItemId,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )

                val _ = sim.awaitCondition("initial login AgentSetAppearance settled") {
                    sim.receivedPackets.any { it.messageId == Msg.AgentSetAppearance }
                }
                val baselineRemoveCount = sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem }
                val baselineAppearanceCount = sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance }

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(tempFullId, "Temp Prop", "@detach=n")
                val _ = session.rlva.processCommand(tempFullId, "Temp Prop", "@fly=n")
                assertFalse(session.rlva.canFly())

                // 1) RLVa @detach=n must block detaching the temporary attachment via detachInventoryItemResult.
                val blockedResult = session.detachInventoryItemResult(tempAttachItemId)
                assertTrue("Expected BlockedByRlva, got $blockedResult", blockedResult is OutfitActionResult.BlockedByRlva)
                assertTrue(sim.receivedPackets.none { it.messageId == Msg.ObjectDetach })
                assertTrue(sim.receivedPackets.none { it.messageId == Msg.DetachAttachmentIntoInv })

                // 2) Once unlocked, detachInventoryItemResult must send ObjectDetach, release RLVa, and skip COF sync.
                val _ = session.rlva.processCommand(tempFullId, "Temp Prop", "@detach=y")
                val detachedResult = session.detachInventoryItemResult(tempAttachItemId)
                assertTrue("Expected Success, got $detachedResult", detachedResult is OutfitActionResult.Success)
                val _ = sim.awaitCondition("temporary attachment ObjectDetach received") {
                    sim.receivedPackets
                        .filter { it.messageId == Msg.ObjectDetach }
                        .flatMap { parseObjectDetachLocalIds(it.body) }
                        .contains(tempLocalId)
                }
                assertTrue(
                    "Temporary attachment must not be sent via DetachAttachmentIntoInv",
                    sim.receivedPackets.none { it.messageId == Msg.DetachAttachmentIntoInv },
                )
                assertTrue("Detached temporary attachment must release RLVa restriction", session.rlva.canFly())
                assertEquals(baselineRemoveCount, sim.receivedPackets.count { it.messageId == Msg.RemoveInventoryItem })
                assertEquals(baselineAppearanceCount, sim.receivedPackets.count { it.messageId == Msg.AgentSetAppearance })

                // 3) Another avatar's temporary attachment with the same UUID must not hijack our persistent detach.
                val persistentResult = session.detachInventoryItemResult(sharedPersistentItemId)
                assertTrue("Expected Success, got $persistentResult", persistentResult is OutfitActionResult.Success)
                val _ = sim.awaitCondition("persistent DetachAttachmentIntoInv received") {
                    sim.receivedPackets
                        .filter { it.messageId == Msg.DetachAttachmentIntoInv }
                        .map { parseDetachIntoInvItemId(it.body) }
                        .contains(sharedPersistentItemId)
                }
                val objectDetachIds = sim.receivedPackets
                    .filter { it.messageId == Msg.ObjectDetach }
                    .flatMap { parseObjectDetachLocalIds(it.body) }
                    .toSet()
                assertFalse("Other avatar's temp attachment must never be detached", otherAvatarTempLocalId in objectDetachIds)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    // ---- Test helpers ------------------------------------------------------------------------------

    private data class RecordedPacket(val messageId: Int, val body: ByteArray)

    private class RecordingSim(val agent: UUID) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val receivedPackets = CopyOnWriteArrayList<RecordedPacket>()
        val activitySignal = TestSignal()

        @Volatile var running = true
        private var seq = 0

        @Volatile private var client: java.net.SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(8192)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                receivedPackets.add(RecordedPacket(p.messageId, p.body))
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1000L * 256L))
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.AgentWearablesRequest -> {
                        val r = WireReader(p.body)
                        val reqAgent = r.uuid()
                        val reqSession = r.uuid()
                        send(
                            Outgoing(
                                Msg.AgentWearablesUpdate,
                                WireWriter().uuid(reqAgent).uuid(reqSession).u32(1L).u8(0).toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
                activitySignal.signal()
            }
        }.apply {
            isDaemon = true
            start()
        }

        suspend fun awaitCondition(what: String, predicate: () -> Boolean): Boolean = activitySignal.awaitValue(what = what) { if (predicate()) true else null }

        fun inject(m: Outgoing) = send(m)

        private fun send(m: Outgoing, zero: Boolean = false) {
            val c = client ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            socket.send(DatagramPacket(bytes, bytes.size, c))
        }

        override fun close() {
            running = false
            socket.close()
        }
    }

    private fun parseObjectDetachLocalIds(body: ByteArray): List<Long> {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val count = r.u8()
        return List(count) { r.u32() }
    }

    private fun parseDetachIntoInvItemId(body: ByteArray): UUID {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        return r.uuid() // ItemID
    }

    private fun noopHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray(Charsets.UTF_8))
    }

    private fun buildLogin(
        sim: RecordingSim,
        rootId: UUID,
        cofId: UUID,
        extraFolders: List<InventoryFolder> = emptyList(),
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Ava",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        mfaHash = null,
        raw = emptyMap(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
        ) + extraFolders,
    )

    private fun setInventory(
        session: ViewerSession,
        items: Map<UUID, List<InventoryItem>>,
        loaded: Set<UUID>,
    ) {
        val current = session.inventory.value
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
        flow.value = current.copy(items = items, loaded = loaded)
    }

    private fun encodeOwnerSay(
        sourceId: UUID,
        ownerId: UUID,
        fromName: String,
        message: String,
    ): Outgoing = Outgoing(
        Msg.ChatFromSimulator,
        WireWriter()
            .str1(fromName)
            .uuid(sourceId)
            .uuid(ownerId)
            .u8(2) // CHAT_SOURCE_OBJECT
            .u8(8) // CHAT_TYPE_OWNER
            .u8(1) // AUDIBLE_FULLY
            .vec3(128f, 128f, 25f)
            .str2(message)
            .toByteArray(),
        true,
    )

    private fun encodeAttachmentState(pointId: Int): Int {
        val p = pointId and 0x7F
        return ((p and 0x0F) shl 4) or ((p and 0xF0) shr 4)
    }

    private fun encodeFullObjectUpdate(
        localId: Long,
        fullId: UUID,
        parentId: Long,
        stateByte: Int,
        nameValue: String,
        pcode: Int,
        updateFlags: Long,
    ): ByteArray = WireWriter()
        .u64(0L).u16(0) // RegionHandle, TimeDilation
        .u8(1) // 1 ObjectData block
        .u32(localId).u8(stateByte)
        .uuid(fullId).u32(0L) // FullID, CRC
        .u8(pcode).u8(3).u8(0) // PCode, Material, ClickAction
        .vec3(0.5f, 0.5f, 0.5f) // Scale
        .bin1(ByteArray(0)) // ObjectData (motion)
        .u32(parentId)
        .u32(updateFlags)
        .u8(0x10).u8(1) // PathCurve, ProfileCurve
        .u16(0).u16(0) // PathBegin, PathEnd
        .u8(100).u8(100) // PathScaleX/Y
        .u8(0).u8(0) // PathShearX/Y
        .u8(0).u8(0).u8(0) // Twist, TwistBegin, RadiusOffset
        .u8(0).u8(0) // TaperX/Y
        .u8(0).u8(0) // Revolutions, Skew
        .u16(0).u16(0).u16(0) // ProfileBegin, ProfileEnd, Hollow
        .bin2(ByteArray(0)).bin1(ByteArray(0)) // TextureEntry, TextureAnim
        .str2(nameValue).bin2(ByteArray(0)) // NameValue, Data
        .str1("").bytes(ByteArray(4)).str1("") // Text, TextColor, MediaURL
        .bin1(ByteArray(0)) // PSBlock
        .bin1(ByteArray(0)) // ExtraParams
        .uuid(Messages.NULL_UUID).uuid(Messages.NULL_UUID).f32(0f).u8(0).f32(0f) // Sound
        .u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f) // Joint
        .toByteArray()

    private fun encodeCompressedObjectUpdate(
        localId: Long,
        fullId: UUID,
        parentId: Long,
        stateByte: Int,
        updateFlags: Long,
    ): ByteArray {
        val data = WireWriter()
            .uuid(fullId)
            .u32(localId)
            .u8(PCode.PRIM)
            .u8(stateByte)
            .u32(0L) // CRC
            .u8(3) // Material
            .u8(0) // ClickAction
            .vec3(0.5f, 0.5f, 0.5f) // Scale
            .vec3(1f, 2f, 3f) // Position
            .vec3(0f, 0f, 0f) // Packed Rotation
            .u32(if (parentId != 0L) 0x20L else 0L) // CompressedFlags (0x20 = has parent)
            .uuid(Messages.NULL_UUID) // OwnerID
            .apply { if (parentId != 0L) u32(parentId) }
            .u8(0) // ExtraParams count
            .u8(0x10) // PathCurve
            .u16(0).u16(0) // PathBegin, PathEnd
            .u8(100).u8(100) // PathScaleX/Y
            .u8(0).u8(0) // PathShearX/Y
            .u8(0).u8(0).u8(0) // Twist, TwistBegin, RadiusOffset
            .u8(0).u8(0) // TaperX/Y
            .u8(0).u8(0) // Revolutions, Skew
            .u8(1) // ProfileCurve
            .u16(0).u16(0).u16(0) // ProfileBegin, ProfileEnd, Hollow
            .u32(0L) // TextureEntry length
            .toByteArray()
        return WireWriter()
            .u64(0L).u16(0) // RegionHandle, TimeDilation
            .u8(1) // 1 ObjectData block
            .u32(updateFlags)
            .bin2(data)
            .toByteArray()
    }
}
