package app.linkpoint.core

import app.linkpoint.core.login.Buddy
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.tools.PresenceAutoReplyDecision
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceNoticeFormatter
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.PresenceTransitionReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class PresenceInactivityAndAutoResponseSessionTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun loginResult(sim: FakeSim, buddies: List<Buddy> = emptyList()) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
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

    private fun injectAgentIm(
        sim: FakeSim,
        fromId: UUID,
        fromName: String,
        message: String,
        dialog: Int = ImDialog.MESSAGE_FROM_AGENT,
        offline: Int = 0,
        binaryBucket: ByteArray = ByteArray(0),
    ) {
        sim.inject(
            Outgoing(
                Msg.ImprovedInstantMessage,
                WireWriter()
                    .uuid(fromId)
                    .uuid(UUID(0, 0))
                    .bool(false)
                    .uuid(sim.agent)
                    .u32(0)
                    .uuid(UUID(0, 0))
                    .vec3(0f, 0f, 0f)
                    .u8(offline)
                    .u8(dialog)
                    .uuid(UUID.randomUUID())
                    .u32(0)
                    .str1(fromName)
                    .str2(message)
                    .bin2(binaryBucket)
                    .u32(0)
                    .toByteArray(),
                true,
            ),
        )
    }

    private fun agentUpdateControlFlags(body: ByteArray): Long {
        val r = WireReader(body)
        val _ = r.uuid() // agentId
        val _ = r.uuid() // sessionId
        val _ = r.vec3() // bodyRot
        val _ = r.vec3() // headRot
        val _ = r.u8() // state
        val _ = r.vec3() // cameraCenter
        val _ = r.vec3() // cameraAtAxis
        val _ = r.vec3() // cameraLeftAxis
        val _ = r.vec3() // cameraUpAxis
        val _ = r.f32() // far
        return r.u32()
    }

    @Test
    fun `auto-away timeout sets AgentControl AWAY, starts away animation, replies to live IMs, and recovers on activity without clearing manual status`() = runBlocking {
        FakeSim().use { sim ->
            val monoMs = AtomicLong(10_000L)
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sc = testScope()
            val session = createTestViewerSession(
                http = noHttp,
                scope = sc,
                clock = { wallMs.get() },
                monotonicClock = { monoMs.get() },
            )
            try {
                session.connect(loginResult(sim))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(
                        autoAwayTimeoutSeconds = 60,
                        awayMessage = "Stepped away automatically",
                    ),
                )
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)

                // Advance past 60s inactivity threshold
                monoMs.addAndGet(61_000L)
                assertTrue(session.checkPresenceInactivityNow())
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                // Verify AgentControl.AWAY and ANIM_AGENT_AWAY were sent
                val _ = sim.awaitState(what = "AgentControl.AWAY update") {
                    sim.agentUpdates.any { (agentUpdateControlFlags(it) and AgentControl.AWAY) != 0L }
                }
                val _ = sim.awaitState(what = "AgentAnimation AWAY") {
                    sim.packets.any { it.first == Msg.AgentAnimation }
                }

                // Live IM triggers Away auto-reply
                val senderId = UUID.randomUUID()
                injectAgentIm(sim, senderId, "Alice Resident", "Are you there?")
                val reply = sim.awaitState(what = "away auto-reply") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == senderId }
                }
                assertEquals("Stepped away automatically", reply.third)

                // User activity clears automatic Away back to Online
                session.recordUserActivity()
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)

                // Trigger automatic Away again, then verify sendChat restores Online
                monoMs.addAndGet(61_000L)
                assertTrue(session.checkPresenceInactivityNow())
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                session.sendChat("Back now!")
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)

                // Trigger automatic Away again, then verify setMovement restores Online
                monoMs.addAndGet(61_000L)
                assertTrue(session.checkPresenceInactivityNow())
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                session.setMovement(forward = 1, strafe = 0)
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)

                // Manual Away and manual Busy must NOT be cleared by recordUserActivity()
                session.setPresence(PresenceStatus.AWAY)
                assertFalse(session.autoAwayActive.value)
                session.recordUserActivity()
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)

                session.setPresence(PresenceStatus.BUSY)
                assertFalse(session.autoAwayActive.value)
                session.recordUserActivity()
                assertEquals(PresenceStatus.BUSY, session.presenceConfig.value.status)

                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }

    @Test
    fun `standalone, non-friend, and muted autoresponses work while Online and muted IMs remain hidden`() = runBlocking {
        FakeSim().use { sim ->
            val friendId = UUID.randomUUID()
            val strangerId = UUID.randomUUID()
            val mutedId = UUID.randomUUID()
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sc = testScope()
            val session = createTestViewerSession(
                http = noHttp,
                scope = sc,
                clock = { wallMs.get() },
            )
            try {
                session.connect(
                    loginResult(
                        sim = sim,
                        buddies = listOf(Buddy(id = friendId.toString(), rightsGiven = 1, rightsHas = 1)),
                    ),
                )
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                // 1. Non-friend autoresponse while Online
                session.updatePresenceConfig(
                    PresenceConfig(
                        status = PresenceStatus.ONLINE,
                        autoResponseNonFriendsEnabled = true,
                        autoResponseNonFriendsMessage = "Friends only right now",
                    ),
                )

                injectAgentIm(sim, friendId, "Best Friend", "Hey buddy")
                val _ = session.chat.awaitState(what = "friend IM received") {
                    it.any { c -> c.fromId == friendId && c.text == "Hey buddy" }
                }
                assertTrue(
                    "Friend must not receive non-friend auto-reply",
                    sim.imsSent.none { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == friendId },
                )

                injectAgentIm(sim, strangerId, "Random Stranger", "Hello!")
                val nonFriendReply = sim.awaitState(what = "non-friend auto-reply") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == strangerId }
                }
                assertEquals("Friends only right now", nonFriendReply.third)
                val _ = session.chat.awaitState(what = "non-friend echo") {
                    it.any { c -> c.fromId == strangerId && c.text == "[Auto-Reply · Non-Friend] Friends only right now" }
                }

                // 2. Standalone autoresponse replies to friends while Online
                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(
                        autoResponseEnabled = true,
                        autoResponseMessage = "Online but afk",
                    ),
                )
                injectAgentIm(sim, friendId, "Best Friend", "Second ping")
                val standaloneReply = sim.awaitState(what = "standalone auto-reply") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == friendId }
                }
                assertEquals("Online but afk", standaloneReply.third)
                val _ = session.chat.awaitState(what = "standalone echo") {
                    it.any { c -> c.fromId == friendId && c.text == "[Auto-Reply · Auto-Response] Online but afk" }
                }

                // 3. Muted resident receives muted autoresponse without appearing in chat history,
                //    and muted inventory offer is still declined
                session.muteEntity(id = mutedId, name = "Muted User", muteType = MuteType.AGENT)
                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(
                        autoResponseMutedEnabled = true,
                        autoResponseMutedMessage = "You are muted",
                    ),
                )
                injectAgentIm(sim, mutedId, "Muted User", "Can you hear me?")
                val mutedReply = sim.awaitState(what = "muted auto-reply") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == mutedId }
                }
                assertEquals("You are muted", mutedReply.third)
                assertTrue(
                    "Muted sender IM must remain hidden from chat history",
                    session.chat.value.none { it.fromId == mutedId },
                )

                // Muted inventory offer is still declined
                injectAgentIm(
                    sim = sim,
                    fromId = mutedId,
                    fromName = "Muted User",
                    message = "Spam Box",
                    dialog = ImDialog.INVENTORY_OFFERED,
                    binaryBucket = ByteArray(17),
                )
                val _ = sim.awaitState(what = "muted inventory decline") {
                    sim.imsSent.any { it.first == ImDialog.INVENTORY_DECLINED && it.second == mutedId }
                }

                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }

    @Test
    fun `presence transition notices and auto-reply local echo delegate to PresenceNoticeFormatter`() = runBlocking {
        FakeSim().use { sim ->
            val monoMs = AtomicLong(10_000L)
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sc = testScope()
            val customFormatter = object : PresenceNoticeFormatter {
                override fun formatStatusTransition(
                    status: PresenceStatus,
                    reason: PresenceTransitionReason,
                ): String = "L10N:${reason.name}:${status.name}"

                override fun formatAutoReplyEcho(decision: PresenceAutoReplyDecision): String = "L10N:ECHO:${decision.mode.name}:${decision.message}"

                override fun fallbackSelfSenderName(): String = "L10N:SELF"
            }
            val session = createTestViewerSession(
                http = noHttp,
                scope = sc,
                clock = { wallMs.get() },
                monotonicClock = { monoMs.get() },
                presenceNoticeFormatter = customFormatter,
            )
            try {
                session.connect(loginResult(sim))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(
                        autoAwayTimeoutSeconds = 60,
                        autoAwayOnBackground = true,
                        awayMessage = "Abwesend",
                    ),
                )

                // 1. Inactivity auto-away
                monoMs.addAndGet(61_000L)
                assertTrue(session.checkPresenceInactivityNow())
                assertTrue(
                    "Expected formatted inactivity auto-away notice",
                    session.chat.value.any { it.text == "L10N:AUTO_AWAY_INACTIVITY:AWAY" },
                )

                // 2. Auto-reply local echo uses custom formatter
                val senderId = UUID.randomUUID()
                injectAgentIm(sim, senderId, "Alice Resident", "Hallo?")
                val _ = session.chat.awaitState(what = "formatted auto-reply echo") {
                    it.any { c -> c.fromId == senderId && c.text == "L10N:ECHO:AWAY:Abwesend" }
                }

                // 3. Auto-restore Online on activity
                session.recordUserActivity()
                assertTrue(
                    "Expected formatted auto-restore notice",
                    session.chat.value.any { it.text == "L10N:AUTO_RESTORE_ONLINE:ONLINE" },
                )

                // 4. Background auto-away
                session.setForeground(false)
                assertTrue(
                    "Expected formatted background auto-away notice",
                    session.chat.value.any { it.text == "L10N:AUTO_AWAY_BACKGROUND:AWAY" },
                )

                // 5. Manual status transition
                session.setPresence(PresenceStatus.BUSY)
                assertTrue(
                    "Expected formatted manual status notice",
                    session.chat.value.any { it.text == "L10N:MANUAL:BUSY" },
                )

                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }

    @Test
    fun `background reconnect re-applies auto-away, sends away auto-replies, and restores Online on foreground`() = runBlocking {
        FakeSim().use { sim ->
            val monoMs = AtomicLong(10_000L)
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sc = testScope()
            val session = createTestViewerSession(
                http = noHttp,
                scope = sc,
                clock = { wallMs.get() },
                monotonicClock = { monoMs.get() },
                reconnectProbeMs = 200L,
            )
            try {
                session.connect(loginResult(sim))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(
                        autoAwayOnBackground = true,
                        autoAwayTimeoutSeconds = 0,
                        awayMessage = "Away in background",
                    ),
                )

                // Move app to background -> enters automatic AWAY
                session.setForeground(false)
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                // Full reconnect via logout() + connect() while still backgrounded
                session.logout()
                val _ = session.state.awaitState(what = "DISCONNECTED") { it == ConnectionState.DISCONNECTED }
                sim.agentUpdates.clear()
                sim.packets.clear()

                session.connect(loginResult(sim))
                val _ = session.state.awaitState(what = "reconnected CONNECTED") { it == ConnectionState.CONNECTED }
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                val _ = sim.awaitState(what = "AgentControl.AWAY after background reconnect") {
                    sim.agentUpdates.any { (agentUpdateControlFlags(it) and AgentControl.AWAY) != 0L }
                }
                val _ = sim.awaitState(what = "AgentAnimation AWAY after background reconnect") {
                    sim.packets.any { it.first == Msg.AgentAnimation }
                }

                // Incoming IM receives away auto-reply after background reconnect
                val alice = UUID.randomUUID()
                injectAgentIm(sim, alice, "Alice Resident", "Ping after reconnect")
                val reply = sim.awaitState(what = "away auto-reply after background reconnect") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == alice }
                }
                assertEquals("Away in background", reply.third)

                // Handover recovery (RECONNECTING -> CONNECTED via syncAgentPauseOnConnected) also keeps background auto-away
                val clientsBeforeHandover = sim.distinctClients
                sim.silent = true
                val handoverJob = sc.launch { session.probeOrReconnectAfterHandover() }
                val _ = sim.awaitState(what = "handover probe client") {
                    it.distinctClients.takeIf { c -> c >= clientsBeforeHandover + 1 }
                }
                monoMs.addAndGet(250L)
                val _ = session.state.awaitState(what = "RECONNECTING") { it == ConnectionState.RECONNECTING }
                val _ = sim.awaitState(what = "handover retry client") {
                    it.distinctClients.takeIf { c -> c >= clientsBeforeHandover + 2 }
                }
                sim.silent = false
                sim.inject(Messages.completePingCheck(0))
                handoverJob.join()
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                // Returning to foreground clears automatic AWAY and restores ONLINE
                session.setForeground(true)
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)

                // Auto-reply history was cleared on returning to Online, so re-entering background away replies to Alice again
                sim.imsSent.clear()
                session.setForeground(false)
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                injectAgentIm(sim, alice, "Alice Resident", "Second ping")
                val secondReply = sim.awaitState(what = "second away auto-reply after history clear") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == alice }
                }
                assertEquals("Away in background", secondReply.third)

                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }

    @Test
    fun `background chat replies preserve auto-away and enabling autoAwayOnBackground while backgrounded activates immediately`() = runBlocking {
        FakeSim().use { sim ->
            val monoMs = AtomicLong(10_000L)
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sc = testScope()
            val session = createTestViewerSession(
                http = noHttp,
                scope = sc,
                clock = { wallMs.get() },
                monotonicClock = { monoMs.get() },
            )
            try {
                session.connect(loginResult(sim))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                // Background first with autoAwayOnBackground disabled -> stays ONLINE
                session.setForeground(false)
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)

                // Enabling autoAwayOnBackground via updatePresenceConfig while connected and backgrounded triggers AWAY immediately
                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(
                        autoAwayOnBackground = true,
                        autoAwayTimeoutSeconds = 0,
                        awayMessage = "Still away",
                    ),
                )
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                // Background replies via sendInstantMessage, sendGroupChat, sendConferenceChat keep AWAY + autoAwayActive
                val peerId = UUID.randomUUID()
                val groupId = UUID.randomUUID()
                val confId = UUID.randomUUID()
                session.sendInstantMessage(peerId, "Quick notification reply")
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                session.sendGroupChat(groupId, "Quick group reply")
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                session.sendConferenceChat(confId, "Quick conference reply")
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertTrue(session.autoAwayActive.value)

                // Other incoming IMs still receive away auto-replies
                val bob = UUID.randomUUID()
                injectAgentIm(sim, bob, "Bob Resident", "Are you around?")
                val bobReply = sim.awaitState(what = "away auto-reply after background replies") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.BUSY_AUTO_RESPONSE && it.second == bob }
                }
                assertEquals("Still away", bobReply.third)

                // Returning to foreground restores ONLINE
                session.setForeground(true)
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)

                // Manual AWAY and BUSY are never cleared by foreground/background transitions or background replies
                session.setPresence(PresenceStatus.AWAY)
                assertFalse(session.autoAwayActive.value)
                session.setForeground(false)
                session.sendInstantMessage(peerId, "Reply while manual away")
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)
                session.setForeground(true)
                assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)

                session.setPresence(PresenceStatus.BUSY)
                assertFalse(session.autoAwayActive.value)
                session.setForeground(false)
                session.sendInstantMessage(peerId, "Reply while manual busy")
                assertEquals(PresenceStatus.BUSY, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)
                session.setForeground(true)
                assertEquals(PresenceStatus.BUSY, session.presenceConfig.value.status)
                assertFalse(session.autoAwayActive.value)

                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }

    @Test
    fun `presence inactivity monitor suspends without 1Hz polling and wakes immediately when timeout is shortened`() = runBlocking {
        FakeSim().use { sim ->
            val monoMs = AtomicLong(10_000L)
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sc = testScope()
            val session = createTestViewerSession(
                http = noHttp,
                scope = sc,
                clock = { wallMs.get() },
                monotonicClock = { monoMs.get() },
            )
            try {
                session.connect(loginResult(sim))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(
                        autoAwayOnBackground = false,
                        autoAwayTimeoutSeconds = 60,
                    ),
                )
                // Backgrounding while Online with autoAwayOnBackground=false triggers a single sync wake,
                // then the monitor must suspend for the full remaining timeout rather than polling at 1 Hz.
                session.setForeground(false)
                val wakesAfterBackground = session.presenceInactivityMonitorWakeCount.awaitState(
                    what = "presence monitor initial background sync wake",
                    timeoutMs = 2_000L,
                ) { it >= 1L }

                // Recording activity while ONLINE must not spuriously wake the monitor.
                session.recordUserActivity()

                // Wait longer than the former 1,000 ms delay clamp; zero extra wakeups should occur.
                delay(1_500L)
                assertEquals(
                    "Monitor must not wake periodically during a 1.5s idle window when timeout is 60s",
                    wakesAfterBackground,
                    session.presenceInactivityMonitorWakeCount.value,
                )
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)

                // Shortening the timeout via updatePresenceConfig must wake the monitor immediately.
                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(autoAwayTimeoutSeconds = 45),
                )
                val wakesAfterFirstShorten = session.presenceInactivityMonitorWakeCount.awaitState(
                    what = "presence monitor wake after shortening timeout to 45s",
                    timeoutMs = 2_000L,
                ) { it > wakesAfterBackground }
                assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)

                // Advance fake monotonic clock past 30s and shorten timeout to 30s -> wakes immediately and enters Away.
                monoMs.addAndGet(35_000L)
                session.updatePresenceConfig(
                    session.presenceConfig.value.copy(autoAwayTimeoutSeconds = 30),
                )
                val _ = session.presenceInactivityMonitorWakeCount.awaitState(
                    what = "presence monitor wake after shortening timeout to 30s",
                    timeoutMs = 2_000L,
                ) { it > wakesAfterFirstShorten }
                val _ = session.presenceConfig.awaitState(
                    what = "auto-away after shortening timeout",
                    timeoutMs = 2_000L,
                ) { it.status == PresenceStatus.AWAY }
                assertTrue(session.autoAwayActive.value)

                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }

    @Test
    fun `friend teleport lure policy handles auto-accept, Busy exemption, offline exclusion, non-friend queueing, and RLVa fallback`() = runBlocking {
        FakeSim().use { sim ->
            val friendId = UUID.randomUUID()
            val strangerId = UUID.randomUUID()
            val collarId = UUID.randomUUID()
            val sc = testScope()
            val session = createTestViewerSession(
                http = noHttp,
                scope = sc,
            )
            try {
                session.connect(
                    loginResult(
                        sim = sim,
                        buddies = listOf(Buddy(id = friendId.toString(), rightsGiven = 1, rightsHas = 1)),
                    ),
                )
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                // 1. Live friend lure with autoAcceptFriendTp=true auto-accepts and sends TeleportLureRequest
                session.updatePresenceConfig(
                    PresenceConfig(
                        status = PresenceStatus.ONLINE,
                        autoAcceptFriendTp = true,
                    ),
                )
                injectAgentIm(sim, friendId, "Best Friend", "Join me at the gallery", dialog = ImDialog.LURE_USER)
                val _ = sim.awaitState(what = "auto-accepted friend TeleportLureRequest") {
                    sim.packets.any { it.first == Msg.TeleportLureRequest }
                }
                assertTrue(
                    "Auto-accepted friend lure must not remain queued in offers",
                    session.offers.value.none { it is app.linkpoint.core.model.PendingOffer.Lure && it.fromAgentId == friendId },
                )

                // 2. Offline friend lure must never auto-accept; it must be queued instead
                val lureCountAfterFirst = sim.packets.count { it.first == Msg.TeleportLureRequest }
                injectAgentIm(sim, friendId, "Best Friend", "Stale offline lure", dialog = ImDialog.LURE_USER, offline = 1)
                val _ = session.offers.awaitState(what = "offline friend lure queued") { list ->
                    list.any { it is app.linkpoint.core.model.PendingOffer.Lure && it.text == "Stale offline lure" }
                }
                assertEquals(lureCountAfterFirst, sim.packets.count { it.first == Msg.TeleportLureRequest })

                // 3. Non-friend lure is queued even when autoAcceptFriendTp=true
                injectAgentIm(sim, strangerId, "Random Stranger", "Come visit", dialog = ImDialog.LURE_USER)
                val _ = session.offers.awaitState(what = "non-friend lure queued") { list ->
                    list.any { it is app.linkpoint.core.model.PendingOffer.Lure && it.fromAgentId == strangerId }
                }
                assertEquals(lureCountAfterFirst, sim.packets.count { it.first == Msg.TeleportLureRequest })

                // 4. Busy mode with busyExemptFriendsFromTpDecline=true exempts friends (queues when autoAccept=false)
                //    while still auto-declining non-friends with DENY_LURE
                session.updatePresenceConfig(
                    PresenceConfig(
                        status = PresenceStatus.BUSY,
                        busyMessage = "In a build session",
                        busyAutoDeclineTp = true,
                        autoAcceptFriendTp = false,
                        busyExemptFriendsFromTpDecline = true,
                    ),
                )
                injectAgentIm(sim, strangerId, "Random Stranger", "Busy test stranger", dialog = ImDialog.LURE_USER)
                val denyReply = sim.awaitState(what = "non-friend Busy DENY_LURE") {
                    sim.imsSent.firstOrNull { it.first == ImDialog.DENY_LURE && it.second == strangerId }
                }
                assertEquals("In a build session", denyReply.third)

                injectAgentIm(sim, friendId, "Best Friend", "Busy exempt friend lure", dialog = ImDialog.LURE_USER)
                val _ = session.offers.awaitState(what = "Busy exempt friend lure queued") { list ->
                    list.any { it is app.linkpoint.core.model.PendingOffer.Lure && it.text == "Busy exempt friend lure" }
                }
                assertTrue(
                    "Exempt friend must not receive DENY_LURE while Busy",
                    sim.imsSent.none { it.first == ImDialog.DENY_LURE && it.second == friendId },
                )

                // 5. RLVa @tplure=n falls back to queueing the friend lure instead of dropping or sending TeleportLureRequest
                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(collarId, "Collar", "@tplure=n")
                session.updatePresenceConfig(
                    PresenceConfig(
                        status = PresenceStatus.ONLINE,
                        autoAcceptFriendTp = true,
                    ),
                )
                val lureCountBeforeRlva = sim.packets.count { it.first == Msg.TeleportLureRequest }
                injectAgentIm(sim, friendId, "Best Friend", "Blocked by RLVa", dialog = ImDialog.LURE_USER)
                val _ = session.offers.awaitState(what = "RLVa-blocked friend lure queued") { list ->
                    list.any { it is app.linkpoint.core.model.PendingOffer.Lure && it.text == "Blocked by RLVa" }
                }
                assertEquals(lureCountBeforeRlva, sim.packets.count { it.first == Msg.TeleportLureRequest })

                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }
}
