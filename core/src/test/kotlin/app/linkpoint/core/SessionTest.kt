package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.*
import app.linkpoint.core.net.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID

/** A ScriptDialogReply the viewer sent, decoded: the object answered, its channel, the button index and the label sent. */
data class DialogReplySeen(val objectId: UUID, val channel: Int, val buttonIndex: Int, val label: String)

/** Circuit-level lifecycle events observed by [FakeSim]. */
sealed interface FakeSimCircuitEvent {
    data class ClientConnected(val address: java.net.SocketAddress, val ignored: Boolean) : FakeSimCircuitEvent
    data object UseCircuitCode : FakeSimCircuitEvent
    data object CompleteAgentMovement : FakeSimCircuitEvent
    data object LogoutRequest : FakeSimCircuitEvent
}

/** A loopback "simulator" speaking just enough of the protocol to drive a ViewerSession. */
class FakeSim(val regionName: String = "Testville", val gridX: Int = 1000, val gridY: Int = 1001) : AutoCloseable {
    val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
    val received = java.util.concurrent.CopyOnWriteArrayList<Int>()

    /** Raw `(messageId, body)` pairs received from the viewer for payload inspection in tests. */
    val packets = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, ByteArray>>()
    val receivedPackets get() = packets

    /** Number of UseCircuitCode / CompleteAgentMovement messages seen, to tell a fresh circuit from a promoted one. */
    val circuitCodeCount get() = received.count { it == Msg.UseCircuitCode }
    val chatSeen = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** Lure ids from TeleportLureRequest, and landmark ids from TeleportLandmarkRequest (all-zero means "home"). */
    val lureRequests = java.util.concurrent.CopyOnWriteArrayList<UUID>()
    val landmarkRequests = java.util.concurrent.CopyOnWriteArrayList<UUID>()

    /** Optional hook invoked on inbound `Msg.TransferRequest` with `(sim, transferId, assetId, assetType)`. */
    @Volatile
    var onTransferRequest: ((FakeSim, UUID, UUID, Int) -> Unit)? = null

