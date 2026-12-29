package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportPresentationMode
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.tools.RlvaEffect
import app.linkpoint.core.tools.RlvaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs

class RlvaConventionTest {

    private data class DecodedTeleportRequest(
        val regionHandle: Long,
        val x: Float,
        val y: Float,
        val z: Float,
    )

    private class RlvaFakeSim(
        val regionX: Int = 256000,
        val regionY: Int = 256000,
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val regionHandle: Long = (regionX.toLong() shl 32) or (regionY.toLong() and 0xFFFFFFFFL)
        val teleportRequests = CopyOnWriteArrayList<DecodedTeleportRequest>()
        val activitySignal = TestSignal()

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
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64(regionHandle)
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.TeleportLocationRequest -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val handle = r.u64()
                        val pos = r.vec3()
                        teleportRequests += DecodedTeleportRequest(handle, pos[0], pos[1], pos[2])
                        activitySignal.signal()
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

        fun sendOwnerSay(sourceId: UUID, fromName: String, message: String) {
            val body = WireWriter()
                .str1(fromName)
                .uuid(sourceId)
                .uuid(agent)
                .u8(2) // CHAT_SOURCE_OBJECT
                .u8(8) // CHAT_TYPE_OWNER
                .u8(1) // audible fully
                .vec3(128f, 128f, 25f)
                .str2(message)
                .toByteArray()
            send(Outgoing(Msg.ChatFromSimulator, body, true))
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
        ) = HttpResponse(404, ByteArray(0))
    }

    private fun buildLogin(sim: RlvaFakeSim): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Rlva",
        lastName = "Tester",
        regionX = sim.regionX,
        regionY = sim.regionY,
        message = "",
        buddies = emptyList(),
        inventoryRootId = UUID.randomUUID().toString(),
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun `setrot converts RLVa North-zero CW radians to Second Life East-zero CCW radians`() {
        val engine = RlvaEngine(enabled = true)
        val obj = UUID.randomUUID()

        // North: RLVa 0 -> SL +PI/2
        val north = engine.processCommand(obj, "Relay", "@setrot:0=force")
            .single() as RlvaEffect.ForceYaw
        assertEquals((PI / 2.0).toFloat(), north.yawRadians, 1e-5f)

        // East: RLVa PI/2 -> SL 0
        val east = engine.processCommand(obj, "Relay", "@setrot:${PI / 2.0}=force")
            .single() as RlvaEffect.ForceYaw
        assertEquals(0f, east.yawRadians, 1e-5f)

        // South: RLVa PI -> SL -PI/2
        val south = engine.processCommand(obj, "Relay", "@setrot:$PI=force")
            .single() as RlvaEffect.ForceYaw
        assertEquals((-PI / 2.0).toFloat(), south.yawRadians, 1e-5f)

        // West: RLVa 3*PI/2 -> SL +PI or -PI
        val west = engine.processCommand(obj, "Relay", "@setrot:${3.0 * PI / 2.0}=force")
            .single() as RlvaEffect.ForceYaw
        assertEquals(PI.toFloat(), abs(west.yawRadians), 1e-5f)

        // Non-finite or malformed values are ignored
        assertTrue(engine.processCommand(obj, "Relay", "@setrot:NaN=force").isEmpty())
        assertTrue(engine.processCommand(obj, "Relay", "@setrot:Infinity=force").isEmpty())
        assertTrue(engine.processCommand(obj, "Relay", "@setrot:notanumber=force").isEmpty())
    }

