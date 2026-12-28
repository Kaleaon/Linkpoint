package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SaveOutfitResult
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
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.OverridePayload
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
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

class AttachmentStateReconcilerTest {

    // ---- Requirement 7: AttachmentPoint.fromState bit 0x80 mask ------------------------------------

    @Test
    fun `AttachmentPoint fromState masks bit 0x80 when wire state byte has bit 0x08 set`() {
        // HUD Center (35 = 0x23) -> nibble swap = 0x32; with bit 0x08 set in wire byte = 0x3A.
        assertEquals(AttachmentPoint.HUD_CENTER, AttachmentPoint.fromState(0x32))
        assertEquals(AttachmentPoint.HUD_CENTER, AttachmentPoint.fromState(0x3A))
        assertTrue(AttachmentPoint.isHud(AttachmentPoint.fromState(0x3A)))

        // Chest (1 = 0x01) -> nibble swap = 0x10; with bit 0x08 set in wire byte = 0x18.
        assertEquals(1, AttachmentPoint.fromState(0x10))
        assertEquals(1, AttachmentPoint.fromState(0x18))

        // Neck (39 = 0x27) -> nibble swap = 0x72; with bit 0x08 set in wire byte = 0x7A.
        assertEquals(39, AttachmentPoint.fromState(0x72))
        assertEquals(39, AttachmentPoint.fromState(0x7A))

        // Point 0 with bit 0x08 set -> 0x08 swaps to 0x80, masked with 0x7F -> 0.
        assertEquals(0, AttachmentPoint.fromState(0x08))
    }

    // ---- Requirement 4, 5, 6: SceneStore avatar-scoped index, lifecycle, and child cleanup ---------

    @Test
    fun `SceneStore scopes attachItemId lookups by avatar owner without collisions`() {
        val store = SceneStore()
        val selfAvatarId = UUID.randomUUID()
        val otherAvatarId = UUID.randomUUID()
        val sharedItemId = UUID.randomUUID()

        val selfLocalId = 100L
        val otherLocalId = 200L
        val selfAttachLocalId = 101L
        val otherAttachLocalId = 201L

        store.putForTest(SimObject(localId = selfLocalId, fullId = selfAvatarId, pcode = PCode.AVATAR))
        store.putForTest(SimObject(localId = otherLocalId, fullId = otherAvatarId, pcode = PCode.AVATAR))

        // Local avatar attaches shared item on Chest (1).
        store.putForTest(
            SimObject(
                localId = selfAttachLocalId,
                fullId = UUID.randomUUID(),
                parentId = selfLocalId,
                attachmentPoint = 1,
                attachItemId = sharedItemId,
            ),
        )
        // Remote avatar attaches the same inventory item UUID on Right Hand (6).
        store.putForTest(
            SimObject(
                localId = otherAttachLocalId,
                fullId = UUID.randomUUID(),
                parentId = otherLocalId,
                attachmentPoint = 6,
                attachItemId = sharedItemId,
            ),
        )

        val selfFound = store.findByAttachItemId(sharedItemId, ownerLocalId = selfLocalId)
        val otherFound = store.findByAttachItemId(sharedItemId, ownerLocalId = otherLocalId)
        assertEquals(selfAttachLocalId, selfFound?.localId)
        assertEquals(1, selfFound?.attachmentPoint)
        assertEquals(otherAttachLocalId, otherFound?.localId)
        assertEquals(6, otherFound?.attachmentPoint)

        // WornAttachmentTracker resolves local avatar's point without interference from remote avatar.
        val tracker = WornAttachmentTracker()
        assertEquals(1, tracker.resolvePointId(sharedItemId, store, selfAvatarId))

        // Killing the remote avatar's attachment never removes the local avatar's entry.
        store.process(Received(Msg.KillObject, WireWriter().u8(1).u32(otherAttachLocalId).toByteArray()))
        assertNull(store.findByAttachItemId(sharedItemId, ownerLocalId = otherLocalId))
        val selfStillFound = store.findByAttachItemId(sharedItemId, ownerLocalId = selfLocalId)
        assertEquals(selfAttachLocalId, selfStillFound?.localId)
        assertEquals(1, tracker.resolvePointId(sharedItemId, store, selfAvatarId))
    }

    @Test
    fun `SceneStore preserves attachItemId across point changes and emits Detached on transition to point 0`() {
        val store = SceneStore()
        val selfAvatarId = UUID.randomUUID()
        val attachItemId = UUID.randomUUID()
        val attachFullId = UUID.randomUUID()
        val selfLocalId = 100L
        val attachLocalId = 500L

        store.putForTest(SimObject(localId = selfLocalId, fullId = selfAvatarId, pcode = PCode.AVATAR))

        // Initial ObjectUpdate: attached to Chest (1) with AttachItemID NameValue.
        store.process(
            Received(
                Msg.ObjectUpdate,
                encodeFullAttachmentUpdate(
                    localId = attachLocalId,
                    fullId = attachFullId,
                    parentId = selfLocalId,
                    stateByte = encodeAttachmentState(1),
                    nameValue = "AttachItemID STRING RW SV $attachItemId",
                ),
            ),
        )
        val initialEvents = store.drainAttachmentLifecycleEvents(selfLocalId)
        assertEquals(1, initialEvents.size)
        assertTrue(initialEvents.single() is SceneStore.AttachmentLifecycleEvent.Attached)
        assertEquals(attachItemId, store.get(attachLocalId)?.attachItemId)

        // Point change to Neck (39) WITHOUT repeating NameValue: attachItemId must be preserved.
        store.process(
            Received(
                Msg.ObjectUpdate,
                encodeFullAttachmentUpdate(
                    localId = attachLocalId,
                    fullId = attachFullId,
                    parentId = selfLocalId,
                    stateByte = encodeAttachmentState(39),
                    nameValue = "",
                ),
            ),
        )
        val afterPointChange = store.get(attachLocalId)
        assertNotNull(afterPointChange)
        assertEquals(39, afterPointChange!!.attachmentPoint)
        assertEquals(attachItemId, afterPointChange.attachItemId)
        val moveEvents = store.drainAttachmentLifecycleEvents(selfLocalId)
        assertEquals(1, moveEvents.size)
        val movedAttached = moveEvents.single() as SceneStore.AttachmentLifecycleEvent.Attached
        assertEquals(39, movedAttached.attachmentPoint)
        assertEquals(attachItemId, movedAttached.attachItemId)

        // Transition to attachmentPoint == 0 (detached): must emit Detached lifecycle event.
        store.process(
            Received(
                Msg.ObjectUpdate,
                encodeFullAttachmentUpdate(
                    localId = attachLocalId,
                    fullId = attachFullId,
                    parentId = selfLocalId,
                    stateByte = 0,
                    nameValue = "",
                ),
            ),
        )
        val detachEvents = store.drainAttachmentLifecycleEvents(selfLocalId)
        assertEquals(1, detachEvents.size)
        val detached = detachEvents.single() as SceneStore.AttachmentLifecycleEvent.Detached
        assertEquals(attachLocalId, detached.localId)
        assertEquals(39, detached.attachmentPoint)
        assertEquals(attachItemId, detached.attachItemId)
    }

