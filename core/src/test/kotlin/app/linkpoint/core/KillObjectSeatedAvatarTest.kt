package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.SitCameraConfig
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.math.PI

class KillObjectSeatedAvatarTest {

    private fun killPacket(vararg localIds: Long): Received {
        val w = WireWriter().u8(localIds.size)
        for (id in localIds) w.u32(id)
        return Received(Msg.KillObject, w.toByteArray())
    }

    private fun fullUpdatePacket(
        localId: Long,
        fullId: UUID,
        pcode: Int,
        parentId: Long,
        pos: Vec3,
        rot: Quat = Quat.IDENTITY,
        vel: Vec3 = Vec3.ZERO,
        acc: Vec3 = Vec3.ZERO,
        angVel: Vec3 = Vec3.ZERO,
    ): Received {
        val packedRot = rot.toPackedXyz()
        val objData = WireWriter()
            .vec3(pos.x, pos.y, pos.z)
            .vec3(vel.x, vel.y, vel.z)
            .vec3(acc.x, acc.y, acc.z)
            .vec3(packedRot.x, packedRot.y, packedRot.z)
            .vec3(angVel.x, angVel.y, angVel.z)
            .toByteArray()
        val w = WireWriter().u64(0).u16(0).u8(1)
        w.u32(localId).u8(0).uuid(fullId).u32(0).u8(pcode).u8(0).u8(0).vec3(1f, 1f, 1.9f).bin1(objData)
        w.u32(parentId).u32(0)
        w.u8(0x10).u8(1).u16(0).u16(0).u8(100).u8(100).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u16(0).u16(0).u16(0)
        w.bin2(ByteArray(0)).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
        w.str1("").bytes(ByteArray(4)).str1("").bin1(ByteArray(0)).bin1(ByteArray(0))
        w.uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
        return Received(Msg.ObjectUpdate, w.toByteArray())
    }

    private fun assertVec3Equals(expected: Vec3, actual: Vec3, eps: Float = 1e-4f) {
        assertEquals("x", expected.x, actual.x, eps)
        assertEquals("y", expected.y, actual.y, eps)
        assertEquals("z", expected.z, actual.z, eps)
    }

    private fun assertQuatEquivalent(expected: Quat, actual: Quat, eps: Float = 1e-4f) {
        val e = expected.normalized()
        val a = actual.normalized()
        val dot = kotlin.math.abs(e.dot(a))
        assertTrue("Expected quats equivalent (|dot|=$dot): expected=$e actual=$a", dot >= 1f - eps)
    }