    @Test
    fun `tpto converts global meters to 64-bit regionHandle and local coordinates and rejects invalid inputs`() {
        val engine = RlvaEngine(enabled = true)
        val obj = UUID.randomUUID()

        val expectedHandle = ((1000L * 256L) shl 32) or ((1000L * 256L) and 0xFFFFFFFFL)
        val tp = engine.processCommand(obj, "Relay", "@tpto:256128/256064/30=force")
            .single() as RlvaEffect.ForceTeleport
        assertEquals(expectedHandle, tp.regionHandle)
        assertEquals(128f, tp.localX, 1e-4f)
        assertEquals(64f, tp.localY, 1e-4f)
        assertEquals(30f, tp.localZ, 1e-4f)

        // Optional trailing ;lookat suffix is accepted
        val tpWithLookat = engine.processCommand(obj, "Relay", "@tpto:256128/256064/30;1.57=force")
            .single() as RlvaEffect.ForceTeleport
        assertEquals(tp, tpWithLookat)

        // Remote region (1001, 1002)
        val remoteHandle = ((1001L * 256L) shl 32) or ((1002L * 256L) and 0xFFFFFFFFL)
        val remoteTp = engine.processCommand(obj, "Relay", "@tpto:256276/256552/45=force")
            .single() as RlvaEffect.ForceTeleport
        assertEquals(remoteHandle, remoteTp.regionHandle)
        assertEquals(20f, remoteTp.localX, 1e-4f)
        assertEquals(40f, remoteTp.localY, 1e-4f)
        assertEquals(45f, remoteTp.localZ, 1e-4f)

        // Reject negative, NaN, infinite, non-numeric, and malformed coordinates
        val invalidCommands = listOf(
            "@tpto:-1/256064/30=force",
            "@tpto:256128/-5/30=force",
            "@tpto:256128/256064/-1=force",
            "@tpto:NaN/256064/30=force",
            "@tpto:256128/Infinity/30=force",
            "@tpto:abc/256064/30=force",
            "@tpto:256128/256064=force",
            "@tpto:256128/256064/30/99=force",
        )
        for (cmd in invalidCommands) {
            assertTrue("Expected $cmd to be ignored", engine.processCommand(obj, "Relay", cmd).isEmpty())
        }
    }

    @Test
    fun `CameraRig applyForcedAvatarYaw prevents snap-back in coupled modes and preserves decoupled camera`() {
        val forcedYaw = (PI / 2.0).toFloat() // North

        for (mode in listOf(CameraMode.ORBIT, CameraMode.MOUSELOOK)) {
            for (offset in listOf(0f, 0.35f)) {
                val rig = CameraRig()
                rig.mode = mode
                rig.yaw = -0.8f
                rig.lockedYawOffset = offset

                rig.applyForcedAvatarYaw(forcedYaw)

                val step = CameraRig.resolveMovementStep(
                    mode = rig.mode,
                    cameraYaw = rig.yaw,
                    lockedYawOffset = rig.lockedYawOffset,
                    currentAvatarYaw = forcedYaw,
                    lastDispatchedAvatarYaw = forcedYaw,
                    hasMovementInput = false,
                    explicitTurn = 0,
                    stateChanged = false,
                    moveRefreshDue = true,
                    autoPilotIdle = true,
                    cameraTurnPulseActive = false,
                )
                assertEquals("Mode $mode offset $offset must keep forced yaw", forcedYaw, step.avatarYaw, 1e-4f)
                assertFalse("Mode $mode offset $offset must not dispatch snap-back", step.shouldDispatch)
            }
        }

        for (mode in listOf(CameraMode.FREE_PAN, CameraMode.FOCUS)) {
            val rig = CameraRig()
            rig.mode = mode
            rig.yaw = -1.25f

            rig.applyForcedAvatarYaw(forcedYaw)

            assertEquals("Decoupled mode $mode must not move camera yaw", -1.25f, rig.yaw, 1e-5f)
            val step = CameraRig.resolveMovementStep(
                mode = rig.mode,
                cameraYaw = rig.yaw,
                lockedYawOffset = rig.lockedYawOffset,
                currentAvatarYaw = forcedYaw,
                lastDispatchedAvatarYaw = forcedYaw,
                hasMovementInput = false,
                explicitTurn = 0,
                stateChanged = false,
                moveRefreshDue = true,
                autoPilotIdle = true,
                cameraTurnPulseActive = false,
            )
            assertEquals("Decoupled mode $mode must keep avatar yaw", forcedYaw, step.avatarYaw, 1e-4f)
            assertFalse(step.shouldDispatch)
        }
    }

    @Test
    fun `ViewerSession dispatches converted setrot via forcedYawEvents and routes local tpto bypassing tploc`() = runBlocking {
        RlvaFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val settleDelayCalls = AtomicInteger(0)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                settleDelay = { settleDelayCalls.incrementAndGet() },
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()

                // 1. @setrot:0=force (North) emits +PI/2 on forcedYawEvents and sets bodyYawRadians.
                val yawDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { session.forcedYawEvents.first() }
                }

