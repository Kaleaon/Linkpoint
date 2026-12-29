package app.linkpoint.core

import app.linkpoint.core.login.Buddy
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.DisplayNameFormat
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies key-scoped list updates and coalesced `_knownNames` / `_avatarNames` snapshots
 * in [ViewerSession.applyAvatarNameUpdates]:
 * - Unrelated avatar name callbacks allocate zero new lists and emit zero updates on all
 *   eight downstream list StateFlows.
 * - Matching callbacks update only the affected entries with `AvatarName.format(format)`
 *   without recomputing nearby distances or re-sorting.
 * - 100 unrelated single-entry callbacks within one flush window at 2,000+ cached names
 *   emit `_knownNames` and `_avatarNames` at most once on flush.
 * - Logout / teardown cancels pending flushes and clears `avatarNamesDirty` and `knownNamesDirty`.
 */
class AvatarNameFanoutCoalescingTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun login(sim: FakeSim, buddies: List<Buddy> = emptyList()) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 88,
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

    private fun injectParcelObjectOwners(sim: FakeSim, owners: List<Pair<UUID, Boolean>>) {
        val w = WireWriter().u8(owners.size)
        for ((id, isGroupOwned) in owners) {
            w.uuid(id).bool(isGroupOwned).s32(3).bool(true)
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
    fun unrelatedCallbacksEmitZeroListUpdatesAndMatchingCallbacksPropagateExactFormattedNames() = runBlocking<Unit> {
        val friendId = UUID(0x8100L, 1L)
        val imPeerId = UUID(0x8100L, 2L)
        val allowedId = UUID(0x8100L, 3L)
        val bannedId = UUID(0x8100L, 4L)
        val parcelOwnerId = UUID(0x8100L, 5L)
        val groupOwnerId = UUID(0x8100L, 6L)
        val mutedId = UUID(0x8100L, 7L)
        val collisionPerpId = UUID(0x8100L, 8L)
        val nearbyId = UUID(0x8100L, 9L)
        val unrelatedIds = List(25) { idx -> UUID(0x8200L, (idx + 1).toLong()) }

        FakeSim().use { sim ->
            sim.suppressUuidNameReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = noHttp,
                    scope = scope,
                    objectMetadataFlushWindowMs = 5_000L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(login(sim, buddies = listOf(Buddy(friendId.toString(), 1, 1))))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.sendInstantMessage(imPeerId, "waiting for name")
                session.muteEntity(mutedId, "")
                injectParcelAccessList(sim, flags = 1L, agentIds = listOf(allowedId))
                injectParcelAccessList(sim, flags = 2L, agentIds = listOf(bannedId))
                injectParcelObjectOwners(
                    sim,
                    owners = listOf(parcelOwnerId to false, groupOwnerId to true),
                )
                injectMeanCollision(sim, collisionPerpId)
                injectCoarseLocations(sim, listOf(nearbyId))

                val _ = session.parcelAllowedList.awaitState(what = "parcelAllowedList") { it.any { e -> e.agentId == allowedId } }
                val _ = session.parcelBannedList.awaitState(what = "parcelBannedList") { it.any { e -> e.agentId == bannedId } }
                val _ = session.parcelObjectOwners.awaitState(what = "parcelObjectOwners") { it.any { o -> o.ownerId == parcelOwnerId } }
                val _ = session.meanCollisions.awaitState(what = "meanCollisions") { it.any { c -> c.perpetratorId == collisionPerpId } }
                val _ = session.nearby.awaitState(what = "nearby") { it.any { n -> n.id == nearbyId } }

                val friendsRef = session.friends.value
                val chatRef = session.chat.value
                val allowedRef = session.parcelAllowedList.value
                val bannedRef = session.parcelBannedList.value
                val ownersRef = session.parcelObjectOwners.value
                val muteRef = session.muteList.value
                val collisionsRef = session.meanCollisions.value
                val nearbyRef = session.nearby.value
                val originalNearbyDistance = nearbyRef.first { it.id == nearbyId }.distance

                val friendsEmissions = AtomicInteger(0)
                val chatEmissions = AtomicInteger(0)
                val allowedEmissions = AtomicInteger(0)
                val bannedEmissions = AtomicInteger(0)
                val ownersEmissions = AtomicInteger(0)
                val muteEmissions = AtomicInteger(0)
                val collisionsEmissions = AtomicInteger(0)
                val nearbyEmissions = AtomicInteger(0)
                val knownNamesEmissions = AtomicInteger(0)
                val avatarNamesEmissions = AtomicInteger(0)

                val collectors = listOf(
                    launch(Dispatchers.Unconfined) { session.friends.collect { friendsEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.chat.collect { chatEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.parcelAllowedList.collect { allowedEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.parcelBannedList.collect { bannedEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.parcelObjectOwners.collect { ownersEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.muteList.collect { muteEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.meanCollisions.collect { collisionsEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.nearby.collect { nearbyEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.knownNames.collect { knownNamesEmissions.incrementAndGet() } },
                    launch(Dispatchers.Unconfined) { session.avatarNames.collect { avatarNamesEmissions.incrementAndGet() } },
                )
                try {
                    val baseFriends = friendsEmissions.get()
                    val baseChat = chatEmissions.get()
                    val baseAllowed = allowedEmissions.get()
                    val baseBanned = bannedEmissions.get()
                    val baseOwners = ownersEmissions.get()
                    val baseMute = muteEmissions.get()
                    val baseCollisions = collisionsEmissions.get()
                    val baseNearby = nearbyEmissions.get()
                    val baseKnown = knownNamesEmissions.get()
                    val baseAvatar = avatarNamesEmissions.get()

                    // Deliver 25 unrelated single-entry callbacks.
                    for ((idx, id) in unrelatedIds.withIndex()) {
                        session.handleUuidNames(Incoming.UuidNames(listOf(Triple(id, "Stranger$idx", "Owner"))))
                    }

                    // Zero list allocations (exact same reference) and zero emissions across all eight lists.
                    assertSame("Unrelated updates must not allocate _friends", friendsRef, session.friends.value)
                    assertSame("Unrelated updates must not allocate _chat", chatRef, session.chat.value)
                    assertSame("Unrelated updates must not allocate _parcelAllowedList", allowedRef, session.parcelAllowedList.value)
                    assertSame("Unrelated updates must not allocate _parcelBannedList", bannedRef, session.parcelBannedList.value)
                    assertSame("Unrelated updates must not allocate _parcelObjectOwners", ownersRef, session.parcelObjectOwners.value)
                    assertSame("Unrelated updates must not allocate _muteList", muteRef, session.muteList.value)
                    assertSame("Unrelated updates must not allocate _meanCollisions", collisionsRef, session.meanCollisions.value)
                    assertSame("Unrelated updates must not allocate _nearby", nearbyRef, session.nearby.value)

                    assertEquals(0, friendsEmissions.get() - baseFriends)
                    assertEquals(0, chatEmissions.get() - baseChat)
                    assertEquals(0, allowedEmissions.get() - baseAllowed)
                    assertEquals(0, bannedEmissions.get() - baseBanned)
                    assertEquals(0, ownersEmissions.get() - baseOwners)
                    assertEquals(0, muteEmissions.get() - baseMute)
                    assertEquals(0, collisionsEmissions.get() - baseCollisions)
                    assertEquals(0, nearbyEmissions.get() - baseNearby)

                    // Map snapshots stay coalesced until flush, while knownName() is immediate.
                    assertEquals("Stranger0 Owner", session.knownName(unrelatedIds.first()))
                    assertEquals(0, knownNamesEmissions.get() - baseKnown)
                    assertEquals(0, avatarNamesEmissions.get() - baseAvatar)

                    // Now deliver matching updates for all eight lists plus the group-owned parcel owner ID.
                    val format = session.displayNameFormat.value
                    val matchingPairs = listOf(
                        Triple(friendId, "Alice", "Friend"),
                        Triple(imPeerId, "Bob", "Peer"),
                        Triple(allowedId, "Carol", "Allowed"),
                        Triple(bannedId, "Dan", "Banned"),
                        Triple(parcelOwnerId, "Eve", "Owner"),
                        Triple(groupOwnerId, "ShouldNot", "OverwriteGroup"),
                        Triple(mutedId, "Frank", "Muted"),
                        Triple(collisionPerpId, "Grace", "Bumper"),
                        Triple(nearbyId, "Heidi", "Nearby"),
                    )
                    session.handleUuidNames(Incoming.UuidNames(matchingPairs))

                    fun expectedFormatted(id: UUID, first: String, last: String): String = AvatarName.fromLegacy(id, first, last, Long.MAX_VALUE).format(format)

                    assertEquals(expectedFormatted(friendId, "Alice", "Friend"), session.friends.value.first { it.id == friendId }.name)
                    assertEquals(
                        expectedFormatted(imPeerId, "Bob", "Peer"),
                        session.chat.value.last { it.kind == ChatKind.IM && it.fromId == imPeerId }.peerName,
                    )
                    assertEquals(expectedFormatted(allowedId, "Carol", "Allowed"), session.parcelAllowedList.value.first { it.agentId == allowedId }.name)
                    assertEquals(expectedFormatted(bannedId, "Dan", "Banned"), session.parcelBannedList.value.first { it.agentId == bannedId }.name)
                    assertEquals(expectedFormatted(parcelOwnerId, "Eve", "Owner"), session.parcelObjectOwners.value.first { it.ownerId == parcelOwnerId }.name)
                    assertFalse(
                        "Group-owned parcel object owner must not be overwritten by avatar name updates",
                        session.parcelObjectOwners.value.first { it.ownerId == groupOwnerId }.name == "ShouldNot OverwriteGroup",
                    )
                    assertEquals(expectedFormatted(mutedId, "Frank", "Muted"), session.muteList.value.first { it.id == mutedId }.name)
                    assertEquals(
                        expectedFormatted(collisionPerpId, "Grace", "Bumper"),
                        session.meanCollisions.value.first { it.perpetratorId == collisionPerpId }.perpetratorName,
                    )
                    val updatedNearby = session.nearby.value.first { it.id == nearbyId }
                    assertEquals(expectedFormatted(nearbyId, "Heidi", "Nearby"), updatedNearby.name)
                    assertEquals(originalNearbyDistance, updatedNearby.distance)

                    // Single coalesced flush publishes both _knownNames and _avatarNames once.
                    session.flushPendingObjectMetadata()
                    assertEquals(1, knownNamesEmissions.get() - baseKnown)
                    assertEquals(1, avatarNamesEmissions.get() - baseAvatar)

                    // Display-name format rebuild flushes immediately and clears dirty flags.
                    session.setDisplayNameFormat(DisplayNameFormat.LEGACY_ONLY)
                    val afterRebuildKnown = knownNamesEmissions.get()
                    val afterRebuildAvatar = avatarNamesEmissions.get()
                    session.flushPendingObjectMetadata()
                    assertEquals(0, knownNamesEmissions.get() - afterRebuildKnown)
                    assertEquals(0, avatarNamesEmissions.get() - afterRebuildAvatar)
                } finally {
                    collectors.forEach { it.cancel() }
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun hundredUnrelatedCallbacksAt2000CachedNamesCoalesceToSingleMapSnapshotEmission() = runBlocking<Unit> {
        val preloaded = List(2_000) { i ->
            Triple(UUID(0x8300L, (i + 1).toLong()), "Pre$i", "Resident")
        }
        val unrelated = List(100) { i ->
            Triple(UUID(0x8400L, (i + 1).toLong()), "Owner$i", "Callback")
        }

        FakeSim().use { sim ->
            sim.suppressUuidNameReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = noHttp,
                    scope = scope,
                    objectMetadataFlushWindowMs = 5_000L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(login(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.handleUuidNames(Incoming.UuidNames(preloaded))
                session.flushPendingObjectMetadata()
                assertEquals(2_000, session.avatarNames.value.size)

                val knownEmissions = AtomicInteger(0)
                val avatarEmissions = AtomicInteger(0)
                val knownCollector = launch(Dispatchers.Unconfined) {
                    session.knownNames.collect { knownEmissions.incrementAndGet() }
                }
                val avatarCollector = launch(Dispatchers.Unconfined) {
                    session.avatarNames.collect { avatarEmissions.incrementAndGet() }
                }
                try {
                    val baseKnown = knownEmissions.get()
                    val baseAvatar = avatarEmissions.get()

                    for (entry in unrelated) {
                        session.handleUuidNames(Incoming.UuidNames(listOf(entry)))
                    }

                    assertEquals(
                        "100 callbacks within one flush window must not emit _knownNames before flush",
                        0,
                        knownEmissions.get() - baseKnown,
                    )
                    assertEquals(
                        "100 callbacks within one flush window must not emit _avatarNames before flush",
                        0,
                        avatarEmissions.get() - baseAvatar,
                    )

                    session.flushPendingObjectMetadata()

                    assertEquals(
                        "100 callbacks within one flush window must emit _knownNames exactly once on flush",
                        1,
                        knownEmissions.get() - baseKnown,
                    )
                    assertEquals(
                        "100 callbacks within one flush window must emit _avatarNames exactly once on flush",
                        1,
                        avatarEmissions.get() - baseAvatar,
                    )
                    assertEquals(2_100, session.avatarNames.value.size)
                    assertEquals("Owner99 Callback", session.knownNames.value[unrelated.last().first])
                } finally {
                    knownCollector.cancel()
                    avatarCollector.cancel()
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun logoutCancelsPendingAvatarNameFlushAndPreventsStaleSnapshotLeak() = runBlocking<Unit> {
        FakeSim().use { sim ->
            sim.suppressUuidNameReply = true
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = noHttp,
                    scope = scope,
                    objectMetadataFlushWindowMs = 150L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(login(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val pendingId = UUID(0x8500L, 1L)
                session.handleUuidNames(Incoming.UuidNames(listOf(Triple(pendingId, "Pending", "Avatar"))))
                assertEquals("Pending Avatar", session.knownName(pendingId))
                assertTrue(session.avatarNames.value.isEmpty())

                session.logout()
                assertEquals(ConnectionState.DISCONNECTED, session.state.value)
                assertTrue(session.knownNames.value.isEmpty())
                assertTrue(session.avatarNames.value.isEmpty())

                // Wait past the 150 ms flush window and verify no stale snapshot repopulates after teardown.
                delay(250L)
                assertTrue("Stale flush must not repopulate knownNames after teardown", session.knownNames.value.isEmpty())
                assertTrue("Stale flush must not repopulate avatarNames after teardown", session.avatarNames.value.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun hundredUnrelatedCallbacksAt2000And4096NamesAvoidFullMapCloningAllocations() = runBlocking<Unit> {
        val threadMx = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        for (cachedCount in listOf(2_000, 4_096)) {
            val preloadedIds = List(cachedCount) { i -> UUID(0x8600L + cachedCount, (i + 1).toLong()) }
            val buddies = List(200) { i -> Buddy(preloadedIds[i].toString(), 1, 1) }
            val nearbyIds = preloadedIds.subList(200, 240)
            val callbackPackets = List(100) { i ->
                Incoming.UuidNames(listOf(Triple(UUID(0x8700L + cachedCount, (i + 1).toLong()), "Unrel$i", "Owner")))
            }

            FakeSim().use { sim ->
                sim.suppressUuidNameReply = true
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val session = ViewerSession(
                        http = noHttp,
                        scope = scope,
                        objectMetadataFlushWindowMs = 5_000L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                    session.connect(login(sim, buddies = buddies))
                    assertEquals(ConnectionState.CONNECTED, session.state.value)

                    session.handleUuidNames(
                        Incoming.UuidNames(preloadedIds.mapIndexed { idx, id -> Triple(id, "Pre$idx", "Resident") }),
                    )
                    session.flushPendingObjectMetadata()
                    for (i in 0 until 200) {
                        session.sendInstantMessage(preloadedIds[i], "msg #$i")
                    }
                    injectCoarseLocations(sim, nearbyIds)
                    val _ = session.nearby.awaitState(what = "40 nearby avatars") { it.size == 40 }

                    // Warmup JIT
                    for (pkt in callbackPackets) {
                        session.handleUuidNames(pkt)
                    }
                    session.flushPendingObjectMetadata()

                    val tid = Thread.currentThread().threadId()
                    val startAlloc = threadMx.getThreadAllocatedBytes(tid)
                    val startNs = System.nanoTime()
                    for (pkt in callbackPackets) {
                        session.handleUuidNames(pkt)
                    }
                    session.flushPendingObjectMetadata()
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                    val allocatedBytes = threadMx.getThreadAllocatedBytes(tid) - startAlloc

                    println(
                        "AvatarName fanout ($cachedCount cached names, 100 unrelated callbacks + 1 flush): " +
                            "%.3f ms, %.1f KiB (%.2f MiB)".format(
                                elapsedMs,
                                allocatedBytes / 1024.0,
                                allocatedBytes / (1024.0 * 1024.0),
                            ),
                    )
                    // Unconditional full-map cloning allocates 26.99 MiB (2,000 names) to 71.51 MiB (4,096 names).
                    // Key-scoped updates with coalesced snapshot flush must stay well under 2 MiB (>13x-35x safety margin;
                    // typically < 0.7 MiB -> >80x reduction).
                    val maxAllowedBytes = 2L * 1024L * 1024L
                    assertTrue(
                        "Expected < 2 MiB allocated for 100 unrelated callbacks at $cachedCount cached names, " +
                            "but allocated %.2f MiB".format(allocatedBytes / (1024.0 * 1024.0)),
                        allocatedBytes < maxAllowedBytes,
                    )

                    session.logout()
                } finally {
                    scope.cancel()
                }
            }
        }
    }
}
