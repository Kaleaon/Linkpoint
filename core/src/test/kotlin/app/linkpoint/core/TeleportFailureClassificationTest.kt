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
}
