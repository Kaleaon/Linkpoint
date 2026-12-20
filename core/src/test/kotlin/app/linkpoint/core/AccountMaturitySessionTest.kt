package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.MaturityRating
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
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

class AccountMaturitySessionTest {

    private fun baseLoginMap(
        agentAccess: String? = null,
        agentAccessMax: String? = null,
    ): Map<String, Any?> = buildMap {
        put("agent_id", UUID.randomUUID().toString())
        put("session_id", UUID.randomUUID().toString())
        put("secure_session_id", UUID.randomUUID().toString())
        put("circuit_code", 101)
        put("sim_ip", "127.0.0.1")
        put("sim_port", 9000)
        put("seed_capability", "http://sim.test/seed")
        put("first_name", "Test")
        put("last_name", "Resident")
        put("region_x", 256000)
        put("region_y", 256256)
        if (agentAccess != null) put("agent_access", agentAccess)
        if (agentAccessMax != null) put("agent_access_max", agentAccessMax)
    }

    private fun loginResultFor(
        sim: FakeSim,
        agentAccess: MaturityRating?,
        agentAccessMax: MaturityRating?,
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Maturity",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        inventorySkeleton = emptyList(),
        mfaHash = null,
        agentAccess = agentAccess,
        agentAccessMax = agentAccessMax,
        raw = emptyMap(),
    )

    @Test
    fun loginClientParseResultParsesAgentAccessAndAgentAccessMax() {
        val pgToAdult = LoginClient.parseResult(baseLoginMap(agentAccess = "PG", agentAccessMax = "A"))
        assertEquals(MaturityRating.GENERAL, pgToAdult.agentAccess)
        assertEquals(MaturityRating.ADULT, pgToAdult.agentAccessMax)

        val moderateLowercase = LoginClient.parseResult(baseLoginMap(agentAccess = " m ", agentAccessMax = "moderate"))
        assertEquals(MaturityRating.MODERATE, moderateLowercase.agentAccess)
        assertEquals(MaturityRating.MODERATE, moderateLowercase.agentAccessMax)

        val omitted = LoginClient.parseResult(baseLoginMap())
        assertNull(omitted.agentAccess)
        assertNull(omitted.agentAccessMax)

        val unknown = LoginClient.parseResult(baseLoginMap(agentAccess = "INVALID", agentAccessMax = ""))
        assertNull(unknown.agentAccess)
        assertNull(unknown.agentAccessMax)
    }

    @Test
    fun capsWantedRequestsUpdateAgentInformationAlongsideAgentPreferences() {
        assertTrue("Caps.WANTED must request UpdateAgentInformation", "UpdateAgentInformation" in Caps.WANTED)
        assertTrue("Caps.WANTED must request AgentPreferences", "AgentPreferences" in Caps.WANTED)
    }

