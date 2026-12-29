package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.PurgeResult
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
import java.util.concurrent.Future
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
                assertFalse(
                    "Line ${idx + 1} calls pauseAndFlush() while holding synchronized(lock): $rawLine",
                    code.contains(".pauseAndFlush()"),
                )
                assertFalse(
                    "Line ${idx + 1} calls stopAllVoices() while holding synchronized(lock): $rawLine",
                    code.contains(".stopAllVoices()"),
                )
                assertFalse(
                    "Line ${idx + 1} calls headTracker/tracker stop() while holding synchronized(lock): $rawLine",
                    code.contains("tracker.stop()") || code.contains("headTracker?.stop()"),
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

    @Test
    fun `sound_stage enforces LRU byte cap across MediaPlayer paths and protects active channels`() {
        // Each padded long Ogg payload is 180 bytes; cap at 400 bytes allows 2 files, not 3.
        val harness = TestHarness(maxStagedBytes = 400L)
        val newGridDir = Files.createTempDirectory("android-sound-backend-next-grid").toFile()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            val s3 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))
            harness.seedSound(s3, longOggBytes(3))

            // Play and stop s1 so it is staged on disk but inactive.
            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            val file1 = File(harness.dir, "$s1.ogg")
            assertTrue("s1.ogg must be staged", file1.isFile)
            harness.backend.stop(channel = 1)
            harness.drainAll()

            // Play s2 and keep channel 2 active.
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = true)
            harness.drainAll()
            val file2 = File(harness.dir, "$s2.ogg")
            assertTrue("s2.ogg must be staged", file2.isFile)
            assertEquals(360L, harness.backend.stagedBytesUsed())

            // Play s3: total would be 540B > 400B -> oldest inactive (s1) must be evicted, active s2 kept.
            harness.backend.play(channel = 3, soundId = s3, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            val file3 = File(harness.dir, "$s3.ogg")
            assertFalse("Oldest inactive staged sound s1.ogg must be evicted", file1.exists())
            assertTrue("Active channel sound s2.ogg must never be evicted", file2.isFile)
            assertTrue("Newly staged sound s3.ogg must exist", file3.isFile)
            assertTrue(
                "stagedBytesUsed() (${harness.backend.stagedBytesUsed()}) must stay within 400B cap",
                harness.backend.stagedBytesUsed() <= 400L,
            )

            // Grid switch with clearOldDir = true must wipe old staged sounds.
            harness.backend.resetForGridSwitch(newDir = newGridDir, clearOldDir = true)
            harness.drainAll()
            assertFalse("Old grid s2.ogg must be cleared on grid switch", file2.exists())
            assertFalse("Old grid s3.ogg must be cleared on grid switch", file3.exists())
            assertEquals(0L, harness.backend.stagedBytesUsed())
        } finally {
            harness.close()
            newGridDir.deleteRecursively()
        }
    }

    @Test
    fun `resetForGridSwitch with clearOldDir false preserves previous grid staged files`() {
        val harness = TestHarness()
        val gridBDir = Files.createTempDirectory("android-sound-backend-grid-b").toFile()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = true)
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 2)
            harness.drainAll()

            val file1 = File(harness.dir, "$s1.ogg")
            val file2 = File(harness.dir, "$s2.ogg")
            assertTrue(file1.isFile)
            assertTrue(file2.isFile)
            assertEquals(360L, harness.backend.stagedBytesUsed())

            // Switch to grid B without clearing old dir: active playback stops, old files stay on disk.
            harness.backend.resetForGridSwitch(newDir = gridBDir, clearOldDir = false)
            harness.drainAll()
            assertTrue("Active MediaPlayer must be released on grid switch", harness.players.all { it.released })
            assertTrue("Grid A s1.ogg must be preserved across grid switch", file1.isFile)
            assertTrue("Grid A s2.ogg must be preserved across grid switch", file2.isFile)
            assertEquals(0L, harness.backend.stagedBytesUsed())

            // Switch back to grid A: preserved staged files are immediately accounted for.
            harness.backend.resetForGridSwitch(newDir = harness.dir, clearOldDir = false)
            harness.drainAll()
            assertEquals(360L, harness.backend.stagedBytesUsed())
        } finally {
            harness.close()
            gridBDir.deleteRecursively()
        }
    }

    @Test
    fun `rapid switch back aborts queued clearOldDir task and preserves staged sounds`() {
        val harness = TestHarness()
        val gridBDir = Files.createTempDirectory("android-sound-backend-rapid-b").toFile()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.drainAll()
            val file1 = File(harness.dir, "$s1.ogg")
            assertTrue(file1.isFile)

            // Hold IO executor so the clearOldDir task queued by A -> B waits behind the gate.
            val ioGate = CountDownLatch(1)
            val ioEntered = CountDownLatch(1)
            harness.ioExecutor.execute {
                ioEntered.countDown()
                val _ = ioGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioEntered.await(5, TimeUnit.SECONDS))

            // Switch A -> B (with clearOldDir = true), then rapidly switch back B -> A and play s2.
            harness.backend.resetForGridSwitch(newDir = gridBDir, clearOldDir = true)
            harness.backend.resetForGridSwitch(newDir = harness.dir, clearOldDir = false)
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = true)

            ioGate.countDown()
            harness.drainAll()

            assertTrue("Stale clearOldDir task must not delete existing grid A file after switch-back", file1.isFile)
            assertTrue(
                "Stale clearOldDir task must not delete newly staged grid A file after switch-back",
                File(harness.dir, "$s2.ogg").isFile,
            )
        } finally {
            harness.close()
            gridBDir.deleteRecursively()
        }
    }

    @Test
    fun `clearStagedSounds preserves sounds newly played or staged before queued clear runs`() {
        val harness = TestHarness()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.backend.stop(channel = 2)
            harness.drainAll()

            val file1 = File(harness.dir, "$s1.ogg")
            val file2 = File(harness.dir, "$s2.ogg")
            assertTrue(file1.isFile)
            assertTrue(file2.isFile)

            // Hold IO executor so clearStagedSounds() queues behind the gate.
            val ioGate = CountDownLatch(1)
            val ioEntered = CountDownLatch(1)
            harness.ioExecutor.execute {
                ioEntered.countDown()
                val _ = ioGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioEntered.await(5, TimeUnit.SECONDS))

            harness.backend.clearStagedSounds(awaitCompletion = false)
            // Start playing s2 before the queued clear task executes on ioExecutor.
            harness.backend.play(channel = 3, soundId = s2, left = 0.8f, right = 0.8f, loop = true)

            ioGate.countDown()
            harness.drainAll()

            assertFalse("Inactive s1.ogg must be deleted by clearStagedSounds", file1.exists())
            assertTrue("Concurrently active s2.ogg must be preserved by clearStagedSounds", file2.isFile)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `reclaimStagedBytes defers while clearStagedSounds is pending and does not shield stale files`() {
        val harness = TestHarness()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            val s3 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))
            harness.seedSound(s3, longOggBytes(3))

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.backend.stop(channel = 2)
            harness.drainAll()

            val file1 = File(harness.dir, "$s1.ogg")
            val file2 = File(harness.dir, "$s2.ogg")
            assertTrue(file1.isFile)
            assertTrue(file2.isFile)

            // Hold IO executor so clearStagedSounds() remains pending while reclaimStagedBytes() runs off-executor.
            val ioGate = CountDownLatch(1)
            val ioEntered = CountDownLatch(1)
            harness.ioExecutor.execute {
                ioEntered.countDown()
                val _ = ioGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioEntered.await(5, TimeUnit.SECONDS))

            harness.backend.clearStagedSounds(awaitCompletion = false)

            // Concurrent reclaim must bail out without seeding pre-clear files back into stagedFiles.
            assertEquals(PurgeResult(0, 0L), harness.backend.reclaimStagedBytes(180L))

            ioGate.countDown()
            harness.drainAll()

            assertFalse("Pre-clear s1.ogg must be deleted by clearStagedSounds", file1.exists())
            assertFalse("Pre-clear s2.ogg must be deleted by clearStagedSounds", file2.exists())
            assertEquals(0L, harness.backend.stagedBytesUsed())

            // Once clear finishes, pendingClearGeneration is cleared and reclaimStagedBytes works normally.
            harness.backend.play(channel = 3, soundId = s3, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 3)
            harness.drainAll()

            val file3 = File(harness.dir, "$s3.ogg")
            assertTrue(file3.isFile)
            assertEquals(PurgeResult(filesRemoved = 1, bytesFreed = 180L), harness.backend.reclaimStagedBytes(180L))
            assertFalse("Newly staged s3.ogg must be reclaimable after clear completes", file3.exists())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `clearStagedSounds blocks until staged files are deleted and stagedBytesUsed is zero immediately and after grid switch`() {
        val harness = TestHarness()
        val gridBDir = Files.createTempDirectory("android-sound-backend-clear-switch-b").toFile()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            val s3 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))
            harness.seedSound(s3, longOggBytes(3))

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.backend.stop(channel = 2)
            harness.drainAll()

            val file1 = File(harness.dir, "$s1.ogg")
            val file2 = File(harness.dir, "$s2.ogg")
            assertTrue(file1.isFile)
            assertTrue(file2.isFile)
            assertEquals(360L, harness.backend.stagedBytesUsed())

            // Hold IO executor so default clearStagedSounds() blocks until the gate opens.
            val ioGate = CountDownLatch(1)
            val ioEntered = CountDownLatch(1)
            harness.ioExecutor.execute {
                ioEntered.countDown()
                val _ = ioGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioEntered.await(5, TimeUnit.SECONDS))

            val clearFinished = CountDownLatch(1)
            val clearThread = Thread {
                harness.backend.clearStagedSounds()
                clearFinished.countDown()
            }
            clearThread.start()

            assertFalse(
                "clearStagedSounds() must block while ioExecutor is still busy",
                clearFinished.await(150, TimeUnit.MILLISECONDS),
            )

            ioGate.countDown()
            assertTrue(
                "clearStagedSounds() must complete once ioExecutor finishes deletion",
                clearFinished.await(5, TimeUnit.SECONDS),
            )
            clearThread.join(5_000L)

            // Without calling drainAll(), files are already deleted and stagedBytesUsed() is zero.
            assertFalse("s1.ogg must already be deleted when clearStagedSounds returns", file1.exists())
            assertFalse("s2.ogg must already be deleted when clearStagedSounds returns", file2.exists())
            assertEquals(0L, harness.backend.stagedBytesUsed())

            // Re-stage s3, clear synchronously, and immediately switch cache directories.
            harness.backend.play(channel = 3, soundId = s3, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 3)
            harness.drainAll()
            val file3 = File(harness.dir, "$s3.ogg")
            assertTrue(file3.isFile)
            assertEquals(180L, harness.backend.stagedBytesUsed())

            harness.backend.clearStagedSounds()
            harness.backend.resetForGridSwitch(newDir = gridBDir, clearOldDir = false)

            assertFalse(
                "Follow-up switchCacheDirectory must not abort staged sound deletion or leave orphaned .ogg files",
                file3.exists(),
            )
            assertEquals(0L, harness.backend.stagedBytesUsed())

            harness.backend.resetForGridSwitch(newDir = harness.dir, clearOldDir = false)
            assertEquals(0L, harness.backend.stagedBytesUsed())
        } finally {
            harness.close()
            gridBDir.deleteRecursively()
        }
    }

    @Test
    fun `clearStagedSounds called on ioExecutor thread runs inline without self-deadlock`() {
        val harness = TestHarness()
        try {
            val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
            val payload = ByteArray(180) { idx -> if (idx < base.size) base[idx] else 7 }
            val s1 = UUID.randomUUID()
            harness.seedSound(s1, payload)

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.drainAll()

            val file1 = File(harness.dir, "$s1.ogg")
            assertTrue(file1.isFile)
            assertEquals(180L, harness.backend.stagedBytesUsed())

            val done = CountDownLatch(1)
            harness.ioExecutor.execute {
                harness.backend.clearStagedSounds()
                done.countDown()
            }
            assertTrue("clearStagedSounds() on ioExecutor must not self-deadlock", done.await(5, TimeUnit.SECONDS))
            assertFalse("s1.ogg must be deleted inline on ioExecutor", file1.exists())
            assertEquals(0L, harness.backend.stagedBytesUsed())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `clearStagedSounds handles InterruptedException and RejectedExecutionException without leaving pendingClearGeneration set`() {
        val harness = TestHarness()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.drainAll()

            // Hold IO executor so clearStagedSounds() blocks in future.get(), then interrupt caller.
            val ioGate = CountDownLatch(1)
            val ioEntered = CountDownLatch(1)
            harness.ioExecutor.execute {
                ioEntered.countDown()
                val _ = ioGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioEntered.await(5, TimeUnit.SECONDS))

            val interruptRestored = AtomicBoolean(false)
            val callerStarted = CountDownLatch(1)
            val callerFinished = CountDownLatch(1)
            val callerThread = Thread {
                callerStarted.countDown()
                harness.backend.clearStagedSounds()
                interruptRestored.set(Thread.currentThread().isInterrupted)
                callerFinished.countDown()
            }
            callerThread.start()
            assertTrue(callerStarted.await(5, TimeUnit.SECONDS))

            // Interrupt without sleeping: if the caller has not reached
            // future.get() yet, the pending interrupt makes get() throw
            // immediately; either way it must return promptly.
            callerThread.interrupt()
            assertTrue(
                "Interrupted clearStagedSounds() must return promptly",
                callerFinished.await(5, TimeUnit.SECONDS),
            )
            callerThread.join(5_000L)
            assertTrue("clearStagedSounds() must restore thread interrupt flag", interruptRestored.get())

            ioGate.countDown()
            harness.drainAll()

            // pendingClearGeneration must not be stuck: newly staged s2 must be reclaimable.
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 2)
            harness.drainAll()
            val file1 = File(harness.dir, "$s1.ogg")
            val file2 = File(harness.dir, "$s2.ogg")
            assertTrue(file1.isFile)
            assertTrue(file2.isFile)
            assertEquals(PurgeResult(filesRemoved = 2, bytesFreed = 360L), harness.backend.reclaimStagedBytes(360L))
            assertFalse(file1.exists())
            assertFalse(file2.exists())

            // After ioExecutor shutdown / release, clearStagedSounds() must handle RejectedExecutionException cleanly.
            harness.ioExecutor.shutdown()
            harness.backend.clearStagedSounds()
            harness.backend.release()
            harness.backend.clearStagedSounds()
        } finally {
            harness.close()
        }
    }

    @Test
    fun `clearStagedSounds interrupted while clear task is already running keeps pendingClearGeneration set until task finishes`() {
        val inFlightEntered = CountDownLatch(1)
        val inFlightGate = CountDownLatch(1)
        val pauseNextSubmit = AtomicBoolean(false)
        val delegate =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "TestInFlightIoThread").apply { isDaemon = true }
            }
        val gatedIoExecutor =
            object : ExecutorService by delegate {
                override fun submit(task: Runnable): Future<*> {
                    if (!pauseNextSubmit.compareAndSet(true, false)) {
                        return delegate.submit(task)
                    }
                    val started = AtomicBoolean(false)
                    val inner: Future<Any?> =
                        delegate.submit(
                            Runnable {
                                started.set(true)
                                inFlightEntered.countDown()
                                val _ = inFlightGate.await(5, TimeUnit.SECONDS)
                                task.run()
                            },
                            null,
                        )
                    return object : Future<Any?> by inner {
                        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = if (started.get()) false else inner.cancel(mayInterruptIfRunning)

                        override fun isCancelled(): Boolean = if (started.get()) false else inner.isCancelled
                    }
                }
            }
        val harness = TestHarness(ioExecutor = gatedIoExecutor)
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))

            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.drainAll()

            val file1 = File(harness.dir, "$s1.ogg")
            assertTrue(file1.isFile)

            pauseNextSubmit.set(true)
            val interruptRestored = AtomicBoolean(false)
            val callerFinished = CountDownLatch(1)
            val callerThread = Thread {
                harness.backend.clearStagedSounds()
                interruptRestored.set(Thread.currentThread().isInterrupted)
                callerFinished.countDown()
            }
            callerThread.start()

            assertTrue("Clear task must start executing on ioExecutor", inFlightEntered.await(5, TimeUnit.SECONDS))
            // No sleep needed: a pending interrupt makes future.get()
            // throw as soon as the caller reaches it.
            callerThread.interrupt()
            assertTrue("Interrupted clearStagedSounds() must return promptly", callerFinished.await(5, TimeUnit.SECONDS))
            callerThread.join(5_000L)
            assertTrue("clearStagedSounds() must restore thread interrupt flag", interruptRestored.get())

            // Task is still running (future.cancel(false) returned false), so pendingClearGeneration must stay set.
            assertEquals(PurgeResult(0, 0L), harness.backend.reclaimStagedBytes(180L))

            inFlightGate.countDown()
            harness.drainAll()
            assertFalse("In-flight clear task must finish deleting pre-clear file", file1.exists())

            // After the in-flight clear finishes, its finally block clears pendingClearGeneration so reclaim works again.
            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 2)
            harness.drainAll()
            val file2 = File(harness.dir, "$s2.ogg")
            assertTrue(file2.isFile)
            assertEquals(PurgeResult(filesRemoved = 1, bytesFreed = 180L), harness.backend.reclaimStagedBytes(180L))
            assertFalse(file2.exists())
        } finally {
            inFlightGate.countDown()
            harness.close()
        }
    }

    @Test
    fun `reclaimStagedBytes evicts oldest inactive sounds protects active channels and tracks delete failures`() {
        val harness = TestHarness(maxStagedBytes = 4096L)
        val coldGridDir = Files.createTempDirectory("android-sound-backend-cold-reclaim").toFile()
        try {
            fun longOggBytes(fill: Byte): ByteArray {
                val base = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L * 10L)
                return ByteArray(180) { idx -> if (idx < base.size) base[idx] else fill }
            }

            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            val s3 = UUID.randomUUID()
            harness.seedSound(s1, longOggBytes(1))
            harness.seedSound(s2, longOggBytes(2))
            harness.seedSound(s3, longOggBytes(3))

            // Stage s1 (oldest, inactive), s2 (middle, active), s3 (newest, inactive).
            harness.backend.play(channel = 1, soundId = s1, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 1)
            harness.drainAll()

            harness.backend.play(channel = 2, soundId = s2, left = 0.8f, right = 0.8f, loop = true)
            harness.drainAll()

            harness.backend.play(channel = 3, soundId = s3, left = 0.8f, right = 0.8f, loop = false)
            harness.drainAll()
            harness.backend.stop(channel = 3)
            harness.drainAll()

            val file1 = File(harness.dir, "$s1.ogg")
            val file2 = File(harness.dir, "$s2.ogg")
            val file3 = File(harness.dir, "$s3.ogg")
            assertEquals(540L, harness.backend.stagedBytesUsed())

            assertEquals(PurgeResult(0, 0L), harness.backend.reclaimStagedBytes(0L))

            // First reclaim of 180B must evict oldest inactive sound s1.
            val r1 = harness.backend.reclaimStagedBytes(180L)
            assertEquals(PurgeResult(filesRemoved = 1, bytesFreed = 180L), r1)
            assertFalse("Oldest inactive s1.ogg must be reclaimed first", file1.exists())
            assertTrue("Active s2.ogg must be protected", file2.isFile)
            assertTrue("Newer inactive s3.ogg must remain", file3.isFile)

            // Second reclaim of 180B must skip active s2 and evict s3.
            val r2 = harness.backend.reclaimStagedBytes(180L)
            assertEquals(PurgeResult(filesRemoved = 1, bytesFreed = 180L), r2)
            assertTrue("Active s2.ogg must still be protected", file2.isFile)
            assertFalse("Inactive s3.ogg must be reclaimed when s2 is active", file3.exists())

            // When only active s2 remains, reclaim returns PurgeResult(0, 0L).
            assertEquals(PurgeResult(0, 0L), harness.backend.reclaimStagedBytes(180L))
            assertTrue("Active s2.ogg must remain on disk", file2.isFile)

            // Stop s2 and verify failed File.delete() keeps tracking accurate and reports 0 freed.
            harness.backend.stop(channel = 2)
            harness.drainAll()
            val madeReadOnly = harness.dir.setWritable(false)
            try {
                if (madeReadOnly && !harness.dir.canWrite()) {
                    val failed = harness.backend.reclaimStagedBytes(180L)
                    assertEquals(PurgeResult(0, 0L), failed)
                    assertTrue("Un-deletable s2.ogg must still exist", file2.isFile)
                }
            } finally {
                val _ = harness.dir.setWritable(true)
            }
            val r3 = harness.backend.reclaimStagedBytes(180L)
            assertEquals(PurgeResult(filesRemoved = 1, bytesFreed = 180L), r3)
            assertFalse("s2.ogg must be reclaimed once directory is writable again", file2.exists())

            // Cold-directory seeding: switch to a directory with pre-existing .ogg files and reclaim oldest first.
            val oldId = UUID.randomUUID()
            val newerId = UUID.randomUUID()
            val oldFile = File(coldGridDir, "$oldId.ogg").apply {
                writeBytes(longOggBytes(4))
                val _ = setLastModified(10_000L)
            }
            val newerFile = File(coldGridDir, "$newerId.ogg").apply {
                writeBytes(longOggBytes(5))
                val _ = setLastModified(20_000L)
            }
            harness.backend.resetForGridSwitch(newDir = coldGridDir, clearOldDir = false)
            harness.drainAll()
            val coldReclaim = harness.backend.reclaimStagedBytes(100L)
            assertEquals(PurgeResult(filesRemoved = 1, bytesFreed = 180L), coldReclaim)
            assertFalse("Oldest pre-existing file must be reclaimed first on cold dir", oldFile.exists())
            assertTrue("Newer pre-existing file must survive", newerFile.isFile)
        } finally {
            val _ = harness.dir.setWritable(true)
            harness.close()
            coldGridDir.deleteRecursively()
        }
    }

    // ---- Test doubles and helpers ----

    private class TestHarness(
        maxStagedBytes: Long = AndroidSoundBackend.DEFAULT_MAX_STAGED_BYTES,
        val ioExecutor: ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "TestIoThread").apply { isDaemon = true }
            },
    ) {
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
                maxStagedBytes = maxStagedBytes,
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
