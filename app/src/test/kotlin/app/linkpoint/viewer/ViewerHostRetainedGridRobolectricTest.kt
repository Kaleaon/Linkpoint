package app.linkpoint.viewer

import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.viewer.data.FakeWebViewProfileBackend
import app.linkpoint.viewer.data.SavedAccountProfile
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostRetainedGridRobolectricTest {

    private val customGridA = Grid(
        key = "custom:alpha.example.test",
        label = "Alpha Grid",
        loginUrl = "https://login.alpha.example.test/",
        destinationsUrl = "https://alpha.example.test/destinations",
    )

    private fun setRetainedGrid(host: ViewerHost, grid: Grid?) {
        val field = ViewerHost::class.java.getDeclaredField("retainedGrid")
        field.isAccessible = true
        field.set(host, grid)
    }

    private fun getRetainedGrid(host: ViewerHost): Grid? {
        val field = ViewerHost::class.java.getDeclaredField("retainedGrid")
        field.isAccessible = true
        return field.get(host) as Grid?
    }

    private fun setRetainedCredentials(host: ViewerHost, name: String, secret: String) {
        val nameField = ViewerHost::class.java.getDeclaredField("retainedName")
        nameField.isAccessible = true
        nameField.set(host, name)
        val secretField = ViewerHost::class.java.getDeclaredField("retainedSecret")
        secretField.isAccessible = true
        secretField.set(host, secret)
    }

    private fun canAutoReconnect(host: ViewerHost): Boolean {
        val method = ViewerHost::class.java.getDeclaredMethod("canAutoReconnect")
        method.isAccessible = true
        return method.invoke(host) as Boolean
    }

    private fun autoReconnectController(host: ViewerHost): AutoReconnectController {
        val field = ViewerHost::class.java.getDeclaredField("autoReconnectController")
        field.isAccessible = true
        return field.get(host) as AutoReconnectController
    }

    private fun awaitGridCacheIdleBlocking(host: ViewerHost) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.awaitGridCacheIdle()
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    @Test
    fun resolveActiveGridStateReturnsRetainedGridOnlyWhenSessionLiveOrReconnectingAndGridExists() {
        assertEquals(
            "Active Linden session with built-in retained grid must return retainedGrid",
            Grid.OSGRID,
            resolveActiveGridState(
                retainedGrid = Grid.OSGRID,
                lindenSessionActiveOrReconnecting = true,
                selectedGridKey = Grid.AGNI.key,
                customGrids = emptyList(),
            ),
        )
        assertEquals(
            "Active Linden session with existing custom retained grid must return retainedGrid",
            customGridA,
            resolveActiveGridState(
                retainedGrid = customGridA,
                lindenSessionActiveOrReconnecting = true,
                selectedGridKey = Grid.AGNI.key,
                customGrids = listOf(customGridA),
            ),
        )
        assertEquals(
            "Disconnected session must ignore stale retainedGrid and resolve from selectedGridKey",
            Grid.KITELY,
            resolveActiveGridState(
                retainedGrid = Grid.OSGRID,
                lindenSessionActiveOrReconnecting = false,
                selectedGridKey = Grid.KITELY.key,
                customGrids = emptyList(),
            ),
        )
        assertEquals(
            "Deleted custom retainedGrid must fall back to selectedGridKey even when session flag is true",
            Grid.AGNI,
            resolveActiveGridState(
                retainedGrid = customGridA,
                lindenSessionActiveOrReconnecting = true,
                selectedGridKey = Grid.AGNI.key,
                customGrids = emptyList(),
            ),
        )
    }

    @Test
    fun logoutClearsRetainedGridAndUpdatesActiveGridToPrefsSelection() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.gridKey = Grid.KITELY.key
        setRetainedGrid(host, Grid.OSGRID)
        host.loginUi.value = LoginUi.Working
        val _ = host.syncActiveGridStateInMemory()
        assertEquals(Grid.OSGRID, host.activeGrid.value)

        host.logout()
        shadowOf(app.mainLooper).idle()

        assertNull("logout must clear retainedGrid", getRetainedGrid(host))
        assertEquals(
            "logout must refresh activeGrid to prefs.gridKey",
            Grid.KITELY,
            host.activeGrid.value,
        )
    }

    @Test
    fun enterWorldClearsRetainedGridAndUpdatesActiveGridToOfflineWorld() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setRetainedGrid(host, Grid.OSGRID)
        host.loginUi.value = LoginUi.Working
        val _ = host.syncActiveGridStateInMemory()
        assertEquals(Grid.OSGRID, host.activeGrid.value)

        host.enterWorld(Grid.MY_WORLD, displayName = "Explorer")
        shadowOf(app.mainLooper).idle()

        assertNull("enterWorld must clear retainedGrid", getRetainedGrid(host))
        assertEquals(
            "enterWorld must update activeGrid to the offline Linkpoint World",
            Grid.MY_WORLD,
            host.activeGrid.value,
        )
        host.leaveWorld()
    }

    @Test
    fun onDisconnectedTeleportClearsRetainedGridAndUpdatesActiveGrid() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.gridKey = Grid.AGNI.key
        setRetainedGrid(host, Grid.KITELY)
        val _ = host.syncActiveGridStateInMemory()

        val handled = host.uriRouter.route("hop://login.osgrid.org/Plaza/128/128/25")
        shadowOf(app.mainLooper).idle()

        assertTrue("SLURL route should be handled", handled)
        assertNull("onDisconnectedTeleport must clear retainedGrid", getRetainedGrid(host))
        assertEquals(Grid.OSGRID.key, host.prefs.gridKey)
        assertEquals(Grid.OSGRID, host.activeGrid.value)
    }

    @Test
    fun switchToSavedAccountClearsRetainedGridAndUpdatesActiveGrid() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.gridKey = Grid.AGNI.key
        setRetainedGrid(host, Grid.OSGRID)
        host.loginUi.value = LoginUi.Working
        val _ = host.syncActiveGridStateInMemory()
        assertEquals(Grid.OSGRID, host.activeGrid.value)

        val profile = SavedAccountProfile(
            gridKey = Grid.KITELY.key,
            gridLabel = Grid.KITELY.label,
            residentName = "Alt Resident",
            startLocation = "home",
        )
        host.switchToSavedAccount(profile)
        shadowOf(app.mainLooper).idle()

        assertNull("switchToSavedAccount must clear retainedGrid", getRetainedGrid(host))
        assertEquals(Grid.KITELY.key, host.prefs.gridKey)
        assertEquals(Grid.KITELY, host.activeGrid.value)
    }

    @Test
    fun addCustomGridWhileDisconnectedClearsRetainedGridAndUpdatesActiveGrid() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setRetainedGrid(host, Grid.OSGRID)
        host.loginUi.value = LoginUi.Idle

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/get_grid_info") { exchange ->
            val body = """
                <gridinfo>
                    <gridname>Local Test Grid</gridname>
                    <login>http://127.0.0.1:${server.address.port}/</login>
                </gridinfo>
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val added = runBlocking {
                withTimeout(10_000L) {
                    host.addCustomGrid("http://127.0.0.1:${server.address.port}/", customLabel = "Local Test Grid")
                }
            }
            assertNull("addCustomGrid while disconnected must clear retainedGrid", getRetainedGrid(host))
            assertEquals(added, host.activeGrid.value)
            assertEquals(added.key, host.prefs.gridKey)
        } finally {
            server.stop(0)
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun deleteCustomGridClearsRetainedGridUpdatesActiveGridAndDeletesProfileImmediately() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val updatedCustom = host.prefs.addCustomGrid(customGridA)
            host.customGrids.value = updatedCustom
            host.prefs.gridKey = customGridA.key
            val customCacheKey = GridCacheKey.fromGrid(customGridA)
            val customProfileName = "grid_$customCacheKey"
            val _ = backend.profiles.add(customProfileName)
            setRetainedGrid(host, customGridA)
            val _ = host.syncActiveGridStateInMemory()

            host.deleteCustomGrid(customGridA.key)
            awaitGridCacheIdleBlocking(host)

            assertNull("deleteCustomGrid must clear matching retainedGrid", getRetainedGrid(host))
            assertEquals(
                "deleteCustomGrid must update activeGrid to fallback AGNI",
                Grid.AGNI,
                host.activeGrid.value,
            )
            assertFalse(
                "Deleted custom grid profile must not be deferred in pendingDeleteProfiles",
                host.webViewStorage.isProfilePendingDeletion(customCacheKey),
            )
            assertTrue(
                "Deleted custom grid profile must be deleted immediately",
                customProfileName in backend.deletedProfiles,
            )
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun autoReconnectPreservesRetainedGridUntilCancelled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.gridKey = Grid.AGNI.key
        setRetainedGrid(host, Grid.OSGRID)
        setRetainedCredentials(host, name = "Test Resident", secret = "secret-pass")

        val controller = autoReconnectController(host)
        controller.start(
            shouldContinue = { true },
            attemptReconnect = { ReconnectAttemptResult.RETRY },
        )
        try {
            runBlocking {
                withTimeout(5_000L) {
                    val _ = host.autoReconnectState.first { it.isActive }
                }
            }
            val _ = host.syncActiveGridStateInMemory()
            assertTrue("canAutoReconnect must remain true while retainedGrid is kept", canAutoReconnect(host))
            assertNotNull("retainedGrid must be preserved during auto-reconnect", getRetainedGrid(host))
            assertEquals(
                "activeGrid must stay pinned to retainedGrid while auto-reconnecting",
                Grid.OSGRID,
                host.activeGrid.value,
            )
        } finally {
            controller.cancel()
        }
        runBlocking {
            withTimeout(5_000L) {
                val _ = host.autoReconnectState.first { !it.isActive }
            }
        }

        val _ = host.syncActiveGridStateInMemory()
        assertEquals(
            "Once auto-reconnect is cancelled, activeGrid must resolve from prefs.gridKey",
            Grid.AGNI,
            host.activeGrid.value,
        )
    }
}
