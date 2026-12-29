package app.linkpoint.viewer

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.AddCustomGridDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h900dp")
class LocalGridNsdTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun buildDiscoveredGridValidatesPrivateLanAndParsesTxtAttributes() {
        val grid = LocalGridNsd.buildDiscoveredGrid(
            serviceName = "Linkpoint Local",
            serviceType = "_linkpoint-grid._tcp",
            hostAddress = "192.168.1.42",
            port = 9000,
            attributes = mapOf(
                LocalGridNsd.ATTR_LOGIN_PATH to "/login".toByteArray(StandardCharsets.UTF_8),
                LocalGridNsd.ATTR_REGION to "Meetup Plaza".toByteArray(StandardCharsets.UTF_8),
            ),
        )
        assertNotNull(grid)
        assertEquals("http://192.168.1.42:9000/login", grid!!.loginUrl)
        assertEquals("Meetup Plaza", grid.displayName)
        assertEquals(LocalGridNsd.SERVICE_TYPE_LINKPOINT, grid.serviceType)

        // Loopback and public IP addresses must be rejected.
        assertNull(
            LocalGridNsd.buildDiscoveredGrid(
                serviceName = "Loopback",
                serviceType = LocalGridNsd.SERVICE_TYPE_LINKPOINT,
                hostAddress = "127.0.0.1",
                port = 9000,
            ),
        )
        assertNull(
            LocalGridNsd.buildDiscoveredGrid(
                serviceName = "Public",
                serviceType = LocalGridNsd.SERVICE_TYPE_LINKPOINT,
                hostAddress = "8.8.8.8",
                port = 9000,
            ),
        )
        assertNull(
            LocalGridNsd.buildDiscoveredGrid(
                serviceName = "BadPort",
                serviceType = LocalGridNsd.SERVICE_TYPE_LINKPOINT,
                hostAddress = "10.0.0.5",
                port = 0,
            ),
        )
    }

    @Test
    fun mergeDiscoveredGridDeduplicatesByLoginUrlAndPrefersLinkpointServiceType() {
        val opensim = LocalGridNsd.buildDiscoveredGrid(
            serviceName = "Generic OpenSim",
            serviceType = LocalGridNsd.SERVICE_TYPE_OPENSIM,
            hostAddress = "10.0.0.12",
            port = 9000,
        )!!
        val linkpoint = LocalGridNsd.buildDiscoveredGrid(
            serviceName = "Linkpoint Local",
            serviceType = LocalGridNsd.SERVICE_TYPE_LINKPOINT,
            hostAddress = "10.0.0.12",
            port = 9000,
            attributes = mapOf(LocalGridNsd.ATTR_REGION to "Workshop Sim".toByteArray(StandardCharsets.UTF_8)),
        )!!

        val merged1 = LocalGridNsd.mergeDiscoveredGrid(emptyList(), opensim)
        val merged2 = LocalGridNsd.mergeDiscoveredGrid(merged1, linkpoint)
        assertEquals(1, merged2.size)
        assertEquals("Workshop Sim", merged2.single().displayName)
        assertEquals(LocalGridNsd.SERVICE_TYPE_LINKPOINT, merged2.single().serviceType)

        // Subsequent _opensim._tcp update must not overwrite _linkpoint-grid._tcp entry.
        val merged3 = LocalGridNsd.mergeDiscoveredGrid(merged2, opensim)
        assertEquals(1, merged3.size)
        assertEquals("Workshop Sim", merged3.single().displayName)
    }

    @Test
    fun addCustomGridDialogDisplaysNearbyGridsFillsFormOnTapAndStopsDiscoveryOnDismiss() {
        var showDialog by mutableStateOf(true)
        var startCount = 0
        var stopCount = 0
        val discovered = listOf(
            DiscoveredLanGrid(
                serviceName = "Linkpoint Local",
                host = "192.168.1.42",
                port = 9000,
                loginUrl = "http://192.168.1.42:9000/login",
                regionName = "LAN Meetup Sim",
                serviceType = LocalGridNsd.SERVICE_TYPE_LINKPOINT,
            ),
        )
        val fakeClient = object : LanGridDiscoveryClient {
            override fun start(
                onGridsChanged: (List<DiscoveredLanGrid>) -> Unit,
                onScanningChanged: (Boolean) -> Unit,
            ) {
                startCount++
                onScanningChanged(true)
                onGridsChanged(discovered)
            }

            override fun stop() {
                stopCount++
            }
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                if (showDialog) {
                    AddCustomGridDialog(
                        onDismiss = { showDialog = false },
                        onAddGrid = { _, _ -> },
                        discoveryClientFactory = { fakeClient },
                    )
                }
            }
        }

        assertEquals(1, startCount)
        assertEquals(0, stopCount)

        // Nearby section, discovered grid row, QR scan button, and manual fields are all shown.
        val _ = composeRule.onNodeWithTag("custom_grid_nearby_section").assertIsDisplayed()
        val nearbyItem = composeRule.onNodeWithTag("custom_grid_nearby_item_0")
        val _ = nearbyItem.assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("custom_grid_scan_qr_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("custom_grid_uri_input").assertIsDisplayed()

        // Nearby grid row enforces >= 48.dp touch targets and accepts keyboard/D-pad focus.
        val nearbyBounds = nearbyItem.getUnclippedBoundsInRoot()
        assertTrue(
            "custom_grid_nearby_item_0 width (${nearbyBounds.width}) must be >= 48.dp",
            nearbyBounds.width >= 48.dp,
        )
        assertTrue(
            "custom_grid_nearby_item_0 height (${nearbyBounds.height}) must be >= 48.dp",
            nearbyBounds.height >= 48.dp,
        )
        val _ = nearbyItem.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        val _ = nearbyItem.assertIsFocused()

        // Tapping the nearby grid populates both Login URI and Grid Label fields.
        val _ = nearbyItem.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("custom_grid_uri_input").assertTextContains("http://192.168.1.42:9000/login")
        val _ = composeRule.onNodeWithTag("custom_grid_label_input").assertTextContains("LAN Meetup Sim")

        // Closing the dialog immediately stops discovery to avoid battery drain and listener leaks.
        composeRule.runOnUiThread { showDialog = false }
        composeRule.waitForIdle()
        assertTrue("Expected NSD discovery to stop when AddCustomGridDialog closes", stopCount >= 1)
    }

    @Test
    fun legacyResolveSerializesConcurrentDiscoveriesInFifoOrderAndDeduplicates() {
        val backend = FakeLegacyNsdBackend()
        val client = NsdLanGridDiscoveryClient(backend = backend, sdkInt = Build.VERSION_CODES.TIRAMISU)
        var latestGrids: List<DiscoveredLanGrid> = emptyList()

        client.start(onGridsChanged = { latestGrids = it })

        val linkpointListener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_LINKPOINT)
        val opensimListener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_OPENSIM)

        // Simulate concurrent discoveries across both service types plus duplicates with/without trailing dot.
        linkpointListener.onServiceFound(discoveredServiceInfo("Grid A", "_linkpoint-grid._tcp"))
        opensimListener.onServiceFound(discoveredServiceInfo("Grid B", "_opensim._tcp"))
        linkpointListener.onServiceFound(discoveredServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        opensimListener.onServiceFound(discoveredServiceInfo("Grid B", LocalGridNsd.SERVICE_TYPE_OPENSIM))
        linkpointListener.onServiceFound(discoveredServiceInfo("Grid C", LocalGridNsd.SERVICE_TYPE_LINKPOINT))

        // Only the first service should be resolved immediately; the rest wait in FIFO order.
        assertEquals(listOf("Grid A"), backend.startedResolveNames)
        assertEquals(1, backend.inFlightResolves.size)

        backend.completeNextResolve(
            resolvedServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "192.168.1.10", 9000, "Region A"),
        )
        assertEquals(listOf("Grid A", "Grid B"), backend.startedResolveNames)
        assertEquals(1, backend.inFlightResolves.size)

        backend.completeNextResolve(
            resolvedServiceInfo("Grid B", LocalGridNsd.SERVICE_TYPE_OPENSIM, "192.168.1.11", 9000, "Region B"),
        )
        assertEquals(listOf("Grid A", "Grid B", "Grid C"), backend.startedResolveNames)
        assertEquals(1, backend.inFlightResolves.size)

        backend.completeNextResolve(
            resolvedServiceInfo("Grid C", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "192.168.1.12", 9000, "Region C"),
        )
        assertTrue(backend.inFlightResolves.isEmpty())
        assertEquals(listOf("Region A", "Region B", "Region C"), latestGrids.map { it.displayName })

        client.stop()
    }

    @Test
    fun legacyResolveRetriesFailureAlreadyActiveUpToLimitAndRecovers() {
        val backend = FakeLegacyNsdBackend()
        val client = NsdLanGridDiscoveryClient(backend = backend, sdkInt = Build.VERSION_CODES.Q)
        var latestGrids: List<DiscoveredLanGrid> = emptyList()

        client.start(onGridsChanged = { latestGrids = it })
        val listener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_LINKPOINT)

        listener.onServiceFound(discoveredServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        listener.onServiceFound(discoveredServiceInfo("Grid B", LocalGridNsd.SERVICE_TYPE_LINKPOINT))

        // Attempt 1 for Grid A fails with FAILURE_ALREADY_ACTIVE -> re-queued behind Grid B.
        assertEquals(listOf("Grid A"), backend.startedResolveNames)
        backend.failNextResolve(NsdManager.FAILURE_ALREADY_ACTIVE)

        // Grid B resolves cleanly.
        assertEquals(listOf("Grid A", "Grid B"), backend.startedResolveNames)
        backend.completeNextResolve(
            resolvedServiceInfo("Grid B", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "10.0.0.2", 9000, "Region B"),
        )

        // Attempt 2 (retry 1) for Grid A fails with FAILURE_ALREADY_ACTIVE -> re-queued for retry 2.
        assertEquals(listOf("Grid A", "Grid B", "Grid A"), backend.startedResolveNames)
        backend.failNextResolve(NsdManager.FAILURE_ALREADY_ACTIVE)

        // Attempt 3 (retry 2) for Grid A succeeds.
        assertEquals(listOf("Grid A", "Grid B", "Grid A", "Grid A"), backend.startedResolveNames)
        backend.completeNextResolve(
            resolvedServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "10.0.0.1", 9000, "Region A"),
        )

        assertTrue(backend.inFlightResolves.isEmpty())
        assertEquals(listOf("Region A", "Region B"), latestGrids.map { it.displayName })

        client.stop()
    }

    @Test
    fun legacyResolveStopsRetryingAlreadyActiveAfterBoundedLimit() {
        val backend = FakeLegacyNsdBackend()
        val client = NsdLanGridDiscoveryClient(backend = backend, sdkInt = Build.VERSION_CODES.TIRAMISU)
        var latestGrids: List<DiscoveredLanGrid> = emptyList()

        client.start(onGridsChanged = { latestGrids = it })
        val listener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_LINKPOINT)

        listener.onServiceFound(discoveredServiceInfo("Flaky Grid", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        listener.onServiceFound(discoveredServiceInfo("Healthy Grid", LocalGridNsd.SERVICE_TYPE_LINKPOINT))

        // Initial attempt for Flaky Grid fails -> re-queued behind Healthy Grid.
        backend.failNextResolve(NsdManager.FAILURE_ALREADY_ACTIVE)
        // Healthy Grid resolves.
        backend.completeNextResolve(
            resolvedServiceInfo("Healthy Grid", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "10.0.0.9", 9000, "Healthy"),
        )
        // Retry 1 and retry 2 for Flaky Grid both fail -> no further retries.
        backend.failNextResolve(NsdManager.FAILURE_ALREADY_ACTIVE)
        backend.failNextResolve(NsdManager.FAILURE_ALREADY_ACTIVE)

        assertTrue(backend.inFlightResolves.isEmpty())
        assertEquals(
            NsdLanGridDiscoveryClient.MAX_LEGACY_ALREADY_ACTIVE_RETRIES + 1,
            backend.startedResolveNames.count { it == "Flaky Grid" },
        )
        assertEquals(listOf("Healthy"), latestGrids.map { it.displayName })

        client.stop()
    }

    @Test
    fun legacyResolveAdvancesQueueOnNonRetryableErrorAndSynchronousException() {
        val backend = FakeLegacyNsdBackend(throwOnServiceNames = setOf("Throwing Grid"))
        val client = NsdLanGridDiscoveryClient(backend = backend, sdkInt = Build.VERSION_CODES.TIRAMISU)
        var latestGrids: List<DiscoveredLanGrid> = emptyList()

        client.start(onGridsChanged = { latestGrids = it })
        val listener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_LINKPOINT)

        listener.onServiceFound(discoveredServiceInfo("Error Grid", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        listener.onServiceFound(discoveredServiceInfo("Throwing Grid", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        listener.onServiceFound(discoveredServiceInfo("Good Grid", LocalGridNsd.SERVICE_TYPE_LINKPOINT))

        assertEquals(listOf("Error Grid"), backend.startedResolveNames)
        // Non-retryable error advances to Throwing Grid, which throws synchronously and advances to Good Grid.
        backend.failNextResolve(NsdManager.FAILURE_INTERNAL_ERROR)

        assertEquals(listOf("Error Grid", "Throwing Grid", "Good Grid"), backend.startedResolveNames)
        assertEquals(1, backend.inFlightResolves.size)
        backend.completeNextResolve(
            resolvedServiceInfo("Good Grid", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "192.168.0.50", 9000, "Good"),
        )

        assertTrue(backend.inFlightResolves.isEmpty())
        assertEquals(listOf("Good"), latestGrids.map { it.displayName })

        client.stop()
    }

    @Test
    fun legacyResolveOnServiceLostDequeuesPendingEntry() {
        val backend = FakeLegacyNsdBackend()
        val client = NsdLanGridDiscoveryClient(backend = backend, sdkInt = Build.VERSION_CODES.TIRAMISU)
        var latestGrids: List<DiscoveredLanGrid> = emptyList()

        client.start(onGridsChanged = { latestGrids = it })
        val linkpointListener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_LINKPOINT)
        val opensimListener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_OPENSIM)

        linkpointListener.onServiceFound(discoveredServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        opensimListener.onServiceFound(discoveredServiceInfo("Grid B", LocalGridNsd.SERVICE_TYPE_OPENSIM))
        linkpointListener.onServiceFound(discoveredServiceInfo("Grid C", LocalGridNsd.SERVICE_TYPE_LINKPOINT))

        // Grid B disappears while queued (with unnormalized serviceType).
        opensimListener.onServiceLost(discoveredServiceInfo("Grid B", "_opensim._tcp"))

        backend.completeNextResolve(
            resolvedServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "192.168.1.1", 9000, "Region A"),
        )
        // Grid B must be skipped and Grid C started next.
        assertEquals(listOf("Grid A", "Grid C"), backend.startedResolveNames)

        backend.completeNextResolve(
            resolvedServiceInfo("Grid C", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "192.168.1.3", 9000, "Region C"),
        )
        assertTrue(backend.inFlightResolves.isEmpty())
        assertEquals(listOf("Region A", "Region C"), latestGrids.map { it.displayName })

        client.stop()
    }

    @Test
    fun legacyResolveStopClearsQueueAndIgnoresLateCallbacks() {
        val backend = FakeLegacyNsdBackend()
        val client = NsdLanGridDiscoveryClient(backend = backend, sdkInt = Build.VERSION_CODES.TIRAMISU)
        var gridUpdates = 0

        client.start(onGridsChanged = { gridUpdates++ })
        val listener = backend.discoveryListeners.getValue(LocalGridNsd.SERVICE_TYPE_LINKPOINT)

        listener.onServiceFound(discoveredServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        listener.onServiceFound(discoveredServiceInfo("Grid B", LocalGridNsd.SERVICE_TYPE_LINKPOINT))
        assertEquals(listOf("Grid A"), backend.startedResolveNames)
        val inFlightResolve = backend.inFlightResolves.single()

        // Stop while Grid A is in flight and Grid B is queued.
        client.stop()

        // Late onServiceResolved and onResolveFailed must be ignored and must not drain Grid B.
        inFlightResolve.listener.onServiceResolved(
            resolvedServiceInfo("Grid A", LocalGridNsd.SERVICE_TYPE_LINKPOINT, "192.168.1.1", 9000, "Region A"),
        )
        inFlightResolve.listener.onResolveFailed(inFlightResolve.serviceInfo, NsdManager.FAILURE_ALREADY_ACTIVE)

        assertEquals(0, gridUpdates)
        assertEquals(listOf("Grid A"), backend.startedResolveNames)
    }

    private data class InFlightResolve(
        val serviceInfo: NsdServiceInfo,
        val listener: NsdManager.ResolveListener,
    )

    private class FakeLegacyNsdBackend(
        private val throwOnServiceNames: Set<String> = emptySet(),
    ) : NsdDiscoveryBackend {
        val discoveryListeners = mutableMapOf<String, NsdManager.DiscoveryListener>()
        val startedResolveNames = mutableListOf<String>()
        val inFlightResolves = ArrayDeque<InFlightResolve>()

        override fun isAvailable(): Boolean = true

        override fun discoverServices(
            serviceType: String,
            listener: NsdManager.DiscoveryListener,
        ) {
            discoveryListeners[serviceType] = listener
        }

        override fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) = Unit

        override fun resolveServiceLegacy(
            serviceInfo: NsdServiceInfo,
            listener: NsdManager.ResolveListener,
        ) {
            val name = serviceInfo.serviceName.orEmpty()
            val _ = startedResolveNames.add(name)
            if (name in throwOnServiceNames) {
                throw IllegalStateException("Simulated synchronous resolve failure for $name")
            }
            inFlightResolves.addLast(InFlightResolve(serviceInfo, listener))
        }

        override fun registerServiceInfoCallback(
            serviceInfo: NsdServiceInfo,
            executor: Executor,
            callback: NsdManager.ServiceInfoCallback,
        ) {
            error("API 34+ callback should not be used in legacy API 29-33 tests")
        }

        override fun unregisterServiceInfoCallback(callback: NsdManager.ServiceInfoCallback) = Unit

        fun completeNextResolve(resolved: NsdServiceInfo) {
            val current = inFlightResolves.removeFirst()
            current.listener.onServiceResolved(resolved)
        }

        fun failNextResolve(errorCode: Int) {
            val current = inFlightResolves.removeFirst()
            current.listener.onResolveFailed(current.serviceInfo, errorCode)
        }
    }

    private fun discoveredServiceInfo(
        serviceName: String,
        serviceType: String,
    ): NsdServiceInfo = NsdServiceInfo().apply {
        this.serviceName = serviceName
        this.serviceType = serviceType
    }

    @Suppress("DEPRECATION")
    private fun resolvedServiceInfo(
        serviceName: String,
        serviceType: String,
        hostAddress: String,
        port: Int,
        regionName: String,
    ): NsdServiceInfo = NsdServiceInfo().apply {
        this.serviceName = serviceName
        this.serviceType = serviceType
        this.host = InetAddress.getByName(hostAddress)
        this.port = port
        setAttribute(LocalGridNsd.ATTR_LOGIN_PATH, LocalGridNsd.DEFAULT_LOGIN_PATH)
        setAttribute(LocalGridNsd.ATTR_REGION, regionName)
    }
}
