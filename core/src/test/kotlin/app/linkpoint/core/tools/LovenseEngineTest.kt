package app.linkpoint.core.tools

import app.linkpoint.core.FakeSim
import app.linkpoint.core.TestSignal
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.awaitState
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.HttpResponseTooLargeException
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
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
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

class LovenseEngineTest {
    private data class RecordedPost(
        val url: String,
        val body: String,
        val contentType: String,
        val timeoutMs: Int,
        val maxResponseBytes: Int,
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
            posts += RecordedPost(url, text, contentType, timeoutMs, maxResponseBytes)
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

    private data class TestTlsMaterial(
        val serverContext: SSLContext,
        val clientContext: SSLContext,
    )

    private fun generateTestTlsMaterial(
        commonName: String,
        sanDnsName: String? = null,
    ): TestTlsMaterial {
        val password = "changeit".toCharArray()
        val keystoreFile = Files.createTempFile("lovense-tls-test-", ".p12").toFile()
        val _ = keystoreFile.delete()
        try {
            val keytoolBin = File(System.getProperty("java.home"), "bin/keytool").absolutePath
            val cmd = mutableListOf(
                keytoolBin,
                "-genkeypair",
                "-alias",
                "server",
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-validity",
                "1",
                "-dname",
                "CN=$commonName",
                "-keystore",
                keystoreFile.absolutePath,
                "-storetype",
                "PKCS12",
                "-storepass",
                String(password),
                "-keypass",
                String(password),
            )
            if (sanDnsName != null) {
                cmd += listOf("-ext", "SAN=dns:$sanDnsName")
            }
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("keytool failed: $output", 0, exitCode)

            val ks = KeyStore.getInstance("PKCS12")
            keystoreFile.inputStream().use { ks.load(it, password) }

            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, password)
            val serverCtx = SSLContext.getInstance("TLS")
            serverCtx.init(kmf.keyManagers, null, null)

            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(ks)
            val clientCtx = SSLContext.getInstance("TLS")
            clientCtx.init(null, tmf.trustManagers, null)

            return TestTlsMaterial(serverContext = serverCtx, clientContext = clientCtx)
        } finally {
            val _ = keystoreFile.delete()
        }
    }

    private fun startLoopbackHttpsServer(
        serverContext: SSLContext,
        responseBody: ByteArray,
        chunked: Boolean = false,
        requestCounter: AtomicInteger = AtomicInteger(0),
    ): HttpsServer {
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = HttpsConfigurator(serverContext)
        server.createContext("/command") { exchange ->
            requestCounter.incrementAndGet()
            exchange.requestBody.use { val _ = it.readBytes() }
            exchange.responseHeaders.add("Content-Type", "application/json")
            val responseLength = if (chunked) 0L else responseBody.size.toLong()
            exchange.sendResponseHeaders(200, responseLength)
            exchange.responseBody.use { out ->
                val _ = runCatching { out.write(responseBody) }
            }
        }
        server.start()
        return server
    }

