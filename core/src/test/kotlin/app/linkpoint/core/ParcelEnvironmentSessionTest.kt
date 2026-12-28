package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Parcel environment, session level (design §6, W-4; session 215, split out
 * in session 216). Against the mock grid: region entry fetches the region
 * environment, and the sim-pushed ParcelProperties for the mock parcel
 * (LocalID 3) re-fetches it with `?parcelid=3`.
 *
 * A MockGrid socket test: it cannot run in this sandbox (the login POST to
 * the in-process grid times out the same way MockGridTest's does — the
 * standing socket set), so it lives in its own class, out of the quick run,
 * and is verified by the full `all` run wherever sockets work.
 */
class ParcelEnvironmentSessionTest {

    @Test fun sessionFetchesRegionThenParcelEnvironment() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val result = LoginClient.login(http, LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "t"))
            val s = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(result)
            // The region environment arrives (the grid's day cycle replaces the estimate)…
            val _ = s.environment.awaitStateValue(what = "region environment") { it.takeIf { e -> !e.estimated } }
            // …and the ParcelProperties for the mock parcel (LocalID 3) re-fetches it for that parcel.
            val _ = grid.awaitState(what = "parcel environment request") {
                it.envQueries.takeIf { q -> q.contains(null) && q.contains("parcelid=3") }
            }
            assertEquals(1, grid.envQueries.count { it == null })
            assertEquals(1, grid.envQueries.count { it == "parcelid=3" })
            s.logout()
            scope.cancel()
        }
    }
}
