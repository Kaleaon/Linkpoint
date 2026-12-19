package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Verifies reactive unread counters, read-reset methods, muted/self-echo suppression,
 * and recipient peerName recording + UuidNames backfill in [ViewerSession].
 */
class UnreadAndPeerNameTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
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

    private fun injectLocalChat(sim: FakeSim, from: UUID, fromName: String, text: String) {
        val body = WireWriter()
            .str1(fromName)
            .uuid(from)
            .uuid(from)
            .u8(1) // sourceType = agent
            .u8(1) // chatType = normal
            .u8(1) // audible = fully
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
        sessionId: UUID = UUID(5, 5),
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

    private fun injectUuidNameReply(sim: FakeSim, id: UUID, firstName: String, lastName: String) {
        val body = WireWriter()
            .u8(1) // count
            .uuid(id)
            .str1(firstName)
            .str1(lastName)
            .toByteArray()
        sim.inject(Outgoing(Msg.UUIDNameReply, body, true))
    }

    @Test
    fun localChatUnreadIncrementsSkipsSelfAndResetsOnRead() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            // Wait for FakeSim's initial welcome message, then clear baseline unread count
            val _ = s.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }
            s.markLocalChatRead()
            assertEquals(0, s.unreadLocalChat.value)

            val other = UUID.randomUUID()
            injectLocalChat(sim, other, "Maya Lin", "hello nearby")
            val _ = s.unreadLocalChat.awaitState(what = "unread local chat == 1") { it == 1 }

            // Self-echo must not increment unread counter
            injectLocalChat(sim, sim.agent, "Test Resident", "echo from self")
            val _ = s.chat.awaitState(what = "echo from self chat") { it.any { c -> c.text == "echo from self" } }
            assertEquals(1, s.unreadLocalChat.value)

            s.markLocalChatRead()
            assertEquals(0, s.unreadLocalChat.value)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun imUnreadCountsTrackPerPeerSuppressMutedAndReset() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val _ = s.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }

            val alice = UUID.randomUUID()
            val aliceSession = Messages.imSessionId(sim.agent, alice)
            val mutedSpammer = UUID.randomUUID()
            val spammerSession = Messages.imSessionId(sim.agent, mutedSpammer)
            s.muteEntity(mutedSpammer, "Spammer")

            injectIm(sim, alice, "Alice Vance", dialog = 0, text = "hey there", sessionId = aliceSession)
            injectIm(sim, mutedSpammer, "Spammer", dialog = 0, text = "buy lindens", sessionId = spammerSession)
            val _ = s.unreadImCounts.awaitState(what = "alice unread IM == 1") { it[aliceSession] == 1 }
            delay(150)

            assertFalse("Muted sender must not create unread count", spammerSession in s.unreadImCounts.value)

            s.markImSessionRead(aliceSession)
            assertEquals(0, s.unreadImCounts.value[aliceSession] ?: 0)

            injectIm(sim, alice, "Alice Vance", dialog = 0, text = "second ping", sessionId = aliceSession)
            val _ = s.unreadImCounts.awaitState(what = "alice second unread IM == 1") { it[aliceSession] == 1 }
            s.markAllImsRead()
            assertTrue(s.unreadImCounts.value.isEmpty())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun groupChatAndNoticeUnreadCountsIncrementAndReset() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val _ = s.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }

            val groupId = UUID.randomUUID()
            val sender = UUID.randomUUID()

            // Group chat message (dialog 17)
            injectIm(
                sim = sim,
                from = sender,
                fromName = "Builder Bob",
                dialog = 17,
                text = "meeting starts now",
                sessionId = groupId,
                fromGroup = true,
                binaryBucket = "Linkpoint Builders\u0000".toByteArray(),
            )
            val _ = s.unreadGroupCounts.awaitState(what = "group unread == 1") { it[groupId] == 1 }
            s.markGroupChatRead(groupId)
            assertEquals(0, s.unreadGroupCounts.value[groupId] ?: 0)

            // Group notice (dialog 32, binaryBucket contains 16-byte groupId after 2 header bytes)
            val bucket = ByteArray(18)
            val msb = groupId.mostSignificantBits
            val lsb = groupId.leastSignificantBits
            for (i in 0 until 8) bucket[2 + i] = ((msb ushr (56 - i * 8)) and 0xFF).toByte()
            for (i in 0 until 8) bucket[10 + i] = ((lsb ushr (56 - i * 8)) and 0xFF).toByte()
            injectIm(
                sim = sim,
                from = sender,
                fromName = "Builder Bob",
                dialog = 32,
                text = "Release Notes|New build is live",
                sessionId = UUID.randomUUID(),
                fromGroup = true,
                binaryBucket = bucket,
            )
            val _ = s.unreadNoticeCount.awaitState(what = "unread notice count == 1") { it == 1 }
            val _ = s.unreadGroupNoticeCounts.awaitState(what = "group notice unread == 1") { it[groupId] == 1 }
            assertEquals(1, s.unreadGroupNoticeCounts.value[groupId])

            s.markGroupNoticesRead(groupId)
            assertEquals(0, s.unreadNoticeCount.value)
            assertEquals(0, s.unreadGroupNoticeCounts.value[groupId] ?: 0)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun sendInstantMessageRecordsPeerNameAndBackfillsFromUuidNames() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val _ = s.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }

            val recipient = UUID.randomUUID()
            s.sendInstantMessage(recipient, "hi with explicit name", peerName = "Elena Vance")
            val explicitEntry = s.chat.value.last { it.kind == ChatKind.IM && it.fromId == recipient }
            assertEquals("Elena Vance", explicitEntry.peerName)

            // sendInstantMessage to an unknown peer fires its own UUIDNameRequest;
            // suppress FakeSim's auto-reply ("Pal Friendly") so it cannot race the
            // manual reply below — backfill only fills a blank peerName, so
            // whichever reply landed first used to win and flake this test.
            sim.suppressUuidNameReply = true
            val unknownPeer = UUID.randomUUID()
            s.sendInstantMessage(unknownPeer, "hi before name lookup")
            val beforeBackfill = s.chat.value.last { it.kind == ChatKind.IM && it.fromId == unknownPeer }
            assertEquals(null, beforeBackfill.peerName)

            injectUuidNameReply(sim, unknownPeer, "Marcus", "Sterling")
            val backfilled = s.chat.awaitStateValue(what = "backfilled peerName") {
                it.lastOrNull { c -> c.kind == ChatKind.IM && c.fromId == unknownPeer && c.peerName == "Marcus Sterling" }
            }
            assertEquals("Marcus Sterling", backfilled.peerName)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun silencedGroupChatAppendsTranscriptWithoutIncrementingUnreadAndResumesOnUnmute() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val silencedGroup = UUID.randomUUID()
            val activeGroup = UUID.randomUUID()
            var mutedGroups = setOf(silencedGroup)
            val s = ViewerSession(
                noHttp,
                sc,
                isGroupMuted = { it in mutedGroups },
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            s.connect(login(sim))
            val _ = s.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }

            val sender = UUID.randomUUID()
            injectIm(sim, sender, "Alice", dialog = 17, text = "Silenced msg 1", sessionId = silencedGroup, fromGroup = true)
            injectIm(sim, sender, "Bob", dialog = 17, text = "Active msg 1", sessionId = activeGroup, fromGroup = true)

            val _ = s.groupChat.awaitState(what = "both group messages appended") {
                it[silencedGroup]?.any { e -> e.text == "Silenced msg 1" } == true &&
                    it[activeGroup]?.any { e -> e.text == "Active msg 1" } == true
            }
            val _ = s.unreadGroupCounts.awaitState(what = "active group unread == 1") { it[activeGroup] == 1 }

            assertEquals("Silenced group must have zero unread count", 0, s.unreadGroupCounts.value[silencedGroup] ?: 0)
            assertEquals("Transcript must still contain silenced message", 1, s.groupChat.value[silencedGroup]?.size)

            // Unmuting must not retroactively count earlier silenced messages as unread.
            mutedGroups = emptySet()
            s.refreshChatUnreadState()
            assertEquals(0, s.unreadGroupCounts.value[silencedGroup] ?: 0)

            // Subsequent messages after unmute increment unread count normally.
            injectIm(sim, sender, "Alice", dialog = 17, text = "Unmuted msg 2", sessionId = silencedGroup, fromGroup = true)
            val _ = s.unreadGroupCounts.awaitState(what = "silenced group unread == 1 after unmute") {
                it[silencedGroup] == 1
            }
            assertEquals(2, s.groupChat.value[silencedGroup]?.size)

            s.logout()
            sc.cancel()
        }
    }
}
