package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Prevents regressions of the ANR AB-BA deadlock between [AndroidSoundBackend] (`lock`) and
 * `SoundScene` (`lock`), and verifies that [AndroidSoundBackend] keeps disk I/O, callbacks,
 * and MediaPlayer teardown off the UI thread and outside `synchronized(lock)`.
 */
class AndroidSoundBackendLockOrderTest {
    private fun resolveFile(
        appRel: String,
        rootRel: String,
    ): File = listOf(File(appRel), File(rootRel)).first { it.exists() }

    private fun readBackendSource(): String = resolveFile(
        "src/main/kotlin/app/linkpoint/viewer/audio/AndroidSoundBackend.kt",
        "app/src/main/kotlin/app/linkpoint/viewer/audio/AndroidSoundBackend.kt",
    ).readText()

    @Test
    fun `AndroidSoundBackend never invokes onFinished while holding its internal lock`() {
        val backendSrc = readBackendSource()

        // Ensure every onFinished(...) call sits after synchronized(lock) closes rather than inside finishNow/Runnable/listeners.
        assertFalse(
            "AndroidSoundBackend must not call finishNow() synchronously inside lock",
            backendSrc.contains("private fun finishNow("),
        )
        assertTrue(
            "AndroidSoundBackend should batch finished channels under lock and notify outside",
            backendSrc.contains("finishNowLocked("),
        )

        val lines = backendSrc.lines()
        var lockDepth = 0
        var parenBalance = 0
        for ((idx, rawLine) in lines.withIndex()) {
            val code = rawLine.substringBefore("//")
            if (code.contains("synchronized(lock)")) {
                lockDepth++
                parenBalance = 0
            }
            if (lockDepth > 0) {
                for (ch in code) {
                    when (ch) {
                        '{' -> {
                            parenBalance++
                        }

                        '}' -> {
                            parenBalance--
                            if (parenBalance <= 0) {
                                lockDepth = 0
                                parenBalance = 0
                            }
                        }
                    }
                }
                assertFalse(
                    "Line ${idx + 1} invokes onFinished while holding synchronized(lock): $rawLine",
                    code.contains("onFinished("),
                )
            }
        }
    }

    @Test
    fun `AndroidSoundBackend omits main looper and never runs writeBytes or delete inside synchronized(lock)`() {
        val backendSrc = readBackendSource()

        assertFalse(
            "AndroidSoundBackend must not bind callbacks or timers to Looper.getMainLooper()",
            backendSrc.contains("Looper.getMainLooper()"),
        )

        val lines = backendSrc.lines()
        var lockDepth = 0
        var braceBalance = 0
        for ((idx, rawLine) in lines.withIndex()) {
            val code = rawLine.substringBefore("//")
            if (code.contains("synchronized(lock)")) {
                lockDepth++
                braceBalance = 0
            }
            if (lockDepth > 0) {
                for (ch in code) {
                    when (ch) {
                        '{' -> {
                            braceBalance++
                        }

                        '}' -> {
                            braceBalance--
                            if (braceBalance <= 0) {
                                lockDepth = 0
                                braceBalance = 0
                            }
                        }
                    }
                }
                assertFalse(
                    "Line ${idx + 1} calls writeBytes while holding synchronized(lock): $rawLine",
                    code.contains("writeBytes"),
                )
                assertFalse(
                    "Line ${idx + 1} calls delete() while holding synchronized(lock): $rawLine",
                    code.contains("delete()"),
                )
            }
        }
    }

    @Test
    fun `SoundScene never invokes SoundBackend while holding SoundScene lock`() {
        val sceneSrc =
            resolveFile(
                "../core/src/main/kotlin/app/linkpoint/core/audio/SoundScene.kt",
                "core/src/main/kotlin/app/linkpoint/core/audio/SoundScene.kt",
            ).readText()

        assertTrue(
            "SoundScene should dispatch backend operations outside synchronized(lock)",
            sceneSrc.contains("dispatchBackendOps("),
        )

        val lines = sceneSrc.lines()
        var inSceneLock = false
        var braceBalance = 0
        for ((idx, rawLine) in lines.withIndex()) {
            val code = rawLine.substringBefore("//")
            if (code.contains("synchronized(lock)")) {
                inSceneLock = true
                braceBalance = 0
            }
            if (inSceneLock) {
                for (ch in code) {
                    when (ch) {
                        '{' -> {
                            braceBalance++
                        }

                        '}' -> {
                            braceBalance--
                            if (braceBalance <= 0) {
                                inSceneLock = false
                                braceBalance = 0
                            }
                        }
                    }
                }
                assertFalse(
                    "Line ${idx + 1} calls SoundBackend while holding SoundScene.lock: $rawLine",
                    code.contains("backend.stop(") || code.contains("backend.play(") ||
                        code.contains("backend.setVolume("),
                )
            }
        }
    }

