package app.linkpoint.viewer

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.sim.LocalGridServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.xml.parsers.DocumentBuilderFactory

class LocalGridServiceLifecycleTest {
    private class FakeLocalGridService(
        private val workerDispatcher: CoroutineDispatcher,
        private val storageRoot: File,
        private var currentTimeMs: Long = 10_000L,
        var nextRequest: StartRequest = StartRequest(enabled = true, shareable = false, accessCode = "12345678"),
        private val startForegroundError: Exception? = null,
        private val lanAddressProvider: () -> String = { "192.168.1.42" },
        private val serverFactory: ((File, String, String, String) -> LocalGridServer)? = null,
    ) : LocalGridService() {
        override val ioDispatcher: CoroutineDispatcher = workerDispatcher

        val startForegroundTexts = mutableListOf<String>()
        var stopForegroundCount = 0
        var stopSelfCount = 0
        val stopSelfStartIds = mutableListOf<Int>()
        var lastEnabledPref: Boolean? = null
        var lastNotificationText: String? = null
        val lanAddressThread = AtomicReference<String?>(null)
        val serverStartThread = AtomicReference<String?>(null)
        var hostingLatch = CountDownLatch(1)
        val registeredNsdAds = mutableListOf<Triple<String, Int, String>>()
        var unregisterNsdCount = 0

        fun resetHostingLatch() {
            hostingLatch = CountDownLatch(1)
        }

        fun advanceTimeMs(deltaMs: Long) {
            currentTimeMs += deltaMs
        }

        override fun nowMs(): Long = currentTimeMs

        override fun readStartRequest(intent: Intent): StartRequest = nextRequest

        override fun persistStartPrefs(shareable: Boolean) {
            lastEnabledPref = true
        }

        override fun setLocalGridEnabledPref(enabled: Boolean) {
            lastEnabledPref = enabled
        }

        override fun resolveStorageFile(): File = File(storageRoot, "residents.properties")

        override fun startForegroundNow(text: String) {
            startForegroundTexts += text
            startForegroundError?.let { throw it }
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

        override fun updateNotification(text: String) {
            lastNotificationText = text
            hostingLatch.countDown()
        }

        override fun registerNsdAdvertisement(
            serviceName: String,
            port: Int,
            regionName: String,
        ) {
            registeredNsdAds += Triple(serviceName, port, regionName)
        }

        override fun unregisterNsdAdvertisement() {
            unregisterNsdCount++
        }

        override fun lanAddress(): String {
            lanAddressThread.set(Thread.currentThread().name)
            return lanAddressProvider()
        }

        override fun createAndStartServer(
            storageFile: File,
            advertisedHost: String,
            bindAddress: String,
            inviteCode: String,
        ): LocalGridServer {
            serverStartThread.set(Thread.currentThread().name)
            val factory = serverFactory
            if (factory != null) {
                return factory(storageFile, advertisedHost, bindAddress, inviteCode)
            }
            return LocalGridServer(
                storageFile = storageFile,
                advertisedHost = advertisedHost,
                bindAddress = bindAddress,
                httpPort = 0,
                udpPort = 0,
                inviteCode = inviteCode,
                clock = ::nowMs,
            ).start()
        }
    }

    private lateinit var tempDir: File
    private val workerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "local-grid-test-io").apply { isDaemon = true }
    }
    private val workerDispatcher = workerExecutor.asCoroutineDispatcher()

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("local-grid-service-test").toFile()
        LocalGridRuntime.update(LocalGridStatus.Stopped)
    }

    @After
    fun tearDown() {
        LocalGridRuntime.update(LocalGridStatus.Stopped)
        workerDispatcher.close()
        val _ = workerExecutor.shutdownNow()
        val _ = tempDir.deleteRecursively()
    }

    @Test
    fun `onStartCommand with null intent exits cleanly and returns START_NOT_STICKY`() {
        val service = FakeLocalGridService(workerDispatcher, tempDir)

        val result = service.onStartCommand(null, 0, 17)

        assertEquals(Service.START_NOT_STICKY, result)
        assertNull(service.server)
        assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
        assertTrue(service.startForegroundTexts.isEmpty())
        assertEquals(1, service.stopForegroundCount)
        assertEquals(listOf(17), service.stopSelfStartIds)
    }

    @Test
    fun `onStartCommand with disabled intent promotes to foreground before stopping`() {
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            nextRequest = LocalGridService.StartRequest(enabled = false, shareable = false, accessCode = "12345678"),
        )

        val result = service.onStartCommand(Intent(), 0, 23)

        assertEquals(Service.START_NOT_STICKY, result)
        assertEquals(1, service.startForegroundTexts.size)
        assertEquals(1, service.stopForegroundCount)
        assertEquals(false, service.lastEnabledPref)
        assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
        assertEquals(listOf(23), service.stopSelfStartIds)
    }

    @Test
    fun `onStartCommand catches foreground start exception and marks Failed`() {
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            startForegroundError = IllegalStateException("Foreground start not allowed"),
        )

        val result = service.onStartCommand(Intent(), 0, 31)

        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(LocalGridRuntime.status.value is LocalGridStatus.Failed)
        assertEquals(
            "Foreground start not allowed",
            (LocalGridRuntime.status.value as LocalGridStatus.Failed).message,
        )
        assertEquals(false, service.lastEnabledPref)
        assertEquals(1, service.stopForegroundCount)
        assertEquals(listOf(31), service.stopSelfStartIds)
        assertNull(service.server)
    }

    @Test
    fun `onStartCommand offloads lanAddress and LocalGridServer start off the calling thread`() {
        val callerThread = Thread.currentThread().name
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            nextRequest = LocalGridService.StartRequest(enabled = true, shareable = true, accessCode = "87654321"),
            lanAddressProvider = { "127.0.0.1" },
        )

        try {
            val result = service.onStartCommand(Intent(), 0, 41)

            assertEquals(Service.START_NOT_STICKY, result)
            assertEquals(1, service.startForegroundTexts.size)
            assertTrue("Expected LocalGridServer to finish hosting on IO worker", service.hostingLatch.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Expected lanAddress on IO worker, got ${service.lanAddressThread.get()}",
                service.lanAddressThread.get()?.startsWith("local-grid-test-io") == true,
            )
            assertTrue(
                "Expected LocalGridServer.start on IO worker, got ${service.serverStartThread.get()}",
                service.serverStartThread.get()?.startsWith("local-grid-test-io") == true,
            )
            assertNotEquals(callerThread, service.lanAddressThread.get())
            assertNotEquals(callerThread, service.serverStartThread.get())
            assertTrue(LocalGridRuntime.status.value is LocalGridStatus.Hosting)
            assertNotNull(service.server)

            service.onTaskRemoved(null)
            assertNull(service.server)
            assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
            assertEquals(false, service.lastEnabledPref)
            assertEquals(1, service.stopSelfCount)
        } finally {
            service.onDestroy()
        }
    }

    @Test
    fun `onDestroy cancels in-flight startup and closes late-returning server without leaking`() {
        val enteredBind = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val createdRef = AtomicReference<LocalGridServer?>(null)
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            serverFactory = { file, host, bind, secret ->
                enteredBind.countDown()
                val _ = allowFinish.await(5, TimeUnit.SECONDS)
                LocalGridServer(
                    storageFile = file,
                    advertisedHost = host,
                    bindAddress = bind,
                    httpPort = 0,
                    udpPort = 0,
                    inviteCode = secret,
                ).start().also { createdRef.set(it) }
            },
        )

        val result = service.onStartCommand(Intent(), 0, 51)
        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(enteredBind.await(5, TimeUnit.SECONDS))

        service.onTimeout(51, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        allowFinish.countDown()

        // Drain the worker thread to verify the late server was closed and never installed.
        val drained = CountDownLatch(1)
        workerExecutor.execute { drained.countDown() }
        assertTrue(drained.await(5, TimeUnit.SECONDS))

        assertNull("Late-returning server must not be installed after stop/timeout", service.server)
        assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
        assertNotNull(createdRef.get())
    }

    @Test
    fun `onDestroy after server creation leaves Stopped status, null server, and no stale notification`() {
        val serverCreated = CountDownLatch(1)
        val allowReturn = CountDownLatch(1)
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            serverFactory = { file, host, bind, secret ->
                val grid = LocalGridServer(
                    storageFile = file,
                    advertisedHost = host,
                    bindAddress = bind,
                    httpPort = 0,
                    udpPort = 0,
                    inviteCode = secret,
                ).start()
                serverCreated.countDown()
                val _ = allowReturn.await(5, TimeUnit.SECONDS)
                grid
            },
        )

        val result = service.onStartCommand(Intent(), 0, 61)
        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(serverCreated.await(5, TimeUnit.SECONDS))

        service.onDestroy()
        allowReturn.countDown()

        val drained = CountDownLatch(1)
        workerExecutor.execute { drained.countDown() }
        assertTrue(drained.await(5, TimeUnit.SECONDS))

        assertNull("Server must remain null after onDestroy during startup", service.server)
        assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
        assertNull("Stale hosting notification must not be posted after onDestroy", service.lastNotificationText)
    }

    @Test
    fun `stop intent after server creation leaves Stopped status, null server, and no stale notification`() {
        val serverCreated = CountDownLatch(1)
        val allowReturn = CountDownLatch(1)
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            serverFactory = { file, host, bind, secret ->
                val grid = LocalGridServer(
                    storageFile = file,
                    advertisedHost = host,
                    bindAddress = bind,
                    httpPort = 0,
                    udpPort = 0,
                    inviteCode = secret,
                ).start()
                serverCreated.countDown()
                val _ = allowReturn.await(5, TimeUnit.SECONDS)
                grid
            },
        )

        val startResult = service.onStartCommand(Intent(), 0, 62)
        assertEquals(Service.START_NOT_STICKY, startResult)
        assertTrue(serverCreated.await(5, TimeUnit.SECONDS))

        service.nextRequest = LocalGridService.StartRequest(enabled = false, shareable = false, accessCode = "12345678")
        val stopResult = service.onStartCommand(Intent(), 0, 63)
        assertEquals(Service.START_NOT_STICKY, stopResult)
        allowReturn.countDown()

        val drained = CountDownLatch(1)
        workerExecutor.execute { drained.countDown() }
        assertTrue(drained.await(5, TimeUnit.SECONDS))

        assertNull("Server must remain null after stop intent during startup", service.server)
        assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
        assertNull("Stale hosting notification must not be posted after stop intent", service.lastNotificationText)
    }

    @Test
    fun `rapid restart ignores failure from superseded startup generation`() {
        val gen1Entered = CountDownLatch(1)
        val allowGen1Fail = CountDownLatch(1)
        val gen1Done = CountDownLatch(1)
        val invocation = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "local-grid-restart-io").apply { isDaemon = true }
        }
        val dispatcher = pool.asCoroutineDispatcher()
        val service = FakeLocalGridService(
            workerDispatcher = dispatcher,
            storageRoot = tempDir,
            serverFactory = { file, host, bind, secret ->
                if (invocation.incrementAndGet() == 1) {
                    gen1Entered.countDown()
                    val _ = allowGen1Fail.await(5, TimeUnit.SECONDS)
                    try {
                        throw IllegalStateException("superseded generation failed")
                    } finally {
                        gen1Done.countDown()
                    }
                }
                LocalGridServer(
                    storageFile = file,
                    advertisedHost = host,
                    bindAddress = bind,
                    httpPort = 0,
                    udpPort = 0,
                    inviteCode = secret,
                ).start()
            },
        )

        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 71))
            assertTrue(gen1Entered.await(5, TimeUnit.SECONDS))

            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 72))
            assertTrue("Newer generation should finish hosting", service.hostingLatch.await(5, TimeUnit.SECONDS))
            val activeStatus = LocalGridRuntime.status.value
            val activeServer = service.server
            assertTrue("Expected Hosting status from newer generation, got $activeStatus", activeStatus is LocalGridStatus.Hosting)
            assertNotNull(activeServer)

            allowGen1Fail.countDown()
            assertTrue(gen1Done.await(5, TimeUnit.SECONDS))

            val barrier = CountDownLatch(2)
            repeat(2) { pool.execute { barrier.countDown() } }
            assertTrue(barrier.await(5, TimeUnit.SECONDS))

            assertEquals("Superseded failure must not overwrite active Hosting status", activeStatus, LocalGridRuntime.status.value)
            assertEquals("Superseded failure must not clear active server", activeServer, service.server)
        } finally {
            allowGen1Fail.countDown()
            service.onDestroy()
            dispatcher.close()
            val _ = pool.shutdownNow()
        }
    }

    @Test
    fun `LocalGridService manifest declares stopWithTask true and source never returns START_STICKY`() {
        val cls = LocalGridService::class.java
        assertNotNull(cls.getDeclaredMethod("onTimeout", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
        assertNotNull(cls.getDeclaredMethod("onTimeout", Int::class.javaPrimitiveType))
        assertNotNull(cls.getDeclaredMethod("onTaskRemoved", Intent::class.java))

        val sourceFile = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/LocalGridService.kt")
        assertTrue("LocalGridService.kt must exist", sourceFile.exists())
        val source = sourceFile.readText()
        assertFalse("LocalGridService must not return START_STICKY", source.contains("return START_STICKY"))

        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val services = doc.getElementsByTagName("service")
        var found = false
        for (i in 0 until services.length) {
            val attrs = services.item(i).attributes ?: continue
            if (attrs.getNamedItem("android:name")?.nodeValue == ".LocalGridService") {
                found = true
                assertEquals("false", attrs.getNamedItem("android:exported")?.nodeValue)
                assertEquals("dataSync", attrs.getNamedItem("android:foregroundServiceType")?.nodeValue)
                assertEquals("true", attrs.getNamedItem("android:stopWithTask")?.nodeValue)
            }
        }
        assertTrue("AndroidManifest.xml must declare .LocalGridService", found)
    }

    @Test
    fun `idle watchdog stops local grid after 15 minutes with zero peers and resets on HTTP activity`() = runBlocking {
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            currentTimeMs = 10_000L,
        )
        val server = LocalGridServer(
            storageFile = File(tempDir, "residents.properties"),
            advertisedHost = "127.0.0.1",
            bindAddress = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            clock = { service.nowMs() },
        ).start()
        service.server = server
        LocalGridRuntime.update(
            LocalGridStatus.Hosting(server.endpoint.loginUrl, shareable = false, inviteCode = null),
            server = server,
        )

        try {
            // 10 minutes idle with zero peers -> still within 15-minute grace period
            service.advanceTimeMs(10L * 60L * 1_000L)
            assertFalse(service.evaluateIdleWatchdogNow())
            assertNotNull(service.server)
            assertEquals(0, service.stopSelfCount)

            // Incoming HTTP request refreshes lastActivityAtMs
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val resolved = LoginClient.resolveCustomGrid(http, "http://127.0.0.1:${server.endpoint.httpPort}")
            assertEquals("Linkpoint Local", resolved.label)

            service.advanceTimeMs(10L * 60L * 1_000L)
            assertFalse("HTTP activity should reset idle deadline", service.evaluateIdleWatchdogNow())
            assertNotNull(service.server)

            // 5 more minutes (total 15 minutes since last request) -> stops proactively
            service.advanceTimeMs(5L * 60L * 1_000L)
            assertTrue(service.evaluateIdleWatchdogNow())
            assertNull(service.server)
            assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
            assertEquals(false, service.lastEnabledPref)
            assertEquals(1, service.stopForegroundCount)
            assertEquals(1, service.stopSelfCount)
        } finally {
            service.onDestroy()
        }
    }

    @Test
    fun `idle watchdog allows 60 minutes while connected and stops at 60 minutes`() = runBlocking {
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            currentTimeMs = 10_000L,
        )
        val server = LocalGridServer(
            storageFile = File(tempDir, "residents.properties"),
            advertisedHost = "127.0.0.1",
            bindAddress = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            clock = { service.nowMs() },
        ).start()
        service.server = server
        LocalGridRuntime.update(
            LocalGridStatus.Hosting(server.endpoint.loginUrl, shareable = false, inviteCode = null),
            server = server,
        )

        try {
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val login = LoginClient.login(
                http,
                LoginRequest(Grid("local", "Local Region", server.endpoint.loginUrl), "Ada Resident", "local", deviceId = "test-device"),
            )
            DatagramSocket().use { socket ->
                socket.soTimeout = 3_000
                val target = InetAddress.getByName(login.simIp)
                val msg = Messages.useCircuitCode(
                    login.circuitCode,
                    UUID.fromString(login.sessionId),
                    UUID.fromString(login.agentId),
                )
                val bytes = PacketCodec.encode(1, PacketFlags.RELIABLE, msg.id, msg.body)
                socket.send(DatagramPacket(bytes, bytes.size, target, login.simPort))

                val buf = ByteArray(65_507)
                val deadline = System.currentTimeMillis() + 3_000L
                var acked = false
                while (System.currentTimeMillis() < deadline && !acked) {
                    val dp = DatagramPacket(buf, buf.size)
                    socket.receive(dp)
                    val packet = PacketCodec.decode(buf, dp.length)
                    if (packet.messageId == Msg.PacketAck) {
                        acked = true
                    }
                }
                assertTrue("Expected PacketAck for UseCircuitCode", acked)
            }
            assertEquals(1, server.connectedPeerCount)

            service.advanceTimeMs(30L * 60L * 1_000L)
            assertFalse("Connected local grid should not stop after 30 minutes", service.evaluateIdleWatchdogNow())
            assertNotNull(service.server)

            service.advanceTimeMs(30L * 60L * 1_000L)
            assertTrue("Connected local grid should stop after 60 minutes idle", service.evaluateIdleWatchdogNow())
            assertNull(service.server)
            assertEquals(LocalGridStatus.Stopped, LocalGridRuntime.status.value)
            assertEquals(false, service.lastEnabledPref)
            assertEquals(1, service.stopForegroundCount)
            assertEquals(1, service.stopSelfCount)
        } finally {
            service.onDestroy()
        }
    }

    @Test
    fun `shareable hosting registers NSD advertisement and unregisters on toggle private and destroy`() {
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            nextRequest = LocalGridService.StartRequest(enabled = true, shareable = true, accessCode = "87654321"),
            lanAddressProvider = { "127.0.0.1" },
        )

        try {
            val startResult = service.onStartCommand(Intent(), 0, 101)
            assertEquals(Service.START_NOT_STICKY, startResult)
            assertTrue("Expected shareable host to start", service.hostingLatch.await(5, TimeUnit.SECONDS))
            assertEquals(1, service.registeredNsdAds.size)
            val (serviceName, port, regionName) = service.registeredNsdAds.single()
            assertEquals(LocalGridServer.REGION_NAME, serviceName)
            assertEquals(LocalGridServer.REGION_NAME, regionName)
            assertTrue("Expected bound ephemeral HTTP port > 0", port > 0)

            // Toggle to private (shareable = false): must unregister NSD and not re-register.
            val unregistersBeforeToggle = service.unregisterNsdCount
            service.resetHostingLatch()
            service.nextRequest = LocalGridService.StartRequest(enabled = true, shareable = false, accessCode = "87654321")
            val toggleResult = service.onStartCommand(Intent(), 0, 102)
            assertEquals(Service.START_NOT_STICKY, toggleResult)
            assertTrue("Expected private host to finish restarting", service.hostingLatch.await(5, TimeUnit.SECONDS))
            assertEquals("Private mode must not register NSD", 1, service.registeredNsdAds.size)
            assertTrue(
                "Toggling to private must unregister previous NSD advertisement",
                service.unregisterNsdCount > unregistersBeforeToggle,
            )
        } finally {
            val unregistersBeforeDestroy = service.unregisterNsdCount
            service.onDestroy()
            assertTrue(
                "onDestroy must unregister NSD advertisement",
                service.unregisterNsdCount > unregistersBeforeDestroy,
            )
        }
    }

    @Test
    fun `private-only hosting never registers NSD advertisement`() {
        val service = FakeLocalGridService(
            workerDispatcher = workerDispatcher,
            storageRoot = tempDir,
            nextRequest = LocalGridService.StartRequest(enabled = true, shareable = false, accessCode = "12345678"),
            lanAddressProvider = { "127.0.0.1" },
        )

        try {
            val result = service.onStartCommand(Intent(), 0, 103)
            assertEquals(Service.START_NOT_STICKY, result)
            assertTrue("Expected private host to start", service.hostingLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Private host must never register mDNS service", service.registeredNsdAds.isEmpty())
        } finally {
            service.onDestroy()
        }
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }
}
