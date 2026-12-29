package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.*
import app.linkpoint.core.net.*
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Sending friend requests and teleport offers, and what happens when the other side answers. */
class SocialTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(), sessionId = UUID.randomUUID().toString(), secureSessionId = "", circuitCode = 99,
        simIp = "127.0.0.1", simPort = sim.socket.localPort, seedCapability = "", firstName = "Test", lastName = "Resident",
        regionX = 256000, regionY = 256256, message = "", buddies = emptyList(), inventoryRootId = null, mfaHash = null, raw = emptyMap(),
    )

    private fun im(sim: FakeSim, from: UUID, name: String, dialog: Int, text: String) = sim.inject(
        Outgoing(
            Msg.ImprovedInstantMessage,
            WireWriter().uuid(from).uuid(UUID(0, 0)).bool(false).uuid(sim.agent).u32(0).uuid(UUID(0, 0)).vec3(0f, 0f, 0f).u8(0).u8(dialog)
                .uuid(UUID(5, 5)).u32(0).str1(name).str2(text).bin2(ByteArray(0)).u32(0).toByteArray(),
            true,
        ),
    )

    @Test fun aFriendRequestIsSentAsDialog38ToTheRightPerson() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val pal = UUID.randomUUID()
            s.sendFriendRequest(pal, "be my friend")
            val sent = sim.awaitState(what = "friend request IM") { sim.imsSent.firstOrNull() }
            assertEquals(38, sent.first)
            assertEquals(pal, sent.second)
            assertEquals("be my friend", sent.third)
            assertTrue(s.chat.value.any { it.kind == ChatKind.SYSTEM && it.text.contains("Friend request sent") })
            s.logout()
            sc.cancel()
        }
    }

    @Test fun anAcceptedFriendRequestAddsTheFriend() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val pal = UUID.randomUUID()
            im(sim, pal, "Pal Friendly", 39, "")
            val f = s.friends.awaitStateValue(what = "accepted friend") { it.firstOrNull { friend -> friend.id == pal } }
            assertEquals("Pal Friendly", f.name)
            assertTrue(s.chat.value.any { it.text.contains("accepted your friendship") })
            im(sim, pal, "Pal Friendly", 39, "") // a repeat must not duplicate
            delay(200)
            assertEquals(1, s.friends.value.count { it.id == pal })
            s.logout()
            sc.cancel()
        }
    }

    @Test fun aDeclinedFriendRequestIsReportedAndNobodyIsAdded() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            im(sim, UUID.randomUUID(), "Shy Person", 40, "")
            val _ = s.chat.awaitState(what = "declined friendship chat") { it.any { line -> line.text.contains("declined your friendship") } }
            assertTrue(s.friends.value.isEmpty())
            s.logout()
            sc.cancel()
        }
    }

    @Test fun aTeleportOfferGoesToTheChosenResident() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val pal = UUID.randomUUID()
            s.offerTeleport(pal, "come over")
            val offer = sim.awaitState(what = "teleport offer") { sim.lureOffers.firstOrNull() }
            assertEquals(pal, offer.first)
            assertEquals("come over", offer.second)
            s.logout()
            sc.cancel()
        }
    }

    @Test fun youCannotBefriendOrLureYourself() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            assertThrows(IllegalArgumentException::class.java) { s.sendFriendRequest(sim.agent) }
            assertThrows(IllegalArgumentException::class.java) { s.offerTeleport(sim.agent) }
            s.logout()
            sc.cancel()
        }
    }

    @Test fun socialActionsNeedAConnection() {
        val s = ViewerSession(noHttp, CoroutineScope(Dispatchers.Default), endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        assertThrows(IllegalStateException::class.java) { s.sendFriendRequest(UUID.randomUUID()) }
        assertThrows(IllegalStateException::class.java) { s.offerTeleport(UUID.randomUUID()) }
    }
}

/**
 * Grid mute list synchronization (MuteListRequest / MuteListUpdate / UseCachedMuteList / Xfer)
 * and blocking enforcement across chat, IMs, offers, script dialogs/permissions, and sounds.
 */
class MuteListTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Loopback simulator that speaks the mute-list and Xfer packets on top of handshake traffic. */
    private class MuteSim(
        val agent: UUID = UUID.randomUUID(),
        @Volatile var muteFileText: String? = null,
        @Volatile var chunkSize: Int = 64,
        val onXferRequest: ((MuteSim, Long) -> Unit)? = null,
    ) : AutoCloseable {
        val signal = TestSignal()
        val socket = java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val muteRequests = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val xferRequests = java.util.concurrent.CopyOnWriteArrayList<Triple<Long, String, Int>>()
        val xferConfirms = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Long>>()
        val updatesReceived = java.util.concurrent.CopyOnWriteArrayList<MuteEntry>()
        val removalsReceived = java.util.concurrent.CopyOnWriteArrayList<Pair<UUID, String>>()

        @Volatile var useCachedSent = 0

        @Volatile private var running = true

        @Volatile private var client: java.net.SocketAddress? = null
        private var seq = 0

        private val thread = Thread {
            val buf = ByteArray(2048)
            while (running) {
                val dp = java.net.DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                val from = dp.socketAddress
                client = from
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter().uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(10f, 20f, 30f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1001L * 256L)).u32(0).u16(0).toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter().u32(0).u8(13).str1("MuteVille").uuid(UUID.randomUUID())
                                    .bool(false).f32(20f).f32(1f).uuid(UUID.randomUUID())
                                    .also { w ->
                                        repeat(4) { w.uuid(UUID(0, 0)) }
                                        repeat(4) { w.uuid(UUID(9, it.toLong())) }
                                        repeat(4) { w.f32(10f + it) }
                                        repeat(4) { w.f32(40f) }
                                    }.toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.MuteListRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        val crc = r.u32()
                        muteRequests += crc
                        val file = muteFileText
                        if (file != null) {
                            val bytes = file.toByteArray(Charsets.UTF_8)
                            val expectedCrc = MuteListCodec.crc32(bytes)
                            if (bytes.isEmpty()) {
                                send(
                                    Outgoing(
                                        Msg.GenericMessage,
                                        WireWriter().uuid(agent).uuid(UUID(0, 0)).uuid(UUID(0, 0))
                                            .str1("emptymutelist").uuid(UUID(0, 0)).u8(0).toByteArray(),
                                        true,
                                    ),
                                    zero = true,
                                )
                            } else if (crc != 0L && crc == expectedCrc) {
                                useCachedSent++
                                send(Messages.useCachedMuteList(agent))
                            } else {
                                send(Messages.muteListUpdate(agent, "mute_$agent.tmp"))
                            }
                        }
                    }

                    Msg.RequestXfer -> {
                        val r = WireReader(p.body)
                        val xferId = r.u64()
                        val filename = r.str1()
                        val filePath = r.u8()
                        xferRequests += Triple(xferId, filename, filePath)
                        val customHandler = onXferRequest
                        if (customHandler != null) {
                            customHandler(this, xferId)
                        } else {
                            val bytes = (muteFileText ?: "").toByteArray(Charsets.UTF_8)
                            val chunks = bytes.asList().chunked(chunkSize.coerceAtLeast(1)).map { it.toByteArray() }
                            val payloads = if (chunks.isEmpty()) listOf(ByteArray(0)) else chunks
                            payloads.forEachIndexed { idx, part ->
                                send(
                                    Messages.sendXferPacket(
                                        xferId = xferId,
                                        packetNum = idx,
                                        payload = part,
                                        isLast = idx == payloads.lastIndex,
                                        totalSizePrefix = if (idx == 0) bytes.size else null,
                                    ),
                                )
                            }
                        }
                    }

                    Msg.ConfirmXferPacket -> {
                        val r = WireReader(p.body)
                        xferConfirms += r.u64() to r.u32()
                    }

                    Msg.UpdateMuteListEntry -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val muteId = r.uuid()
                        val muteName = r.str1()
                        val type = MuteType.fromCode(r.s32())
                        val flags = r.u32()
                        updatesReceived += MuteEntry(id = muteId, name = muteName, type = type, flags = flags)
                    }

                    Msg.RemoveMuteListEntry -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        removalsReceived += r.uuid() to r.str1()
                    }

                    Msg.LogoutRequest -> {
                        send(Outgoing(Msg.LogoutReply, WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(), true))
                    }
                }
                signal.signal()
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun login() = LoginResult(
            agentId = agent.toString(),
            sessionId = UUID.randomUUID().toString(),
            secureSessionId = "",
            circuitCode = 99,
            simIp = "127.0.0.1",
            simPort = socket.localPort,
            seedCapability = "",
            firstName = "Test",
            lastName = "Resident",
            regionX = 256000,
            regionY = 256256,
            message = "",
            buddies = emptyList(),
            inventoryRootId = null,
            mfaHash = null,
            raw = emptyMap(),
        )

        fun inject(m: Outgoing, zero: Boolean = false) = send(m, zero)

        private fun send(m: Outgoing, zero: Boolean = false) {
            val c = client ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val b = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            socket.send(java.net.DatagramPacket(b, b.size, c))
        }

        override fun close() {
            running = false
            socket.close()
        }
    }

    @Test fun muteWireIdsAndCodecsMatchMessageTemplate() {
        // Pin literal wire IDs from message_template.msg so wrong constants cannot pass self-consistent tests.
        assertEquals(0xFFFF0105L.toInt(), Msg.GenericMessage)
        assertEquals(0xFFFF0106L.toInt(), Msg.MuteListRequest)
        assertEquals(0xFFFF0107L.toInt(), Msg.UpdateMuteListEntry)
        assertEquals(0xFFFF0108L.toInt(), Msg.RemoveMuteListEntry)
        assertEquals(0xFFFF013EL.toInt(), Msg.MuteListUpdate)
        assertEquals(0xFFFF013FL.toInt(), Msg.UseCachedMuteList)
        assertEquals(0xFFFF009CL.toInt(), Msg.RequestXfer)
        assertEquals(0xFFFF009DL.toInt(), Msg.AbortXfer)
        assertEquals(18, Msg.SendXferPacket)
        assertEquals(19, Msg.ConfirmXferPacket)

        val agent = UUID.randomUUID()
        val session = UUID.randomUUID()
        val target = UUID.randomUUID()

        val req = Messages.muteListRequest(agent, session, 0xDEADBEEFL)
        assertEquals(0xFFFF0106L.toInt(), req.id)
        WireReader(req.body).let { r ->
            assertEquals(agent, r.uuid())
            assertEquals(session, r.uuid())
            assertEquals(0xDEADBEEFL, r.u32())
            assertEquals(0, r.remaining)
        }

        val upd = Messages.updateMuteListEntry(agent, session, target, "Noisy Horn", MuteType.OBJECT.code, MuteFlags.TEXT_CHAT)
        assertEquals(0xFFFF0107L.toInt(), upd.id)
        WireReader(upd.body).let { r ->
            assertEquals(agent, r.uuid())
            assertEquals(session, r.uuid())
            assertEquals(target, r.uuid())
            assertEquals("Noisy Horn", r.str1())
            assertEquals(2, r.s32())
            assertEquals(MuteFlags.TEXT_CHAT, r.u32())
            assertEquals(0, r.remaining)
        }

        val rem = Messages.removeMuteListEntry(agent, session, target, "Noisy Horn")
        assertEquals(0xFFFF0108L.toInt(), rem.id)
        WireReader(rem.body).let { r ->
            assertEquals(agent, r.uuid())
            assertEquals(session, r.uuid())
            assertEquals(target, r.uuid())
            assertEquals("Noisy Horn", r.str1())
            assertEquals(0, r.remaining)
        }

        val mlu = Messages.muteListUpdate(agent, "mute_test.tmp")
        val parsedMlu = Messages.parse(0xFFFF013EL.toInt(), mlu.body) as Incoming.MuteListUpdate
        assertEquals(agent, parsedMlu.agentId)
        assertEquals("mute_test.tmp", parsedMlu.filename)

        val cached = Messages.useCachedMuteList(agent)
        val parsedCached = Messages.parse(0xFFFF013FL.toInt(), cached.body) as Incoming.UseCachedMuteList
        assertEquals(agent, parsedCached.agentId)

        val xferReq = Messages.requestXfer(42L, "mute_test.tmp")
        assertEquals(0xFFFF009CL.toInt(), xferReq.id)
        WireReader(xferReq.body).let { r ->
            assertEquals(42L, r.u64())
            assertEquals("mute_test.tmp", r.str1())
            assertEquals(Messages.XFER_FILE_PATH_CACHE, r.u8())
            assertTrue(r.bool()) // DeleteOnCompletion
            assertFalse(r.bool()) // UseBigPackets
            assertEquals(UUID(0, 0), r.uuid())
            assertEquals(-1, r.s16())
            assertEquals(0, r.remaining)
        }

        val xferPkt = Messages.sendXferPacket(42L, 3, payload = byteArrayOf(1, 2, 3, 4), isLast = true)
        assertEquals(18, xferPkt.id)
        val parsedXfer = Messages.parse(18, xferPkt.body) as Incoming.SendXferPacket
        assertEquals(42L, parsedXfer.xferId)
        assertEquals(3, parsedXfer.packetNum)
        assertTrue(parsedXfer.isLastPacket)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), parsedXfer.data)

        val ack = Messages.confirmXferPacket(42L, 3L)
        assertEquals(19, ack.id)
        WireReader(ack.body).let { r ->
            assertEquals(42L, r.u64())
            assertEquals(3L, r.u32())
            assertEquals(0, r.remaining)
        }

        val abort = Messages.abortXfer(42L, -1)
        val parsedAbort = Messages.parse(0xFFFF009DL.toInt(), abort.body) as Incoming.AbortXfer
        assertEquals(42L, parsedAbort.xferId)
        assertEquals(-1, parsedAbort.result)
    }

    @Test fun muteXferFileParsingFormattingAndInvertedFlags() {
        val griefer = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val loudBox = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val partial = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val raw = buildString {
            append("1 $griefer Griefer Resident|0\n")
            append("2 $loudBox Loud Horn With Spaces|0\n")
            append("0 00000000-0000-0000-0000-000000000000 Spam ShoutBox|0\n")
            // Inverted bitmask (llmutelist.cpp): setting OBJECT_SOUNDS (0x8) ALLOWS sounds while muting chat/voice/particles.
            append("2 $partial Chime Clock|${MuteFlags.OBJECT_SOUNDS}\n")
        }

        val parsed = MuteListCodec.parse(raw)
        assertEquals(4, parsed.size)
        assertEquals(MuteEntry(griefer, "Griefer Resident", MuteType.AGENT, 0L), parsed[0])
        assertEquals(MuteEntry(loudBox, "Loud Horn With Spaces", MuteType.OBJECT, 0L), parsed[1])
        assertEquals(MuteEntry(UUID(0, 0), "Spam ShoutBox", MuteType.BY_NAME, 0L), parsed[2])
        assertEquals(MuteEntry(partial, "Chime Clock", MuteType.OBJECT, MuteFlags.OBJECT_SOUNDS), parsed[3])

        // Verify inverted flag semantics: flags == 0 blocks everything; flag bit == 1 exempts that property.
        assertTrue(parsed[0].blocksProperty(MuteFlags.TEXT_CHAT))
        assertTrue(parsed[0].blocksProperty(MuteFlags.OBJECT_SOUNDS))
        assertTrue(parsed[3].blocksProperty(MuteFlags.TEXT_CHAT))
        assertFalse(parsed[3].blocksProperty(MuteFlags.OBJECT_SOUNDS))

        val formatted = MuteListCodec.format(parsed)
        assertEquals(parsed, MuteListCodec.parse(formatted))
        assertTrue(MuteListCodec.crc32(formatted.toByteArray(Charsets.UTF_8)) != 0L)
        assertEquals(0L, MuteListCodec.crc32(ByteArray(0)))
    }

    @Test fun muteListSyncsOverMultiPacketXferAndReusesCrcWithUseCachedMuteList() = runBlocking {
        val agent = UUID.randomUUID()
        val mutedAvatar = UUID.randomUUID()
        val mutedObject = UUID.randomUUID()
        val xferText = "1 $mutedAvatar Blocked Avatar|0\n2 $mutedObject Loud Vendor|0\n"
        val expectedCrc = MuteListCodec.crc32(xferText.toByteArray(Charsets.UTF_8))
        val saveSignal = TestSignal()
        val rawCacheStore = InMemoryMuteCacheStore()
        val cacheStore = object : MuteCacheStore by rawCacheStore {
            override fun save(agentId: UUID, rawText: String, crc: Long) {
                rawCacheStore.save(agentId, rawText, crc)
                saveSignal.signal()
            }
        }

        // Session 1: empty cache -> MuteCRC = 0 -> MuteListUpdate -> multi-packet Xfer download -> persisted CRC.
        MuteSim(agent = agent, muteFileText = xferText, chunkSize = 24).use { sim ->
            val sc = scope()
            val s1 = ViewerSession(noHttp, sc, muteCacheStore = cacheStore, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s1.connect(sim.login())

            sim.signal.awaitCondition(what = "MuteListRequest") { sim.muteRequests.isNotEmpty() }
            assertEquals(0L, sim.muteRequests.first())

            val entries = s1.muteList.awaitState(what = "2 synced mute entries") { it.size == 2 }
            val _ = s1.mutedIds.awaitState(what = "2 synced mutedIds") { it == setOf(mutedAvatar, mutedObject) }
            assertEquals(setOf(mutedAvatar, mutedObject), s1.mutedIds.value)
            assertEquals("Blocked Avatar", entries.first { it.id == mutedAvatar }.name)
            assertEquals("Loud Vendor", entries.first { it.id == mutedObject }.name)
            sim.signal.awaitCondition(what = "at least 2 Xfer confirms") { sim.xferConfirms.size >= 2 }
            assertTrue("Xfer should have split across multiple packets and been acked", sim.xferConfirms.size >= 2)
            assertEquals(Messages.XFER_FILE_PATH_CACHE, sim.xferRequests.single().third)

            saveSignal.awaitCondition(what = "saved mute cache") { cacheStore.load(agent) != null }
            val saved = checkNotNull(cacheStore.load(agent))
            assertEquals(expectedCrc, saved.crc)
            assertEquals(xferText, saved.rawText)

            s1.logout()
            sc.cancel()
        }

        // Session 2: reconnects with cached CRC -> simulator answers UseCachedMuteList -> saved blocks stay active without Xfer.
        MuteSim(agent = agent, muteFileText = xferText, chunkSize = 24).use { sim ->
            val sc = scope()
            val s2 = ViewerSession(noHttp, sc, muteCacheStore = cacheStore, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s2.connect(sim.login())

            sim.signal.awaitCondition(what = "cached MuteListRequest") { sim.muteRequests.isNotEmpty() }
            val sentCrc = sim.muteRequests.first()
            assertEquals(expectedCrc, sentCrc)
            sim.signal.awaitCondition(what = "UseCachedMuteList sent") { sim.useCachedSent == 1 }
            assertTrue("UseCachedMuteList must skip Xfer download", sim.xferRequests.isEmpty())
            assertEquals(setOf(mutedAvatar, mutedObject), s2.mutedIds.value)

            s2.logout()
            sc.cancel()
        }
    }

    @Test fun emptyMuteListClearsStaleCachedEntries() = runBlocking {
        val agent = UUID.randomUUID()
        val stale = UUID.randomUUID()
        val cacheStore = InMemoryMuteCacheStore()
        val staleRaw = "1 $stale Old Block|0\n"
        cacheStore.save(agent, staleRaw, MuteListCodec.crc32(staleRaw.toByteArray(Charsets.UTF_8)))

        MuteSim(agent = agent, muteFileText = "").use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, muteCacheStore = cacheStore, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(sim.login())

            val _ = s.muteList.awaitState(what = "empty mute list") { it.isEmpty() }
            val _ = s.mutedIds.awaitState(what = "empty mutedIds") { it.isEmpty() }
            assertTrue(s.mutedIds.value.isEmpty())
            assertEquals(0L, cacheStore.load(agent)?.crc ?: 0L)

            s.logout()
            sc.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun muteXferEnforcesTimeoutActiveCapAndMaxByteLimit() = runBlocking {
        val agent = UUID.randomUUID()

        // 1. Stalled mute Xfer expires after muteXferTimeoutMs and active entry count is capped.
        MuteSim(
            agent = agent,
            muteFileText = "1 ${UUID.randomUUID()} Stalled|0\n",
            onXferRequest = { _, _ ->
                // Never send packets so the transfer stalls until timeout.
            },
        ).use { sim ->
            val scheduler = TestCoroutineScheduler()
            val sc = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.muteXferTimeoutMs = 137L
            try {
                s.connect(sim.login())
                val _ = sim.signal.awaitValue(what = "initial mute xfer request") { sim.xferRequests.firstOrNull() }
                assertEquals(1, s.activeMuteXferCount())

                // Flood more MuteListUpdate packets than MAX_ACTIVE_MUTE_XFERS.
                repeat(ViewerSession.MAX_ACTIVE_MUTE_XFERS + 4) { i ->
                    sim.inject(Messages.muteListUpdate(agent, "mute_flood_$i.tmp"))
                }
                val _ = sim.signal.awaitValue(what = "flooded mute xfer requests") {
                    sim.xferRequests.takeIf { it.size >= ViewerSession.MAX_ACTIVE_MUTE_XFERS + 5 }
                }
                assertEquals(
                    "Active mute xfers must be capped at exactly ${ViewerSession.MAX_ACTIVE_MUTE_XFERS}",
                    ViewerSession.MAX_ACTIVE_MUTE_XFERS,
                    s.activeMuteXferCount(),
                )

                // UnconfinedTestDispatcher enters each timeout coroutine's delay(137L)
                // synchronously before RequestXfer is sent, so advancing virtual time by
                // muteXferTimeoutMs expires all remaining stalled xfers deterministically.
                scheduler.advanceTimeBy(137L)
                scheduler.runCurrent()
                assertEquals(
                    "Stalled mute xfers must expire when their timeout delay elapses",
                    0,
                    s.activeMuteXferCount(),
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }

        // 2. Oversized mute Xfer is rejected and removed without applying entries or confirming.
        val oversizedInjected = java.util.concurrent.atomic.AtomicBoolean(false)
        MuteSim(
            agent = agent,
            muteFileText = "1 ${UUID.randomUUID()} Oversized|0\n",
            onXferRequest = { sim, xferId ->
                if (oversizedInjected.compareAndSet(false, true)) {
                    sim.inject(
                        Messages.sendXferPacket(
                            xferId = xferId,
                            packetNum = 0,
                            payload = "1 ${UUID.randomUUID()} Bad|0\n".toByteArray(Charsets.UTF_8),
                            isLast = true,
                            totalSizePrefix = 512,
                        ),
                    )
                }
            },
        ).use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.maxMuteListXferBytes = 64
            try {
                s.connect(sim.login())
                val _ = sim.signal.awaitValue(what = "oversized packet injected") {
                    if (oversizedInjected.get()) true else null
                }
                // Packet dispatch is sequential per circuit, so a marker MuteListUpdate
                // injected after the oversized packet is handled after it: when the
                // marker's RequestXfer is observed, the oversized xfer must already
                // have been removed, leaving only the marker xfer active.
                sim.inject(Messages.muteListUpdate(agent, "mute_marker.tmp"))
                val _ = sim.signal.awaitValue(what = "marker mute xfer request") {
                    sim.xferRequests.takeIf { it.size >= 2 }
                }
                assertEquals(
                    "Oversized mute xfer must be removed, leaving only the marker xfer",
                    1,
                    s.activeMuteXferCount(),
                )
                assertTrue("Oversized mute list must not be applied", s.muteList.value.isEmpty())
                assertTrue("Oversized mute xfer packet 0 must not be confirmed", sim.xferConfirms.isEmpty())
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test fun mutedSourcesAreDroppedAcrossChatWhileSystemAlertsNeverFilter() = runBlocking {
        val mutedAvatar = UUID.randomUUID()
        val mutedObject = UUID.randomUUID()
        val unmutedObjectOfMutedOwner = UUID.randomUUID()
        val friendAvatar = UUID.randomUUID()

        MuteSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(sim.login())

            s.muteEntity(mutedAvatar, "Griefer Resident", isObject = false)
            s.muteEntity(mutedObject, "Spam Box", isObject = true)
            s.muteByName("Named Repeater")
            sim.signal.awaitCondition(what = "3 mute updates") { sim.updatesReceived.size == 3 }

            // 1) Muted resident chat (sourceType = 1) -> dropped.
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1("Griefer Resident").uuid(mutedAvatar).uuid(mutedAvatar)
                        .u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("muted avatar chat").toByteArray(),
                    true,
                ),
            )
            // 2) Muted object chat (sourceType = 2) -> dropped.
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1("Spam Box").uuid(mutedObject).uuid(friendAvatar)
                        .u8(2).u8(1).u8(1).vec3(0f, 0f, 0f).str2("muted object chat").toByteArray(),
                    true,
                ),
            )
            // 3) Object owned by muted resident (sourceType = 2, ownerId = mutedAvatar) -> dropped.
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1("Innocent Prim").uuid(unmutedObjectOfMutedOwner).uuid(mutedAvatar)
                        .u8(2).u8(1).u8(1).vec3(0f, 0f, 0f).str2("muted owner object chat").toByteArray(),
                    true,
                ),
            )
            // 4) Object muted by name (sourceType = 2) -> dropped.
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1("Named Repeater").uuid(UUID.randomUUID()).uuid(friendAvatar)
                        .u8(2).u8(1).u8(1).vec3(0f, 0f, 0f).str2("by-name muted chat").toByteArray(),
                    true,
                ),
            )
            // 5) Simulator system alert (ChatSourceType == 0) MUST NEVER be filtered, even with muted source/owner IDs!
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1("Second Life").uuid(mutedAvatar).uuid(mutedAvatar)
                        .u8(0).u8(1).u8(1).vec3(0f, 0f, 0f).str2("Region restart in 5 minutes").toByteArray(),
                    true,
                ),
            )
            // 6) Unmuted resident chat -> delivered.
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1("Friendly Neighbor").uuid(friendAvatar).uuid(friendAvatar)
                        .u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("hello there").toByteArray(),
                    true,
                ),
            )

            val _ = s.chat.awaitState(what = "unmuted hello there") { it.any { line -> line.text == "hello there" } }
            val texts = s.chat.value.map { it.text }
            assertTrue("Simulator system alerts (sourceType == 0) must never be filtered", "Region restart in 5 minutes" in texts)
            assertFalse("muted avatar chat" in texts)
            assertFalse("muted object chat" in texts)
            assertFalse("muted owner object chat" in texts)
            assertFalse("by-name muted chat" in texts)

            // Unblocking restores chat delivery and sends RemoveMuteListEntry.
            s.unmuteEntity(mutedAvatar)
            sim.signal.awaitCondition(what = "RemoveMuteListEntry") { sim.removalsReceived.any { it.first == mutedAvatar } }
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1("Griefer Resident").uuid(mutedAvatar).uuid(mutedAvatar)
                        .u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("apology message").toByteArray(),
                    true,
                ),
            )
            val _ = s.chat.awaitState(what = "apology message") { it.any { line -> line.text == "apology message" } }

            s.logout()
            sc.cancel()
        }
    }

    @Test fun mutedSourcesAreDroppedAcrossImOffersDialogsPermissionsAndObjectSounds() = runBlocking {
        val mutedAvatar = UUID.randomUUID()
        val mutedObject = UUID.randomUUID()
        val soundAllowedObject = UUID.randomUUID()
        val unmutedAvatar = UUID.randomUUID()
        val soundAsset = UUID.fromString("5a5a5a5a-0000-4000-8000-000000000099")

        val initialMuteFile = buildString {
            append("1 $mutedAvatar Griefer Resident|0\n")
            append("2 $mutedObject Loud Trap|0\n")
            // Inverted flag: OBJECT_SOUNDS set means object sounds ARE allowed while text chat is still muted.
            append("2 $soundAllowedObject Music Box|${MuteFlags.OBJECT_SOUNDS}\n")
        }

        MuteSim(muteFileText = initialMuteFile).use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val sounds = s.soundEvents.recordIn(sc)
            s.connect(sim.login())
            val _ = s.muteList.awaitState(what = "3 initial mute entries") { it.size == 3 }

            fun injectIm(from: UUID, name: String, dialog: Int, text: String) {
                sim.inject(
                    Outgoing(
                        Msg.ImprovedInstantMessage,
                        WireWriter().uuid(from).uuid(UUID(0, 0)).bool(false).uuid(sim.agent).u32(0)
                            .uuid(UUID(0, 0)).vec3(0f, 0f, 0f).u8(0).u8(dialog)
                            .uuid(UUID.randomUUID()).u32(0).str1(name).str2(text).bin2(ByteArray(0)).u32(0).toByteArray(),
                        true,
                    ),
                )
            }

            // Personal IM (0), Object IM (19), Teleport lure (22), Friendship offer (38) from muted avatar -> all dropped.
            injectIm(mutedAvatar, "Griefer Resident", 0, "spam dm")
            injectIm(mutedAvatar, "Griefer Object", 19, "spam object im")
            injectIm(mutedAvatar, "Griefer Resident", 22, "tp trap")
            injectIm(mutedAvatar, "Griefer Resident", 38, "friend spam")

            // ScriptDialog from muted object and from unmuted object owned by muted avatar -> both dropped.
            fun dialogBody(objId: UUID, objName: String, ownerId: UUID): ByteArray = WireWriter().uuid(objId).str1("Griefer").str1("Resident").str1(objName).str2("Click me")
                .s32(-99).uuid(UUID(0, 0)).u8(1).str1("OK").u8(1).uuid(ownerId).toByteArray()

            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(mutedObject, "Loud Trap", unmutedAvatar), true))
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(UUID.randomUUID(), "Owned Trap", mutedAvatar), true))

            // ScriptQuestion from muted taskId -> dropped.
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    WireWriter().uuid(mutedObject).uuid(mutedObject).str1("Loud Trap").str1("Somebody").s32(2).toByteArray(),
                    true,
                ),
            )

            // Sounds from muted object or muted owner -> dropped.
            sim.inject(
                Outgoing(
                    Msg.SoundTrigger,
                    WireWriter().uuid(soundAsset).uuid(unmutedAvatar).uuid(mutedObject).uuid(UUID(0, 0))
                        .u64(0).vec3(1f, 2f, 3f).f32(1f).toByteArray(),
                    false,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.AttachedSound,
                    WireWriter().uuid(soundAsset).uuid(UUID.randomUUID()).uuid(mutedAvatar).f32(0.8f).u8(0).toByteArray(),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.PreloadSound,
                    WireWriter().u8(1).uuid(mutedObject).uuid(unmutedAvatar).uuid(soundAsset).toByteArray(),
                    true,
                ),
            )

            // Sound from soundAllowedObject (flags = OBJECT_SOUNDS) -> allowed, followed by unmuted IM & dialog & offer as fence!
            val allowedSound = UUID.fromString("5a5a5a5a-0000-4000-8000-0000000000aa")
            sim.inject(
                Outgoing(
                    Msg.SoundTrigger,
                    WireWriter().uuid(allowedSound).uuid(unmutedAvatar).uuid(soundAllowedObject).uuid(UUID(0, 0))
                        .u64(0).vec3(4f, 5f, 6f).f32(0.5f).toByteArray(),
                    false,
                ),
            )
            injectIm(unmutedAvatar, "Friendly Pal", 0, "legit dm")
            injectIm(unmutedAvatar, "Friendly Pal", 22, "join me")
            val legitObject = UUID.randomUUID()
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(legitObject, "Welcome Mat", unmutedAvatar), true))

            val _ = s.dialogs.awaitState(what = "legit ScriptDialog") { it.any { d -> d.objectId == legitObject } }
            val _ = s.offers.awaitState(what = "legit offer") { it.any { o -> o.fromName == "Friendly Pal" } }
            val _ = s.chat.awaitState(what = "legit dm") { it.any { c -> c.kind == ChatKind.IM && c.fromId == unmutedAvatar && c.text == "legit dm" } }
            val _ = sounds.awaitState(what = "allowed SoundTrigger") {
                it.any { e -> e is app.linkpoint.core.audio.SoundEvent.Trigger && e.soundId == allowedSound }
            }

            // Verify all muted items were suppressed.
            assertFalse(s.chat.value.any { it.kind == ChatKind.IM && it.fromId == mutedAvatar })
            assertFalse(s.chat.value.any { it.text.contains("spam object im") })
            assertEquals(1, s.offers.value.size)
            assertEquals(listOf(legitObject), s.dialogs.value.map { it.objectId })
            assertTrue(s.scriptPermissions.value.isEmpty())
            assertEquals(listOf(allowedSound), sounds.value.filterIsInstance<app.linkpoint.core.audio.SoundEvent.Trigger>().map { it.soundId })
            assertTrue(sounds.value.filterIsInstance<app.linkpoint.core.audio.SoundEvent.Attached>().isEmpty())
            assertTrue(sounds.value.filterIsInstance<app.linkpoint.core.audio.SoundEvent.Preload>().isEmpty())

            // Blocking an entity whose dialog/offer is already visible immediately purges them from the active queues.
            s.muteEntity(unmutedAvatar, "Friendly Pal", isObject = false)
            assertTrue(s.offers.value.isEmpty())
            assertTrue(s.dialogs.value.isEmpty())

            s.logout()
            sc.cancel()
        }
    }
}

class RadarTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    /**
     * Real OpenSim layout, captured from a live OpenSim 0.9.3 packet: two locations, "you" is index 0, and the AgentData
     * block lists an id for EVERY location including our own. (An earlier version assumed our id was left out, so the
     * radar showed us as our own neighbour and dropped the real neighbour.)
     */
    @Test fun coarseLocationsAreReadWithAgentIdsParallelToLocations() = runBlocking {
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(
                LoginResult(
                    agentId = sim.agent.toString(), sessionId = UUID.randomUUID().toString(), secureSessionId = "", circuitCode = 99,
                    simIp = "127.0.0.1", simPort = sim.socket.localPort, seedCapability = "", firstName = "Test", lastName = "Resident",
                    regionX = 256000, regionY = 256256, message = "", buddies = emptyList(), inventoryRootId = null, mfaHash = null, raw = emptyMap(),
                ),
            )
            val other = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.CoarseLocationUpdate,
                    WireWriter().u8(2).u8(0x7f).u8(0x7f).u8(6).u8(0x80).u8(0x7f).u8(7)
                        .u16(0).u16(0xFFFF).u8(2).uuid(sim.agent).uuid(other).toByteArray(),
                    false,
                ),
            )
            val near = s.nearby.awaitState(what = "non-empty radar") { it.isNotEmpty() }
            assertEquals("only the other avatar is listed, never ourselves", listOf(other), near.map { it.id })
            assertEquals(128, near[0].x)
            assertEquals(28, near[0].z)
            // A later update where the neighbour left leaves an empty radar rather than a stale entry.
            sim.inject(Outgoing(Msg.CoarseLocationUpdate, WireWriter().u8(1).u8(0x7f).u8(0x7f).u8(6).u16(0).u16(0xFFFF).u8(1).uuid(sim.agent).toByteArray(), false))
            val _ = s.nearby.awaitState(what = "empty radar") { it.isEmpty() }
            s.logout()
            sc.cancel()
        }
    }

    @Test fun lumiyaSocialAndNavigationWireCodecsMatchMessageTemplate() {
        val agent = UUID.randomUUID()
        val session = UUID.randomUUID()
        val friendId = UUID.randomUUID()

        // TerminateFriendship (Low 300 -> 0xFFFF012C)
        assertEquals(0xFFFF012CL.toInt(), Msg.TerminateFriendship)
        val term = Messages.terminateFriendship(agent, session, friendId)
        assertEquals(Msg.TerminateFriendship, term.id)
        val parsedTerm = Messages.parse(Msg.TerminateFriendship, term.body) as Incoming.TerminateFriendship
        assertEquals(agent, parsedTerm.agentId)
        assertEquals(friendId, parsedTerm.exFriendId)

        // GrantUserRights (Low 320 -> 0xFFFF0140)
        assertEquals(0xFFFF0140L.toInt(), Msg.GrantUserRights)
        val rightsBits = FriendRights.ONLINE or FriendRights.MAP or FriendRights.MODIFY
        val grant = Messages.grantUserRights(agent, session, friendId, rightsBits)
        assertEquals(Msg.GrantUserRights, grant.id)
        WireReader(grant.body).let { r ->
            assertEquals(agent, r.uuid())
            assertEquals(session, r.uuid())
            assertEquals(1, r.u8())
            assertEquals(friendId, r.uuid())
            assertEquals(rightsBits, r.s32())
            assertEquals(0, r.remaining)
        }

        // ChangeUserRights (Low 321 -> 0xFFFF0141)
        assertEquals(0xFFFF0141L.toInt(), Msg.ChangeUserRights)
        val changeBody = WireWriter().uuid(agent).u8(1).uuid(friendId).s32(FriendRights.ONLINE or FriendRights.MAP).toByteArray()
        val parsedChange = Messages.parse(Msg.ChangeUserRights, changeBody) as Incoming.ChangeUserRights
        assertEquals(agent, parsedChange.agentId)
        assertEquals(listOf(friendId to (FriendRights.ONLINE or FriendRights.MAP)), parsedChange.rights)

        // SetStartLocationRequest (Low 324 -> 0xFFFF0144)
        assertEquals(0xFFFF0144L.toInt(), Msg.SetStartLocationRequest)
        val setHome = Messages.setStartLocationRequest(
            agentId = agent,
            sessionId = session,
            simName = "Ahern",
            position = app.linkpoint.core.scene.Vec3(100f, 110f, 25f),
            lookAt = app.linkpoint.core.scene.Vec3(1f, 0f, 0f),
            locationId = 1L,
        )
        assertEquals(Msg.SetStartLocationRequest, setHome.id)
        WireReader(setHome.body).let { r ->
            assertEquals(agent, r.uuid())
            assertEquals(session, r.uuid())
            assertEquals("Ahern", r.str1())
            assertEquals(1L, r.u32())
            assertEquals(100f, r.f32(), 0.01f)
            assertEquals(110f, r.f32(), 0.01f)
            assertEquals(25f, r.f32(), 0.01f)
            assertEquals(1f, r.f32(), 0.01f)
            assertEquals(0f, r.f32(), 0.01f)
            assertEquals(0f, r.f32(), 0.01f)
            assertEquals(0, r.remaining)
        }

        // CreateInventoryItem (Low 305 -> 0xFFFF0131)
        assertEquals(0xFFFF0131L.toInt(), Msg.CreateInventoryItem)
        val folderId = UUID.randomUUID()
        val txId = UUID.randomUUID()
        val createLm = Messages.createInventoryItem(
            agentId = agent,
            sessionId = session,
            folderId = folderId,
            transactionId = txId,
            callbackId = 7L,
            nextOwnerMask = 0x0008E000L,
            assetType = 3,
            invType = 3,
            wearableType = 0,
            name = "Ahern (128, 128, 25)",
            description = "Landmark",
        )
        assertEquals(Msg.CreateInventoryItem, createLm.id)
        WireReader(createLm.body).let { r ->
            assertEquals(agent, r.uuid())
            assertEquals(session, r.uuid())
            assertEquals(7L, r.u32())
            assertEquals(folderId, r.uuid())
            assertEquals(txId, r.uuid())
            assertEquals(0x0008E000L, r.u32())
            assertEquals(3, r.u8())
            assertEquals(3, r.u8())
            assertEquals(0, r.u8())
            assertEquals("Ahern (128, 128, 25)", r.str1())
            assertEquals("Landmark", r.str1())
            assertEquals(0, r.remaining)
        }
    }

    @Test fun radarTeleportToAvatarTeleportHistoryAndAutoPilotWorkEndToEnd() = runBlocking {
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 99,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "",
                    firstName = "Test",
                    lastName = "Resident",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )

            val _ = s.region.awaitState(what = "region handle") { it != null && it.handle != 0L }
            val other = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.CoarseLocationUpdate,
                    WireWriter().u8(2).u8(100).u8(100).u8(6).u8(140).u8(150).u8(8)
                        .u16(0).u16(0xFFFF).u8(2).uuid(sim.agent).uuid(other).toByteArray(),
                    false,
                ),
            )
            val _ = s.nearby.awaitState(what = "nearby other avatar") { it.any { a -> a.id == other } }

            // 1. Teleport to nearby avatar on radar moves near (140, 150, 32) and records teleport history
            s.teleportToAvatar(other)
            assertTrue(s.teleportHistory.value.canGoBack)
            assertFalse(s.teleportHistory.value.canGoForward)
            assertTrue(s.teleportHistory.value.recentLocations.isNotEmpty())

            // 2. Teleport Back returns to previous spot and enables Teleport Forward
            assertTrue(s.teleportBack())
            assertFalse(s.teleportHistory.value.canGoBack)
            assertTrue(s.teleportHistory.value.canGoForward)

            // 3. Teleport Forward re-applies forward destination
            assertTrue(s.teleportForward())
            assertTrue(s.teleportHistory.value.canGoBack)

            // 3b. Direct teleport via recent history entry
            val recentEntry = s.teleportHistory.value.recentLocations.first()
            assertTrue(s.teleportToHistoryEntry(recentEntry))

            // 4. Follow avatar & Auto-Pilot walk-to state transitions
            s.startFollowAvatar(other, "Neighbor Resident")
            assertTrue(s.autoPilot.value is AutoPilotState.Following)
            s.startAutoPilotTo(180f, 190f, 30f, "Plaza")
            assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
            s.stopAutoPilot("Stopped")
            assertEquals(AutoPilotState.Idle, s.autoPilot.value)

            // 5. Request Teleport sends IM dialog 26; incoming dialog 26 surfaces PendingOffer.TeleportRequest
            s.requestTeleport(other, "Can I join you?")
            val sentReq = sim.awaitState(what = "TELEPORT_REQUEST IM") { sim.imsSent.firstOrNull { it.first == ImDialog.TELEPORT_REQUEST } }
            assertEquals(other, sentReq.second)

            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    WireWriter().uuid(other).uuid(UUID(0, 0)).bool(false).uuid(sim.agent).u32(0)
                        .uuid(UUID(0, 0)).vec3(0f, 0f, 0f).u8(0).u8(ImDialog.TELEPORT_REQUEST)
                        .uuid(UUID.randomUUID()).u32(0).str1("Neighbor Resident").str2("Please teleport me").bin2(ByteArray(0)).u32(0).toByteArray(),
                    true,
                ),
            )
            val offer = s.offers.awaitStateValue(what = "TeleportRequest offer") { it.filterIsInstance<PendingOffer.TeleportRequest>().firstOrNull() }
            assertEquals(other, offer.fromId)
            s.acceptOffer(offer)
            val lureSent = sim.awaitState(what = "lure offer sent") { sim.lureOffers.firstOrNull { it.first == other } }
            assertEquals(other, lureSent.first)

            s.logout()
            sc.cancel()
        }
    }
}

