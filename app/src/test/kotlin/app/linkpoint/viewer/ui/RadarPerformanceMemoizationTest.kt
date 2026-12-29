package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalDecorativeMotionAllowed
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class RadarPerformanceMemoizationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    @Test
    fun radarPlotDoesNotRecomposeDuringPulseAnimationFrames() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val targetId = UUID(0L, 9101L)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(
                NearbyAvatar(targetId, "Static Resident", x = 134, y = 132, z = 30, distance = 7.2),
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")

        var radarPlotCompositions = 0
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalDecorativeMotionAllowed provides true) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    Box(Modifier.width(420.dp).height(840.dp)) {
                        RadarScreenContent(
                            host = app.host,
                            onRadarPlotRecompose = { radarPlotCompositions++ },
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val baselineCompositions = radarPlotCompositions
        assertTrue("Expected initial radarPlot composition", baselineCompositions >= 1)

        // Advance 60 frames (~960ms) while pulse animation is running and scene data is static.
        for (frame in 0 until 60) {
            composeRule.mainClock.advanceTimeBy(16L)
        }
        composeRule.waitForIdle()
        assertEquals(
            "radarPlot must not recompose during pulse animation frames when scene data is static",
            baselineCompositions,
            radarPlotCompositions,
        )

        // Mutating nearby avatars still triggers radarPlot recomposition.
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(
                NearbyAvatar(targetId, "Static Resident", x = 136, y = 132, z = 30, distance = 8.9),
            ),
        )
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertTrue(
            "radarPlot should recompose when nearby avatar data changes",
            radarPlotCompositions > baselineCompositions,
        )
    }

    @Test
    fun elevationTagCacheReusesLayoutsAndCapsAtMaxEntries() {
        val cache = RadarElevationTagCache<String>(maxEntries = 4)
        var measureCalls = 0

        val first = cache.getOrPut(10) {
            measureCalls++
            "layout:+10m"
        }
        val second = cache.getOrPut(10) {
            measureCalls++
            "layout:+10m-duplicate"
        }
        assertSame(first, second)
        assertEquals(1, measureCalls)
        assertEquals(1, cache.size)

        val _ = cache.getOrPut(-5) {
            measureCalls++
            "layout:-5m"
        }
        val _ = cache.getOrPut(0) {
            measureCalls++
            "layout:0m"
        }
        val _ = cache.getOrPut(25) {
            measureCalls++
            "layout:+25m"
        }
        assertEquals(4, cache.size)
        assertEquals(4, measureCalls)

        // Adding a 5th distinct delta clears the cache to bound memory growth.
        val fifth = cache.getOrPut(40) {
            measureCalls++
            "layout:+40m"
        }
        assertEquals("layout:+40m", fifth)
        assertEquals(1, cache.size)
        assertEquals(5, measureCalls)
    }

    @Test
    fun elevationTagCacheResetsWhenStyleInputsChange() {
        var styleVersion by mutableIntStateOf(0)
        var latestCache: RadarElevationTagCache<String>? = null

        composeRule.setContent {
            val cache = remember(styleVersion) { RadarElevationTagCache<String>() }
            latestCache = cache
        }
        composeRule.waitForIdle()
        val initialCache = requireNotNull(latestCache)
        val _ = initialCache.getOrPut(12) { "+12m" }
        assertEquals(1, initialCache.size)

        styleVersion = 1
        composeRule.waitForIdle()
        val refreshedCache = requireNotNull(latestCache)
        assertEquals(0, refreshedCache.size)
    }

    @Test
    fun objectModeSceneTickSkipsUpdatesWhenSceneVersionIsUnchangedAndAdvancesOnMutation() {
        val scene = SceneStore()
        var isObjectMode by mutableStateOf(true)
        var observedTick = -1

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            observedTick = rememberRadarObjectSceneTick(
                isObjectMode = isObjectMode,
                scene = scene,
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertEquals(0, observedTick)

        // Advance 5 full 1-second poll cycles with no scene mutation: tick must remain 0.
        composeRule.mainClock.advanceTimeBy(5_500L)
        composeRule.waitForIdle()
        assertEquals(
            "objectTick must not advance when scene.version is unchanged",
            0,
            observedTick,
        )

        // Mutate scene (bumps scene.version) and advance 1 poll interval: tick increments once.
        scene.putForTest(
            SimObject(
                localId = 9001L,
                fullId = UUID(0L, 9001L),
                pcode = PCode.PRIM,
                position = Vec3(132f, 128f, 26f),
                text = "Moved Prim",
            ),
        )
        composeRule.mainClock.advanceTimeBy(1_100L)
        composeRule.waitForIdle()
        assertEquals(
            "objectTick should advance once after scene.version changes",
            1,
            observedTick,
        )

        // Another 5 seconds with no further scene changes: tick remains 1.
        composeRule.mainClock.advanceTimeBy(5_500L)
        composeRule.waitForIdle()
        assertEquals(1, observedTick)

        // Switching out of object mode stops polling even if scene mutates.
        isObjectMode = false
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        scene.putForTest(
            SimObject(
                localId = 9002L,
                fullId = UUID(0L, 9002L),
                pcode = PCode.PRIM,
                position = Vec3(140f, 128f, 26f),
                text = "Background Prim",
            ),
        )
        composeRule.mainClock.advanceTimeBy(3_000L)
        composeRule.waitForIdle()
        assertEquals(1, observedTick)
    }
}