                sim.sendOwnerSay(relayId, "Relay", "@setrot:0=force")
                val emittedYaw = yawDeferred.await()
                assertEquals((PI / 2.0).toFloat(), emittedYaw, 1e-5f)
                assertEquals((PI / 2.0).toFloat(), session.bodyYawRadians, 1e-5f)

                // 2. Restrict user @tploc=n, then verify same-region forced @tpto bypasses it and takes fast local path.
                sim.sendOwnerSay(relayId, "Relay", "@tploc=n")
                sim.sendOwnerSay(relayId, "Relay", "@tpto:256128/256064/30=force")
                val localTp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "local TeleportLocationRequest") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(sim.regionHandle, localTp.regionHandle)
                assertEquals(128f, localTp.x, 1e-3f)
                assertEquals(64f, localTp.y, 1e-3f)
                assertEquals(30f, localTp.z, 1e-3f)
                assertNull("Same-region @tpto must take fast local path without remote banner", session.teleportSession.value)
                assertEquals("Same-region @tpto must skip settleChildren()", 0, settleDelayCalls.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `ViewerSession routes remote tpto through startTeleportSession and settleChildren bypassing tploc`() = runBlocking {
        RlvaFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val settleDelayCalls = AtomicInteger(0)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                settleDelay = { settleDelayCalls.incrementAndGet() },
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                sim.sendOwnerSay(relayId, "Relay", "@tploc=n")

                val remoteHandle = ((1001L * 256L) shl 32) or ((1002L * 256L) and 0xFFFFFFFFL)
                sim.sendOwnerSay(relayId, "Relay", "@tpto:256276/256552/45=force")
                val remoteTp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "remote TeleportLocationRequest") {
                    sim.teleportRequests.firstOrNull { it.regionHandle == remoteHandle }
                }
                assertEquals(remoteHandle, remoteTp.regionHandle)
                assertEquals(20f, remoteTp.x, 1e-3f)
                assertEquals(40f, remoteTp.y, 1e-3f)
                assertEquals(45f, remoteTp.z, 1e-3f)
                val tpSession = session.teleportSession.value
                assertNotNull("Remote @tpto must start a teleport session", tpSession)
                assertEquals(TeleportPresentationMode.BANNER_REMOTE, tpSession?.presentationMode)
                assertTrue("Remote @tpto must run settleChildren() before TeleportLocationRequest", settleDelayCalls.get() > 0)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `canShowHud and canTouchHud enforce showhud, touchhud, touchall, per-HUD exceptions, and restoration`() {
        val controllerA = UUID.randomUUID()
        val controllerB = UUID.randomUUID()
        val hudAlpha = UUID.randomUUID()
        val hudBeta = UUID.randomUUID()

        // Disabled RLVa always permits HUD display and touch
        val disabledEngine = RlvaEngine(enabled = false)
        assertTrue(disabledEngine.processCommand(controllerA, "Collar", "@showhud=n,touchhud=n").isEmpty())
        assertTrue(disabledEngine.canShowHud())
        assertTrue(disabledEngine.canTouchHud())
        assertTrue(disabledEngine.canTouchHud(hudAlpha))

        val engine = RlvaEngine(enabled = true)
        assertTrue(engine.canShowHud())
        assertTrue(engine.canTouchHud())
        assertTrue(engine.canTouchHud(hudAlpha))

        // @showhud=n blocks both visibility and touch (even with a @touchhud:<uuid>=add exception)
        assertTrue(engine.processCommand(controllerA, "Blindfold", "@showhud=n").isEmpty())
        assertTrue(engine.processCommand(controllerB, "Helper", "@touchhud:$hudAlpha=add").isEmpty())
        assertFalse(engine.canShowHud())
        assertFalse(engine.canTouchHud())
        assertFalse(engine.canTouchHud(hudAlpha))
        assertFalse(engine.canTouchHud(hudBeta))

        // Lifting @showhud=y restores visibility and touch immediately
        assertTrue(engine.processCommand(controllerA, "Blindfold", "@showhud=y").isEmpty())
        assertTrue(engine.canShowHud())
        assertTrue(engine.canTouchHud())
        assertTrue(engine.canTouchHud(hudAlpha))

        // @touchhud=n keeps HUDs visible, blocks locked HUDs, and honors @touchhud:<uuid>=add exception
        assertTrue(engine.processCommand(controllerA, "Cuffs", "@touchhud=n").isEmpty())
        assertTrue(engine.canShowHud())
        assertFalse(engine.canTouchHud())
        assertTrue("Expected @touchhud:<uuid>=add exception to allow hudAlpha", engine.canTouchHud(hudAlpha))
        assertFalse("Expected non-excepted hudBeta to remain locked", engine.canTouchHud(hudBeta))

        // Removing the exception locks hudAlpha too
        assertTrue(engine.processCommand(controllerB, "Helper", "@touchhud:$hudAlpha=rem").isEmpty())
        assertFalse(engine.canTouchHud(hudAlpha))

        // @clear restores touchhud
        assertTrue(engine.processCommand(controllerA, "Cuffs", "@clear").isEmpty())
        assertTrue(engine.canTouchHud())
        assertTrue(engine.canTouchHud(hudAlpha))

        // @touchall=n also blocks HUD touch unless excepted by @touchhud:<uuid>=add
        assertTrue(engine.processCommand(controllerA, "Lock", "@touchall=n").isEmpty())
        assertTrue(engine.canShowHud())
        assertFalse(engine.canTouchHud(hudAlpha))
        assertTrue(engine.processCommand(controllerB, "Helper", "@touchhud:$hudAlpha=add").isEmpty())
        assertTrue(engine.canTouchHud(hudAlpha))
        assertFalse(engine.canTouchHud(hudBeta))

        // releaseObject clears the controller's restrictions
        engine.releaseObject(controllerA)
        assertTrue(engine.canTouchHud(hudBeta))
    }

    @Test
    fun `canRez and canShare enforce rez and share restrictions with per-resident exceptions`() {
        val controllerA = UUID.fromString("aaaa0000-0000-4000-8000-000000000011")
        val controllerB = UUID.fromString("bbbb0000-0000-4000-8000-000000000022")
        val exemptResident = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val otherResident = UUID.fromString("22222222-2222-4222-8222-222222222222")

        // Disabled engine never restricts
        val disabled = RlvaEngine(enabled = false)
        assertTrue(disabled.canRez())
        assertTrue(disabled.canShare())
        assertTrue(disabled.canShare(exemptResident))
        assertTrue(disabled.canShareWithAnyResident())

        val engine = RlvaEngine(enabled = true)
        assertTrue(engine.canRez())
        assertTrue(engine.canShare())
        assertTrue(engine.canShare(exemptResident))
        assertTrue(engine.canShareWithAnyResident())

        // @rez=n blocks rezzing until lifted with @rez=y
        assertTrue(engine.processCommand(controllerA, "Collar", "@rez=n").isEmpty())
        assertFalse(engine.canRez())
        assertTrue(engine.processCommand(controllerA, "Collar", "@rez=y").isEmpty())
        assertTrue(engine.canRez())

        // @share=n blocks all recipients and canShareWithAnyResident()
        assertTrue(engine.processCommand(controllerA, "Collar", "@share=n").isEmpty())
        assertFalse(engine.canShare())
        assertFalse(engine.canShare(exemptResident))
        assertFalse(engine.canShare(otherResident))
        assertFalse(engine.canShareWithAnyResident())

        // Non-UUID @share:<invalid>=add does not unlock canShareWithAnyResident()
        assertTrue(engine.processCommand(controllerB, "Helper", "@share:not-a-uuid=add").isEmpty())
        assertFalse(engine.canShareWithAnyResident())

        // @share:<uuid>=add unlocks only the exempted resident and keeps canShareWithAnyResident() true
        assertTrue(engine.processCommand(controllerB, "Helper", "@share:$exemptResident=add").isEmpty())
        assertTrue(engine.canShare(exemptResident))
        assertFalse(engine.canShare(otherResident))
        assertFalse(engine.canShare(null))
        assertTrue(engine.canShareWithAnyResident())

        // Removing the exception re-blocks both the resident and canShareWithAnyResident()
        assertTrue(engine.processCommand(controllerB, "Helper", "@share:$exemptResident=rem").isEmpty())
        assertFalse(engine.canShare(exemptResident))
        assertFalse(engine.canShareWithAnyResident())

        // Lifting @share=y restores unrestricted sharing
        assertTrue(engine.processCommand(controllerA, "Collar", "@share=y").isEmpty())
        assertTrue(engine.canShare())
        assertTrue(engine.canShare(otherResident))
        assertTrue(engine.canShareWithAnyResident())
    }
}
