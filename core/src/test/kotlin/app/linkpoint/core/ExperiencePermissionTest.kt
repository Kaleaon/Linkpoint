package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AgentExperienceAction
import app.linkpoint.core.model.ExperiencePermissionDecision
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.ExperienceProtocol
import app.linkpoint.core.net.GridPlatform
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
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

class ExperiencePermissionTest {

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

    @Test
    fun capsNegotiatesExperienceEndpointsOnSecondLifeAndExcludesOnOpenSimAndLocal() {
        val slWanted = Caps.wantedFor(GridPlatform.SECOND_LIFE)
        val openSimWanted = Caps.wantedFor(GridPlatform.OPENSIM)
        val localWanted = Caps.wantedFor(GridPlatform.LOCAL)

        val experienceCaps = listOf("UpdateAgentExperiences", "GetExperienceInfo", "AgentExperiences")
        for (cap in experienceCaps) {
            assertTrue("Second Life must request $cap", cap in slWanted)
            assertFalse("OpenSim must exclude $cap", cap in openSimWanted)
            assertFalse("Local grid must omit $cap", cap in localWanted)
        }
    }

    @Test
    fun parseExperiencePermissionRequestSupportsSnakeCasePascalCaseAndRejectsNullUuid() {
        val expId = UUID.fromString("11111111-2222-3333-4444-555555556666")
        val objId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val ownerId = UUID.fromString("99999999-8888-7777-6666-555555554444")

        val snakePrompt = ExperienceProtocol.parseExperiencePermissionRequest(
            body = mapOf(
                "experience_id" to expId,
                "object_id" to objId,
                "object_name" to "Portal Archway",
                "owner_id" to ownerId,
                "owner_name" to "Linden Experience",
                "experience_name" to "Welcome Hub Portal",
            ),
            receivedAtMs = 1_000L,
        )
        assertNotNull(snakePrompt)
        assertEquals(expId, snakePrompt!!.experienceId)
        assertEquals(objId, snakePrompt.objectId)
        assertEquals("Portal Archway", snakePrompt.objectName)
        assertEquals(ownerId, snakePrompt.ownerId)
        assertEquals("Linden Experience", snakePrompt.ownerName)
        assertEquals("Welcome Hub Portal", snakePrompt.displayTitle)
        assertEquals(1_000L, snakePrompt.receivedAt)

        val pascalPrompt = ExperienceProtocol.parseExperiencePermissionRequest(
            body = mapOf(
                "Data" to listOf(
                    mapOf(
                        "ExperienceID" to expId.toString(),
                        "ObjectName" to "HUD Dispenser",
                    ),
                ),
            ),
            receivedAtMs = 2_000L,
        )
        assertNotNull(pascalPrompt)
        assertEquals(expId, pascalPrompt!!.experienceId)
        assertEquals("HUD Dispenser", pascalPrompt.displayTitle)
        assertEquals("—", pascalPrompt.displayOwner)

        val missingUuid = ExperienceProtocol.parseExperiencePermissionRequest(
            body = mapOf("object_name" to "Broken Prim"),
            receivedAtMs = 3_000L,
        )
        assertNull(missingUuid)

        val nilUuid = ExperienceProtocol.parseExperiencePermissionRequest(
            body = mapOf("experience_id" to UUID(0L, 0L)),
            receivedAtMs = 4_000L,
        )
        assertNull(nilUuid)
    }

    @Test
    fun parseExperienceMessageHandlesTopLevelAndNestedAlertData() {
        val expId = UUID.fromString("22222222-3333-4444-5555-666666667777")
        val topLevel = ExperienceProtocol.parseExperienceMessage(
            body = mapOf(
                "Message" to "Experience permission denied by resident.",
                "experience_id" to expId,
                "experience_name" to "Quest Engine",
                "Modal" to false,
            ),
        )
        assertNotNull(topLevel)
        assertEquals("Experience permission denied by resident.", topLevel!!.message)
        assertEquals(expId, topLevel.experienceId)
        assertEquals("Quest Engine", topLevel.experienceName)
        assertFalse(topLevel.modal)

        val nested = ExperienceProtocol.parseExperienceMessage(
            body = mapOf(
                "AlertData" to listOf(
                    mapOf(
                        "message" to "Experience temporarily disabled.",
                        "modal" to 1,
                    ),
                ),
            ),
        )
        assertNotNull(nested)
        assertEquals("Experience temporarily disabled.", nested!!.message)
        assertTrue(nested.modal)

        assertNull(ExperienceProtocol.parseExperienceMessage(mapOf("Message" to "   ")))
    }