    @Test
    fun `short sound stages atomically off caller thread and preserves setVolume updates`() {
        val harness = TestHarness()
        try {
            val soundId = UUID.randomUUID()
            val oggBytes = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L) // 1.0s short sound
            harness.seedSound(soundId, oggBytes)

            val callerThread = Thread.currentThread().name
            harness.backend.play(channel = 1, soundId = soundId, loop = false, left = 0.2f, right = 0.3f)
            // Update volume while staging/loading is still in flight.
            harness.backend.setVolume(channel = 1, left = 0.8f, right = 0.9f)

            harness.drainAll()

            val oggFile = File(harness.dir, "$soundId.ogg")
            assertTrue("Expected staged .ogg file to exist", oggFile.isFile)
            assertEquals(oggBytes.size.toLong(), oggFile.length())
            assertTrue(
                "Expected no leftover .tmp files after atomic rename",
                harness.dir.listFiles()?.none { it.name.endsWith(".tmp") } == true,
            )

            assertEquals(1, harness.pool.loadedPaths.size)
            assertEquals(
                oggFile.absolutePath,
                harness.pool.loadedPaths
                    .first()
                    .path,
            )
            assertEquals(
                "TestCallbackThread",
                harness.pool.loadedPaths
                    .first()
                    .threadName,
            )
            assertFalse(
                harness.pool.loadedPaths
                    .first()
                    .threadName == callerThread,
            )

            // Complete sample load on callback thread.
            val sampleId =
                harness.pool.loadedPaths
                    .first()
                    .sampleId
            harness.completeLoadOnCallbackThread(sampleId, status = 0)
            harness.drainAll()

            assertEquals(1, harness.pool.playedCalls.size)
            val playCall = harness.pool.playedCalls.first()
            assertEquals(sampleId, playCall.sampleId)
            assertEquals(0.8f, playCall.left, 0.0001f)
            assertEquals(0.9f, playCall.right, 0.0001f)

            // Fire one-shot finish timer and confirm onFinished fires for channel 1.
            assertEquals(1, harness.scheduler.delayedCount())
            harness.scheduler.runAllDelayed()
            assertEquals(listOf(1), harness.finishedChannels.toList())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `evicts least recently used samples beyond 48 and re-verifies before deleting ogg files`() {
        val harness = TestHarness()
        try {
            val shortOgg = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 22_050L)
            val ids = (0 until 49).map { UUID.randomUUID() }
            ids.forEach { harness.seedSound(it, shortOgg) }

            // Load 48 samples (ch 1..48), mark ready, and stop them so they are eligible for LRU eviction.
            for (i in 0 until 48) {
                val ch = i + 1
                harness.backend.play(ch, ids[i], loop = false, left = 0.5f, right = 0.5f)
                harness.drainAll()
                val loaded = harness.pool.loadedPaths.last()
                harness.completeLoadOnCallbackThread(loaded.sampleId, status = 0)
                harness.drainAll()
                harness.backend.stop(ch)
                harness.drainAll()
            }

            // Touch ids[0] so ids[1] becomes the least recently used sample.
            harness.backend.play(100, ids[0], loop = false, left = 0.5f, right = 0.5f)
            harness.drainAll()
            harness.backend.stop(100)
            harness.drainAll()

            val expectedEvictedSample = harness.pool.loadedPaths[1].sampleId
            assertTrue(File(harness.dir, "${ids[1]}.ogg").isFile)

            // Load 49th sample: should evict ids[1], unload on callback thread, and delete ids[1].ogg on IO executor.
            harness.backend.play(200, ids[48], loop = false, left = 0.5f, right = 0.5f)
            harness.drainAll()

            assertTrue("Expected LRU sample to be unloaded", expectedEvictedSample in harness.pool.unloadedSamples)
            assertEquals("TestCallbackThread", harness.pool.unloadThreads[expectedEvictedSample])
            assertTrue("Expected MRU sample ids[0].ogg to remain", File(harness.dir, "${ids[0]}.ogg").isFile)
            assertFalse("Expected evicted sample ids[1].ogg to be deleted", File(harness.dir, "${ids[1]}.ogg").exists())

            // Verify conditional delete: pause IO deletes, trigger eviction of ids[2], re-play ids[2] before delete runs.
            val nextEvictedId = ids[2]
            assertTrue(File(harness.dir, "$nextEvictedId.ogg").isFile)
            val fiftyId = UUID.randomUUID()
            harness.seedSound(fiftyId, shortOgg)

            // Hold the IO executor right after staging fiftyId completes so the delete task queues behind our gate.
            val gate = CountDownLatch(1)
            val gateEntered = CountDownLatch(1)
            harness.backend.play(201, fiftyId, loop = false, left = 0.5f, right = 0.5f)
            // Block IO executor right after fiftyId's stage task so conditional delete waits on gate.
            harness.ioExecutor.execute {
                gateEntered.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))
            harness.waitForCallbackIdle()
            // Re-play nextEvictedId while delete is queued on IO executor; it will be in stagingSamples/channels.
            harness.backend.play(202, nextEvictedId, loop = true, left = 0.5f, right = 0.5f)
            gate.countDown()
            harness.drainAll()

            assertTrue(
                "Re-referenced sound file must not be deleted by stale eviction task",
                File(harness.dir, "$nextEvictedId.ogg").isFile,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun `falls back asynchronously to MediaPlayer on load error and play refusal even after trimMemory`() {
        val harness = TestHarness()
        try {
            // Case 1: SoundPool OnLoadCompleteListener error (status != 0) after trimMemory() evicted RAM bytes.
            val loadFailId = UUID.randomUUID()
            val shortOgg = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L)
            harness.seedSound(loadFailId, shortOgg)

            harness.backend.play(1, loadFailId, loop = false, left = 0.4f, right = 0.6f)
            harness.drainAll()

            val sampleId1 =
                harness.pool.loadedPaths
                    .single()
                    .sampleId
            assertTrue(File(harness.dir, "$loadFailId.ogg").isFile)

            // Evict RAM bytes from SoundFetcher before load failure fires.
            harness.sounds.trimMemory()
            assertEquals(null, harness.sounds.peek(loadFailId))

            harness.completeLoadOnCallbackThread(sampleId1, status = -1)
            harness.drainAll()

            assertEquals(1, harness.players.size)
            val mp1 = harness.players.first()
            assertEquals("TestCallbackThread", mp1.createdOnThread)
            assertEquals(File(harness.dir, "$loadFailId.ogg").absolutePath, mp1.dataSourcePath)
            assertTrue(mp1.prepareAsyncCalled)

            mp1.triggerPrepared()
            assertTrue(mp1.started)
            mp1.triggerCompletion()
            harness.drainAll()
            assertTrue(mp1.released)
            assertEquals("TestIoThread", mp1.releasedOnThread)
            assertEquals(listOf(1), harness.finishedChannels.toList())

            // Case 2: pool.play() returns 0 -> async fallback reusing existing .ogg after trimMemory().
            val playFailId = UUID.randomUUID()
            harness.seedSound(playFailId, shortOgg)
            harness.pool.nextPlayReturnZero = true

            harness.backend.play(2, playFailId, loop = true, left = 0.7f, right = 0.2f)
            harness.drainAll()
            val sampleId2 =
                harness.pool.loadedPaths
                    .last()
                    .sampleId
            harness.sounds.trimMemory()
            harness.completeLoadOnCallbackThread(sampleId2, status = 0)
            harness.drainAll()

            assertEquals(2, harness.players.size)
            val mp2 = harness.players[1]
            assertEquals(File(harness.dir, "$playFailId.ogg").absolutePath, mp2.dataSourcePath)
            assertTrue(mp2.isLoopingEnabled)
            mp2.triggerPrepared()
            assertTrue(mp2.started)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `enforces MAX_LONG_PLAYERS cap across staging and active long channels`() {
        val harness = TestHarness()
        try {
            // 10s long sound
            val longOgg = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
            val ids = (0 until 7).map { UUID.randomUUID() }
            ids.forEach { harness.seedSound(it, longOgg) }

            // Block IO executor so first 6 long channels remain in staging when 7th is requested.
            val ioGate = CountDownLatch(1)
            val ioEntered = CountDownLatch(1)
            harness.ioExecutor.execute {
                ioEntered.countDown()
                ioGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioEntered.await(5, TimeUnit.SECONDS))

            for (i in 0 until 7) {
                harness.backend.play(i + 1, ids[i], loop = true, left = 0.5f, right = 0.5f)
            }

            // Channel 7 must be immediately rejected because 6 slots are already reserved for staging.
            assertEquals(listOf(7), harness.finishedChannels.toList())

            ioGate.countDown()
            harness.drainAll()
            assertEquals(6, harness.players.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `stop and release cancel late playback and tear down MediaPlayer on IO executor`() {
        val harness = TestHarness()
        try {
            val longOgg = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
            val id1 = UUID.randomUUID()
            val id2 = UUID.randomUUID()
            harness.seedSound(id1, longOgg)
            harness.seedSound(id2, longOgg)

            // Cancel channel 1 while staging on IO executor.
            val ioGate = CountDownLatch(1)
            val ioEntered = CountDownLatch(1)
            harness.ioExecutor.execute {
                ioEntered.countDown()
                ioGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioEntered.await(5, TimeUnit.SECONDS))

            harness.backend.play(1, id1, loop = true, left = 0.5f, right = 0.5f)
            harness.backend.stop(1)
            ioGate.countDown()
            harness.drainAll()

            assertEquals("Stopped staging channel should never create a MediaPlayer", 0, harness.players.size)

            // Start channel 2, stop before onPrepared, and verify player is released on IO executor and never started.
            harness.backend.play(2, id2, loop = true, left = 0.5f, right = 0.5f)
            harness.drainAll()
            assertEquals(1, harness.players.size)
            val mp2 = harness.players.single()
            harness.backend.stop(2)
            harness.drainAll()
            assertTrue(mp2.released)
            assertEquals("TestIoThread", mp2.releasedOnThread)
            assertFalse(mp2.started)

            // Start channel 3 and call release() -> detaches MediaPlayer, releases on IO executor, releases pool & shuts down threads.
            harness.backend.play(3, id2, loop = true, left = 0.5f, right = 0.5f)
            harness.drainAll()
            val mp3 = harness.players.last()
            harness.backend.release()
            harness.awaitShutdown()

            assertTrue(mp3.released)
            assertEquals("TestIoThread", mp3.releasedOnThread)
            assertTrue(harness.pool.released)
            assertEquals("TestCallbackThread", harness.pool.releasedOnThread)
            assertTrue(harness.scheduler.shutdownCalled.get())
            assertTrue(harness.ioExecutor.isShutdown)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `play setVolume and stop do not block on slow IO or slow MediaPlayer teardown`() {
        val harness = TestHarness()
        try {
            val longOgg = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
            val id1 = UUID.randomUUID()
            val id2 = UUID.randomUUID()
            harness.seedSound(id1, longOgg)
            harness.seedSound(id2, longOgg)

            harness.backend.play(1, id1, loop = true, left = 0.5f, right = 0.5f)
            harness.drainAll()
            val mp1 = harness.players.single()

            // Make mp1's teardown block on a latch inside stopResetRelease().
            val teardownStarted = CountDownLatch(1)
            val allowTeardownFinish = CountDownLatch(1)
            mp1.onReleaseHook = {
                teardownStarted.countDown()
                allowTeardownFinish.await(5, TimeUnit.SECONDS)
            }

            // stop(1) should return immediately even though mp1 teardown blocks on IO executor.
            harness.backend.stop(1)
            assertTrue("Expected teardown to start on IO executor", teardownStarted.await(2, TimeUnit.SECONDS))

            // While IO executor is blocked in mp1 teardown, play(2), setVolume(2), and stop(2) must not block on lock.
            harness.backend.play(2, id2, loop = true, left = 0.3f, right = 0.4f)
            harness.backend.setVolume(2, 0.9f, 0.8f)
            harness.backend.stop(2)
            assertEquals(
                "Teardown latch must still be held after lock operations return",
                1L,
                allowTeardownFinish.count,
            )
            assertFalse("mp1 teardown must not have finished while latch is held", mp1.released)

            allowTeardownFinish.countDown()
            harness.drainAll()
            assertTrue(mp1.released)
        } finally {
            harness.close()
        }
    }

    // ---- Test doubles and helpers ----

    private class TestHarness {
        val dir: File = Files.createTempDirectory("android-sound-backend-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val soundPayloads = HashMap<UUID, ByteArray>()
        private val fakeHttp =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    val idStr = url.substringAfter("sound_id=").substringBefore('&')
                    val bytes = soundPayloads[UUID.fromString(idStr)]
                    return if (bytes != null) HttpResponse(200, bytes) else HttpResponse(404, ByteArray(0))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(405, ByteArray(0))
            }
        val sounds =
            SoundFetcher(
                http = fakeHttp,
                scope = scope,
                capability = { "https://example.invalid/asset" },
            )
        val pool = FakePoolHandle()
        val players = CopyOnWriteArrayList<FakePlayerHandle>()
        val scheduler = SingleThreadCallbackScheduler()
        val ioExecutor: ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "TestIoThread").apply { isDaemon = true }
            }
        val finishedChannels = CopyOnWriteArrayList<Int>()
        val backend =
            AndroidSoundBackend(
                dir = dir,
                sounds = sounds,
                poolFactory = { pool },
                playerFactory = { FakePlayerHandle().also { players += it } },
                callbackScheduler = scheduler,
                ioExecutor = ioExecutor,
                shutdownIoExecutorOnRelease = true,
            ).also { b ->
                b.onFinished = { ch -> finishedChannels += ch }
            }

        init {
            waitForCallbackIdle()
        }

        fun seedSound(
            id: UUID,
            bytes: ByteArray,
        ) {
            soundPayloads[id] = bytes
            sounds.request(id)
            assertNotNull("Expected SoundFetcher to cache $id", sounds.peek(id))
        }

        fun completeLoadOnCallbackThread(
            sampleId: Int,
            status: Int,
        ) {
            val done = CountDownLatch(1)
            scheduler.post {
                pool.fireLoadComplete(sampleId, status)
                done.countDown()
            }
            assertTrue(done.await(5, TimeUnit.SECONDS))
        }

        fun waitForIoIdle() {
            if (ioExecutor.isShutdown) return
            val latch = CountDownLatch(1)
            ioExecutor.execute { latch.countDown() }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
        }

        fun waitForCallbackIdle() {
            scheduler.waitForIdle()
        }

        fun drainAll() {
            repeat(3) {
                waitForIoIdle()
                waitForCallbackIdle()
            }
        }

        fun awaitShutdown() {
            assertTrue(ioExecutor.awaitTermination(5, TimeUnit.SECONDS))
            scheduler.awaitTermination()
        }

        fun close() {
            backend.release()
            val _ = runCatching { awaitShutdown() }
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    private data class LoadCall(
        val path: String,
        val sampleId: Int,
        val threadName: String,
    )

    private data class PlayCall(
        val sampleId: Int,
        val left: Float,
        val right: Float,
        val loop: Boolean,
    )

    private class FakePoolHandle : AndroidSoundBackend.PoolHandle {
        private val nextSampleId = AtomicInteger(1)
        private val nextStreamId = AtomicInteger(100)
        private val listener = AtomicReference<((Int, Int) -> Unit)?>(null)
        val loadedPaths = CopyOnWriteArrayList<LoadCall>()
        val unloadedSamples = CopyOnWriteArrayList<Int>()
        val unloadThreads = HashMap<Int, String>()
        val playedCalls = CopyOnWriteArrayList<PlayCall>()

        @Volatile var nextPlayReturnZero = false

        @Volatile var released = false

        @Volatile var releasedOnThread: String? = null

        override fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit) {
            this.listener.set(listener)
        }

        override fun load(path: String): Int {
            val id = nextSampleId.getAndIncrement()
            loadedPaths += LoadCall(path, id, Thread.currentThread().name)
            return id
        }

        override fun unload(sampleId: Int) {
            unloadedSamples += sampleId
            synchronized(unloadThreads) {
                unloadThreads[sampleId] = Thread.currentThread().name
            }
        }

        override fun play(
            sampleId: Int,
            left: Float,
            right: Float,
            loop: Boolean,
        ): Int {
            playedCalls += PlayCall(sampleId, left, right, loop)
            if (nextPlayReturnZero) {
                nextPlayReturnZero = false
                return 0
            }
            return nextStreamId.getAndIncrement()
        }

        override fun setVolume(
            streamId: Int,
            left: Float,
            right: Float,
        ) = Unit

        override fun stop(streamId: Int) = Unit

        override fun release() {
            released = true
            releasedOnThread = Thread.currentThread().name
        }

        fun fireLoadComplete(
            sampleId: Int,
            status: Int,
        ) {
            listener.get()?.invoke(sampleId, status)
        }
    }

    private class FakePlayerHandle : AndroidSoundBackend.PlayerHandle {
        val createdOnThread: String = Thread.currentThread().name

        @Volatile var dataSourcePath: String? = null

        @Volatile var isLoopingEnabled: Boolean = false

        @Volatile var prepareAsyncCalled: Boolean = false

        @Volatile var started: Boolean = false

        @Volatile var released: Boolean = false

        @Volatile var releasedOnThread: String? = null

        @Volatile var onReleaseHook: (() -> Unit)? = null
        private var onPrepared: (() -> Unit)? = null
        private var onCompletion: (() -> Unit)? = null
        private var onError: ((Int, Int) -> Unit)? = null

        override fun setDataSource(path: String) {
            dataSourcePath = path
        }

        override fun setLooping(loop: Boolean) {
            isLoopingEnabled = loop
        }

        override fun setVolume(
            left: Float,
            right: Float,
        ) = Unit

        override fun setOnPreparedListener(listener: () -> Unit) {
            onPrepared = listener
        }

        override fun setOnCompletionListener(listener: () -> Unit) {
            onCompletion = listener
        }

        override fun setOnErrorListener(listener: (what: Int, extra: Int) -> Unit) {
            onError = listener
        }

        override fun prepareAsync() {
            prepareAsyncCalled = true
        }

        override fun start() {
            started = true
        }

        override fun stopResetRelease() {
            onReleaseHook?.invoke()
            released = true
            releasedOnThread = Thread.currentThread().name
        }

        fun triggerPrepared() {
            onPrepared?.invoke()
        }

        fun triggerCompletion() {
            onCompletion?.invoke()
        }
    }

    private class SingleThreadCallbackScheduler : AndroidSoundBackend.CallbackScheduler {
        private val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "TestCallbackThread").apply { isDaemon = true }
            }
        private val delayed = CopyOnWriteArrayList<Runnable>()
        val shutdownCalled = AtomicBoolean(false)

        override fun post(action: Runnable) {
            if (executor.isShutdown) return
            val _ = runCatching { executor.execute(action) }
        }

        override fun postDelayed(
            action: Runnable,
            delayMs: Long,
        ) {
            delayed += action
        }

        override fun removeCallbacks(action: Runnable) {
            delayed.remove(action)
        }

        override fun shutdown() {
            shutdownCalled.set(true)
            executor.shutdown()
        }

        fun delayedCount(): Int = delayed.size

        fun runAllDelayed() {
            val snapshot = delayed.toList()
            delayed.clear()
            for (r in snapshot) {
                val latch = CountDownLatch(1)
                post {
                    r.run()
                    latch.countDown()
                }
                assertTrue(latch.await(5, TimeUnit.SECONDS))
            }
        }

        fun waitForIdle() {
            if (executor.isShutdown) return
            val latch = CountDownLatch(1)
            executor.execute { latch.countDown() }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
        }

        fun awaitTermination() {
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    private fun fakeOggVorbis(
        sampleRate: Int,
        channels: Int,
        totalSamples: Long,
    ): ByteArray {
        // Minimal valid single-page Ogg Vorbis identification header parsed by OggInfo.parse().
        val packetSize = 30
        val bytes = ByteArray(27 + 1 + packetSize)
        bytes[0] = 'O'.code.toByte()
        bytes[1] = 'g'.code.toByte()
        bytes[2] = 'g'.code.toByte()
        bytes[3] = 'S'.code.toByte()
        // Granule position (little-endian 64-bit at offset 6)
        for (i in 0 until 8) {
            bytes[6 + i] = ((totalSamples ushr (i * 8)) and 0xFFL).toByte()
        }
        // Page segments = 1, segment length = 30
        bytes[26] = 1
        bytes[27] = packetSize.toByte()
        // Vorbis identification header at offset 28
        val body = 28
        bytes[body] = 1
        "vorbis".toByteArray(Charsets.ISO_8859_1).copyInto(bytes, body + 1)
        bytes[body + 11] = channels.toByte()
        for (i in 0 until 4) {
            bytes[body + 12 + i] = ((sampleRate ushr (i * 8)) and 0xFF).toByte()
        }
        return bytes
    }
}
