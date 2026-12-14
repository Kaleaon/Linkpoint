package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GridSearchTimeoutTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(port: Int, agent: UUID) = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 88,
        simIp = "127.0.0.1",
        simPort = port,
        seedCapability = "",
        firstName = "Search",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun dirPeopleReplyPacket(
        agentId: UUID,
        queryId: UUID,
        resultAgentId: UUID,
        firstName: String,
        lastName: String,
    ): Outgoing {
        val w = WireWriter()
        w.uuid(agentId)
        w.uuid(queryId)
        w.u8(1)
        w.uuid(resultAgentId)
        w.str1(firstName)
        w.str1(lastName)
        w.str1("")
        w.bool(true)
        w.s32(0)
        return Outgoing(Msg.DirPeopleReply, w.toByteArray(), reliable = true)
    }

    @Test
    fun gridSearchStateDefaultsAreBackwardCompatible() {
        val state = GridSearchState()
        assertFalse(state.searching)
        assertFalse(state.hasSearched)
        assertFalse(state.timedOut)
        assertEquals("", state.query)
        assertEquals(GridSearchTab.PLACES, state.tab)
    }

    @Test
    fun searchDirectorySetsTimedOutWhenNoReplyArrivesAndClearsOnRetry() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.gridSearchTimeoutMs = 150L

                session.searchDirectory(GridSearchTab.PEOPLE, "Alice")
                val initial = session.gridSearch.value
                assertTrue(initial.searching)
                assertFalse(initial.hasSearched)
                assertFalse(initial.timedOut)
                assertEquals(GridSearchTab.PEOPLE, initial.tab)
                assertEquals("Alice", initial.query)

                val timedOut = session.gridSearch.awaitState(timeoutMs = 2_000, what = "grid search timeout") {
                    !it.searching && it.timedOut
                }
                assertTrue(timedOut.hasSearched)
                assertTrue(timedOut.timedOut)
                assertFalse(timedOut.searching)

                // Retry clears timedOut and transitions back into searching, then resolves on reply
                session.gridSearchTimeoutMs = 1_500L
                session.searchDirectory(GridSearchTab.PEOPLE, "Alice")
                val retrying = session.gridSearch.value
                assertTrue(retrying.searching)
                assertFalse(retrying.hasSearched)
                assertFalse(retrying.timedOut)
                val qid = retrying.queryId
                assertNotNull(qid)

                val foundAgent = UUID.randomUUID()
                sim.inject(dirPeopleReplyPacket(sim.agent, qid!!, foundAgent, "Alice", "Resident"))

                val loaded = session.gridSearch.awaitState(timeoutMs = 2_000, what = "grid search people results") {
                    !it.searching && it.people.isNotEmpty()
                }
                assertFalse(loaded.timedOut)
                assertTrue(loaded.hasSearched)
                assertEquals(1, loaded.people.size)
                assertEquals(foundAgent, loaded.people.first().agentId)

                session.clearGridSearch()
                val cleared = session.gridSearch.value
                assertFalse(cleared.searching)
                assertFalse(cleared.hasSearched)
                assertFalse(cleared.timedOut)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
