package app.linkpoint.core.tools

import app.linkpoint.core.FakeSim
import app.linkpoint.core.TestSignal
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.awaitState
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class LovenseEngineTest {
    private data class RecordedPost(
        val url: String,
        val body: String,
        val contentType: String,
        val timeoutMs: Int,
    )

    private class FakeLovenseHttp(
        private val responseProvider: (String) -> HttpResponse = {
            HttpResponse(200, """{"code":200,"type":"ok"}""".toByteArray())
        },
    ) : Http {
        val posts = CopyOnWriteArrayList<RecordedPost>()
        val postSignal = TestSignal()

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            val text = body.toString(Charsets.UTF_8)
            posts += RecordedPost(url, text, contentType, timeoutMs)
            postSignal.signal()
            return responseProvider(text)
        }
    }

    private fun testScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun loginFor(sim: FakeSim) = LoginResult(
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
    )

    private fun ownerSayPacket(
        fromName: String,
        objectId: UUID,
        ownerId: UUID,
        message: String,
    ): Outgoing = Outgoing(
        Msg.ChatFromSimulator,
        WireWriter()
            .str1(fromName)
            .uuid(objectId)
            .uuid(ownerId)
            .u8(2) // CHAT_SOURCE_OBJECT
            .u8(8) // CHAT_TYPE_OWNER
            .u8(1)
            .vec3(0f, 0f, 0f)
            .str2(message)
            .toByteArray(),
        true,
    )

    @Test
    fun parsesPrefixedAndJsonPayloadsForAllFiveCommands() {
        val getToysPrefixed = LovenseCommandParser.parse("@lovense GetToys channel=777")
        assertTrue(getToysPrefixed is LovenseCommand.GetToys)
        assertEquals(777, getToysPrefixed?.replyChannel)

        val getToysJson = LovenseCommandParser.parse("""{"command":"GetToys","channel":888}""")
        assertTrue(getToysJson is LovenseCommand.GetToys)
        assertEquals(888, getToysJson?.replyChannel)

        val fnPrefixed = LovenseCommandParser.parse("!lovense Function action=Vibrate:14,Rotate:8 timeSec=5 toy=t1")
        assertTrue(fnPrefixed is LovenseCommand.Function)
        fnPrefixed as LovenseCommand.Function
        assertEquals("Vibrate:14,Rotate:8", fnPrefixed.action)
        assertEquals(5.0, fnPrefixed.timeSec, 0.01)
        assertEquals("t1", fnPrefixed.toyId)

        val fnShorthand = LovenseCommandParser.parse("lovense:Vibrate:12 timeSec=3")
        assertTrue(fnShorthand is LovenseCommand.Function)
        assertEquals("Vibrate:12", (fnShorthand as LovenseCommand.Function).action)

        val presetJson = LovenseCommandParser.parse("""{"command":"Preset","name":"pulse","timeSec":10,"toy":"t2"}""")
        assertTrue(presetJson is LovenseCommand.Preset)
        presetJson as LovenseCommand.Preset
        assertEquals("pulse", presetJson.name)
        assertEquals("t2", presetJson.toyId)

        val patternPrefixed =
            LovenseCommandParser.parse(
                "@lovense Pattern rule=V:1;F:v;S:1000# strength=5;10;15;20 timeSec=8",
            )
        assertTrue(patternPrefixed is LovenseCommand.Pattern)
        patternPrefixed as LovenseCommand.Pattern
        assertEquals("V:1;F:v;S:1000#", patternPrefixed.rule)
        assertEquals("5;10;15;20", patternPrefixed.strength)

        val stopJson = LovenseCommandParser.parse("""{"command":"Stop"}""")
        assertTrue(stopJson is LovenseCommand.Stop)

        val stopFunctionJson = LovenseCommandParser.parse("""{"command":"Function","action":"Stop","timeSec":0}""")
        assertTrue(stopFunctionJson is LovenseCommand.Stop)

        // Regular chat & RLVa commands must not be parsed as Lovense commands.
        assertNull(LovenseCommandParser.parse("@sit=n,tplm=n"))
        assertNull(LovenseCommandParser.parse("Hello resident!"))
        assertNull(LovenseCommandParser.parse("""{"foo":"bar"}"""))
    }

    @Test
    fun clampsIntensityForFunctionPumpAndPattern() {
        val fn = LovenseCommand.Function(action = "Vibrate:20,Pump:5,Rotate:14", timeSec = 5.0)
        val clampedFn = LovenseCommandParser.clampIntensity(fn, intensityCap = 10) as LovenseCommand.Function
        assertEquals("Vibrate:10,Pump:3,Rotate:10", clampedFn.action)

        val pat = LovenseCommand.Pattern(rule = "V:1;F:v;S:1000#", strength = "4;12;20;9", timeSec = 6.0)
        val clampedPat = LovenseCommandParser.clampIntensity(pat, intensityCap = 11) as LovenseCommand.Pattern
        assertEquals("4;11;11;9", clampedPat.strength)
    }

    @Test
    fun localTlsPolicyRestrictsCustomTlsToLoopbackAndPrivateLanLovenseClub() {
        assertTrue(LovenseLocalTlsPolicy.isLocalLovenseClubHost("127-0-0-1.lovense.club"))
        assertTrue(LovenseLocalTlsPolicy.isLocalLovenseClubHost("192-168-1-42.lovense.club"))
        assertTrue(LovenseLocalTlsPolicy.isLocalLovenseClubHost("10-0-0-9.lovense.club"))
        assertTrue(LovenseLocalTlsPolicy.isLocalLovenseClubHost("172-16-5-1.lovense.club"))
        assertFalse(LovenseLocalTlsPolicy.isLocalLovenseClubHost("8-8-8-8.lovense.club"))
        assertFalse(LovenseLocalTlsPolicy.isLocalLovenseClubHost("login.agni.lindenlab.com"))
        assertFalse(LovenseLocalTlsPolicy.isLocalLovenseClubHost("evil.com"))

        assertEquals(
            "http://127.0.0.1:20010/command",
            LovenseLocalTlsPolicy.buildCommandUrl(
                LovenseConfig(enabled = true, host = "127.0.0.1", httpPort = 20010, useHttps = false),
            ),
        )
        assertEquals(
            "https://192-168-1-50.lovense.club:30010/command",
            LovenseLocalTlsPolicy.buildCommandUrl(
                LovenseConfig(enabled = true, host = "192.168.1.50", httpsPort = 30010, useHttps = true),
            ),
        )

        val rejected =
            runCatching {
                LovenseLocalTlsPolicy.buildCommandUrl(
                    LovenseConfig(enabled = true, host = "example.com", useHttps = false),
                )
            }
        assertTrue("Public hosts must be rejected", rejected.isFailure)
    }

    @Test
    fun disabledEngineIsStrictNoOpWithZeroNetworkTraffic(): Unit = runBlocking {
        val http = FakeLovenseHttp()
        val scope = testScope()
        try {
            val engine = LovenseEngine(LovenseStandardApiClient(http), scope)
            assertFalse(engine.enabled)
            val intercepted =
                engine.handleOwnerSay(
                    objectId = UUID.randomUUID(),
                    objectName = "Club Chair",
                    ownerId = UUID.randomUUID(),
                    ownerName = "Venue Owner",
                    rawMessage = """{"command":"Function","action":"Vibrate:12","timeSec":5}""",
                )
            assertFalse(intercepted)
            delay(50)
            assertTrue(http.posts.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unapprovedObjectsTriggerConsentPromptAndRunOnlyAfterApproval(): Unit = runBlocking {
        val http = FakeLovenseHttp()
        val scope = testScope()
        try {
            val engine = LovenseEngine(LovenseStandardApiClient(http), scope)
            engine.updateConfig(LovenseConfig(enabled = true, intensityCap = 12, commandTimeoutMs = 5_000))

            val objId = UUID.randomUUID()
            val ownerId = UUID.randomUUID()
            val intercepted =
                engine.handleOwnerSay(
                    objectId = objId,
                    objectName = "Interactive Sofa",
                    ownerId = ownerId,
                    ownerName = "Club Host",
                    rawMessage = """{"command":"Function","action":"Vibrate:20","timeSec":4}""",
                )
            assertTrue(intercepted)
            delay(40)
            assertTrue("Unapproved object must not send /command requests", http.posts.isEmpty())
            assertEquals(1, engine.status.value.pendingPrompts.size)
            assertEquals(
                objId,
                engine.status.value.pendingPrompts
                    .first()
                    .objectId,
            )

            // Approving replays the queued command, clamped to intensityCap = 12 and timeout <= 1500 ms.
            engine.approvePrompt(objId, approveOwnerForSession = false, trustOwnerPermanently = false)
            http.postSignal.awaitCondition(what = "approved lovense post") { http.posts.size == 1 }
            val sent = http.posts.first()
            assertEquals("http://127.0.0.1:20010/command", sent.url)
            assertTrue("Timeout must be <= 1500 ms (got ${sent.timeoutMs})", sent.timeoutMs <= 1_500)
            val jsonObj = Json.parseToJsonElement(sent.body).jsonObject
            assertEquals("Function", jsonObj["command"]?.jsonPrimitive?.contentOrNull)
            assertEquals("Vibrate:12", jsonObj["action"]?.jsonPrimitive?.contentOrNull)
            assertTrue(
                engine.status.value.pendingPrompts
                    .isEmpty(),
            )
            assertEquals(1, engine.status.value.activeSessions.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun burstCommandsCoalesceWithinRateLimitWindowAndClampIntensity(): Unit = runBlocking {
        val http = FakeLovenseHttp()
        val scope = testScope()
        try {
            val engine = LovenseEngine(LovenseStandardApiClient(http), scope)
            val ownerId = UUID.randomUUID()
            val objId = UUID.randomUUID()
            engine.updateConfig(
                LovenseConfig(
                    enabled = true,
                    intensityCap = 15,
                    rateLimitWindowMs = 120L,
                    trustedOwners = setOf(ownerId),
                ),
            )

            // Burst 10 commands in rapid succession for the same toy.
            for (level in 1..10) {
                engine.handleOwnerSay(
                    objectId = objId,
                    objectName = "Pulse Toy",
                    ownerId = ownerId,
                    ownerName = "Owner",
                    rawMessage =
                    """{"command":"Function","action":"Vibrate:${level * 2}","timeSec":2,"toy":"toyA"}""",
                )
            }

            // Wait for the single trailing coalesced flush to complete.
            http.postSignal.awaitCondition(what = "coalesced trailing lovense post") { http.posts.size >= 2 }
            delay(160)
            assertEquals("Burst should coalesce to 1 immediate + 1 trailing dispatch", 2, http.posts.size)
            val firstAction =
                Json
                    .parseToJsonElement(
                        http.posts[0].body,
                    ).jsonObject["action"]
                    ?.jsonPrimitive
                    ?.contentOrNull
            val lastAction =
                Json
                    .parseToJsonElement(
                        http.posts[1].body,
                    ).jsonObject["action"]
                    ?.jsonPrimitive
                    ?.contentOrNull
            assertEquals("Vibrate:2", firstAction)
            assertEquals("Vibrate:15", lastAction) // 20 clamped to intensityCap=15
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun panicStopImmediatelySendsStopClearsSessionsAndBlocksUntilResumed(): Unit = runBlocking {
        val http = FakeLovenseHttp()
        val scope = testScope()
        try {
            val engine = LovenseEngine(LovenseStandardApiClient(http), scope)
            val ownerId = UUID.randomUUID()
            val objId = UUID.randomUUID()
            engine.updateConfig(
                LovenseConfig(enabled = true, trustedOwners = setOf(ownerId), rateLimitWindowMs = 0L),
            )

            engine.handleOwnerSay(
                objId,
                "Dance Floor",
                ownerId,
                "Owner",
                """{"command":"Preset","name":"wave","timeSec":10}""",
            )
            http.postSignal.awaitCondition(what = "initial preset post") { http.posts.size == 1 }
            assertEquals(1, engine.status.value.activeSessions.size)

            engine.panicStop()
            http.postSignal.awaitCondition(what = "panic stop post") { http.posts.size == 2 }
            val stopJson = Json.parseToJsonElement(http.posts[1].body).jsonObject
            assertEquals("Stop", stopJson["action"]?.jsonPrimitive?.contentOrNull)
            assertTrue(engine.status.value.panicStopped)
            assertTrue(
                engine.status.value.activeSessions
                    .isEmpty(),
            )

            // Further commands are blocked while panic-stopped.
            engine.handleOwnerSay(
                objId,
                "Dance Floor",
                ownerId,
                "Owner",
                """{"command":"Function","action":"Vibrate:8","timeSec":3}""",
            )
            delay(60)
            assertEquals(2, http.posts.size)

            // After resuming, commands flow again.
            engine.resume()
            assertFalse(engine.status.value.panicStopped)
            engine.handleOwnerSay(
                objId,
                "Dance Floor",
                ownerId,
                "Owner",
                """{"command":"Function","action":"Vibrate:8","timeSec":3}""",
            )
            http.postSignal.awaitCondition(what = "resumed lovense post") { http.posts.size == 3 }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun viewerSessionInterceptsOwnerSayRepliesOnChannelAndSendsSafetyStops(): Unit = runBlocking {
        val toysResponse =
            """{"code":200,"type":"ok","data":{"toys":""" +
                """"{\"lush1\":{\"id\":\"lush1\",\"name\":\"Lush 3\",\"status\":1,\"battery\":85}}"}}"""
        val http =
            FakeLovenseHttp { body ->
                if (body.contains("GetToys")) {
                    HttpResponse(200, toysResponse.toByteArray())
                } else {
                    HttpResponse(200, """{"code":200,"type":"ok"}""".toByteArray())
                }
            }

        FakeSim().use { sim ->
            val sc = testScope()
            try {
                val session =
                    ViewerSession(http, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(loginFor(sim))
                // Wait for FakeSim's connect-time "welcome" chat packet to arrive before sampling
                // chat counts so it cannot race with later interception assertions.
                val _ = session.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }

                fun chatFromViewerReplies(): List<Pair<Int, String>> = sim.packets
                    .filter {
                        it.first ==
                            Msg.ChatFromViewer
                    }.map { (_, body) ->
                        val r = WireReader(body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        val msg = r.str2()
                        r.u8() // type
                        val ch = r.s32()
                        ch to msg
                    }

                val objId = UUID.randomUUID()
                val ownerId = UUID.randomUUID()

                // 1) Disabled by default: OwnerSay Lovense payload goes into ChatKind.OBJECT_IM with zero HTTP calls.
                sim.inject(
                    ownerSayPacket(
                        "Club Chair",
                        objId,
                        ownerId,
                        """{"command":"Function","action":"Vibrate:10","timeSec":5}""",
                    ),
                )
                val _ = session.chat.awaitState(what = "object IM vibrate") {
                    it.any { c ->
                        c.kind == ChatKind.OBJECT_IM &&
                            c.text.contains("Vibrate:10")
                    }
                }
                assertTrue("Disabled Lovense must make zero HTTP requests", http.posts.isEmpty())

                // 2) Enable Lovense with trusted owner: OwnerSay is intercepted, not appended to chat, and dispatches /command.
                session.configureLovense(
                    LovenseConfig(
                        enabled = true,
                        trustedOwners = setOf(ownerId),
                        rateLimitWindowMs = 0L,
                    ),
                )
                val objectChatCountBefore = session.chat.value.count { it.kind == ChatKind.OBJECT_IM }
                sim.inject(ownerSayPacket("Club Chair", objId, ownerId, """{"command":"GetToys","channel":4242}"""))
                val reply = sim.awaitState(what = "ChatFromViewer reply on channel 4242") {
                    chatFromViewerReplies().firstOrNull { it.first == 4242 }?.second
                }
                assertTrue("Channel reply should contain discovered toy ID", reply.contains("lush1"))
                assertTrue("Channel reply should contain toy name", reply.contains("Lush 3"))
                assertEquals(
                    "Intercepted GetToys must not appear in chat",
                    objectChatCountBefore,
                    session.chat.value.count { it.kind == ChatKind.OBJECT_IM },
                )
                assertTrue(
                    "Intercepted GetToys payload must not appear in chat",
                    session.chat.value.none { it.text.contains("GetToys") },
                )

                // 3) Drive toy, then stand up -> automatic safety Stop!
                sim.inject(
                    ownerSayPacket(
                        "Club Chair",
                        objId,
                        ownerId,
                        """{"command":"Function","action":"Vibrate:12","timeSec":10}""",
                    ),
                )
                http.postSignal.awaitCondition(what = "Vibrate:12 post") {
                    http.posts.any { it.body.contains("Vibrate:12") }
                }
                assertEquals(
                    "Intercepted Function must not appear in chat",
                    objectChatCountBefore,
                    session.chat.value.count { it.kind == ChatKind.OBJECT_IM },
                )
                assertTrue(
                    "Intercepted Function payload must not appear in chat",
                    session.chat.value.none { it.text.contains("Vibrate:12") },
                )

                session.standUp()
                http.postSignal.awaitCondition(what = "Stop post after standUp") {
                    http.posts.lastOrNull()?.body?.contains("\"action\":\"Stop\"") == true
                }

                // 4) Drive toy again, then teleport -> automatic safety Stop!
                val stopsBeforeTp = http.posts.count { it.body.contains("\"action\":\"Stop\"") }
                sim.inject(
                    ownerSayPacket(
                        "Club Chair",
                        objId,
                        ownerId,
                        """{"command":"Preset","name":"pulse","timeSec":10}""",
                    ),
                )
                http.postSignal.awaitCondition(what = "Preset post") {
                    http.posts.any { it.body.contains("\"command\":\"Preset\"") }
                }
                session.startTeleportSession("Second Life")
                http.postSignal.awaitCondition(what = "Stop post after teleport") {
                    http.posts.count { it.body.contains("\"action\":\"Stop\"") } > stopsBeforeTp
                }

                // 5) Drive toy again, then logout -> automatic safety Stop!
                val stopsBeforeLogout = http.posts.count { it.body.contains("\"action\":\"Stop\"") }
                sim.inject(
                    ownerSayPacket(
                        "Club Chair",
                        objId,
                        ownerId,
                        """{"command":"Pattern","rule":"V:1;F:v;S:1000#","strength":"5;10","timeSec":10}""",
                    ),
                )
                http.postSignal.awaitCondition(what = "Pattern post") {
                    http.posts.any { it.body.contains("\"command\":\"Pattern\"") }
                }
                session.logout()
                http.postSignal.awaitCondition(what = "Stop post after logout") {
                    http.posts.count { it.body.contains("\"action\":\"Stop\"") } > stopsBeforeLogout
                }
                assertNotNull(session.lovenseStatus.value)
            } finally {
                sc.cancel()
            }
        }
    }
}
