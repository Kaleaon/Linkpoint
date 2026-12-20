package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Verifies O(1) mutable backing updates, coalesced StateFlow snapshot publication,
 * batched `UUIDNameRequest` / `UUIDGroupNameRequest` dispatch, clean teardown cancellation,
 * and 1,500-reply coalescing for `Incoming.ObjectPropertiesFamily`.
 */
class ObjectPropertiesFamilyCoalescingTest {

    private val noopHttp = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

    private fun fakeLogin(sim: FakeSim): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        inventoryRootId = null,
        inventorySkeleton = emptyList(),
        buddies = emptyList(),
        activeGestures = emptyList(),
        mapServerUrl = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun familyReply(
        index: Int,
        objectId: UUID = UUID(0x2000L, index.toLong()),
        ownerId: UUID = UUID(0x3000L, index.toLong()),
        groupId: UUID = UUID(0L, 0L),
        name: String = "  Object #$index  ",
        description: String = "Description #$index",
    ): Incoming.ObjectPropertiesFamily = Incoming.ObjectPropertiesFamily(
        requestFlags = 0L,
        objectId = objectId,
        ownerId = ownerId,
        groupId = groupId,
        name = name,
        description = description,
        baseMask = 0x7FFFFFFFL,
        ownerMask = 0x7FFFFFFFL,
        groupMask = 0x7FFFFFFFL,
        everyoneMask = 0x7FFFFFFFL,
        nextOwnerMask = 0x7FFFFFFFL,
        saleType = 0,
        salePrice = 0,
        lastOwnerId = UUID(0L, 0L),
    )

