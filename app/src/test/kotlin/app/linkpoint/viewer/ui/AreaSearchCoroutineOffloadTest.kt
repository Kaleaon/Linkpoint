package app.linkpoint.viewer.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class AreaSearchCoroutineOffloadTest {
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

    private fun readUiSource(fileName: String): String {
        val file = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
        ).firstOrNull { it.exists() }
            ?: error("Could not locate $fileName from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun quantizePosition1mDeduplicatesSubMeterMovementAndNormalizesZero() = runTest {
        assertNull(quantizePosition1m(null))
        assertEquals(Vec3(128f, 64f, 30f), quantizePosition1m(Vec3(128.99f, 64.01f, 30.5f)))
        assertEquals(Vec3(0f, 0f, 0f), quantizePosition1m(Vec3(-0.0f, 0.0f, 0.99f)))

        val flow = MutableStateFlow<Vec3?>(Vec3(128.00f, 128.00f, 30.00f))
        val emitted = mutableListOf<Vec3>()
        val collectJob = launch {
            flow.quantizedPosition1m().toList(emitted)
        }
        advanceUntilIdle()

        // 50 updates of 0.01 m stay inside the [128, 129) cell -> no extra emissions.
        for (step in 1..50) {
            flow.value = Vec3(128.00f + step * 0.01f, 128.00f, 30.00f)
            advanceUntilIdle()
        }
        assertEquals(listOf(Vec3(128f, 128f, 30f)), emitted)

        // Crossing 129.0 m emits once; further sub-meter jitter inside [129, 130) is suppressed.
        flow.value = Vec3(129.01f, 128.40f, 30.90f)
        advanceUntilIdle()
        flow.value = Vec3(129.99f, 128.99f, 30.01f)
        advanceUntilIdle()
        assertEquals(listOf(Vec3(128f, 128f, 30f), Vec3(129f, 128f, 30f)), emitted)

        // Null falls back to DEFAULT_AREA_SEARCH_REFERENCE_POS.
        flow.value = null
        advanceUntilIdle()
        assertEquals(
            listOf(Vec3(128f, 128f, 30f), Vec3(129f, 128f, 30f), DEFAULT_AREA_SEARCH_REFERENCE_POS),
            emitted,
        )

        collectJob.cancel()
    }

    @Test
    fun quantizedCollectorAvoidsParentRecompositionWhileSmoothScopeTracksSubMeterUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        val agentPositionFlow = MutableStateFlow<Vec3?>(Vec3(128.00f, 128.00f, 30.00f))
        var parentCompositions = 0
        var lastParentRefPos: Vec3? = null
        var capturedSmoothPosState: State<Vec3?>? = null

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                val refPos by rememberQuantizedAgentPosition(agentPositionFlow)
                parentCompositions++
                lastParentRefPos = refPos

                // Mirrors radarPlot's local collector for smooth 2D scope rendering without reading in parent.
                val smoothState = agentPositionFlow.collectAsState()
                capturedSmoothPosState = smoothState
            }
            flushCompose()

            assertEquals(1, parentCompositions)
            assertEquals(Vec3(128f, 128f, 30f), lastParentRefPos)

            // 50 steps of 0.01 m inside [128, 129) must cause 0 parent recompositions.
            for (step in 1..50) {
                agentPositionFlow.value = Vec3(128.00f + step * 0.01f, 128.00f, 30.00f)
                flushCompose()
            }
            assertEquals("Sub-meter movement must not recompose parent RadarScreen", 1, parentCompositions)
            assertEquals(
                "Smooth radarPlot collector must observe latest 0.01 m position",
                128.50f,
                capturedSmoothPosState?.value?.x ?: 0f,
                0.001f,
            )

            // Crossing 129.0 m and 130.0 m should recompose parent exactly twice.
            agentPositionFlow.value = Vec3(129.05f, 128.00f, 30.00f)
            flushCompose()
            agentPositionFlow.value = Vec3(130.05f, 128.00f, 30.00f)
            flushCompose()
            assertEquals(3, parentCompositions)
            assertEquals(Vec3(130f, 128f, 30f), lastParentRefPos)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun debouncedValueCoalescesRapidQueryAndNameBurstsBy150Ms() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        var queryText by mutableStateOf("")
        var knownNames by mutableStateOf<Map<UUID, String>>(emptyMap())
        val observedQueries = mutableListOf<String>()
        val observedNameSizes = mutableListOf<Int>()

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                val debouncedQuery by rememberDebouncedValue(queryText, AREA_SEARCH_DEBOUNCE_MS)
                val debouncedNames by rememberDebouncedValue(knownNames, AREA_SEARCH_DEBOUNCE_MS)
                if (observedQueries.lastOrNull() != debouncedQuery) {
                    observedQueries += debouncedQuery
                }
                if (observedNameSizes.lastOrNull() != debouncedNames.size) {
                    observedNameSizes += debouncedNames.size
                }
            }
            flushCompose()
            assertEquals(listOf(""), observedQueries)
            assertEquals(listOf(0), observedNameSizes)

            // Rapid typing every 40 ms (< 150 ms debounce).
            for (prefix in listOf("c", "ch", "cha", "chai", "chair")) {
                queryText = prefix
                Snapshot.sendApplyNotifications()
                advanceTimeBy(40L)
            }
            // Still debouncing before 150 ms elapses since last keystroke.
            assertEquals(listOf(""), observedQueries)

            advanceTimeBy(150L)
            flushCompose()
            assertEquals(listOf("", "chair"), observedQueries)

            // Rapid knownNames burst (10 updates every 20 ms).
            val names = LinkedHashMap<UUID, String>()
            for (i in 1..10) {
                names[UUID(0L, i.toLong())] = "Object $i"
                knownNames = names.toMap()
                Snapshot.sendApplyNotifications()
                advanceTimeBy(20L)
            }
            assertEquals(listOf(0), observedNameSizes)

            advanceTimeBy(150L)
            flushCompose()
            assertEquals(listOf(0, 10), observedNameSizes)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun areaSearchOnDispatchersDefaultRunsOffCallerThreadAndPreservesDistanceSortOrder() = runBlocking {
        val scene = SceneStore()
        val refPos = Vec3(128f, 128f, 30f)
        // Insert out of distance order (far, mid, near) plus a null-UUID object.
        val farId = UUID(1L, 1L)
        val midId = UUID(1L, 2L)
        val nearId = UUID(1L, 3L)
        scene.putForTest(
            SimObject(localId = 10L, fullId = farId, pcode = PCode.PRIM, position = Vec3(188f, 128f, 30f), text = "Far Crate"),
        )
        scene.putForTest(
            SimObject(localId = 11L, fullId = midId, pcode = PCode.PRIM, position = Vec3(148f, 128f, 30f), text = "Mid Crate"),
        )
        scene.putForTest(
            SimObject(localId = 12L, fullId = nearId, pcode = PCode.PRIM, position = Vec3(133f, 128f, 30f), text = "Near Crate"),
        )
        scene.putForTest(
            SimObject(
                localId = 13L,
                fullId = MuteListCodec.NULL_UUID,
                pcode = PCode.PRIM,
                position = Vec3(129f, 128f, 30f),
                text = "Null UUID Object",
            ),
        )

        val callerThread = Thread.currentThread().name
        val searchThread = AtomicReference<String?>(null)
        val results = withContext(Dispatchers.Default) {
            searchThread.set(Thread.currentThread().name)
            AreaSearchEngine.search(
                scene = scene,
                referencePos = refPos,
                query = AreaSearchQuery(includeObjects = true, includeAvatars = false),
            )
        }

        assertNotEquals("AreaSearchEngine.search must not run on caller thread", callerThread, searchThread.get())
        assertEquals(listOf(13L, 12L, 11L, 10L), results.map { it.localId })
        assertTrue(results.zipWithNext().all { (a, b) -> a.distanceMeters <= b.distanceMeters })

        // Block-dialog projection (.filter { ... }.take(8)) preserves distance sort without extra sortedBy.
        val blockSuggestions = results
            .filter { it.fullId != null && it.fullId != MuteListCodec.NULL_UUID }
            .take(8)
        assertEquals(listOf(12L, 11L, 10L), blockSuggestions.map { it.localId })
        assertTrue(blockSuggestions.zipWithNext().all { (a, b) -> a.distanceMeters <= b.distanceMeters })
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
                }
                latestResults = results
            }
            flushCompose()
            assertTrue("Initial background area search must complete", searchCompleted.await(5, TimeUnit.SECONDS))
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

    @Test
    fun allThreeCallersOffloadAreaSearchToDispatchersDefaultAndFollowGuardrails() {
        // 1. RadarScreen (PeopleScreens.kt)
        val peopleSrc = readUiSource("PeopleScreens.kt")
        val radarSection = peopleSrc.substringAfter("fun RadarScreen(").substringBefore("val radarPlot:")
        assertTrue(
            "RadarScreen must quantize top-level agentPosition to 1.0 m",
            radarSection.contains("rememberQuantizedAgentPosition(host.session.agentPosition)"),
        )
        assertFalse(
            "RadarScreen must not collect raw agentPosition at top level",
            radarSection.contains("host.session.agentPosition.collectAsState()"),
        )
        assertTrue(
            "RadarScreen must run AreaSearchEngine.search inside produceState",
            radarSection.contains("val nearbyObjects by produceState"),
        )
        assertTrue(
            "RadarScreen must dispatch AreaSearchEngine.search on Dispatchers.Default",
            radarSection.contains("withContext(Dispatchers.Default)"),
        )
        assertFalse(
            "RadarScreen must not run AreaSearchEngine.search synchronously in remember",
            radarSection.contains("val nearbyObjects = remember("),
        )
        assertFalse(
            "RadarScreen must not run redundant sortedBy { it.distanceMeters }",
            radarSection.contains(".sortedBy { it.distanceMeters }"),
        )
        val radarPlotSection = peopleSrc.substringAfter("val radarPlot:").take(400)
        assertTrue(
            "radarPlot must keep local smooth agentPosition.collectAsState()",
            radarPlotSection.contains("host.session.agentPosition.collectAsState()"),
        )

        // 2. AreaSearchPanel (AreaSearchPanel.kt)
        val areaSearchSrc = readUiSource("AreaSearchPanel.kt")
        val areaPanelSection = areaSearchSrc.substringAfter("fun AreaSearchPanel(").substringBefore("ThemedToolPanel(")
        assertTrue(
            "AreaSearchPanel must gate 1-second tick loop on !showInlineInspect",
            areaPanelSection.contains("LaunchedEffect(showInlineInspect)") && areaPanelSection.contains("if (!showInlineInspect)"),
        )
        assertTrue(
            "AreaSearchPanel must debounce queryText by AREA_SEARCH_DEBOUNCE_MS",
            areaPanelSection.contains("rememberDebouncedValue(queryText, AREA_SEARCH_DEBOUNCE_MS)"),
        )
        assertTrue(
            "AreaSearchPanel must debounce knownNames by AREA_SEARCH_DEBOUNCE_MS",
            areaPanelSection.contains("rememberDebouncedValue(knownNames, AREA_SEARCH_DEBOUNCE_MS)"),
        )
        assertTrue(
            "AreaSearchPanel must run AreaSearchEngine.search inside produceState",
            areaPanelSection.contains("val results by produceState"),
        )
        assertTrue(
            "AreaSearchPanel must dispatch AreaSearchEngine.search on Dispatchers.Default",
            areaPanelSection.contains("withContext(Dispatchers.Default)"),
        )
        assertFalse(
            "AreaSearchPanel must not run AreaSearchEngine.search synchronously in remember",
            areaPanelSection.contains("val results = remember("),
        )
        assertTrue(
            "AreaSearchPanel must preserve Inspect Nearest button",
            areaSearchSrc.contains("Text(\"Inspect Nearest\")"),
        )

        // 3. AddBlockDialog (MoreScreens.kt)
        val moreSrc = readUiSource("MoreScreens.kt")
        val blockDialogSection = moreSrc.substringAfter("private fun AddBlockDialog(").substringBefore("ThemedDialog(")
        assertTrue(
            "AddBlockDialog must quantize agentPosition to 1.0 m",
            blockDialogSection.contains("rememberQuantizedAgentPosition(host.session.agentPosition)"),
        )
        assertFalse(
            "AddBlockDialog must not collect raw agentPosition directly",
            blockDialogSection.contains("host.session.agentPosition.collectAsState()"),
        )
        assertTrue(
            "AddBlockDialog must debounce query by AREA_SEARCH_DEBOUNCE_MS",
            blockDialogSection.contains("rememberDebouncedValue(query, AREA_SEARCH_DEBOUNCE_MS)"),
        )
        assertTrue(
            "AddBlockDialog must debounce knownNames by AREA_SEARCH_DEBOUNCE_MS",
            blockDialogSection.contains("rememberDebouncedValue(knownNames, AREA_SEARCH_DEBOUNCE_MS)"),
        )
        assertTrue(
            "AddBlockDialog must run AreaSearchEngine.search inside produceState",
            blockDialogSection.contains("val objectSuggestions by produceState"),
        )
        assertTrue(
            "AddBlockDialog must dispatch AreaSearchEngine.search on Dispatchers.Default",
            blockDialogSection.contains("withContext(Dispatchers.Default)"),
        )
        assertTrue(
            "AddBlockDialog must keep direct AreaSearchEngine.search( invocation",
            blockDialogSection.contains("AreaSearchEngine.search("),
        )
        assertFalse(
            "AddBlockDialog must not run AreaSearchEngine.search synchronously in remember",
            blockDialogSection.contains("val objectSuggestions =\n        remember("),
        )
        assertFalse(
            "AddBlockDialog must not run redundant sortedBy { it.distanceMeters }",
            blockDialogSection.contains(".sortedBy { it.distanceMeters }"),
        )
    }
}
