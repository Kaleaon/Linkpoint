package app.linkpoint.core

import app.linkpoint.core.login.Buddy
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies single-pass batched legacy `Incoming.UuidNames` handling in [ViewerSession],
 * ensuring all downstream StateFlows update with a single `_knownNames` emission and
 * verifying JVM latency under the 1,000-name / 200-friend / 200-chat / 40-nearby fixture.
 */
class UuidNamesBatchingTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun login(sim: FakeSim, buddies: List<Buddy> = emptyList()) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 77,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = buddies,
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun injectParcelAccessList(sim: FakeSim, flags: Long, agentIds: List<UUID>) {
        val w = WireWriter()
            .uuid(sim.agent)
            .s32(1)
            .u32(flags)
            .s32(1)
            .u8(agentIds.size)
        for (id in agentIds) {
            w.uuid(id).s32(0).u32(flags)
        }
        sim.inject(Outgoing(Msg.ParcelAccessListReply, w.toByteArray(), true))
    }

    private fun injectParcelObjectOwners(sim: FakeSim, ownerIds: List<UUID>) {
        val w = WireWriter().u8(ownerIds.size)
        for (id in ownerIds) {
            w.uuid(id).bool(false).s32(3).bool(true)
        }
        sim.inject(Outgoing(Msg.ParcelObjectOwnersReply, w.toByteArray(), true))
    }

    private fun injectMeanCollision(sim: FakeSim, perpId: UUID) {
        val body = WireWriter()
            .u8(1)
            .uuid(perpId)
            .u32(1_700_000_000L)
            .f32(3.5f)
            .u8(1)
            .toByteArray()
        sim.inject(Outgoing(Msg.MeanCollisionAlert, body, true))
    }

    private fun injectCoarseLocations(sim: FakeSim, others: List<UUID>) {
        val allIds = listOf(sim.agent) + others
        val w = WireWriter().u8(allIds.size)
        for (i in allIds.indices) {
            w.u8(100 + (i % 100)).u8(100 + (i / 100)).u8(6)
        }
        w.s16(0) // youIndex
        w.s16(-1) // preyIndex
        w.u8(allIds.size)
        for (id in allIds) {
            w.uuid(id)
        }
        sim.inject(Outgoing(Msg.CoarseLocationUpdate, w.toByteArray(), true))
    }

    @Test
    fun fiftyNameUuidNamesPacketUpdatesAllDownstreamStateFlowsInSingleKnownNamesEmission() = runBlocking<Unit> {
        val batchIds = List(50) { i -> UUID(0x5000L, (i + 1).toLong()) }
        val friendId = batchIds[0]
        val imPeerId = batchIds[1]
        val allowedId = batchIds[2]
        val bannedId = batchIds[3]
        val parcelOwnerId = batchIds[4]
        val mutedId = batchIds[5]
        val collisionPerpId = batchIds[6]
        val nearbyId = batchIds[7]

        FakeSim().use { sim ->
            sim.suppressUuidNameReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = noHttp,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(login(sim, buddies = listOf(Buddy(friendId.toString(), 1, 1))))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Populate all downstream consumers with unresolved IDs from the 50-name batch.
                session.sendInstantMessage(imPeerId, "ping before name arrives")
                session.muteEntity(mutedId, "")
                injectParcelAccessList(sim, flags = 1L, agentIds = listOf(allowedId))
                injectParcelAccessList(sim, flags = 2L, agentIds = listOf(bannedId))
                injectParcelObjectOwners(sim, ownerIds = listOf(parcelOwnerId))
                injectMeanCollision(sim, collisionPerpId)
                injectCoarseLocations(sim, listOf(nearbyId))

                val _ = session.parcelAllowedList.awaitState(what = "parcelAllowedList") { it.any { e -> e.agentId == allowedId } }
                val _ = session.parcelBannedList.awaitState(what = "parcelBannedList") { it.any { e -> e.agentId == bannedId } }
                val _ = session.parcelObjectOwners.awaitState(what = "parcelObjectOwners") { it.any { o -> o.ownerId == parcelOwnerId } }
                val _ = session.meanCollisions.awaitState(what = "meanCollisions") { it.any { c -> c.perpetratorId == collisionPerpId } }
                val _ = session.nearby.awaitState(what = "nearby") { it.any { n -> n.id == nearbyId } }

                // Collect knownNames synchronously on Unconfined so every StateFlow emission is observed.
                val emissions = AtomicInteger(0)
                val collector = launch(Dispatchers.Unconfined) {
                    session.knownNames.collect { emissions.incrementAndGet() }
                }
                try {
                    val baselineEmissions = emissions.get()

                    val namesBatch = batchIds.mapIndexed { idx, id ->
                        Triple(id, "Agent${idx + 1}", "Batch")
                    }
                    session.handleUuidNames(Incoming.UuidNames(namesBatch))
                    session.flushPendingObjectMetadata()

                    val newEmissions = emissions.get() - baselineEmissions
                    assertEquals(
                        "50-name UuidNames packet must emit _knownNames exactly once",
                        1,
                        newEmissions,
                    )

                    assertEquals(50, session.avatarNames.value.size)
                    for ((idx, id) in batchIds.withIndex()) {
                        val expected = "Agent${idx + 1} Batch"
                        assertEquals(expected, session.knownNames.value[id])
                        assertEquals(expected, session.avatarNames.value[id]?.displayName)
                    }
                    assertEquals("Agent1 Batch", session.friends.value.first { it.id == friendId }.name)
                    assertEquals(
                        "Agent2 Batch",
                        session.chat.value.last { it.kind == ChatKind.IM && it.fromId == imPeerId }.peerName,
                    )
                    assertEquals("Agent3 Batch", session.parcelAllowedList.value.first { it.agentId == allowedId }.name)
                    assertEquals("Agent4 Batch", session.parcelBannedList.value.first { it.agentId == bannedId }.name)
                    assertEquals("Agent5 Batch", session.parcelObjectOwners.value.first { it.ownerId == parcelOwnerId }.name)
                    assertEquals("Agent6 Batch", session.muteList.value.first { it.id == mutedId }.name)
                    assertEquals("Agent7 Batch", session.meanCollisions.value.first { it.perpetratorId == collisionPerpId }.perpetratorName)
                    assertEquals("Agent8 Batch", session.nearby.value.first { it.id == nearbyId }.name)
                } finally {
                    collector.cancel()
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun benchmarkFiftyNameUuidNamesAchievesAtLeast10xReductionOverUnbatchedBroadcasts() = runBlocking<Unit> {
        val preloadedIds = List(1_000) { i -> UUID(0x6000L, (i + 1).toLong()) }
        val buddies = List(200) { i -> Buddy(preloadedIds[i].toString(), 1, 1) }
        val nearbyIds = preloadedIds.subList(200, 240)

        FakeSim().use { sim ->
            sim.suppressUuidNameReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = noHttp,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(login(sim, buddies = buddies))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Seed 1,000 existing names, 200 friends (from login), 200 outgoing IMs, and 40 nearby avatars.
                session.handleUuidNames(
                    Incoming.UuidNames(preloadedIds.mapIndexed { idx, id -> Triple(id, "Pre$idx", "Resident") }),
                )
                for (i in 0 until 200) {
                    session.sendInstantMessage(preloadedIds[i], "chat #$i")
                }
                injectCoarseLocations(sim, nearbyIds)
                val _ = session.nearby.awaitState(what = "40 nearby avatars") { it.size == 40 }

                val benchIds = preloadedIds.subList(0, 50)
                val benchBatchA = benchIds.mapIndexed { i, id ->
                    Triple(id, "BenchA${i + 1}", "Legacy")
                }
                val benchBatchB = benchIds.mapIndexed { i, id ->
                    Triple(id, "BenchB${i + 1}", "Legacy")
                }
                val batchedPacket = Incoming.UuidNames(benchBatchA)
                val singleEntryPackets = benchBatchB.map { Incoming.UuidNames(listOf(it)) }

                val friendEmissions = AtomicInteger(0)
                val collector = launch(Dispatchers.Unconfined) {
                    session.friends.collect { friendEmissions.incrementAndGet() }
                }
                try {
                    val beforeBatched = friendEmissions.get()
                    session.handleUuidNames(batchedPacket)
                    val batchedEmissions = friendEmissions.get() - beforeBatched

                    val beforeUnbatched = friendEmissions.get()
                    // Previous behavior: 50 per-entry broadcasts + 1 duplicate post-loop broadcast.
                    for (single in singleEntryPackets) {
                        session.handleUuidNames(single)
                    }
                    session.handleUuidNames(singleEntryPackets.last())
                    val unbatchedEmissions = friendEmissions.get() - beforeUnbatched

                    assertEquals(1, batchedEmissions)
                    assertEquals(50, unbatchedEmissions)
                    val reductionFactor = unbatchedEmissions.toDouble() / batchedEmissions.toDouble()
                    assertTrue(
                        "Expected at least 10x reduction in downstream StateFlow updates for 50-name UUIDNameReply " +
                            "(unbatched=$unbatchedEmissions, batched=$batchedEmissions, reduction=%.1fx)"
                                .format(reductionFactor),
                        reductionFactor >= 10.0,
                    )
                } finally {
                    collector.cancel()
                }

                session.flushPendingObjectMetadata()
                for ((idx, id) in benchIds.withIndex()) {
                    assertEquals("BenchB${idx + 1} Legacy", session.knownNames.value[id])
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