/**
 * Offline IM retrieval via the `ReadOfflineMsgs` capability with UDP `RetrieveInstantMessages` (Low 255)
 * fallback, mute filtering, historical timestamp preservation, auto-reply suppression, deduplication,
 * and single-fetch-per-login guarding across teleports.
 */
class OfflineImTest {
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim, seed: String = "", sessionId: UUID = UUID.randomUUID()) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = sessionId.toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seed,
        firstName = "Test",
        lastName = "Resident",
        regionX = sim.gridX * 256,
        regionY = sim.gridY * 256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun offlineMsgMap(
        fromAgentId: UUID,
        fromName: String,
        toAgentId: UUID,
        dialog: Int = ImDialog.MESSAGE_FROM_AGENT,
        sessionId: UUID = UUID.randomUUID(),
        message: String = "Hello while you were away",
        timestamp: Long = 1_700_000_123L,
        offline: Int = 1,
        fromGroup: Boolean = false,
        regionId: UUID = UUID.randomUUID(),
        position: List<Double> = listOf(128.5, 64.25, 25.0),
        binaryBucket: ByteArray = ByteArray(0),
    ): Map<String, Any?> = mapOf(
        "from_agent_id" to fromAgentId,
        "from_agent_name" to fromName,
        "to_agent_id" to toAgentId,
        "from_group" to fromGroup,
        "dialog" to dialog,
        "id" to sessionId,
        "message" to message,
        "offline" to offline,
        "timestamp" to timestamp.toInt(),
        "region_id" to regionId,
        "position" to position,
        "binary_bucket" to binaryBucket,
    )

    @Test fun parseReadOfflineMsgsSupportsMapWrapperAndRootArray() {
        val fromId = UUID.randomUUID()
        val toId = UUID.randomUUID()
        val regionId = UUID.randomUUID()
        val imSessionId = UUID.randomUUID()
        val bucket = byteArrayOf(6, 1, 2, 3, 4)
        val entry = offlineMsgMap(
            fromAgentId = fromId,
            fromName = "Offline Pal",
            toAgentId = toId,
            dialog = ImDialog.MESSAGE_FROM_AGENT,
            sessionId = imSessionId,
            message = "Missed you!",
            timestamp = 1_700_000_500L,
            offline = 1,
            fromGroup = false,
            regionId = regionId,
            position = listOf(10.5, 20.25, 30.0),
            binaryBucket = bucket,
        )

        val wrappedXml = Llsd.toXml(mapOf("msgs" to listOf(entry))).toByteArray()
        val fromMap = OfflineImParser.parseXml(wrappedXml)
        assertEquals(1, fromMap.size)
        val m1 = fromMap.single()
        assertEquals(fromId, m1.fromAgentId)
        assertEquals("Offline Pal", m1.fromName)
        assertEquals(toId, m1.toAgentId)
        assertFalse(m1.fromGroup)
        assertEquals(ImDialog.MESSAGE_FROM_AGENT, m1.dialog)
        assertEquals(imSessionId, m1.sessionId)
        assertEquals("Missed you!", m1.message)
        assertEquals(1, m1.offline)
        assertEquals(1_700_000_500L, m1.timestamp)
        assertEquals(regionId, m1.regionId)
        assertArrayEquals(floatArrayOf(10.5f, 20.25f, 30.0f), m1.position, 0.001f)
        assertArrayEquals(bucket, m1.binaryBucket)

        val rootArrayXml = Llsd.toXml(listOf(entry.filterKeys { it != "offline" })).toByteArray()
        val fromArray = OfflineImParser.parseXml(rootArrayXml)
        assertEquals(1, fromArray.size)
        assertEquals("Missed you!", fromArray.single().message)
        // Missing offline key in ReadOfflineMsgs defaults to offline = 1
        assertEquals(1, fromArray.single().offline)
    }

    @Test fun loginFetchesReadOfflineMsgsViaHttpAndRoutesImsAndOffers() = runBlocking {
        assertTrue("Caps.WANTED must request ReadOfflineMsgs", "ReadOfflineMsgs" in Caps.WANTED)
        FakeSim().use { sim ->
            val palId = UUID.randomUUID()
            val invSenderId = UUID.randomUUID()
            val groupId = UUID.randomUUID()
            val friendSenderId = UUID.randomUUID()
            val imTs = 1_700_001_000L
            val acceptHeaders = java.util.concurrent.CopyOnWriteArrayList<String?>()
            val itemUuid = UUID.randomUUID()
            val invBucket = byteArrayOf(6) + Messages.uuidBytes(itemUuid)
            val offlineXml = Llsd.toXml(
                mapOf(
                    "msgs" to listOf(
                        offlineMsgMap(
                            fromAgentId = palId,
                            fromName = "Offline Friend",
                            toAgentId = sim.agent,
                            dialog = ImDialog.MESSAGE_FROM_AGENT,
                            message = "See you tomorrow",
                            timestamp = imTs,
                        ),
                        offlineMsgMap(
                            fromAgentId = invSenderId,
                            fromName = "Gift Giver",
                            toAgentId = sim.agent,
                            dialog = ImDialog.INVENTORY_OFFERED,
                            message = "Cool Hat",
                            timestamp = imTs + 10,
                            binaryBucket = invBucket,
                        ),
                        offlineMsgMap(
                            fromAgentId = groupId,
                            fromName = "Group Officer",
                            toAgentId = sim.agent,
                            dialog = ImDialog.GROUP_INVITATION,
                            message = "Join Builders Guild",
                            timestamp = imTs + 20,
                        ),
                        offlineMsgMap(
                            fromAgentId = friendSenderId,
                            fromName = "New Pal",
                            toAgentId = sim.agent,
                            dialog = ImDialog.FRIENDSHIP_OFFERED,
                            message = "Let's be friends",
                            timestamp = imTs + 30,
                        ),
                    ),
                ),
            ).toByteArray()

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                    if (url == "http://caps.test/read-offline") {
                        acceptHeaders += headers["Accept"]
                        return HttpResponse(200, offlineXml)
                    }
                    return HttpResponse(404, ByteArray(0))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://caps.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("ReadOfflineMsgs" to "http://caps.test/read-offline")).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = scope()
            val s = ViewerSession(http, sc, clock = { 1_800_000_000_000L }, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seed = "http://caps.test/seed"))

            val imEntry = s.chat.awaitStateValue(what = "offline IM") {
                it.firstOrNull { c -> c.kind == ChatKind.IM && c.fromId == palId && c.text == "See you tomorrow" }
            }
            assertEquals("Offline IM should preserve historical timestamp", imTs * 1000L, imEntry.timestampMs)
            assertEquals(listOf("application/llsd+xml"), acceptHeaders.toList())

            val _ = s.offers.awaitState(what = "offline InventoryOffer") { it.filterIsInstance<PendingOffer.InventoryOffer>().any { o -> o.fromId == invSenderId } }
            val _ = s.offers.awaitState(what = "offline GroupInvitation") { it.filterIsInstance<PendingOffer.GroupInvitation>().any { o -> o.groupId == groupId } }
            val _ = s.offers.awaitState(what = "offline Friend offer") { it.filterIsInstance<PendingOffer.Friend>().any { o -> o.fromAgentId == friendSenderId } }

            delay(150)
            assertFalse(
                "UDP RetrieveInstantMessages should not be sent when ReadOfflineMsgs succeeds",
                sim.received.contains(Msg.RetrieveInstantMessages),
            )
            s.logout()
            sc.cancel()
        }
    }

    @Test fun udpFallbackSentWhenSeedBlankOrCapAbsentOrHttpFails() = runBlocking {
        // 1. Blank seed capability
        FakeSim().use { sim ->
            val sc = scope()
            val sid = UUID.randomUUID()
            val s = ViewerSession(FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seed = "", sessionId = sid))
            val pkt = sim.awaitState(what = "RetrieveInstantMessages packet") { sim.packets.firstOrNull { it.first == Msg.RetrieveInstantMessages } }
            val r = WireReader(pkt.second)
            assertEquals(sim.agent, r.uuid())
            assertEquals(sid, r.uuid())
            s.logout()
            sc.cancel()
        }

        // 2. Seed capability fetch fails
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(FakeHttp { _, _ -> HttpResponse(500, ByteArray(0)) }, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seed = "http://caps.test/seed"))
            val _ = sim.awaitPacket(Msg.RetrieveInstantMessages)
            s.logout()
            sc.cancel()
        }

        // 3. ReadOfflineMsgs absent from seed capability response
        FakeSim().use { sim ->
            val sc = scope()
            val http = FakeHttp { url, _ ->
                if (url == "http://caps.test/seed") {
                    HttpResponse(200, Llsd.toXml(emptyMap<String, Any?>()).toByteArray())
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }
            val s = ViewerSession(http, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seed = "http://caps.test/seed"))
            val _ = sim.awaitPacket(Msg.RetrieveInstantMessages)
            s.logout()
            sc.cancel()
        }

        // 4. ReadOfflineMsgs HTTP GET returns 500
        FakeSim().use { sim ->
            val sc = scope()
            val http = FakeHttp { url, _ ->
                when (url) {
                    "http://caps.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("ReadOfflineMsgs" to "http://caps.test/read-offline")).toByteArray(),
                    )

                    "http://caps.test/read-offline" -> HttpResponse(500, ByteArray(0))

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val s = ViewerSession(http, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seed = "http://caps.test/seed"))
            val _ = sim.awaitPacket(Msg.RetrieveInstantMessages)
            s.logout()
            sc.cancel()
        }
    }

    @Test fun offlineImsRespectMuteListAndDeduplicateAcrossHttpAndUdp() = runBlocking {
        FakeSim().use { sim ->
            val mutedId = UUID.randomUUID()
            val allowedId = UUID.randomUUID()
            val imSessionId = UUID.randomUUID()
            val ts = 1_700_002_000L
            val muteStore = object : MuteCacheStore {
                override fun load(agentId: UUID) = CachedMuteList(
                    rawText = "",
                    crc = 1L,
                    entries = listOf(MuteEntry(id = mutedId, name = "Muted Spammer", type = MuteType.AGENT, flags = MuteFlags.DEFAULT)),
                )
                override fun save(agentId: UUID, rawText: String, crc: Long) {}
            }
            val offlineXml = Llsd.toXml(
                mapOf(
                    "msgs" to listOf(
                        offlineMsgMap(
                            fromAgentId = mutedId,
                            fromName = "Muted Spammer",
                            toAgentId = sim.agent,
                            message = "Blocked offline spam",
                            timestamp = ts,
                        ),
                        offlineMsgMap(
                            fromAgentId = allowedId,
                            fromName = "Good Friend",
                            toAgentId = sim.agent,
                            sessionId = imSessionId,
                            message = "Only once please",
                            timestamp = ts,
                        ),
                    ),
                ),
            ).toByteArray()

            val http = FakeHttp { url, _ ->
                when (url) {
                    "http://caps.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("ReadOfflineMsgs" to "http://caps.test/read-offline")).toByteArray(),
                    )

                    "http://caps.test/read-offline" -> HttpResponse(200, offlineXml)

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = scope()
            val s = ViewerSession(http, sc, muteCacheStore = muteStore, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seed = "http://caps.test/seed"))

            val _ = s.chat.awaitState(what = "offline IM from allowedId") { it.any { c -> c.fromId == allowedId && c.text == "Only once please" } }

            // Inject the exact same offline IM over UDP to simulate a race between HTTP and UDP paths.
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    WireWriter().uuid(allowedId).uuid(UUID(0, 0)).bool(false).uuid(sim.agent).u32(0)
                        .uuid(UUID(0, 0)).vec3(0f, 0f, 0f).u8(1).u8(ImDialog.MESSAGE_FROM_AGENT)
                        .uuid(imSessionId).u32(ts).str1("Good Friend").str2("Only once please").bin2(ByteArray(0)).u32(0)
                        .toByteArray(),
                    true,
                ),
            )
            delay(200)
            assertEquals(1, s.chat.value.count { it.fromId == allowedId && it.text == "Only once please" })
            assertTrue(s.chat.value.none { it.fromId == mutedId })
            s.logout()
            sc.cancel()
        }
    }

    @Test fun offlineImsSuppressAutoReplyAndBusyTeleportAutoDecline() = runBlocking {
        FakeSim().use { sim ->
            val palId = UUID.randomUUID()
            val lureSenderId = UUID.randomUUID()
            val livePalId = UUID.randomUUID()
            val offlineXml = Llsd.toXml(
                mapOf(
                    "msgs" to listOf(
                        offlineMsgMap(
                            fromAgentId = palId,
                            fromName = "Offline Pal",
                            toAgentId = sim.agent,
                            dialog = ImDialog.MESSAGE_FROM_AGENT,
                            message = "Historical message",
                            timestamp = 1_700_003_000L,
                        ),
                        offlineMsgMap(
                            fromAgentId = lureSenderId,
                            fromName = "Offline Lurer",
                            toAgentId = sim.agent,
                            dialog = ImDialog.LURE_USER,
                            message = "Old teleport offer",
                            timestamp = 1_700_003_010L,
                        ),
                    ),
                ),
            ).toByteArray()

            // connect() resets presence status to ONLINE (resetPresenceState), so Busy must be
            // applied after connect; gate the offline fetch so the historical IMs are still
            // routed while Busy, which is what the suppression assertions below exercise.
            val offlineGate = CompletableDeferred<Unit>()
            val http = FakeHttp { url, _ ->
                when (url) {
                    "http://caps.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("ReadOfflineMsgs" to "http://caps.test/read-offline")).toByteArray(),
                    )

                    "http://caps.test/read-offline" -> {
                        offlineGate.await()
                        HttpResponse(200, offlineXml)
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = scope()
            val s = ViewerSession(http, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seed = "http://caps.test/seed"))
            s.updatePresenceConfig(
                PresenceConfig(
                    status = PresenceStatus.BUSY,
                    busyMessage = "Currently busy",
                    busyAutoDeclineTp = true,
                ),
            )
            offlineGate.complete(Unit)

            val _ = s.chat.awaitState(what = "historical offline IM") { it.any { c -> c.fromId == palId && c.text == "Historical message" } }
            val _ = s.offers.awaitState(what = "offline Lure") { it.filterIsInstance<PendingOffer.Lure>().any { o -> o.fromAgentId == lureSenderId } }
            delay(200)
            assertTrue(
                "Offline IM must not trigger auto-reply",
                sim.imsSent.none { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == palId },
            )
            assertTrue(
                "Offline lure must not trigger Busy auto-decline",
                sim.imsSent.none { it.first == ImDialog.DENY_LURE && it.second == lureSenderId },
            )

            // Live IM while Busy still triggers auto-reply
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    WireWriter().uuid(livePalId).uuid(UUID(0, 0)).bool(false).uuid(sim.agent).u32(0)
                        .uuid(UUID(0, 0)).vec3(0f, 0f, 0f).u8(0).u8(ImDialog.MESSAGE_FROM_AGENT)
                        .uuid(UUID.randomUUID()).u32(0).str1("Live Pal").str2("Ping!").bin2(ByteArray(0)).u32(0)
                        .toByteArray(),
                    true,
                ),
            )
            val autoReply = sim.awaitState(what = "busy auto-reply") {
                sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == livePalId }
            }
            assertEquals("Currently busy", autoReply.third)
            s.logout()
            sc.cancel()
        }
    }

    @Test fun offlineMsgsFetchedOnlyOnceAcrossTeleports() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { target ->
                val fetchCount = AtomicInteger(0)
                val fetchSignal = TestSignal()
                val emptyXml = Llsd.toXml(mapOf("msgs" to emptyList<Any?>())).toByteArray()
                val http = FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            val simName = url.removePrefix("http://caps.test/").substringBefore('/')
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("ReadOfflineMsgs" to "http://caps.test/$simName/read-offline")).toByteArray(),
                            )
                        }

                        url.endsWith("/read-offline") -> {
                            fetchCount.incrementAndGet()
                            fetchSignal.signal()
                            HttpResponse(200, emptyXml)
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val sc = scope()
                val s = ViewerSession(http, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                s.connect(login(origin, seed = "http://caps.test/origin/seed"))
                fetchSignal.awaitCondition(what = "initial ReadOfflineMsgs fetch") { fetchCount.get() == 1 }

                // Teleport to a second simulator with its own seed capability
                s.onEvent(
                    SimEvent(
                        "TeleportFinish",
                        mapOf(
                            "Info" to listOf(
                                mapOf(
                                    "SimIP" to byteArrayOf(127, 0, 0, 1),
                                    "SimPort" to target.socket.localPort,
                                    "SeedCapability" to "http://caps.test/target/seed",
                                ),
                            ),
                        ),
                    ),
                )
                val _ = s.region.awaitState(what = "Destination region") { it?.name == "Destination" }
                delay(200)
                assertEquals("Teleport must not re-fetch ReadOfflineMsgs", 1, fetchCount.get())
                assertFalse(
                    "Teleport must not send UDP RetrieveInstantMessages",
                    target.received.contains(Msg.RetrieveInstantMessages),
                )

                // A fresh login after logout resets the guard and fetches again
                s.logout()
                s.connect(login(origin, seed = "http://caps.test/origin/seed"))
                fetchSignal.awaitCondition(what = "second ReadOfflineMsgs fetch after relogin") { fetchCount.get() == 2 }
                s.logout()
                sc.cancel()
            }
        }
    }
}