    @Test
    fun localTlsPolicyParsesAndVerifiesPinnedLovenseClubIpv4() {
        assertEquals(
            "127.0.0.1",
            LovenseLocalTlsPolicy.parseLocalLovenseClubAddress("127-0-0-1.lovense.club")?.hostAddress,
        )
        assertEquals(
            "192.168.1.42",
            LovenseLocalTlsPolicy.parseLocalLovenseClubAddress("192-168-1-42.lovense.club")?.hostAddress,
        )
        assertNull(LovenseLocalTlsPolicy.parseLocalLovenseClubAddress("8-8-8-8.lovense.club"))
        assertNull(LovenseLocalTlsPolicy.parseLocalLovenseClubAddress("evil.com"))

        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val verified = LovenseLocalTlsPolicy.resolveAndVerifyLocalLovenseClubHost("127-0-0-1.lovense.club") {
            listOf(loopback)
        }
        assertEquals("127.0.0.1", verified.hostAddress)

        // Mismatched IPv4
        val mismatch = runCatching {
            LovenseLocalTlsPolicy.resolveAndVerifyLocalLovenseClubHost("127-0-0-1.lovense.club") {
                listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2)))
            }
        }
        assertTrue("DNS mismatch must be rejected", mismatch.isFailure)

        // Mixed valid + rogue record
        val mixed = runCatching {
            LovenseLocalTlsPolicy.resolveAndVerifyLocalLovenseClubHost("127-0-0-1.lovense.club") {
                listOf(loopback, InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1)))
            }
        }
        assertTrue("Mixed DNS results containing a non-matching IP must be rejected", mixed.isFailure)

        // IPv6 record for IPv4-encoded hostname
        val ipv6 = runCatching {
            LovenseLocalTlsPolicy.resolveAndVerifyLocalLovenseClubHost("127-0-0-1.lovense.club") {
                listOf(InetAddress.getByName("::1"))
            }
        }
        assertTrue("IPv6 DNS result must be rejected for IPv4-encoded host", ipv6.isFailure)

        // Empty DNS response
        val empty = runCatching {
            LovenseLocalTlsPolicy.resolveAndVerifyLocalLovenseClubHost("127-0-0-1.lovense.club") {
                emptyList()
            }
        }
        assertTrue("Empty DNS result must be rejected", empty.isFailure)
    }

    @Test
    fun localHttpsRejectsUntrustedSelfSignedCertificateAndOversizedPayload(): Unit = runBlocking {
        val tls = generateTestTlsMaterial(commonName = "untrusted.invalid")
        val twoMibBody = ("""{"code":200,"pad":"""" + "a".repeat(2 * 1024 * 1024) + """"}""").toByteArray()
        val server = startLoopbackHttpsServer(tls.serverContext, twoMibBody)
        try {
            val port = server.address.port
            val client = LovenseStandardApiClient(
                http = FakeLovenseHttp(),
                hostResolver = { listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) },
            )
            val config = LovenseConfig(
                enabled = true,
                host = "127.0.0.1",
                httpPort = 20010,
                httpsPort = port,
                useHttps = true,
            )
            val result = client.sendCommand(config, LovenseCommand.GetToys())
            assertFalse("Untrusted self-signed cert must be rejected by default TLS validation", result.ok)
            assertEquals(0, result.statusCode)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun localHttpsRejectsMismatchedHostnameEvenWhenCertificateIsTrusted(): Unit = runBlocking {
        val tls = generateTestTlsMaterial(
            commonName = "127-0-0-2.lovense.club",
            sanDnsName = "127-0-0-2.lovense.club",
        )
        val okBody = """{"code":200,"type":"ok"}""".toByteArray()
        val server = startLoopbackHttpsServer(tls.serverContext, okBody)
        try {
            val port = server.address.port
            val client = LovenseStandardApiClient(
                http = FakeLovenseHttp(),
                hostResolver = { listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) },
                sslSocketFactoryProvider = { tls.clientContext.socketFactory },
            )
            val config = LovenseConfig(
                enabled = true,
                host = "127.0.0.1",
                httpsPort = port,
                useHttps = true,
            )
            val result = client.sendCommand(config, LovenseCommand.GetToys())
            assertFalse("Certificate with mismatched hostname must be rejected", result.ok)
            assertEquals(0, result.statusCode)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun localHttpsAcceptsTrustedMatchingCertificateAndPinsToVerifiedIp(): Unit = runBlocking {
        val tls = generateTestTlsMaterial(
            commonName = "127-0-0-1.lovense.club",
            sanDnsName = "127-0-0-1.lovense.club",
        )
        val toysBody =
            """{"code":200,"type":"ok","data":{"toys":{"t1":{"id":"t1","name":"Lush 3","status":1,"battery":90}}}}"""
                .toByteArray()
        val hits = AtomicInteger(0)
        val server = startLoopbackHttpsServer(tls.serverContext, toysBody, requestCounter = hits)
        try {
            val port = server.address.port
            val client = LovenseStandardApiClient(
                http = FakeLovenseHttp(),
                hostResolver = { listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) },
                sslSocketFactoryProvider = { tls.clientContext.socketFactory },
            )
            val config = LovenseConfig(
                enabled = true,
                host = "127.0.0.1",
                httpsPort = port,
                useHttps = true,
            )
            val result = client.sendCommand(config, LovenseCommand.GetToys())
            assertTrue("Trusted cert matching 127-0-0-1.lovense.club should succeed: ${result.message}", result.ok)
            assertEquals(200, result.statusCode)
            assertEquals(1, hits.get())
            assertEquals(1, result.toys.size)
            assertEquals("t1", result.toys.first().id)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun localHttpsRejectsDnsToIpMismatchBeforeConnecting(): Unit = runBlocking {
        val tls = generateTestTlsMaterial(
            commonName = "127-0-0-1.lovense.club",
            sanDnsName = "127-0-0-1.lovense.club",
        )
        val okBody = """{"code":200,"type":"ok"}""".toByteArray()
        val hits = AtomicInteger(0)
        val server = startLoopbackHttpsServer(tls.serverContext, okBody, requestCounter = hits)
        try {
            val port = server.address.port
            val client = LovenseStandardApiClient(
                http = FakeLovenseHttp(),
                hostResolver = { listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 99))) },
                sslSocketFactoryProvider = { tls.clientContext.socketFactory },
            )
            val config = LovenseConfig(
                enabled = true,
                host = "127.0.0.1",
                httpsPort = port,
                useHttps = true,
            )
            val result = client.sendCommand(config, LovenseCommand.GetToys())
            assertFalse("DNS-to-IP mismatch must be rejected", result.ok)
            assertEquals(0, hits.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun localHttpsRejectsResponsesOver64KiBWithDeclaredLengthAndChunkedEncoding(): Unit = runBlocking {
        val tls = generateTestTlsMaterial(
            commonName = "127-0-0-1.lovense.club",
            sanDnsName = "127-0-0-1.lovense.club",
        )
        val oversizedBody = ("""{"code":200,"pad":"""" + "x".repeat(70 * 1024) + """"}""").toByteArray()
        assertTrue(oversizedBody.size > LovenseStandardApiClient.MAX_RESPONSE_BYTES)

        for (chunked in listOf(false, true)) {
            val server = startLoopbackHttpsServer(tls.serverContext, oversizedBody, chunked = chunked)
            try {
                val port = server.address.port
                val client = LovenseStandardApiClient(
                    http = FakeLovenseHttp(),
                    hostResolver = { listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) },
                    sslSocketFactoryProvider = { tls.clientContext.socketFactory },
                )
                val config = LovenseConfig(
                    enabled = true,
                    host = "127.0.0.1",
                    httpsPort = port,
                    useHttps = true,
                )
                val result = client.sendCommand(config, LovenseCommand.GetToys())
                assertFalse("HTTPS response > 64 KiB (chunked=$chunked) must be rejected", result.ok)
                assertEquals(0, result.statusCode)
            } finally {
                server.stop(0)
            }
        }
    }

    @Test
    fun localHttpPasses64KiBResponseCapAndHandlesOversizedResponse(): Unit = runBlocking {
        val http = FakeLovenseHttp()
        val client = LovenseStandardApiClient(http)
        val config = LovenseConfig(enabled = true, host = "127.0.0.1", httpPort = 20010, useHttps = false)
        val okResult = client.sendCommand(config, LovenseCommand.GetToys())
        assertTrue(okResult.ok)
        assertEquals(1, http.posts.size)
        assertEquals(LovenseStandardApiClient.MAX_RESPONSE_BYTES, http.posts.first().maxResponseBytes)

        val oversizedHttp = FakeLovenseHttp {
            throw HttpResponseTooLargeException(maxBytes = LovenseStandardApiClient.MAX_RESPONSE_BYTES)
        }
        val oversizedClient = LovenseStandardApiClient(oversizedHttp)
        val failedResult = oversizedClient.sendCommand(config, LovenseCommand.GetToys())
        assertFalse("HTTP response > 64 KiB must return ok=false", failedResult.ok)
        assertEquals(0, failedResult.statusCode)
    }
}
