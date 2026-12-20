package app.linkpoint.core

import app.linkpoint.core.chat.LocalChatCommandParser
import app.linkpoint.core.chat.ParsedLocalChat
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.GestureStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.UUID

class GesturePlaybackSessionTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(port: Int, agent: UUID) = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 91,
        simIp = "127.0.0.1",
        simPort = port,
        seedCapability = "",
        firstName = "Gesture",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun avatarAnimationPacket(avatarId: UUID, vararg animIds: UUID): Outgoing {
        val w = WireWriter()
        w.uuid(avatarId)
        w.u8(animIds.size)
        animIds.forEachIndexed { idx, id ->
            w.uuid(id)
            w.s32(idx + 1)
        }
        w.u8(0)
        w.u8(0)
        return Outgoing(Msg.AvatarAnimation, w.toByteArray(), reliable = true)
    }

    @Test
    fun animationWaitWaitsForStartAndFinishAndHonorsZeroSecondWaitWithoutFloor() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.gestureAnimStartAckTimeoutMs = 1_500L
                session.gestureAnimWaitTimeoutMs = 5_000L

                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "WaveAndSpeak",
                    steps = listOf(
                        GestureStep.Animation("wave", animId, stop = false),
                        GestureStep.Wait(waitSeconds = 0f, waitForAnimations = true, waitForTime = false),
                        GestureStep.Chat("after-anim"),
                        GestureStep.Wait(waitSeconds = 0f, waitForAnimations = false, waitForTime = false),
                        GestureStep.Chat("after-zero-wait"),
                    ),
                    loaded = true,
                )

                val playback = async { session.executeGestureSteps(gesture) }

                // Wait until the viewer has sent the AgentAnimation start packet.
                val _ = sim.awaitPacket(Msg.AgentAnimation, timeoutMs = 2_000L)
                // Simulator echoes the animation as active.
                sim.inject(avatarAnimationPacket(sim.agent, animId))
                delay(80L)
                // Chat must not have been sent yet while the animation is still active.
                assertFalse("Chat should wait for animation completion", "after-anim" in sim.chatSeen)

                // Simulator clears the animation -> playback should resume immediately.
                sim.inject(avatarAnimationPacket(sim.agent))
                val firstChat = sim.awaitChat(timeoutMs = 2_000L) { it == "after-anim" }
                val secondChat = sim.awaitChat(timeoutMs = 2_000L) { it == "after-zero-wait" }
                assertEquals("after-anim", firstChat)
                assertEquals("after-zero-wait", secondChat)
                playback.await()
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun combinedTimeAndAnimationWaitSatisfiesBothConcurrently() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.gestureAnimStartAckTimeoutMs = 1_500L
                session.gestureAnimWaitTimeoutMs = 5_000L

                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "CombinedWait",
                    steps = listOf(
                        GestureStep.Animation("bow", animId, stop = false),
                        GestureStep.Wait(waitSeconds = 0.25f, waitForAnimations = true, waitForTime = true),
                        GestureStep.Chat("combined-done"),
                    ),
                    loaded = true,
                )

                val startMs = System.currentTimeMillis()
                val playback = async { session.executeGestureSteps(gesture) }

                val _ = sim.awaitPacket(Msg.AgentAnimation, timeoutMs = 2_000L)
                // Animation starts quickly and finishes at ~100ms, before the 250ms timer expires.
                sim.inject(avatarAnimationPacket(sim.agent, animId))
                delay(100L)
                sim.inject(avatarAnimationPacket(sim.agent))
                delay(50L)
                // Timer (250ms) has not elapsed yet, so chat must still be waiting.
                assertFalse("Combined wait must still wait for remaining time", "combined-done" in sim.chatSeen)

                val chat = sim.awaitChat(timeoutMs = 2_000L) { it == "combined-done" }
                val elapsedMs = System.currentTimeMillis() - startMs
                assertEquals("combined-done", chat)
                assertTrue("Combined wait should last at least ~200ms, got ${elapsedMs}ms", elapsedMs >= 200L)
                assertTrue("Combined wait should run concurrently without summing durations, got ${elapsedMs}ms", elapsedMs < 1_000L)
                playback.await()
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun animationWaitUnblocksAfterStartAckTimeoutWhenSimNeverEchoes() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.gestureAnimStartAckTimeoutMs = 120L
                session.gestureAnimWaitTimeoutMs = 5_000L

                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "MissingAck",
                    steps = listOf(
                        GestureStep.Animation("missing", animId, stop = false),
                        GestureStep.Wait(waitSeconds = 0f, waitForAnimations = true, waitForTime = false),
                        GestureStep.Chat("after-start-ack-timeout"),
                    ),
                    loaded = true,
                )

                val startMs = System.currentTimeMillis()
                session.executeGestureSteps(gesture)
                val elapsedMs = System.currentTimeMillis() - startMs

                val chat = sim.awaitChat(timeoutMs = 2_000L) { it == "after-start-ack-timeout" }
                assertEquals("after-start-ack-timeout", chat)
                assertTrue("Should unblock after start-ack timeout without waiting full 5s, got ${elapsedMs}ms", elapsedMs < 2_000L)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun animationWaitUnblocksAfterMaxTimeoutForLoopingAnimation() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.gestureAnimStartAckTimeoutMs = 1_000L
                session.gestureAnimWaitTimeoutMs = 180L

                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "LoopingAnim",
                    steps = listOf(
                        GestureStep.Animation("loop", animId, stop = false),
                        GestureStep.Wait(waitSeconds = 0f, waitForAnimations = true, waitForTime = false),
                        GestureStep.Chat("after-max-timeout"),
                    ),
                    loaded = true,
                )

                val startMs = System.currentTimeMillis()
                val playback = async { session.executeGestureSteps(gesture) }
                val _ = sim.awaitPacket(Msg.AgentAnimation, timeoutMs = 2_000L)
                // Animation stays active forever (looping).
                sim.inject(avatarAnimationPacket(sim.agent, animId))

                playback.await()
                val elapsedMs = System.currentTimeMillis() - startMs
                val chat = sim.awaitChat(timeoutMs = 2_000L) { it == "after-max-timeout" }
                assertEquals("after-max-timeout", chat)
                assertTrue("Looping anim should unblock near max timeout, got ${elapsedMs}ms", elapsedMs in 140L..2_000L)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun stopStepRemovesTrackedAnimationBeforeWait() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.gestureAnimStartAckTimeoutMs = 2_000L
                session.gestureAnimWaitTimeoutMs = 5_000L

                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "StartThenStop",
                    steps = listOf(
                        GestureStep.Animation("wave", animId, stop = false),
                        GestureStep.Animation("wave", animId, stop = true),
                        GestureStep.Wait(waitSeconds = 0f, waitForAnimations = true, waitForTime = false),
                        GestureStep.Chat("after-stop"),
                    ),
                    loaded = true,
                )

                val startMs = System.currentTimeMillis()
                session.executeGestureSteps(gesture)
                val elapsedMs = System.currentTimeMillis() - startMs
                val chat = sim.awaitChat(timeoutMs = 2_000L) { it == "after-stop" }
                assertEquals("after-stop", chat)
                assertTrue("Stopped animation should not cause wait, got ${elapsedMs}ms", elapsedMs < 500L)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun disconnectCancelsActiveGestureWaitImmediately() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.gestureAnimStartAckTimeoutMs = 5_000L
                session.gestureAnimWaitTimeoutMs = 15_000L

                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "LongWait",
                    steps = listOf(
                        GestureStep.Animation("wave", animId, stop = false),
                        GestureStep.Wait(waitSeconds = 10f, waitForAnimations = true, waitForTime = true),
                        GestureStep.Chat("must-not-send"),
                    ),
                    loaded = true,
                )

                val playback = async { session.executeGestureSteps(gesture) }
                val _ = sim.awaitPacket(Msg.AgentAnimation, timeoutMs = 2_000L)

                val logoutStartMs = System.currentTimeMillis()
                session.logout()
                playback.await()
                val cancelElapsedMs = System.currentTimeMillis() - logoutStartMs

                assertTrue("Disconnect must exit gesture wait promptly, got ${cancelElapsedMs}ms", cancelElapsedMs < 2_000L)
                assertFalse("Steps after cancelled wait must not execute", "must-not-send" in sim.chatSeen)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    private fun decodeChatFromViewerPackets(sim: FakeSim): List<ParsedLocalChat> = sim.packets
        .filter { (msgId, _) -> msgId == Msg.ChatFromViewer }
        .map { (_, body) ->
            val r = WireReader(body)
            r.uuid()
            r.uuid()
            val msg = r.str2()
            val chatType = r.u8()
            val channel = r.s32()
            ParsedLocalChat(message = msg, chatType = chatType, channel = channel)
        }

    @Test
    fun gestureChatStepsRouteChannelsRangesEmotesAndSkipBarePrefixes() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))

                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "ChannelsAndRanges",
                    steps = listOf(
                        GestureStep.Chat("/1 dance"),
                        GestureStep.Chat("/-42 reset hud"),
                        GestureStep.Chat("/shout hello everyone"),
                        GestureStep.Chat("/whisper psst"),
                        GestureStep.Chat("/say normal line"),
                        GestureStep.Chat("/me waves"),
                        GestureStep.Chat("/1   "),
                        GestureStep.Chat("/shout"),
                        GestureStep.Chat("   "),
                        GestureStep.Chat("plain chat"),
                    ),
                    loaded = true,
                )

                session.executeGestureSteps(gesture)
                val _ = sim.awaitChat(timeoutMs = 2_000L) { it == "plain chat" }

                assertEquals(
                    listOf(
                        ParsedLocalChat("dance", LocalChatCommandParser.CHAT_TYPE_SAY, 1),
                        ParsedLocalChat("reset hud", LocalChatCommandParser.CHAT_TYPE_SAY, -42),
                        ParsedLocalChat("hello everyone", LocalChatCommandParser.CHAT_TYPE_SHOUT, 0),
                        ParsedLocalChat("psst", LocalChatCommandParser.CHAT_TYPE_WHISPER, 0),
                        ParsedLocalChat("normal line", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                        ParsedLocalChat("/me waves", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                        ParsedLocalChat("plain chat", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                    ),
                    decodeChatFromViewerPackets(sim),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun sendChatParsesGestureReplacementTextChannelsRangesAndDefaultChatType() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))

                session.setActiveGesturesForTest(
                    listOf(
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "ChannelReplace",
                            trigger = "!hud",
                            replaceWith = "/77 toggle",
                            steps = emptyList(),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "ShoutReplace",
                            trigger = "!yell",
                            replaceWith = "/shout LOOK OUT",
                            steps = emptyList(),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "WhisperReplace",
                            trigger = "!quiet",
                            replaceWith = "/whisper hush",
                            steps = emptyList(),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "BarePrefixReplace",
                            trigger = "!bare",
                            replaceWith = "/1   ",
                            steps = emptyList(),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "PlainReplace",
                            trigger = "!plain",
                            replaceWith = "hello there",
                            steps = emptyList(),
                            loaded = true,
                        ),
                    ),
                )

                session.sendChat("!hud", chatType = LocalChatCommandParser.CHAT_TYPE_SHOUT, channel = 0)
                session.sendChat("!yell", chatType = LocalChatCommandParser.CHAT_TYPE_SAY, channel = 0)
                session.sendChat("!quiet", chatType = LocalChatCommandParser.CHAT_TYPE_SHOUT, channel = 0)
                session.sendChat("!bare", chatType = LocalChatCommandParser.CHAT_TYPE_SAY, channel = 0)
                session.sendChat("!plain", chatType = LocalChatCommandParser.CHAT_TYPE_WHISPER, channel = 0)

                val _ = sim.awaitChat(timeoutMs = 2_000L) { it == "hello there" }

                assertEquals(
                    listOf(
                        ParsedLocalChat("toggle", LocalChatCommandParser.CHAT_TYPE_SHOUT, 77),
                        ParsedLocalChat("LOOK OUT", LocalChatCommandParser.CHAT_TYPE_SHOUT, 0),
                        ParsedLocalChat("hush", LocalChatCommandParser.CHAT_TYPE_WHISPER, 0),
                        ParsedLocalChat("hello there", LocalChatCommandParser.CHAT_TYPE_WHISPER, 0),
                    ),
                    decodeChatFromViewerPackets(sim),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun rlvaSendChatRestrictionBlocksChannelZeroGestureStepsButAllowsScriptChannels() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.rlva.enabled = true
                val _ = session.rlva.processCommand(UUID.randomUUID(), "Gag", "@sendchat=n")
                assertFalse(session.rlva.canSendChat(0))
                assertTrue(session.rlva.canSendChat(55))
                assertTrue(session.rlva.canSendChat(-99))

                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "RlvaMixedChannels",
                    steps = listOf(
                        GestureStep.Chat("blocked public say"),
                        GestureStep.Chat("/shout blocked shout"),
                        GestureStep.Chat("/whisper blocked whisper"),
                        GestureStep.Chat("/me blocked emote"),
                        GestureStep.Chat("/55 allow positive"),
                        GestureStep.Chat("/-99 allow negative"),
                    ),
                    loaded = true,
                )

                session.executeGestureSteps(gesture)
                val _ = sim.awaitChat(timeoutMs = 2_000L) { it == "allow negative" }

                assertEquals(
                    listOf(
                        ParsedLocalChat("allow positive", LocalChatCommandParser.CHAT_TYPE_SAY, 55),
                        ParsedLocalChat("allow negative", LocalChatCommandParser.CHAT_TYPE_SAY, -99),
                    ),
                    decodeChatFromViewerPackets(sim),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun masterSwitchDisabledSkipsChatTriggerAndKeepsActiveGestures() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            var enabled = false
            val session = ViewerSession(
                noHttp,
                sc,
                gesturesEnabled = { enabled },
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "Wave",
                    trigger = "/wave",
                    replaceWith = "waves hello",
                    steps = listOf(
                        GestureStep.Animation("wave", animId, stop = false),
                        GestureStep.Chat("gesture-fired"),
                    ),
                    loaded = true,
                )
                session.setActiveGesturesForTest(listOf(gesture))

                session.sendChat("/wave")
                val sent = sim.awaitChat(timeoutMs = 2_000L) { it == "/wave" }
                assertEquals("/wave", sent)
                delay(100L)
                assertFalse("Gesture chat step must not fire when disabled", "gesture-fired" in sim.chatSeen)
                assertTrue("No AgentAnimation packet should be sent when disabled", sim.packets.none { it.first == Msg.AgentAnimation })
                assertEquals("Active gestures must remain preserved when muted", listOf(gesture), session.activeGestures.value)

                // Re-enable and confirm trigger fires again without re-activating
                enabled = true
                session.sendChat("/wave")
                val replacement = sim.awaitChat(timeoutMs = 2_000L) { it == "waves hello" }
                assertEquals("waves hello", replacement)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun masterSwitchDisabledEmitsNoticeOnExplicitPlayWithoutSendingPackets() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(
                noHttp,
                sc,
                gesturesEnabled = { false },
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "Cheer",
                    steps = listOf(GestureStep.Chat("hooray")),
                    loaded = true,
                )

                val noticeDeferred = async {
                    withTimeout(2_000L) {
                        session.notices.first {
                            it is ViewerNotice.Info && it.typedReason == SessionNoticeReason.GesturesDisabled
                        }
                    }
                }
                delay(20L)
                session.playGesture(gesture)
                val notice = noticeDeferred.await()
                assertTrue(notice is ViewerNotice.Info)
                delay(100L)
                assertTrue("No ChatFromViewer packets should be sent when disabled", sim.chatSeen.isEmpty())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun localOnlyPreviewEmitsZeroPacketsAndRendersLocalChatAndSound() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                val animId = UUID.randomUUID()
                val soundId = UUID.randomUUID()
                val localChat = mutableListOf<String>()
                val localSounds = mutableListOf<UUID>()
                var stoppedLocal = false

                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "LocalDraft",
                    steps = listOf(
                        GestureStep.Animation("wave", animId, stop = false),
                        GestureStep.Sound("chime", soundId),
                        GestureStep.Chat("Hello local preview"),
                        GestureStep.Wait(waitSeconds = 0.05f, waitForAnimations = false, waitForTime = true),
                        GestureStep.Chat("Second line"),
                    ),
                    loaded = true,
                )

                session.executeGestureSteps(
                    gesture = gesture,
                    localOnly = true,
                    onLocalChat = { val _ = localChat.add(it) },
                    onLocalSound = { val _ = localSounds.add(it) },
                    onStopLocalPreview = { stoppedLocal = true },
                )

                delay(100L)
                assertEquals(listOf("Hello local preview", "Second line"), localChat)
                assertEquals(listOf(soundId), localSounds)
                assertTrue("Local preview cleanup callback must run", stoppedLocal)
                assertTrue("Zero AgentAnimation packets in local preview", sim.packets.none { it.first == Msg.AgentAnimation })
                assertTrue("Zero SoundTrigger packets in local preview", sim.packets.none { it.first == Msg.SoundTrigger })
                assertTrue("Zero ChatFromViewer packets in local preview", sim.chatSeen.isEmpty())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun cancellingLivePreviewImmediatelyStopsStartedAnimations() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                val animId = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "CancelableLive",
                    steps = listOf(
                        GestureStep.Animation("dance", animId, stop = false),
                        GestureStep.Wait(waitSeconds = 10f, waitForAnimations = false, waitForTime = true),
                        GestureStep.Chat("never-sent"),
                    ),
                    loaded = true,
                )

                val job = launch { session.executeGestureSteps(gesture, localOnly = false) }
                val _ = sim.awaitPacket(Msg.AgentAnimation, timeoutMs = 2_000L)
                job.cancel()
                job.join()

                fun hasStopAnimPacket(): Boolean = sim.packets.any { (msgId, body) ->
                    if (msgId != Msg.AgentAnimation) return@any false
                    val r = WireReader(body)
                    val _ = r.uuid() // agentId
                    val _ = r.uuid() // sessionId
                    val count = r.u8()
                    var foundStop = false
                    repeat(count) {
                        val id = r.uuid()
                        val start = r.u8() != 0
                        if (id == animId && !start) foundStop = true
                    }
                    foundStop
                }

                sim.awaitCondition(
                    timeoutMs = 2_000L,
                    what = "AgentAnimation stop packet after cancellation",
                ) { hasStopAnimPacket() }
                assertTrue("Expected AgentAnimation stop packet after cancellation", hasStopAnimPacket())
                assertFalse("Cancelled gesture must not send subsequent chat", "never-sent" in sim.chatSeen)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    private data class DecodedSoundTrigger(
        val soundId: UUID,
        val regionHandle: Long,
        val position: Vec3,
    )

    private fun decodeSoundTriggerPackets(sim: FakeSim): List<DecodedSoundTrigger> = sim.packets
        .filter { (msgId, _) -> msgId == Msg.SoundTrigger }
        .map { (_, body) ->
            val r = WireReader(body)
            val soundId = r.uuid()
            val _ = r.uuid() // ownerId
            val _ = r.uuid() // objectId
            val _ = r.uuid() // parentId
            val regionHandle = r.u64()
            val pos = Vec3(r.f32(), r.f32(), r.f32())
            DecodedSoundTrigger(soundId = soundId, regionHandle = regionHandle, position = pos)
        }

    private fun decodeAgentAnimationIds(sim: FakeSim): List<UUID> = sim.packets
        .filter { (msgId, _) -> msgId == Msg.AgentAnimation }
        .flatMap { (_, body) ->
            val r = WireReader(body)
            val _ = r.uuid() // agentId
            val _ = r.uuid() // sessionId
            val count = r.u8()
            buildList(count) {
                repeat(count) {
                    val animId = r.uuid()
                    val _ = r.bool()
                    val _ = add(animId)
                }
            }
        }

    @Test
    fun sendChatPreservesNonSlashChatAndSuppressesBlankSlashTriggers() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                val helloAnim = UUID.randomUUID()
                val howdyAnim = UUID.randomUUID()
                val bowAnim = UUID.randomUUID()

                session.setActiveGesturesForTest(
                    listOf(
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "StarterHello",
                            trigger = "hello",
                            replaceWith = "",
                            steps = listOf(GestureStep.Animation("wave", helloAnim, stop = false)),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "ReplaceLol",
                            trigger = "lol",
                            replaceWith = "laughs out loud",
                            steps = listOf(GestureStep.Animation("laugh", howdyAnim, stop = false)),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "SlashBow",
                            trigger = "/bow",
                            replaceWith = "",
                            steps = listOf(GestureStep.Animation("bow", bowAnim, stop = false)),
                            loaded = true,
                        ),
                    ),
                )

                session.sendChat("hello")
                session.sendChat("hello everyone")
                session.sendChat("Oh hello there!")
                session.sendChat("That was lol!")
                session.sendChat("/bow")
                session.sendChat("/bow good evening")

                val _ = sim.awaitChat(timeoutMs = 2_000L) { it == "good evening" }
                val _ = sim.awaitPacket(Msg.AgentAnimation, timeoutMs = 2_000L)

                assertEquals(
                    listOf(
                        ParsedLocalChat("hello", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                        ParsedLocalChat("hello everyone", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                        ParsedLocalChat("Oh hello there!", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                        ParsedLocalChat("That was laughs out loud!", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                        ParsedLocalChat("good evening", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                    ),
                    decodeChatFromViewerPackets(sim),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun sendChatExecutesAllMatchedGesturesAndStripsAllSlashTriggersInOneMessage() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                val helloAnim = UUID.randomUUID()
                val bowAnim1 = UUID.randomUUID()
                val bowAnim2 = UUID.randomUUID()

                session.setActiveGesturesForTest(
                    listOf(
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "StarterHello",
                            trigger = "hello",
                            replaceWith = "",
                            steps = listOf(GestureStep.Animation("wave", helloAnim, stop = false)),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "SlashBowPrimary",
                            trigger = "/bow",
                            replaceWith = "",
                            steps = listOf(GestureStep.Animation("bow1", bowAnim1, stop = false)),
                            loaded = true,
                        ),
                        ActiveGesture(
                            itemId = UUID.randomUUID(),
                            assetId = UUID.randomUUID(),
                            name = "SlashBowSecondary",
                            trigger = "/bow",
                            replaceWith = "",
                            steps = listOf(GestureStep.Animation("bow2", bowAnim2, stop = false)),
                            loaded = true,
                        ),
                    ),
                )

                session.sendChat("hello /bow")

                val _ = sim.awaitChat(timeoutMs = 2_000L) { it == "hello" }
                sim.awaitCondition(
                    timeoutMs = 2_000L,
                    what = "all three matched gesture animations to start",
                ) {
                    decodeAgentAnimationIds(sim).toSet().containsAll(setOf(helloAnim, bowAnim1, bowAnim2))
                }

                assertEquals(
                    setOf(helloAnim, bowAnim1, bowAnim2),
                    decodeAgentAnimationIds(sim).toSet(),
                )
                assertEquals(
                    listOf(ParsedLocalChat("hello", LocalChatCommandParser.CHAT_TYPE_SAY, 0)),
                    decodeChatFromViewerPackets(sim),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun executeGestureStepsReadsLiveCircuitPositionAndRegionHandleAfterWait() = runBlocking {
        FakeSim().use { sim1 ->
            FakeSim().use { sim2 ->
                val sc = scope()
                val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                val secondCircuit = Circuit(
                    scope = sc,
                    remote = InetSocketAddress("127.0.0.1", sim2.socket.localPort),
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    session.connect(login(sim1.socket.localPort, sim1.agent))
                    secondCircuit.start()

                    val initialPos = Vec3(10f, 20f, 30f)
                    val initialHandle = 111_222_333L
                    session._agentPosition.value = initialPos
                    session._region.value = RegionInfo(name = "RegionOne", access = 13, handle = initialHandle)

                    val anim1 = UUID.randomUUID()
                    val snd1 = UUID.randomUUID()
                    val anim2 = UUID.randomUUID()
                    val snd2 = UUID.randomUUID()
                    val gesture = ActiveGesture(
                        itemId = UUID.randomUUID(),
                        assetId = UUID.randomUUID(),
                        name = "CrossRegionGesture",
                        steps = listOf(
                            GestureStep.Animation("anim1", anim1, stop = false),
                            GestureStep.Sound("snd1", snd1),
                            GestureStep.Wait(waitSeconds = 0.25f, waitForAnimations = false, waitForTime = true),
                            GestureStep.Animation("anim2", anim2, stop = false),
                            GestureStep.Sound("snd2", snd2),
                            GestureStep.Chat("after-region-change"),
                        ),
                        loaded = true,
                    )

                    val playback = async { session.executeGestureSteps(gesture) }

                    val _ = sim1.awaitPacket(Msg.SoundTrigger, timeoutMs = 2_000L)

                    val updatedPos = Vec3(210f, 95f, 42f)
                    val updatedHandle = 999_888_777L
                    session._agentPosition.value = updatedPos
                    session._region.value = RegionInfo(name = "RegionTwo", access = 21, handle = updatedHandle)
                    session.circuit = secondCircuit

                    val chatOnSim2 = sim2.awaitChat(timeoutMs = 2_000L) { it == "after-region-change" }
                    playback.await()

                    assertEquals("after-region-change", chatOnSim2)
                    assertEquals(listOf(anim1), decodeAgentAnimationIds(sim1))
                    assertEquals(
                        listOf(DecodedSoundTrigger(snd1, initialHandle, initialPos)),
                        decodeSoundTriggerPackets(sim1),
                    )
                    assertFalse("sim1 must not receive post-wait chat", "after-region-change" in sim1.chatSeen)

                    assertEquals(listOf(anim2), decodeAgentAnimationIds(sim2))
                    assertEquals(
                        listOf(DecodedSoundTrigger(snd2, updatedHandle, updatedPos)),
                        decodeSoundTriggerPackets(sim2),
                    )
                } finally {
                    secondCircuit.close()
                    session.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun executeGestureStepsStopsCleanlyWhenCircuitBecomesNullDuringWait() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                val anim1 = UUID.randomUUID()
                val anim2 = UUID.randomUUID()
                val gesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "NullCircuitMidWait",
                    steps = listOf(
                        GestureStep.Animation("before", anim1, stop = false),
                        GestureStep.Wait(waitSeconds = 0.15f, waitForAnimations = false, waitForTime = true),
                        GestureStep.Animation("after", anim2, stop = false),
                        GestureStep.Chat("should-not-send"),
                    ),
                    loaded = true,
                )

                val playback = async { session.executeGestureSteps(gesture) }
                val _ = sim.awaitPacket(Msg.AgentAnimation, timeoutMs = 2_000L)
                session.circuit = null

                playback.await()
                assertEquals(listOf(anim1), decodeAgentAnimationIds(sim))
                assertFalse("Post-wait chat must not send after circuit becomes null", "should-not-send" in sim.chatSeen)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun executeGestureStepsHonorsWaitsUpToMaxWaitSecondsLimit() = runTest {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                withContext(Dispatchers.Default) {
                    session.connect(login(sim.socket.localPort, sim.agent))
                }

                val twentyFiveSecondGesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "Wait25Seconds",
                    steps = listOf(
                        GestureStep.Wait(waitSeconds = 25f, waitForAnimations = false, waitForTime = true),
                        GestureStep.Chat("after-25s"),
                    ),
                    loaded = true,
                )
                val start25 = testScheduler.currentTime
                session.executeGestureSteps(twentyFiveSecondGesture)
                val elapsed25 = testScheduler.currentTime - start25
                assertEquals(25_000L, elapsed25)

                val fortyFiveSecondGesture = ActiveGesture(
                    itemId = UUID.randomUUID(),
                    assetId = UUID.randomUUID(),
                    name = "Wait45SecondsClamped",
                    steps = listOf(
                        GestureStep.Wait(waitSeconds = 45f, waitForAnimations = false, waitForTime = true),
                        GestureStep.Chat("after-clamped-30s"),
                    ),
                    loaded = true,
                )
                val start45 = testScheduler.currentTime
                session.executeGestureSteps(fortyFiveSecondGesture)
                val elapsed45 = testScheduler.currentTime - start45
                assertEquals(30_000L, elapsed45)

                withContext(Dispatchers.Default) {
                    val _ = sim.awaitChat(timeoutMs = 2_000L) { it == "after-clamped-30s" }
                }
                assertEquals(
                    listOf(
                        ParsedLocalChat("after-25s", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                        ParsedLocalChat("after-clamped-30s", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
                    ),
                    decodeChatFromViewerPackets(sim),
                )
            } finally {
                withContext(Dispatchers.Default) {
                    session.logout()
                }
                sc.cancel()
            }
        }
    }
}
