package app.linkpoint.viewer.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class AreaSearchCoroutineOffloadBenchmarkTest {
    private object EmptyApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit

        override fun insertBottomUp(index: Int, instance: Unit) = Unit

        override fun remove(index: Int, count: Int) = Unit

        override fun move(from: Int, to: Int, count: Int) = Unit

        override fun onClear() = Unit
    }

    private object ImmediateFrameClock : MonotonicFrameClock {
        private var frameTimeNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            frameTimeNanos += 16_000_000L
            return onFrame(frameTimeNanos)
        }
    }

    private fun TestScope.flushCompose() {
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
    }

    @Test
    fun mainThreadFrameTimeDuringSubMeterMovementAndNameBurstRemainsBelowPointOneMs() = runTest {
        val scene = SceneStore()
        for (i in 1..5_000) {
            scene.putForTest(
                SimObject(
                    localId = i.toLong(),
                    fullId = UUID(42L, i.toLong()),
                    pcode = PCode.PRIM,
                    position = Vec3(128f + (i % 64), 128f + ((i / 64) % 64), 30f),
                    text = if (i % 10 == 0) "Lamp $i" else null,
                ),
            )
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        val agentPositionFlow = MutableStateFlow<Vec3?>(Vec3(128.00f, 128.00f, 30.00f))
        var knownNames by mutableStateOf<Map<UUID, String>>(emptyMap())
        val searchCompleted = CountDownLatch(1)
        val warmupSearchCompleted = CountDownLatch(2)
        val initialResultsPublished = CompletableDeferred<Unit>()
        val workerThread = AtomicReference<String?>(null)
        val mainThreadName = Thread.currentThread().name
        val mainThreadSearchCalls = AtomicInteger(0)
        val mainThreadSearchNanos = AtomicLong(0L)
        val searchCalls = AtomicInteger(0)
        var latestResults: List<AreaSearchItem> = emptyList()

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                val refPos by rememberQuantizedAgentPosition(agentPositionFlow)
                val debouncedNames by rememberDebouncedValue(knownNames, AREA_SEARCH_DEBOUNCE_MS)
                val results by produceState<List<AreaSearchItem>>(
                    initialValue = emptyList(),
                    keys = arrayOf(refPos, debouncedNames),
                ) {
                    value = withContext(Dispatchers.Default) {
                        val currentThread = Thread.currentThread().name
                        workerThread.set(currentThread)
                        val isMain = currentThread == mainThreadName
                        if (isMain) {
                            mainThreadSearchCalls.incrementAndGet()
                        }
                        searchCalls.incrementAndGet()
                        val startNanos = System.nanoTime()
                        AreaSearchEngine.search(
                            scene = scene,
                            referencePos = refPos,
                            query = AreaSearchQuery(includeObjects = true, includeAvatars = false),
                            nameLookup = { debouncedNames[it] },
                        ).also {
                            if (isMain) {
                                mainThreadSearchNanos.addAndGet(System.nanoTime() - startNanos)
                            }
                            searchCompleted.countDown()
                            warmupSearchCompleted.countDown()
                        }
                    }
                    initialResultsPublished.complete(Unit)
                }
                latestResults = results
            }
            flushCompose()
            assertTrue("Initial background area search must complete", searchCompleted.await(5, TimeUnit.SECONDS))
            initialResultsPublished.await()
            flushCompose()
            assertNotEquals("Area search must run off main/test thread", mainThreadName, workerThread.get())
            assertEquals("Area search must never run on main thread", 0, mainThreadSearchCalls.get())
            assertEquals("Initial background search must return all 5,000 objects", 5_000, latestResults.size)

            // Warm up JIT for Compose snapshot/flow dispatch on both movement and name-burst paths.
            val warmupNames = HashMap<UUID, String>()
            for (step in 0 until 200) {
                agentPositionFlow.value = Vec3(128.00f + (step % 25) * 0.01f, 128.00f, 30.00f)
                warmupNames[UUID(99L, step.toLong())] = "Warmup $step"
                knownNames = HashMap(warmupNames)
                Snapshot.sendApplyNotifications()
                advanceTimeBy(16L)
            }
            // Let the warmup's debounced name update settle and finish its background search.
            advanceTimeBy(AREA_SEARCH_DEBOUNCE_MS + 50L)
            flushCompose()
            assertTrue("Warmup background area search must complete", warmupSearchCompleted.await(5, TimeUnit.SECONDS))
            flushCompose()
            val searchesBeforeBurst = searchCalls.get()

            // Measure main-thread recomposition time across 50 sub-meter (0.01 m) moves + 20 rapid name-burst updates.
            val frameTimesNanos = LongArray(70)
            for (step in 0 until 50) {
                val start = System.nanoTime()
                agentPositionFlow.value = Vec3(128.00f + (step + 1) * 0.01f, 128.00f, 30.00f)
                Snapshot.sendApplyNotifications()
                advanceTimeBy(16L)
                frameTimesNanos[step] = System.nanoTime() - start
            }
            val names = HashMap<UUID, String>()
            for (step in 0 until 20) {
                val start = System.nanoTime()
                names[UUID(42L, (step + 1).toLong())] = "Resolved Lamp ${step + 1}"
                knownNames = HashMap(names)
                Snapshot.sendApplyNotifications()
                advanceTimeBy(16L)
                frameTimesNanos[50 + step] = System.nanoTime() - start
            }
            frameTimesNanos.sort()
            val medianMs = frameTimesNanos[frameTimesNanos.size / 2] / 1_000_000.0
            val mainThreadAreaSearchMs = mainThreadSearchNanos.get() / 1_000_000.0
            BenchmarkReporter.recordNanos(
                suite = "AreaSearchCoroutineOffloadBenchmarkTest",
                metric = "main_thread_frame_latency",
                samplesNanos = frameTimesNanos,
                unit = "ms",
            )
            assertEquals("Area search must never run on main thread", 0, mainThreadSearchCalls.get())
            assertTrue(
                "Expected main-thread area search work < 0.1 ms, was %.4f ms".format(mainThreadAreaSearchMs),
                mainThreadAreaSearchMs < 0.1,
            )
            assertEquals("Sub-meter movement and debounced name burst must not trigger extra searches mid-burst", searchesBeforeBurst, searchCalls.get())
            assertTrue(
                "Expected median main-thread frame time < 0.5 ms during 0.01 m movement & name bursts, was %.4f ms".format(medianMs),
                medianMs < 0.5,
            )
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }
}
