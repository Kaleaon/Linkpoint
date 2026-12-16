package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.DisplayNameFormat
import app.linkpoint.core.model.DisplayNameValidationResult
import app.linkpoint.core.model.DisplayNameValidator
import app.linkpoint.core.model.SetDisplayNameResult
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.DisplayNameCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class DisplayNameAndGroupsTest {

    private class ScriptedHttp(
        private val onGet: suspend (url: String) -> HttpResponse,
    ) : Http {
        val getUrls = CopyOnWriteArrayList<String>()

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            getUrls += url
            return onGet(url)
        }

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(500, ByteArray(0))
    }

    @Test
    fun capsWantedIncludesDisplayNameCapabilities() {
        assertTrue("GetDisplayNames must be in Caps.WANTED", "GetDisplayNames" in Caps.WANTED)
        assertTrue("SetDisplayName must be in Caps.WANTED", "SetDisplayName" in Caps.WANTED)
    }

    @Test
    fun displayNameCacheParsesLlsdAndRespectsServerTtlExpiry() = runTest {
        var nowMs = 1_700_000_000_000L
        val id = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val llsdXml = Llsd.toXml(
            mapOf(
                "agents" to listOf(
                    mapOf(
                        "id" to id,
                        "username" to "luna.resident",
                        "display_name" to "Luna ★ Starlight",
                        "legacy_first_name" to "Luna",
                        "legacy_last_name" to "Resident",
                        "is_display_name_default" to false,
                        "display_name_next_update" to LlsdDate("2026-12-20T00:00:00Z"),
                    ),
                ),
                "bad_ids" to emptyList<Any>(),
            ),
        )
        val fallbackIds = mutableListOf<UUID>()
        val http = ScriptedHttp {
            HttpResponse(
                status = 200,
                body = llsdXml.toByteArray(),
                headers = mapOf("cache-control" to "max-age=120"),
            )
        }
        val cache = DisplayNameCache(
            http = http,
            capabilityUrl = { "https://sim.example/cap/get-display-names" },
            onFallbackUdp = { fallbackIds += it },
            clock = { nowMs },
            delayFn = {},
        )

        cache.fetchBatch("https://sim.example/cap/get-display-names", listOf(id))

        assertTrue(fallbackIds.isEmpty())
        val cached = cache.get(id)
        assertNotNull(cached)
        assertEquals("Luna ★ Starlight", cached!!.displayName)
        assertEquals("luna.resident", cached.username)
        assertEquals("Luna", cached.legacyFirstName)
        assertEquals("Resident", cached.legacyLastName)
        assertFalse(cached.isDisplayNameDefault)
        assertTrue(cached.nextUpdateMs > 0L)
        assertEquals(nowMs + 120_000L, cached.expiresAtMs)

        // Advance clock past TTL -> entry expires
        nowMs += 120_001L
        assertNull("Expired entry must return null from get()", cache.get(id))
        assertNotNull("Stale entry still available via getEvenIfExpired()", cache.getEvenIfExpired(id))
    }

    @Test
    fun displayNameCacheBatchesRequestsInChunksOf90() = runTest {
        val ids = (1..125).map { UUID(0L, it.toLong()) }
        val http = ScriptedHttp { url ->
            val requested = url.substringAfter("?").split("&").map { it.substringAfter("ids=") }
            val agents = requested.map { raw ->
                mapOf(
                    "id" to UUID.fromString(raw),
                    "username" to "user.$raw",
                    "display_name" to "User $raw",
                    "legacy_first_name" to "User",
                    "legacy_last_name" to "Resident",
                    "is_display_name_default" to false,
                )
            }
            HttpResponse(200, Llsd.toXml(mapOf("agents" to agents)).toByteArray())
        }
        val cache = DisplayNameCache(
            http = http,
            capabilityUrl = { "https://sim.example/cap/get-display-names" },
            onFallbackUdp = {},
            delayFn = {},
        )

        cache.request(ids, this)
        testScheduler.advanceUntilIdle()

        assertEquals(2, http.getUrls.size)
        val firstBatchCount = http.getUrls[0].split("ids=").size - 1
        val secondBatchCount = http.getUrls[1].split("ids=").size - 1
        assertEquals(90, firstBatchCount)
        assertEquals(35, secondBatchCount)
        assertEquals(125, cache.snapshot().size)
    }

    @Test
    fun displayNameCacheFallsBackToUdpWhenCapMissingOrHttpFails() = runTest {
        val id1 = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001")
        val id2 = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002")

        // Case 1: OpenSim without GetDisplayNames cap
        val openSimFallback = mutableListOf<UUID>()
        val noCapCache = DisplayNameCache(
            http = ScriptedHttp { HttpResponse(500, ByteArray(0)) },
            capabilityUrl = { null },
            onFallbackUdp = { openSimFallback += it },
            delayFn = {},
        )
        noCapCache.request(listOf(id1, id2), this)
        assertEquals(listOf(id1, id2), openSimFallback)

        // Case 2: HTTP 429 backoff retries and falls back after exhausting retries
        val delays = mutableListOf<Long>()
        val throttledFallback = mutableListOf<UUID>()
        val http429 = ScriptedHttp {
            HttpResponse(429, ByteArray(0), headers = mapOf("retry-after" to "2"))
        }
        val throttledCache = DisplayNameCache(
            http = http429,
            capabilityUrl = { "https://sim.example/cap/get-display-names" },
            onFallbackUdp = { throttledFallback += it },
            delayFn = { delays += it },
        )
        throttledCache.fetchBatch("https://sim.example/cap/get-display-names", listOf(id1))
        assertTrue("Expected Retry-After backoff delays", delays.isNotEmpty())
        assertEquals(2_000L, delays.first())
        assertEquals(listOf(id1), throttledFallback)
    }

    @Test
    fun displayNameUpdateEventUpdatesAndInvalidatesCache() = runTest {
        val id = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val cache = DisplayNameCache(
            http = ScriptedHttp { HttpResponse(200, ByteArray(0)) },
            capabilityUrl = { "https://sim.example/cap/get-display-names" },
            onFallbackUdp = {},
            clock = { 1_000_000L },
            delayFn = {},
        )
        cache.seedFromLegacyName(id, "Alice", "Resident")
        assertEquals("Alice", cache.get(id)?.displayName)

        // EventQueue DisplayNameUpdate with full agent map replaces cached name
        cache.onDisplayNameUpdate(
            mapOf(
                "old_display_name" to "Alice",
                "agent" to mapOf(
                    "id" to id,
                    "username" to "alice.resident",
                    "display_name" to "✦ Alice ✦",
                    "legacy_first_name" to "Alice",
                    "legacy_last_name" to "Resident",
                    "is_display_name_default" to false,
                ),
            ),
        )
        assertEquals("✦ Alice ✦", cache.get(id)?.displayName)
        assertFalse(cache.get(id)!!.isDisplayNameDefault)

        // EventQueue DisplayNameUpdate without agent payload invalidates cache entry
        cache.onDisplayNameUpdate(mapOf("agent_id" to id))
        assertNull(cache.get(id))
    }

    @Test
    fun setDisplayNameReplyParsesAcceptedCooldownAndRejected() {
        val id = UUID.fromString("33333333-4444-5555-6666-777777777777")
        val now = 1_700_000_000_000L

        val accepted = DisplayNameCache.parseSetDisplayNameReply(
            mapOf(
                "status" to 200,
                "reason" to "OK",
                "content" to mapOf(
                    "id" to id,
                    "username" to "luna.resident",
                    "display_name" to "Luna ★",
                    "legacy_first_name" to "Luna",
                    "legacy_last_name" to "Resident",
                    "is_display_name_default" to false,
                ),
            ),
            now,
        )
        assertTrue(accepted is SetDisplayNameResult.Accepted)
        assertEquals("Luna ★", (accepted as SetDisplayNameResult.Accepted).avatarName.displayName)

        val cooldown = DisplayNameCache.parseSetDisplayNameReply(
            mapOf(
                "status" to 403,
                "reason" to "SetDisplayName too soon",
                "content" to mapOf("display_name_next_update" to (now / 1000.0) + 86_400.0),
            ),
            now,
        )
        assertTrue(cooldown is SetDisplayNameResult.Cooldown)
        assertTrue((cooldown as SetDisplayNameResult.Cooldown).nextUpdateMs > now)

        val rejected = DisplayNameCache.parseSetDisplayNameReply(
            mapOf("status" to 400, "reason" to "Invalid characters"),
            now,
        )
        assertTrue(rejected is SetDisplayNameResult.Rejected)
        assertEquals("Invalid characters", (rejected as SetDisplayNameResult.Rejected).reason)
    }

    @Test
    fun avatarNameFormattingCoversAllThreeModesForCustomAndDefaultNames() {
        val custom = AvatarName(
            agentId = UUID.randomUUID(),
            username = "luna.resident",
            displayName = "Luna ★",
            legacyFirstName = "Luna",
            legacyLastName = "Resident",
            isDisplayNameDefault = false,
        )
        assertEquals("Luna ★", custom.format(DisplayNameFormat.DISPLAY_NAME_ONLY))
        assertEquals("Luna ★ (luna.resident)", custom.format(DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME))
        assertEquals("Luna Resident", custom.format(DisplayNameFormat.LEGACY_ONLY))

        val defaultName = AvatarName(
            agentId = UUID.randomUUID(),
            username = "john.doe",
            displayName = "John Doe",
            legacyFirstName = "John",
            legacyLastName = "Doe",
            isDisplayNameDefault = true,
        )
        assertEquals("John Doe", defaultName.format(DisplayNameFormat.DISPLAY_NAME_ONLY))
        assertEquals("John Doe", defaultName.format(DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME))
        assertEquals("John Doe", defaultName.format(DisplayNameFormat.LEGACY_ONLY))
    }

    @Test
    fun displayNameValidatorEnforcesLengthAndControlCharRules() {
        assertTrue(DisplayNameValidator.validate("Luna ★ Starlight") is DisplayNameValidationResult.Valid)
        assertEquals(
            DisplayNameValidationResult.Invalid(DisplayNameValidationResult.Reason.EMPTY),
            DisplayNameValidator.validate("   "),
        )
        assertEquals(
            DisplayNameValidationResult.Invalid(DisplayNameValidationResult.Reason.TOO_LONG),
            DisplayNameValidator.validate("a".repeat(32)),
        )
        assertEquals(
            DisplayNameValidationResult.Invalid(DisplayNameValidationResult.Reason.INVALID_CHARACTERS),
            DisplayNameValidator.validate("Luna\nStarlight"),
        )
    }

    @Test
    fun avatarGroupsReplyWireDecoderParsesGroupsAndSkipsNullSentinel() {
        val agentId = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val avatarId = UUID.fromString("20000000-0000-0000-0000-000000000002")
        val group1 = UUID.fromString("30000000-0000-0000-0000-000000000003")
        val insignia1 = UUID.fromString("40000000-0000-0000-0000-000000000004")
        val group2 = UUID.fromString("50000000-0000-0000-0000-000000000005")

        val body = WireWriter()
            .uuid(agentId)
            .uuid(avatarId)
            .u8(3) // 2 real groups + 1 NULL_UUID sentinel
            // Group 1
            .u64(0x1234L)
            .bool(true)
            .str1("Master Builder")
            .uuid(group1)
            .str1("Second Life Builders Guild")
            .uuid(insignia1)
            // Sentinel (should be filtered)
            .u64(0L)
            .bool(false)
            .str1("")
            .uuid(Messages.NULL_UUID)
            .str1("")
            .uuid(Messages.NULL_UUID)
            // Group 2 (no insignia)
            .u64(0L)
            .bool(false)
            .str1("Member")
            .uuid(group2)
            .str1("Bay City Residents")
            .uuid(Messages.NULL_UUID)
            // NewGroupData.ListInProfile
            .bool(true)
            .toByteArray()

        val decoded = Messages.parse(Msg.AvatarGroupsReply, body)
        assertTrue(decoded is Incoming.AvatarGroupsReply)
        val reply = decoded as Incoming.AvatarGroupsReply
        assertEquals(avatarId, reply.avatarId)
        assertTrue(reply.listInProfile)
        assertEquals(2, reply.groups.size)
        assertEquals(group1, reply.groups[0].groupId)
        assertEquals("Second Life Builders Guild", reply.groups[0].groupName)
        assertEquals("Master Builder", reply.groups[0].groupTitle)
        assertEquals(insignia1, reply.groups[0].insigniaId)
        assertEquals(0x1234L, reply.groups[0].groupPowers)
        assertTrue(reply.groups[0].acceptNotices)

        assertEquals(group2, reply.groups[1].groupId)
        assertEquals("Bay City Residents", reply.groups[1].groupName)
        assertNull(reply.groups[1].insigniaId)
    }

    @Test
    fun displayNameCacheEvictsExpiredThenEarliestExpiringWhenOverCapacity() = runTest {
        var nowMs = 1_700_000_000_000L
        val idExpired = UUID(0L, 1L)
        val idSoon = UUID(0L, 2L)
        val idMid = UUID(0L, 3L)
        val idLate = UUID(0L, 4L)
        val idUpdate = UUID(0L, 5L)

        val cache = DisplayNameCache(
            http = ScriptedHttp { HttpResponse(404, ByteArray(0)) },
            capabilityUrl = { null },
            onFallbackUdp = {},
            clock = { nowMs },
            delayFn = {},
            defaultTtlMs = 60_000L,
            maxEntries = 3,
        )

        cache.putConfirmed(
            AvatarName.fromLegacy(idExpired, "Expired", "User", expiresAtMs = nowMs + 10_000L),
        )
        cache.putConfirmed(
            AvatarName.fromLegacy(idSoon, "Soon", "User", expiresAtMs = nowMs + 20_000L),
        )
        cache.putConfirmed(
            AvatarName.fromLegacy(idMid, "Mid", "User", expiresAtMs = nowMs + 40_000L),
        )

        // Advance past idExpired's TTL while staying at capacity: get() returns null but does NOT delete it.
        nowMs += 15_000L
        assertNull(cache.get(idExpired))
        assertNotNull("Stale entry must remain for getEvenIfExpired() while under capacity", cache.getEvenIfExpired(idExpired))

        // Adding a 4th entry via seedFromLegacyName pushes size > 3 -> expired entry is evicted first.
        cache.seedFromLegacyName(idLate, "Late", "User")
        assertEquals(3, cache.snapshot().size)
        assertNull("Expired entry must be evicted first", cache.getEvenIfExpired(idExpired))
        assertNotNull(cache.get(idSoon))
        assertNotNull(cache.get(idMid))
        assertNotNull(cache.get(idLate))

        // Adding a 5th entry via onDisplayNameUpdate when none are expired -> earliest expiresAtMs (idSoon) is evicted.
        cache.onDisplayNameUpdate(
            mapOf(
                "agent" to mapOf(
                    "id" to idUpdate,
                    "username" to "updated.resident",
                    "display_name" to "Updated User",
                    "legacy_first_name" to "Updated",
                    "legacy_last_name" to "Resident",
                    "is_display_name_default" to false,
                ),
            ),
        )
        assertEquals(3, cache.snapshot().size)
        assertNull("Earliest-expiring entry must be evicted when over capacity", cache.getEvenIfExpired(idSoon))
        assertNotNull(cache.get(idMid))
        assertNotNull(cache.get(idLate))
        assertNotNull(cache.get(idUpdate))
    }

    @Test
    fun seedFromLegacyNamesBatches50EntriesInOneCallbackAndSkipsFreshCapabilityNames() = runTest {
        var nowMs = 1_700_000_000_000L
        val callbacks = mutableListOf<Map<UUID, AvatarName>>()
        val cache = DisplayNameCache(
            http = ScriptedHttp { HttpResponse(200, ByteArray(0)) },
            capabilityUrl = { "https://sim.example/cap/get-display-names" },
            onFallbackUdp = {},
            onUpdated = { callbacks += it },
            clock = { nowMs },
            delayFn = {},
            defaultTtlMs = 60_000L,
        )

        val freshCapId = UUID(0L, 1L)
        val expiredCapId = UUID(0L, 2L)
        cache.putConfirmed(
            AvatarName(
                agentId = freshCapId,
                username = "luna.resident",
                displayName = "Luna ★",
                legacyFirstName = "Luna",
                legacyLastName = "Resident",
                isDisplayNameDefault = false,
                expiresAtMs = nowMs + 120_000L,
            ),
        )
        cache.putConfirmed(
            AvatarName(
                agentId = expiredCapId,
                username = "old.resident",
                displayName = "Old Custom",
                legacyFirstName = "Old",
                legacyLastName = "Resident",
                isDisplayNameDefault = false,
                expiresAtMs = nowMs + 10_000L,
            ),
        )
        nowMs += 15_000L
        callbacks.clear()

        val batch = (1..50).map { i ->
            Triple(UUID(0L, i.toLong()), "First$i", "Last$i")
        }
        val seeded = cache.seedFromLegacyNames(batch)

        assertEquals("Expected exactly one batched onUpdated callback", 1, callbacks.size)
        assertEquals("Expected 49 newly seeded entries (1 fresh capability-backed skipped)", 49, seeded.size)
        assertEquals(seeded, callbacks.single())
        assertFalse("Fresh capability-backed entry must not be in updated map", freshCapId in seeded)
        assertEquals("Luna ★", cache.get(freshCapId)?.displayName)
        assertEquals("First2 Last2", cache.get(expiredCapId)?.displayName)
        assertEquals("First50 Last50", cache.get(UUID(0L, 50L))?.displayName)
    }

    @Test
    fun seedFromLegacyNamesSkipsCallbackWhenAllFreshOrInputEmpty() = runTest {
        val nowMs = 1_700_000_000_000L
        val callbacks = mutableListOf<Map<UUID, AvatarName>>()
        val cache = DisplayNameCache(
            http = ScriptedHttp { HttpResponse(200, ByteArray(0)) },
            capabilityUrl = { "https://sim.example/cap/get-display-names" },
            onFallbackUdp = {},
            onUpdated = { callbacks += it },
            clock = { nowMs },
            delayFn = {},
        )

        val emptyResult = cache.seedFromLegacyNames(emptyList())
        assertTrue(emptyResult.isEmpty())
        assertEquals(0, callbacks.size)

        val id1 = UUID(0L, 101L)
        val id2 = UUID(0L, 102L)
        cache.putConfirmed(
            AvatarName(
                agentId = id1,
                username = "alice.resident",
                displayName = "✦ Alice ✦",
                legacyFirstName = "Alice",
                legacyLastName = "Resident",
                isDisplayNameDefault = false,
                expiresAtMs = nowMs + 60_000L,
            ),
        )
        cache.putConfirmed(
            AvatarName(
                agentId = id2,
                username = "bob.resident",
                displayName = "★ Bob ★",
                legacyFirstName = "Bob",
                legacyLastName = "Resident",
                isDisplayNameDefault = false,
                expiresAtMs = nowMs + 60_000L,
            ),
        )
        callbacks.clear()

        val allFreshResult = cache.seedFromLegacyNames(
            listOf(
                Triple(id1, "Alice", "Resident"),
                Triple(id2, "Bob", "Resident"),
            ),
        )
        assertTrue(allFreshResult.isEmpty())
        assertEquals("Expected zero onUpdated callbacks when all entries are fresh capability-backed", 0, callbacks.size)
        assertEquals("✦ Alice ✦", cache.get(id1)?.displayName)
        assertEquals("★ Bob ★", cache.get(id2)?.displayName)
    }

    private fun displayNameResponseXml(
        id: UUID,
        username: String,
        displayName: String,
        firstName: String = "Test",
        lastName: String = "Resident",
    ): ByteArray = Llsd.toXml(
        mapOf(
            "agents" to listOf(
                mapOf(
                    "id" to id,
                    "username" to username,
                    "display_name" to displayName,
                    "legacy_first_name" to firstName,
                    "legacy_last_name" to lastName,
                    "is_display_name_default" to false,
                ),
            ),
            "bad_ids" to emptyList<Any>(),
        ),
    ).toByteArray()

    @Test
    fun clearCancelsInFlightHttp200AndDropsLateNonCancellableResponseWithoutCancellingScope() = runTest {
        val id1 = UUID.fromString("44444444-0000-0000-0000-000000000001")
        val id2 = UUID.fromString("44444444-0000-0000-0000-000000000002")
        val sharedScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            // Part 1: Cancellable HTTP fetch is cancelled when clear() runs; sharedScope stays active.
            val started1 = CompletableDeferred<Unit>()
            val gate1 = CompletableDeferred<Unit>()
            var cancelled1 = false
            val updates1 = mutableListOf<Map<UUID, AvatarName>>()
            val fallbacks1 = mutableListOf<List<UUID>>()
            val cache1 = DisplayNameCache(
                http = ScriptedHttp {
                    val _ = started1.complete(Unit)
                    try {
                        gate1.await()
                    } catch (c: CancellationException) {
                        cancelled1 = true
                        throw c
                    }
                    HttpResponse(200, displayNameResponseXml(id1, "old.one", "Old Grid One"))
                },
                capabilityUrl = { "https://grid-a.example/cap/get-display-names" },
                onFallbackUdp = { fallbacks1 += it },
                onUpdated = { updates1 += it },
                delayFn = {},
            )

            cache1.request(listOf(id1), sharedScope)
            started1.await()
            cache1.clear()
            testScheduler.advanceUntilIdle()

            assertTrue("Active batch job must be cancelled on clear()", cancelled1)
            assertTrue("Shared CoroutineScope must remain active after clear()", sharedScope.isActive)
            assertNull(cache1.get(id1))
            assertNull(cache1.getEvenIfExpired(id1))
            assertTrue(cache1.snapshot().isEmpty())
            assertTrue(updates1.isEmpty())
            assertTrue(fallbacks1.isEmpty())

            // Part 2: Non-cancellable HTTP 200 returning after clear() is rejected by generation fence.
            val started2 = CompletableDeferred<Unit>()
            val gate2 = CompletableDeferred<Unit>()
            val updates2 = mutableListOf<Map<UUID, AvatarName>>()
            val fallbacks2 = mutableListOf<List<UUID>>()
            val cache2 = DisplayNameCache(
                http = ScriptedHttp {
                    withContext(NonCancellable) {
                        val _ = started2.complete(Unit)
                        gate2.await()
                        HttpResponse(200, displayNameResponseXml(id2, "old.two", "Old Grid Two"))
                    }
                },
                capabilityUrl = { "https://grid-a.example/cap/get-display-names" },
                onFallbackUdp = { fallbacks2 += it },
                onUpdated = { updates2 += it },
                delayFn = {},
            )

            cache2.request(listOf(id2), sharedScope)
            started2.await()
            cache2.clear()
            val _ = gate2.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue("Shared CoroutineScope must still be active", sharedScope.isActive)
            assertNull("Late HTTP 200 after clear() must not populate cache", cache2.get(id2))
            assertTrue(cache2.snapshot().isEmpty())
            assertTrue("Late HTTP 200 after clear() must not invoke onUpdated()", updates2.isEmpty())
            assertTrue("Late HTTP 200 after clear() must not invoke onFallbackUdp()", fallbacks2.isEmpty())
        } finally {
            sharedScope.cancel()
        }
    }

    @Test
    fun clearDuring429BackoffAbortsRetryResetsBackoffAndSuppressesFallback() = runTest {
        val id = UUID.fromString("55555555-0000-0000-0000-000000000001")
        val idNext = UUID.fromString("55555555-0000-0000-0000-000000000002")
        val sharedScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val backoffStarted = CompletableDeferred<Unit>()
            val backoffGate = CompletableDeferred<Unit>()
            var backoffCancelled = false
            val recordedDelays = mutableListOf<Long>()
            val updates = mutableListOf<Map<UUID, AvatarName>>()
            val fallbacks = mutableListOf<List<UUID>>()
            var respondWith429 = true

            val http = ScriptedHttp {
                if (respondWith429) {
                    HttpResponse(429, ByteArray(0), headers = mapOf("retry-after" to "10"))
                } else {
                    HttpResponse(200, displayNameResponseXml(idNext, "new.user", "New Grid User"))
                }
            }
            val cache = DisplayNameCache(
                http = http,
                capabilityUrl = { "https://grid-a.example/cap/get-display-names" },
                onFallbackUdp = { fallbacks += it },
                onUpdated = { updates += it },
                clock = { 1_700_000_000_000L },
                delayFn = { ms ->
                    recordedDelays += ms
                    val _ = backoffStarted.complete(Unit)
                    try {
                        backoffGate.await()
                    } catch (c: CancellationException) {
                        backoffCancelled = true
                        throw c
                    }
                },
            )

            cache.request(listOf(id), sharedScope)
            backoffStarted.await()
            cache.clear()
            testScheduler.advanceUntilIdle()

            assertTrue("Backoff delay must be cancelled on clear()", backoffCancelled)
            assertEquals("No retry HTTP call may occur after clear()", 1, http.getUrls.size)
            assertTrue("onFallbackUdp() must not be called after clear()", fallbacks.isEmpty())
            assertTrue("onUpdated() must not be called after clear()", updates.isEmpty())
            assertTrue(cache.snapshot().isEmpty())

            // Next-generation request must not inherit cleared backoff state.
            respondWith429 = false
            recordedDelays.clear()
            cache.request(listOf(idNext), sharedScope)
            testScheduler.advanceUntilIdle()

            assertTrue("Cleared backoff must not delay new-generation fetch", recordedDelays.isEmpty())
            assertEquals("New Grid User", cache.get(idNext)?.displayName)
            assertEquals(1, updates.size)
            assertTrue(fallbacks.isEmpty())
        } finally {
            sharedScope.cancel()
        }
    }

    @Test
    fun clearDuringNetworkErrorSuppressesUdpFallback() = runTest {
        val id = UUID.fromString("66666666-0000-0000-0000-000000000001")
        val sharedScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val fallbacks = mutableListOf<List<UUID>>()
            val cache = DisplayNameCache(
                http = ScriptedHttp {
                    withContext(NonCancellable) {
                        val _ = started.complete(Unit)
                        gate.await()
                        throw IOException("simulated socket reset during grid switch")
                    }
                },
                capabilityUrl = { "https://grid-a.example/cap/get-display-names" },
                onFallbackUdp = { fallbacks += it },
                delayFn = {},
            )

            cache.request(listOf(id), sharedScope)
            started.await()
            cache.clear()
            val _ = gate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue("Network error completing after clear() must not invoke onFallbackUdp()", fallbacks.isEmpty())
            assertTrue(cache.snapshot().isEmpty())
        } finally {
            sharedScope.cancel()
        }
    }

    @Test
    fun clearAndNewGenerationLookupForSameUuidPreservesNewInFlightAndResult() = runTest {
        val sharedId = UUID.fromString("77777777-0000-0000-0000-000000000001")
        val sharedScope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val gridAStarted = CompletableDeferred<Unit>()
            val gridAGate = CompletableDeferred<Unit>()
            val gridBStarted = CompletableDeferred<Unit>()
            val gridBGate = CompletableDeferred<Unit>()
            var activeCapUrl = "https://grid-a.example/cap/get-display-names"
            val updates = mutableListOf<Map<UUID, AvatarName>>()
            val fallbacks = mutableListOf<List<UUID>>()

            val http = ScriptedHttp { url ->
                if (url.startsWith("https://grid-a.example/")) {
                    withContext(NonCancellable) {
                        val _ = gridAStarted.complete(Unit)
                        gridAGate.await()
                        HttpResponse(200, displayNameResponseXml(sharedId, "grid.a", "Grid A Resident"))
                    }
                } else {
                    val _ = gridBStarted.complete(Unit)
                    gridBGate.await()
                    HttpResponse(200, displayNameResponseXml(sharedId, "grid.b", "Grid B Resident"))
                }
            }
            val cache = DisplayNameCache(
                http = http,
                capabilityUrl = { activeCapUrl },
                onFallbackUdp = { fallbacks += it },
                onUpdated = { updates += it },
                delayFn = {},
            )

            // Start Grid A fetch and wait until it is in flight.
            cache.request(listOf(sharedId), sharedScope)
            gridAStarted.await()

            // Switch grids: clear() and start a Grid B request for the exact same UUID.
            cache.clear()
            activeCapUrl = "https://grid-b.example/cap/get-display-names"
            cache.request(listOf(sharedId), sharedScope)
            gridBStarted.await()

            // Now let the stale Grid A response finish (including its finally block).
            val _ = gridAGate.complete(Unit)
            testScheduler.runCurrent()

            assertNull("Stale Grid A response must not populate cache", cache.get(sharedId))
            assertTrue("Stale Grid A response must not fire onUpdated()", updates.isEmpty())

            // Re-requesting sharedId while Grid B is still in flight must be deduplicated,
            // proving Grid A's finally block did not remove Grid B's inFlight marker.
            cache.request(listOf(sharedId), sharedScope)
            testScheduler.runCurrent()
            assertEquals("Expected only 1 Grid A and 1 Grid B HTTP fetch", 2, http.getUrls.size)

            // Now let Grid B finish and verify its name lands cleanly.
            val _ = gridBGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertEquals("Grid B Resident", cache.get(sharedId)?.displayName)
            assertEquals("grid.b", cache.get(sharedId)?.username)
            assertEquals(1, updates.size)
            assertEquals("Grid B Resident", updates.single()[sharedId]?.displayName)
            assertTrue(fallbacks.isEmpty())
        } finally {
            sharedScope.cancel()
        }
    }
}
