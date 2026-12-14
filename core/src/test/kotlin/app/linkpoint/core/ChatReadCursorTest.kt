package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Verifies message-ID read cursors and [app.linkpoint.core.model.ChatUnreadState] in
 * [ViewerSession] across local chat, multiple IM sessions, group chat, outgoing messages,
 * self-echoes, and muted senders.
 */
class ChatReadCursorTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 101,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Cursor",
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

    @Test
    fun readCursorsTrackLocalImAndGroupIndependentlyAndExcludeOutgoingAndMuted() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val _ = s.chat.awaitStateValue(what = "welcome chat") { list -> list.firstOrNull { it.text == "welcome" } }
            s.markLocalChatRead()
            assertEquals(0, s.chatUnreadState.value.totalCount)

            val localPeer = UUID.randomUUID()
            val alice = UUID.randomUUID()
            val aliceSession = Messages.imSessionId(sim.agent, alice)
            val bob = UUID.randomUUID()
            val bobSession = Messages.imSessionId(sim.agent, bob)
            val mutedUser = UUID.randomUUID()
            val mutedSession = Messages.imSessionId(sim.agent, mutedUser)
            val groupId = UUID.randomUUID()

            s.muteEntity(mutedUser, "Muted User")

            // Local chat: incoming counts, self-echo and muted do not
            injectLocalChat(sim, localPeer, "Elena Vance", "Meet at secondlife://Ahern/128/128/30")
            injectLocalChat(sim, sim.agent, "Cursor Tester", "Self echo")
            injectLocalChat(sim, mutedUser, "Muted User", "Muted local line")

            // IMs: two incoming from Alice, one from Bob, one outgoing to Bob, one from muted sender
            injectIm(sim, alice, "Alice", dialog = 0, text = "hi 1", sessionId = aliceSession)
            injectIm(sim, alice, "Alice", dialog = 0, text = "hi 2", sessionId = aliceSession)
            injectIm(sim, bob, "Bob", dialog = 0, text = "yo", sessionId = bobSession)
            s.sendInstantMessage(bob, "outgoing reply", peerName = "Bob")
            injectIm(sim, mutedUser, "Muted User", dialog = 0, text = "spam", sessionId = mutedSession)

            // Group chat: two incoming from Alice
            injectIm(
                sim = sim,
                from = alice,
                fromName = "Alice",
                dialog = 17,
                text = "group msg 1",
                sessionId = groupId,
                fromGroup = true,
                binaryBucket = "Builders\u0000".toByteArray(),
            )
            injectIm(
                sim = sim,
                from = alice,
                fromName = "Alice",
                dialog = 17,
                text = "group msg 2",
                sessionId = groupId,
                fromGroup = true,
                binaryBucket = "Builders\u0000".toByteArray(),
            )

            val _ =
                s.chatUnreadState.awaitState(what = "unread counts populated") { st ->
                    st.localCount == 1 && st.imCounts[aliceSession] == 2 && st.imCounts[bobSession] == 1 && st.groupCounts[groupId] == 2
                }

            val beforeRead = s.chatUnreadState.value
            assertEquals(1, beforeRead.localCount)
            assertEquals(3, beforeRead.imTotal)
            assertEquals(2, beforeRead.groupTotal)
            assertEquals(6, beforeRead.totalCount)
            assertTrue(mutedSession !in beforeRead.imCounts)

            // Mark only Alice's IM session read; Bob, local, and group stay unread
            s.markImSessionRead(aliceSession)
            val afterAlice = s.chatUnreadState.value
            assertEquals(1, afterAlice.localCount)
            assertEquals(1, afterAlice.imTotal)
            assertEquals(null, afterAlice.imCounts[aliceSession])
            assertEquals(1, afterAlice.imCounts[bobSession])
            assertEquals(2, afterAlice.groupTotal)
            assertEquals(4, afterAlice.totalCount)

            // Muting Bob retroactively removes Bob's unread count via cursor recomputation
            s.muteEntity(bob, "Bob")
            val afterMuteBob = s.chatUnreadState.value
            assertEquals(0, afterMuteBob.imTotal)
            assertEquals(3, afterMuteBob.totalCount)

            // Mark group read and local read
            s.markGroupChatRead(groupId)
            assertEquals(0, s.chatUnreadState.value.groupTotal)
            assertEquals(1, s.chatUnreadState.value.totalCount)

            s.markLocalChatRead()
            assertEquals(0, s.chatUnreadState.value.totalCount)

            // A new message in Alice's session advances past Alice's read cursor -> unread becomes 1
            injectIm(sim, alice, "Alice", dialog = 0, text = "after read", sessionId = aliceSession)
            val _ = s.chatUnreadState.awaitStateValue(what = "Alice unread == 1") { st -> st.imCounts[aliceSession]?.takeIf { it == 1 } }
            assertEquals(1, s.chatUnreadState.value.totalCount)

            s.logout()
            sc.cancel()
        }
    }
}
