package app.linkpoint.viewer

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import app.linkpoint.core.sim.LocalGridServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.nio.file.Files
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
        val hostingLatch = CountDownLatch(1)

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

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }
}