    @Test
    fun updateAccountMaturityPostsToUpdateAgentInformationAndAppliesServerConfirmation() = runBlocking {
        val sim = FakeSim()
        val postedCalls = CopyOnWriteArrayList<Triple<String, String, String>>()
        val http = object : Http {
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val text = body.toString(Charsets.UTF_8)
                postedCalls += Triple(url, contentType, text)
                return when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "UpdateAgentInformation" to "http://sim.test/update_agent_info",
                                "AgentPreferences" to "http://sim.test/agent_prefs",
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/update_agent_info" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("access_prefs" to mapOf("max" to "A"))).toByteArray(),
                    )

                    else -> HttpResponse(200, ByteArray(0))
                }
            }

            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(loginResultFor(sim, MaturityRating.GENERAL, MaturityRating.ADULT))
            val _ = session.capabilitiesSettled.awaitState(what = "UpdateAgentInformation capabilities settled") { it }
            assertNotNull(session.capabilities.value["UpdateAgentInformation"])

            assertEquals(MaturityRating.GENERAL, session.accountMaturity.value.current)
            assertEquals(MaturityRating.ADULT, session.accountMaturity.value.maxAllowed)
            assertTrue(session.accountMaturity.value.canUpdate)
            assertTrue(session.accountMaturity.value.canRaise)

            val result = session.updateAccountMaturity(MaturityRating.ADULT)
            assertTrue("Expected maturity update to succeed", result.isSuccess)
            assertEquals(MaturityRating.ADULT, result.getOrNull())
            assertEquals(MaturityRating.ADULT, session.accountMaturity.value.current)
            assertFalse(session.accountMaturity.value.canRaise)
            assertNull(session.accountMaturity.value.lastError)

            val call = postedCalls.lastOrNull { it.first == "http://sim.test/update_agent_info" }
            assertNotNull("Expected POST to UpdateAgentInformation", call)
            assertEquals("application/llsd+xml", call!!.second)
            val parsed = Llsd.parseXml(call.third).asLlsdMap()
            val accessPrefs = parsed?.get("access_prefs")?.asLlsdMap()
            assertEquals("A", accessPrefs?.get("max"))
        } finally {
            session.logout()
            assertNull(session.accountMaturity.value.current)
            assertNull(session.accountMaturity.value.maxAllowed)
            assertFalse(session.accountMaturity.value.canUpdate)
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun updateAccountMaturityFallsBackToAgentPreferencesAndRollsBackOnFailure() = runBlocking {
        val sim = FakeSim()
        var failAgentPrefs = false
        val postedUrls = CopyOnWriteArrayList<String>()
        val http = object : Http {
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                postedUrls += url
                return when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("AgentPreferences" to "http://sim.test/agent_prefs")).toByteArray(),
                    )

                    "http://sim.test/agent_prefs" -> if (failAgentPrefs) {
                        HttpResponse(503, ByteArray(0))
                    } else {
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("access_prefs" to mapOf("max" to "M"))).toByteArray(),
                        )
                    }

                    else -> HttpResponse(200, ByteArray(0))
                }
            }

            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(loginResultFor(sim, MaturityRating.GENERAL, MaturityRating.MODERATE))
            val _ = session.capabilitiesSettled.awaitState(what = "AgentPreferences capabilities settled") { it }
            assertNotNull(session.capabilities.value["AgentPreferences"])

            // Never submits above agent_access_max.
            val disallowed = session.updateAccountMaturity(MaturityRating.ADULT)
            assertTrue(disallowed.isFailure)
            assertEquals(MaturityRating.GENERAL, session.accountMaturity.value.current)
            assertFalse(
                "Must not POST when requested rating exceeds agent_access_max",
                postedUrls.any { it == "http://sim.test/agent_prefs" },
            )

            // Succeeds via AgentPreferences fallback.
            val ok = session.updateAccountMaturity(MaturityRating.MODERATE)
            assertTrue(ok.isSuccess)
            assertEquals(MaturityRating.MODERATE, session.accountMaturity.value.current)

            // Rolls back and surfaces error on HTTP failure.
            failAgentPrefs = true
            val failed = session.updateAccountMaturity(MaturityRating.GENERAL)
            assertTrue(failed.isFailure)
            assertEquals(MaturityRating.MODERATE, session.accountMaturity.value.current)
            assertNotNull(session.accountMaturity.value.lastError)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun gridOmittingAgentAccessMaxAndCapsDegradesGracefully() = runBlocking {
        val sim = FakeSim()
        val http = object : Http {
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = if (url == "http://sim.test/seed") {
                HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to "http://sim.test/eq")).toByteArray())
            } else {
                HttpResponse(200, ByteArray(0))
            }

            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(loginResultFor(sim, null, null))
            val _ = session.capabilitiesSettled.awaitState(what = "EventQueueGet capabilities settled") { it }
            assertNotNull(session.capabilities.value["EventQueueGet"])
            assertNull(session.accountMaturity.value.current)
            assertNull(session.accountMaturity.value.maxAllowed)
            assertFalse(session.accountMaturity.value.canUpdate)
            assertFalse(session.accountMaturity.value.canRaise)
            val result = session.updateAccountMaturity(MaturityRating.MODERATE)
            assertTrue(result.isFailure)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }
}