    @Test
    fun `SceneStore recursively removes descendant child prims and auxiliary entries on ObjectChange Killed`() {
        val store = SceneStore()
        val rootFullId = UUID.randomUUID()
        val childFullId = UUID.randomUUID()
        val grandChildFullId = UUID.randomUUID()
        val rootId = 10L
        val childId = 11L
        val grandChildId = 12L

        store.putForTest(
            SimObject(
                localId = rootId,
                fullId = rootFullId,
                position = Vec3(10f, 10f, 20f),
                velocity = Vec3(1f, 0f, 0f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = childId,
                fullId = childFullId,
                parentId = rootId,
                position = Vec3(1f, 0f, 0f),
                angularVelocity = Vec3(0f, 0f, 1f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = grandChildId,
                fullId = grandChildFullId,
                parentId = childId,
                position = Vec3(0f, 1f, 0f),
            ),
        )
        store.applyOverride(OverridePayload(childId.toInt(), listOf(0 to MaterialOverride())))
        store.applyOverride(OverridePayload(grandChildId.toInt(), listOf(0 to MaterialOverride())))

        assertNotNull(store.get(childId))
        assertNotNull(store.get(grandChildId))
        assertNotNull(store.findByFullId(childFullId))
        assertNotNull(store.findByFullId(grandChildFullId))
        assertNotNull(store.overridesFor(childId))
        assertTrue(store.activeMovingCount() >= 2)

        store.process(Received(Msg.KillObject, WireWriter().u8(1).u32(rootId).toByteArray()))

        assertNull(store.get(rootId))
        assertNull(store.get(childId))
        assertNull(store.get(grandChildId))
        assertNull(store.findByFullId(rootFullId))
        assertNull(store.findByFullId(childFullId))
        assertNull(store.findByFullId(grandChildFullId))
        assertNull(store.overridesFor(childId))
        assertNull(store.overridesFor(grandChildId))
        assertEquals(0, store.activeMovingCount())
        assertEquals(0, store.trackedParentCountForTest())
        val killed = store.drainKilledFullIds()
        assertTrue(rootFullId in killed)
        assertTrue(childFullId in killed)
        assertTrue(grandChildFullId in killed)
    }

    // ---- Requirement 1 & 3: AvatarAppearance attachments + region switch reconciliation ------------

    @Test
    fun `region switch reconciles AvatarAppearance attachments, drops temporary item, and releases only lost RLVa locks`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val permItemId = UUID.randomUUID()
        val tempItemId = UUID.randomUUID()
        val permObjFullId = UUID.randomUUID()
        val tempObjFullId = UUID.randomUUID()

        val agentId = UUID.randomUUID()
        TestSim(agentId).use { sim1 ->
            TestSim(agentId).use { sim2 ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = createTestViewerSession(noopHttp(), scope)
                try {
                    session.connect(buildLogin(sim1, rootId, cofId))
                    val permItem = InventoryItem(permItemId, rootId, "Permanent Collar", 6, 6, "", UUID.randomUUID())
                    val tempItem = InventoryItem(tempItemId, rootId, "Temp Cuff", 6, 6, "", UUID.randomUUID())
                    setInventory(
                        session,
                        items = mapOf(rootId to listOf(permItem, tempItem), cofId to emptyList()),
                        loaded = setOf(rootId, cofId),
                    )

                    val selfLocalId = 100L
                    val permLocalId = 200L
                    val tempLocalId = 201L
                    session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                    session.scene.putForTest(
                        SimObject(
                            localId = permLocalId,
                            fullId = permObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = 39, // Neck
                            attachItemId = permItemId,
                        ),
                    )
                    session.scene.putForTest(
                        SimObject(
                            localId = tempLocalId,
                            fullId = tempObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = 5, // Left Hand
                            attachItemId = tempItemId,
                        ),
                    )
                    session.attachmentStateReconciler.recordAttach(setOf(permItemId), attachmentPt = 39)
                    session.attachmentStateReconciler.recordAttach(setOf(tempItemId), attachmentPt = 5)
                    assertEquals(setOf(permItemId, tempItemId), session.wornAttachmentIds.value)

                    // Both attachments set RLVa restrictions before crossing.
                    session.setRlvaEnabled(true)
                    val _ = session.rlva.processCommand(permObjFullId, "Permanent Collar", "@detach=n")
                    val _ = session.rlva.processCommand(tempObjFullId, "Temp Cuff", "@fly=n")
                    assertFalse(session.rlva.canFly())
                    assertTrue(session.rlva.isAnyObjectDetachLocked(setOf(permObjFullId)))

                    // Switch to region 2 (teleport / region crossing).
                    val priorEpoch = session.attachmentStateReconciler.currentTransitionEpoch()
                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = sim2.socket.localPort,
                        seedCapability = "http://sim2.test/seed",
                        startCapabilities = false,
                    )
                    assertTrue(session.attachmentStateReconciler.currentTransitionEpoch() > priorEpoch)

                    // Region 2 sends AvatarAppearance containing ONLY the permanent attachment.
                    sim2.inject(
                        encodeAvatarAppearance(
                            avatarId = agentId,
                            cofVersion = 2,
                            attachments = listOf(permItemId to 39),
                        ),
                    )
                    // Region 2 sends ObjectUpdate for local avatar and permanent attachment (temp attachment is gone).
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAvatarUpdate(localId = selfLocalId, fullId = agentId),
                            true,
                        ),
                    )
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = permLocalId,
                                fullId = permObjFullId,
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(39),
                                nameValue = "AttachItemID STRING RW SV $permItemId",
                            ),
                            true,
                        ),
                    )

                    val _ = session.wornAttachmentIds.awaitState(what = "temp attachment pruned after region switch") { worn ->
                        permItemId in worn && tempItemId !in worn
                    }

                    // AvatarAppearanceState stores the authoritative simulator attachment list.
                    val appearance = session.scene.avatarAppearance(agentId)
                    assertNotNull(appearance)
                    assertEquals(listOf(permItemId to 39), appearance!!.attachments)

                    // Permanent attachment's RLVa lock survives; temporary attachment's @fly=n is released!
                    val _ = session.rlvaRestrictions.awaitState(what = "lost temp attachment RLVa lock released") {
                        session.rlva.canFly()
                    }
                    assertTrue(
                        "Surviving permanent attachment RLVa lock must be preserved",
                        session.rlva.isAnyObjectDetachLocked(setOf(permObjFullId)),
                    )
                    assertTrue(
                        "Lost temporary attachment RLVa restriction must be released",
                        session.rlva.canFly(),
                    )
                    assertNull(session.resolveAttachmentPointName(tempItemId))
                    assertEquals("neck", session.resolveAttachmentPointName(permItemId))
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `region switch bounded grace window prunes unconfirmed temporary attachment even without AvatarAppearance`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val tempItemId = UUID.randomUUID()
        val tempObjFullId = UUID.randomUUID()

        val agentId = UUID.randomUUID()
        TestSim(agentId).use { sim1 ->
            TestSim(agentId).use { sim2 ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = createTestViewerSession(noopHttp(), scope)
                session.regionTransitionAttachmentGraceMs = 150L
                try {
                    session.connect(buildLogin(sim1, rootId, cofId))
                    val selfLocalId = 100L
                    session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                    session.scene.putForTest(
                        SimObject(
                            localId = 201L,
                            fullId = tempObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = 5,
                            attachItemId = tempItemId,
                        ),
                    )
                    session.attachmentStateReconciler.recordAttach(setOf(tempItemId), attachmentPt = 5)
                    session.setRlvaEnabled(true)
                    val _ = session.rlva.processCommand(tempObjFullId, "Temp Cuff", "@fly=n")
                    assertFalse(session.rlva.canFly())

                    // Cross to region 2 which never sends AvatarAppearance or the temp attachment.
                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = sim2.socket.localPort,
                        seedCapability = "http://sim2.test/seed",
                        startCapabilities = false,
                    )

                    val _ = session.wornAttachmentIds.awaitState(what = "temp attachment pruned after grace window") { worn ->
                        tempItemId !in worn
                    }
                    val _ = session.rlvaRestrictions.awaitState(what = "lost temp attachment RLVa lock released after grace window") {
                        session.rlva.canFly()
                    }
                    assertTrue("RLVa restriction from lost temp attachment must be released after grace window", session.rlva.canFly())
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `region switch holds transition for broadcast object UUIDs before ObjectUpdate and preserves surviving HUDs and RLVa locks`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val permItemId = UUID.randomUUID()
        val tempItemId = UUID.randomUUID()
        val hudItemId = UUID.randomUUID()
        val oldPermObjFullId = UUID.randomUUID()
        val newPermObjFullId = UUID.randomUUID()
        val tempObjFullId = UUID.randomUUID()
        val oldHudObjFullId = UUID.randomUUID()
        val newHudObjFullId = UUID.randomUUID()

        val agentId = UUID.randomUUID()
        TestSim(agentId).use { sim1 ->
            TestSim(agentId).use { sim2 ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = createTestViewerSession(noopHttp(), scope)
                session.regionTransitionAttachmentGraceMs = 30_000L
                try {
                    session.connect(buildLogin(sim1, rootId, cofId))
                    val selfLocalId = 100L
                    session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                    session.scene.putForTest(
                        SimObject(
                            localId = 200L,
                            fullId = oldPermObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = 39, // Neck
                            attachItemId = permItemId,
                        ),
                    )
                    session.scene.putForTest(
                        SimObject(
                            localId = 201L,
                            fullId = tempObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = 5, // Left Hand
                            attachItemId = tempItemId,
                        ),
                    )
                    session.scene.putForTest(
                        SimObject(
                            localId = 202L,
                            fullId = oldHudObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = AttachmentPoint.HUD_CENTER,
                            attachItemId = hudItemId,
                        ),
                    )
                    session.attachmentStateReconciler.recordAttach(setOf(permItemId), attachmentPt = 39)
                    session.attachmentStateReconciler.recordAttach(setOf(tempItemId), attachmentPt = 5)
                    session.attachmentStateReconciler.recordAttach(setOf(hudItemId), attachmentPt = AttachmentPoint.HUD_CENTER)

                    session.setRlvaEnabled(true)
                    val _ = session.rlva.processCommand(oldPermObjFullId, "Permanent Collar", "@detach=n")
                    val _ = session.rlva.processCommand(tempObjFullId, "Temp Cuff", "@fly=n")
                    val _ = session.rlva.processCommand(oldHudObjFullId, "Status HUD", "@sit=n")
                    assertFalse(session.rlva.canFly())
                    assertFalse(session.rlva.canSit())

                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = sim2.socket.localPort,
                        seedCapability = "http://sim2.test/seed",
                        startCapabilities = false,
                    )

                    // Region 2 sends broadcast AvatarAppearance with the re-rezzed body object's raw fullId (HUD omitted),
                    // followed by the local avatar ObjectUpdate BEFORE any attachment ObjectUpdates arrive.
                    sim2.inject(
                        encodeAvatarAppearance(
                            avatarId = agentId,
                            cofVersion = 2,
                            attachments = listOf(newPermObjFullId to 39),
                        ),
                    )
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAvatarUpdate(localId = selfLocalId, fullId = agentId),
                            true,
                        ),
                    )
                    session.scene.awaitSceneValue(what = "avatar and appearance observed in region 2") { scene ->
                        if (scene.findByFullId(agentId) != null && scene.avatarAppearance(agentId) != null) Unit else null
                    }

                    // Raw object UUID must NEVER enter wornAttachmentIds or WornAttachmentTracker,
                    // and the HUD + its RLVa lock must NOT be prematurely pruned.
                    assertFalse("Raw object fullId must not enter wornAttachmentIds", newPermObjFullId in session.wornAttachmentIds.value)
                    assertNull(session.resolveAttachmentPointName(newPermObjFullId))
                    assertTrue("Prior HUD must survive while awaiting attachment ObjectUpdates", hudItemId in session.wornAttachmentIds.value)
                    assertFalse("Prior HUD RLVa lock must remain active", session.rlva.canSit())
                    assertTrue("Transition must hold until pending objects and prior HUDs resolve", tempItemId in session.wornAttachmentIds.value)

                    // Body attachment ObjectUpdate arrives with AttachItemID -> resolves newPermObjFullId,
                    // but transition still holds for prior HUD confirmation.
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = 300L,
                                fullId = newPermObjFullId,
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(39),
                                nameValue = "AttachItemID STRING RW SV $permItemId",
                            ),
                            true,
                        ),
                    )
                    val _ = session.scene.awaitSceneValue(what = "re-rezzed body attachment observed") { scene ->
                        scene.findByFullId(newPermObjFullId)
                    }
                    assertFalse(newPermObjFullId in session.wornAttachmentIds.value)
                    assertTrue("HUD must remain worn before its ObjectUpdate arrives", hudItemId in session.wornAttachmentIds.value)
                    assertFalse("HUD RLVa lock must still be active before HUD ObjectUpdate", session.rlva.canSit())

                    // HUD ObjectUpdate arrives -> satisfies priorHudIds gate and finalizes early (without waiting 30s).
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = 302L,
                                fullId = newHudObjFullId,
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(AttachmentPoint.HUD_CENTER),
                                nameValue = "AttachItemID STRING RW SV $hudItemId",
                            ),
                            true,
                        ),
                    )
                    val _ = session.wornAttachmentIds.awaitState(what = "temp attachment pruned once HUD confirms") { worn ->
                        tempItemId !in worn
                    }
                    val _ = session.rlvaRestrictions.awaitState(what = "lost temp attachment RLVa lock released once HUD confirms") {
                        session.rlva.canFly()
                    }

                    assertEquals(setOf(permItemId, hudItemId), session.wornAttachmentIds.value)
                    assertTrue("Surviving body attachment RLVa lock must be preserved", session.rlva.isAnyObjectDetachLocked(setOf(oldPermObjFullId)))
                    assertFalse("Surviving HUD RLVa lock must be preserved", session.rlva.canSit())
                    assertTrue("Lost temp attachment RLVa lock must be released", session.rlva.canFly())
                    assertEquals("neck", session.resolveAttachmentPointName(permItemId))
                    assertEquals("hud center", session.resolveAttachmentPointName(hudItemId))
                    assertNull(session.resolveAttachmentPointName(tempItemId))
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `region switch prunes lost HUD and releases its RLVa lock when grace timeout expires`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val permItemId = UUID.randomUUID()
        val lostHudItemId = UUID.randomUUID()
        val permObjFullId = UUID.randomUUID()
        val lostHudObjFullId = UUID.randomUUID()

        val agentId = UUID.randomUUID()
        TestSim(agentId).use { sim1 ->
            TestSim(agentId).use { sim2 ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = createTestViewerSession(noopHttp(), scope)
                session.regionTransitionAttachmentGraceMs = 200L
                try {
                    session.connect(buildLogin(sim1, rootId, cofId))
                    val selfLocalId = 100L
                    session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                    session.scene.putForTest(
                        SimObject(
                            localId = 200L,
                            fullId = permObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = 39,
                            attachItemId = permItemId,
                        ),
                    )
                    session.scene.putForTest(
                        SimObject(
                            localId = 202L,
                            fullId = lostHudObjFullId,
                            parentId = selfLocalId,
                            attachmentPoint = AttachmentPoint.HUD_TOP,
                            attachItemId = lostHudItemId,
                        ),
                    )
                    session.attachmentStateReconciler.recordAttach(setOf(permItemId), attachmentPt = 39)
                    session.attachmentStateReconciler.recordAttach(setOf(lostHudItemId), attachmentPt = AttachmentPoint.HUD_TOP)
                    session.setRlvaEnabled(true)
                    val _ = session.rlva.processCommand(permObjFullId, "Permanent Collar", "@detach=n")
                    val _ = session.rlva.processCommand(lostHudObjFullId, "Lost HUD", "@fly=n")
                    assertFalse(session.rlva.canFly())

                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = sim2.socket.localPort,
                        seedCapability = "http://sim2.test/seed",
                        startCapabilities = false,
                    )

                    // Region 2 sends AvatarAppearance with the surviving body attachment's object UUID (unchanged fullId)
                    // and its ObjectUpdate, but the HUD never arrives.
                    sim2.inject(
                        encodeAvatarAppearance(
                            avatarId = agentId,
                            cofVersion = 2,
                            attachments = listOf(permObjFullId to 39),
                        ),
                    )
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAvatarUpdate(localId = selfLocalId, fullId = agentId),
                            true,
                        ),
                    )
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = 200L,
                                fullId = permObjFullId,
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(39),
                                nameValue = "AttachItemID STRING RW SV $permItemId",
                            ),
                            true,
                        ),
                    )

                    val _ = session.wornAttachmentIds.awaitState(what = "lost HUD pruned after grace timeout") { worn ->
                        lostHudItemId !in worn
                    }
                    val _ = session.rlvaRestrictions.awaitState(what = "lost HUD RLVa lock released on grace timeout") {
                        session.rlva.canFly()
                    }
                    assertEquals(setOf(permItemId), session.wornAttachmentIds.value)
                    assertTrue("Lost HUD RLVa lock must be released on grace timeout", session.rlva.canFly())
                    assertTrue(
                        "Surviving body attachment RLVa lock must be preserved",
                        session.rlva.isAnyObjectDetachLocked(setOf(permObjFullId)),
                    )
                    assertNull(session.resolveAttachmentPointName(lostHudItemId))
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `reconciler maps prior object UUIDs, skips unknown raw UUIDs, and finalizes early on mid-transition HUD detach`() {
        val reconciler = AttachmentStateReconciler()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val selfLocalId = 100L
        val permItemId = UUID.randomUUID()
        val tempItemId = UUID.randomUUID()
        val hudItemId = UUID.randomUUID()
        val newItemId = UUID.randomUUID()
        val permObjFullId = UUID.randomUUID()
        val tempObjFullId = UUID.randomUUID()
        val hudObjFullId = UUID.randomUUID()
        val unknownObjFullId = UUID.randomUUID()
        val identity: (Set<UUID>) -> Set<UUID> = { it }

        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))
        scene.putForTest(
            SimObject(
                localId = 200L,
                fullId = permObjFullId,
                parentId = selfLocalId,
                attachmentPoint = 39,
                attachItemId = permItemId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 201L,
                fullId = tempObjFullId,
                parentId = selfLocalId,
                attachmentPoint = 5,
                attachItemId = tempItemId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 202L,
                fullId = hudObjFullId,
                parentId = selfLocalId,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                attachItemId = hudItemId,
            ),
        )
        reconciler.recordAttach(setOf(permItemId), attachmentPt = 39)
        reconciler.recordAttach(setOf(tempItemId), attachmentPt = 5)
        reconciler.recordAttach(setOf(hudItemId), attachmentPt = AttachmentPoint.HUD_CENTER)

        val _ = reconciler.beginRegionTransition(scene, selfId, identity)
        scene.clear()
        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))

        // AvatarAppearance arrives before attachment ObjectUpdates with:
        // - permObjFullId (known from priorItemIdsByObjectId -> maps back to permItemId)
        // - unknownObjFullId (new object fullId -> skipped from wornAttachmentIds, tracked in pendingAppearanceFullIds)
        val appearanceResult = reconciler.onAvatarAppearanceAttachments(
            attachments = listOf(permObjFullId to 39, unknownObjFullId to 6),
            scene = scene,
            selfId = selfId,
            expandIds = identity,
        )
        assertFalse("Transition must not finalize while unknownObjFullId and prior HUD are pending", appearanceResult.completed)
        assertFalse("Prior object fullId must not enter wornAttachmentIds", permObjFullId in reconciler.wornAttachmentIds.value)
        assertFalse("Unknown object fullId must not enter wornAttachmentIds", unknownObjFullId in reconciler.wornAttachmentIds.value)
        assertNull(reconciler.resolvePointId(unknownObjFullId, scene, selfId))
        assertEquals(39, reconciler.resolvePointId(permItemId, scene, selfId))

        // ObjectUpdate resolves unknownObjFullId -> removes from pendingAppearanceFullIds,
        // but prior HUD is still neither confirmed nor detached.
        reconciler.onSimulatorAttached(
            attachItemId = newItemId,
            fullId = unknownObjFullId,
            attachmentPoint = 6,
            expandIds = identity,
        )
        val afterBodyAttach = reconciler.onSceneObjectsObserved(scene, selfId, identity)
        assertFalse("Transition must still wait for prior HUD confirmation or detach", afterBodyAttach.completed)

        // User detaches the prior HUD mid-transition -> satisfies priorHudIds gate and finalizes early.
        reconciler.recordDetach(setOf(hudItemId), recordOptimisticCofRemoval = false)
        val afterHudDetach = reconciler.onSceneObjectsObserved(scene, selfId, identity)
        assertTrue("Transition must finalize early once prior HUD is detached", afterHudDetach.completed)
        assertTrue(tempItemId in afterHudDetach.prunedItemIds)
        assertTrue(tempObjFullId in afterHudDetach.rlvaReleaseIds)
        assertEquals(setOf(permItemId, newItemId), reconciler.wornAttachmentIds.value)
    }

    // ---- Requirement 8: Default-point replacement, batch outfit attach, RLVa shared folder ---------

    @Test
    fun `default-point replacement resolves known point or defers cleanup to simulator Detached event`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val oldItemId = UUID.randomUUID()
        val newKnownPointItemId = UUID.randomUUID()
        val newUnknownPointItemId = UUID.randomUUID()

        val agentId = UUID.randomUUID()
        TestSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val oldItem = InventoryItem(oldItemId, rootId, "Old Jacket", 6, 6, "", UUID.randomUUID())
                val newKnownItem = InventoryItem(newKnownPointItemId, rootId, "New Jacket", 6, 6, "", UUID.randomUUID())
                val newUnknownItem = InventoryItem(newUnknownPointItemId, rootId, "Mystery Attachment", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(rootId to listOf(oldItem, newKnownItem, newUnknownItem), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                )

                val selfLocalId = 100L
                val oldLocalId = 200L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = oldLocalId,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 1, // Chest
                        attachItemId = oldItemId,
                    ),
                )

                // Attach oldItem on Chest (1) and record fallback point 1 for newKnownItem (known from prior wear).
                assertTrue(session.attachInventoryItemResult(oldItem, attachmentPt = 1, add = false).isSuccess)
                session.attachmentStateReconciler.tracker.recordFallback(newKnownPointItemId, 1)

                // Default-point replacement (attachmentPt = 0, add = false) with known point resolves Chest (1)
                // and immediately displaces oldItem from wornAttachmentIds and fallback tracker.
                assertTrue(session.attachInventoryItemResult(newKnownItem, attachmentPt = 0, add = false).isSuccess)
                assertFalse("Displaced item must be removed from wornAttachmentIds", oldItemId in session.wornAttachmentIds.value)
                assertTrue(newKnownPointItemId in session.wornAttachmentIds.value)
                assertEquals("chest", session.resolveAttachmentPointName(newKnownPointItemId))
                // Once simulator kills oldLocalId, resolveAttachmentPointName(oldItemId) is null (no stale fallback).
                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(oldLocalId).toByteArray(), true))
                session.scene.awaitSceneValue(what = "oldItem killed") { if (it.get(oldLocalId) == null) Unit else null }
                assertNull(session.resolveAttachmentPointName(oldItemId))

                // Default-point replacement with unknown point registers pending unknown-point entry
                // and defers displaced cleanup to simulator KillObject / Detached event.
                assertTrue(session.attachInventoryItemResult(newUnknownItem, attachmentPt = 0, add = false).isSuccess)
                assertTrue(newUnknownPointItemId in session.wornAttachmentIds.value)
                assertTrue(newUnknownPointItemId in session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds())

                // Simulator confirms newUnknownItem on Skull (2) and kills old object -> pending promoted!
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = 205L,
                            fullId = UUID.randomUUID(),
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(2),
                            nameValue = "AttachItemID STRING RW SV $newUnknownPointItemId",
                        ),
                        true,
                    ),
                )
                val _ = session.scene.awaitSceneValue(what = "newUnknownItem confirmed on Skull") { scene ->
                    scene.findByAttachItemId(newUnknownPointItemId, ownerLocalId = selfLocalId)
                }
                val _ = session.attachmentStateReconciler.pendingUnknownPointIds.awaitState(
                    what = "newUnknownItem promoted out of pending unknown-point",
                ) { newUnknownPointItemId !in it }
                assertFalse(newUnknownPointItemId in session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds())
                assertEquals("skull", session.resolveAttachmentPointName(newUnknownPointItemId))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `batch outfit attach registers pending unknown-point entries until simulator confirms real points`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        val hatItemId = UUID.randomUUID()
        val swordItemId = UUID.randomUUID()

        val agentId = UUID.randomUUID()
        TestSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(InventoryFolder(outfitId, rootId, "Adventurer", -1, 1)),
                    ),
                )
                val hatItem = InventoryItem(hatItemId, outfitId, "Wizard Hat", 6, 6, "", UUID.randomUUID())
                val swordItem = InventoryItem(swordItemId, outfitId, "Iron Sword", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(rootId to emptyList(), cofId to emptyList(), outfitId to listOf(hatItem, swordItem)),
                    loaded = setOf(rootId, cofId, outfitId),
                )
                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))

                val res = session.wearOutfitFolderResult(outfitId, replace = false)
                assertTrue("Expected outfit attach success, got $res", res is OutfitActionResult.Success)
                assertTrue(hatItemId in session.wornAttachmentIds.value)
                assertTrue(swordItemId in session.wornAttachmentIds.value)
                val pending = session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds()
                assertTrue("Batch attach must register hat as pending unknown-point", hatItemId in pending)
                assertTrue("Batch attach must register sword as pending unknown-point", swordItemId in pending)
                // Must NOT have stored bogus point 0 or 0x80.
                assertNull(session.resolveAttachmentPointName(hatItemId))

                // Simulator confirms hat on Skull (2) -> promoted out of pending into WornAttachmentTracker.
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = 301L,
                            fullId = UUID.randomUUID(),
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(2),
                            nameValue = "AttachItemID STRING RW SV $hatItemId",
                        ),
                        true,
                    ),
                )
                val _ = session.scene.awaitSceneValue(what = "hat attached on Skull") { scene ->
                    scene.findByAttachItemId(hatItemId, ownerLocalId = selfLocalId)
                }
                val _ = session.attachmentStateReconciler.pendingUnknownPointIds.awaitState(
                    what = "hat promoted out of pending unknown-point",
                ) { hatItemId !in it }
                assertFalse(hatItemId in session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds())
                assertEquals("skull", session.resolveAttachmentPointName(hatItemId))
                assertTrue(swordItemId in session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `RLVa shared folder attach and detach synchronize wornAttachmentIds, WornAttachmentTracker, and restrictions`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val rlvRootId = UUID.randomUUID()
        val cuffsFolderId = UUID.randomUUID()
        val cuffItemId = UUID.randomUUID()
        val cuffFullId = UUID.randomUUID()
        val controllerId = UUID.randomUUID()

        val agentId = UUID.randomUUID()
        TestSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(
                            InventoryFolder(rlvRootId, rootId, "#RLV", -1, 1),
                            InventoryFolder(cuffsFolderId, rlvRootId, "Cuffs", -1, 1),
                        ),
                    ),
                )
                val cuffItem = InventoryItem(cuffItemId, cuffsFolderId, "Wrist Cuff", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(
                        rootId to emptyList(),
                        cofId to emptyList(),
                        rlvRootId to emptyList(),
                        cuffsFolderId to listOf(cuffItem),
                    ),
                    loaded = setOf(rootId, cofId, rlvRootId, cuffsFolderId),
                )
                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.setRlvaEnabled(true)

                // Send @attach:Cuffs=force via OwnerSay chat.
                sim.inject(
                    encodeOwnerSay(
                        sourceId = controllerId,
                        ownerId = agentId,
                        fromName = "RLV Controller",
                        message = "@attach:Cuffs=force",
                    ),
                )
                val _ = session.wornAttachmentIds.awaitState(what = "RLVa shared attach tracked") { cuffItemId in it }
                assertTrue(cuffItemId in session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds())

                // Simulator rezzes the cuff on Left Hand (5) and cuff sets @fly=n.
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = 401L,
                            fullId = cuffFullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(5),
                            nameValue = "AttachItemID STRING RW SV $cuffItemId",
                        ),
                        true,
                    ),
                )
                val _ = session.scene.awaitSceneValue(what = "cuff rezzed") { it.findByAttachItemId(cuffItemId, ownerLocalId = selfLocalId) }
                assertEquals("left hand", session.resolveAttachmentPointName(cuffItemId))
                val _ = session.rlva.processCommand(cuffFullId, "Wrist Cuff", "@fly=n")
                assertFalse(session.rlva.canFly())

                // Send @detach:Cuffs=force via OwnerSay chat.
                sim.inject(
                    encodeOwnerSay(
                        sourceId = controllerId,
                        ownerId = agentId,
                        fromName = "RLV Controller",
                        message = "@detach:Cuffs=force",
                    ),
                )
                val _ = session.wornAttachmentIds.awaitState(what = "RLVa shared detach cleared") { cuffItemId !in it }
                val _ = session.rlvaRestrictions.awaitState(what = "detached cuff RLVa restriction released") {
                    session.rlva.canFly()
                }
                assertTrue("Detached cuff must release its RLVa restriction", session.rlva.canFly())
                assertFalse(cuffItemId in session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    // ---- Simulator-initiated permanent attachment COF reconciliation ------------------------------

    @Test
    fun `simulator-initiated permanent attachment without recordWorldAttach links into COF and persists in saved and updated outfits`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val existingOutfitId = UUID.randomUUID()
        val savedOutfitId = UUID.randomUUID()
        val scriptedItemId = UUID.randomUUID()
        val scriptedObjFullId = UUID.randomUUID()
        val worldObjFullId = UUID.randomUUID()
        val worldItemId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L
        val worldLocalId = 300L

        val createdLinksByFolder = java.util.concurrent.ConcurrentHashMap<UUID, CopyOnWriteArrayList<UUID>>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(Charsets.UTF_8),
                )

                method == "POST" && url.startsWith("http://sim.test/ais/category/$myOutfitsId?tid=") -> {
                    val respXml = Llsd.toXml(
                        mapOf(
                            "category_id" to myOutfitsId,
                            "_embedded" to mapOf(
                                "categories" to mapOf(
                                    savedOutfitId.toString() to mapOf(
                                        "category_id" to savedOutfitId,
                                        "parent_id" to myOutfitsId,
                                        "name" to "Scripted Outfit",
                                        "type_default" to 47,
                                    ),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                }

                method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                    val folderId = UUID.fromString(url.substringAfter("/ais/category/").substringBefore('?'))
                    val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                    val reqLinks = (parsed?.get("links") as? List<*>).orEmpty()
                    val embeddedLinks = LinkedHashMap<String, Any>()
                    val bucket = createdLinksByFolder.computeIfAbsent(folderId) { CopyOnWriteArrayList() }
                    for (entry in reqLinks) {
                        val map = entry as? Map<*, *> ?: continue
                        val linkedId = map["linked_id"] as? UUID ?: continue
                        val newLinkId = UUID.randomUUID()
                        bucket += linkedId
                        embeddedLinks[newLinkId.toString()] = mapOf(
                            "item_id" to newLinkId,
                            "linked_id" to linkedId,
                        )
                    }
                    val respXml = Llsd.toXml(
                        mapOf(
                            "category_id" to folderId,
                            "_embedded" to mapOf("links" to embeddedLinks),
                        ),
                    )
                    HttpResponse(201, respXml.toByteArray(Charsets.UTF_8))
                }

                method == "DELETE" && url.startsWith("http://sim.test/ais/item/") ->
                    HttpResponse(200, ByteArray(0))

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        TestSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(
                            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                            InventoryFolder(existingOutfitId, myOutfitsId, "Existing Outfit", 47, 1),
                        ),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                val scriptedItem = InventoryItem(scriptedItemId, rootId, "Experience HUD", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(
                        rootId to listOf(scriptedItem),
                        cofId to emptyList(),
                        myOutfitsId to emptyList(),
                        existingOutfitId to emptyList(),
                    ),
                    loaded = setOf(rootId, cofId, myOutfitsId, existingOutfitId),
                )
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(SimObject(localId = worldLocalId, fullId = worldObjFullId, parentId = 0L))

                // Settle initial login region transition via AvatarAppearance before scripted attach arrives.
                sim.inject(encodeAvatarAppearance(avatarId = agentId, cofVersion = 1, attachments = emptyList()))
                session.scene.awaitSceneValue(what = "initial login appearance") { scene ->
                    if (scene.avatarAppearance(agentId) != null) Unit else null
                }
                val _ = session.attachmentStateReconciler.regionTransitionActive.awaitState(what = "initial login transition finalized") { !it }

                // Simulator attaches a permanent scripted item with NO prior recordWorldAttach call.
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = 501L,
                            fullId = scriptedObjFullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(AttachmentPoint.HUD_CENTER),
                            nameValue = "AttachItemID STRING RW SV $scriptedItemId",
                        ),
                        true,
                    ),
                )

                val _ = session.inventory.awaitState(what = "scripted permanent attachment linked in COF") { inv ->
                    inv.items[cofId].orEmpty().any { it.assetType == ViewerSession.AT_LINK && it.assetId == scriptedItemId }
                }
                assertEquals(
                    "Scripted permanent attachment must create exactly one COF link",
                    1,
                    createdLinksByFolder[cofId]?.count { it == scriptedItemId } ?: 0,
                )

                // Saving a new outfit includes the scripted permanent attachment.
                val saveResult = session.saveCurrentOutfitResult("Scripted Outfit")
                assertTrue("Expected SaveOutfitResult.Success, got $saveResult", saveResult is SaveOutfitResult.Success)
                assertTrue(
                    "Saved outfit must link scripted permanent attachment",
                    scriptedItemId in createdLinksByFolder[savedOutfitId].orEmpty(),
                )

                // Updating an existing outfit in place also includes the scripted permanent attachment.
                val updateResult = session.updateCurrentOutfitInPlace(existingOutfitId)
                assertTrue("Expected OutfitActionResult.Success, got $updateResult", updateResult is OutfitActionResult.Success)
                assertTrue(
                    "Updated outfit must link scripted permanent attachment",
                    scriptedItemId in createdLinksByFolder[existingOutfitId].orEmpty(),
                )

                // Local world attach still clears pendingWorldAttaches when confirmed and links into COF.
                assertTrue(session.attachWorldObject(worldLocalId, attachmentPt = 5, add = true))
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = worldLocalId,
                            fullId = worldObjFullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(5),
                            nameValue = "AttachItemID STRING RW SV $worldItemId",
                        ),
                        true,
                    ),
                )
                val _ = session.inventory.awaitState(what = "world attachment linked in COF") { inv ->
                    inv.items[cofId].orEmpty().any { it.assetType == ViewerSession.AT_LINK && it.assetId == worldItemId }
                }
                assertFalse(
                    "Confirmed world attach must consume its pendingWorldAttaches entry",
                    session.attachmentStateReconciler.consumePendingWorldAttach(worldLocalId, worldObjFullId),
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `temporary attachment never queues COF link addition and is pruned on detach`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val tempItemId = UUID.randomUUID()
        val tempObjFullId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L
        val tempLocalId = 601L
        val cofPostCount = java.util.concurrent.atomic.AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(Charsets.UTF_8),
                )

                method == "POST" && url.startsWith("http://sim.test/ais/category/$cofId") -> {
                    cofPostCount.incrementAndGet()
                    HttpResponse(200, """{"item_id":"${UUID.randomUUID()}"}""".toByteArray(Charsets.UTF_8))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        TestSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                setInventory(
                    session,
                    items = mapOf(rootId to emptyList(), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                )
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))

                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = tempLocalId,
                            fullId = tempObjFullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(5),
                            nameValue = "AttachItemID STRING RW SV $tempItemId",
                            updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                        ),
                        true,
                    ),
                )
                val _ = session.scene.awaitSceneValue(what = "temporary attachment observed") { it.get(tempLocalId) }
                kotlinx.coroutines.delay(150)

                assertEquals("Temporary attachment must never queue a COF link addition", 0, cofPostCount.get())
                assertTrue(session.inventory.value.items[cofId].orEmpty().isEmpty())
                assertFalse(tempItemId in session.wornAttachmentIds.value)

                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(tempLocalId).toByteArray(), true))
                session.scene.awaitSceneValue(what = "temporary attachment killed") { if (it.get(tempLocalId) == null) Unit else null }
                assertFalse(tempItemId in session.wornAttachmentIds.value)
                assertEquals(0, cofPostCount.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `permanent attachments arriving before COF loads or during active region transition do not enqueue COF writes`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val loginItemId = UUID.randomUUID()
        val transitionItemId = UUID.randomUUID()
        val postTransitionItemId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L
        val cofCreatedTargets = CopyOnWriteArrayList<UUID>()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(Charsets.UTF_8),
                )

                method == "POST" && url.startsWith("http://sim.test/ais/category/$cofId?tid=") -> {
                    val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                    val reqLinks = (parsed?.get("links") as? List<*>).orEmpty()
                    val embeddedLinks = LinkedHashMap<String, Any>()
                    for (entry in reqLinks) {
                        val map = entry as? Map<*, *> ?: continue
                        val linkedId = map["linked_id"] as? UUID ?: continue
                        val newLinkId = UUID.randomUUID()
                        cofCreatedTargets += linkedId
                        embeddedLinks[newLinkId.toString()] = mapOf(
                            "item_id" to newLinkId,
                            "linked_id" to linkedId,
                        )
                    }
                    HttpResponse(
                        201,
                        Llsd.toXml(
                            mapOf(
                                "category_id" to cofId,
                                "_embedded" to mapOf("links" to embeddedLinks),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        TestSim(agentId).use { sim1 ->
            TestSim(agentId).use { sim2 ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.regionTransitionAttachmentGraceMs = 30_000L
                try {
                    session.connect(buildLogin(sim1, rootId, cofId))
                    val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }

                    // 1) Before COF finishes loading (even after initial login transition settles),
                    // simulator-confirmed attachments are tracked as worn but skip COF writes.
                    setInventory(
                        session,
                        items = mapOf(rootId to emptyList()),
                        loaded = setOf(rootId), // cofId intentionally NOT loaded yet
                    )
                    session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                    sim1.inject(encodeAvatarAppearance(avatarId = agentId, cofVersion = 1, attachments = emptyList()))
                    session.scene.awaitSceneValue(what = "initial login appearance") { scene ->
                        if (scene.avatarAppearance(agentId) != null) Unit else null
                    }
                    val _ = session.attachmentStateReconciler.regionTransitionActive.awaitState(what = "initial login transition finalized") { !it }
                    sim1.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = 201L,
                                fullId = UUID.randomUUID(),
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(1),
                                nameValue = "AttachItemID STRING RW SV $loginItemId",
                            ),
                            true,
                        ),
                    )
                    val _ = session.wornAttachmentIds.awaitState(what = "login attachment tracked while COF unloaded") {
                        loginItemId in it
                    }
                    kotlinx.coroutines.delay(150)
                    assertTrue("Must not enqueue COF writes before COF loads: $cofCreatedTargets", cofCreatedTargets.isEmpty())

                    // 2) Mark COF loaded, then enter a region transition: re-rezzed attachments must not enqueue COF writes.
                    setInventory(
                        session,
                        items = mapOf(rootId to emptyList(), cofId to emptyList()),
                        loaded = setOf(rootId, cofId),
                    )
                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = sim2.socket.localPort,
                        seedCapability = "http://sim.test/seed",
                        startCapabilities = true,
                    )
                    val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap after region switch") { it["InventoryAPIv3"] != null }
                    assertTrue(session.attachmentStateReconciler.hasActiveRegionTransition())
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAvatarUpdate(localId = selfLocalId, fullId = agentId),
                            true,
                        ),
                    )
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = 202L,
                                fullId = UUID.randomUUID(),
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(39),
                                nameValue = "AttachItemID STRING RW SV $transitionItemId",
                            ),
                            true,
                        ),
                    )
                    val _ = session.wornAttachmentIds.awaitState(what = "transition attachment tracked") {
                        transitionItemId in it
                    }
                    kotlinx.coroutines.delay(150)
                    assertTrue("Must not enqueue COF writes during active region transition: $cofCreatedTargets", cofCreatedTargets.isEmpty())

                    // 3) Complete the region transition via AvatarAppearance; subsequent scripted attach DOES link into COF.
                    sim2.inject(
                        encodeAvatarAppearance(
                            avatarId = agentId,
                            cofVersion = 2,
                            attachments = listOf(transitionItemId to 39),
                        ),
                    )
                    session.scene.awaitSceneValue(what = "region transition appearance") { scene ->
                        if (scene.avatarAppearance(agentId)?.cofVersion == 2) Unit else null
                    }
                    val _ = session.attachmentStateReconciler.regionTransitionActive.awaitState(what = "region transition finalized") { !it }
                    assertTrue("Finalizing transition must not enqueue COF writes: $cofCreatedTargets", cofCreatedTargets.isEmpty())

                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = 203L,
                                fullId = UUID.randomUUID(),
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(6),
                                nameValue = "AttachItemID STRING RW SV $postTransitionItemId",
                            ),
                            true,
                        ),
                    )
                    val _ = session.inventory.awaitState(what = "post-transition scripted attachment linked in COF") { inv ->
                        inv.items[cofId].orEmpty().any { it.assetType == ViewerSession.AT_LINK && it.assetId == postTransitionItemId }
                    }
                    assertEquals(listOf(postTransitionItemId), cofCreatedTargets.toList())
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `SceneStore drainKilledObjects classifies attached roots, attached child prims, and world objects`() {
        val store = SceneStore()
        val selfId = UUID.randomUUID()
        val selfLocalId = 100L
        val attachRootLocalId = 201L
        val attachChildLocalId = 202L
        val worldRootLocalId = 301L
        val worldChildLocalId = 302L
        val attachItemId = UUID.randomUUID()
        val attachRootFullId = UUID.randomUUID()
        val attachChildFullId = UUID.randomUUID()
        val worldRootFullId = UUID.randomUUID()
        val worldChildFullId = UUID.randomUUID()

        store.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))
        store.putForTest(
            SimObject(
                localId = attachRootLocalId,
                fullId = attachRootFullId,
                parentId = selfLocalId,
                attachmentPoint = 5,
                attachItemId = attachItemId,
            ),
        )
        store.putForTest(
            SimObject(
                localId = attachChildLocalId,
                fullId = attachChildFullId,
                parentId = attachRootLocalId,
                attachmentPoint = 0,
            ),
        )
        store.putForTest(SimObject(localId = worldRootLocalId, fullId = worldRootFullId, parentId = 0L))
        store.putForTest(SimObject(localId = worldChildLocalId, fullId = worldChildFullId, parentId = worldRootLocalId))
        val _ = store.drainAttachmentLifecycleEvents(selfLocalId)

        // 1) Killing a world linkset classifies both root and child as non-attached.
        val _ = store.process(
            Received(
                Msg.KillObject,
                WireWriter().u8(1).u32(worldRootLocalId).toByteArray(),
            ),
        )
        val worldBatch = store.drainKilledObjects()
        assertEquals(setOf(worldRootFullId, worldChildFullId), worldBatch.allFullIds)
        assertEquals(setOf(worldRootFullId, worldChildFullId), worldBatch.nonAttachedFullIds)
        assertTrue(worldBatch.attachedFullIds.isEmpty())

        // 2) Killing an attached child prim individually classifies it as attached.
        val _ = store.process(
            Received(
                Msg.KillObject,
                WireWriter().u8(1).u32(attachChildLocalId).toByteArray(),
            ),
        )
        val childBatch = store.drainKilledObjects()
        assertEquals(setOf(attachChildFullId), childBatch.allFullIds)
        assertEquals(setOf(attachChildFullId), childBatch.attachedFullIds)
        assertTrue(childBatch.nonAttachedFullIds.isEmpty())

        // 3) Re-add the child prim and kill the attachment root: both root and child are attached,
        // and the Detached lifecycle event carries descendantFullIds.
        store.putForTest(
            SimObject(
                localId = attachChildLocalId,
                fullId = attachChildFullId,
                parentId = attachRootLocalId,
                attachmentPoint = 0,
            ),
        )
        val _ = store.process(
            Received(
                Msg.KillObject,
                WireWriter().u8(1).u32(attachRootLocalId).toByteArray(),
            ),
        )
        val rootBatch = store.drainKilledObjects()
        assertEquals(setOf(attachRootFullId, attachChildFullId), rootBatch.allFullIds)
        assertEquals(setOf(attachRootFullId, attachChildFullId), rootBatch.attachedFullIds)
        assertTrue(rootBatch.nonAttachedFullIds.isEmpty())
        val detached = store.drainAttachmentLifecycleEvents(selfLocalId).single() as SceneStore.AttachmentLifecycleEvent.Detached
        assertEquals(attachRootFullId, detached.fullId)
        assertEquals(setOf(attachChildFullId), detached.descendantFullIds)
    }

    @Test
    fun `KillObject during active CrossedRegion handoff preserves COF link and worn attachment root and child RLVa locks while releasing world object locks`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val wornItemId = UUID.randomUUID()
        val cofLinkId = UUID.randomUUID()
        val attachRootFullId = UUID.randomUUID()
        val attachChildFullId = UUID.randomUUID()
        val worldObjFullId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L
        val attachRootLocalId = 201L
        val attachChildLocalId = 202L
        val worldLocalId = 301L
        val deletedCofItemIds = CopyOnWriteArrayList<UUID>()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(Charsets.UTF_8),
                )

                method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                    val itemId = UUID.fromString(url.substringAfter("/ais/item/").substringBefore('?'))
                    deletedCofItemIds += itemId
                    HttpResponse(200, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        TestSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            val handoffGate = kotlinx.coroutines.CompletableDeferred<Unit>()
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                val wornItem = InventoryItem(wornItemId, rootId, "RLV Collar", 6, 6, "", UUID.randomUUID())
                val cofLink = InventoryItem(cofLinkId, cofId, "RLV Collar", ViewerSession.AT_LINK, 6, "", wornItemId)
                setInventory(
                    session,
                    items = mapOf(rootId to listOf(wornItem), cofId to listOf(cofLink)),
                    loaded = setOf(rootId, cofId),
                )
                session.setRlvaEnabled(true)
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(SimObject(localId = worldLocalId, fullId = worldObjFullId, parentId = 0L))

                // Settle initial login transition so only the CrossedRegion handoff guard is active below.
                sim.inject(encodeAvatarAppearance(avatarId = agentId, cofVersion = 1, attachments = emptyList()))
                val _ = session.attachmentStateReconciler.regionTransitionActive.awaitState(what = "initial login transition finalized") { !it }

                // Rez worn attachment root + child prim.
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = attachRootLocalId,
                            fullId = attachRootFullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(5),
                            nameValue = "AttachItemID STRING RW SV $wornItemId",
                        ),
                        true,
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullObjectUpdate(
                            localId = attachChildLocalId,
                            fullId = attachChildFullId,
                            parentId = attachRootLocalId,
                            stateByte = 0,
                            nameValue = "",
                            pcode = PCode.PRIM,
                        ),
                        true,
                    ),
                )
                val _ = session.wornAttachmentIds.awaitState(what = "worn attachment tracked") { wornItemId in it }
                val _ = session.scene.awaitSceneValue(what = "child prim tracked") { it.get(attachChildLocalId) }

                // Apply RLVa restrictions from root prim, child prim, and non-attached world object.
                val _ = session.rlva.processCommand(attachRootFullId, "RLV Collar Root", "@fly=n")
                val _ = session.rlva.processCommand(attachChildFullId, "RLV Collar Child", "@tplm=n")
                val _ = session.rlva.processCommand(worldObjFullId, "World Cage", "@sit=n")
                assertFalse(session.rlva.canFly())
                assertFalse(session.rlva.canTeleportLandmark())
                assertFalse(session.rlva.canSit())

                // Simulate an active CrossedRegion handoff in regionHandoffCoordinator (teleport flags remain IDLE/false).
                val _ = session.regionHandoffCoordinator.submit(
                    scope = scope,
                    target = RegionHandoffTarget(ip = "127.0.0.1", port = 9999, seedCapability = "http://sim2.test/seed"),
                ) {
                    handoffGate.await()
                    true
                }
                assertNotNull(session.regionHandoffCoordinator.inFlightDestination())
                assertFalse(session.attachmentStateReconciler.hasActiveRegionTransition())

                // Departing region sends KillObject for world object, child prim, and attachment root.
                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(worldLocalId).toByteArray(), true))
                val _ = session.rlvaRestrictions.awaitState(what = "world object RLVa lock released immediately during handoff") {
                    session.rlva.canSit()
                }
                assertTrue("Killed world object must release RLVa lock immediately even during handoff", session.rlva.canSit())

                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(attachChildLocalId).toByteArray(), true))
                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(attachRootLocalId).toByteArray(), true))
                session.scene.awaitSceneValue(what = "attachment root removed from scene") { if (it.get(attachRootLocalId) == null) Unit else null }
                kotlinx.coroutines.delay(150)

                assertTrue("COF link must NOT be deleted during active CrossedRegion handoff: $deletedCofItemIds", deletedCofItemIds.isEmpty())
                assertTrue(
                    "COF must retain worn attachment link during active CrossedRegion handoff",
                    session.inventory.value.items[cofId].orEmpty().any { it.id == cofLinkId },
                )
                assertTrue("Worn attachment must stay tracked during active CrossedRegion handoff", wornItemId in session.wornAttachmentIds.value)
                assertFalse("Attachment root RLVa lock must survive KillObject during CrossedRegion handoff", session.rlva.canFly())
                assertFalse("Attachment child prim RLVa lock must survive KillObject during CrossedRegion handoff", session.rlva.canTeleportLandmark())
            } finally {
                handoffGate.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `KillObject during post-arrival active region transition grace window preserves COF and RLVa locks until finalizeTransition prunes unconfirmed items`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val wornItemId = UUID.randomUUID()
        val cofLinkId = UUID.randomUUID()
        val lostItemId = UUID.randomUUID()
        val attachRootFullId = UUID.randomUUID()
        val attachChildFullId = UUID.randomUUID()
        val lostRootFullId = UUID.randomUUID()
        val lostChildFullId = UUID.randomUUID()
        val worldObjFullId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L
        val attachRootLocalId = 201L
        val attachChildLocalId = 202L
        val lostRootLocalId = 203L
        val lostChildLocalId = 204L
        val worldLocalId = 301L
        val deletedCofItemIds = CopyOnWriteArrayList<UUID>()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(Charsets.UTF_8),
                )

                method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                    val itemId = UUID.fromString(url.substringAfter("/ais/item/").substringBefore('?'))
                    deletedCofItemIds += itemId
                    HttpResponse(200, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        TestSim(agentId).use { sim1 ->
            TestSim(agentId).use { sim2 ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.regionTransitionAttachmentGraceMs = 30_000L
                try {
                    session.connect(buildLogin(sim1, rootId, cofId))
                    val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                    val wornItem = InventoryItem(wornItemId, rootId, "RLV Collar", 6, 6, "", UUID.randomUUID())
                    val cofLink = InventoryItem(cofLinkId, cofId, "RLV Collar", ViewerSession.AT_LINK, 6, "", wornItemId)
                    setInventory(
                        session,
                        items = mapOf(rootId to listOf(wornItem), cofId to listOf(cofLink)),
                        loaded = setOf(rootId, cofId),
                    )
                    session.setRlvaEnabled(true)
                    session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))

                    // Settle initial login transition and wear two multi-prim attachments on sim1.
                    sim1.inject(encodeAvatarAppearance(avatarId = agentId, cofVersion = 1, attachments = emptyList()))
                    val _ = session.attachmentStateReconciler.regionTransitionActive.awaitState(what = "initial login transition finalized") { !it }

                    sim1.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = attachRootLocalId,
                                fullId = attachRootFullId,
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(5),
                                nameValue = "AttachItemID STRING RW SV $wornItemId",
                            ),
                            true,
                        ),
                    )
                    sim1.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullObjectUpdate(
                                localId = attachChildLocalId,
                                fullId = attachChildFullId,
                                parentId = attachRootLocalId,
                                stateByte = 0,
                                nameValue = "",
                                pcode = PCode.PRIM,
                            ),
                            true,
                        ),
                    )
                    sim1.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = lostRootLocalId,
                                fullId = lostRootFullId,
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(6),
                                nameValue = "AttachItemID STRING RW SV $lostItemId",
                            ),
                            true,
                        ),
                    )
                    sim1.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullObjectUpdate(
                                localId = lostChildLocalId,
                                fullId = lostChildFullId,
                                parentId = lostRootLocalId,
                                stateByte = 0,
                                nameValue = "",
                                pcode = PCode.PRIM,
                            ),
                            true,
                        ),
                    )
                    val _ = session.wornAttachmentIds.awaitState(what = "both worn attachments tracked on sim1") {
                        wornItemId in it && lostItemId in it
                    }
                    session.scene.awaitSceneValue(what = "both child prims tracked on sim1") { scene ->
                        if (scene.get(attachChildLocalId) != null && scene.get(lostChildLocalId) != null) Unit else null
                    }

                    val _ = session.rlva.processCommand(attachRootFullId, "RLV Collar Root", "@fly=n")
                    val _ = session.rlva.processCommand(attachChildFullId, "RLV Collar Child", "@tplm=n")
                    val _ = session.rlva.processCommand(lostRootFullId, "Lost Cuff Root", "@sendchat=n")
                    val _ = session.rlva.processCommand(lostChildFullId, "Lost Cuff Child", "@recvim=n")
                    assertFalse(session.rlva.canFly())
                    assertFalse(session.rlva.canTeleportLandmark())
                    assertFalse(session.rlva.canSendChat())
                    assertFalse(session.rlva.canReceiveIm())

                    // Enter sim2: post-arrival grace window is active (regionHandoffCoordinator is idle, hasActiveRegionTransition is true).
                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = sim2.socket.localPort,
                        seedCapability = "http://sim.test/seed",
                        startCapabilities = true,
                    )
                    val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap on sim2") { it["InventoryAPIv3"] != null }
                    assertTrue(session.attachmentStateReconciler.hasActiveRegionTransition())
                    assertNull(session.regionHandoffCoordinator.inFlightDestination())

                    // Avatar + worn attachment + world object appear on sim2 during the grace window; lostItemId never re-attaches.
                    sim2.inject(Outgoing(Msg.ObjectUpdate, encodeFullAvatarUpdate(localId = selfLocalId, fullId = agentId), true))
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullAttachmentUpdate(
                                localId = attachRootLocalId,
                                fullId = attachRootFullId,
                                parentId = selfLocalId,
                                stateByte = encodeAttachmentState(5),
                                nameValue = "AttachItemID STRING RW SV $wornItemId",
                            ),
                            true,
                        ),
                    )
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullObjectUpdate(
                                localId = attachChildLocalId,
                                fullId = attachChildFullId,
                                parentId = attachRootLocalId,
                                stateByte = 0,
                                nameValue = "",
                                pcode = PCode.PRIM,
                            ),
                            true,
                        ),
                    )
                    sim2.inject(
                        Outgoing(
                            Msg.ObjectUpdate,
                            encodeFullObjectUpdate(
                                localId = worldLocalId,
                                fullId = worldObjFullId,
                                parentId = 0L,
                                stateByte = 0,
                                nameValue = "",
                                pcode = PCode.PRIM,
                            ),
                            true,
                        ),
                    )
                    session.scene.awaitSceneValue(what = "sim2 child prim and world obj present") { scene ->
                        if (scene.get(attachChildLocalId) != null && scene.get(worldLocalId) != null) Unit else null
                    }
                    val _ = session.rlva.processCommand(worldObjFullId, "Sim2 World Trap", "@sit=n")
                    assertFalse(session.rlva.canSit())

                    // Killing the world object during the grace window releases its RLVa lock immediately.
                    sim2.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(worldLocalId).toByteArray(), true))
                    val _ = session.rlvaRestrictions.awaitState(what = "world object RLVa lock released during grace window") {
                        session.rlva.canSit()
                    }
                    assertTrue(session.rlva.canSit())

                    // Killing the worn attachment during the grace window must NOT mutate COF or clear RLVa locks.
                    sim2.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(attachRootLocalId).toByteArray(), true))
                    session.scene.awaitSceneValue(what = "sim2 attachment removed") { if (it.get(attachRootLocalId) == null) Unit else null }
                    kotlinx.coroutines.delay(150)

                    assertTrue("Must not delete COF links during active transition grace window: $deletedCofItemIds", deletedCofItemIds.isEmpty())
                    assertTrue(session.inventory.value.items[cofId].orEmpty().any { it.id == cofLinkId })
                    assertFalse("Worn root RLVa lock must remain active during grace window", session.rlva.canFly())
                    assertFalse("Worn child prim RLVa lock must remain active during grace window", session.rlva.canTeleportLandmark())
                    assertFalse("Unconfirmed root RLVa lock must remain active until finalizeTransition()", session.rlva.canSendChat())
                    assertFalse("Unconfirmed child prim RLVa lock must remain active until finalizeTransition()", session.rlva.canReceiveIm())

                    // When AvatarAppearance arrives without lostItemId, finalizeTransition() prunes lostItemId and releases its root + child RLVa locks.
                    sim2.inject(encodeAvatarAppearance(avatarId = agentId, cofVersion = 2, attachments = listOf(wornItemId to 5)))
                    val _ = session.attachmentStateReconciler.regionTransitionActive.awaitState(what = "sim2 transition finalized") { !it }
                    val _ = session.rlvaRestrictions.awaitState(what = "unconfirmed attachment RLVa locks released on finalizeTransition") {
                        session.rlva.canSendChat() && session.rlva.canReceiveIm()
                    }
                    assertTrue("Unconfirmed root RLVa lock must be released by finalizeTransition()", session.rlva.canSendChat())
                    assertTrue("Unconfirmed child prim RLVa lock must be released by finalizeTransition()", session.rlva.canReceiveIm())
                    assertFalse("Unconfirmed attachment must be pruned from wornAttachmentIds", lostItemId in session.wornAttachmentIds.value)
                    assertTrue("Confirmed worn attachment must remain tracked", wornItemId in session.wornAttachmentIds.value)
                    assertFalse("Confirmed worn attachment root RLVa lock must remain active", session.rlva.canFly())
                    assertFalse("Confirmed worn attachment child RLVa lock must remain active", session.rlva.canTeleportLandmark())
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `stationary KillObject outside a transition removes COF link and releases worn attachment root and child prim RLVa locks immediately`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val wornItemId = UUID.randomUUID()
        val cofLinkId = UUID.randomUUID()
        val attachRootFullId = UUID.randomUUID()
        val attachChildFullId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val selfLocalId = 100L
        val attachRootLocalId = 201L
        val attachChildLocalId = 202L
        val deletedCofItemIds = CopyOnWriteArrayList<UUID>()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(Charsets.UTF_8),
                )

                method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                    val itemId = UUID.fromString(url.substringAfter("/ais/item/").substringBefore('?'))
                    deletedCofItemIds += itemId
                    HttpResponse(200, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        TestSim(agentId).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                val wornItem = InventoryItem(wornItemId, rootId, "RLV Collar", 6, 6, "", UUID.randomUUID())
                val cofLink = InventoryItem(cofLinkId, cofId, "RLV Collar", ViewerSession.AT_LINK, 6, "", wornItemId)
                setInventory(
                    session,
                    items = mapOf(rootId to listOf(wornItem), cofId to listOf(cofLink)),
                    loaded = setOf(rootId, cofId),
                )
                session.setRlvaEnabled(true)
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = agentId, pcode = PCode.AVATAR))

                // Settle initial login transition so we are stationary outside any transition.
                sim.inject(encodeAvatarAppearance(avatarId = agentId, cofVersion = 1, attachments = emptyList()))
                val _ = session.attachmentStateReconciler.regionTransitionActive.awaitState(what = "initial login transition finalized") { !it }

                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullAttachmentUpdate(
                            localId = attachRootLocalId,
                            fullId = attachRootFullId,
                            parentId = selfLocalId,
                            stateByte = encodeAttachmentState(5),
                            nameValue = "AttachItemID STRING RW SV $wornItemId",
                        ),
                        true,
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.ObjectUpdate,
                        encodeFullObjectUpdate(
                            localId = attachChildLocalId,
                            fullId = attachChildFullId,
                            parentId = attachRootLocalId,
                            stateByte = 0,
                            nameValue = "",
                            pcode = PCode.PRIM,
                        ),
                        true,
                    ),
                )
                val _ = session.wornAttachmentIds.awaitState(what = "worn attachment tracked") { wornItemId in it }
                val _ = session.scene.awaitSceneValue(what = "child prim tracked") { it.get(attachChildLocalId) }

                val _ = session.rlva.processCommand(attachRootFullId, "RLV Collar Root", "@fly=n")
                val _ = session.rlva.processCommand(attachChildFullId, "RLV Collar Child", "@tplm=n")
                assertFalse(session.rlva.canFly())
                assertFalse(session.rlva.canTeleportLandmark())

                // Stationary KillObject for attachment root removes COF link and releases both root and child RLVa locks.
                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(attachRootLocalId).toByteArray(), true))
                val _ = session.wornAttachmentIds.awaitState(what = "stationary detach removed worn attachment") { wornItemId !in it }
                val _ = session.rlvaRestrictions.awaitState(what = "stationary detach released root and child RLVa locks") {
                    session.rlva.canFly() && session.rlva.canTeleportLandmark()
                }
                val _ = session.inventory.awaitState(what = "stationary detach removed COF link") { inv ->
                    inv.items[cofId].orEmpty().none { it.id == cofLinkId }
                }
                assertTrue("Root RLVa lock must be released on stationary detach", session.rlva.canFly())
                assertTrue("Child prim RLVa lock must be released on stationary detach", session.rlva.canTeleportLandmark())
                assertEquals(listOf(cofLinkId), deletedCofItemIds.toList())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `planBatchAttach partitions live and tracked worn items, deduplicates targets, and ignores temporary or remote attachments`() {
        val reconciler = AttachmentStateReconciler()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val otherAvatarId = UUID.randomUUID()
        val selfLocalId = 100L
        val otherLocalId = 200L
        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))
        scene.putForTest(SimObject(localId = otherLocalId, fullId = otherAvatarId, pcode = PCode.AVATAR))

        val liveBodyId = UUID.randomUUID()
        val liveHudId = UUID.randomUUID()
        val trackedOnlyId = UUID.randomUUID()
        val tempAttachId = UUID.randomUUID()
        val remoteOnlyId = UUID.randomUUID()
        val unwornId = UUID.randomUUID()

        scene.putForTest(
            SimObject(
                localId = 101L,
                fullId = UUID.randomUUID(),
                parentId = selfLocalId,
                attachmentPoint = 1,
                attachItemId = liveBodyId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 102L,
                fullId = UUID.randomUUID(),
                parentId = selfLocalId,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                attachItemId = liveHudId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 103L,
                fullId = UUID.randomUUID(),
                parentId = selfLocalId,
                attachmentPoint = 6,
                attachItemId = tempAttachId,
                updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 201L,
                fullId = UUID.randomUUID(),
                parentId = otherLocalId,
                attachmentPoint = 5,
                attachItemId = remoteOnlyId,
            ),
        )

        reconciler.recordAttach(itemIds = listOf(trackedOnlyId), attachmentPt = 39)

        data class Candidate(val linkId: UUID, val targetId: UUID)
        val firstLiveBody = Candidate(UUID.randomUUID(), liveBodyId)
        val duplicateLiveBody = Candidate(UUID.randomUUID(), liveBodyId)
        val hudCandidate = Candidate(UUID.randomUUID(), liveHudId)
        val trackedCandidate = Candidate(UUID.randomUUID(), trackedOnlyId)
        val tempCandidate = Candidate(UUID.randomUUID(), tempAttachId)
        val remoteCandidate = Candidate(UUID.randomUUID(), remoteOnlyId)
        val firstUnworn = Candidate(UUID.randomUUID(), unwornId)
        val duplicateUnworn = Candidate(UUID.randomUUID(), unwornId)
        val nullCandidate = Candidate(UUID.randomUUID(), Messages.NULL_UUID)

        val plan = reconciler.planBatchAttach(
            candidates = listOf(
                firstLiveBody,
                duplicateLiveBody,
                hudCandidate,
                trackedCandidate,
                tempCandidate,
                remoteCandidate,
                firstUnworn,
                duplicateUnworn,
                nullCandidate,
            ),
            scene = scene,
            selfId = selfId,
            targetIdOf = { it.targetId },
        )

        assertEquals(
            "Only unworn, temporary-only, and remote-only targets (deduplicated) should be rezzed",
            listOf(tempCandidate, remoteCandidate, firstUnworn),
            plan.itemsToRez,
        )
        assertEquals(
            "Live non-temporary self-attachments and tracked attachedItemIds (deduplicated) should be preserved",
            listOf(firstLiveBody, hudCandidate, trackedCandidate),
            plan.alreadyWornItems,
        )
    }

    @Test
    fun `recordBatchPendingAttach skips pendingUnknownPointItemIds for items with known tracker or live scene points`() {
        val reconciler = AttachmentStateReconciler()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val selfLocalId = 100L
        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))

        val trackerKnownId = UUID.randomUUID()
        val liveKnownTargetId = UUID.randomUUID()
        val liveKnownLinkId = UUID.randomUUID()
        val tempOnlyId = UUID.randomUUID()
        val unknownNewId = UUID.randomUUID()

        reconciler.recordAttach(itemIds = listOf(trackerKnownId), attachmentPt = 39)
        scene.putForTest(
            SimObject(
                localId = 101L,
                fullId = UUID.randomUUID(),
                parentId = selfLocalId,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                attachItemId = liveKnownTargetId,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 102L,
                fullId = UUID.randomUUID(),
                parentId = selfLocalId,
                attachmentPoint = 6,
                attachItemId = tempOnlyId,
                updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
            ),
        )

        reconciler.recordBatchPendingAttach(
            itemIds = listOf(trackerKnownId, liveKnownTargetId, liveKnownLinkId, tempOnlyId, unknownNewId),
            scene = scene,
            selfId = selfId,
            resolveTargetId = { id -> if (id == liveKnownLinkId) liveKnownTargetId else id },
        )

        val pending = reconciler.snapshotPendingUnknownPointItemIds()
        assertFalse("Item with fallback point in WornAttachmentTracker must not be pending", trackerKnownId in pending)
        assertFalse("Item with live non-temporary point in SceneStore must not be pending", liveKnownTargetId in pending)
        assertFalse("Link resolving to live non-temporary point must not be pending", liveKnownLinkId in pending)
        assertTrue("Temporary-only scene attachment must remain pending when inventory item is requested", tempOnlyId in pending)
        assertTrue("Unworn unknown-point attachment must be recorded as pending", unknownNewId in pending)
        assertEquals(setOf(tempOnlyId, unknownNewId), pending)
    }

    @Test
    fun `recordBatchPendingAttach populates pendingOptimisticCofAdds, ignores NULL_UUID, and clearPendingOptimisticCofAdds removes only requested IDs`() {
        val reconciler = AttachmentStateReconciler()
        val idA = UUID.randomUUID()
        val idB = UUID.randomUUID()
        val unrelatedId = UUID.randomUUID()

        reconciler.markPendingOptimisticCofAdd(unrelatedId)
        reconciler.recordBatchPendingAttach(
            itemIds = listOf(idA, idB, Messages.NULL_UUID),
            optimisticCofAddItemIds = listOf(idA, Messages.NULL_UUID, idB),
        )

        assertTrue("Batch target idA must be tracked in pendingOptimisticCofAdds", reconciler.isPendingOptimisticCofAdd(idA))
        assertTrue("Batch target idB must be tracked in pendingOptimisticCofAdds", reconciler.isPendingOptimisticCofAdd(idB))
        assertFalse("NULL_UUID must never be added to pendingOptimisticCofAdds", reconciler.isPendingOptimisticCofAdd(Messages.NULL_UUID))
        assertTrue("Unrelated optimistic COF add must remain tracked", reconciler.isPendingOptimisticCofAdd(unrelatedId))

        reconciler.clearPendingOptimisticCofAdds(listOf(idA, idB))

        assertFalse("Batch target idA must be cleared", reconciler.isPendingOptimisticCofAdd(idA))
        assertFalse("Batch target idB must be cleared", reconciler.isPendingOptimisticCofAdd(idB))
        assertTrue("Unrelated optimistic COF add must not be cleared", reconciler.isPendingOptimisticCofAdd(unrelatedId))
    }

    // ---- Test helpers ------------------------------------------------------------------------------

    private class TestSim(val agent: UUID) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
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

                    Msg.LinkInventoryItem -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val callbackId = r.u32()
                        val folderId = r.uuid()
                        val transactionId = r.uuid()
                        val oldItemId = r.uuid()
                        val assetType = r.u8()
                        val invType = r.u8()
                        val name = r.str1()
                        val description = r.str1()
                        val linkId = UUID.randomUUID()
                        send(
                            Outgoing(
                                Msg.UpdateCreateInventoryItem,
                                WireWriter()
                                    .uuid(agent)
                                    .bool(true)
                                    .uuid(transactionId)
                                    .u8(1)
                                    .uuid(linkId)
                                    .uuid(folderId)
                                    .u32(callbackId)
                                    .uuid(agent)
                                    .uuid(agent)
                                    .uuid(Messages.NULL_UUID)
                                    .u32(0x7FFFFFFFL)
                                    .u32(0x7FFFFFFFL)
                                    .u32(0L)
                                    .u32(0L)
                                    .u32(0x7FFFFFFFL)
                                    .bool(false)
                                    .uuid(oldItemId)
                                    .u8(assetType and 0xFF)
                                    .u8(invType and 0xFF)
                                    .u32(0L)
                                    .u8(0)
                                    .s32(0)
                                    .str1(name)
                                    .str1(description)
                                    .s32(0)
                                    .u32(0L)
                                    .toByteArray(),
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
        sim: TestSim,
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

    private fun encodeAttachmentState(pointId: Int): Int {
        val p = pointId and 0x7F
        return ((p and 0x0F) shl 4) or ((p and 0xF0) shr 4)
    }

    private fun encodeFullAvatarUpdate(localId: Long, fullId: UUID): ByteArray = encodeFullObjectUpdate(
        localId = localId,
        fullId = fullId,
        parentId = 0L,
        stateByte = 0,
        nameValue = "",
        pcode = PCode.AVATAR,
    )

    private fun encodeFullAttachmentUpdate(
        localId: Long,
        fullId: UUID,
        parentId: Long,
        stateByte: Int,
        nameValue: String,
        updateFlags: Long = 0L,
    ): ByteArray = encodeFullObjectUpdate(
        localId = localId,
        fullId = fullId,
        parentId = parentId,
        stateByte = stateByte,
        nameValue = nameValue,
        pcode = PCode.PRIM,
        updateFlags = updateFlags,
    )

    private fun encodeFullObjectUpdate(
        localId: Long,
        fullId: UUID,
        parentId: Long,
        stateByte: Int,
        nameValue: String,
        pcode: Int,
        updateFlags: Long = 0L,
    ): ByteArray = WireWriter()
        .u64(0L).u16(0) // RegionHandle, TimeDilation
        .u8(1) // 1 ObjectData block
        .u32(localId).u8(stateByte)
        .uuid(fullId).u32(0L) // FullID, CRC
        .u8(pcode).u8(3).u8(0) // PCode, Material, ClickAction
        .vec3(0.5f, 0.5f, 0.5f) // Scale
        .bin1(ByteArray(0)) // ObjectData (motion)
        .u32(parentId)
        .u32(updateFlags) // UpdateFlags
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

    private fun encodeAvatarAppearance(
        avatarId: UUID,
        cofVersion: Int,
        attachments: List<Pair<UUID, Int>>,
    ): Outgoing {
        val w = WireWriter()
            .uuid(avatarId)
            .bool(false)
            .bin2(ByteArray(0)) // TextureEntry
            .u8(0) // VisualParam count
            .u8(1) // AppearanceData count
            .u8(1) // AppearanceVersion
            .s32(cofVersion)
            .u32(0L) // Flags
            .u8(1) // AppearanceHover count
            .vec3(0f, 0f, 0f)
            .u8(attachments.size)
        for ((id, pt) in attachments) {
            w.uuid(id).u8(pt)
        }
        return Outgoing(Msg.AvatarAppearance, w.toByteArray(), true)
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
}