    /** Event-driven streams publishing inbound packets, chat, teleport requests, and circuit events. */
    private val _inboundPackets =
        MutableSharedFlow<Pair<Int, ByteArray>>(
            replay = 0,
            extraBufferCapacity = 512,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val inboundPackets: SharedFlow<Pair<Int, ByteArray>> = _inboundPackets.asSharedFlow()
    private val _chatEvents =
        MutableSharedFlow<String>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val chatEvents: SharedFlow<String> = _chatEvents.asSharedFlow()
    private val _teleportRequestEvents =
        MutableSharedFlow<Long>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val teleportRequestEvents: SharedFlow<Long> = _teleportRequestEvents.asSharedFlow()
    private val _circuitEvents =
        MutableSharedFlow<FakeSimCircuitEvent>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val circuitEvents: SharedFlow<FakeSimCircuitEvent> = _circuitEvents.asSharedFlow()
    private val _activityVersion = MutableStateFlow(0L)

    /** Monotonic counter incremented after every inbound packet or client connection is recorded. */
    val activityVersion: StateFlow<Long> = _activityVersion.asStateFlow()

    /** When true, the first thing a viewer sends us (UseCircuitCode) is answered with a chat line, like a real neighbour that accepted the child agent. */
    @Volatile var greetsOnUseCircuitCode = false

    /** When true, LogoutRequest is not answered with LogoutReply, simulating a slow/unresponsive simulator during logout. */
    @Volatile var suppressLogoutReply = false

    /** When true, StartPingCheck is not answered with CompletePingCheck, simulating a silent UDP drop for ping timeout tests. */
    @Volatile var suppressPingReply = false

    private val txLock = Any()

    /** When true, inbound packets are still recorded and signaled, but no replies/acks/resends are transmitted. */
    @Volatile var silent = false
        set(value) {
            synchronized(txLock) {
                field = value
            }
        }

    /** Serial numbers received in AgentPause and AgentResume packets. */
    val agentPauses = java.util.concurrent.CopyOnWriteArrayList<Int>()
    val agentResumes = java.util.concurrent.CopyOnWriteArrayList<Int>()

    /** Ping IDs received in StartPingCheck packets. */
    val pingChecksSeen = java.util.concurrent.CopyOnWriteArrayList<Int>()

    /** When true, UUIDNameRequest is not auto-answered with "Pal Friendly", for tests that inject their own UUIDNameReply. */
    @Volatile var suppressUuidNameReply = false

    /** When true, LinkInventoryItem is not auto-answered with UpdateCreateInventoryItem, for tests simulating timeouts or custom replies. */
    @Volatile var suppressLinkInventoryReply = false

    /** The first N distinct viewer endpoints are ignored completely, like OpenSim dropping a first connection into a region with a stale presence. */
    @Volatile var ignoreFirstClients = 0
    private val ignoredClients = java.util.concurrent.CopyOnWriteArrayList<java.net.SocketAddress>()
    private val knownClients = java.util.concurrent.CopyOnWriteArrayList<java.net.SocketAddress>()
    private val welcomedClients = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.SocketAddress>()

    /** Number of distinct viewer endpoints (circuits) that have sent us anything. */
    val distinctClients get() = knownClients.size

    /** Instant messages the viewer sent: dialog, recipient, text. */
    val imsSent = java.util.concurrent.CopyOnWriteArrayList<Triple<Int, UUID, String>>()

    /** Script dialog answers the viewer sent. */
    val dialogReplies = java.util.concurrent.CopyOnWriteArrayList<DialogReplySeen>()

    /** Targets of StartLure (teleport offers) and their message. */
    val lureOffers = java.util.concurrent.CopyOnWriteArrayList<Pair<UUID, String>>()

    /** Raw bodies of AgentUpdate messages. */
    val agentUpdates = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
    val teleportRequests = java.util.concurrent.CopyOnWriteArrayList<Long>()

    /** Regions this sim answers map-name lookups with: name, grid x, grid y. */
    val knownRegions = java.util.concurrent.CopyOnWriteArrayList<Triple<String, Int, Int>>()
    val regionAccessByName = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun pushMapBlocks(vararg blocks: app.linkpoint.core.net.MapBlockInfo) {
        val w = WireWriter().uuid(agent).u32(0).u8(blocks.size)
        for (b in blocks) {
            w.u16(b.x).u16(b.y).str1(b.name).u8(b.access).u32(b.regionFlags).u8(b.waterHeight).u8(b.agents).uuid(b.mapImageId)
        }
        send(Outgoing(Msg.MapBlockReply, w.toByteArray(), true))
    }

    @Volatile var running = true

    // Atomic: send() runs on both the sim thread (auto-replies, acks) and the
    // test thread (inject). A plain ++seq can hand both callers the same
    // sequence, and the viewer's Circuit then drops the second reliable
    // packet as a duplicate.
    private val seq = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile private var client: java.net.SocketAddress? = null

    /** Reliable datagrams awaiting the viewer's PacketAck, by sequence: a real simulator resends
     * these until acked, so `inject(..., reliable = true)` must too — otherwise one lost loopback
     * datagram under CI load hangs the test's waitUntil with no recovery. The viewer's Circuit
     * dedupes by sequence and re-acks, so resends are delivered at most once. */
    private enum class ResendAction { WAIT, RESEND, DROP }
    private class Unacked(val bytes: ByteArray, var lastSentAt: Long, var tries: Int = 0) {
        @Synchronized
        fun nextAction(now: Long): ResendAction {
            if (now - lastSentAt < 400) return ResendAction.WAIT
            if (++tries > 25) return ResendAction.DROP
            lastSentAt = now
            return ResendAction.RESEND
        }
    }
    private val unackedReliable = java.util.concurrent.ConcurrentHashMap<Int, Unacked>()
    val agent: UUID = UUID.randomUUID()
    val friend: UUID = UUID.randomUUID()
    private val thread = Thread {
        val buf = ByteArray(2048)
        while (running) {
            val dp = DatagramPacket(buf, buf.size)
            try {
                socket.receive(dp)
            } catch (_: java.net.SocketTimeoutException) {
                resendUnacked()
                continue
            } catch (_: Exception) {
                return@Thread
            }
            val from = dp.socketAddress
            if (from !in knownClients) {
                knownClients += from
                val ignored = ignoredClients.size < ignoreFirstClients
                if (ignored) ignoredClients += from
                val _ = _circuitEvents.tryEmit(FakeSimCircuitEvent.ClientConnected(from, ignored))
                _activityVersion.update { it + 1L }
            }
            if (from in ignoredClients) continue
            if (client != null && client != from) unackedReliable.clear()
            client = from
            val p = PacketCodec.decode(buf, dp.length)
            received += p.messageId
            val packetPair = p.messageId to p.body
            packets += packetPair
            for (a in p.acks) unackedReliable.remove(a)
            if (p.messageId == Msg.PacketAck) {
                val _ = runCatching {
                    val r = WireReader(p.body)
                    repeat(r.u8()) { unackedReliable.remove(r.u32().toInt()) }
                }
            }
            if (silent) {
                if (p.messageId == Msg.StartPingCheck && p.body.isNotEmpty()) {
                    pingChecksSeen += p.body[0].toInt() and 0xFF
                }
                val _ = _inboundPackets.tryEmit(packetPair)
                _activityVersion.update { it + 1L }
                continue
            }
            if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
            resendUnacked()
            when (p.messageId) {
                Msg.CompleteAgentMovement -> {
                    val _ = _circuitEvents.tryEmit(FakeSimCircuitEvent.CompleteAgentMovement)
                    if (welcomedClients.add(from)) {
                        send(Outgoing(Msg.AgentMovementComplete, WireWriter().uuid(agent).uuid(UUID.randomUUID()).vec3(10f, 20f, 30f).vec3(1f, 0f, 0f).u64((gridX * 256L shl 32) or (gridY * 256L)).u32(0).u16(0).toByteArray(), true), zero = true)
                        // A real simulator starts streaming objects the moment it accepts the circuit.
                        send(Outgoing(Msg.ObjectUpdate, app.linkpoint.core.mock.ObjectPackets.full(app.linkpoint.core.mock.ObjectSpec(5, position = app.linkpoint.core.scene.Vec3(1f, 2f, 3f))), false))
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter().u32(0).u8(13).str1(regionName).uuid(UUID.randomUUID()).bool(false).f32(20f).f32(1f).uuid(UUID.randomUUID()).also { w ->
                                    repeat(4) { w.uuid(UUID(0, 0)) }
                                    repeat(4) { w.uuid(UUID(9, it.toLong())) }
                                    repeat(4) { w.f32(10f + it) }
                                    repeat(4) { w.f32(40f) }
                                }.toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                        send(Outgoing(Msg.OnlineNotification, WireWriter().u8(1).uuid(friend).toByteArray(), true))
                        send(Outgoing(Msg.ChatFromSimulator, WireWriter().str1("Someone").uuid(UUID.randomUUID()).uuid(UUID.randomUUID()).u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("welcome").toByteArray(), true))
                    }
                }

                Msg.ChatFromViewer -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    val msg = r.str2()
                    chatSeen += msg
                    val _ = _chatEvents.tryEmit(msg)
                }

                Msg.TeleportLocationRequest -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    val handle = r.u64()
                    teleportRequests += handle
                    val _ = _teleportRequestEvents.tryEmit(handle)
                }

                Msg.AgentUpdate -> agentUpdates += p.body

                Msg.StartPingCheck -> if (p.body.isNotEmpty()) {
                    val pingId = p.body[0].toInt() and 0xFF
                    pingChecksSeen += pingId
                    if (!suppressPingReply) send(Messages.completePingCheck(pingId))
                }

                Msg.AgentPause -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    agentPauses += r.u32().toInt()
                }

                Msg.AgentResume -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    agentResumes += r.u32().toInt()
                }

