package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Verifies that simulator `KickUser` packets emit [ViewerNotice.Disconnected] with `kicked = true`
 * strictly before [ViewerSession.state] transitions to [ConnectionState.DISCONNECTED].
 */
class KickUserDisconnectOrderingTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun login(
        port: Int,
        agent: UUID,
    ) = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = port,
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

    @Test
    fun kickUserEmitsKickedNoticeBeforeDisconnectedState() = runBlocking {
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login(sim.socket.localPort, sim.agent))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }
                assertFalse("Fresh connection must clear lastDisconnectWasKick", session.lastDisconnectWasKick)

                val eventOrder = CopyOnWriteArrayList<String>()
                val eventOrderSignal = TestSignal()
                var kickFlagObservedAtDisconnect = false
                val noticeJob = sc.launch(Dispatchers.Unconfined) {
                    session.notices.collect { notice ->
                        if (notice is ViewerNotice.Disconnected && notice.kicked) {
                            eventOrder += "KICK_NOTICE:${notice.reason}"
                            eventOrderSignal.signal()
                        }
                    }
                }
                val stateJob = sc.launch(Dispatchers.Unconfined) {
                    session.state.collect { state ->
                        if (state == ConnectionState.DISCONNECTED) {
                            kickFlagObservedAtDisconnect = session.lastDisconnectWasKick
                            eventOrder += "STATE_DISCONNECTED"
                            eventOrderSignal.signal()
                        }
                    }
                }

                sim.inject(
                    Outgoing(
                        Msg.KickUser,
                        WireWriter()
                            .bytes(ByteArray(6))
                            .uuid(sim.agent)
                            .uuid(UUID.randomUUID())
                            .str2("Kicked by estate manager")
                            .toByteArray(),
                        true,
                    ),
                )

                eventOrderSignal.awaitCondition(what = "kick notice and disconnected state") {
                    eventOrder.any { it.startsWith("KICK_NOTICE:") } && eventOrder.contains("STATE_DISCONNECTED")
                }

                val kickIdx = eventOrder.indexOfFirst { it.startsWith("KICK_NOTICE:") }
                val disconnectedIdx = eventOrder.indexOf("STATE_DISCONNECTED")
                assertTrue(
                    "Expected KICK_NOTICE before STATE_DISCONNECTED, observed=$eventOrder",
                    kickIdx in 0 until disconnectedIdx,
                )
                assertTrue(
                    "Expected session.lastDisconnectWasKick to be true when DISCONNECTED was observed",
                    kickFlagObservedAtDisconnect,
                )
                assertTrue("session.lastDisconnectWasKick must remain true while disconnected", session.lastDisconnectWasKick)
                assertEquals("KICK_NOTICE:Kicked by estate manager", eventOrder[kickIdx])

                noticeJob.cancel()
                stateJob.cancel()

                // Subsequent manual connect() must clear lastDisconnectWasKick.
                session.connect(login(sim.socket.localPort, sim.agent))
                val _ = session.state.awaitState(what = "RECONNECTED") { it == ConnectionState.CONNECTED }
                assertFalse("connect() must reset lastDisconnectWasKick to false", session.lastDisconnectWasKick)
                session.logout()
            } finally {
                sc.cancel()
            }
        }
    }
}