    @Test
    fun killRootPrimUnparentsSeatedAvatarWithBakedTransformAndPreservesAttachments() {
        var clock = 1_000_000_000L
        val store = SceneStore(clockNanos = { clock })

        val seatLocalId = 10L
        val seatFullId = UUID.randomUUID()
        val avatarLocalId = 20L
        val avatarFullId = UUID.randomUUID()
        val collarLocalId = 30L
        val collarFullId = UUID.randomUUID()
        val collarItemId = UUID.randomUUID()
        val hudLocalId = 31L
        val hudFullId = UUID.randomUUID()
        val hudItemId = UUID.randomUUID()

        val seatPos = Vec3(100f, 50f, 25f)
        val seatRot = Quat.aroundZ((PI / 2.0).toFloat())
        val localAvatarPos = Vec3(1f, 2f, 0.5f)
        val localAvatarRot = Quat.aroundZ((PI / 4.0).toFloat())

        // Seat prim
        val _ = store.process(fullUpdatePacket(seatLocalId, seatFullId, PCode.PRIM, 0L, seatPos, seatRot))
        // Seated avatar with non-zero local kinematics and motion smoothing error
        val _ = store.process(
            fullUpdatePacket(
                localId = avatarLocalId,
                fullId = avatarFullId,
                pcode = PCode.AVATAR,
                parentId = seatLocalId,
                pos = localAvatarPos,
                rot = localAvatarRot,
                vel = Vec3(2f, 0f, 0f),
                acc = Vec3(0f, 1f, 0f),
                angVel = Vec3(0f, 0f, 0.5f),
            ),
        )
        // Trigger a slight position shift to populate motionStates/activeMovingIds for the avatar
        clock += 50_000_000L
        val _ = store.process(
            fullUpdatePacket(
                localId = avatarLocalId,
                fullId = avatarFullId,
                pcode = PCode.AVATAR,
                parentId = seatLocalId,
                pos = Vec3(localAvatarPos.x + 0.1f, localAvatarPos.y, localAvatarPos.z),
                rot = localAvatarRot,
                vel = Vec3(2f, 0f, 0f),
                acc = Vec3(0f, 1f, 0f),
                angVel = Vec3(0f, 0f, 0.5f),
            ),
        )
        assertTrue("Avatar should be in activeMovingIds before kill", store.activeMovingCount() > 0)

        // Populate avatarStates appearance
        store.applyAvatarAnimation(avatarFullId, listOf(UUID.fromString("1a5fe8ac-a804-8a5d-7cbd-56bd83184568")))
        assertNotNull(store.avatarAppearance(avatarFullId))

        // Worn body attachment and HUD
        store.putForTest(
            SimObject(
                localId = collarLocalId,
                fullId = collarFullId,
                parentId = avatarLocalId,
                attachmentPoint = 39, // Neck
                attachItemId = collarItemId,
            ),
        )
        store.putForTest(
            SimObject(
                localId = hudLocalId,
                fullId = hudFullId,
                parentId = avatarLocalId,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                attachItemId = hudItemId,
            ),
        )
        val _ = store.drainKilledFullIds()
        val _ = store.drainAttachmentLifecycleEvents(avatarLocalId)

        val expectedWorld = store.worldTransform(store.get(avatarLocalId)!!)!!

        // Kill the seat prim
        val _ = store.process(killPacket(seatLocalId))

        // Seat prim is gone
        assertNull(store.get(seatLocalId))
        assertNull(store.findByFullId(seatFullId))

        // Seated avatar is preserved in all indices and unparented with baked world transform
        val avatar = store.get(avatarLocalId)
        assertNotNull("Seated avatar must remain in SceneStore.objects", avatar)
        assertEquals(0L, avatar!!.parentId)
        assertVec3Equals(expectedWorld.first, avatar.position)
        assertQuatEquivalent(expectedWorld.second, avatar.rotation)
        assertEquals(Vec3.ZERO, avatar.velocity)
        assertEquals(Vec3.ZERO, avatar.acceleration)
        assertEquals(Vec3.ZERO, avatar.angularVelocity)
        assertEquals(0, store.activeMovingCount())
        assertEquals(avatarLocalId, store.findByFullId(avatarFullId)?.localId)
        assertTrue("Avatar must remain in avatarIds", store.avatars().any { it.localId == avatarLocalId })
        assertNotNull("Avatar appearance state must remain intact", store.avatarAppearance(avatarFullId))

        // Worn attachments and HUDs remain intact
        assertNotNull(store.get(collarLocalId))
        assertNotNull(store.get(hudLocalId))
        assertEquals(collarLocalId, store.findByAttachItemId(collarItemId, avatarLocalId)?.localId)
        assertEquals(hudLocalId, store.findByAttachItemId(hudItemId, avatarLocalId)?.localId)
        assertEquals(listOf(hudLocalId), store.wornHudCandidates(avatarLocalId).map { it.localId })

        // killedFullIds contains only the seat prim, NOT the avatar or worn attachments
        val killed = store.drainKilledFullIds()
        assertEquals(setOf(seatFullId), killed)

        // Zero Detached lifecycle events emitted
        val lifecycleEvents = store.drainAttachmentLifecycleEvents(avatarLocalId)
        assertTrue("Expected zero attachment lifecycle events, got $lifecycleEvents", lifecycleEvents.isEmpty())
    }

