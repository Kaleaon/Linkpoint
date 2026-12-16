package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportMessages
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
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

/**
 * Regression tests for GitHub issue #581:
 * Landmark teleport (`TeleportLandmarkRequest` -> `sending_landmark` -> `resolving`)
 * receiving `TeleportFailed` with simulator reason token `no_host`.
 */
class TeleportFailureClassificationTest {

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun login(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 12345,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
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

    @Test
    fun classifyFailureMapsNoHostAndKnownSimulatorTokensToFriendlyExpectedErrors() {
        val noHost = TeleportMessages.classifyFailure("no_host")
        assertEquals(TeleportMessages.CODE_NO_HOST, noHost.reasonCode)
        assertTrue(noHost.expectedUserError)
        assertFalse("Must not expose raw no_host token", noHost.message.contains("no_host"))
        assertTrue(noHost.message.contains("offline", ignoreCase = true))

        val regionFull = TeleportMessages.classifyFailure("region_full")
        assertEquals(TeleportMessages.CODE_REGION_FULL, regionFull.reasonCode)
        assertTrue(regionFull.expectedUserError)

        val proseFull = TeleportMessages.classifyFailure("Destination region is full")
        assertNull(proseFull.reasonCode)
        assertTrue(proseFull.expectedUserError)
        assertEquals("Destination region is full", proseFull.message)

        val unknown = TeleportMessages.classifyFailure("Unexpected internal sim failure 0x42")
        assertNull(unknown.reasonCode)
        assertFalse(unknown.expectedUserError)
        assertEquals("Unexpected internal sim failure 0x42", unknown.message)
    }

    @Test
    fun classifyFailureMapsInvalidTportAndOtherCanonicalTokensToFriendlyExpectedErrors() {
        val invalidTport = TeleportMessages.classifyFailure("invalid_tport")
        assertEquals(TeleportMessages.CODE_INVALID_TELEPORT, invalidTport.reasonCode)
        assertTrue(invalidTport.expectedUserError)
        assertFalse("Must not expose raw invalid_tport token", invalidTport.message.contains("invalid_tport"))

        val invalidAlias = TeleportMessages.classifyFailure("INVALID-TELEPORT")
        assertEquals(TeleportMessages.CODE_INVALID_TELEPORT, invalidAlias.reasonCode)
        assertTrue(invalidAlias.expectedUserError)

        val noResponse = TeleportMessages.classifyFailure("no_response")
        assertEquals(TeleportMessages.CODE_NO_RESPONSE, noResponse.reasonCode)
        assertTrue(noResponse.expectedUserError)
        assertFalse(noResponse.message.contains("no_response"))

        val couldntStart = TeleportMessages.classifyFailure("couldnt_start_teleport")
        assertEquals(TeleportMessages.CODE_COULDNT_START, couldntStart.reasonCode)
        assertTrue(couldntStart.expectedUserError)
        assertFalse(couldntStart.message.contains("couldnt_start_teleport"))

        val tooMany = TeleportMessages.classifyFailure("too_many_requests")
        assertEquals(TeleportMessages.CODE_TOO_MANY_REQUESTS, tooMany.reasonCode)
        assertTrue(tooMany.expectedUserError)
        assertFalse(tooMany.message.contains("too_many_requests"))

        val noHome = TeleportMessages.classifyFailure("no_home")
        assertEquals(TeleportMessages.CODE_NO_HOME, noHome.reasonCode)
        assertTrue(noHome.expectedUserError)
        assertFalse(noHome.message.contains("no_home"))
    }

    @Test
    fun formatProgressTranslatesRawSimulatorTokensAndPreservesProse() {
        assertEquals("Sending landmark…", TeleportMessages.formatProgress("sending_landmark"))
        assertEquals("Resolving destination…", TeleportMessages.formatProgress("resolving"))
        assertEquals("Sending home…", TeleportMessages.formatProgress("sending_home"))
        assertEquals("Sending to destination.", TeleportMessages.formatProgress("Sending to destination."))
    }

    @Test
    fun udpTeleportFailedFallsBackToAlertInfoMessageWhenReasonIsBlank() {
        val payload = WireWriter()
            .uuid(UUID.randomUUID())
            .str1("") // blank Info.Reason
            .u8(1) // AlertInfo count = 1
            .str1("no_host") // AlertInfo[0].Message
            .str1("") // AlertInfo[0].ExtraParams
            .toByteArray()
        val decoded = Messages.parse(Msg.TeleportFailed, payload)
        assertTrue(decoded is Incoming.TeleportFailed)
        assertEquals("no_host", (decoded as Incoming.TeleportFailed).reason)
    }

    @Test
    fun landmarkTeleportReceivingUdpNoHostSurfacesFriendlyErrorAndMarksExpectedUserError(): Unit = runBlocking {
        FakeSim("Neverdol", 1000, 1001).use { sim ->
            val sc = scope()
            val eqHang = CompletableDeferred<HttpResponse>()
            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/neverdol/eq")).toByteArray(),
                    )

                    url.endsWith("/eq") -> eqHang.await()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = ViewerSession(
                http = http,
                scope = sc,
                teleportTimeoutMs = 5_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = session.notices.recordIn(sc)
            try {
                session.connect(login(sim, "http://caps.test/neverdol/seed"))
                val _ = session.region.awaitStateValue(what = "Neverdol region") { it?.takeIf { r -> r.name == "Neverdol" } }

                val landmarkAssetId = UUID.randomUUID()
                session.teleportToLandmark(landmarkAssetId, "Offline Plaza")
                val requestedId = sim.awaitState(what = "landmark request") { it.landmarkRequests.firstOrNull() }
                assertEquals(landmarkAssetId, requestedId)

                sim.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                sim.inject(
                    Outgoing(
                        Msg.TeleportProgress,
                        WireWriter().uuid(sim.agent).u32(0).str1("sending_landmark").toByteArray(),
                        true,
                    ),
                )
                val _ = notices.awaitStateValue(what = "sending_landmark progress") { list ->
                    list.filterIsInstance<ViewerNotice.Teleport>()
                        .firstOrNull { it.text == "Sending landmark…" }
                }

                sim.inject(
                    Outgoing(
                        Msg.TeleportProgress,
                        WireWriter().uuid(sim.agent).u32(0).str1("resolving").toByteArray(),
                        true,
                    ),
                )
                val _ = notices.awaitStateValue(what = "resolving progress") { list ->
                    list.filterIsInstance<ViewerNotice.Teleport>()
                        .firstOrNull { it.text == "Resolving destination…" }
                }

                sim.inject(
                    Outgoing(
                        Msg.TeleportFailed,
                        WireWriter().uuid(sim.agent).str1("no_host").toByteArray(),
                        true,
                    ),
                )

                val err = notices.awaitStateValue(timeoutMs = 3_000, what = "TeleportFailed no_host notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                }
                assertTrue("Notice must start with Teleport failed:", err.text.startsWith("Teleport failed: "))
                assertFalse("Notice must not expose raw no_host token: ${err.text}", err.text.contains("no_host"))
                assertTrue("no_host must be marked as expectedUserError", err.expectedUserError)
                assertEquals(TeleportMessages.CODE_NO_HOST, err.reasonCode)

                val tp = session.teleportSession.value
                assertNotNull(tp)
                assertEquals(TeleportPhase.FAILED, tp?.phase)
                assertEquals(TeleportMessages.CODE_NO_HOST, tp?.reasonCode)
                assertFalse("Status text must not expose raw no_host", tp?.statusText.orEmpty().contains("no_host"))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertEquals("Neverdol", session.region.value?.name)
            } finally {
                eqHang.cancel()
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun eventQueueTeleportFailedWithBlankReasonFallsBackToAlertInfoNoHost(): Unit = runBlocking {
        FakeSim("Neverdol", 1000, 1001).use { sim ->
            val sc = scope()
            val eqEvents = ScriptedEventQueue()
            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/neverdol/eq")).toByteArray(),
                    )

                    url.endsWith("/eq") -> eqEvents.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = ViewerSession(
                http = http,
                scope = sc,
                teleportTimeoutMs = 5_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = session.notices.recordIn(sc)
            try {
                session.connect(login(sim, "http://caps.test/neverdol/seed"))
                val _ = session.region.awaitStateValue(what = "Neverdol region") { it?.takeIf { r -> r.name == "Neverdol" } }
                val _ = session.capabilities.awaitStateValue(what = "EventQueueGet") { it["EventQueueGet"] }

                session.teleportToLandmark(UUID.randomUUID(), "Offline Plaza")
                val _ = sim.awaitState(what = "landmark request") { it.landmarkRequests.firstOrNull() }

                eqEvents.add(
                    mapOf(
                        "message" to "TeleportFailed",
                        "body" to mapOf(
                            "Info" to listOf(
                                mapOf(
                                    "AgentID" to sim.agent,
                                    "Reason" to "",
                                ),
                            ),
                            "AlertInfo" to listOf(
                                mapOf(
                                    "Message" to "no_host",
                                    "ExtraParams" to "",
                                ),
                            ),
                        ),
                    ),
                )

                val err = notices.awaitStateValue(timeoutMs = 3_000, what = "EventQueue no_host error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                }
                assertEquals(TeleportMessages.CODE_NO_HOST, err.reasonCode)
                assertTrue(err.expectedUserError)
                assertFalse("Notice must not expose raw no_host", err.text.contains("no_host"))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    /**
     * Regression test for GitHub issue #850:
     * Connect to Neverdol, complete a landmark teleport to Kenophobe, then initiate a second
     * landmark teleport from Kenophobe that receives `TeleportFailed` with `invalid_tport`.
     * Verifies the post-crossing `TeleportLandmarkRequest` is delivered cleanly on the new
     * region circuit and that `invalid_tport` is classified as an expected user error with a
     * friendly message and canonical `reasonCode`.
     */
    @Test
    fun postCrossingLandmarkTeleportReceivingInvalidTportSurfacesFriendlyExpectedError(): Unit = runBlocking {
        FakeSim("Neverdol", 1000, 1001).use { neverdol ->
            FakeSim("Kenophobe", 1002, 1001).use { kenophobe ->
                val sc = scope()
                val neverdolEq = ScriptedEventQueue()
                val kenophobeEqHang = CompletableDeferred<HttpResponse>()
                val http = FakeHttp { url, _ ->
                    when {
                        url.endsWith("/neverdol/seed") -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/neverdol/eq")).toByteArray(),
                        )

                        url.endsWith("/neverdol/eq") -> neverdolEq.pollResponse()

                        url.endsWith("/kenophobe/seed") -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/kenophobe/eq")).toByteArray(),
                        )

                        url.endsWith("/kenophobe/eq") -> kenophobeEqHang.await()

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
                val session = ViewerSession(
                    http = http,
                    scope = sc,
                    teleportTimeoutMs = 5_000L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                val notices = session.notices.recordIn(sc)
                try {
                    session.connect(login(neverdol, "http://caps.test/neverdol/seed"))
                    val _ = session.region.awaitStateValue(what = "Neverdol region") { it?.takeIf { r -> r.name == "Neverdol" } }
                    val _ = session.capabilities.awaitStateValue(what = "Neverdol EventQueueGet") { it["EventQueueGet"] }

                    val firstLandmarkId = UUID.randomUUID()
                    session.teleportToLandmark(firstLandmarkId, "Kenophobe")
                    val firstReq = neverdol.awaitState(what = "first landmark request") { it.landmarkRequests.firstOrNull() }
                    assertEquals(firstLandmarkId, firstReq)

                    neverdolEq.add(
                        mapOf(
                            "message" to "TeleportFinish",
                            "body" to mapOf(
                                "Info" to listOf(
                                    mapOf(
                                        "SimIP" to byteArrayOf(127, 0, 0, 1),
                                        "SimPort" to kenophobe.socket.localPort,
                                        "SeedCapability" to "http://caps.test/kenophobe/seed",
                                        "CircuitCode" to 12345,
                                    ),
                                ),
                            ),
                        ),
                    )
                    val _ = session.region.awaitStateValue(timeoutMs = 5_000, what = "Kenophobe region") {
                        it?.takeIf { r -> r.name == "Kenophobe" }
                    }
                    session.teleportSession.awaitStateValue(timeoutMs = 3_000, what = "first teleport cleared") {
                        if (it == null) Unit else null
                    }

                    val secondLandmarkId = UUID.randomUUID()
                    session.teleportToLandmark(secondLandmarkId, "Second Landmark")
                    val secondReq = kenophobe.awaitState(what = "second landmark request on Kenophobe") {
                        it.landmarkRequests.firstOrNull()
                    }
                    assertEquals(secondLandmarkId, secondReq)

                    kenophobe.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                    kenophobe.inject(
                        Outgoing(
                            Msg.TeleportProgress,
                            WireWriter().uuid(kenophobe.agent).u32(0).str1("sending_landmark").toByteArray(),
                            true,
                        ),
                    )
                    kenophobe.inject(
                        Outgoing(
                            Msg.TeleportProgress,
                            WireWriter().uuid(kenophobe.agent).u32(0).str1("resolving").toByteArray(),
                            true,
                        ),
                    )
                    kenophobe.inject(
                        Outgoing(
                            Msg.TeleportFailed,
                            WireWriter().uuid(kenophobe.agent).str1("invalid_tport").toByteArray(),
                            true,
                        ),
                    )

                    val err = notices.awaitStateValue(timeoutMs = 3_000, what = "TeleportFailed invalid_tport notice") { list ->
                        list.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                    }
                    assertTrue("Notice must start with Teleport failed:", err.text.startsWith("Teleport failed: "))
                    assertFalse("Notice must not expose raw invalid_tport token: ${err.text}", err.text.contains("invalid_tport"))
                    assertTrue("invalid_tport must be marked as expectedUserError", err.expectedUserError)
                    assertEquals(TeleportMessages.CODE_INVALID_TELEPORT, err.reasonCode)

                    val tp = session.teleportSession.value
                    assertNotNull(tp)
                    assertEquals(TeleportPhase.FAILED, tp?.phase)
                    assertEquals(TeleportMessages.CODE_INVALID_TELEPORT, tp?.reasonCode)
                    assertFalse("Status text must not expose raw invalid_tport", tp?.statusText.orEmpty().contains("invalid_tport"))
                    assertEquals(ConnectionState.CONNECTED, session.state.value)
                    assertEquals("Kenophobe", session.region.value?.name)
                } finally {
                    kenophobeEqHang.cancel()
                    session.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun classifyFailureMapsNoaccessTportAndRemainingCanonicalTokensToFriendlyExpectedErrors() {
        for (token in listOf(
            "noaccess_tport",
            "NOACCESS_TPORT",
            "noaccess-tport",
            "no_access_tport",
            "estate_banned",
            "parcel_banned",
            "parcel_access_denied",
            "region_access_denied",
            "estate_access_denied",
            "god_only",
            "linden_only",
        )) {
            val classified = TeleportMessages.classifyFailure(token)
            assertEquals("Token $token should map to CODE_ACCESS_DENIED", TeleportMessages.CODE_ACCESS_DENIED, classified.reasonCode)
            assertTrue("Token $token must be marked expectedUserError", classified.expectedUserError)
            assertFalse("Must not expose raw token $token", classified.message.contains(token, ignoreCase = true))
        }

        val parcelFull = TeleportMessages.classifyFailure("parcel_full")
        assertEquals(TeleportMessages.CODE_PARCEL_FULL, parcelFull.reasonCode)
        assertTrue(parcelFull.expectedUserError)
        assertFalse(parcelFull.message.contains("parcel_full"))

        val regionRestarting = TeleportMessages.classifyFailure("region_restarting")
        assertEquals(TeleportMessages.CODE_REGION_RESTARTING, regionRestarting.reasonCode)
        assertTrue(regionRestarting.expectedUserError)
        assertFalse(regionRestarting.message.contains("region_restarting"))

        val sitting = TeleportMessages.classifyFailure("cannot_teleport_while_sitting")
        assertEquals(TeleportMessages.CODE_CANNOT_TELEPORT_SITTING, sitting.reasonCode)
        assertTrue(sitting.expectedUserError)
        assertFalse(sitting.message.contains("cannot_teleport_while_sitting"))

        assertEquals(TeleportMessages.CODE_COULDNT_START, TeleportMessages.classifyFailure("cant_tport_initiate").reasonCode)
        assertEquals(TeleportMessages.CODE_IN_PROGRESS, TeleportMessages.classifyFailure("busy_tport").reasonCode)
        assertEquals(TeleportMessages.CODE_TOO_MANY_REQUESTS, TeleportMessages.classifyFailure("toofast_tport").reasonCode)
        assertEquals(TeleportMessages.CODE_PAYMENT_INFO_REQUIRED, TeleportMessages.classifyFailure("no_payment_info").reasonCode)
        assertEquals(TeleportMessages.CODE_MATURITY_RESTRICTED, TeleportMessages.classifyFailure("adult_only").reasonCode)
        assertEquals(TeleportMessages.CODE_LANDMARK_NOT_FOUND, TeleportMessages.classifyFailure("invalid_landmark").reasonCode)
        assertEquals(TeleportMessages.CODE_NO_HOST, TeleportMessages.classifyFailure("region_not_found").reasonCode)

        val slAccessProse = TeleportMessages.classifyFailure("Sorry, you do not have access to that teleport destination.")
        assertNull(slAccessProse.reasonCode)
        assertTrue(slAccessProse.expectedUserError)
    }

    /**
     * Regression test for GitHub issue #912:
     * Receiving `TeleportFailed` with canonical Second Life server denial token `noaccess_tport`
     * must classify as `CODE_ACCESS_DENIED` with `expectedUserError = true` and a friendly
     * message without exposing the raw `noaccess_tport` token.
     */
    @Test
    fun teleportReceivingNoaccessTportSurfacesFriendlyExpectedAccessDeniedError(): Unit = runBlocking {
        FakeSim("Blossom Bay", 1000, 1001).use { sim ->
            val sc = scope()
            val eqHang = CompletableDeferred<HttpResponse>()
            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/blossom/eq")).toByteArray(),
                    )

                    url.endsWith("/eq") -> eqHang.await()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val session = ViewerSession(
                http = http,
                scope = sc,
                teleportTimeoutMs = 5_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = session.notices.recordIn(sc)
            try {
                session.connect(login(sim, "http://caps.test/seed"))
                val _ = session.region.awaitStateValue(what = "Blossom Bay region") { it?.takeIf { r -> r.name == "Blossom Bay" } }

                val landmarkId = UUID.randomUUID()
                session.teleportToLandmark(landmarkId, "Restricted Parcel")
                val req = sim.awaitState(what = "landmark request") { it.landmarkRequests.firstOrNull() }
                assertEquals(landmarkId, req)

                sim.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                sim.inject(
                    Outgoing(
                        Msg.TeleportProgress,
                        WireWriter().uuid(sim.agent).u32(0).str1("resolving").toByteArray(),
                        true,
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.TeleportFailed,
                        WireWriter().uuid(sim.agent).str1("noaccess_tport").toByteArray(),
                        true,
                    ),
                )

                val err = notices.awaitStateValue(timeoutMs = 3_000, what = "TeleportFailed noaccess_tport notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                }
                assertTrue("Notice must start with Teleport failed:", err.text.startsWith("Teleport failed: "))
                assertFalse("Notice must not expose raw noaccess_tport token: ${err.text}", err.text.contains("noaccess_tport"))
                assertTrue("noaccess_tport must be marked as expectedUserError", err.expectedUserError)
                assertEquals(TeleportMessages.CODE_ACCESS_DENIED, err.reasonCode)

                val tp = session.teleportSession.value
                assertNotNull(tp)
                assertEquals(TeleportPhase.FAILED, tp?.phase)
                assertEquals(TeleportMessages.CODE_ACCESS_DENIED, tp?.reasonCode)
                assertFalse("Status text must not expose raw noaccess_tport", tp?.statusText.orEmpty().contains("noaccess_tport"))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
            } finally {
                eqHang.cancel()
                session.logout()
                sc.cancel()
            }
        }
    }
}