    @Test
    fun parseExperienceSummaryAndEncodeUpdateAgentExperiencesPayload() {
        val expId = UUID.fromString("33333333-4444-5555-6666-777777778888")
        val ownerId = UUID.fromString("44444444-5555-6666-7777-888888889999")

        val summary = ExperienceProtocol.parseExperienceSummary(
            raw = mapOf(
                "experience_keys" to listOf(
                    mapOf(
                        "public_id" to expId,
                        "name" to "Welcome Hub Experience",
                        "description" to "Enables automated teleports and welcome HUD.",
                        "agent_id" to ownerId,
                        "owner_name" to "Governor Linden",
                        "maturity" to 13,
                    ),
                ),
            ),
            requestedExperienceId = expId,
        )
        assertNotNull(summary)
        assertEquals(expId, summary!!.experienceId)
        assertEquals("Welcome Hub Experience", summary.name)
        assertEquals("Enables automated teleports and welcome HUD.", summary.description)
        assertEquals(ownerId, summary.ownerId)
        assertEquals("Governor Linden", summary.ownerName)

        val allowBytes = ExperienceProtocol.encodeUpdateAgentExperiencesPayload(expId, ExperiencePermissionDecision.ALLOW)
        assertNotNull(allowBytes)
        val allowMap = Llsd.parseXml(allowBytes!!).asLlsdMap()
        assertEquals(listOf(expId), allowMap?.get("allowed").asLlsdList())
        assertNull(allowMap?.get("blocked"))

        val blockBytes = ExperienceProtocol.encodeUpdateAgentExperiencesPayload(expId, ExperiencePermissionDecision.BLOCK)
        assertNotNull(blockBytes)
        val blockMap = Llsd.parseXml(blockBytes!!).asLlsdMap()
        assertEquals(listOf(expId), blockMap?.get("blocked").asLlsdList())
        assertNull(blockMap?.get("allowed"))

        assertNull(ExperienceProtocol.encodeUpdateAgentExperiencesPayload(expId, ExperiencePermissionDecision.IGNORE))
    }

    @Test
    fun parseExperienceSummaryRejectsMismatchedUuidAndSupportsExperienceIdKey() {
        val requestedId = UUID.fromString("33333333-4444-5555-6666-777777778888")
        val otherId = UUID.fromString("99999999-8888-7777-6666-555555554444")

        // List reply with only a different Experience UUID must return null instead of falling back to the first entry.
        val mismatchedList = ExperienceProtocol.parseExperienceSummary(
            raw = mapOf(
                "experience_keys" to listOf(
                    mapOf(
                        "public_id" to otherId,
                        "name" to "Wrong Experience",
                        "description" to "Should never be returned for requestedId.",
                        "owner_name" to "Wrong Owner",
                    ),
                ),
            ),
            requestedExperienceId = requestedId,
        )
        assertNull("Mismatched experience_keys list must return null", mismatchedList)

        // Empty experience_keys list must also return null.
        val emptyList = ExperienceProtocol.parseExperienceSummary(
            raw = mapOf("experience_keys" to emptyList<Any>()),
            requestedExperienceId = requestedId,
        )
        assertNull("Empty experience_keys list must return null", emptyList)

        // List reply with ExperienceID key matching requestedExperienceId must select the matching entry.
        val matchedViaExperienceIdKey = ExperienceProtocol.parseExperienceSummary(
            raw = mapOf(
                "experience_keys" to listOf(
                    mapOf(
                        "public_id" to otherId,
                        "name" to "Wrong Experience",
                    ),
                    mapOf(
                        "ExperienceID" to requestedId.toString(),
                        "name" to "Correct Experience",
                        "description" to "Matched via ExperienceID.",
                    ),
                ),
            ),
            requestedExperienceId = requestedId,
        )
        assertNotNull(matchedViaExperienceIdKey)
        assertEquals(requestedId, matchedViaExperienceIdKey!!.experienceId)
        assertEquals("Correct Experience", matchedViaExperienceIdKey.name)

        // Flat map reply with a differing UUID must return null.
        val mismatchedFlat = ExperienceProtocol.parseExperienceSummary(
            raw = mapOf(
                "public_id" to otherId,
                "name" to "Wrong Flat Experience",
                "description" to "Mismatched flat map.",
            ),
            requestedExperienceId = requestedId,
        )
        assertNull("Flat map with mismatched UUID must return null", mismatchedFlat)

        // Flat map reply with matching ExperienceID succeeds.
        val matchedFlat = ExperienceProtocol.parseExperienceSummary(
            raw = mapOf(
                "ExperienceID" to requestedId,
                "name" to "Flat Experience",
            ),
            requestedExperienceId = requestedId,
        )
        assertNotNull(matchedFlat)
        assertEquals(requestedId, matchedFlat!!.experienceId)
        assertEquals("Flat Experience", matchedFlat.name)
    }

