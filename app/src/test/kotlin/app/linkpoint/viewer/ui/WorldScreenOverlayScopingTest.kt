package app.linkpoint.viewer.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.viewer.world.WorldStats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class WorldScreenOverlayScopingTest {
    private object EmptyApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun insertBottomUp(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun remove(
            index: Int,
            count: Int,
        ) = Unit

        override fun move(
            from: Int,
            to: Int,
            count: Int,
        ) = Unit

        override fun onClear() = Unit
    }

    private object ImmediateFrameClock : MonotonicFrameClock {
        private var frameTimeNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            frameTimeNanos += 16_000_000L
            return onFrame(frameTimeNanos)
        }
    }

    @Composable
    private fun ScopedMinimapGuardHarness(
        miniMapState: MiniMapState,
        nearbyFlow: StateFlow<List<NearbyAvatar>>,
        onChildComposed: (Int) -> Unit,
    ) {
        if (!miniMapState.visible) return
        val nearbyAvatars by nearbyFlow.collectAsState()
        onChildComposed(nearbyAvatars.size)
    }

    private fun readWorldScreenSource(): String {
        val file =
            listOf(
                File("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt"),
                File("app/src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt"),
            ).first { it.exists() }
        return file.readText()
    }

    @Test
    fun hiddenOverlaysDoNotRecomposeRootScopeOnNearbyOrTelemetryEmissions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        val nearbyFlow = MutableStateFlow<List<NearbyAvatar>>(emptyList())
        val preloadTelemetryFlow = MutableStateFlow(PredictivePreloadTelemetry())
        val latestWorldStatsFlow = MutableStateFlow(WorldStats())

        var miniMapState by mutableStateOf(MiniMapState(visible = false))
        var perfMonitorEnabled by mutableStateOf(false)
        var showRenderStats by mutableStateOf(false)

        var rootRecompositions = 0
        var minimapChildRecompositions = 0
        var lastMinimapAvatarCount = -1

        fun TestScope.flushCompose() {
            Snapshot.sendApplyNotifications()
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            advanceUntilIdle()
        }

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                rootRecompositions++
                WorldStatsAndPerformanceOverlay(
                    perfMonitorEnabled = perfMonitorEnabled,
                    showRenderStats = showRenderStats,
                    latestWorldStatsFlow = latestWorldStatsFlow,
                    preloadTelemetryFlow = preloadTelemetryFlow,
                    vramBudgetMb = 256,
                    developerMode = false,
                    onDisablePerfMonitor = { perfMonitorEnabled = false },
                )
                ScopedMinimapGuardHarness(
                    miniMapState = miniMapState,
                    nearbyFlow = nearbyFlow,
                    onChildComposed = { count ->
                        minimapChildRecompositions++
                        lastMinimapAvatarCount = count
                    },
                )
            }
            flushCompose()

            assertEquals("Initial composition must run root once", 1, rootRecompositions)
            assertEquals("Hidden minimap child must not collect or render", 0, minimapChildRecompositions)
            assertEquals("Hidden minimap must not subscribe to nearbyFlow", 0, nearbyFlow.subscriptionCount.value)
            assertEquals(
                "Hidden perf monitor must not subscribe to preloadTelemetryFlow",
                0,
                preloadTelemetryFlow.subscriptionCount.value,
            )
            assertEquals(
                "Hidden stats overlays must not subscribe to latestWorldStatsFlow",
                0,
                latestWorldStatsFlow.subscriptionCount.value,
            )

            // Emit multiple CoarseLocationUpdate nearby lists, preload telemetry updates, and world stats updates.
            repeat(5) { idx ->
                nearbyFlow.value =
                    listOf(
                        NearbyAvatar(
                            id = UUID(0L, idx.toLong() + 1L),
                            name = "Resident $idx",
                            x = 128 + idx,
                            y = 128,
                            z = 25,
                            distance = 5.0 + idx,
                        ),
                    )
                preloadTelemetryFlow.value =
                    PredictivePreloadTelemetry(
                        enabled = true,
                        outerZoneObjects = idx + 1,
                        queuedThisPass = idx,
                        totalMipsQueued = idx.toLong(),
                        lastPassTimestampMs = 1_000L + idx * 120L,
                    )
                latestWorldStatsFlow.value = WorldStats(fps = 60 - idx, drawn = 100 + idx)
                flushCompose()
            }

            assertEquals(
                "Root scope must not recompose when nearby, telemetry, or stats emit while overlays are hidden",
                1,
                rootRecompositions,
            )
            assertEquals(0, minimapChildRecompositions)

            // Showing the minimap should subscribe only in the child scope; subsequent nearby emissions must not recompose root.
            miniMapState = MiniMapState(visible = true)
            flushCompose()
            val rootCountAfterToggle = rootRecompositions
            assertEquals(1, minimapChildRecompositions)
            assertEquals(1, lastMinimapAvatarCount)
            assertEquals(1, nearbyFlow.subscriptionCount.value)

            nearbyFlow.value =
                listOf(
                    NearbyAvatar(
                        id = UUID(0L, 100L),
                        name = "Resident A",
                        x = 130,
                        y = 128,
                        z = 25,
                        distance = 2.0,
                    ),
                    NearbyAvatar(
                        id = UUID(0L, 101L),
                        name = "Resident B",
                        x = 135,
                        y = 128,
                        z = 25,
                        distance = 7.0,
                    ),
                )
            flushCompose()

            assertEquals(
                "Emitting to nearbyFlow while minimap is visible must not recompose the root scope",
                rootCountAfterToggle,
                rootRecompositions,
            )
            assertEquals(2, minimapChildRecompositions)
            assertEquals(2, lastMinimapAvatarCount)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun worldScreenRootDoesNotCollectOverlayFlowsAndGatesStatsPolling() {
        val src = readWorldScreenSource()
        val overlayHelpersStart = src.indexOf("internal fun WorldStatsAndPerformanceOverlay(")
        assertTrue("WorldStatsAndPerformanceOverlay must exist in WorldScreen.kt", overlayHelpersStart >= 0)
        val rootBody = src.substring(0, overlayHelpersStart)

        assertFalse(
            "WorldScreen root must not collect host.session.nearby",
            rootBody.contains("host.session.nearby.collectAsState()"),
        )
        assertFalse(
            "WorldScreen root must not collect host.predictivePreloadTelemetry",
            rootBody.contains("host.predictivePreloadTelemetry.collectAsState()"),
        )
        assertFalse(
            "WorldScreen root must not collect host.latestWorldStats",
            rootBody.contains("host.latestWorldStats.collectAsState()"),
        )
        assertFalse(
            "WorldScreen root must not keep renderer.stats in a root MutableState",
            rootBody.contains("var stats by remember { mutableStateOf(renderer.stats) }"),
        )
        assertTrue(
            "WorldScreen must delegate stats/perf overlays to WorldStatsAndPerformanceOverlay",
            rootBody.contains("WorldStatsAndPerformanceOverlay("),
        )
        assertTrue(
            "WorldScreen 96ms polling loop must gate host.updateLatestWorldStats on active consumers",
            rootBody.contains("val hasActiveStatsConsumer =") &&
                rootBody.contains("if (hasActiveStatsConsumer)") &&
                rootBody.contains("host.updateLatestWorldStats(renderer.stats)"),
        )

        val hudStart = src.indexOf("private fun BoxScope.WorldMinimapHud(")
        val hudEnd = src.indexOf("private fun WorldAutopilotTopBanner(")
        assertTrue("WorldMinimapHud must precede WorldAutopilotTopBanner", hudStart in 0 until hudEnd)
        val hudBody = src.substring(hudStart, hudEnd)
        val guardIdx = hudBody.indexOf("if (!showMinimap || !miniMapState.visible || !rlvaCanShowMinimap) return")
        val nearbyIdx = hudBody.indexOf("val nearbyAvatars by host.session.nearby.collectAsState()")
        assertTrue("WorldMinimapHud must keep visibility guard", guardIdx >= 0)
        assertTrue(
            "WorldMinimapHud must collect host.session.nearby strictly after the visibility guard",
            nearbyIdx > guardIdx,
        )

        val statsOverlayEnd = src.indexOf("private fun WorldScopedPerformanceMonitorOverlay(")
        assertTrue("WorldScopedPerformanceMonitorOverlay must exist in WorldScreen.kt", statsOverlayEnd > overlayHelpersStart)
        val statsOverlayBody = src.substring(overlayHelpersStart, statsOverlayEnd)
        val statsGuardIdx = statsOverlayBody.indexOf("if (!perfMonitorEnabled && !showRenderStats) return")
        val statsCollectIdx = statsOverlayBody.indexOf("val stats by latestWorldStatsFlow.collectAsState()")
        assertTrue(
            "WorldStatsAndPerformanceOverlay must collect latestWorldStatsFlow strictly after visibility guard",
            statsGuardIdx >= 0 && statsCollectIdx > statsGuardIdx,
        )

        val perfOverlayBody = src.substring(statsOverlayEnd, hudStart)
        assertTrue(
            "WorldScopedPerformanceMonitorOverlay must collect preloadTelemetryFlow inside the scoped child",
            perfOverlayBody.contains("val preloadTelemetry by preloadTelemetryFlow.collectAsState()"),
        )
    }
}
