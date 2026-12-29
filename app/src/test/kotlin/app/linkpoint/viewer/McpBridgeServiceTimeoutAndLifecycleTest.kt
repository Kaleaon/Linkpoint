package app.linkpoint.viewer

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpLocalServer
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpSessionBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.xml.parsers.DocumentBuilderFactory

class McpBridgeServiceTimeoutAndLifecycleTest {

    private class FakeMcpBridgeService(
        private var currentTimeMs: Long = 1_000_000L,
        workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
        var nextRequest: StartRequest = StartRequest(
            action = null,
            enabled = true,
            accessScope = McpAccessScope.LOOPBACK,
            port = 0,
            rawPublicUrl = "",
            hasPublicUrlExtra = false,
            rawRelayUrl = "",
            hasRelayUrlExtra = false,
            bearerToken = "0123456789abcdef0123456789abcdef",
            relayToken = "",
        ),
        private val wifiIpv4Provider: () -> String? = { "192.168.1.50" },
        private val serverFactory: ((McpPolicyController, McpSessionBridge, String, String, String, Int, McpAccessScope, Set<String>, String?) -> McpLocalServer)? = null,
        private val onBeforeActivate: (() -> Unit)? = null,
    ) : McpBridgeService() {
        override val ioDispatcher: CoroutineDispatcher = workerDispatcher

        val startForegroundTexts = mutableListOf<String>()
        var stopForegroundCount = 0
        var stopSelfCount = 0
        var stopSelfStartIds = mutableListOf<Int>()
        var lastMcpEnabledPref: Boolean? = null
        var lastNotificationText: String? = null
        val wifiResolveThread = AtomicReference<String?>(null)
        val serverStartThread = AtomicReference<String?>(null)
        val runningLatch = CountDownLatch(1)

        fun advanceTimeMs(deltaMs: Long) {
            currentTimeMs += deltaMs
        }

        override fun readStartRequest(intent: Intent): StartRequest = nextRequest

        override fun persistStartPrefs(request: StartRequest) {
            lastMcpEnabledPref = true
        }

        override fun startForegroundNow(text: String) {
            startForegroundTexts += text
        }

        override fun stopForegroundNotification() {
            stopForegroundCount++
        }

        override fun requestStopSelf() {
            stopSelfCount++
        }

        override fun requestStopSelf(startId: Int) {
            stopSelfStartIds += startId
        }

        override fun setMcpEnabledPref(enabled: Boolean) {
            lastMcpEnabledPref = enabled
        }

        override fun updateNotification(text: String) {
            lastNotificationText = text
            runningLatch.countDown()
        }

        override fun formatModeLabelSafe(
            accessScope: McpAccessScope,
            endpointUrl: String,
            activeRelayUrl: String?,
        ): String {
            onBeforeActivate?.invoke()
            return super.formatModeLabelSafe(accessScope, endpointUrl, activeRelayUrl)
        }

        override fun resolveWifiIpv4Address(): String? {
            wifiResolveThread.set(Thread.currentThread().name)
            return wifiIpv4Provider()
        }

        override fun createAndStartServer(
            policy: McpPolicyController,
            bridge: McpSessionBridge,
            bearerToken: String,
            advertisedHost: String,
            bindAddress: String,
            port: Int,
            accessScope: McpAccessScope,
            allowedPublicHosts: Set<String>,
            publicEndpointUrl: String?,
        ): McpLocalServer {
            serverStartThread.set(Thread.currentThread().name)
            val factory = serverFactory
            if (factory != null) {
                return factory(
                    policy,
                    bridge,
                    bearerToken,
                    advertisedHost,
                    bindAddress,
                    port,
                    accessScope,
                    allowedPublicHosts,
                    publicEndpointUrl,
                )
            }
            return super.createAndStartServer(
                policy = policy,
                bridge = bridge,
                bearerToken = bearerToken,
                advertisedHost = advertisedHost,
                bindAddress = bindAddress,
                port = port,
                accessScope = accessScope,
                allowedPublicHosts = allowedPublicHosts,
                publicEndpointUrl = publicEndpointUrl,
            )
        }

        override fun nowMs(): Long = currentTimeMs
    }

    private val noOpBridge = object : McpSessionBridge {
        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult = McpExecutionResult(text = "{}")

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = "{}")

