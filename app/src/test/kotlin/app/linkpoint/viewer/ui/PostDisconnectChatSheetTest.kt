package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.viewer.hasRetainedLiveChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class PostDisconnectChatSheetTest {
    private fun resolveAppFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun `hasRetainedLiveChat ignores historical entries and detects live local, IM, group, and conference messages`() {
        val peerId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val groupId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val confId = UUID.fromString("33333333-3333-3333-3333-333333333333")

        assertFalse(hasRetainedLiveChat(emptyList(), emptyMap(), emptyMap()))

        val historicalLocal = ChatEntry(
            id = -1L,
            kind = ChatKind.LOCAL,
            fromId = peerId,
            fromName = "Maya Lin",
            text = "Previous session line",
            timestampMs = 1_000L,
            isHistorical = true,
        )
        val historicalGroup = GroupChatEntry(
            id = -2L,
            groupId = groupId,
            fromId = peerId,
            fromName = "Maya Lin",
            text = "Previous group line",
            timestampMs = 1_500L,
            isHistorical = true,
        )
        assertFalse(
            hasRetainedLiveChat(
                chat = listOf(historicalLocal),
                groupChat = mapOf(groupId to listOf(historicalGroup)),
                conferenceChat = emptyMap(),
            ),
        )

        val liveLocal = historicalLocal.copy(id = 1L, isHistorical = false)
        assertTrue(hasRetainedLiveChat(listOf(liveLocal), emptyMap(), emptyMap()))

        val liveGroup = historicalGroup.copy(id = 2L, isHistorical = false)
        assertTrue(hasRetainedLiveChat(emptyList(), mapOf(groupId to listOf(liveGroup)), emptyMap()))

        val liveConf = ConferenceChatEntry(
            id = 3L,
            sessionId = confId,
            fromId = peerId,
            fromName = "Maya Lin",
            text = "Conference message",
            timestampMs = 2_000L,
        )
        assertTrue(hasRetainedLiveChat(emptyList(), emptyMap(), mapOf(confId to listOf(liveConf))))
    }

    @Test
    fun `PostDisconnectChatLogic filters live messages chronologically across Local, IM, and Groups`() {
        val selfId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val mayaId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val julesId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val imSessionMaya = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val confId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val groupId = UUID.fromString("55555555-5555-5555-5555-555555555555")

        val chat = listOf(
            ChatEntry(
                id = -10L,
                kind = ChatKind.LOCAL,
                fromId = mayaId,
                fromName = "Maya Lin",
                text = "Old history",
                timestampMs = 500L,
                isHistorical = true,
            ),
            ChatEntry(
                id = 2L,
                kind = ChatKind.SYSTEM,
                fromId = null,
                fromName = "System",
                text = "Region connection lost.",
                timestampMs = 2_000L,
            ),
            ChatEntry(
                id = 1L,
                kind = ChatKind.LOCAL,
                fromId = mayaId,
                fromName = "Maya Lin",
                text = "Did you grab the landmark?",
                timestampMs = 1_000L,
            ),
            ChatEntry(
                id = 4L,
                kind = ChatKind.IM,
                fromId = selfId,
                fromName = "You",
                text = "On my way back",
                sessionId = imSessionMaya,
                outgoing = true,
                timestampMs = 4_000L,
                peerName = "Maya Lin",
            ),
            ChatEntry(
                id = 3L,
                kind = ChatKind.IM,
                fromId = mayaId,
                fromName = "Maya Lin",
                text = "Ping me when you reconnect",
                sessionId = imSessionMaya,
                outgoing = false,
                timestampMs = 3_000L,
                peerName = "Maya Lin",
            ),
        )

        val local = PostDisconnectChatLogic.buildLocalTranscript(chat)
        assertEquals(listOf(1L, 2L), local.map { it.id })
        assertEquals("Did you grab the landmark?", local[0].bodyText)
        assertEquals("Region connection lost.", local[1].bodyText)

        val imThreads = PostDisconnectChatLogic.buildImThreads(
            chat = chat,
            conferenceChat = mapOf(
                confId to listOf(
                    ConferenceChatEntry(
                        id = 5L,
                        sessionId = confId,
                        fromId = julesId,
                        fromName = "Jules Vance",
                        text = "Meet at Sandbox Cordova",
                        timestampMs = 5_000L,
                    ),
                ),
            ),
            conferenceSessions = mapOf(
                confId to ConferenceSession(sessionId = confId, title = "Builders"),
            ),
            selfId = selfId,
        )
        assertEquals(2, imThreads.size)
        assertEquals("Builders", imThreads[0].title)
        assertEquals("Maya Lin", imThreads[1].title)
        assertEquals(listOf(3L, 4L), imThreads[1].messages.map { it.id })

        val groupThreads = PostDisconnectChatLogic.buildGroupThreads(
            groupChat = mapOf(
                groupId to listOf(
                    GroupChatEntry(
                        id = -9L,
                        groupId = groupId,
                        fromId = mayaId,
                        fromName = "Maya Lin",
                        text = "Old group history",
                        timestampMs = 100L,
                        isHistorical = true,
                    ),
                    GroupChatEntry(
                        id = 6L,
                        groupId = groupId,
                        fromId = julesId,
                        fromName = "Jules Vance",
                        text = "Region restarting soon",
                        timestampMs = 6_000L,
                    ),
                ),
            ),
            groups = listOf(GroupInfo(id = groupId, name = "Sandbox Builders", acceptNotices = true)),
        )
        assertEquals(1, groupThreads.size)
        assertEquals("Sandbox Builders", groupThreads.single().title)
        assertEquals(listOf(6L), groupThreads.single().messages.map { it.id })
        assertEquals("im_$mayaId", imThreads[1].aiThreadKey)
        assertEquals("group_$groupId", groupThreads.single().aiThreadKey)

        // Outgoing-only IM thread recovers peerId via XOR sessionId so opt-out still matches.
        val outgoingPeerId = UUID.fromString("66666666-6666-6666-6666-666666666666")
        val outgoingSessionId = app.linkpoint.core.net.Messages.imSessionId(selfId, outgoingPeerId)
        val outgoingOnlyThreads = PostDisconnectChatLogic.buildImThreads(
            chat = listOf(
                ChatEntry(
                    id = 99L,
                    kind = ChatKind.IM,
                    fromId = selfId,
                    fromName = "You",
                    text = "See you soon",
                    sessionId = outgoingSessionId,
                    outgoing = true,
                    timestampMs = 9_000L,
                    peerName = "Outgoing Peer",
                ),
            ),
            conferenceChat = emptyMap(),
            conferenceSessions = emptyMap(),
            selfId = selfId,
        )
        assertEquals(1, outgoingOnlyThreads.size)
        assertEquals("im_$outgoingPeerId", outgoingOnlyThreads.single().aiThreadKey)
    }

    @Test
    fun `login disconnect banner, ViewerHost, and PostDisconnectChatSheet satisfy read-only and cleanup contracts`() {
        val hostSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        val loginSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()
        val sheetSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PostDisconnectChatSheet.kt").readText()

        // ViewerHost exposes retained disconnect chat state and clears transcripts on dismiss and logout.
        assertTrue(hostSrc.contains("val hasRetainedDisconnectChat"))
        assertTrue(hostSrc.contains("fun clearRetainedChat()"))
        val dismissFn = hostSrc.substringAfter("fun dismissDisconnectNotice()").substringBefore("\n    }")
        assertTrue("dismissDisconnectNotice must clear retained chat", dismissFn.contains("session.clearRetainedChat()"))
        val logoutFn = hostSrc.substringAfter("fun logout()").substringBefore("\n    }")
        assertTrue("logout must clear retained chat", logoutFn.contains("session.clearRetainedChat()"))

        // LoginScreen renders View Chat button in disconnect banner and clears retained chat on saved-account switch.
        assertTrue(loginSrc.contains("login_disconnect_view_chat"))
        assertTrue(loginSrc.contains("PostDisconnectChatSheet("))
        assertTrue(loginSrc.contains("host.clearRetainedChat()"))

        // PostDisconnectChatSheet uses ThemedBottomSheet, read-only TranscriptList, tabs, and omits connected-only actions.
        assertTrue(sheetSrc.contains("ThemedBottomSheet("))
        assertTrue(sheetSrc.contains("readOnly = true"))
        assertTrue(sheetSrc.contains("post_disconnect_chat_tab_local"))
        assertTrue(sheetSrc.contains("post_disconnect_chat_tab_im"))
        assertTrue(sheetSrc.contains("post_disconnect_chat_tab_groups"))
        assertTrue(sheetSrc.contains("post_disconnect_chat_reconnect"))
        assertTrue(sheetSrc.contains("selectableGroup()"))
        assertTrue(sheetSrc.contains("linkpointAssertiveAlert()"))
        assertFalse("Read-only sheet must not include chat composer", sheetSrc.contains("Composer("))
        assertFalse("Read-only sheet must not include block action", sheetSrc.contains("onToggleBlock"))
        assertFalse("Read-only sheet must not include profile lookup", sheetSrc.contains("onOpenProfile"))
        assertFalse("Read-only sheet must not include teleport action", sheetSrc.contains("onTeleportLandmark"))
        assertFalse("Read-only sheet must not include voice controls", sheetSrc.contains("voice"))
    }
}