                Msg.ImprovedInstantMessage -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    r.u8()
                    val to = r.uuid()
                    r.u32()
                    r.uuid()
                    r.vec3()
                    r.u8()
                    val dialog = r.u8()
                    r.uuid()
                    r.u32()
                    r.str1()
                    imsSent += Triple(dialog, to, r.str2())
                }

                Msg.StartLure -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    r.u8()
                    val text = r.str1()
                    r.u8()
                    lureOffers += r.uuid() to text
                }

                Msg.UseCircuitCode -> {
                    val _ = _circuitEvents.tryEmit(FakeSimCircuitEvent.UseCircuitCode)
                    if (greetsOnUseCircuitCode) send(Outgoing(Msg.ChatFromSimulator, WireWriter().str1("Neighbour").uuid(UUID.randomUUID()).uuid(UUID.randomUUID()).u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("hi neighbour").toByteArray(), true), zero = false)
                }

                Msg.TeleportLureRequest -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    lureRequests += r.uuid()
                }

                Msg.ScriptDialogReply -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    dialogReplies += DialogReplySeen(r.uuid(), r.s32(), r.s32(), r.str1())
                }

                Msg.TeleportLandmarkRequest -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    landmarkRequests += r.uuid()
                }

                Msg.MapNameRequest -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    r.u32()
                    r.u32()
                    r.u8()
                    val wanted = r.str1()
                    val hits = knownRegions.filter { it.first.equals(wanted, true) }
                    val w = WireWriter().uuid(agent).u32(0).u8(hits.size)
                    hits.forEach {
                        val access = regionAccessByName[it.first] ?: 13
                        w.u16(it.second).u16(it.third).str1(it.first).u8(access).u32(0).u8(20).u8(0).uuid(UUID(0, 0))
                    }
                    send(Outgoing(Msg.MapBlockReply, w.toByteArray(), true))
                }

                Msg.LogoutRequest -> {
                    val _ = _circuitEvents.tryEmit(FakeSimCircuitEvent.LogoutRequest)
                    if (!suppressLogoutReply) send(Outgoing(Msg.LogoutReply, WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(), true))
                }

                Msg.UUIDNameRequest -> if (!suppressUuidNameReply) {
                    val r = WireReader(p.body)
                    val n = r.u8()
                    val ids = List(n) { r.uuid() }
                    val w = WireWriter().u8(n)
                    ids.forEach { w.uuid(it).str1("Pal").str1("Friendly") }
                    send(Outgoing(Msg.UUIDNameReply, w.toByteArray(), true))
                }

                Msg.TransferRequest -> {
                    val r = WireReader(p.body)
                    val transferId = r.uuid()
                    val channelType = r.s32()
                    r.s32() // sourceType
                    r.f32() // priority
                    val params = r.bin2()
                    val handler = onTransferRequest
                    if (handler != null && params.size >= 20) {
                        val pr = WireReader(params)
                        val assetId = pr.uuid()
                        val assetType = pr.s32()
                        handler.invoke(this, transferId, assetId, assetType)
                    } else {
                        send(
                            Messages.transferInfo(
                                transferId = transferId,
                                channelType = channelType,
                                status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE,
                                size = 0,
                            ),
                            zero = true,
                        )
                    }
                }

                Msg.RequestImage -> {
                    val r = WireReader(p.body)
                    r.uuid()
                    r.uuid()
                    val n = r.u8()
                    repeat(n) {
                        val imageId = r.uuid()
                        val discard = r.s8()
                        r.f32()
                        r.u32()
                        r.u8()
                        if (discard >= 0) send(Messages.imageNotInDatabase(imageId))
                    }
                }

                Msg.LinkInventoryItem -> if (!suppressLinkInventoryReply) {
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
            val _ = _inboundPackets.tryEmit(packetPair)
            _activityVersion.update { it + 1L }
        }
    }.apply {
        isDaemon = true
        start()
    }

    /** Awaits an inbound packet with [messageId] (matching already-received or future arrivals). */
    suspend fun awaitPacket(
        messageId: Int,
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    ): ByteArray = awaitState(timeoutMs = timeoutMs, what = "FakeSim packet $messageId") {
        packets.firstOrNull { it.first == messageId }?.second
    }

    /** Awaits an inbound `(messageId, body)` packet matching [predicate]. */
    suspend fun awaitPacketMatching(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        what: String = "FakeSim packet",
        predicate: (Pair<Int, ByteArray>) -> Boolean,
    ): Pair<Int, ByteArray> = awaitState(timeoutMs = timeoutMs, what = what) {
        packets.firstOrNull(predicate)
    }

    /** Awaits a chat message from the viewer matching [predicate]. */
    suspend fun awaitChat(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        predicate: (String) -> Boolean = { true },
    ): String = awaitState(timeoutMs = timeoutMs, what = "FakeSim chat") {
        chatSeen.firstOrNull(predicate)
    }

    /** Awaits a teleport request handle matching [predicate]. */
    suspend fun awaitTeleportRequest(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        predicate: (Long) -> Boolean = { true },
    ): Long = awaitState(timeoutMs = timeoutMs, what = "FakeSim teleport request") {
        teleportRequests.firstOrNull(predicate)
    }

    /** Awaits [check] returning a non-null result, waking immediately on each inbound packet/client event. */
    suspend fun <R : Any> awaitState(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        what: String = "FakeSim state",
        check: (FakeSim) -> R?,
    ): R = activityVersion.awaitStateValue(timeoutMs = timeoutMs, what = what) { check(this) }

    /** Awaits [predicate] becoming true, waking immediately on each inbound packet/client event. */
    suspend fun awaitCondition(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        what: String = "FakeSim condition",
        predicate: (FakeSim) -> Boolean,
    ) {
        val _ = activityVersion.awaitState(timeoutMs = timeoutMs, what = what) { predicate(this) }
    }

    /** Send a message to the connected viewer, as the simulator would. */
    fun inject(m: Outgoing) = send(m, bypassSilent = true)

    private fun send(m: Outgoing, zero: Boolean = false, bypassSilent: Boolean = false) {
        synchronized(txLock) {
            if (silent && !bypassSilent) return
            val c = client ?: return
            val s = seq.incrementAndGet()
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val b = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            if (m.reliable) unackedReliable[s] = Unacked(b, System.currentTimeMillis())
            socket.send(DatagramPacket(b, b.size, c))
        }
    }

    private fun resendUnacked() {
        synchronized(txLock) {
            if (silent) return
            val c = client ?: return
            val now = System.currentTimeMillis()
            for ((s, u) in unackedReliable) {
                when (u.nextAction(now)) {
                    ResendAction.WAIT -> continue

                    ResendAction.DROP -> {
                        unackedReliable.remove(s, u)
                        continue
                    }

                    ResendAction.RESEND -> {
                        val resent = u.bytes.copyOf().also { it[0] = (it[0].toInt() or PacketFlags.RESENT).toByte() }
                        val _ = runCatching { socket.send(DatagramPacket(resent, resent.size, c)) }
                    }
                }
            }
        }
    }
    override fun close() {
        running = false
        socket.close()
        if (Thread.currentThread() !== thread) {
            try {
                thread.join(2_000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
}

class SessionTest {
    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(), sessionId = UUID.randomUUID().toString(), secureSessionId = "", circuitCode = 99,
        simIp = "127.0.0.1", simPort = sim.socket.localPort, seedCapability = "", firstName = "Test", lastName = "Resident",
        regionX = 256000, regionY = 256256, message = "", buddies = listOf(app.linkpoint.core.login.Buddy(sim.friend.toString(), 1, 1)),
        inventoryRootId = null, mfaHash = null, raw = emptyMap(),
    )

    @Test fun connectsChatsAndLogsOut() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val s = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            assertEquals(Msg.UseCircuitCode, sim.received.first())
            assertTrue(sim.received.contains(Msg.CompleteAgentMovement))

            // Objects sent during the handshake must not be discarded when the connection completes.
            val _ = s.scene.awaitObject(5)

            // Region and movement data arrive from the (zero-coded) handshake.
            val region = s.region.awaitStateValue(what = "Testville region") { it?.takeIf { r -> r.name == "Testville" } }
            assertEquals(1000, region.gridX)
            assertEquals(1001, region.gridY)
            assertEquals(13, region.access)
            val _ = sim.awaitPacket(Msg.RegionHandshakeReply) // the reply travels to the fake sim asynchronously
            assertEquals(20f, region.waterHeight!!, 0f)
            assertEquals(UUID(9, 2), region.terrain!!.detailTextureIds[2])
            assertEquals(13f, region.terrain.startHeights[3], 0f)

            // Local chat from the simulator, friend presence, then a name lookup fills in the friend's name.
            val _ = s.chat.awaitStateValue(what = "welcome chat") { it.firstOrNull { line -> line.text == "welcome" } }
            val friend = s.friends.awaitStateValue(what = "friend name and online") { it.firstOrNull { f -> f.name != null && f.online == true } }
            assertEquals("Pal Friendly", friend.name)

            s.sendChat("hello world")
            val _ = sim.awaitChat { it == "hello world" }

            s.logout()
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
            assertTrue(sim.received.contains(Msg.LogoutRequest))
            scope.cancel()
        }
    }

    @Test fun fakeSimCloseJoinsReaderThreadAndClosesSocket() {
        val sim = FakeSim()
        val readerField = FakeSim::class.java.getDeclaredField("thread").apply { isAccessible = true }
        val reader = readerField.get(sim) as Thread
        assertTrue("FakeSim reader thread should be alive before close", reader.isAlive)
        assertFalse("FakeSim socket should be open before close", sim.socket.isClosed)
        sim.close()
        assertFalse("FakeSim reader thread should be terminated after close", reader.isAlive)
        assertTrue("FakeSim socket should be closed after close", sim.socket.isClosed)
    }

    @Test fun reliableMessagesAreResentUntilAcked() = runBlocking {
        val sock = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 3000 }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val c = Circuit(scope, java.net.InetSocketAddress("127.0.0.1", sock.localPort), resendIntervalMs = 100, maxResends = 3, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        c.start()
        c.send(Messages.useCircuitCode(1, UUID.randomUUID(), UUID.randomUUID()))
        val buf = ByteArray(2048)
        val first = DatagramPacket(buf, buf.size)
        sock.receive(first)
        val p1 = PacketCodec.decode(buf, first.length)
        val second = DatagramPacket(ByteArray(2048), 2048)
        sock.receive(second)
        val p2 = PacketCodec.decode(second.data, second.length)
        assertEquals(p1.sequence, p2.sequence)
        assertTrue(p2.flags and PacketFlags.RESENT != 0)
        assertEquals(0, p1.flags and PacketFlags.RESENT)
        c.close()
        sock.close()
        scope.cancel()
    }

    @Test fun datagramsFromOtherHostsAreIgnored() = runBlocking {
        val sim = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val intruder = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val c = Circuit(scope, java.net.InetSocketAddress("127.0.0.1", sim.localPort), endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        c.start()
        val got = scope.async { withTimeoutOrNull(700) { c.messages.first() } }
        delay(100)
        val b = PacketCodec.encode(1, 0, Msg.KickUser, byteArrayOf(0))
        intruder.send(DatagramPacket(b, b.size, InetAddress.getByName("127.0.0.1"), c.localPort))
        assertNull(got.await())
        c.close()
        sim.close()
        intruder.close()
        scope.cancel()
    }

    private data class SeededResetWaiters(
        val payPriceWait: CompletableDeferred<ObjectPayPrice>,
        val picksWait: CompletableDeferred<List<AvatarPickSummary>>,
        val cachedTextureWait: CompletableDeferred<Incoming.AgentCachedTextureResponse>,
    )

    private fun seedSharedSessionState(session: ViewerSession): SeededResetWaiters {
        val payPriceWait = CompletableDeferred<ObjectPayPrice>()
        val picksWait = CompletableDeferred<List<AvatarPickSummary>>()
        val cachedTextureWait = CompletableDeferred<Incoming.AgentCachedTextureResponse>()

        val mapPut = MutableMap::class.java.getMethod("put", Any::class.java, Any::class.java)

        fun field(name: String) = ViewerSession::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val _ = (field("groupNames").get(session) as SynchronizedLruMap<UUID, String>).put(UUID.randomUUID(), "Stale Group")
        session.attachmentStateReconciler.recordAttach(
            itemIds = setOf(UUID.randomUUID()),
            attachmentPt = 1,
        )
        val _ = mapPut.invoke(field("payPriceWaits").get(session), UUID.randomUUID(), payPriceWait)
        val _ = mapPut.invoke(field("picksWaits").get(session), UUID.randomUUID(), picksWait)
        val _ = mapPut.invoke(field("cachedTextureWaits").get(session), 7, cachedTextureWait)

        session.wornWearablesStore.setSerialForTest(42L)
        (field("cachedTextureSerial").get(session) as java.util.concurrent.atomic.AtomicInteger).set(9)
        (field("eventQueuePollCount").get(session) as java.util.concurrent.atomic.AtomicLong).set(15L)
        field("eventQueueRecoveryAttempts").setInt(session, 3)
        field("lastEventQueueUrl").set(session, "https://sim.example/eq")
        field("currentSeedCapability").set(session, "https://sim.example/seed")
        field("seedCapabilityConsumed").setBoolean(session, true)
        field("teleportRetriesLeft").setInt(session, 2)

        val stageField = field("teleportProtocolStage")
        val nonIdleStage = stageField.type.enumConstants!!.first { (it as Enum<*>).name != "IDLE" }
        stageField.set(session, nonIdleStage)

        return SeededResetWaiters(
            payPriceWait = payPriceWait,
            picksWait = picksWait,
            cachedTextureWait = cachedTextureWait,
        )
    }

    private fun assertSharedSessionStateReset(session: ViewerSession, waiters: SeededResetWaiters) {
        fun field(name: String) = ViewerSession::class.java.getDeclaredField(name).apply { isAccessible = true }

        assertTrue("payPriceWait should be cancelled", waiters.payPriceWait.isCancelled)
        assertTrue("picksWait should be cancelled", waiters.picksWait.isCancelled)
        assertTrue("cachedTextureWait should be cancelled", waiters.cachedTextureWait.isCancelled)

        assertEquals(0, (field("groupNames").get(session) as SynchronizedLruMap<*, *>).size)
        assertTrue(session.attachmentStateReconciler.snapshotAttachedItemIds().isEmpty())
        assertTrue(session.wornAttachmentIds.value.isEmpty())
        assertTrue((field("payPriceWaits").get(session) as Map<*, *>).isEmpty())
        assertTrue((field("picksWaits").get(session) as Map<*, *>).isEmpty())
        assertTrue((field("cachedTextureWaits").get(session) as Map<*, *>).isEmpty())

        assertEquals(1L, session.wornWearablesStore.currentSerial())
        assertEquals(1, (field("cachedTextureSerial").get(session) as java.util.concurrent.atomic.AtomicInteger).get())
        assertEquals(0L, (field("eventQueuePollCount").get(session) as java.util.concurrent.atomic.AtomicLong).get())
        assertEquals(0, field("eventQueueRecoveryAttempts").getInt(session))
        assertEquals("", field("lastEventQueueUrl").get(session))
        assertEquals("", field("currentSeedCapability").get(session))
        assertFalse(field("seedCapabilityConsumed").getBoolean(session))
        assertEquals(0, field("teleportRetriesLeft").getInt(session))
        assertEquals("IDLE", (field("teleportProtocolStage").get(session) as Enum<*>).name)
    }

    @Test fun connectResetsSharedMapsWaitersAndCounters() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val seeded = seedSharedSessionState(session)

            session.connect(login(sim))
            assertEquals(ConnectionState.CONNECTED, session.state.value)
            assertSharedSessionStateReset(session, seeded)

            session.logout()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            scope.cancel()
        }
    }

    @Test fun failedConnectResetsSharedStateIdempotently() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val seeded = seedSharedSessionState(session)

            val failure = runCatching {
                session.connect(login(sim).copy(agentId = "not-a-valid-uuid"))
            }.exceptionOrNull()
            assertTrue("Expected IllegalArgumentException on malformed agentId", failure is IllegalArgumentException)
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertSharedSessionStateReset(session, seeded)

            // Verify the session remains cleanly usable after failed connect() + teardown().
            session.connect(login(sim))
            assertEquals(ConnectionState.CONNECTED, session.state.value)
            session.logout()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            scope.cancel()
        }
    }

    @Test fun logoutResetsSharedMapsWaitersAndCounters() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

            session.connect(login(sim))
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val seeded = seedSharedSessionState(session)
            session.logout()

            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertSharedSessionStateReset(session, seeded)
            assertTrue(session.wornAttachmentIds.value.isEmpty())
            scope.cancel()
        }
    }
}
