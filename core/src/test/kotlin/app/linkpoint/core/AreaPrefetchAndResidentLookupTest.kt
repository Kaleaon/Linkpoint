package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Verifies paced `RequestObjectPropertiesFamily` prefetching for Area Search, duplicate-request
 * caching, and `searchPeople` / `requestAvatarNames` helpers against [MockGrid].
 */
class AreaPrefetchAndResidentLookupTest {

    @Test
    fun prefetchMissingObjectNamesBatchesRequestsCachesLocalIdsAndPopulatesKnownNames() = runBlocking<Unit> {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "prefetch-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val _ = session.scene.awaitSceneValue(what = "scene objects loaded") { if (it.size >= 14) true else null }

                val progressEvents = ArrayList<Int>()
                val sentFirst = session.prefetchMissingObjectNames(
                    batchSize = 4,
                    batchDelayMs = 15L,
                    onProgress = { progressEvents += it },
                )

                assertTrue("Expected prefetch to send RequestObjectPropertiesFamily for unnamed root prims", sentFirst > 0)
                assertTrue("Expected progress callback to start > 0", progressEvents.first() > 0)
                assertEquals("Expected progress callback to end at 0", 0, progressEvents.last())

                // MockGrid replies to RequestObjectPropertiesFamily for Object #1 (Mock Bench).
                val benchId = UUID(0x1234, 1L)
                val resolvedBenchName = session.knownNames.awaitStateValue(what = "resolved Mock Bench name") {
                    session.knownName(benchId)?.takeIf { n -> n.isNotBlank() }
                }
                assertNotNull(resolvedBenchName)
                val publishedBenchName = session.knownNames.awaitStateValue(what = "coalesced knownNames snapshot for Mock Bench") {
                    it[benchId]?.takeIf { n -> n.isNotBlank() }
                }
                assertEquals(resolvedBenchName, publishedBenchName)

                // Re-running prefetch (simulating reopening AreaSearchPanel) must not resend duplicate packets.
                val sentSecond = session.prefetchMissingObjectNames(batchSize = 4, batchDelayMs = 15L)
                assertEquals("Reopening Area Search must not resend already-queried localIds", 0, sentSecond)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun searchPeopleAndRequestAvatarNamesWorkAgainstMockGrid() = runBlocking<Unit> {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "resident-picker-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.searchPeople("Mock")
                assertEquals(GridSearchTab.PEOPLE, session.gridSearch.value.tab)

                // Requesting avatar name for an unknown UUID does not throw and accepts collections.
                val targetAgent = UUID(0xCAFE, 1L)
                session.requestAvatarNames(listOf(targetAgent, UUID(0L, 0L)))

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