        override fun onKillSwitchTriggered() = Unit
    }

    private var activeServer: McpLocalServer? = null

    @Before
    fun setUp() {
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        McpRuntime.isSessionConnected = { false }
        McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
        McpRuntime.updateRelayState(McpRelayConnectionState())
    }

    @After
    fun tearDown() {
        val _ = runCatching { activeServer?.close() }
        activeServer = null
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        McpRuntime.isSessionConnected = { false }
        McpRuntime.updateStatus(McpRuntimeStatus.Stopped)
        McpRuntime.updateRelayState(McpRelayConnectionState())
    }

    private fun startEphemeralServer(clock: () -> Long): McpLocalServer {
        val server = McpLocalServer(
            policy = McpPolicyController(),
            bridge = noOpBridge,
            bearerToken = "0123456789abcdef0123456789abcdef",
            port = 0,
            clock = clock,
        ).start()
        activeServer = server
        return server
    }

    @Test
    fun `onTimeout with fgsType shuts down MCP server, removes foreground notification, and calls stopSelf`() {
        val service = FakeMcpBridgeService()
        val server = startEphemeralServer { service.nowMs() }
        service.server = server
        McpRuntime.updateStatus(
            McpRuntimeStatus.Running(
                endpointUrl = server.endpoint.mcpUrl,
                lanEnabled = false,
                port = server.endpoint.port,
                scope = McpAccessScope.LOOPBACK,
            ),
        )
        McpRuntime.updateRelayState(
            McpRelayConnectionState(active = true, connected = true, statusText = "Connected"),
        )

        service.onTimeout(7, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        assertNull("MCP server must be closed and cleared on timeout", service.server)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertFalse(McpRuntime.relayState.value.active)
        assertFalse(McpRuntime.relayState.value.connected)
        assertEquals(false, service.lastMcpEnabledPref)
        assertEquals("Foreground notification must be removed", 1, service.stopForegroundCount)
        assertEquals("stopSelf() must be called unconditionally on timeout", 1, service.stopSelfCount)
    }

    @Test
    fun `onTimeout single-arg fallback also stops service cleanly`() {
        val service = FakeMcpBridgeService()
        val server = startEphemeralServer { service.nowMs() }
        service.server = server
        McpRuntime.updateStatus(
            McpRuntimeStatus.Running(
                endpointUrl = server.endpoint.mcpUrl,
                lanEnabled = false,
                port = server.endpoint.port,
            ),
        )

        service.onTimeout(12)

        assertNull(service.server)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertEquals(false, service.lastMcpEnabledPref)
        assertEquals(1, service.stopForegroundCount)
        assertEquals(1, service.stopSelfCount)
    }

    @Test
    fun `onTaskRemoved shuts down MCP bridge and stops foreground service`() {
        val service = FakeMcpBridgeService()
        val server = startEphemeralServer { service.nowMs() }
        service.server = server
        McpRuntime.updateStatus(
            McpRuntimeStatus.Running(
                endpointUrl = server.endpoint.mcpUrl,
                lanEnabled = false,
                port = server.endpoint.port,
            ),
        )

        service.onTaskRemoved(null)

        assertNull(service.server)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertEquals(false, service.lastMcpEnabledPref)
        assertEquals(1, service.stopForegroundCount)
        assertEquals(1, service.stopSelfCount)
    }

    @Test
    fun `onStartCommand with null intent does not restart foreground service and returns START_NOT_STICKY`() {
        val service = FakeMcpBridgeService()

        val result = service.onStartCommand(null, 0, 42)

        assertEquals(Service.START_NOT_STICKY, result)
        assertNull(service.server)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertEquals(1, service.stopForegroundCount)
        assertEquals(listOf(42), service.stopSelfStartIds)
    }

    @Test
    fun `onStartCommand with disabled intent promotes to foreground before stopping`() {
        val service = FakeMcpBridgeService(
            nextRequest = McpBridgeService.StartRequest(
                action = null,
                enabled = false,
                accessScope = McpAccessScope.LOOPBACK,
                port = 0,
                rawPublicUrl = "",
                hasPublicUrlExtra = false,
                rawRelayUrl = "",
                hasRelayUrlExtra = false,
                bearerToken = "0123456789abcdef0123456789abcdef",
                relayToken = "",
            ),
        )

        val result = service.onStartCommand(Intent(), 0, 44)

        assertEquals(Service.START_NOT_STICKY, result)
        assertEquals(
            "Disabled intent launched via startForegroundService must promote to foreground before stopping",
            1,
            service.startForegroundTexts.size,
        )
        assertEquals(1, service.stopForegroundCount)
        assertEquals(false, service.lastMcpEnabledPref)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertEquals(listOf(44), service.stopSelfStartIds)
    }

    @Test
    fun `onStartCommand with null policy or bridge promotes to foreground before stopping`() {
        McpRuntime.policyController = null
        McpRuntime.sessionBridge = null
        val service = FakeMcpBridgeService()

        val result = service.onStartCommand(Intent(), 0, 45)

        assertEquals(Service.START_NOT_STICKY, result)
        assertEquals(
            "Early-exit with uninitialized policy/bridge must promote to foreground before stopping",
            1,
            service.startForegroundTexts.size,
        )
        assertEquals(1, service.stopForegroundCount)
        assertEquals(false, service.lastMcpEnabledPref)
        assertTrue(McpRuntime.status.value is McpRuntimeStatus.Failed)
        assertEquals(listOf(45), service.stopSelfStartIds)
    }

    @Test
    fun `onStartCommand offloads resolveWifiIpv4Address and McpLocalServer start off the calling thread`() {
        val callerThread = Thread.currentThread().name
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mcp-bridge-test-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            McpRuntime.policyController = McpPolicyController()
            McpRuntime.sessionBridge = noOpBridge
            val service = FakeMcpBridgeService(
                workerDispatcher = dispatcher,
                nextRequest = McpBridgeService.StartRequest(
                    action = null,
                    enabled = true,
                    accessScope = McpAccessScope.LAN,
                    port = 0,
                    rawPublicUrl = "",
                    hasPublicUrlExtra = false,
                    rawRelayUrl = "",
                    hasRelayUrlExtra = false,
                    bearerToken = "0123456789abcdef0123456789abcdef",
                    relayToken = "",
                ),
                wifiIpv4Provider = { "192.168.1.99" },
                serverFactory = { policy, bridge, token, _, _, _, _, _, _ ->
                    McpLocalServer(
                        policy = policy,
                        bridge = bridge,
                        bearerToken = token,
                        advertisedHost = "127.0.0.1",
                        bindAddress = "127.0.0.1",
                        port = 0,
                    ).start().also { activeServer = it }
                },
            )

            val result = service.onStartCommand(Intent(), 0, 46)

            assertEquals(Service.START_NOT_STICKY, result)
            assertEquals(1, service.startForegroundTexts.size)
            assertTrue("Expected MCP server to finish starting on IO worker", service.runningLatch.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Expected resolveWifiIpv4Address on IO worker, got ${service.wifiResolveThread.get()}",
                service.wifiResolveThread.get()?.startsWith("mcp-bridge-test-io") == true,
            )
            assertTrue(
                "Expected McpLocalServer.start on IO worker, got ${service.serverStartThread.get()}",
                service.serverStartThread.get()?.startsWith("mcp-bridge-test-io") == true,
            )
            assertNotEquals(callerThread, service.wifiResolveThread.get())
            assertNotEquals(callerThread, service.serverStartThread.get())
            assertTrue(McpRuntime.status.value is McpRuntimeStatus.Running)
            assertNotNull(service.server)

            service.onDestroy()
            assertNull(service.server)
        } finally {
            dispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `onTimeout cancels in-flight MCP startup and closes late-returning server`() {
        val enteredBind = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mcp-bridge-cancel-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            McpRuntime.policyController = McpPolicyController()
            McpRuntime.sessionBridge = noOpBridge
            val service = FakeMcpBridgeService(
                workerDispatcher = dispatcher,
                serverFactory = { policy, bridge, token, _, _, _, _, _, _ ->
                    enteredBind.countDown()
                    val _ = allowFinish.await(5, TimeUnit.SECONDS)
                    McpLocalServer(
                        policy = policy,
                        bridge = bridge,
                        bearerToken = token,
                        advertisedHost = "127.0.0.1",
                        bindAddress = "127.0.0.1",
                        port = 0,
                    ).start()
                },
            )

            val result = service.onStartCommand(Intent(), 0, 47)
            assertEquals(Service.START_NOT_STICKY, result)
            assertTrue(enteredBind.await(5, TimeUnit.SECONDS))

            service.onTimeout(47, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            allowFinish.countDown()

            val drained = CountDownLatch(1)
            executor.execute { drained.countDown() }
            assertTrue(drained.await(5, TimeUnit.SECONDS))

            assertNull("Late-returning MCP server must not be installed after timeout", service.server)
            assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
            assertFalse("Idle watchdog must not be active after timeout during startup", service.hasActiveIdleWatchdog())
        } finally {
            allowFinish.countDown()
            dispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `onDestroy after server installation leaves Stopped status, null server, and no active idle watchdog`() {
        val afterServerInstalled = CountDownLatch(1)
        val allowActivate = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mcp-bridge-destroy-race-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            McpRuntime.policyController = McpPolicyController()
            McpRuntime.sessionBridge = noOpBridge
            val service = FakeMcpBridgeService(
                workerDispatcher = dispatcher,
                onBeforeActivate = {
                    afterServerInstalled.countDown()
                    val _ = allowActivate.await(5, TimeUnit.SECONDS)
                },
            )

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 51))
            assertTrue(afterServerInstalled.await(5, TimeUnit.SECONDS))
            assertNotNull("Server should be installed before activation pause", service.server)

            service.onDestroy()
            allowActivate.countDown()

            val drained = CountDownLatch(1)
            executor.execute { drained.countDown() }
            assertTrue(drained.await(5, TimeUnit.SECONDS))

            assertNull("Server must remain null after onDestroy", service.server)
            assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
            assertFalse("Idle watchdog must not be leaked after onDestroy", service.hasActiveIdleWatchdog())
            assertNull("Stale running notification must not be posted after onDestroy", service.lastNotificationText)
        } finally {
            allowActivate.countDown()
            dispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `onTimeout after server installation leaves Stopped status, null server, and no active idle watchdog`() {
        val afterServerInstalled = CountDownLatch(1)
        val allowActivate = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mcp-bridge-timeout-race-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            McpRuntime.policyController = McpPolicyController()
            McpRuntime.sessionBridge = noOpBridge
            val service = FakeMcpBridgeService(
                workerDispatcher = dispatcher,
                onBeforeActivate = {
                    afterServerInstalled.countDown()
                    val _ = allowActivate.await(5, TimeUnit.SECONDS)
                },
            )

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 52))
            assertTrue(afterServerInstalled.await(5, TimeUnit.SECONDS))
            assertNotNull("Server should be installed before activation pause", service.server)

            service.onTimeout(52, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            allowActivate.countDown()

            val drained = CountDownLatch(1)
            executor.execute { drained.countDown() }
            assertTrue(drained.await(5, TimeUnit.SECONDS))

            assertNull("Server must remain null after onTimeout", service.server)
            assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
            assertFalse("Idle watchdog must not be leaked after onTimeout", service.hasActiveIdleWatchdog())
            assertNull("Stale running notification must not be posted after onTimeout", service.lastNotificationText)
        } finally {
            allowActivate.countDown()
            dispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `stop intent after server installation leaves Stopped status, null server, and no active idle watchdog`() {
        val afterServerInstalled = CountDownLatch(1)
        val allowActivate = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mcp-bridge-stop-race-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            McpRuntime.policyController = McpPolicyController()
            McpRuntime.sessionBridge = noOpBridge
            val service = FakeMcpBridgeService(
                workerDispatcher = dispatcher,
                onBeforeActivate = {
                    afterServerInstalled.countDown()
                    val _ = allowActivate.await(5, TimeUnit.SECONDS)
                },
            )

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 53))
            assertTrue(afterServerInstalled.await(5, TimeUnit.SECONDS))
            assertNotNull("Server should be installed before activation pause", service.server)

            service.nextRequest = service.nextRequest.copy(enabled = false)
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 54))
            allowActivate.countDown()

            val drained = CountDownLatch(1)
            executor.execute { drained.countDown() }
            assertTrue(drained.await(5, TimeUnit.SECONDS))

            assertNull("Server must remain null after stop intent", service.server)
            assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
            assertFalse("Idle watchdog must not be leaked after stop intent", service.hasActiveIdleWatchdog())
            assertNull("Stale running notification must not be posted after stop intent", service.lastNotificationText)
        } finally {
            allowActivate.countDown()
            dispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `rapid restart ignores failure from superseded startup generation and keeps active watchdog`() {
        val gen1Entered = CountDownLatch(1)
        val allowGen1Fail = CountDownLatch(1)
        val gen1Done = CountDownLatch(1)
        val invocation = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "mcp-bridge-restart-io").apply { isDaemon = true }
        }
        val dispatcher = pool.asCoroutineDispatcher()
        McpRuntime.policyController = McpPolicyController()
        McpRuntime.sessionBridge = noOpBridge
        val service = FakeMcpBridgeService(
            workerDispatcher = dispatcher,
            serverFactory = { policy, bridge, token, _, _, _, _, _, _ ->
                if (invocation.incrementAndGet() == 1) {
                    gen1Entered.countDown()
                    val _ = allowGen1Fail.await(5, TimeUnit.SECONDS)
                    try {
                        throw IllegalStateException("superseded mcp generation failed")
                    } finally {
                        gen1Done.countDown()
                    }
                }
                McpLocalServer(
                    policy = policy,
                    bridge = bridge,
                    bearerToken = token,
                    advertisedHost = "127.0.0.1",
                    bindAddress = "127.0.0.1",
                    port = 0,
                ).start()
            },
        )
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 61))
            assertTrue(gen1Entered.await(5, TimeUnit.SECONDS))

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 62))
            assertTrue("Newer generation should finish starting", service.runningLatch.await(5, TimeUnit.SECONDS))
            val activeStatus = McpRuntime.status.value
            val activeServer = service.server
            assertTrue("Expected Running status from newer generation, got $activeStatus", activeStatus is McpRuntimeStatus.Running)
            assertNotNull(activeServer)
            assertTrue("Idle watchdog should be active for newer generation", service.hasActiveIdleWatchdog())

            allowGen1Fail.countDown()
            assertTrue(gen1Done.await(5, TimeUnit.SECONDS))

            val barrier = CountDownLatch(2)
            repeat(2) { pool.execute { barrier.countDown() } }
            assertTrue(barrier.await(5, TimeUnit.SECONDS))

            assertEquals("Superseded failure must not overwrite active Running status", activeStatus, McpRuntime.status.value)
            assertEquals("Superseded failure must not clear active server", activeServer, service.server)
            assertTrue("Superseded failure must not stop active watchdog", service.hasActiveIdleWatchdog())

            service.onDestroy()
            assertNull(service.server)
            assertFalse(service.hasActiveIdleWatchdog())
            assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        } finally {
            allowGen1Fail.countDown()
            service.onDestroy()
            dispatcher.close()
            val _ = pool.shutdownNow()
        }
    }

    @Test
    fun `evaluateIdleWatchdogNow self-shutdown completes without deadlock and clears active watchdog`() {
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mcp-bridge-watchdog-self-io").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        McpRuntime.policyController = McpPolicyController()
        McpRuntime.sessionBridge = noOpBridge
        val service = FakeMcpBridgeService(
            currentTimeMs = 10_000L,
            workerDispatcher = dispatcher,
            serverFactory = { policy, bridge, token, _, _, _, _, _, _ ->
                McpLocalServer(
                    policy = policy,
                    bridge = bridge,
                    bearerToken = token,
                    advertisedHost = "127.0.0.1",
                    bindAddress = "127.0.0.1",
                    port = 0,
                    clock = { 10_000L },
                ).start()
            },
        )
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 71))
            assertTrue("Expected MCP server to start", service.runningLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Expected idle watchdog to be active after start", service.hasActiveIdleWatchdog())

            service.advanceTimeMs(McpBridgeService.IDLE_DISCONNECTED_TIMEOUT_MS + 1_000L)
            assertTrue(service.evaluateIdleWatchdogNow())
            assertNull(service.server)
            assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
            assertFalse("Idle watchdog must be cleared after self-shutdown", service.hasActiveIdleWatchdog())
        } finally {
            service.onDestroy()
            dispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `idle watchdog stops disconnected MCP bridge after 15 minutes of inactivity and resets on request`() {
        val service = FakeMcpBridgeService(currentTimeMs = 10_000L)
        val server = startEphemeralServer { service.nowMs() }
        service.server = server
        McpRuntime.isSessionConnected = { false }
        McpRuntime.updateStatus(
            McpRuntimeStatus.Running(
                endpointUrl = server.endpoint.mcpUrl,
                lanEnabled = false,
                port = server.endpoint.port,
            ),
        )

        // 10 minutes idle while disconnected -> still within 15-minute grace period
        service.advanceTimeMs(10L * 60L * 1_000L)
        assertFalse(service.evaluateIdleWatchdogNow())
        assertNotNull(service.server)
        assertEquals(0, service.stopSelfCount)

        // Incoming MCP JSON-RPC request refreshes lastActivityAtMs
        server.processJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", "TestClient")
        service.advanceTimeMs(10L * 60L * 1_000L)
        assertFalse("Activity should reset idle deadline", service.evaluateIdleWatchdogNow())
        assertNotNull(service.server)

        // 5 more minutes (total 15 min since last request) -> stops proactively
        service.advanceTimeMs(5L * 60L * 1_000L)
        assertTrue(service.evaluateIdleWatchdogNow())
        assertNull(service.server)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertEquals(false, service.lastMcpEnabledPref)
        assertEquals(1, service.stopForegroundCount)
        assertEquals(1, service.stopSelfCount)
    }

    @Test
    fun `idle watchdog allows longer idle window while connected and stops at 60 minutes`() {
        val service = FakeMcpBridgeService(currentTimeMs = 10_000L)
        val server = startEphemeralServer { service.nowMs() }
        service.server = server
        McpRuntime.isSessionConnected = { true }
        McpRuntime.updateStatus(
            McpRuntimeStatus.Running(
                endpointUrl = server.endpoint.mcpUrl,
                lanEnabled = false,
                port = server.endpoint.port,
            ),
        )

        service.advanceTimeMs(30L * 60L * 1_000L)
        assertFalse("Connected session should not stop after 30 minutes", service.evaluateIdleWatchdogNow())
        assertNotNull(service.server)

        service.advanceTimeMs(30L * 60L * 1_000L)
        assertTrue("Connected session should stop after 60 minutes idle", service.evaluateIdleWatchdogNow())
        assertNull(service.server)
        assertEquals(McpRuntimeStatus.Stopped, McpRuntime.status.value)
        assertEquals(1, service.stopForegroundCount)
        assertEquals(1, service.stopSelfCount)
    }

    @Test
    fun `McpBridgeService declares Android 14 and 15 onTimeout overrides and never uses START_STICKY`() {
        val cls = McpBridgeService::class.java
        val onTimeoutApi35 = cls.getDeclaredMethod("onTimeout", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        val onTimeoutApi34 = cls.getDeclaredMethod("onTimeout", Int::class.javaPrimitiveType)
        assertNotNull(onTimeoutApi35)
        assertNotNull(onTimeoutApi34)

        val sourceFile = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/McpBridgeService.kt")
        assertTrue("McpBridgeService.kt must exist", sourceFile.exists())
        val source = sourceFile.readText()
        assertFalse("McpBridgeService must not return START_STICKY", source.contains("return START_STICKY"))
    }

    @Test
    fun `AndroidManifest declares McpBridgeService with dataSync type and stopWithTask true`() {
        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val services = doc.getElementsByTagName("service")
        var found = false
        for (i in 0 until services.length) {
            val node = services.item(i)
            val attrs = node.attributes ?: continue
            if (attrs.getNamedItem("android:name")?.nodeValue == ".McpBridgeService") {
                found = true
                assertEquals("false", attrs.getNamedItem("android:exported")?.nodeValue)
                assertEquals("dataSync", attrs.getNamedItem("android:foregroundServiceType")?.nodeValue)
                assertEquals("true", attrs.getNamedItem("android:stopWithTask")?.nodeValue)
            }
        }
        assertTrue("AndroidManifest.xml must declare .McpBridgeService", found)
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }
}
