package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Differential and behavioral tests verifying that O(1) incremental unread counter updates
 * in [ViewerSession] match the authoritative full-scan [ViewerSession.refreshChatUnreadState]
 * across local chat, IMs, group chats, conferences, system messages, mutes, read-cursor
 * advances, and all cap/LRU/global-budget eviction paths.
 */
class IncrementalChatUnreadTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 117,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Diff",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun injectLocalChat(sim: FakeSim, from: UUID, fromName: String, text: String) {
        val body = WireWriter()
            .str1(fromName)
            .uuid(from)
            .uuid(from)
            .u8(1)
            .u8(1)
            .u8(1)
            .vec3(128f, 128f, 25f)
            .str2(text)
            .toByteArray()
        sim.inject(Outgoing(Msg.ChatFromSimulator, body, true))
    }

    private fun injectIm(
        sim: FakeSim,
        from: UUID,
        fromName: String,
        dialog: Int,
        text: String,
        sessionId: UUID,
        fromGroup: Boolean = false,
        binaryBucket: ByteArray = ByteArray(0),
    ) {
        val body = WireWriter()
            .uuid(from)
            .uuid(UUID(0, 0))
            .bool(fromGroup)
            .uuid(sim.agent)
            .u32(0)
            .uuid(UUID(0, 0))
            .vec3(0f, 0f, 0f)
            .u8(0)
            .u8(dialog)
            .uuid(sessionId)
            .u32(0)
            .str1(fromName)
            .str2(text)
            .bin2(binaryBucket)
            .u32(0)
            .toByteArray()
        sim.inject(Outgoing(Msg.ImprovedInstantMessage, body, true))
    }

    private fun assertIncrementalMatchesFullRecompute(session: ViewerSession, step: String) {
        session.syncChatBudgetForTest()
        val incState: ChatUnreadState = session.chatUnreadState.value
        val incLocal = session.unreadLocalChat.value
        val incIm = session.unreadImCounts.value
        val incGroup = session.unreadGroupCounts.value
        val incConf = session.unreadConferenceCounts.value

        assertEquals("$step: unreadLocalChat matches chatUnreadState.localCount", incState.localCount, incLocal)
        assertEquals("$step: unreadImCounts matches chatUnreadState.imCounts", incState.imCounts, incIm)
        assertEquals("$step: unreadGroupCounts matches chatUnreadState.groupCounts", incState.groupCounts, incGroup)
        assertEquals("$step: unreadConferenceCounts matches chatUnreadState.conferenceCounts", incState.conferenceCounts, incConf)

        session.refreshChatUnreadState()

        val recomputed = session.chatUnreadState.value
        assertEquals("$step: chatUnreadState matches full recompute", recomputed, incState)
        assertEquals("$step: unreadLocalChat matches full recompute", recomputed.localCount, incLocal)
        assertEquals("$step: unreadImCounts matches full recompute", recomputed.imCounts, incIm)
        assertEquals("$step: unreadGroupCounts matches full recompute", recomputed.groupCounts, incGroup)
        assertEquals("$step: unreadConferenceCounts matches full recompute", recomputed.conferenceCounts, incConf)
    }

    @Test
    fun incrementalUnreadMatchesFullRecomputeAcrossMixedBurstAndEvictions() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val mutedGroup = UUID.randomUUID()
            var mutedGroups = setOf(mutedGroup)
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                isGroupMuted = { it in mutedGroups },
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                maxChatEntries = 6,
                maxGroupChatPerSession = 3,
                maxRetainedGroupChatSessions = 3,
                maxRetainedConferenceChatSessions = 2,
                maxTotalGroupAndConferenceChatEntries = 7,
                logoutTimeoutMs = 250L,
            )
            session.connect(login(sim))
            val _ = session.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }
            assertIncrementalMatchesFullRecompute(session, "after welcome")

            val alice = UUID.randomUUID()
            val bob = UUID.randomUUID()
            val mutedUser = UUID.randomUUID()
            val aliceSession = Messages.imSessionId(sim.agent, alice)
            val bobSession = Messages.imSessionId(sim.agent, bob)
            val mutedSession = Messages.imSessionId(sim.agent, mutedUser)
            val group1 = UUID.randomUUID()
            val group2 = UUID.randomUUID()
            val group3 = UUID.randomUUID()
            val group4 = UUID.randomUUID()

            session.muteEntity(mutedUser, "Muted Spammer")
            assertIncrementalMatchesFullRecompute(session, "after mute")

            // 1. Mixed local, system, outgoing, self-echo, muted, and multi-peer IM burst past maxChatEntries (6).
            injectLocalChat(sim, alice, "Alice", "local-1")
            val _ = session.chat.awaitState(what = "local-1") { it.any { c -> c.text == "local-1" } }
            assertIncrementalMatchesFullRecompute(session, "local-1")

            session.appendSystemMessage("sys-1")
            assertIncrementalMatchesFullRecompute(session, "sys-1")

            injectLocalChat(sim, sim.agent, "Diff Tester", "self-echo-1")
            val _ = session.chat.awaitState(what = "self-echo-1") { it.any { c -> c.text == "self-echo-1" } }
            assertIncrementalMatchesFullRecompute(session, "self-echo-1")

            injectLocalChat(sim, mutedUser, "Muted Spammer", "muted-local-1")

            injectIm(sim, alice, "Alice", 0, "im-a-1", aliceSession)
            val _ = session.chat.awaitState(what = "im-a-1") { it.any { c -> c.text == "im-a-1" } }
            assertIncrementalMatchesFullRecompute(session, "im-a-1")

            injectIm(sim, bob, "Bob", 0, "im-b-1", bobSession)
            val _ = session.chat.awaitState(what = "im-b-1") { it.any { c -> c.text == "im-b-1" } }
            assertIncrementalMatchesFullRecompute(session, "im-b-1")

            // Now at/over maxChatEntries=6: subsequent appends evict oldest entries one by one.
            session.sendInstantMessage(bob, "outgoing-to-bob", peerName = "Bob")
            assertIncrementalMatchesFullRecompute(session, "outgoing-to-bob evicts oldest")

            // Mute Alice after she has retained messages, then evict her retained messages.
            session.muteEntity(alice, "Alice")
            assertIncrementalMatchesFullRecompute(session, "after muting alice")
            session.unmuteEntity(alice)
            assertIncrementalMatchesFullRecompute(session, "after unmuting alice")

            injectIm(sim, mutedUser, "Muted Spammer", 0, "muted-im-1", mutedSession)

            session.appendSystemMessage("sys-2")
            assertIncrementalMatchesFullRecompute(session, "sys-2 evicts oldest")

            injectLocalChat(sim, alice, "Alice", "local-2")
            val _ = session.chat.awaitState(what = "local-2") { it.any { c -> c.text == "local-2" } }
            assertIncrementalMatchesFullRecompute(session, "local-2 evicts self-echo")

            injectIm(sim, alice, "Alice", 0, "im-a-2", aliceSession)
            val _ = session.chat.awaitState(what = "im-a-2") { it.any { c -> c.text == "im-a-2" } }
            assertIncrementalMatchesFullRecompute(session, "im-a-2 evicts muted-local")

            // Advance cursors and keep appending to evict read and unread entries alike.
            session.markLocalChatRead()
            assertIncrementalMatchesFullRecompute(session, "after markLocalChatRead")

            session.markImSessionRead(aliceSession)
            assertIncrementalMatchesFullRecompute(session, "after markImSessionRead(alice)")

            for (i in 1..8) {
                injectIm(sim, bob, "Bob", 0, "im-b-burst-$i", bobSession)
                val _ = session.chat.awaitState(what = "im-b-burst-$i") { it.any { c -> c.text == "im-b-burst-$i" } }
                assertIncrementalMatchesFullRecompute(session, "im-b-burst-$i")
            }

            session.markAllImsRead()
            assertIncrementalMatchesFullRecompute(session, "after markAllImsRead")

            // 2. Group chat bursts: muted group, per-session cap (3), LRU session cap (3), and global budget (7).
            injectIm(sim, alice, "Alice", ImDialog.SESSION_SEND, "muted-g-1", mutedGroup, fromGroup = true)
            val _ = session.groupChat.awaitState(what = "muted-g-1") { it[mutedGroup]?.any { e -> e.text == "muted-g-1" } == true }
            assertIncrementalMatchesFullRecompute(session, "muted-g-1")

            mutedGroups = emptySet()
            session.refreshChatUnreadState()
            assertIncrementalMatchesFullRecompute(session, "after unmuting group")

            for (i in 1..4) {
                injectIm(sim, alice, "Alice", ImDialog.SESSION_SEND, "g1-$i", group1, fromGroup = true)
                val _ = session.groupChat.awaitState(what = "g1-$i") { it[group1]?.any { e -> e.text == "g1-$i" } == true }
                assertIncrementalMatchesFullRecompute(session, "g1-$i (cap eviction at 4)")
            }

            for (i in 1..3) {
                injectIm(sim, bob, "Bob", ImDialog.SESSION_SEND, "g2-$i", group2, fromGroup = true)
                val _ = session.groupChat.awaitState(what = "g2-$i") { it[group2]?.any { e -> e.text == "g2-$i" } == true }
                assertIncrementalMatchesFullRecompute(session, "g2-$i")
            }

            // Adding messages to group3 and group4 triggers both LRU session eviction and global budget shedding.
            for (i in 1..3) {
                injectIm(sim, alice, "Alice", ImDialog.SESSION_SEND, "g3-$i", group3, fromGroup = true)
                val _ = session.groupChat.awaitState(what = "g3-$i") { it[group3]?.any { e -> e.text == "g3-$i" } == true }
                assertIncrementalMatchesFullRecompute(session, "g3-$i (LRU + global budget)")
            }

            session.markGroupChatRead(group3)
            assertIncrementalMatchesFullRecompute(session, "after markGroupChatRead(group3)")

            for (i in 1..3) {
                injectIm(sim, bob, "Bob", ImDialog.SESSION_SEND, "g4-$i", group4, fromGroup = true)
                val _ = session.groupChat.awaitState(what = "g4-$i") { it[group4]?.any { e -> e.text == "g4-$i" } == true }
                assertIncrementalMatchesFullRecompute(session, "g4-$i (LRU + global budget)")
            }

            session.markAllGroupChatsRead()
            assertIncrementalMatchesFullRecompute(session, "after markAllGroupChatsRead")

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun evictedSystemMessagesDoNotLeakNonUnreadLocalIds() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val maxChat = 5
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                maxChatEntries = maxChat,
                logoutTimeoutMs = 250L,
            )
            session.connect(login(sim))
            val _ = session.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }
            session.markLocalChatRead()

            val peer = UUID.randomUUID()
            // Add 3 unread local messages, then push them out with system messages.
            for (i in 1..3) {
                injectLocalChat(sim, peer, "Peer", "unread-$i")
                val _ = session.chat.awaitState(what = "unread-$i") { it.any { c -> c.text == "unread-$i" } }
            }
            // addChat publishes the chat list before the unread count within the
            // same call, so awaiting the chat text does not guarantee the count
            // has landed yet (Publish #635 read 2 here). Await the count flow
            // itself instead of asserting cross-flow atomicity.
            val _ = session.unreadLocalChat.awaitState(what = "3 unread local messages") { it == 3 }

            // Append 25 system messages without ever calling refreshChatUnreadState().
            for (i in 1..25) {
                session.appendSystemMessage("system-notice-$i")
                assertTrue(
                    "nonUnreadLocalIds must remain bounded by maxChatEntries ($maxChat), was ${session.nonUnreadLocalIdCount}",
                    session.nonUnreadLocalIdCount <= maxChat,
                )
            }

            // All 3 unread local messages were evicted by system messages, so unread count must be 0.
            assertEquals(0, session.unreadLocalChat.value)
            assertIncrementalMatchesFullRecompute(session, "after 25 system messages")

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun unchangedChannelFlowsKeepReferenceIdentityOnSingleChannelAppend() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                maxChatEntries = 50,
                logoutTimeoutMs = 250L,
            )
            session.connect(login(sim))
            val _ = session.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }
            session.markLocalChatRead()

            val alice = UUID.randomUUID()
            val aliceSession = Messages.imSessionId(sim.agent, alice)
            val groupId = UUID.randomUUID()

            injectIm(sim, alice, "Alice", 0, "im-1", aliceSession)
            val _ = session.unreadImCounts.awaitState(what = "im-1") { it[aliceSession] == 1 }
            injectIm(sim, alice, "Alice", ImDialog.SESSION_SEND, "group-1", groupId, fromGroup = true)
            val _ = session.unreadGroupCounts.awaitState(what = "group-1") { it[groupId] == 1 }

            val imMapBefore = session.chatUnreadState.value.imCounts
            val groupMapBefore = session.chatUnreadState.value.groupCounts
            val confMapBefore = session.chatUnreadState.value.conferenceCounts

            // Appending a local chat message updates localCount only; unchanged channel maps keep identity.
            injectLocalChat(sim, alice, "Alice", "local-only-update")
            val _ = session.unreadLocalChat.awaitState(what = "local == 1") { it == 1 }

            val afterLocal = session.chatUnreadState.value
            assertEquals(1, afterLocal.localCount)
            assertSame("IM map should not be copied on local chat append", imMapBefore, afterLocal.imCounts)
            assertSame("Group map should not be copied on local chat append", groupMapBefore, afterLocal.groupCounts)
            assertSame("Conference map should not be copied on local chat append", confMapBefore, afterLocal.conferenceCounts)

            // Appending an outgoing / non-unread message should not replace ChatUnreadState at all.
            session.appendSystemMessage("non-unread-system-line")
            assertSame("ChatUnreadState should not change on non-unread append without eviction", afterLocal, session.chatUnreadState.value)

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun globalGroupAndConferenceBudgetEvictionUpdatesBothChannelsAccurately() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                maxGroupChatPerSession = 10,
                maxRetainedGroupChatSessions = 5,
                maxRetainedConferenceChatSessions = 5,
                maxTotalGroupAndConferenceChatEntries = 6,
                logoutTimeoutMs = 250L,
            )
            session.connect(login(sim))
            val _ = session.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }

            val hostId = UUID.randomUUID()
            val confId = UUID.randomUUID()
            val groupId = UUID.randomUUID()

            // Accept a conference invitation so confId is an active conference session.
            val invite = PendingOffer.ConferenceInvitation(
                id = confId,
                fromName = "Host",
                text = "initial invite text",
                sessionId = confId,
                sessionName = "Test Conference",
                fromId = hostId,
                initialParticipants = listOf(hostId),
            )
            session.acceptConferenceInvitation(invite)
            assertIncrementalMatchesFullRecompute(session, "after acceptConferenceInvitation")

            // Add 3 more conference messages (total 4 in conference).
            for (i in 1..3) {
                injectIm(sim, hostId, "Host", ImDialog.SESSION_SEND, "conf-$i", confId)
                val _ = session.conferenceChat.awaitState(what = "conf-$i") {
                    it[confId]?.any { e -> e.text == "conf-$i" } == true
                }
                assertIncrementalMatchesFullRecompute(session, "conf-$i")
            }

            // Now add 6 group messages to exceed global budget (6) and shed conference entries,
            // then trigger Pass 3 trimming on the protected group session itself.
            for (i in 1..8) {
                injectIm(sim, hostId, "Host", ImDialog.SESSION_SEND, "grp-$i", groupId, fromGroup = true)
                val _ = session.groupChat.awaitState(what = "grp-$i") {
                    it[groupId]?.any { e -> e.text == "grp-$i" } == true
                }
                assertIncrementalMatchesFullRecompute(session, "grp-$i (cross-channel global budget)")
            }

            // Verify conference unread count dropped to 0 as conference was shed, and group count is capped at 6.
            assertEquals(0, session.unreadConferenceCounts.value[confId] ?: 0)
            assertEquals(6, session.unreadGroupCounts.value[groupId])

            session.logout()
            sc.cancel()
        }
    }
}
