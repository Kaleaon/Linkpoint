package app.linkpoint.viewer.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.sim.LocalGridServer
import app.linkpoint.core.terrain.TerrainPatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class WorldChatBarTest {

    @Test
    fun parseLocalChatCommandHandlesSayShoutWhisperAndBlank() {
        assertNull(parseLocalChatCommand("   "))

        val say = parseLocalChatCommand("Hello world", LocalChatRange.SAY)
        assertEquals(ParsedLocalChatCommand("Hello world", chatType = 1, channel = 0), say)

        val shout = parseLocalChatCommand("  Attention!  ", LocalChatRange.SHOUT)
        assertEquals(ParsedLocalChatCommand("Attention!", chatType = 2, channel = 0), shout)

        val whisper = parseLocalChatCommand("psst", LocalChatRange.WHISPER)
        assertEquals(ParsedLocalChatCommand("psst", chatType = 0, channel = 0), whisper)
    }

    @Test
    fun parseLocalChatCommandSupportsSlashChannelsAndPreservesEmotes() {
        val positiveChannel = parseLocalChatCommand("/1 dance", LocalChatRange.SAY)
        assertEquals(ParsedLocalChatCommand("dance", chatType = 1, channel = 1), positiveChannel)

        val negativeChannel = parseLocalChatCommand("/-42 reset hud", LocalChatRange.SHOUT)
        assertEquals(ParsedLocalChatCommand("reset hud", chatType = 2, channel = -42), negativeChannel)

        // Channel prefix with no message body should be ignored cleanly.
        assertNull(parseLocalChatCommand("/1   ", LocalChatRange.SAY))

        // Standard SL emote /me must remain on channel 0 intact.
        val emote = parseLocalChatCommand("/me waves hello", LocalChatRange.SAY)
        assertEquals(ParsedLocalChatCommand("/me waves hello", chatType = 1, channel = 0), emote)
    }

    @Test
    fun localChatRangeCyclesSayShoutWhisperSay() {
        assertEquals(LocalChatRange.SHOUT, LocalChatRange.SAY.next())
        assertEquals(LocalChatRange.WHISPER, LocalChatRange.SHOUT.next())
        assertEquals(LocalChatRange.SAY, LocalChatRange.WHISPER.next())
    }

    @Test
    fun worldScreenWiresBottomChatBarWithKeyboardFocusAndSendSupport() {
        fun read(relPath: String): String {
            val f = listOf(File(relPath), File("app", relPath)).first { it.exists() }
            return f.readText()
        }

        val worldScreen = read("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val chatBar = read("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")

        assertTrue("WorldScreen must render WorldChatBar", worldScreen.contains("WorldChatBar("))
        assertTrue("WorldChatBar must be anchored at BottomCenter", worldScreen.contains(".align(Alignment.BottomCenter)"))
        assertTrue("WorldChatBar must suppress 3D WASD keys while focused", chatBar.contains(".worldTextInputFocus(host.worldInput)"))
        assertTrue("WorldChatBar must support keyboard Send", chatBar.contains("ImeAction.Send"))
        assertTrue("WorldChatBar must dispatch local chat via host.session.sendChat", chatBar.contains("host.session.sendChat("))
        assertTrue(
            "WorldScreen must restore viewport focus on chat dismissal",
            worldScreen.contains("shouldRestoreViewportFocusAfterChatDismissal("),
        )
        assertTrue("WorldScreen must restore viewport focus after HUD touch clicks", worldScreen.contains("shouldRestoreViewportFocusAfterHudTouch("))
        assertTrue("WorldScreen must guard SIT_OR_STAND against disconnected sessions", worldScreen.contains("host.session.state.value == ConnectionState.CONNECTED"))
    }

    @Test
    fun focusRecoveryRestoresViewportOnHudTouchAndChatDismissalWhilePreservingKeyboardTraversal() {
        // Touch click on non-text HUD button restores viewport focus when no overlay or text input is active.
        assertTrue(
            shouldRestoreViewportFocusAfterHudTouch(
                isTouchMode = true,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )
        // Touching a text field or opening an overlay must NOT steal focus back to the 3D surface.
        assertEquals(
            false,
            shouldRestoreViewportFocusAfterHudTouch(
                isTouchMode = true,
                anyOverlayOpen = false,
                textInputFocused = true,
            ),
        )
        assertEquals(
            false,
            shouldRestoreViewportFocusAfterHudTouch(
                isTouchMode = true,
                anyOverlayOpen = true,
                textInputFocused = false,
            ),
        )
        // Keyboard traversal (Shift+Tab -> InputMode.Keyboard) must NOT be overridden.
        assertEquals(
            false,
            shouldRestoreViewportFocusAfterHudTouch(
                isTouchMode = false,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )

        // Chat dismissal restores viewport focus in touch mode OR when keyboard Escape cleared HUD focus.
        assertTrue(
            shouldRestoreViewportFocusAfterChatDismissal(
                isActive = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                isTouchMode = true,
                composeHudFocused = true,
            ),
        )
        assertTrue(
            shouldRestoreViewportFocusAfterChatDismissal(
                isActive = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                isTouchMode = false,
                composeHudFocused = false,
            ),
        )
        // Shift+Tab moving keyboard focus from chat bar to another HUD button must stay on that HUD button.
        assertEquals(
            false,
            shouldRestoreViewportFocusAfterChatDismissal(
                isActive = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                isTouchMode = false,
                composeHudFocused = true,
            ),
        )
    }

    @Test
    fun resolveSitTargetIdFallsBackToObjectFullIdAndIgnoresAvatars() {
        val objId = java.util.UUID.randomUUID()
        val explicitId = java.util.UUID.randomUUID()
        val simObj = app.linkpoint.core.scene.SimObject(localId = 10L, fullId = objId)

        val fallbackHit = app.linkpoint.core.scene.PickHit(
            obj = simObj,
            distance = 3f,
            worldPoint = app.linkpoint.core.scene.Vec3.ZERO,
            localPoint = app.linkpoint.core.scene.Vec3.ZERO,
            faceIndex = 0,
            uv = app.linkpoint.core.scene.Vec3.ZERO,
            isAvatar = false,
            fullId = null,
        )
        assertEquals(objId, resolveSitTargetId(fallbackHit))

        val explicitHit = fallbackHit.copy(fullId = explicitId)
        assertEquals(explicitId, resolveSitTargetId(explicitHit))

        val avatarHit = explicitHit.copy(isAvatar = true)
        assertNull(resolveSitTargetId(avatarHit))
        assertNull(resolveSitTargetId(null))
    }

    @Test
    fun parseViewerSlashCommandSupportsLumiyaNavigationSocialAndChatCommands() {
        assertNull(parseViewerSlashCommand("   "))

        // Local coordinates via spaces, commas, or slashes
        assertEquals(
            SlashCommandAction.TeleportLocalCoords(128f, 64f, 30f),
            parseViewerSlashCommand("/tp 128 64 30"),
        )
        assertEquals(
            SlashCommandAction.TeleportLocalCoords(128f, 64f, null),
            parseViewerSlashCommand("/tp 128, 64"),
        )

        // Region + coords or SLurl
        assertEquals(
            SlashCommandAction.TeleportDestination("Ahern", 128f, 128f, 25f),
            parseViewerSlashCommand("/tp Ahern/128/128/25"),
        )
        assertEquals(
            SlashCommandAction.TeleportDestination("Ahern", 100f, 200f, 35f),
            parseViewerSlashCommand("/tp secondlife://Ahern/100/200/35"),
        )
        assertEquals(
            SlashCommandAction.TeleportDestination("Sandbox Island", 50f, 60f, 22f),
            parseViewerSlashCommand("/tp Sandbox Island 50 60 22"),
        )

        // Home, Set Home, Landmark, Follow, Stop, LookAt
        assertEquals(SlashCommandAction.TeleportHome, parseViewerSlashCommand("/home"))
        assertEquals(SlashCommandAction.TeleportHome, parseViewerSlashCommand("/gth"))
        assertEquals(SlashCommandAction.SetHomeHere, parseViewerSlashCommand("/sethome"))
        assertEquals(SlashCommandAction.CreateLandmarkHere(null), parseViewerSlashCommand("/landmark"))
        assertEquals(SlashCommandAction.CreateLandmarkHere("Club Dock"), parseViewerSlashCommand("/landmark Club Dock"))
        assertEquals(SlashCommandAction.FollowResident("Pal Friendly"), parseViewerSlashCommand("/follow Pal Friendly"))
        assertEquals(SlashCommandAction.StopAutoPilot, parseViewerSlashCommand("/stop"))
        assertEquals(SlashCommandAction.LookAtResident("Pal"), parseViewerSlashCommand("/lookat Pal"))

        // Chat range overrides & emotes & channels
        assertEquals(
            SlashCommandAction.SendChat("hello everyone", LocalChatRange.SHOUT.chatType, 0),
            parseViewerSlashCommand("/shout hello everyone", LocalChatRange.SAY),
        )
        assertEquals(
            SlashCommandAction.SendChat("quiet message", LocalChatRange.WHISPER.chatType, 0),
            parseViewerSlashCommand("/whisper quiet message", LocalChatRange.SHOUT),
        )
        assertEquals(
            SlashCommandAction.SendChat("normal say", LocalChatRange.SAY.chatType, 0),
            parseViewerSlashCommand("/say normal say", LocalChatRange.SHOUT),
        )
        assertEquals(
            SlashCommandAction.SendChat("/me dances", LocalChatRange.SAY.chatType, 0),
            parseViewerSlashCommand("/me dances", LocalChatRange.SAY),
        )
        assertEquals(
            SlashCommandAction.SendChat("activate", LocalChatRange.SAY.chatType, 42),
            parseViewerSlashCommand("/42 activate", LocalChatRange.SAY),
        )
    }

    @Test
    fun dispatchChatOrSlashCommandResultReturnsStructuredStatusAndErrorWithoutClearingUnmatchedQuery() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-slash-result-test").toFile()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )

            // Disconnected session ignores commands cleanly
            val disconnected = dispatchChatOrSlashCommandResult(session, "/stop")
            assertTrue(disconnected is SlashCommandDispatchResult.Ignored)
            assertFalse(disconnected.clearInput)

            LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
                val login = LoginClient.login(http, LoginRequest(grid, "Slash Tester", "local", deviceId = "dev-slash-res"))
                session.connect(login)

                // Blank input is ignored
                val blank = dispatchChatOrSlashCommandResult(session, "   ")
                assertTrue(blank is SlashCommandDispatchResult.Ignored)
                assertFalse(blank.clearInput)

                // Valid /stop returns Status and clears input
                val stopped = dispatchChatOrSlashCommandResult(session, "/stop")
                assertTrue("Expected Status for /stop, got $stopped", stopped is SlashCommandDispatchResult.Status)
                assertTrue(stopped.clearInput)
                assertTrue((stopped as SlashCommandDispatchResult.Status).message.contains("Auto-Pilot", ignoreCase = true))

                // Unmatched /follow returns Error and preserves input text (clearInput == false)
                val missingFollow = dispatchChatOrSlashCommandResult(session, "/follow NobodyHere")
                assertTrue("Expected Error for unmatched /follow, got $missingFollow", missingFollow is SlashCommandDispatchResult.Error)
                assertFalse("Unmatched /follow must not clear input", missingFollow.clearInput)
                assertTrue((missingFollow as SlashCommandDispatchResult.Error).message.contains("NobodyHere"))

                // Unmatched /lookat returns Error and preserves input text (clearInput == false)
                val missingLookAt = dispatchChatOrSlashCommandResult(session, "/lookat GhostResident")
                assertTrue("Expected Error for unmatched /lookat, got $missingLookAt", missingLookAt is SlashCommandDispatchResult.Error)
                assertFalse("Unmatched /lookat must not clear input", missingLookAt.clearInput)
                assertTrue((missingLookAt as SlashCommandDispatchResult.Error).message.contains("GhostResident"))

                session.logout()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun stopSlashCommandRoutesThroughHostStopWalkToWaypoint() {
        fun read(relPath: String): String {
            val f = listOf(File(relPath), File("app", relPath)).first { it.exists() }
            return f.readText()
        }

        val chatBar = read("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        assertTrue(
            "dispatchChatOrSlashCommand(host, ...) must wire onStopAutoPilot to host.stopWalkToWaypoint",
            chatBar.contains("onStopAutoPilot = { reason -> host.stopWalkToWaypoint(reason) }"),
        )
        assertTrue(
            "SlashCommandAction.StopAutoPilot must invoke onStopAutoPilot(\"Auto-Pilot stopped\")",
            chatBar.contains("SlashCommandAction.StopAutoPilot -> onStopAutoPilot(\"Auto-Pilot stopped\")"),
        )
    }

    @Test
    fun compactPhoneChatBarProvidesAtLeast180DpInputWidthAndKeepsRangeChannelLabels() {
        val width360 = computeChatBarInputWidthDp(360f)
        assertTrue(
            "Expected >= 180dp usable BasicTextField width on 360dp phone, got ${width360}dp",
            width360 >= 180f,
        )
        val width390 = computeChatBarInputWidthDp(390f)
        assertTrue("Expected >= 210dp usable width on 390dp phone, got ${width390}dp", width390 >= 210f)
        val width412 = computeChatBarInputWidthDp(412f)
        assertTrue("Expected >= 230dp usable width on 412dp phone, got ${width412}dp", width412 >= 230f)

        fun read(relPath: String): String {
            val f = listOf(File(relPath), File("app", relPath)).first { it.exists() }
            return f.readText()
        }

        val chatBar = read("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        val worldScreen = read("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue("WorldChatBar must expose compactLayout parameter", chatBar.contains("compactLayout: Boolean = false"))
        assertTrue("WorldChatBar must preserve world_chat_range_toggle", chatBar.contains("testTag(\"world_chat_range_toggle\")"))
        assertTrue("WorldChatBar must preserve world_chat_channel_label", chatBar.contains("testTag(\"world_chat_channel_label\")"))
        assertTrue("WorldChatBar must preserve world_chat_input", chatBar.contains("testTag(\"world_chat_input\")"))
        assertTrue("WorldChatBar must emit outgoing local chat typing indicators", chatBar.contains("setLocalChatTyping(true)") && chatBar.contains("setLocalChatTyping(false)"))
        assertTrue("WorldChatBar must suppress outgoing local typing for slash commands", chatBar.contains("!text.trimStart().startsWith(\"/\")"))
        assertTrue("WorldChatBar must clear outgoing local typing on disposal", chatBar.contains("DisposableEffect(host)"))
        assertTrue("WorldScreen must wire compactLayout = isCompactChatBar", worldScreen.contains("compactLayout = isCompactChatBar"))
    }

    @Test
    fun computeChatBarInputWidthDpMatchesCompactAndWideChromeBudgets() {
        // Compact (< 420dp): 360 - 16 outer - (8 row + 3*2 gaps + 48 history + 48 range+ch + 48 trailing + 4 inner) = 182dp
        assertEquals(182f, computeChatBarInputWidthDp(360f), 0.01f)
        assertEquals(142f, computeChatBarInputWidthDp(320f), 0.01f)

        // Wide (>= 420dp) with SpeechRecognizer: 500 - 16 - (8 + 5*2 + 48 + 62 + 46 + 6 + 48 + 48 + 48 + 8) = 152dp
        assertEquals(152f, computeChatBarInputWidthDp(500f, speechRecognitionAvailable = true), 0.01f)
        // Wide (>= 420dp) without SpeechRecognizer: saves 48dp dictate button + 2dp gap = +50dp
        assertEquals(202f, computeChatBarInputWidthDp(500f, speechRecognitionAvailable = false), 0.01f)
    }

    @Test
    fun mergeDictatedTextPreservesChannelPrefixesEmotesAndExistingText() {
        assertEquals("hello everyone", mergeDictatedText("", "  hello everyone  "))
        assertEquals("hello everyone", mergeDictatedText("   ", "hello everyone"))
        assertEquals("/1 dance", mergeDictatedText("/1", "dance"))
        assertEquals("/1 dance", mergeDictatedText("/1 ", "dance"))
        assertEquals("/-42 reset hud", mergeDictatedText("/-42", "reset hud"))
        assertEquals("/me waves hello", mergeDictatedText("/me", "waves hello"))
        assertEquals("Hi there how are you", mergeDictatedText("Hi there", "how are you"))
        assertEquals("/1", mergeDictatedText("/1", "   "))

        // Merged dictated text with channel prefix still parses cleanly under Say/Shout/Whisper
        val mergedShout = mergeDictatedText("/7", "attention please")
        assertEquals(
            ParsedLocalChatCommand("attention please", chatType = LocalChatRange.SHOUT.chatType, channel = 7),
            parseLocalChatCommand(mergedShout, LocalChatRange.SHOUT),
        )
        val mergedWhisper = mergeDictatedText("", "quiet note")
        assertEquals(
            ParsedLocalChatCommand("quiet note", chatType = LocalChatRange.WHISPER.chatType, channel = 0),
            parseLocalChatCommand(mergedWhisper, LocalChatRange.WHISPER),
        )
    }

    @Test
    fun worldChatBarWiresVoiceDictationControlsAndManifestQuery() {
        fun read(relPath: String): String {
            val f = listOf(File(relPath), File("app", relPath)).first { it.exists() }
            return f.readText()
        }

        val chatBar = read("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        val manifest = read("src/main/AndroidManifest.xml")
        val settings = read("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt")

        assertTrue("WorldChatBar must create ChatVoiceDictationController", chatBar.contains("ChatVoiceDictationController("))
        assertTrue("WorldChatBar must gate mic button on recognition availability", chatBar.contains("isRecognitionAvailable("))
        assertTrue("WorldChatBar must request RECORD_AUDIO permission via shared controller", chatBar.contains("rememberMicrophonePermissionRequester("))
        assertTrue("WorldChatBar must expose world_chat_dictate mic button", chatBar.contains("testTag(\"world_chat_dictate\")"))
        assertTrue("WorldChatBar must expose world_chat_dictate_status listening indicator", chatBar.contains("testTag(\"world_chat_dictate_status\")"))
        assertTrue("WorldChatBar must read host.autoSendDictatedChat", chatBar.contains("host.autoSendDictatedChat"))
        assertTrue("SettingsScreen must expose auto-send dictated chat toggle", settings.contains("settings_auto_send_dictated_chat_toggle"))
        assertTrue("AndroidManifest must declare RecognitionService query for Android 11+", manifest.contains("android.speech.RecognitionService"))
    }

    private fun testChatEntry(
        id: Long,
        kind: ChatKind = ChatKind.LOCAL,
        fromId: UUID? = UUID.randomUUID(),
        fromName: String = "Maya Lin",
        text: String = "Hello nearby!",
        outgoing: Boolean = false,
    ): ChatEntry = ChatEntry(
        id = id,
        timestampMs = 1_000L + id,
        kind = kind,
        fromId = fromId,
        fromName = fromName,
        text = text,
        outgoing = outgoing,
    )

    @Test
    fun nearbyChatToastQueueSuppressesPreExistingScrollbackAndQueuesIncomingLocalLines() {
        val queue = NearbyChatToastQueue()
        val scrollback = listOf(
            testChatEntry(id = 1L, fromName = "Old Speaker", text = "Earlier scrollback"),
            testChatEntry(id = 2L, fromName = "Old Speaker 2", text = "More scrollback"),
        )

        // Initial ingest establishes high-water mark without showing toasts for scrollback.
        val onMount = queue.ingest(scrollback, nowMs = 10_000L)
        assertTrue("Pre-existing scrollback must never trigger toasts", onMount.isEmpty())

        // Incoming LOCAL, OBJECT_IM, and SYSTEM messages queue up.
        val localMsg = testChatEntry(id = 3L, kind = ChatKind.LOCAL, fromName = "Maya Lin", text = "Concert starts soon")
        val objectMsg = testChatEntry(id = 4L, kind = ChatKind.OBJECT_IM, fromName = "Fountain Script", text = "Water chimes softly")
        val systemMsg = testChatEntry(id = 5L, kind = ChatKind.SYSTEM, fromId = null, fromName = "System", text = "Region restarted")
        val afterNew = queue.ingest(scrollback + listOf(localMsg, objectMsg, systemMsg), nowMs = 11_000L)

        assertEquals(listOf(3L, 4L, 5L), afterNew.map { it.entry.id })
        assertEquals(19_000L, afterNew.first().expiresAtMs)
    }

    @Test
    fun nearbyChatToastQueueFiltersOutgoingImBlankAndMutedSenders() {
        val queue = NearbyChatToastQueue()
        val mutedSender = UUID.randomUUID()
        val normalSender = UUID.randomUUID()
        val mutedLaterSender = UUID.randomUUID()

        assertTrue(queue.ingest(emptyList(), nowMs = 1_000L).isEmpty())

        val entries = listOf(
            testChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = normalSender, text = "Outgoing", outgoing = true),
            testChatEntry(id = 2L, kind = ChatKind.IM, fromId = normalSender, text = "Private IM"),
            testChatEntry(id = 3L, kind = ChatKind.LOCAL, fromId = mutedSender, text = "Muted message"),
            testChatEntry(id = 4L, kind = ChatKind.LOCAL, fromId = normalSender, text = "   "),
            testChatEntry(id = 5L, kind = ChatKind.LOCAL, fromId = normalSender, fromName = "Devon K", text = "Love the lighting!"),
            testChatEntry(id = 6L, kind = ChatKind.LOCAL, fromId = mutedLaterSender, fromName = "Noisy Bot", text = "Buy now!"),
        )
        val queued = queue.ingest(entries, mutedIds = setOf(mutedSender), nowMs = 2_000L)
        assertEquals(listOf(5L, 6L), queued.map { it.entry.id })

        // Newly muting a sender immediately removes their already-queued toast.
        val afterMute = queue.ingest(entries, mutedIds = setOf(mutedSender, mutedLaterSender), nowMs = 3_000L)
        assertEquals(listOf(5L), afterMute.map { it.entry.id })
    }

    @Test
    fun nearbyChatToastQueueCapsAtThreeMostRecentAndExpiresAfterEightSeconds() {
        val queue = NearbyChatToastQueue()
        assertTrue(queue.ingest(emptyList(), nowMs = 0L).isEmpty())

        val m1 = testChatEntry(id = 1L, fromName = "A", text = "Line 1")
        val m2 = testChatEntry(id = 2L, fromName = "B", text = "Line 2")
        val m3 = testChatEntry(id = 3L, fromName = "C", text = "Line 3")
        val m4 = testChatEntry(id = 4L, fromName = "D", text = "Line 4")

        val after1 = queue.ingest(listOf(m1), nowMs = 1_000L)
        assertEquals(listOf(1L), after1.map { it.entry.id })
        val after2 = queue.ingest(listOf(m1, m2), nowMs = 2_000L)
        assertEquals(listOf(1L, 2L), after2.map { it.entry.id })
        val after3 = queue.ingest(listOf(m1, m2, m3), nowMs = 3_000L)
        assertEquals(listOf(1L, 2L, 3L), after3.map { it.entry.id })
        // 4th message within 8s evicts oldest so only the 3 most recent remain.
        val after4 = queue.ingest(listOf(m1, m2, m3, m4), nowMs = 4_000L)
        assertEquals(listOf(2L, 3L, 4L), after4.map { it.entry.id })

        // Earliest remaining toast (m2, arrived at 2_000ms) expires at 10_000ms.
        assertEquals(6_000L, queue.nextExpiryDelayMs(nowMs = 4_000L))
        assertEquals(listOf(2L, 3L, 4L), queue.pruneExpired(nowMs = 9_999L).map { it.entry.id })
        assertEquals(listOf(3L, 4L), queue.pruneExpired(nowMs = 10_000L).map { it.entry.id })
        assertEquals(listOf(4L), queue.pruneExpired(nowMs = 11_000L).map { it.entry.id })
        assertTrue(queue.pruneExpired(nowMs = 12_000L).isEmpty())
        assertNull(queue.nextExpiryDelayMs(nowMs = 12_000L))
    }

    @Test
    fun nearbyChatToastQueueSuppressesAndClearsWhenFeedOrChatScreenIsVisible() {
        val queue = NearbyChatToastQueue()
        assertTrue(queue.ingest(emptyList(), nowMs = 0L).isEmpty())

        val m1 = testChatEntry(id = 1L, text = "Before open")
        assertEquals(listOf(1L), queue.ingest(listOf(m1), nowMs = 1_000L).map { it.entry.id })

        // Opening the feed or Chat tab clears active toasts and advances high-water mark.
        val m2 = testChatEntry(id = 2L, text = "While feed open")
        assertTrue(queue.ingest(listOf(m1, m2), nowMs = 2_000L, suppress = true).isEmpty())
        assertTrue(queue.activeItems().isEmpty())

        // Closing the feed must not replay messages that arrived while suppressed.
        assertTrue(queue.ingest(listOf(m1, m2), nowMs = 3_000L, suppress = false).isEmpty())

        // Subsequent new message after closing feed queues normally.
        val m3 = testChatEntry(id = 3L, text = "After close")
        assertEquals(listOf(3L), queue.ingest(listOf(m1, m2, m3), nowMs = 4_000L, suppress = false).map { it.entry.id })
    }

    @Test
    fun nearbyChatToastQueueHonorsScaledTimeoutAndUpdatesWithoutReplayingScrollback() {
        val queue = NearbyChatToastQueue(timeoutMs = 20_000L)
        val scrollback = listOf(testChatEntry(id = 10L, text = "Scrollback"))
        assertTrue(queue.ingest(scrollback, nowMs = 1_000L).isEmpty())

        val first = testChatEntry(id = 11L, text = "Hello with 20s timeout")
        val afterFirst = queue.ingest(scrollback + first, nowMs = 2_000L)
        assertEquals(listOf(11L), afterFirst.map { it.entry.id })
        assertEquals(22_000L, afterFirst.single().expiresAtMs)
        assertEquals(listOf(11L), queue.pruneExpired(nowMs = 21_999L).map { it.entry.id })

        // Updating timeout must NOT reset lastSeenId or replay scrollback/first.
        queue.updateTimeoutMs(30_000L)
        val second = testChatEntry(id = 12L, text = "Hello with 30s timeout")
        val afterSecond = queue.ingest(scrollback + first + second, nowMs = 22_000L)
        assertEquals(listOf(12L), afterSecond.map { it.entry.id })
        assertEquals(52_000L, afterSecond.single().expiresAtMs)
        assertEquals(30_000L, queue.nextExpiryDelayMs(nowMs = 22_000L))
    }

    @Test
    fun nearbyChatToastQueueHandlesLongMaxValueWithoutOverflowOrAutoExpiry() {
        val queue = NearbyChatToastQueue(timeoutMs = Long.MAX_VALUE)
        assertTrue(queue.ingest(emptyList(), nowMs = 100_000L).isEmpty())

        val msg = testChatEntry(id = 1L, text = "Persistent accessible toast")
        val queued = queue.ingest(listOf(msg), nowMs = 100_000L)
        assertEquals(listOf(1L), queued.map { it.entry.id })
        assertEquals(Long.MAX_VALUE, queued.single().expiresAtMs)
        assertNull(queue.nextExpiryDelayMs(nowMs = 100_000L))
        assertEquals(listOf(1L), queue.pruneExpired(nowMs = Long.MAX_VALUE - 1L).map { it.entry.id })

        // Opening the mini-feed still clears persistent toasts immediately.
        assertTrue(queue.clear().isEmpty())
        assertTrue(queue.activeItems().isEmpty())
    }

    @Test
    fun unreadBadgeOverlayVisibilityAndReducedMotionBehaveAsSpecified() {
        // Unread badge formatting and showFeed suppression
        assertNull(worldChatUnreadBadgeLabel(localUnreadCount = 0, showFeed = false))
        assertNull(worldChatUnreadBadgeLabel(localUnreadCount = -1, showFeed = false))
        assertEquals("1", worldChatUnreadBadgeLabel(localUnreadCount = 1, showFeed = false))
        assertEquals("3", worldChatUnreadBadgeLabel(localUnreadCount = 3, showFeed = false))
        assertEquals("99", worldChatUnreadBadgeLabel(localUnreadCount = 99, showFeed = false))
        assertEquals("99+", worldChatUnreadBadgeLabel(localUnreadCount = 100, showFeed = false))
        assertNull(worldChatUnreadBadgeLabel(localUnreadCount = 5, showFeed = true))

        // Overlay visibility gate
        val sampleToast = listOf(NearbyChatToastItem(testChatEntry(id = 1L), expiresAtMs = 9_000L))
        assertTrue(shouldShowNearbyChatOverlay(showFeed = false, commandError = null, activeToasts = sampleToast))
        assertFalse(shouldShowNearbyChatOverlay(showFeed = true, commandError = null, activeToasts = sampleToast))
        assertFalse(shouldShowNearbyChatOverlay(showFeed = false, commandError = "Unknown command", activeToasts = sampleToast))
        assertFalse(shouldShowNearbyChatOverlay(showFeed = false, commandError = null, activeToasts = emptyList()))

        // Reduced motion disables enter/exit animations
        assertEquals(EnterTransition.None, resolveNearbyChatOverlayEnterTransition(reducedMotion = true))
        assertEquals(ExitTransition.None, resolveNearbyChatOverlayExitTransition(reducedMotion = true))
        assertNotEquals(EnterTransition.None, resolveNearbyChatOverlayEnterTransition(reducedMotion = false))
        assertNotEquals(ExitTransition.None, resolveNearbyChatOverlayExitTransition(reducedMotion = false))
    }

    @Test
    fun worldChatBarWiresUnreadBadgeOverlayStripReducedMotionAndTalkBackDeduplication() {
        fun read(relPath: String): String {
            val f = listOf(File(relPath), File("app", relPath)).first { it.exists() }
            return f.readText()
        }

        val chatBar = read("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        val stringsWorld = read("src/main/res/values/strings_world.xml")

        assertTrue("WorldChatBar must collect chatUnreadState", chatBar.contains("host.session.chatUnreadState.collectAsState()"))
        assertTrue("WorldChatBar must call markLocalChatRead()", chatBar.contains("host.session.markLocalChatRead()"))
        assertTrue("WorldChatBar must format unread badge with formatShellBadgeCount", chatBar.contains("formatShellBadgeCount("))
        assertTrue("WorldChatBar must check rememberReducedMotionEnabled()", chatBar.contains("rememberReducedMotionEnabled()"))
        assertTrue("WorldChatBar must expose world_chat_fading_overlay tag", chatBar.contains("testTag(\"world_chat_fading_overlay\")"))
        assertTrue("WorldChatBar must expose world_chat_history_unread_badge tag", chatBar.contains("testTag(\"world_chat_history_unread_badge\")"))

        // Verify TalkBack deduplication: NearbyChatOverlayStrip must never attach a live region.
        val stripStart = chatBar.indexOf("private fun NearbyChatOverlayStrip(")
        val miniFeedStart = chatBar.indexOf("private fun WorldChatMiniFeed(")
        assertTrue("NearbyChatOverlayStrip must exist", stripStart >= 0 && miniFeedStart > stripStart)
        val stripBody = chatBar.substring(stripStart, miniFeedStart)
        assertFalse("NearbyChatOverlayStrip must not use linkpointPoliteStatus", stripBody.contains("linkpointPoliteStatus"))
        assertFalse("NearbyChatOverlayStrip must not use linkpointAssertiveAlert", stripBody.contains("linkpointAssertiveAlert"))
        assertFalse("NearbyChatOverlayStrip must not set liveRegion", stripBody.contains("liveRegion"))

        // Verify localized accessibility strings in strings_world.xml
        assertTrue(stringsWorld.contains("name=\"world_chat_history_show_cd\""))
        assertTrue(stringsWorld.contains("name=\"world_chat_history_hide_cd\""))
        assertTrue(stringsWorld.contains("name=\"world_chat_history_show_unread_cd\""))
        assertTrue(stringsWorld.contains("name=\"world_chat_toast_open_history_action\""))
    }

    @Test
    fun parseViewerSlashCommandSupportsFirestormCommandsBareAndSlashForms() {
        // gth: altitude in bare and slash forms; bare /gth keeps TeleportHome backward compatibility
        assertEquals(SlashCommandAction.TeleportToAltitude(2000f), parseViewerSlashCommand("gth 2000"))
        assertEquals(SlashCommandAction.TeleportToAltitude(2000f), parseViewerSlashCommand("/gth 2000"))
        assertEquals(SlashCommandAction.TeleportToAltitude(0f), parseViewerSlashCommand("GTH 0"))
        assertEquals(SlashCommandAction.TeleportHome, parseViewerSlashCommand("/gth"))

        // gtp: local region coordinates with optional Z
        assertEquals(SlashCommandAction.TeleportLocalCoords(128f, 128f, 30f), parseViewerSlashCommand("gtp 128 128 30"))
        assertEquals(SlashCommandAction.TeleportLocalCoords(128f, 128f, 30f), parseViewerSlashCommand("/gtp 128 128 30"))
        assertEquals(SlashCommandAction.TeleportLocalCoords(64f, 192f, null), parseViewerSlashCommand("gtp 64 192"))
        assertEquals(SlashCommandAction.TeleportLocalCoords(64f, 192f, 45f), parseViewerSlashCommand("gtp 64,192,45"))

        // flr, tp2cam, tph, clrchat
        assertEquals(SlashCommandAction.TeleportToFloor, parseViewerSlashCommand("flr"))
        assertEquals(SlashCommandAction.TeleportToFloor, parseViewerSlashCommand("/flr"))
        assertEquals(SlashCommandAction.TeleportToCamera, parseViewerSlashCommand("tp2cam"))
        assertEquals(SlashCommandAction.TeleportToCamera, parseViewerSlashCommand("/tp2cam"))
        assertEquals(SlashCommandAction.TeleportHome, parseViewerSlashCommand("tph"))
        assertEquals(SlashCommandAction.TeleportHome, parseViewerSlashCommand("/tph"))
        assertEquals(SlashCommandAction.ClearChat, parseViewerSlashCommand("clrchat"))
        assertEquals(SlashCommandAction.ClearChat, parseViewerSlashCommand("/clrchat"))

        // tp2 <resident>
        assertEquals(SlashCommandAction.TeleportToResident("Pal Friendly"), parseViewerSlashCommand("tp2 Pal Friendly"))
        assertEquals(SlashCommandAction.TeleportToResident("Pal Friendly"), parseViewerSlashCommand("/tp2 Pal Friendly"))

        // mapto <region> [x y z]
        assertEquals(
            SlashCommandAction.TeleportDestination("Ahern", 128f, 128f, 25f),
            parseViewerSlashCommand("mapto Ahern"),
        )
        assertEquals(
            SlashCommandAction.TeleportDestination("Sandbox Island", 50f, 60f, 22f),
            parseViewerSlashCommand("mapto Sandbox Island 50 60 22"),
        )
        assertEquals(
            SlashCommandAction.TeleportDestination("Ahern", 100f, 200f, 35f),
            parseViewerSlashCommand("/mapto Ahern/100/200/35"),
        )

        // dd <meters>
        assertEquals(SlashCommandAction.SetDrawDistance(64f), parseViewerSlashCommand("dd 64"))
        assertEquals(SlashCommandAction.SetDrawDistance(256f), parseViewerSlashCommand("/dd 256"))

        // cao <on|off|toggle>
        assertEquals(SlashCommandAction.SetClientAo(AoCommandMode.ON), parseViewerSlashCommand("cao on"))
        assertEquals(SlashCommandAction.SetClientAo(AoCommandMode.OFF), parseViewerSlashCommand("cao OFF"))
        assertEquals(SlashCommandAction.SetClientAo(AoCommandMode.TOGGLE), parseViewerSlashCommand("/cao toggle"))

        // calc <expression>
        assertEquals(
            SlashCommandAction.EvaluateMath("2+2*3", 8.0, "8"),
            parseViewerSlashCommand("calc 2+2*3"),
        )
        assertEquals(
            SlashCommandAction.EvaluateMath("(2+3)*4", 20.0, "20"),
            parseViewerSlashCommand("/calc (2+3)*4"),
        )

        // Normal local chat phrases remain channel 0 chat
        assertEquals(
            SlashCommandAction.SendChat("hello everyone", LocalChatRange.SAY.chatType, 0),
            parseViewerSlashCommand("hello everyone"),
        )
        assertEquals(
            SlashCommandAction.SendChat("stop that", LocalChatRange.SAY.chatType, 0),
            parseViewerSlashCommand("stop that"),
        )
    }

    @Test
    fun parseViewerSlashCommandRespectsCommandLineToggleOff() {
        val bareCommands = listOf(
            "gth 2000",
            "gtp 128 128 30",
            "flr",
            "tp2cam",
            "tp2 Pal",
            "tph",
            "mapto Ahern",
            "dd 64",
            "cao off",
            "clrchat",
            "calc 2+2",
            "gth abc",
            "dd -10",
        )
        for (cmd in bareCommands) {
            assertEquals(
                "Expected SendChat when command line is disabled for '$cmd'",
                SlashCommandAction.SendChat(cmd, LocalChatRange.SAY.chatType, 0),
                parseViewerSlashCommand(cmd, commandLineEnabled = false),
            )
            assertNull(
                "Expected no validation error when command line is disabled for '$cmd'",
                validateSlashCommandError(cmd, commandLineEnabled = false),
            )
            assertFalse(
                "Expected bare '$cmd' not to be treated as command input when disabled",
                isViewerChatBarCommandInput(cmd, commandLineEnabled = false),
            )
        }

        // Slash-prefixed commands still work when bare command line is disabled
        assertEquals(
            SlashCommandAction.TeleportToAltitude(2000f),
            parseViewerSlashCommand("/gth 2000", commandLineEnabled = false),
        )
        assertEquals(
            SlashCommandAction.TeleportHome,
            parseViewerSlashCommand("/gth", commandLineEnabled = false),
        )
        assertEquals(
            SlashCommandAction.SetDrawDistance(64f),
            parseViewerSlashCommand("/dd 64", commandLineEnabled = false),
        )
        assertEquals(
            SlashCommandAction.TeleportToCamera,
            parseViewerSlashCommand("/tp2cam", commandLineEnabled = false),
        )
        assertEquals(
            SlashCommandAction.SetClientAo(AoCommandMode.OFF),
            parseViewerSlashCommand("/cao off", commandLineEnabled = false),
        )
        assertTrue(isViewerChatBarCommandInput("/gth 2000", commandLineEnabled = false))
    }

    @Test
    fun malformedFirestormCommandsReturnNullAndValidationErrorWithoutLeakingToChat() {
        val malformed = listOf(
            "gth",
            "gth abc",
            "gth -10",
            "/gth abc",
            "gtp",
            "gtp 128",
            "gtp a b c",
            "flr now",
            "tp2cam extra",
            "tp2",
            "tph now",
            "mapto",
            "mapto 128 128",
            "dd",
            "dd -10",
            "dd 0",
            "dd far",
            "/dd -10",
            "cao",
            "cao maybe",
            "clrchat all",
            "calc",
            "calc 1/0",
            "calc 2+*3",
            "calc Runtime.getRuntime()",
        )
        for (input in malformed) {
            assertNull("Malformed '$input' must not parse into an action or SendChat", parseViewerSlashCommand(input))
            assertNotNull("Malformed '$input' must return an inline validation error", validateSlashCommandError(input))
            assertTrue("Malformed '$input' must be excluded from translation preview", isViewerChatBarCommandInput(input))
        }
    }

    @Test
    fun safeMathExpressionEvaluatorHandlesArithmeticAndRejectsUnsafeInput() {
        assertEquals(MathEvalResult.Success(8.0, "8"), SafeMathExpressionEvaluator.evaluate("2+2*3"))
        assertEquals(MathEvalResult.Success(12.0, "12"), SafeMathExpressionEvaluator.evaluate("(2 + 2) * 3"))
        assertEquals(MathEvalResult.Success(2.5, "2.5"), SafeMathExpressionEvaluator.evaluate("5 / 2"))
        assertEquals(MathEvalResult.Success(-3.0, "-3"), SafeMathExpressionEvaluator.evaluate("-5 + 2"))
        assertEquals(MathEvalResult.Success(256.0, "256"), SafeMathExpressionEvaluator.evaluate("2^8"))
        assertEquals(MathEvalResult.Success(1.0, "1"), SafeMathExpressionEvaluator.evaluate("10 % 3"))
        assertEquals(MathEvalResult.Success(0.0, "0"), SafeMathExpressionEvaluator.evaluate("0 * -5"))

        assertTrue(SafeMathExpressionEvaluator.evaluate("1 / 0") is MathEvalResult.Error)
        assertTrue(SafeMathExpressionEvaluator.evaluate("5 % 0") is MathEvalResult.Error)
        assertTrue(SafeMathExpressionEvaluator.evaluate("(2 + 3") is MathEvalResult.Error)
        assertTrue(SafeMathExpressionEvaluator.evaluate("()") is MathEvalResult.Error)
        assertTrue(SafeMathExpressionEvaluator.evaluate("Math.sin(1)") is MathEvalResult.Error)
    }

    @Test
    fun dispatchChatOrSlashCommandExecutesFirestormCommandsAndRespectsToggle() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-firestorm-cmd-test").toFile()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
                val login = LoginClient.login(http, LoginRequest(grid, "Firestorm Tester", "local", deviceId = "dev-fs-cmd"))
                session.connect(login)

                val sentChats = mutableListOf<Triple<String, Int, Int>>()
                val sendRecorder: (String, Int, Int) -> Unit = { msg, type, ch -> sentChats += Triple(msg, type, ch) }

                // gth 2000 & clamping to 4096
                val gthOk = dispatchChatOrSlashCommandResult(session, "gth 2000", onSendChat = sendRecorder)
                assertEquals(SlashCommandDispatchResult.Status("Teleporting to altitude 2000 m"), gthOk)
                val gthClamped = dispatchChatOrSlashCommandResult(session, "gth 9999", onSendChat = sendRecorder)
                assertEquals(SlashCommandDispatchResult.Status("Teleporting to altitude 4096 m"), gthClamped)

                // gtp 128 128 30
                val gtpOk = dispatchChatOrSlashCommandResult(session, "gtp 128 128 30", onSendChat = sendRecorder)
                assertEquals(SlashCommandDispatchResult.Status("Teleporting to 128, 128, 30"), gtpOk)

                // flr: error when heightmap not loaded, status when heightmap patch present
                session.heightmap.clear()
                val flrMissing = dispatchChatOrSlashCommandResult(session, "flr", onSendChat = sendRecorder)
                assertTrue(flrMissing is SlashCommandDispatchResult.Error)
                assertFalse(flrMissing.clearInput)

                val curPos = session.agentPosition.value ?: Vec3(128f, 128f, 30f)
                val patchX = curPos.x.toInt().coerceIn(0, 255) / 16
                val patchY = curPos.y.toInt().coerceIn(0, 255) / 16
                session.heightmap.put(TerrainPatch(patchX, patchY, FloatArray(16 * 16) { 24.5f }))
                val flrOk = dispatchChatOrSlashCommandResult(session, "flr", onSendChat = sendRecorder)
                assertEquals(SlashCommandDispatchResult.Status("Teleporting to ground (24 m)"), flrOk)

                // tp2cam: error when unavailable, status when camera eye provided
                val camUnavailable = dispatchChatOrSlashCommandResult(
                    session,
                    "tp2cam",
                    onSendChat = sendRecorder,
                    cameraEyeProvider = { null },
                )
                assertTrue(camUnavailable is SlashCommandDispatchResult.Error)
                assertFalse(camUnavailable.clearInput)

                val camOk = dispatchChatOrSlashCommandResult(
                    session,
                    "tp2cam",
                    onSendChat = sendRecorder,
                    cameraEyeProvider = { Vec3(100f, 150f, 80f) },
                )
                assertEquals(SlashCommandDispatchResult.Status("Teleporting to camera (100, 150, 80)"), camOk)

                // tp2: unmatched resident returns Error and preserves input
                val tp2Missing = dispatchChatOrSlashCommandResult(session, "tp2 MissingResident", onSendChat = sendRecorder)
                assertTrue(tp2Missing is SlashCommandDispatchResult.Error)
                assertFalse(tp2Missing.clearInput)

                // tph -> TeleportHome
                val tphOk = dispatchChatOrSlashCommandResult(session, "tph", onSendChat = sendRecorder)
                assertEquals(SlashCommandDispatchResult.Status("Teleporting home"), tphOk)

                // dd -> clamps to supported viewer range (32..512 m)
                var recordedDd = -1f
                val ddOk = dispatchChatOrSlashCommandResult(
                    session,
                    "dd 64",
                    onSendChat = sendRecorder,
                    onSetDrawDistance = { meters ->
                        recordedDd = meters
                        meters
                    },
                )
                assertEquals(64f, recordedDd, 0.01f)
                assertEquals(SlashCommandDispatchResult.Status("Draw distance set to 64 m"), ddOk)

                val ddClampedHigh = dispatchChatOrSlashCommandResult(
                    session,
                    "dd 2048",
                    onSendChat = sendRecorder,
                    onSetDrawDistance = { meters ->
                        recordedDd = meters
                        meters
                    },
                )
                assertEquals(512f, recordedDd, 0.01f)
                assertEquals(SlashCommandDispatchResult.Status("Draw distance set to 512 m"), ddClampedHigh)

                // cao on / off / toggle
                var aoState = false
                val aoHandler: (AoCommandMode) -> Boolean = { mode ->
                    aoState = when (mode) {
                        AoCommandMode.ON -> true
                        AoCommandMode.OFF -> false
                        AoCommandMode.TOGGLE -> !aoState
                    }
                    aoState
                }
                assertEquals(
                    SlashCommandDispatchResult.Status("Client AO enabled"),
                    dispatchChatOrSlashCommandResult(session, "cao on", onSendChat = sendRecorder, onSetAoEnabled = aoHandler),
                )
                assertTrue(aoState)
                assertEquals(
                    SlashCommandDispatchResult.Status("Client AO disabled"),
                    dispatchChatOrSlashCommandResult(session, "cao off", onSendChat = sendRecorder, onSetAoEnabled = aoHandler),
                )
                assertFalse(aoState)
                assertEquals(
                    SlashCommandDispatchResult.Status("Client AO enabled"),
                    dispatchChatOrSlashCommandResult(session, "cao toggle", onSendChat = sendRecorder, onSetAoEnabled = aoHandler),
                )
                assertTrue(aoState)

                // clrchat invokes clear callback
                var cleared = false
                val clrOk = dispatchChatOrSlashCommandResult(
                    session,
                    "clrchat",
                    onSendChat = sendRecorder,
                    onClearChat = { cleared = true },
                )
                assertTrue(cleared)
                assertEquals(SlashCommandDispatchResult.Status("Chat history cleared"), clrOk)

                // calc appends local system message and returns Status
                val calcOk = dispatchChatOrSlashCommandResult(session, "calc 2+2*3", onSendChat = sendRecorder)
                assertEquals(SlashCommandDispatchResult.Status("2+2*3 = 8"), calcOk)
                assertTrue(
                    "Expected calc result to be appended as a local system message",
                    session.chat.value.any { it.kind == ChatKind.SYSTEM && it.text == "2+2*3 = 8" },
                )

                // Malformed command does not send to channel 0
                val badCmd = dispatchChatOrSlashCommandResult(session, "gth abc", onSendChat = sendRecorder)
                assertEquals(SlashCommandDispatchResult.Ignored, badCmd)
                assertTrue("No Firestorm command should have leaked to channel 0", sentChats.isEmpty())

                // When commandLineEnabled is false, bare Firestorm command sends as normal channel 0 chat
                val bareDisabled = dispatchChatOrSlashCommandResult(
                    session,
                    "gth 2000",
                    commandLineEnabled = false,
                    onSendChat = sendRecorder,
                )
                assertEquals(SlashCommandDispatchResult.ChatSent, bareDisabled)
                assertEquals(listOf(Triple("gth 2000", LocalChatRange.SAY.chatType, 0)), sentChats)

                session.logout()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
