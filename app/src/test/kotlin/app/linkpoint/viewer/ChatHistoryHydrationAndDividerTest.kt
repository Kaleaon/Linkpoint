package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.data.ChatHistoryHydrator
import app.linkpoint.viewer.data.ChatLogNavigationTarget
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.ui.buildImThreadSummaries
import app.linkpoint.viewer.ui.components.ChatAnnouncementCoalescer
import app.linkpoint.viewer.ui.findHistoryDividerIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class ChatHistoryHydrationAndDividerTest {
    private fun resolveAppFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun `ChatLogStore loadRecentByChannel enforces 50-per-channel, 20-thread cap, and account isolation`() {
        val tempDir = Files.createTempDirectory("chat_tail_hydration_test").toFile()
        try {
            val store = ChatLogStore(tempDir)
            val accountA = "agni_Aria_Vance"
            val accountB = "agni_Other_Resident"

            // Write 65 local lines for account A; only the newest 50 should return in chronological order.
            for (i in 1..65) {
                store.append(
                    accountA,
                    ChatLogRecord(
                        timestampMs = 1_000L + i,
                        channelKey = ChatLogStore.CHANNEL_LOCAL,
                        channelLabel = "Local Chat",
                        senderName = "Resident",
                        message = "local-$i",
                        outgoing = false,
                    ),
                )
            }

            // Write 25 distinct IM/group threads with increasing recency.
            for (threadIdx in 1..25) {
                val sid = UUID(0L, threadIdx.toLong())
                store.append(
                    accountA,
                    ChatLogRecord(
                        timestampMs = 10_000L + threadIdx * 100L,
                        channelKey = "im_$sid",
                        channelLabel = "IM · Peer $threadIdx",
                        senderName = "Peer $threadIdx",
                        message = "msg-$threadIdx",
                        outgoing = false,
                    ),
                )
            }

            // Write a separate account's transcript that must never bleed into account A.
            store.append(
                accountB,
                ChatLogRecord(
                    timestampMs = 999_999L,
                    channelKey = ChatLogStore.CHANNEL_LOCAL,
                    channelLabel = "Local Chat",
                    senderName = "Other",
                    message = "secret-account-b",
                    outgoing = false,
                ),
            )

            val recentA = store.loadRecentByChannel(accountA)
            val localA = recentA[ChatLogStore.CHANNEL_LOCAL]
            assertNotNull(localA)
            assertEquals(50, localA!!.size)
            assertEquals("local-16", localA.first().message)
            assertEquals("local-65", localA.last().message)

            val nonLocalKeys = recentA.keys.filter { it != ChatLogStore.CHANNEL_LOCAL }
            assertEquals(20, nonLocalKeys.size)
            // Threads 6..25 are the 20 most recent; threads 1..5 were trimmed.
            val oldestKept = "im_${UUID(0L, 6L)}"
            val newestKept = "im_${UUID(0L, 25L)}"
            val evicted = "im_${UUID(0L, 5L)}"
            assertTrue(oldestKept in nonLocalKeys)
            assertTrue(newestKept in nonLocalKeys)
            assertFalse(evicted in nonLocalKeys)

            // Account B only sees its own log.
            val recentB = store.loadRecentByChannel(accountB)
            assertEquals(setOf(ChatLogStore.CHANNEL_LOCAL), recentB.keys)
            assertEquals(listOf("secret-account-b"), recentB[ChatLogStore.CHANNEL_LOCAL]?.map { it.message })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `ChatHistoryHydrator recovers IM peerId via Messages imSessionId XOR and resolves peerName`() {
        val selfId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val ariaId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val kaelenId = UUID.fromString("99999999-8888-7777-6666-555555555555")
        val groupId = UUID.fromString("77777777-6666-5555-4444-333333333333")

        val ariaSession = Messages.imSessionId(selfId, ariaId)
        val kaelenSession = Messages.imSessionId(selfId, kaelenId)

        val recordsByChannel = linkedMapOf(
            ChatLogStore.CHANNEL_LOCAL to listOf(
                ChatLogRecord(1_000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "Bystander", "Hello sandbox", false),
            ),
            "im_$ariaSession" to listOf(
                ChatLogRecord(2_000L, "im_$ariaSession", "IM · Aria Vance", "Me", "On my way", true),
            ),
            "im_$kaelenSession" to listOf(
                ChatLogRecord(2_500L, "im_$kaelenSession", "IM · IM", "Me", "Ping", true),
            ),
            "group_$groupId" to listOf(
                ChatLogRecord(3_000L, "group_$groupId", "Group · Builders", "Aria Vance", "Rezzed platform", false),
            ),
        )

        val firstPass = ChatHistoryHydrator.hydrate(
            recordsByChannel = recordsByChannel,
            selfId = selfId,
            knownNames = emptyMap(),
            friends = listOf(Friend(id = kaelenId, name = "Kaelen Frost", online = true, rightsGiven = 0, rightsHas = 0)),
        )
        val secondPass = ChatHistoryHydrator.hydrate(
            recordsByChannel = recordsByChannel,
            selfId = selfId,
            knownNames = emptyMap(),
            friends = listOf(Friend(id = kaelenId, name = "Kaelen Frost", online = true, rightsGiven = 0, rightsHas = 0)),
        )

        // Deterministic negative IDs across reconnects.
        assertEquals(firstPass.chatEntries.map { it.id }, secondPass.chatEntries.map { it.id })
        assertTrue(firstPass.chatEntries.all { it.id < 0L && it.isHistorical })
        assertEquals(firstPass.chatEntries.size, firstPass.chatEntries.map { it.id }.toSet().size)

        val ariaEntry = firstPass.chatEntries.first { it.sessionId == ariaSession }
        assertEquals(ChatKind.IM, ariaEntry.kind)
        assertEquals(ariaId, ariaEntry.fromId)
        assertEquals("Aria Vance", ariaEntry.peerName)

        val kaelenEntry = firstPass.chatEntries.first { it.sessionId == kaelenSession }
        assertEquals(kaelenId, kaelenEntry.fromId)
        assertEquals("Kaelen Frost", kaelenEntry.peerName)

        // Outgoing-only hydrated IM threads resolve recipient peerName in Messages summaries.
        val summaries = buildImThreadSummaries(
            ims = firstPass.chatEntries.filter { it.kind == ChatKind.IM },
            offers = emptyList(),
            openPeerId = null,
            openPeerName = "",
            selfId = selfId,
        )
        assertEquals(listOf("Kaelen Frost", "Aria Vance"), summaries.map { it.peerName })

        val groupList = firstPass.groupEntries[groupId]
        assertNotNull(groupList)
        assertEquals(1, groupList!!.size)
        assertTrue(groupList.single().id < 0L)
        assertTrue(groupList.single().isHistorical)
        assertEquals("Rezzed platform", groupList.single().text)
    }

    @Test
    fun `ChatHistoryHydrator resolveNavigationTarget routes local, IM, and group log cards`() {
        val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val peerId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val imSession = Messages.imSessionId(selfId, peerId)
        val groupId = UUID.fromString("33333333-3333-3333-3333-333333333333")

        val localTarget = ChatHistoryHydrator.resolveNavigationTarget(
            record = ChatLogRecord(1_000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "Aria", "Hi", false),
            selfId = selfId,
        )
        assertEquals(ChatLogNavigationTarget.Local, localTarget)

        val imTarget = ChatHistoryHydrator.resolveNavigationTarget(
            record = ChatLogRecord(2_000L, "im_$imSession", "IM · Aria Vance", "Aria Vance", "Relogged?", false),
            selfId = selfId,
        )
        assertEquals(ChatLogNavigationTarget.Im(peerId, "Aria Vance"), imTarget)

        val groupTarget = ChatHistoryHydrator.resolveNavigationTarget(
            record = ChatLogRecord(3_000L, "group_$groupId", "Group · Builders", "Aria Vance", "Ready", false),
            selfId = selfId,
            groups = listOf(GroupInfo(groupId, "Sandbox Builders", acceptNotices = true)),
        )
        assertEquals(ChatLogNavigationTarget.Group(groupId, "Sandbox Builders"), groupTarget)
    }

    @Test
    fun `findHistoryDividerIndex places Previous session divider accurately`() {
        assertNull(findHistoryDividerIndex(emptyList()))
        assertNull(findHistoryDividerIndex(listOf(false, false)))
        assertEquals(1, findHistoryDividerIndex(listOf(true, true)))
        assertEquals(1, findHistoryDividerIndex(listOf(true, true, false, false)))
        assertEquals(0, findHistoryDividerIndex(listOf(true, false)))
    }

    @Test
    fun `ChatAnnouncementCoalescer ignores historical chat and group chat entries`() {
        val coalescer = ChatAnnouncementCoalescer(throttleMs = 0L)
        assertFalse(coalescer.ingest(emptyList()))
        val historical = ChatEntry(
            id = -10L,
            kind = ChatKind.LOCAL,
            fromId = null,
            fromName = "Aria Vance",
            text = "Restored line",
            timestampMs = 1_000L,
            isHistorical = true,
        )
        assertFalse(coalescer.ingest(listOf(historical)))
        assertFalse(coalescer.hasPending)

        val groupId = UUID.randomUUID()
        assertFalse(coalescer.ingestGroupChat(emptyList()))
        val historicalGroup = GroupChatEntry(
            id = -20L,
            groupId = groupId,
            fromId = null,
            fromName = "Aria Vance",
            text = "Restored group line",
            timestampMs = 1_000L,
            isHistorical = true,
        )
        assertFalse(coalescer.ingestGroupChat(listOf(historicalGroup)))
        assertFalse(coalescer.hasPending)
    }

    @Test
    fun `ViewerHost, BackgroundNotificationManager, ChatScreen, and PresenceAndLogsUi wire hydration and duplicate suppression`() {
        val viewerHost = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        assertTrue(
            "ViewerHost must hydrate chat history on Dispatchers.IO on CONNECTED",
            viewerHost.contains("chatLogStore.loadRecentByChannel(accountKey)") &&
                viewerHost.contains("session.hydrateChatHistory(") &&
                viewerHost.contains("session.hydrateGroupChatHistory("),
        )
        assertTrue(
            "ViewerHost must clear historical chat on disconnect and clearChatLogs",
            viewerHost.contains("session.clearHistoricalChat()"),
        )
        assertTrue(
            "ViewerHost log and sound collectors must skip isHistorical entries",
            viewerHost.contains("if (e.isHistorical) continue") &&
                viewerHost.contains("if (g.isHistorical) continue"),
        )

        val bgNotif = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/BackgroundNotificationManager.kt").readText()
        assertTrue(
            "BackgroundNotificationManager must exclude isHistorical entries from notifications",
            bgNotif.contains("filterNot { it.isHistorical }"),
        )

        val chatScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        assertTrue(
            "ChatScreen must render PreviousSessionDivider with string resources",
            chatScreen.contains("PreviousSessionDivider(") &&
                chatScreen.contains("R.string.chat_previous_session_divider") &&
                chatScreen.contains("R.string.chat_previous_session_full_log"),
        )

        val presenceLogs = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PresenceAndLogsUi.kt").readText()
        assertTrue(
            "ChatLogHistorySheet cards must be clickable with Role.Button and 48dp minimum height",
            presenceLogs.contains("role = Role.Button") &&
                presenceLogs.contains(".defaultMinSize(minHeight = 48.dp)") &&
                presenceLogs.contains("ChatHistoryHydrator.resolveNavigationTarget("),
        )
    }
}
