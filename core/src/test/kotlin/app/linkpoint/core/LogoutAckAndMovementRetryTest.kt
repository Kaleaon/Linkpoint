package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.Packet
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class LogoutAckAndMovementRetryTest {

    private fun loginResult(
        agentId: UUID,
        port: Int,
        circuitCode: Int = 4242,
    ): LoginResult = LoginResult(
        agentId = agentId.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = circuitCode,
        simIp = "127.0.0.1",
        simPort = port,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 1000 * 256,
        regionY = 1001 * 256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun agentMovementCompleteBody(agentId: UUID, sessionId: UUID): ByteArray = WireWriter()
        .uuid(agentId)
        .uuid(sessionId)
        .vec3(128f, 128f, 40f)
        .vec3(1f, 0f, 0f)
        .u64((1000L * 256 shl 32) or (1001L * 256))
        .u32(0)
        .u16(0)
        .toByteArray()

    private fun regionHandshakeBody(regionName: String = "Test Isle"): ByteArray = WireWriter()
        .u32(0)
        .u8(13)
        .str1(regionName)
        .uuid(UUID.randomUUID())
        .bool(false)
        .f32(20f)
        .f32(1f)
        .uuid(UUID.randomUUID())
        .also { w ->
            repeat(4) { w.uuid(UUID(0, 0)) }
            repeat(4) { w.uuid(UUID(9, it.toLong())) }
            repeat(4) { w.f32(10f + it) }
            repeat(4) { w.f32(40f) }
        }
        .toByteArray()

    private fun extractAckedSequences(packet: Packet): List<Int> {
        val acks = ArrayList<Int>(packet.acks)
        if (packet.messageId == Msg.PacketAck) {
            val r = WireReader(packet.body)
            val count = r.u8()
            repeat(count) { acks += r.u32().toInt() }
        }
        return acks
    }

    private class MockUdpSim(
        private val onPacket: (MockUdpSim, SocketAddress, Packet) -> Unit,
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        private val seq = AtomicInteger(0)

        @Volatile
        private var running = true

        private val thread = Thread {
            val buf = ByteArray(2048)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                val packet = PacketCodec.decode(buf, dp.length)
                onPacket(this, dp.socketAddress, packet)
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun send(to: SocketAddress, msg: Outgoing, zeroCoded: Boolean = false): Int {
            val s = seq.incrementAndGet()
            val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (zeroCoded) {
                PacketCodec.encodeZeroCoded(s, flags, msg.id, msg.body)
            } else {
                PacketCodec.encode(s, flags, msg.id, msg.body)
            }
            socket.send(DatagramPacket(bytes, bytes.size, to))
            return s
        }

        fun ack(to: SocketAddress, sequence: Int) {
            val _ = send(to, Messages.packetAck(listOf(sequence)))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(2_000)
        }
    }

    @Test
    fun logoutFlushesLogoutReplyAckBeforeSocketCloses() = runBlocking {
        val agentId = UUID.randomUUID()
        val logoutReplySeq = AtomicInteger(-1)
        val logoutAckReceived = CompletableDeferred<Int>()

        MockUdpSim { sim, from, packet ->
            if (packet.reliable) sim.ack(from, packet.sequence)
            val expectedSeq = logoutReplySeq.get()
            if (expectedSeq >= 0 && expectedSeq in extractAckedSequences(packet)) {
                val _ = logoutAckReceived.complete(expectedSeq)
            }
            when (packet.messageId) {
                Msg.CompleteAgentMovement -> {
                    val _ = sim.send(
                        from,
                        Outgoing(Msg.AgentMovementComplete, agentMovementCompleteBody(agentId, UUID.randomUUID()), reliable = true),
                        zeroCoded = true,
                    )
                }

                Msg.LogoutRequest -> {
                    val replySeq = sim.send(
                        from,
                        Outgoing(Msg.LogoutReply, WireWriter().uuid(agentId).uuid(UUID.randomUUID()).u8(0).toByteArray(), reliable = true),
                    )
                    logoutReplySeq.set(replySeq)
                }
            }
        }.use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                var createdCircuit: Circuit? = null
                val session = ViewerSession(
                    http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) },
                    scope = scope,
                    // Long ackIntervalMs guarantees maintenanceLoop cannot flush the LogoutReply ACK.
                    circuitFactory = { circuitScope, host, port ->
                        Circuit(
                            scope = circuitScope,
                            remote = InetSocketAddress(InetAddress.getByName(host), port),
                            ackIntervalMs = 60_000L,
                            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                        ).also { createdCircuit = it }
                    },
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )

                session.connect(loginResult(agentId, sim.socket.localPort))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.logout()
                assertEquals(ConnectionState.DISCONNECTED, session.state.value)
                assertTrue("circuit socket must be closed after logout", createdCircuit!!.isSocketClosed)

                val ackedSeq = withTimeout(5_000L) { logoutAckReceived.await() }
                assertEquals(logoutReplySeq.get(), ackedSeq)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun circuitCloseFlushesPendingLogoutReplyAckDirectly() = runBlocking {
        val agentId = UUID.randomUUID()
        val logoutReplySeq = AtomicInteger(-1)
        val logoutAckReceived = CompletableDeferred<Int>()

        MockUdpSim { sim, from, packet ->
            val expectedSeq = logoutReplySeq.get()
            if (expectedSeq >= 0 && expectedSeq in extractAckedSequences(packet)) {
                val _ = logoutAckReceived.complete(expectedSeq)
            }
            if (packet.messageId == Msg.LogoutRequest) {
                val replySeq = sim.send(
                    from,
                    Outgoing(Msg.LogoutReply, WireWriter().uuid(agentId).uuid(UUID.randomUUID()).u8(0).toByteArray(), reliable = true),
                )
                logoutReplySeq.set(replySeq)
            }
        }.use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val circuit = Circuit(
                    scope = scope,
                    remote = InetSocketAddress(InetAddress.getByName("127.0.0.1"), sim.socket.localPort),
                    // Long ackIntervalMs guarantees maintenanceLoop cannot flush the ACK.
                    ackIntervalMs = 60_000L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                circuit.start()

                val logoutReplySeen = CompletableDeferred<Unit>()
                val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    val _ = circuit.messages.first { it.id == Msg.LogoutReply }
                    val _ = logoutReplySeen.complete(Unit)
                }

                circuit.send(Messages.logoutRequest(agentId, UUID.randomUUID()))
                withTimeout(5_000L) { logoutReplySeen.await() }
                collector.cancel()

                // Directly closing the circuit without calling flushAcksNow() must still flush toAck.
                circuit.close()
                assertTrue(circuit.isSocketClosed)

                val ackedSeq = withTimeout(5_000L) { logoutAckReceived.await() }
                assertEquals(logoutReplySeq.get(), ackedSeq)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun regionHandshakeRetriesCompleteAgentMovementUntilCompletedAndDoesNotSpamAfter() = runBlocking {
        val agentId = UUID.randomUUID()
        val expectedCircuitCode = 7788
        val movementCount = AtomicInteger(0)
        val retriedCircuitCode = CompletableDeferred<Int>()
        val handshakeReplies = Channel<Unit>(Channel.UNLIMITED)
        val clientAddress = CompletableDeferred<SocketAddress>()

        MockUdpSim { sim, from, packet ->
            val _ = clientAddress.complete(from)
            if (packet.reliable) sim.ack(from, packet.sequence)
            when (packet.messageId) {
                Msg.CompleteAgentMovement -> {
                    val count = movementCount.incrementAndGet()
                    val r = WireReader(packet.body)
                    r.uuid()
                    r.uuid()
                    val code = r.u32().toInt()
                    if (count == 1) {
                        // ACK first CompleteAgentMovement without AgentMovementComplete, then send RegionHandshake.
                        val _ = sim.send(
                            from,
                            Outgoing(Msg.RegionHandshake, regionHandshakeBody("Retry Isle"), reliable = true),
                            zeroCoded = true,
                        )
                    } else if (count == 2) {
                        val _ = retriedCircuitCode.complete(code)
                        val _ = sim.send(
                            from,
                            Outgoing(Msg.AgentMovementComplete, agentMovementCompleteBody(agentId, UUID.randomUUID()), reliable = true),
                            zeroCoded = true,
                        )
                    }
                }

                Msg.RegionHandshakeReply -> {
                    val _ = handshakeReplies.trySend(Unit)
                }
            }
        }.use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) },
                    scope = scope,
                    handshakeTimeoutMs = 5_000L,
                    // Long retry interval ensures only RegionHandshake triggers the retry in this test.
                    movementRetryIntervalMs = 60_000L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )

                session.connect(loginResult(agentId, sim.socket.localPort, circuitCode = expectedCircuitCode))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertEquals(2, movementCount.get())
                assertEquals(expectedCircuitCode, withTimeout(5_000L) { retriedCircuitCode.await() })

                // Drain first RegionHandshakeReply, then inject a duplicate RegionHandshake after completion.
                handshakeReplies.awaitReceive(what = "initial RegionHandshakeReply")
                val _ = sim.send(
                    clientAddress.await(),
                    Outgoing(Msg.RegionHandshake, regionHandshakeBody("Retry Isle"), reliable = true),
                    zeroCoded = true,
                )
                handshakeReplies.awaitReceive(what = "duplicate RegionHandshakeReply")
                assertEquals(
                    "duplicate RegionHandshake after movement completion must not re-send CompleteAgentMovement",
                    2,
                    movementCount.get(),
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun enterSimulatorRetryLoopResendsCompleteAgentMovementAndCompletesBeforeTimeout() = runBlocking {
        val agentId = UUID.randomUUID()
        val movementCount = AtomicInteger(0)

        MockUdpSim { sim, from, packet ->
            if (packet.reliable) sim.ack(from, packet.sequence)
            if (packet.messageId == Msg.CompleteAgentMovement) {
                val count = movementCount.incrementAndGet()
                // Ignore the first CompleteAgentMovement (ACKed above, neither RegionHandshake nor AgentMovementComplete sent).
                if (count >= 2) {
                    val _ = sim.send(
                        from,
                        Outgoing(Msg.AgentMovementComplete, agentMovementCompleteBody(agentId, UUID.randomUUID()), reliable = true),
                        zeroCoded = true,
                    )
                }
            }
        }.use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) },
                    scope = scope,
                    handshakeTimeoutMs = 5_000L,
                    movementRetryIntervalMs = 150L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )

                session.connect(loginResult(agentId, sim.socket.localPort))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertTrue("expected at least 2 CompleteAgentMovement packets, got ${movementCount.get()}", movementCount.get() >= 2)
            } finally {
                scope.cancel()
            }
        }
    }
}
