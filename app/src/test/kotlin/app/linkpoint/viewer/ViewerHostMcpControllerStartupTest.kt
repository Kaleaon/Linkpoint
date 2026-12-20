package app.linkpoint.viewer

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostMcpControllerStartupTest {

    private val createdHosts = mutableListOf<ViewerHost>()

    @Before
    fun setUp() {
        McpBridgeService.activeInstance = null
        McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
        McpRuntime.updateRelayState(McpRelayConnectionState())
    }

    @After
    fun tearDown() {
        McpBridgeService.activeInstance = null
        McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
        McpRuntime.updateRelayState(McpRelayConnectionState())
        createdHosts.forEach { it.close() }
        createdHosts.clear()
    }

    private fun createHost(name: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("mcp_startup_${name}_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val host = ViewerHost(app, Prefs(sp, DeviceTierDefaults.STANDARD))
        // Pre-populate token flows so ensureMcpTokensLoadedAsync() is a deterministic no-op
        // instead of launching an untracked Dispatchers.IO coroutine against Robolectric's
        // keyless SecretStore.
        host.mcpBearerToken.value = "initial-bearer-token-0123456789abcdef"
        host.mcpRelayToken.value = "initial-relay-token-0123456789abcdef"
        host.externalRoutineTriggerToken.value = "initial-routine-token-0123456789abcdef"
        val _ = createdHosts.add(host)
        return host
    }

    @Test
    fun `shouldStartMcpForegroundService gates API 29-30 vs API 31+ matrix`() {
        for (sdkInt in listOf(Build.VERSION_CODES.S, Build.VERSION_CODES.VANILLA_ICE_CREAM)) {
            assertTrue(
                shouldStartMcpForegroundService(
                    appInForeground = true,
                    serviceRunning = false,
                    sdkInt = sdkInt,
                ),
            )
            assertTrue(
                shouldStartMcpForegroundService(
                    appInForeground = true,
                    serviceRunning = true,
                    sdkInt = sdkInt,
                ),
            )
            assertTrue(
                shouldStartMcpForegroundService(
                    appInForeground = false,
                    serviceRunning = true,
                    sdkInt = sdkInt,
                ),
            )
            assertFalse(
                shouldStartMcpForegroundService(
                    appInForeground = false,
                    serviceRunning = false,
                    sdkInt = sdkInt,
                ),
            )
        }
        for (sdkInt in listOf(Build.VERSION_CODES.Q, Build.VERSION_CODES.R)) {
            assertTrue(
                shouldStartMcpForegroundService(
                    appInForeground = false,
                    serviceRunning = false,
                    sdkInt = sdkInt,
                ),
            )
            assertTrue(
                shouldStartMcpForegroundService(
                    appInForeground = true,
                    serviceRunning = false,
                    sdkInt = sdkInt,
                ),
            )
            assertTrue(
                shouldStartMcpForegroundService(
                    appInForeground = false,
                    serviceRunning = true,
                    sdkInt = sdkInt,
                ),
            )
        }
    }

    @Test
    fun `startMcpForegroundService denies background start on API 31+ and resets mcpEnabled`() {
        var enabledPref = true
        var startServiceCount = 0
        val statuses = mutableListOf<McpRuntimeStatus>()

        startMcpForegroundService(
            appInForeground = false,
            serviceRunning = false,
            setMcpEnabled = { enabledPref = it },
            updateStatus = { statuses += it },
            startForegroundService = { startServiceCount++ },
            sdkInt = Build.VERSION_CODES.S,
        )

        assertFalse("Background denial must reset mcpEnabled to false", enabledPref)
        assertEquals(0, startServiceCount)
        assertEquals(listOf(McpRuntimeStatus.Failed(MCP_BACKGROUND_START_MESSAGE)), statuses)
    }

    @Test
    fun `startMcpForegroundService allows background start on API 29 and 30`() {
        for (sdkInt in listOf(Build.VERSION_CODES.Q, Build.VERSION_CODES.R)) {
            var enabledPref = true
            var startServiceCount = 0
            val statuses = mutableListOf<McpRuntimeStatus>()

            startMcpForegroundService(
                appInForeground = false,
                serviceRunning = false,
                setMcpEnabled = { enabledPref = it },
                updateStatus = { statuses += it },
                startForegroundService = { startServiceCount++ },
                sdkInt = sdkInt,
            )

            assertTrue("API $sdkInt background start should keep mcpEnabled=true", enabledPref)
            assertEquals("API $sdkInt should invoke startForegroundService", 1, startServiceCount)
            assertTrue(statuses.isEmpty())
        }
    }

    @Test
    fun `startMcpForegroundService catches ForegroundServiceStartNotAllowedException and resets mcpEnabled`() {
        var enabledPref = true
        val statuses = mutableListOf<McpRuntimeStatus>()

        startMcpForegroundService(
            appInForeground = true,
            serviceRunning = false,
            setMcpEnabled = { enabledPref = it },
            updateStatus = { statuses += it },
            startForegroundService = {
                throw ForegroundServiceStartNotAllowedException(
                    "startForegroundService() not allowed due to mAllowStartForeground false",
                )
            },
            sdkInt = Build.VERSION_CODES.S,
        )

        assertFalse("ForegroundServiceStartNotAllowedException must reset mcpEnabled to false", enabledPref)
        assertEquals(listOf(McpRuntimeStatus.Failed(MCP_BACKGROUND_START_MESSAGE)), statuses)
    }

    @Test
    fun `startMcpForegroundService catches non-background exception and publishes error message`() {
        var enabledPref = true
        val statuses = mutableListOf<McpRuntimeStatus>()

        startMcpForegroundService(
            appInForeground = true,
            serviceRunning = false,
            setMcpEnabled = { enabledPref = it },
            updateStatus = { statuses += it },
            startForegroundService = { throw SecurityException("permission denied") },
            sdkInt = Build.VERSION_CODES.S,
        )

        assertFalse(enabledPref)
        assertEquals(listOf(McpRuntimeStatus.Failed("permission denied")), statuses)
    }

    @Test
    fun `fresh enable while backgrounded on API 31+ fails immediately without rotating tokens`() = runTest {
        val host = createHost("bg_preflight")
        val initialBearer = host.mcpBearerToken.value
        val dispatcher = StandardTestDispatcher(testScheduler)
        val startedIntents = mutableListOf<Intent>()
        val controller = ViewerHostMcpController(
            host = host,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            isAppInForeground = { false },
            isServiceRunning = { false },
            sdkIntProvider = { Build.VERSION_CODES.S },
            startForegroundServiceAction = { startedIntents += it },
            stopServiceAction = {},
            scope = TestScope(dispatcher),
        )

        controller.setMcpServerEnabled(true)
        advanceUntilIdle()

        assertFalse(host.prefs.mcpEnabled)
        assertEquals(McpRuntimeStatus.Failed(MCP_BACKGROUND_START_MESSAGE), McpRuntime.status.value)
        assertEquals(initialBearer, host.mcpBearerToken.value)
        assertTrue(startedIntents.isEmpty())
    }

    @Test
    fun `mid-rotation backgrounding blocks startForegroundService and resets mcpEnabled`() = runTest {
        val host = createHost("mid_rotation_bg")
        val initialBearer = host.mcpBearerToken.value
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(ioDispatcher)
        var inForeground = true
        val startedIntents = mutableListOf<Intent>()
        val controller = ViewerHostMcpController(
            host = host,
            ioDispatcher = ioDispatcher,
            mainDispatcher = mainDispatcher,
            isAppInForeground = { inForeground },
            isServiceRunning = { false },
            sdkIntProvider = { Build.VERSION_CODES.S },
            startForegroundServiceAction = { startedIntents += it },
            stopServiceAction = {},
            scope = testScope,
        )

        // Hold the token mutex to pause the IO coroutine mid-rotation.
        host.mcpTokensMutex.lock()
        try {
            controller.setMcpServerEnabled(true)
            assertEquals(
                "Status must transition to Starting immediately before IO rotation completes",
                McpRuntimeStatus.Starting,
                McpRuntime.status.value,
            )
            testScope.runCurrent()

            // User switches apps while token rotation is waiting on Keystore I/O.
            inForeground = false
        } finally {
            host.mcpTokensMutex.unlock()
        }

        testScope.advanceUntilIdle()

        assertTrue("startForegroundService must not be invoked after backgrounding", startedIntents.isEmpty())
        assertFalse("mcpEnabled must be reset to false", host.prefs.mcpEnabled)
        assertEquals(McpRuntimeStatus.Failed(MCP_BACKGROUND_START_MESSAGE), McpRuntime.status.value)
        assertNotEquals("Token rotation ran before background gate", initialBearer, host.mcpBearerToken.value)
    }

    @Test
    fun `mid-rotation disable cancels startup coroutine and prevents service resurrection`() = runTest {
        val host = createHost("mid_rotation_disable")
        val initialBearer = host.mcpBearerToken.value
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(dispatcher)
        val startedIntents = mutableListOf<Intent>()
        var stopCount = 0
        val controller = ViewerHostMcpController(
            host = host,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            isAppInForeground = { true },
            isServiceRunning = { false },
            sdkIntProvider = { Build.VERSION_CODES.S },
            startForegroundServiceAction = { startedIntents += it },
            stopServiceAction = { stopCount++ },
            scope = testScope,
        )

        host.mcpTokensMutex.lock()
        try {
            controller.setMcpServerEnabled(true)
            assertEquals(McpRuntimeStatus.Starting, McpRuntime.status.value)
            testScope.runCurrent()

            // Toggle MCP off while rotation is still blocked on the mutex.
            controller.setMcpServerEnabled(false)
            assertFalse(host.prefs.mcpEnabled)
            assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
            assertEquals(1, stopCount)
        } finally {
            host.mcpTokensMutex.unlock()
        }

        testScope.advanceUntilIdle()

        assertTrue("Cancelled startup must not invoke startForegroundService", startedIntents.isEmpty())
        assertFalse("mcpEnabled must remain false after cancelled startup", host.prefs.mcpEnabled)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertEquals("Cancelled coroutine must not rotate bearer token", initialBearer, host.mcpBearerToken.value)
    }

    @Test
    fun `rapid double-enable suppresses duplicate token rotation and service start`() = runTest {
        val host = createHost("rapid_double_enable")
        val initialBearer = host.mcpBearerToken.value
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(dispatcher)
        val startedIntents = mutableListOf<Intent>()
        val controller = ViewerHostMcpController(
            host = host,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            isAppInForeground = { true },
            isServiceRunning = { false },
            sdkIntProvider = { Build.VERSION_CODES.S },
            startForegroundServiceAction = { startedIntents += it },
            stopServiceAction = {},
            scope = testScope,
        )

        controller.setMcpServerEnabled(true)
        assertEquals(McpRuntimeStatus.Starting, McpRuntime.status.value)
        // Second tap arrives before the first IO coroutine completes.
        controller.setMcpServerEnabled(true)

        testScope.advanceUntilIdle()

        assertEquals("Rapid double-enable must only start service once", 1, startedIntents.size)
        assertNotEquals(initialBearer, host.mcpBearerToken.value)
        assertTrue(host.prefs.mcpEnabled)
    }

    @Test
    fun `in-place update while running skips token rotation and succeeds when backgrounded`() = runTest {
        val host = createHost("in_place_update")
        val existingBearer = host.mcpBearerToken.value
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(dispatcher)
        val startedIntents = mutableListOf<Intent>()
        val controller = ViewerHostMcpController(
            host = host,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            isAppInForeground = { false },
            isServiceRunning = { true },
            sdkIntProvider = { Build.VERSION_CODES.S },
            startForegroundServiceAction = { startedIntents += it },
            stopServiceAction = {},
            scope = testScope,
        )

        val runningStatus = McpRuntimeStatus.Running(
            endpointUrl = "http://127.0.0.1:8765/mcp",
            lanEnabled = false,
            port = 8765,
            scope = McpAccessScope.LOOPBACK,
        )
        McpRuntime.updateStatus(runningStatus)

        controller.setMcpPort(9123)
        testScope.advanceUntilIdle()

        assertEquals("In-place update must forward updated intent to running service", 1, startedIntents.size)
        assertEquals(9123, startedIntents.single().getIntExtra(McpBridgeService.EXTRA_PORT, -1))
        assertEquals("In-place update must not rotate bearer token", existingBearer, host.mcpBearerToken.value)
        assertEquals("In-place update must not regress Running status", runningStatus, McpRuntime.status.value)
        assertTrue(host.prefs.mcpEnabled)
    }
}