    @Test
    fun killLinksetRootComposesMultiLevelWorldTransformForAvatarSeatedOnChildPrim() {
        val store = SceneStore()

        val rootLocalId = 100L
        val rootFullId = UUID.randomUUID()
        val childSeatLocalId = 101L
        val childSeatFullId = UUID.randomUUID()
        val siblingChildLocalId = 102L
        val siblingChildFullId = UUID.randomUUID()
        val avatarLocalId = 200L
        val avatarFullId = UUID.randomUUID()
        val attachLocalId = 201L
        val attachFullId = UUID.randomUUID()
        val attachItemId = UUID.randomUUID()

        val rootPos = Vec3(50f, 60f, 20f)
        val rootRot = Quat.aroundZ((PI / 2.0).toFloat())
        val childPos = Vec3(3f, 0f, 1f)
        val childRot = Quat.aroundZ((PI / 2.0).toFloat())
        val avatarLocalPos = Vec3(0f, 2f, 0.5f)
        val avatarLocalRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), (PI / 6.0).toFloat())

        store.putForTest(
            SimObject(
                localId = rootLocalId,
                fullId = rootFullId,
                parentId = 0L,
                pcode = PCode.PRIM,
                position = rootPos,
                rotation = rootRot,
            ),
        )
        store.putForTest(
            SimObject(
                localId = childSeatLocalId,
                fullId = childSeatFullId,
                parentId = rootLocalId,
                pcode = PCode.PRIM,
                position = childPos,
                rotation = childRot,
            ),
        )
        store.putForTest(
            SimObject(
                localId = siblingChildLocalId,
                fullId = siblingChildFullId,
                parentId = rootLocalId,
                pcode = PCode.PRIM,
                position = Vec3(-1f, 0f, 0f),
                rotation = Quat.IDENTITY,
            ),
        )
        store.putForTest(
            SimObject(
                localId = avatarLocalId,
                fullId = avatarFullId,
                parentId = childSeatLocalId,
                pcode = PCode.AVATAR,
                position = avatarLocalPos,
                rotation = avatarLocalRot,
                velocity = Vec3(1f, 2f, 3f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = attachLocalId,
                fullId = attachFullId,
                parentId = avatarLocalId,
                attachmentPoint = 1,
                attachItemId = attachItemId,
            ),
        )
        store.applyAvatarAnimation(avatarFullId, listOf(UUID.fromString("1a5fe8ac-a804-8a5d-7cbd-56bd83184568")))

        val expectedWorld = store.worldTransform(store.get(avatarLocalId)!!)!!

        val _ = store.process(killPacket(rootLocalId))

        // Root and all non-avatar child prims are removed
        assertNull(store.get(rootLocalId))
        assertNull(store.get(childSeatLocalId))
        assertNull(store.get(siblingChildLocalId))

        // Seated avatar is preserved and unparented with composed multi-level world transform
        val avatar = store.get(avatarLocalId)!!
        assertEquals(0L, avatar.parentId)
        assertVec3Equals(expectedWorld.first, avatar.position)
        assertQuatEquivalent(expectedWorld.second, avatar.rotation)
        assertEquals(Vec3.ZERO, avatar.velocity)
        assertNotNull(store.avatarAppearance(avatarFullId))
        assertNotNull(store.get(attachLocalId))

        // killedFullIds contains only the removed prims
        val killed = store.drainKilledFullIds()
        assertEquals(setOf(rootFullId, childSeatFullId, siblingChildFullId), killed)
        assertTrue(store.drainAttachmentLifecycleEvents(avatarLocalId).isEmpty())
    }

    @Test
    fun killMissingParentFallbackPreservesSeatedAvatarAndClearsParentId() {
        val store = SceneStore()
        val missingParentId = 999L
        val avatarLocalId = 300L
        val avatarFullId = UUID.randomUUID()
        val attachLocalId = 301L
        val attachFullId = UUID.randomUUID()
        val attachItemId = UUID.randomUUID()

        val initialPos = Vec3(12f, 34f, 56f)
        val initialRot = Quat.aroundZ(0.75f)

        store.putForTest(
            SimObject(
                localId = avatarLocalId,
                fullId = avatarFullId,
                parentId = missingParentId,
                pcode = PCode.AVATAR,
                position = initialPos,
                rotation = initialRot,
                velocity = Vec3(1f, 0f, 0f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = attachLocalId,
                fullId = attachFullId,
                parentId = avatarLocalId,
                attachmentPoint = 2,
                attachItemId = attachItemId,
            ),
        )
        val structBefore = store.structuralVersion

        val _ = store.process(killPacket(missingParentId))

        val avatar = store.get(avatarLocalId)
        assertNotNull(avatar)
        assertEquals(0L, avatar!!.parentId)
        assertVec3Equals(initialPos, avatar.position)
        assertQuatEquivalent(initialRot, avatar.rotation)
        assertEquals(Vec3.ZERO, avatar.velocity)
        assertTrue("structuralVersion must increment when unparenting orphan avatar", store.structuralVersion > structBefore)
        assertNotNull(store.get(attachLocalId))
        assertTrue(store.drainKilledFullIds().isEmpty())
        assertTrue(store.drainAttachmentLifecycleEvents(avatarLocalId).isEmpty())
    }

    @Test
    fun directKillObjectOnAvatarStillRemovesAvatarAppearanceAndAttachments() {
        val store = SceneStore()
        val avatarLocalId = 400L
        val avatarFullId = UUID.randomUUID()
        val attachLocalId = 401L
        val attachFullId = UUID.randomUUID()
        val attachItemId = UUID.randomUUID()

        store.putForTest(
            SimObject(
                localId = avatarLocalId,
                fullId = avatarFullId,
                parentId = 0L,
                pcode = PCode.AVATAR,
                position = Vec3(10f, 10f, 20f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = attachLocalId,
                fullId = attachFullId,
                parentId = avatarLocalId,
                attachmentPoint = 1,
                attachItemId = attachItemId,
            ),
        )
        store.applyAvatarAnimation(avatarFullId, listOf(UUID.fromString("2408fe9e-df1d-1d7d-f4ff-1384fa7b350f")))
        val _ = store.drainKilledFullIds()
        val _ = store.drainAttachmentLifecycleEvents(avatarLocalId)

        val _ = store.process(killPacket(avatarLocalId))

        assertNull(store.get(avatarLocalId))
        assertNull(store.findByFullId(avatarFullId))
        assertFalse(store.avatars().any { it.localId == avatarLocalId })
        assertNull(store.avatarAppearance(avatarFullId))
        assertNull(store.get(attachLocalId))
        assertNull(store.findByAttachItemId(attachItemId, avatarLocalId))

        val killed = store.drainKilledFullIds()
        assertEquals(setOf(avatarFullId, attachFullId), killed)

        val events = store.drainAttachmentLifecycleEvents(avatarLocalId)
        assertEquals(1, events.size)
        val detached = events.single() as SceneStore.AttachmentLifecycleEvent.Detached
        assertEquals(attachLocalId, detached.localId)
        assertEquals(attachItemId, detached.attachItemId)
    }

    // ---- ViewerSession integration test (RLVa + COF + followOwnAvatar) ----------------------------

    private class MiniSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val receivedIds = CopyOnWriteArrayList<Int>()

        @Volatile var running = true
        private var seq = 0
        private var client: java.net.SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(4096)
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
                receivedIds += p.messageId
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
            }
        }.apply {
            isDaemon = true
            start()
        }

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
            thread.join(1000)
        }
    }

    @Test
    fun viewerSessionReleasesSeatRlvaKeepsWornRlvaClearsSeatedStateAndPreservesCofOnSeatKill() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val collarItemId = UUID.randomUUID()
        val collarLinkId = UUID.randomUUID()
        val collarFullId = UUID.randomUUID()
        val seatFullId = UUID.randomUUID()
        val seatLocalId = 50L
        val selfLocalId = 60L
        val collarLocalId = 70L

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                val login = LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 88,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "",
                    firstName = "Seat",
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
                    ),
                )
                session.connect(login)

                // Populate COF with a link to the worn collar so COF reconciliation would strip it if Detached fired.
                val invField = ViewerSession::class.java.getDeclaredField("_inventory")
                invField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = invFlow.value.items + (
                        cofId to listOf(
                            InventoryItem(
                                id = collarLinkId,
                                parentId = cofId,
                                name = "Collar",
                                assetType = ViewerSession.AT_LINK,
                                invType = 6,
                                description = "",
                                assetId = collarItemId,
                            ),
                        )
                        ),
                    loaded = invFlow.value.loaded + cofId,
                )

                // Enable RLVa and add one lock from the seat prim (@unsit=n) and one from the worn collar (@detach=n).
                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(seatFullId, "Poseball", "@unsit=n")
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@detach=n")
                assertFalse(session.rlva.canUnsit())
                assertTrue(session.rlva.isObjectDetachLocked(collarFullId))

                // Place seat prim, seated own avatar, and worn collar in the scene.
                val seatPos = Vec3(80f, 90f, 30f)
                val avatarLocalOffset = Vec3(0f, 0f, 1.5f)
                session.scene.putForTest(
                    SimObject(
                        localId = seatLocalId,
                        fullId = seatFullId,
                        parentId = 0L,
                        pcode = PCode.PRIM,
                        position = seatPos,
                        rotation = Quat.IDENTITY,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = selfLocalId,
                        fullId = sim.agent,
                        parentId = seatLocalId,
                        pcode = PCode.AVATAR,
                        position = avatarLocalOffset,
                        rotation = Quat.IDENTITY,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = collarLocalId,
                        fullId = collarFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 39,
                        attachItemId = collarItemId,
                    ),
                )

                // Set sit camera and sync seated state via followOwnAvatar.
                val sitCamField = ViewerSession::class.java.getDeclaredField("_sitCamera")
                sitCamField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val sitCamFlow = sitCamField.get(session) as MutableStateFlow<SitCameraConfig?>
                sitCamFlow.value = SitCameraConfig(
                    targetId = seatFullId,
                    cameraEyeOffset = Vec3(-2f, 0f, 1f),
                    cameraAtOffset = Vec3(0f, 0f, 0.5f),
                )
                session.followOwnAvatar()
                assertTrue("Avatar should start seated", session.isSeated.value)
                assertNotNull("Sit camera should be active while seated", session.sitCamera.value)

                sim.receivedIds.clear()

                // Simulator derezzes the seat prim via KillObject.
                session.dispatchMessageForTest(killPacket(seatLocalId))

                // Seated state and sit camera clear immediately; position resolves to baked world position.
                assertFalse("isSeated must clear when seat prim is killed", session.isSeated.value)
                assertNull("sitCamera must clear when seat prim is killed", session.sitCamera.value)
                assertVec3Equals(Vec3(80f, 90f, 31.5f), session.agentPosition.value!!)

                // Seat RLVa lock is released, worn collar RLVa lock remains active.
                assertTrue("Seat prim @unsit=n lock must be released", session.rlva.canUnsit())
                assertTrue("Worn collar @detach=n lock must remain active", session.rlva.isObjectDetachLocked(collarFullId))

                // Worn collar remains in scene and no COF link removals were sent.
                assertNotNull(session.scene.get(collarLocalId))
                assertFalse(
                    "No RemoveInventoryItem COF mutations should be sent when seat prim derezzes",
                    sim.receivedIds.contains(Msg.RemoveInventoryItem),
                )

                // Simulator then sends the next standing ObjectUpdate for the avatar.
                session.dispatchMessageForTest(
                    fullUpdatePacket(
                        localId = selfLocalId,
                        fullId = sim.agent,
                        pcode = PCode.AVATAR,
                        parentId = 0L,
                        pos = Vec3(80.5f, 90f, 31.5f),
                    ),
                )
                assertFalse(session.isSeated.value)
                assertNotNull(session.scene.get(collarLocalId))
                assertTrue(session.rlva.isObjectDetachLocked(collarFullId))
                assertFalse(
                    "No RemoveInventoryItem COF mutations after follow-up standing ObjectUpdate",
                    sim.receivedIds.contains(Msg.RemoveInventoryItem),
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
