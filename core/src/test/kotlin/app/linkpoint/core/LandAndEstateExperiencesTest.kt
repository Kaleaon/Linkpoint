package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ParcelAccessFlags
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ExperienceProtocol
import app.linkpoint.core.net.GridPlatform
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class LandAndEstateExperiencesTest {

    private fun testScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun testLogin(port: Int, agentId: UUID, seedCap: String): LoginResult = LoginResult(
        agentId = agentId.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 123456,
        simIp = "127.0.0.1",
        simPort = port,
        seedCapability = seedCap,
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

    private fun injectParcelAccessList(sim: FakeSim, localId: Int, flags: Long, ids: List<UUID>) {
        val w = WireWriter()
            .uuid(UUID.randomUUID()) // AgentID
            .s32(1) // SequenceID
            .u32(flags)
            .s32(localId)
            .u8(ids.size)
        for (id in ids) {
            w.uuid(id).s32(0).u32(0L)
        }
        sim.inject(Outgoing(Msg.ParcelAccessListReply, w.toByteArray(), true))
    }

    @Test
    fun capsIncludesRegionExperiencesAndFindByNameOnSlAndExcludesOnOpenSimAndLocal() {
        val slWanted = Caps.wantedFor(GridPlatform.SECOND_LIFE)
        val unknownWanted = Caps.wantedFor(GridPlatform.UNKNOWN)
        val openSimWanted = Caps.wantedFor(GridPlatform.OPENSIM)
        val localWanted = Caps.wantedFor(GridPlatform.LOCAL)

        val caps = listOf("RegionExperiences", "FindExperienceByName")
        for (cap in caps) {
            assertTrue("Second Life must request $cap", cap in slWanted)
            assertTrue("Unknown grid default must request $cap", cap in unknownWanted)
            assertFalse("OpenSim must exclude $cap", cap in openSimWanted)
            assertFalse("Local grid must exclude $cap", cap in localWanted)
        }
    }

    @Test
    fun regionExperiencesLlsdParseAndEncodeRoundTripsAndFiltersInvalidUuids() {
        val keyExp = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val allowedExp = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val blockedExp = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val nilUuid = UUID(0L, 0L)

        val parsed = ExperienceProtocol.parseRegionExperiences(
            mapOf(
                "trusted" to listOf(keyExp, keyExp.toString(), nilUuid, "not-a-uuid"),
                "allowed" to listOf(allowedExp.toString()),
                "blocked" to listOf(blockedExp, nilUuid),
            ),
        )
        assertNotNull(parsed)
        assertEquals(listOf(keyExp), parsed!!.key)
        assertEquals(listOf(allowedExp), parsed.allowed)
        assertEquals(listOf(blockedExp), parsed.blocked)

        val encoded = ExperienceProtocol.encodeRegionExperiencesPayload(
            key = listOf(keyExp, nilUuid, keyExp),
            allowed = listOf(allowedExp),
            blocked = listOf(blockedExp),
        )
        val decodedMap = Llsd.parseXml(encoded).asLlsdMap()
        assertNotNull(decodedMap)
        assertEquals(listOf(keyExp), decodedMap?.get("trusted").asLlsdList())
        assertEquals(listOf(allowedExp), decodedMap?.get("allowed").asLlsdList())
        assertEquals(listOf(blockedExp), decodedMap?.get("blocked").asLlsdList())

        assertNull(ExperienceProtocol.parseRegionExperiences("invalid"))
    }

    @Test
    fun findExperienceByNameUrlBuilderAndParserWorkAsExpected() {
        val expId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val url = ExperienceProtocol.buildFindExperienceByNameUrl(
            capUrl = "https://sim.example/cap/find",
            query = "Neon Quest",
            page = 2,
            pageSize = 15,
        )
        assertTrue(url.startsWith("https://sim.example/cap/find?"))
        assertTrue(url.contains("page=2"))
        assertTrue(url.contains("page_size=15"))
        assertTrue(url.contains("query=Neon+Quest"))

        val parsed = ExperienceProtocol.parseFindExperienceByName(
            mapOf(
                "experience_keys" to listOf(
                    mapOf(
                        "public_id" to expId,
                        "name" to "Neon Quest RPG",
                        "owner_name" to "Linden Games",
                        "maturity" to 21,
                    ),
                ),
            ),
        )
        assertEquals(1, parsed.size)
        assertEquals(expId, parsed[0].experienceId)
        assertEquals("Neon Quest RPG", parsed[0].name)
        assertEquals("Linden Games", parsed[0].ownerName)
        assertEquals("Moderate", parsed[0].maturityLabel)
    }

    @Test
    fun parcelAccessListReplySeparatesExperienceFlagsFromResidentListsAndEnrichesSummaries() = runBlocking {
        FakeSim().use { sim ->
            val sc = testScope()
            val eq = ScriptedEventQueue()
            val residentAllowed = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111")
            val residentBanned = UUID.fromString("bbbbbbbb-2222-2222-2222-222222222222")
            val expAllowed = UUID.fromString("cccccccc-3333-3333-3333-333333333333")
            val expBlocked = UUID.fromString("dddddddd-4444-4444-4444-444444444444")

            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://caps.test/eq",
                                "GetExperienceInfo" to "http://caps.test/exp-info",
                                "RegionExperiences" to "http://caps.test/region-exp",
                                "FindExperienceByName" to "http://caps.test/find-exp",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.startsWith("http://caps.test/eq") -> eq.pollResponse()

                    url.startsWith("http://caps.test/exp-info") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "experience_keys" to listOf(
                                    mapOf(
                                        "public_id" to expAllowed,
                                        "name" to "Neon Quest RPG",
                                        "owner_name" to "Linden Games",
                                        "maturity" to 21,
                                    ),
                                    mapOf(
                                        "public_id" to expBlocked,
                                        "name" to "Noisy Teleporter",
                                        "owner_name" to "Griefer Corp",
                                        "maturity" to 13,
                                    ),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val s = createTestViewerSession(
                scope = sc,
                http = http,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(testLogin(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                s.state.awaitStateValue(what = "connected") { if (it == app.linkpoint.core.model.ConnectionState.CONNECTED) it else null }
                s.parcelExperiences.awaitStateValue(what = "parcel experience caps") { it.takeIf { st -> st.capabilitiesAvailable } }

                // 1. Resident allow and ban replies populate resident lists.
                injectParcelAccessList(sim, localId = 7, flags = ParcelAccessFlags.ACCESS, ids = listOf(residentAllowed))
                injectParcelAccessList(sim, localId = 7, flags = ParcelAccessFlags.BAN, ids = listOf(residentBanned))

                val allowedResidents = s.parcelAllowedList.awaitStateValue(what = "resident allowed list") {
                    it.takeIf { list -> list.any { e -> e.agentId == residentAllowed } }
                }
                val bannedResidents = s.parcelBannedList.awaitStateValue(what = "resident banned list") {
                    it.takeIf { list -> list.any { e -> e.agentId == residentBanned } }
                }
                assertEquals(listOf(residentAllowed), allowedResidents.map { it.agentId })
                assertEquals(listOf(residentBanned), bannedResidents.map { it.agentId })

                // 2. Experience allow and block replies populate parcelExperiences without touching resident lists.
                injectParcelAccessList(sim, localId = 7, flags = ParcelAccessFlags.ALLOW_EXPERIENCE, ids = listOf(expAllowed))
                injectParcelAccessList(sim, localId = 7, flags = ParcelAccessFlags.BLOCK_EXPERIENCE, ids = listOf(expBlocked))

                val enrichedParcelExp = s.parcelExperiences.awaitStateValue(what = "enriched parcel experiences") { st ->
                    st.takeIf {
                        it.allowedIds == listOf(expAllowed) &&
                            it.blockedIds == listOf(expBlocked) &&
                            it.summaries[expAllowed]?.name == "Neon Quest RPG" &&
                            it.summaries[expBlocked]?.name == "Noisy Teleporter"
                    }
                }
                assertEquals(7, enrichedParcelExp.parcelLocalId)
                assertEquals(listOf(residentAllowed), s.parcelAllowedList.value.map { it.agentId })
                assertEquals(listOf(residentBanned), s.parcelBannedList.value.map { it.agentId })
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun regionExperiencesGetPostAndFindByNameWorkAndEnrichCache() = runBlocking {
        FakeSim().use { sim ->
            val sc = testScope()
            val eq = ScriptedEventQueue()
            val expKey = UUID.fromString("10000000-0000-0000-0000-000000000001")
            val expAllow = UUID.fromString("10000000-0000-0000-0000-000000000002")
            val expBlock = UUID.fromString("10000000-0000-0000-0000-000000000003")
            val expFound = UUID.fromString("10000000-0000-0000-0000-000000000004")

            val postedPayloads = CopyOnWriteArrayList<Map<String, Any?>>()

            val http = FakeHttp { url, body ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://caps.test/eq",
                                "GetExperienceInfo" to "http://caps.test/exp-info",
                                "RegionExperiences" to "http://caps.test/region-exp",
                                "FindExperienceByName" to "http://caps.test/find-exp",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.startsWith("http://caps.test/eq") -> eq.pollResponse()

                    url == "http://caps.test/region-exp" && body.isEmpty() -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "trusted" to listOf(expKey),
                                "allowed" to listOf(expAllow),
                                "blocked" to listOf(expBlock),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url == "http://caps.test/region-exp" && body.isNotEmpty() -> {
                        Llsd.parseXml(body).asLlsdMap()?.let { postedPayloads += it }
                        HttpResponse(200, body.toByteArray(Charsets.UTF_8))
                    }

                    url.startsWith("http://caps.test/find-exp") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "experience_keys" to listOf(
                                    mapOf(
                                        "public_id" to expFound,
                                        "name" to "Dance Floor Sync",
                                        "owner_name" to "Club Nova",
                                        "maturity" to 13,
                                    ),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.startsWith("http://caps.test/exp-info") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "experience_keys" to listOf(
                                    mapOf("public_id" to expKey, "name" to "Estate Core", "owner_name" to "Estate Admin", "maturity" to 13),
                                    mapOf("public_id" to expAllow, "name" to "Teleport Hub Grid", "owner_name" to "Aria Voss", "maturity" to 13),
                                    mapOf("public_id" to expBlock, "name" to "Blocked Exp", "owner_name" to "Unknown", "maturity" to 42),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val s = createTestViewerSession(
                scope = sc,
                http = http,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(testLogin(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                s.state.awaitStateValue(what = "connected") { if (it == app.linkpoint.core.model.ConnectionState.CONNECTED) it else null }
                s.regionExperiences.awaitStateValue(what = "region experience caps") { it.takeIf { st -> st.capabilitiesAvailable } }

                assertTrue(s.refreshRegionExperiences(force = true).isSuccess)
                val loaded = s.regionExperiences.value
                assertTrue(loaded.capabilitiesAvailable)
                assertTrue(loaded.findByNameAvailable)
                assertEquals(listOf(expKey), loaded.keyIds)
                assertEquals(listOf(expAllow), loaded.allowedIds)
                assertEquals(listOf(expBlock), loaded.blockedIds)
                assertEquals("Estate Core", loaded.summaries[expKey]?.name)
                assertEquals("Teleport Hub Grid", loaded.summaries[expAllow]?.name)

                val searchRes = s.findExperiencesByName("Dance Floor")
                assertTrue(searchRes.isSuccess)
                assertEquals(listOf(expFound), searchRes.getOrThrow().map { it.experienceId })
                assertEquals("Dance Floor Sync", s.regionExperiences.value.summaries[expFound]?.name)

                val updateRes = s.updateRegionExperiences(
                    keyIds = listOf(expKey),
                    allowedIds = listOf(expAllow, expFound),
                    blockedIds = emptyList(),
                )
                assertTrue(updateRes.isSuccess)
                assertEquals(1, postedPayloads.size)
                assertEquals(listOf(expAllow, expFound), postedPayloads[0]["allowed"].asLlsdList())
                assertEquals(emptyList<Any>(), postedPayloads[0]["blocked"].asLlsdList())
                assertEquals(listOf(expAllow, expFound), s.regionExperiences.value.allowedIds)
                assertEquals(emptyList<UUID>(), s.regionExperiences.value.blockedIds)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun missingCapabilitiesMakeZeroRegionOrFindRequests() = runBlocking {
        FakeSim().use { sim ->
            val sc = testScope()
            val eq = ScriptedEventQueue()
            val expRequests = AtomicInteger(0)

            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(Charsets.UTF_8),
                    )

                    url.startsWith("http://caps.test/eq") -> eq.pollResponse()

                    else -> {
                        expRequests.incrementAndGet()
                        HttpResponse(404, ByteArray(0))
                    }
                }
            }

            val s = createTestViewerSession(
                scope = sc,
                http = http,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(testLogin(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                s.state.awaitStateValue(what = "connected") { if (it == app.linkpoint.core.model.ConnectionState.CONNECTED) it else null }

                assertFalse(s.parcelExperiences.value.capabilitiesAvailable)
                assertFalse(s.regionExperiences.value.capabilitiesAvailable)
                assertTrue(s.refreshRegionExperiences(force = true).isSuccess)
                assertTrue(s.findExperiencesByName("Arcade").isFailure)
                assertEquals(0, expRequests.get())
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }
}