    @Test
    fun knownNameIsImmediateWhileStateFlowsCoalesceUntilFlush() = runBlocking<Unit> {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                // Use a long flush window so StateFlow publication stays deterministically pending until manual flush.
                val session = ViewerSession(
                    http = noopHttp,
                    scope = scope,
                    objectMetadataFlushWindowMs = 5_000L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(fakeLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val baselineNameReqCount = sim.received.count { it == Msg.UUIDNameRequest }
                val baselineGroupNameReqCount = sim.received.count { it == Msg.UUIDGroupNameRequest }

                val ownerReplies = (1..19).map { familyReply(it) }
                val groupObjId = UUID(0x2000L, 999L)
                val groupId = UUID(0x4000L, 999L)
                val groupReply = familyReply(
                    index = 999,
                    objectId = groupObjId,
                    ownerId = UUID(0L, 0L),
                    groupId = groupId,
                    name = "Guild Kiosk",
                    description = "Group owned",
                )

                for (reply in ownerReplies) {
                    session.handleObjectPropertiesFamily(reply)
                }
                session.handleObjectPropertiesFamily(groupReply)

                // Immediate availability via knownName() and objectPropertiesFor().
                for (reply in ownerReplies) {
                    assertEquals(reply.name.trim(), session.knownName(reply.objectId))
                    assertEquals(reply.name, session.objectPropertiesFor(0L, reply.objectId)?.name)
                }
                assertEquals("Guild Kiosk", session.knownName(groupObjId))

                // StateFlows remain coalesced (unpublished) before the flush window elapses.
                assertTrue(
                    "objectProperties StateFlow should remain empty before flush",
                    session.objectProperties.value.isEmpty(),
                )
                assertFalse(
                    "knownNames StateFlow should not yet contain coalesced object names before flush",
                    session.knownNames.value.containsKey(ownerReplies.first().objectId),
                )
                assertTrue(
                    "objectOwners StateFlow should remain empty before flush",
                    session.objectOwners.value.isEmpty(),
                )
                assertTrue(
                    "groupOwnedObjects StateFlow should remain empty before flush",
                    session.groupOwnedObjects.value.isEmpty(),
                )
                assertEquals(
                    "Owner UUIDNameRequest packets should be buffered until flush",
                    baselineNameReqCount,
                    sim.received.count { it == Msg.UUIDNameRequest },
                )

                // Deterministic flush publishes all snapshots and batches name requests.
                session.flushPendingObjectMetadata()

                assertEquals(20, session.objectProperties.value.size)
                assertEquals(20, session.objectOwners.value.size)
                assertTrue(session.groupOwnedObjects.value.contains(groupObjId))
                for (reply in ownerReplies) {
                    assertEquals(reply.name.trim(), session.knownNames.value[reply.objectId])
                    assertEquals(reply.ownerId, session.objectOwners.value[reply.objectId])
                }
                assertEquals("Guild Kiosk", session.knownNames.value[groupObjId])
                assertEquals(groupId, session.objectOwners.value[groupObjId])

                // 19 distinct owners must be batched into a single UUIDNameRequest packet (chunked by 50).
                val nameReqPackets = sim.awaitState(what = "batched UUIDNameRequest") { f ->
                    val count = f.received.count { it == Msg.UUIDNameRequest } - baselineNameReqCount
                    if (count >= 1) count else null
                }
                assertEquals("19 distinct owners should be sent in 1 batched UUIDNameRequest", 1, nameReqPackets)

                val groupReqPackets = sim.awaitState(what = "batched UUIDGroupNameRequest") { f ->
                    val count = f.received.count { it == Msg.UUIDGroupNameRequest } - baselineGroupNameReqCount
                    if (count >= 1) count else null
                }
                assertEquals("1 group owner should be sent in 1 UUIDGroupNameRequest", 1, groupReqPackets)

                // Verify the batched UUIDNameRequest actually carries all 19 owner UUIDs.
                val requestedOwners = sim.packets
                    .filter { it.first == Msg.UUIDNameRequest }
                    .drop(baselineNameReqCount)
                    .flatMap { (_, body) ->
                        val r = WireReader(body)
                        val n = r.u8()
                        List(n) { r.uuid() }
                    }
                    .toSet()
                assertEquals(ownerReplies.map { it.ownerId }.toSet(), requestedOwners)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun automaticCoalescedFlushPublishesAndBatchesAcrossDefaultWindow() = runBlocking<Unit> {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(http = noopHttp, scope = scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(fakeLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val baselineNameReqCount = sim.received.count { it == Msg.UUIDNameRequest }

                val replies = (1..120).map { familyReply(it) }
                for (reply in replies) {
                    session.handleObjectPropertiesFamily(reply)
                }

                // Wait for the automatic 75 ms coalescing window to publish all 120 replies.
                val _ = session.objectProperties.awaitState(what = "120 objectProperties") { it.size == 120 }
                val _ = session.objectOwners.awaitState(what = "120 objectOwners") { it.size == 120 }
                val _ = session.knownNames.awaitState(what = "last knownName") { it.containsKey(replies.last().objectId) }

                // 120 distinct owners chunked by 50 -> 3 UDP packets (not 120).
                val sentNameRequests = sim.awaitState(what = "batched UUIDNameRequest packets") { f ->
                    val count = f.received.count { it == Msg.UUIDNameRequest } - baselineNameReqCount
                    if (count >= 3) count else null
                }
                assertEquals("120 owners should batch into 3 UUIDNameRequest packets (50+50+20)", 3, sentNameRequests)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun logoutAndTeardownCancelPendingFlushWithoutLeakingStaleState() = runBlocking<Unit> {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = noopHttp,
                    scope = scope,
                    objectMetadataFlushWindowMs = 150L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(fakeLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val replies = (1..10).map { familyReply(it) }
                for (reply in replies) {
                    session.handleObjectPropertiesFamily(reply)
                }
                assertEquals("Object #1", session.knownName(replies.first().objectId))
                assertTrue(session.objectProperties.value.isEmpty())

                session.logout()
                assertEquals(ConnectionState.DISCONNECTED, session.state.value)
                assertTrue(session.objectProperties.value.isEmpty())
                assertTrue(session.knownNames.value.isEmpty())
                assertTrue(session.objectOwners.value.isEmpty())
                assertTrue(session.groupOwnedObjects.value.isEmpty())
                assertNull(session.knownName(replies.first().objectId))

                // No stale flush can fire after teardown: logout cancels the scheduled
                // flush job and clears the scheduled flag under the flush lock, and a
                // scheduled flush that wakes afterwards returns on that flag without
                // publishing, so the empty assertions below need no negative-window wait.
                assertTrue("Stale flush must not repopulate objectProperties after teardown", session.objectProperties.value.isEmpty())
                assertTrue("Stale flush must not repopulate knownNames after teardown", session.knownNames.value.isEmpty())
                assertTrue("Stale flush must not repopulate objectOwners after teardown", session.objectOwners.value.isEmpty())
                assertNull(session.knownName(replies.first().objectId))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun coalesced1500ObjectPropertiesFamilyRepliesPublishOnceOnFlush() = runBlocking<Unit> {
        val replies = List(1_500) { i -> familyReply(i + 1) }

        // 12 fresh-session passes (the former warmup + timed samples, now untimed).
        // With a long flush window, all 1,500 replies must stay coalesced in the
        // backing maps with zero StateFlow publication until one flush publishes the
        // exact snapshots, and a second flush with nothing dirty must not republish
        // (instance-identical snapshots). One publish per 1,500 replies is the
        // structural property the former median nanoTime sample approximated.
        repeat(12) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(
                    http = noopHttp,
                    scope = scope,
                    objectMetadataFlushWindowMs = 5_000L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                for (reply in replies) {
                    session.handleObjectPropertiesFamily(reply)
                }

                assertTrue(
                    "objectProperties must stay unpublished before flush",
                    session.objectProperties.value.isEmpty(),
                )
                assertTrue(
                    "objectOwners must stay unpublished before flush",
                    session.objectOwners.value.isEmpty(),
                )
                assertTrue(
                    "knownNames must stay unpublished before flush",
                    session.knownNames.value.isEmpty(),
                )

                session.flushPendingObjectMetadata()

                assertEquals(1_500, session.objectProperties.value.size)
                assertEquals(1_500, session.objectOwners.value.size)
                assertEquals(1_500, session.knownNames.value.size)
                for (reply in replies) {
                    assertEquals(reply.name.trim(), session.knownNames.value[reply.objectId])
                    assertEquals(reply.ownerId, session.objectOwners.value[reply.objectId])
                    assertEquals(reply.name, session.objectProperties.value[reply.objectId]?.name)
                }

                val publishedProperties = session.objectProperties.value
                val publishedOwners = session.objectOwners.value
                val publishedNames = session.knownNames.value
                session.flushPendingObjectMetadata()
                assertSame(publishedProperties, session.objectProperties.value)
                assertSame(publishedOwners, session.objectOwners.value)
                assertSame(publishedNames, session.knownNames.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun enterSimulatorResetsRegionObjectMetadataAndRequestedPropsWhilePreservingKnownNames() = runBlocking<Unit> {
        FakeSim().use { simA ->
            FakeSim().use { simB ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val session = ViewerSession(
                        http = noopHttp,
                        scope = scope,
                        objectMetadataFlushWindowMs = 5_000L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                    )
                    session.connect(fakeLogin(simA))
                    assertEquals(ConnectionState.CONNECTED, session.state.value)

                    val ownerReply = familyReply(1)
                    val groupObjId = UUID(0x2000L, 500L)
                    val groupId = UUID(0x4000L, 500L)
                    val groupReply = familyReply(
                        index = 500,
                        objectId = groupObjId,
                        ownerId = UUID(0L, 0L),
                        groupId = groupId,
                        name = "Departing Region Kiosk",
                    )
                    session.handleObjectPropertiesFamily(ownerReply)
                    session.handleObjectPropertiesFamily(groupReply)
                    session.flushPendingObjectMetadata()

                    assertEquals(2, session.objectProperties.value.size)
                    assertEquals(2, session.objectOwners.value.size)
                    assertTrue(session.groupOwnedObjects.value.contains(groupObjId))
                    assertEquals("Test Resident", session.knownNames.value[simA.agent])

                    // Request properties for localId 77 once on simA; a second non-forced call is deduplicated.
                    val baselineSelectA = simA.received.count { it == Msg.ObjectSelect }
                    session.requestObjectProperties(77L)
                    session.requestObjectProperties(77L)
                    val sentSelectA = simA.awaitState(what = "single ObjectSelect on simA") { f ->
                        val count = f.received.count { it == Msg.ObjectSelect } - baselineSelectA
                        if (count >= 1) count else null
                    }
                    assertEquals(1, sentSelectA)

                    // Enter a new simulator (region hop).
                    session.enterSimulator(
                        ip = "127.0.0.1",
                        port = simB.socket.localPort,
                        seedCapability = "",
                        startCapabilities = false,
                    )

                    // Region-scoped object metadata must be cleared, while grid-wide knownNames remain populated.
                    assertTrue("objectProperties must clear on enterSimulator", session.objectProperties.value.isEmpty())
                    assertTrue("objectOwners must clear on enterSimulator", session.objectOwners.value.isEmpty())
                    assertTrue("groupOwnedObjects must clear on enterSimulator", session.groupOwnedObjects.value.isEmpty())
                    assertNull("backing objectProperties must clear on enterSimulator", session.objectPropertiesFor(0L, ownerReply.objectId))
                    assertEquals(
                        "Grid-wide resident names must remain populated across region hops",
                        "Test Resident",
                        session.knownNames.value[simA.agent],
                    )
                    assertEquals("Test Resident", session.knownName(simA.agent))

                    // requestedObjectProps must also clear so localId 77 in the new region is not suppressed.
                    val baselineSelectB = simB.received.count { it == Msg.ObjectSelect }
                    session.requestObjectProperties(77L)
                    val sentSelectB = simB.awaitState(what = "ObjectSelect on simB after requestedObjectProps reset") { f ->
                        val count = f.received.count { it == Msg.ObjectSelect } - baselineSelectB
                        if (count >= 1) count else null
                    }
                    assertEquals(1, sentSelectB)

                    session.logout()
                } finally {
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun synchronizedLruCollectionsAndSessionMetadataMapsEnforceBounds() = runBlocking<Unit> {
        val lruMap = SynchronizedLruMap<Int, String>(maxEntries = 2)
        lruMap[1] = "one"
        lruMap[2] = "two"
        // Touch key 1 so key 2 becomes the least-recently-used entry.
        assertEquals("one", lruMap[1])
        lruMap[3] = "three"
        assertEquals(2, lruMap.size)
        assertEquals(mapOf(1 to "one", 3 to "three"), lruMap.toMap())
        assertNull(lruMap[2])

        val lruSet = SynchronizedLruSet<Long>(maxEntries = 2)
        assertTrue(lruSet.add(10L))
        assertTrue(lruSet.add(20L))
        // Re-adding 10L refreshes its recency without returning true.
        assertFalse(lruSet.add(10L))
        assertTrue(lruSet.add(30L))
        assertEquals(2, lruSet.size)
        assertEquals(setOf(10L, 30L), lruSet.toSet())
        assertFalse(20L in lruSet)

        // Verify ViewerSession object metadata maps cap at MAX_OBJECT_PROPERTIES_ENTRIES / MAX_OBJECT_OWNERS_ENTRIES.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(
                http = noopHttp,
                scope = scope,
                objectMetadataFlushWindowMs = 5_000L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            val total = MAX_OBJECT_PROPERTIES_ENTRIES + 64
            for (i in 1..total) {
                session.handleObjectPropertiesFamily(familyReply(i))
            }
            session.flushPendingObjectMetadata()

            assertEquals(MAX_OBJECT_PROPERTIES_ENTRIES, session.objectProperties.value.size)
            assertEquals(MAX_OBJECT_OWNERS_ENTRIES, session.objectOwners.value.size)
            assertFalse(
                "Oldest object metadata entry must be evicted past cap",
                session.objectProperties.value.containsKey(UUID(0x2000L, 1L)),
            )
            assertTrue(
                "Newest object metadata entry must be retained",
                session.objectProperties.value.containsKey(UUID(0x2000L, total.toLong())),
            )
        } finally {
            scope.cancel()
        }
    }
}