    @Test
    fun sessionKeepsRawPromptOnMismatchedExperienceInfoAndBackfillsOwnerNames() = runBlocking {
        FakeSim().use { sim ->
            val sc = testScope()
            val eq = ScriptedEventQueue()
            val expMismatch = UUID.fromString("10000000-0000-0000-0000-000000000010")
            val expWrong = UUID.fromString("10000000-0000-0000-0000-000000000099")
            val expBackfill = UUID.fromString("10000000-0000-0000-0000-000000000011")
            val ownerId = UUID.fromString("20000000-0000-0000-0000-000000000011")

            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://caps.test/eq",
                                "GetExperienceInfo" to "http://caps.test/exp-info",
                                "UpdateAgentExperiences" to "http://caps.test/exp-update",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.endsWith("/eq") -> eq.pollResponse()

                    url.startsWith("http://caps.test/exp-info") && url.contains(expMismatch.toString()) -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "experience_keys" to listOf(
                                    mapOf(
                                        "public_id" to expWrong,
                                        "name" to "Spoofed Experience",
                                        "description" to "Wrong metadata",
                                        "owner_name" to "Spoof Owner",
                                    ),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.startsWith("http://caps.test/exp-info") && url.contains(expBackfill.toString()) -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "experience_keys" to listOf(
                                    mapOf(
                                        "public_id" to expBackfill,
                                        "name" to "Skyrail Transit",
                                        "description" to "Automated skyrail experience.",
                                        "agent_id" to ownerId,
                                    ),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val s = createTestViewerSession(http = http, scope = sc)
            try {
                s.connect(testLogin(sim.socket.localPort, sim.agent, "http://caps.test/seed"))

                // 1. Mismatched GetExperienceInfo reply keeps raw prompt with original UUID and object name.
                eq.enqueue(
                    mapOf(
                        "message" to "ExperiencePermissionRequest",
                        "body" to mapOf(
                            "experience_id" to expMismatch,
                            "object_name" to "Raw Portal Prim",
                        ),
                    ),
                )
                val rawPrompt = s.experiencePermissions.awaitStateValue(what = "raw experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expMismatch }
                }

                // 2. Prompt enriched with ownerId but blank ownerName starts with dash placeholder, then backfills.
                eq.enqueue(
                    mapOf(
                        "message" to "ExperiencePermissionRequest",
                        "body" to mapOf(
                            "experience_id" to expBackfill,
                            "object_name" to "Skyrail Gate",
                        ),
                    ),
                )
                val enrichedBeforeName = s.experiencePermissions.awaitStateValue(what = "enriched experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expBackfill && it.summary != null }
                }
                assertEquals("Skyrail Transit", enrichedBeforeName.displayTitle)
                assertEquals(ownerId, enrichedBeforeName.ownerId)

                // Verify mismatched prompt still has null summary and original object name.
                val mismatchAfter = s.experiencePermissions.value.first { it.experienceId == expMismatch }
                assertNull("Mismatched GetExperienceInfo must not attach wrong summary", mismatchAfter.summary)
                assertEquals("Raw Portal Prim", mismatchAfter.displayTitle)
                assertEquals(expMismatch, rawPrompt.experienceId)

                val notifBeforeName = s.notifications.awaitStateValue(what = "experience notification created") { list ->
                    list.firstOrNull {
                        it.kind == NotificationKind.EXPERIENCE_PERMISSION &&
                            it.referenceId == s.experiencePermissionRefId(enrichedBeforeName) &&
                            it.title == "Skyrail Transit"
                    }
                }

                // FakeSim replies asynchronously to requestNames(listOf(ownerId)) with UUIDNameReply ("Pal Friendly"),
                // which triggers applyAvatarNameUpdates to backfill both the prompt and the Notification Center card.
                val backfilledPrompt = s.experiencePermissions.awaitStateValue(what = "backfilled experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expBackfill && it.displayOwner != "—" }
                }
                assertEquals("Pal Friendly", backfilledPrompt.ownerName)
                assertEquals("Pal Friendly", backfilledPrompt.summary?.ownerName)
                assertEquals("Pal Friendly", backfilledPrompt.displayOwner)

                val backfilledNotif = s.notifications.awaitStateValue(what = "backfilled experience notification") { list ->
                    list.firstOrNull {
                        it.id == notifBeforeName.id && it.subtitle.contains("Owner: Pal Friendly")
                    }
                }
                assertFalse("Dash placeholder must be replaced", backfilledNotif.subtitle.contains("Owner: —"))
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun sessionEnrichesExperiencePromptAndHandlesAllowBlockIgnoreErrorAndExperienceMessage() = runBlocking {
        FakeSim().use { sim ->
            val sc = testScope()
            val eq = ScriptedEventQueue()
            val expAllow = UUID.fromString("10000000-0000-0000-0000-000000000001")
            val expBlock = UUID.fromString("10000000-0000-0000-0000-000000000002")
            val expIgnore = UUID.fromString("10000000-0000-0000-0000-000000000003")
            val ownerId = UUID.fromString("20000000-0000-0000-0000-000000000001")

            val updatePosts = CopyOnWriteArrayList<Map<String, Any?>>()
            val nextUpdateStatus = AtomicInteger(200)

            val http = FakeHttp { url, body ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://caps.test/eq",
                                "GetExperienceInfo" to "http://caps.test/exp-info",
                                "UpdateAgentExperiences" to "http://caps.test/exp-update",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.endsWith("/eq") -> eq.pollResponse()

                    url.startsWith("http://caps.test/exp-info") && url.contains(expAllow.toString()) -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "experience_keys" to listOf(
                                    mapOf(
                                        "public_id" to expAllow,
                                        "name" to "Portal Hub Experience",
                                        "description" to "Teleports and temporary HUDs in Welcome Hub.",
                                        "agent_id" to ownerId,
                                        "owner_name" to "Governor Linden",
                                    ),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.startsWith("http://caps.test/exp-info") -> HttpResponse(503, ByteArray(0))

                    url == "http://caps.test/exp-update" -> {
                        val status = nextUpdateStatus.get()
                        if (status in 200..299 && body.isNotEmpty()) {
                            Llsd.parseXml(body).asLlsdMap()?.let { updatePosts.add(it) }
                        }
                        HttpResponse(status, Llsd.toXml(mapOf("ok" to (status in 200..299))).toByteArray(Charsets.UTF_8))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val s = createTestViewerSession(http = http, scope = sc)
            try {
                s.connect(testLogin(sim.socket.localPort, sim.agent, "http://caps.test/seed"))

                // 1. ExperiencePermissionRequest enriched via GetExperienceInfo -> ALLOW
                eq.enqueue(
                    mapOf(
                        "message" to "ExperiencePermissionRequest",
                        "body" to mapOf(
                            "experience_id" to expAllow,
                            "object_name" to "Welcome Teleporter",
                        ),
                    ),
                )
                val enriched = s.experiencePermissions.awaitStateValue(what = "enriched experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expAllow && it.summary != null }
                }
                assertEquals("Portal Hub Experience", enriched.displayTitle)
                assertEquals("Governor Linden", enriched.displayOwner)
                assertEquals("Teleports and temporary HUDs in Welcome Hub.", enriched.displayDescription)

                val linkedNotif = s.notifications.awaitStateValue(what = "enriched experience notification") { list ->
                    list.firstOrNull {
                        it.kind == NotificationKind.EXPERIENCE_PERMISSION &&
                            it.referenceId == s.experiencePermissionRefId(enriched) &&
                            it.title == "Portal Hub Experience"
                    }
                }
                assertEquals(NotificationStatus.UNREAD, linkedNotif.status)

                // HTTP 500 keeps the prompt actionable and returns failure
                nextUpdateStatus.set(500)
                val failedAllow = s.answerExperiencePermission(enriched, ExperiencePermissionDecision.ALLOW)
                assertTrue("HTTP 500 must fail answerExperiencePermission", failedAllow.isFailure)
                assertTrue(
                    "Prompt must stay actionable after HTTP error",
                    s.experiencePermissions.value.any { it.experienceId == expAllow },
                )

                // HTTP 200 succeeds, removes prompt, resolves notification, and logs nearby chat
                nextUpdateStatus.set(200)
                val okAllow = s.answerExperiencePermission(enriched, ExperiencePermissionDecision.ALLOW)
                assertTrue(okAllow.isSuccess)
                assertFalse(s.experiencePermissions.value.any { it.experienceId == expAllow })
                assertEquals(listOf(expAllow), updatePosts.last()["allowed"].asLlsdList())
                assertTrue(
                    s.chat.value.any { it.text.contains("[Experience Permissions] Allowed Portal Hub Experience") },
                )
                val resolvedAllow = s.notifications.value.first { it.id == linkedNotif.id }
                assertEquals(NotificationStatus.RESOLVED, resolvedAllow.status)
                assertEquals("Allowed", resolvedAllow.resolutionSummary)

                // 2. Fallback when GetExperienceInfo fails (HTTP 503) -> BLOCK
                eq.enqueue(
                    mapOf(
                        "message" to "ExperiencePermissionRequest",
                        "body" to mapOf(
                            "experience_id" to expBlock,
                            "object_name" to "Untrusted Trap",
                        ),
                    ),
                )
                val fallbackPrompt = s.experiencePermissions.awaitStateValue(what = "fallback experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expBlock }
                }
                assertEquals("Untrusted Trap", fallbackPrompt.displayTitle)
                val okBlock = s.answerExperiencePermission(fallbackPrompt, ExperiencePermissionDecision.BLOCK)
                assertTrue(okBlock.isSuccess)
                assertEquals(listOf(expBlock), updatePosts.last()["blocked"].asLlsdList())
                assertFalse(s.experiencePermissions.value.any { it.experienceId == expBlock })

                // 3. IGNORE dismisses locally without posting to UpdateAgentExperiences
                val postsBeforeIgnore = updatePosts.size
                eq.enqueue(
                    mapOf(
                        "message" to "ExperiencePermissionRequest",
                        "body" to mapOf(
                            "experience_id" to expIgnore,
                            "object_name" to "Temporary Greeter",
                        ),
                    ),
                )
                val ignorePrompt = s.experiencePermissions.awaitStateValue(what = "ignore experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expIgnore }
                }
                val okIgnore = s.answerExperiencePermission(ignorePrompt, ExperiencePermissionDecision.IGNORE)
                assertTrue(okIgnore.isSuccess)
                assertEquals(postsBeforeIgnore, updatePosts.size)
                assertFalse(s.experiencePermissions.value.any { it.experienceId == expIgnore })
                val dismissedIgnore = s.notifications.value.first {
                    it.referenceId == s.experiencePermissionRefId(ignorePrompt)
                }
                assertEquals(NotificationStatus.DISMISSED, dismissedIgnore.status)
                assertEquals("Ignored", dismissedIgnore.resolutionSummary)

                // 4. ExperienceMessage surfaces in nearby chat and simulator alerts
                eq.enqueue(
                    mapOf(
                        "message" to "ExperienceMessage",
                        "body" to mapOf(
                            "Message" to "Experience portal is currently paused.",
                            "experience_name" to "Portal Hub Experience",
                        ),
                    ),
                )
                val expAlert = s.notifications.awaitStateValue(what = "ExperienceMessage alert") { list ->
                    list.firstOrNull {
                        it.kind == NotificationKind.SIMULATOR_ALERT &&
                            it.body == "Experience portal is currently paused."
                    }
                }
                assertEquals("Portal Hub Experience", expAlert.subtitle)
                assertTrue(s.chat.value.any { it.text.contains("Experience portal is currently paused.") })
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun parseAgentExperiencesAndEncodeForgetAllowBlockPayloads() {
        val expA = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val expB = UUID.fromString("bbbbbbbb-1111-2222-3333-444444444444")
        val expC = UUID.fromString("cccccccc-1111-2222-3333-444444444444")

        val canonical = ExperienceProtocol.parseAgentExperiences(
            mapOf(
                "experiences" to listOf(expA, expA.toString(), UUID(0L, 0L), "not-a-uuid", expB.toString()),
                "blocked" to listOf(expC, UUID(0L, 0L)),
            ),
        )
        assertNotNull(canonical)
        assertEquals(listOf(expA, expB), canonical!!.allowed)
        assertEquals(listOf(expC), canonical.blocked)

        val alias = ExperienceProtocol.parseAgentExperiences(
            mapOf(
                "allowed" to listOf(expA.toString()),
                "blocked_experiences" to listOf(expB.toString()),
            ),
        )
        assertNotNull(alias)
        assertEquals(listOf(expA), alias!!.allowed)
        assertEquals(listOf(expB), alias.blocked)

        assertNull(ExperienceProtocol.parseAgentExperiences("invalid"))

        val forgetMap = Llsd.parseXml(
            ExperienceProtocol.encodeUpdateAgentExperiencesPayload(expA, AgentExperienceAction.FORGET),
        ).asLlsdMap()
        assertEquals(listOf(expA), forgetMap?.get("forget").asLlsdList())
        assertNull(forgetMap?.get("allowed"))
        assertNull(forgetMap?.get("blocked"))

        val allowMap = Llsd.parseXml(
            ExperienceProtocol.encodeUpdateAgentExperiencesPayload(expB, AgentExperienceAction.ALLOW),
        ).asLlsdMap()
        assertEquals(listOf(expB), allowMap?.get("allowed").asLlsdList())

        val blockMap = Llsd.parseXml(
            ExperienceProtocol.encodeUpdateAgentExperiencesPayload(expC, AgentExperienceAction.BLOCK),
        ).asLlsdMap()
        assertEquals(listOf(expC), blockMap?.get("blocked").asLlsdList())
    }

    @Test
    fun buildGetExperienceInfoBatchUrlAndParseExperienceSummaries() {
        val expA = UUID.fromString("11111111-aaaa-bbbb-cccc-000000000001")
        val expB = UUID.fromString("11111111-aaaa-bbbb-cccc-000000000002")
        val expSpoof = UUID.fromString("11111111-aaaa-bbbb-cccc-000000000099")

        val batchUrl = ExperienceProtocol.buildGetExperienceInfoBatchUrl(
            capUrl = "https://sim.example/cap/exp-info",
            experienceIds = listOf(expA, expA, UUID(0L, 0L), expB),
        )
        assertEquals(
            "https://sim.example/cap/exp-info?experience_id=$expA&experience_id=$expB",
            batchUrl,
        )

        val batchUrlWithExistingQuery = ExperienceProtocol.buildGetExperienceInfoBatchUrl(
            capUrl = "https://sim.example/cap/exp-info?foo=1",
            experienceIds = listOf(expA),
        )
        assertEquals(
            "https://sim.example/cap/exp-info?foo=1&experience_id=$expA",
            batchUrlWithExistingQuery,
        )

        val summaries = ExperienceProtocol.parseExperienceSummaries(
            raw = mapOf(
                "experience_keys" to listOf(
                    mapOf(
                        "public_id" to expA,
                        "name" to "General Adventure",
                        "description" to "PG quest",
                        "maturity" to 13,
                        "slurl" to "secondlife://Welcome%20Hub/128/128/25",
                    ),
                    mapOf(
                        "public_id" to expSpoof,
                        "name" to "Spoofed",
                        "description" to "Should be rejected",
                        "maturity" to 42,
                    ),
                    mapOf(
                        "ExperienceID" to expB.toString(),
                        "name" to "Moderate Venue",
                        "maturity" to 21,
                    ),
                ),
            ),
            requestedExperienceIds = listOf(expA, expB),
        )
        assertEquals(2, summaries.size)
        assertEquals(expA, summaries[0].experienceId)
        assertEquals("General", summaries[0].maturityLabel)
        assertEquals("secondlife://Welcome%20Hub/128/128/25", summaries[0].slurl)
        assertEquals(expB, summaries[1].experienceId)
        assertEquals("Moderate", summaries[1].maturityLabel)
    }

    @Test
    fun sessionLazySyncsAgentExperiencesCachesSummariesReusesOnPromptsAndClearsOnDisconnect() = runBlocking {
        FakeSim().use { sim ->
            val sc = testScope()
            val eq = ScriptedEventQueue()
            val expAllowed = UUID.fromString("30000000-0000-0000-0000-000000000001")
            val expBlocked = UUID.fromString("30000000-0000-0000-0000-000000000002")
            val expLiveNew = UUID.fromString("30000000-0000-0000-0000-000000000003")
            val ownerId = UUID.fromString("40000000-0000-0000-0000-000000000001")

            val agentExpHits = AtomicInteger(0)
            val expInfoHits = AtomicInteger(0)
            val updatePosts = CopyOnWriteArrayList<Map<String, Any?>>()
            val nextUpdateStatus = AtomicInteger(200)

            val http = FakeHttp { url, body ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://caps.test/eq",
                                "AgentExperiences" to "http://caps.test/agent-exp",
                                "GetExperienceInfo" to "http://caps.test/exp-info",
                                "UpdateAgentExperiences" to "http://caps.test/exp-update",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    url.endsWith("/eq") -> eq.pollResponse()

                    url == "http://caps.test/agent-exp" -> {
                        val _ = agentExpHits.incrementAndGet()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "experiences" to listOf(expAllowed),
                                    "blocked" to listOf(expBlocked),
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    }

                    url.startsWith("http://caps.test/exp-info") -> {
                        val _ = expInfoHits.incrementAndGet()
                        val keys = buildList<Map<String, Any?>> {
                            if (url.contains(expAllowed.toString())) {
                                add(
                                    mapOf(
                                        "public_id" to expAllowed,
                                        "name" to "Skyrail Network",
                                        "description" to "Fast transit across regions.",
                                        "agent_id" to ownerId,
                                        "maturity" to 13,
                                        "slurl" to "secondlife://Skyrail/128/128/30",
                                    ),
                                )
                            }
                            if (url.contains(expBlocked.toString())) {
                                add(
                                    mapOf(
                                        "public_id" to expBlocked,
                                        "name" to "Noisy Club HUD",
                                        "description" to "Venue HUD.",
                                        "owner_name" to "Club Host",
                                        "maturity" to 21,
                                    ),
                                )
                            }
                            if (url.contains(expLiveNew.toString())) {
                                add(
                                    mapOf(
                                        "public_id" to expLiveNew,
                                        "name" to "Live Quest",
                                        "description" to "Interactive quest.",
                                        "owner_name" to "Quest Master",
                                        "maturity" to 13,
                                    ),
                                )
                            }
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("experience_keys" to keys)).toByteArray(Charsets.UTF_8),
                        )
                    }

                    url == "http://caps.test/exp-update" -> {
                        val status = nextUpdateStatus.get()
                        if (status in 200..299 && body.isNotEmpty()) {
                            Llsd.parseXml(body).asLlsdMap()?.let { updatePosts.add(it) }
                        }
                        HttpResponse(status, Llsd.toXml(mapOf("ok" to (status in 200..299))).toByteArray(Charsets.UTF_8))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val s = createTestViewerSession(http = http, scope = sc)
            try {
                s.connect(testLogin(sim.socket.localPort, sim.agent, "http://caps.test/seed"))

                // 1. Lazy sync: AgentExperiences must NOT be fetched at login.
                val initial = s.agentExperiences.awaitStateValue(what = "experience caps available") {
                    it.takeIf { st -> st.capabilitiesAvailable && st.canManage }
                }
                assertFalse(initial.loaded)
                assertEquals(0, agentExpHits.get())
                assertEquals(0, expInfoHits.get())

                // 2. First refresh fetches AgentExperiences once and batch-fetches uncached summaries once.
                val refresh1 = s.refreshAgentExperiences(force = false)
                assertTrue(refresh1.isSuccess)
                assertEquals(1, agentExpHits.get())
                assertEquals(1, expInfoHits.get())
                assertEquals(listOf(expAllowed), s.agentExperiences.value.allowedIds)
                assertEquals(listOf(expBlocked), s.agentExperiences.value.blockedIds)
                assertEquals("Skyrail Network", s.agentExperiences.value.summaries[expAllowed]?.name)
                assertEquals("Noisy Club HUD", s.agentExperiences.value.summaries[expBlocked]?.name)

                // Owner name backfill from FakeSim UUIDNameReply updates cached summary.
                val backfilledState = s.agentExperiences.awaitStateValue(what = "cached summary owner backfill") { st ->
                    st.takeIf { it.summaries[expAllowed]?.ownerName == "Pal Friendly" }
                }
                assertEquals("Pal Friendly", backfilledState.summaries[expAllowed]?.ownerName)

                // 3. Non-forced refresh reuses loaded lists and cached summaries with zero extra HTTP calls.
                val refresh2 = s.refreshAgentExperiences(force = false)
                assertTrue(refresh2.isSuccess)
                assertEquals(1, agentExpHits.get())
                assertEquals(1, expInfoHits.get())

                // 4. Repeat permission prompt for an already-cached Experience hits cache (zero GetExperienceInfo calls).
                eq.enqueue(
                    mapOf(
                        "message" to "ExperiencePermissionRequest",
                        "body" to mapOf(
                            "experience_id" to expAllowed,
                            "object_name" to "Skyrail Gate",
                        ),
                    ),
                )
                val cachedPrompt = s.experiencePermissions.awaitStateValue(what = "cached experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expAllowed }
                }
                assertNotNull(cachedPrompt.summary)
                assertEquals("Skyrail Network", cachedPrompt.displayTitle)
                assertEquals("Pal Friendly", cachedPrompt.displayOwner)
                assertEquals("Repeat prompt must reuse cached summary", 1, expInfoHits.get())

                // 5. Failed FORGET keeps entry in allowedIds.
                nextUpdateStatus.set(500)
                val failedForget = s.updateAgentExperience(expAllowed, AgentExperienceAction.FORGET)
                assertTrue(failedForget.isFailure)
                assertTrue(expAllowed in s.agentExperiences.value.allowedIds)

                // 6. Successful FORGET posts {"forget": [uuid]}, removes entry, and logs audit line.
                nextUpdateStatus.set(200)
                val okForget = s.updateAgentExperience(expAllowed, AgentExperienceAction.FORGET)
                assertTrue(okForget.isSuccess)
                assertEquals(listOf(expAllowed), updatePosts.last()["forget"].asLlsdList())
                assertFalse(expAllowed in s.agentExperiences.value.allowedIds)
                assertTrue(
                    s.chat.value.any { it.text.contains("[Experience Permissions] Forgot Skyrail Network") },
                )

                // 7. ALLOW on blocked entry moves it from blockedIds to allowedIds; BLOCK moves it back.
                val okAllow = s.updateAgentExperience(expBlocked, AgentExperienceAction.ALLOW)
                assertTrue(okAllow.isSuccess)
                assertEquals(listOf(expBlocked), updatePosts.last()["allowed"].asLlsdList())
                assertTrue(expBlocked in s.agentExperiences.value.allowedIds)
                assertFalse(expBlocked in s.agentExperiences.value.blockedIds)

                val okBlock = s.updateAgentExperience(expBlocked, AgentExperienceAction.BLOCK)
                assertTrue(okBlock.isSuccess)
                assertEquals(listOf(expBlocked), updatePosts.last()["blocked"].asLlsdList())
                assertFalse(expBlocked in s.agentExperiences.value.allowedIds)
                assertTrue(expBlocked in s.agentExperiences.value.blockedIds)

                // 8. Answering a live prompt updates cached Experience lists without manual reload.
                eq.enqueue(
                    mapOf(
                        "message" to "ExperiencePermissionRequest",
                        "body" to mapOf(
                            "experience_id" to expLiveNew,
                            "object_name" to "Quest Pedestal",
                        ),
                    ),
                )
                val livePrompt = s.experiencePermissions.awaitStateValue(what = "live new experience prompt") { queue ->
                    queue.firstOrNull { it.experienceId == expLiveNew && it.summary != null }
                }
                assertEquals(2, expInfoHits.get())
                val liveAllow = s.answerExperiencePermission(livePrompt, ExperiencePermissionDecision.ALLOW)
                assertTrue(liveAllow.isSuccess)
                assertTrue(expLiveNew in s.agentExperiences.value.allowedIds)
                assertEquals("Live Quest", s.agentExperiences.value.summaries[expLiveNew]?.name)
                assertEquals(1, agentExpHits.get())

                // 9. Logout clears Experience lists and metadata cache.
                s.logout()
                val cleared = s.agentExperiences.value
                assertTrue(cleared.allowedIds.isEmpty())
                assertTrue(cleared.blockedIds.isEmpty())
                assertTrue(cleared.summaries.isEmpty())
                assertFalse(cleared.loaded)
                assertFalse(cleared.capabilitiesAvailable)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun sessionWithoutExperienceCapsReportsUnsupportedWithoutIssuingRequests() = runBlocking {
        FakeSim().use { sim ->
            val sc = testScope()
            val eq = ScriptedEventQueue()
            val unexpectedExpCalls = AtomicInteger(0)

            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(Charsets.UTF_8),
                    )

                    url.endsWith("/eq") -> eq.pollResponse()

                    else -> {
                        val _ = unexpectedExpCalls.incrementAndGet()
                        HttpResponse(404, ByteArray(0))
                    }
                }
            }

            val s = createTestViewerSession(http = http, scope = sc)
            try {
                s.connect(testLogin(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                val refresh = s.refreshAgentExperiences(force = true)
                assertTrue(refresh.isSuccess)
                assertFalse(s.agentExperiences.value.capabilitiesAvailable)
                assertFalse(s.agentExperiences.value.canManage)
                assertEquals(0, unexpectedExpCalls.get())

                val writeResult = s.updateAgentExperience(
                    UUID.fromString("50000000-0000-0000-0000-000000000001"),
                    AgentExperienceAction.FORGET,
                )
                assertTrue(writeResult.isFailure)
                assertEquals(0, unexpectedExpCalls.get())
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun teleportPrunesNonAttachedExperiencePermissionPromptsAndExpiresNotifications() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { dest ->
                val sc = testScope()
                val eq = ScriptedEventQueue()
                val http = FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(Charsets.UTF_8),
                        )

                        url.endsWith("/eq") -> eq.pollResponse()

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val s = createTestViewerSession(http = http, scope = sc)
                try {
                    s.connect(testLogin(origin.socket.localPort, origin.agent, "http://caps.test/seed"))
                    val _ = s.capabilitiesSettled.awaitState(what = "origin capabilities settled") { it }

                    val wornAttachId = UUID.fromString("60000000-0000-4000-8000-000000000001")
                    val worldObjId = UUID.fromString("60000000-0000-4000-8000-000000000002")
                    val expWorld = UUID.fromString("60000000-0000-4000-8000-000000000011")
                    val expNullObj = UUID.fromString("60000000-0000-4000-8000-000000000012")
                    val expAttached = UUID.fromString("60000000-0000-4000-8000-000000000013")

                    s.scene.putForTest(
                        SimObject(
                            localId = 1L,
                            fullId = origin.agent,
                            parentId = 0L,
                            pcode = PCode.AVATAR,
                            attachmentPoint = 0,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 800L,
                            fullId = wornAttachId,
                            parentId = 1L,
                            pcode = PCode.PRIM,
                            attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 801L,
                            fullId = worldObjId,
                            parentId = 0L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 0,
                        ),
                    )

                    eq.enqueue(
                        mapOf(
                            "message" to "ExperiencePermissionRequest",
                            "body" to mapOf(
                                "experience_id" to expWorld,
                                "object_id" to worldObjId,
                                "object_name" to "Region Portal",
                                "experience_name" to "World Portal Experience",
                            ),
                        ),
                    )
                    eq.enqueue(
                        mapOf(
                            "message" to "ExperiencePermissionRequest",
                            "body" to mapOf(
                                "experience_id" to expNullObj,
                                "object_name" to "Unknown Source",
                                "experience_name" to "Null Object Experience",
                            ),
                        ),
                    )
                    eq.enqueue(
                        mapOf(
                            "message" to "ExperiencePermissionRequest",
                            "body" to mapOf(
                                "experience_id" to expAttached,
                                "object_id" to wornAttachId,
                                "object_name" to "Worn Quest HUD",
                                "experience_name" to "HUD Experience",
                            ),
                        ),
                    )

                    val queued = s.experiencePermissions.awaitState(what = "3 experience prompts queued") { it.size == 3 }
                    val _ = s.notifications.awaitState(what = "3 experience notifications recorded") { it.size == 3 }
                    val _ = s.unreadNotificationCount.awaitState(what = "3 unread experience notifications recorded") { it == 3 }
                    val worldRef = s.experiencePermissionRefId(queued.first { it.experienceId == expWorld })
                    val nullObjRef = s.experiencePermissionRefId(queued.first { it.experienceId == expNullObj })
                    val attachedRef = s.experiencePermissionRefId(queued.first { it.experienceId == expAttached })

                    s.enterSimulator(
                        ip = "127.0.0.1",
                        port = dest.socket.localPort,
                        seedCapability = "",
                        isRegionCrossing = false,
                        startCapabilities = false,
                    )

                    assertEquals(listOf(expAttached), s.experiencePermissions.value.map { it.experienceId })
                    assertEquals(1, s.unreadNotificationCount.value)

                    val worldNotif = s.notifications.value.first { it.referenceId == worldRef }
                    assertEquals(NotificationKind.EXPERIENCE_PERMISSION, worldNotif.kind)
                    assertEquals(NotificationStatus.EXPIRED, worldNotif.status)
                    assertEquals("Expired (left region)", worldNotif.resolutionSummary)

                    val nullObjNotif = s.notifications.value.first { it.referenceId == nullObjRef }
                    assertEquals(NotificationKind.EXPERIENCE_PERMISSION, nullObjNotif.kind)
                    assertEquals(NotificationStatus.EXPIRED, nullObjNotif.status)
                    assertEquals("Expired (left region)", nullObjNotif.resolutionSummary)

                    val attachedNotif = s.notifications.value.first { it.referenceId == attachedRef }
                    assertEquals(NotificationStatus.UNREAD, attachedNotif.status)
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }
}
