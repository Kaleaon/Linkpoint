package app.linkpoint.viewer

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.viewer.ui.NavDestination
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.DevicePowerState
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit and wiring contract tests for Android Picture-in-Picture (PiP) mode:
 * - PiP eligibility (logged in on [NavDestination.WORLD], setting enabled, device supported)
 * - Viewport render lifecycle preservation across `ON_PAUSE` while in PiP
 * - Foreground / `AgentPause` suppression while PiP is visible
 * - 30 FPS V-Sync cap and 0.65x render scale cap in PiP
 * - Manifest, `MainActivity`, `Root`, and `WorldScreen` wiring contracts
 */
class PictureInPictureModeTest {
    private val stubHttp = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(404, ByteArray(0))
    }

    private fun resolveAppFile(relative: String): File {
        val candidates = listOf(File(relative), File("app/$relative"), File("../app/$relative"))
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relative from ${File(".").absolutePath}")
    }

    @Test
    fun pipEligibilityRequiresLoggedInOnWorldTabAndOptInSetting() {
        assertTrue(
            PictureInPicturePolicy.isEligible(
                connectionState = ConnectionState.CONNECTED,
                activeAppTab = NavDestination.WORLD.name,
                settingEnabled = true,
                deviceSupported = true,
            ),
        )
        assertTrue(
            PictureInPicturePolicy.isEligible(
                connectionState = ConnectionState.RECONNECTING,
                activeAppTab = "world",
                settingEnabled = true,
                deviceSupported = true,
            ),
        )

        // Setting disabled (default opt-in off)
        assertFalse(
            PictureInPicturePolicy.isEligible(
                connectionState = ConnectionState.CONNECTED,
                activeAppTab = NavDestination.WORLD.name,
                settingEnabled = false,
                deviceSupported = true,
            ),
        )

        // Device does not support PiP
        assertFalse(
            PictureInPicturePolicy.isEligible(
                connectionState = ConnectionState.CONNECTED,
                activeAppTab = NavDestination.WORLD.name,
                settingEnabled = true,
                deviceSupported = false,
            ),
        )

        // Non-WORLD destinations are ineligible
        for (dest in NavDestination.entries.filter { it != NavDestination.WORLD }) {
            assertFalse(
                "Destination ${dest.name} must not trigger PiP",
                PictureInPicturePolicy.isEligible(
                    connectionState = ConnectionState.CONNECTED,
                    activeAppTab = dest.toTelemetryTabName(),
                    settingEnabled = true,
                    deviceSupported = true,
                ),
            )
        }

        // Disconnected / connecting / logging out states are ineligible
        for (state in listOf(ConnectionState.DISCONNECTED, ConnectionState.CONNECTING, ConnectionState.LOGGING_OUT)) {
            assertFalse(
                "State $state must not trigger PiP",
                PictureInPicturePolicy.isEligible(
                    connectionState = state,
                    activeAppTab = NavDestination.WORLD.name,
                    settingEnabled = true,
                    deviceSupported = true,
                ),
            )
        }
    }

    @Test
    fun worldViewportStaysRenderingWhileStartedInPipAndStopsOnStop() {
        // Normal foreground resumed state
        assertTrue(
            PictureInPicturePolicy.shouldRenderWorldViewport(
                isActive = true,
                isResumed = true,
                isStarted = true,
                isInPictureInPictureMode = false,
            ),
        )

        // Paused without PiP stops rendering
        assertFalse(
            PictureInPicturePolicy.shouldRenderWorldViewport(
                isActive = true,
                isResumed = false,
                isStarted = true,
                isInPictureInPictureMode = false,
            ),
        )

        // Entering PiP moves Activity to STARTED (paused, not resumed): must keep rendering
        assertTrue(
            PictureInPicturePolicy.shouldRenderWorldViewport(
                isActive = true,
                isResumed = false,
                isStarted = true,
                isInPictureInPictureMode = true,
            ),
        )

        // Dismissing PiP moves Activity to STOPPED: must stop rendering
        assertFalse(
            PictureInPicturePolicy.shouldRenderWorldViewport(
                isActive = true,
                isResumed = false,
                isStarted = false,
                isInPictureInPictureMode = true,
            ),
        )

        // Inactive World tab never renders visible even in PiP
        assertFalse(
            PictureInPicturePolicy.shouldRenderWorldViewport(
                isActive = false,
                isResumed = false,
                isStarted = true,
                isInPictureInPictureMode = true,
            ),
        )
    }

    @Test
    fun sessionLifecycleTrackerSkipsAgentPauseWhilePipIsVisible() = runBlocking {
        val transitions = mutableListOf<Boolean>()
        val tracker = SessionLifecycleTracker(onTransition = { transitions += it })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(stubHttp, scope)
        val binding = bindForegroundLifecycle(scope, tracker.appInForeground, session)
        try {
            tracker.onActivityStarted()
            assertTrue(tracker.appInForeground.value)
            assertTrue(session.inForeground.value)

            // Entering PiP keeps foreground active even if onStop fires on an edge transition
            tracker.setPictureInPicture(true)
            tracker.onActivityStopped()
            assertTrue("PiP must keep appInForeground true to skip AgentPause", tracker.appInForeground.value)
            assertTrue("ViewerSession must stay inForeground while PiP is visible", session.inForeground.value)

            // Exiting PiP with no started Activity transitions to background so AgentPause can run
            tracker.setPictureInPicture(false)
            assertFalse(tracker.appInForeground.value)
            assertFalse(session.inForeground.value)
            assertEquals(listOf(true, false), transitions)
        } finally {
            binding.cancel()
            scope.cancel()
        }
    }

    @Test
    fun pipCapsRenderScaleToPointSixFiveAndFrameRateToThirtyFps() {
        val pipProfile = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 128f,
            maxDrawnObjects = 1000,
            batterySaverEnabled = false,
            pictureInPictureMode = true,
        )
        assertTrue(pipProfile.enabled)
        assertEquals(0.65f, pipProfile.maxScale, 0.0001f)
        assertEquals(0.50f, pipProfile.minScale, 0.0001f)
        assertFalse(pipProfile.highQualityUpscaling)

        // Even when battery saver is also enabled, PiP's tighter 0.65 cap wins
        val pipAndBatteryProfile = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = true,
            drawDistanceMeters = 128f,
            maxDrawnObjects = 1000,
            batterySaverEnabled = true,
            pictureInPictureMode = true,
        )
        assertEquals(0.65f, pipAndBatteryProfile.maxScale, 0.0001f)

        val vsync = AdaptiveVSyncController()
        for (refreshHz in listOf(60f, 90f, 120f)) {
            for (mode in VSyncMode.entries) {
                val decision = vsync.resolve(
                    mode = mode,
                    displayRefreshHz = refreshHz,
                    power = DevicePowerState(isCharging = true, batteryPercent = 100, inPictureInPicture = true),
                )
                assertEquals(
                    "PiP must cap target FPS to 30 on ${refreshHz}Hz ($mode)",
                    30f,
                    decision.targetFps,
                    0.01f,
                )
                assertEquals(30f, decision.surfaceFrameRateHint, 0.01f)
                assertTrue(decision.statusBadge.startsWith("PiP"))
            }
        }
    }

    @Test
    fun manifestAndActivityWirePictureInPictureContract() {
        val manifest = resolveAppFile("src/main/AndroidManifest.xml").readText()
        val mainActivity = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt").readText()
        val root = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        val worldScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()

        assertTrue(
            "MainActivity manifest entry must declare android:supportsPictureInPicture=\"true\"",
            manifest.contains("android:supportsPictureInPicture=\"true\""),
        )
        assertTrue(
            "MainActivity must configure PictureInPictureParams with 16:9 ratio, sourceRectHint, and RemoteActions",
            mainActivity.contains("PictureInPictureParams.Builder()") &&
                mainActivity.contains("setAspectRatio(aspectRatio)") &&
                mainActivity.contains("setActions(listOf(muteAction, fullscreenAction))") &&
                mainActivity.contains("setSourceRectHint(sourceRect)") &&
                mainActivity.contains("setAutoEnterEnabled(true)") &&
                mainActivity.contains("override fun onUserLeaveHint()") &&
                mainActivity.contains("override fun onPictureInPictureModeChanged("),
        )
        assertTrue(
            "MainActivity must wire Voice Mute and Fullscreen RemoteActions",
            mainActivity.contains("VoiceCallNotifications.ACTION_TOGGLE_MUTE") &&
                mainActivity.contains("PictureInPicturePolicy.ACTION_RESTORE_FULLSCREEN"),
        )
        assertTrue(
            "Root must observe host.isInPictureInPictureMode, announce PiP transitions " +
                "politely to TalkBack, and render chrome-free worldViewport",
            Regex(
                """host\.isInPictureInPictureMode\.collectAsState\(\)[\s\S]*?pip_announcement_entered[\s\S]*?pip_announcement_exited[\s\S]*?linkpointPoliteStatus\(pipAnnouncement\)[\s\S]*?testTag\("pip_mode_live_region"\)""",
            ).containsMatchIn(root) &&
                root.contains("if (isInPictureInPictureMode && destination == NavDestination.WORLD)"),
        )
        assertTrue(
            "WorldScreen must sync renderer.pictureInPictureMode and pause HUD overlays in PiP",
            worldScreen.contains("renderer.pictureInPictureMode = isInPip") &&
                worldScreen.contains("PictureInPicturePolicy.shouldRenderWorldViewport(") &&
                worldScreen.contains("if (isActive && !isInPip)"),
        )
    }
}
