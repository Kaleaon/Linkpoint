package app.linkpoint.viewer.ui

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ConfigurationInfo
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.core.worlds.LocalWorldSession
import app.linkpoint.core.worlds.PlanetParams
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.world.FilamentInitStatus
import app.linkpoint.viewer.world.FilamentRuntimeState
import app.linkpoint.viewer.world.NativeGraphicsLoader
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.RenderFallbackReason
import app.linkpoint.viewer.world.RenderMemoryTrimmable
import app.linkpoint.viewer.world.evaluatePlanetPreFlight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PlanetScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relPath"),
            File("app/src/main/kotlin/$relPath"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
    }

    @Test
    fun leaveButtonRequiresConfirmationBeforeLeavingWorld() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 42L, name = "Test World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        val _ = composeRule.onNodeWithTag("planet_leave").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertNotNull("Clicking Leave must not leave world before confirmation", app.host.worldSession.value)
        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("planet_leave_dismiss").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertNotNull("Dismissing confirmation must keep world session active", app.host.worldSession.value)
        composeRule.onNodeWithTag("planet_leave_confirm").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("planet_leave").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertNull("Confirming leave dialog must clear active world session", app.host.worldSession.value)
    }

    @Test
    fun systemBackOpensLeaveConfirmationInsteadOfExitingImmediately() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 99L, name = "Back Test World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()

        assertNotNull("System back must not leave world before confirmation", app.host.worldSession.value)
        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("planet_leave_dismiss").performClick()
        composeRule.waitForIdle()
        assertNotNull("Dismissing confirmation after back press must keep world active", app.host.worldSession.value)

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertNull("Confirming leave after back press must clear world session", app.host.worldSession.value)
    }

    @Test
    fun planetScreenContractsAvoidRawJumpThreadAndGateLeaveWithBackHandler() {
        val src = readAppSource("app/linkpoint/viewer/ui/PlanetScreen.kt")

        assertFalse("PlanetScreen must not spawn raw Thread instances", src.contains("Thread {"))
        assertFalse("PlanetScreen must not sleep on a raw thread", src.contains("Thread.sleep("))
        assertTrue("PlanetScreen must manage HoldPad tap pulses via rememberCoroutineScope", src.contains("rememberCoroutineScope()"))
        assertTrue("PlanetScreen must register PredictiveBackHandler", src.contains("PredictiveBackHandler(enabled = !showLeaveConfirm)"))
        assertTrue("PlanetScreen must confirm leave via ConfirmDestructiveDialog", src.contains("ConfirmDestructiveDialog("))
        val leaveWorldCalls = Regex("""host\.leaveWorld\(\)""").findAll(src).count()
        assertTrue("host.leaveWorld() should only be invoked once (inside confirmation onConfirm)", leaveWorldCalls == 1)
    }

    @Test
    fun viewerHostTrimMemoryDispatchesToRegisteredPlanetRenderMemoryTrimmable() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val received = mutableListOf<MemoryTrimTier>()
        val fakePlanetRenderer = object : RenderMemoryTrimmable {
            override fun trimMemory(tier: MemoryTrimTier) {
                received += tier
            }
        }

        app.host.registerActiveRenderEngine(fakePlanetRenderer)
        try {
            app.host.trimMemory(MemoryTrimTier.MODERATE)
            app.host.trimMemory(MemoryTrimTier.AGGRESSIVE)
            assertEquals(listOf(MemoryTrimTier.MODERATE, MemoryTrimTier.AGGRESSIVE), received)
        } finally {
            app.host.unregisterActiveRenderEngine(fakePlanetRenderer)
        }

        app.host.trimMemory(MemoryTrimTier.NORMAL)
        assertEquals(
            "Unregistered renderer must not receive further trimMemory calls",
            listOf(MemoryTrimTier.MODERATE, MemoryTrimTier.AGGRESSIVE),
            received,
        )
    }

    @Test
    fun gles2DeviceFallsBackToGlesPlanetRendererWithoutInitializingFilament() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val gles2Config = ConfigurationInfo().apply {
            reqGlEsVersion = 0x00020000
        }
        Shadows.shadowOf(activityManager).setDeviceConfigurationInfo(gles2Config)
        NativeGraphicsLoader.resetForTesting()

        val preFlight = evaluatePlanetPreFlight(app, filamentInitError = null)
        assertEquals(RenderEngineBackend.OPENGL_ES, preFlight.activeBackend)
        assertFalse(preFlight.isFilamentSupported)
        assertEquals(RenderFallbackReason.GlesVersionTooLow(2, 0), preFlight.fallbackReason)

        val session = LocalWorldSession(
            params = PlanetParams(seed = 77L, name = "GLES 2 World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session

        composeRule.setContent {
            LinkpointApp(app.host)
        }
        composeRule.waitForIdle()

        assertEquals(
            "GLES 2.0 pre-flight must skip NativeGraphicsLoader.ensureInitialized before GlesPlanetRenderer fallback",
            FilamentInitStatus.NOT_ATTEMPTED,
            FilamentRuntimeState.status,
        )

        // Leave control remains functional on GLES 2.0 devices.
        val _ = composeRule.onNodeWithTag("planet_leave").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull("Leave confirmation must clear world session on GLES 2.0", app.host.worldSession.value)
    }

    @Test
    fun planetScreenColdCacheDoesNotInvokeEglProbeOnMainThread() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val mainThreadProbeCalls = AtomicInteger(0)
        val totalProbeCalls = AtomicInteger(0)
        RenderBackendProbe.resetGpuRendererCacheForTests()
        app.host.prefs.cachedGpuRenderer = ""
        app.host.prefs.cachedGpuRendererFingerprint = ""
        RenderBackendProbe.gpuRendererEglProbeOverrideForTests = {
            val _ = totalProbeCalls.incrementAndGet()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                val _ = mainThreadProbeCalls.incrementAndGet()
            }
            "PowerVR Rogue GE8320"
        }
        try {
            val session = LocalWorldSession(
                params = PlanetParams(seed = 88L, name = "Cold Cache World"),
                displayName = "Explorer",
            )
            app.host.worldSession.value = session

            composeRule.setContent {
                LinkpointApp(app.host)
            }
            composeRule.waitForIdle()

            assertEquals(
                "PlanetScreen must never invoke synchronous EGL probing on the Android main thread",
                0,
                mainThreadProbeCalls.get(),
            )
            assertEquals(
                "PlanetScreen must reuse ViewerHost shared capability instead of triggering a duplicate EGL probe",
                0,
                totalProbeCalls.get(),
            )
        } finally {
            app.host.leaveWorld()
            RenderBackendProbe.resetGpuRendererCacheForTests()
        }
    }

    private class TestInputModeManager(
        initialMode: InputMode,
    ) : InputModeManager {
        override var inputMode: InputMode by mutableStateOf(initialMode)
            private set

        @ExperimentalComposeUiApi
        override fun requestInputMode(inputMode: InputMode): Boolean {
            this.inputMode = inputMode
            return true
        }
    }

    @Test
    fun hudFocusBlocksHardwareKeyboardAndTouchRestoresViewportFocus() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 101L, name = "Focus Touch World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session
        val inputModeManager = TestInputModeManager(InputMode.Touch)

        composeRule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides inputModeManager) {
                LinkpointApp(app.host)
            }
        }
        composeRule.waitForIdle()

        assertTrue("Viewport should start focused in touch mode", app.host.worldInput.viewportFocused)

        // Focusing a HUD control via keyboard navigation clears viewportFocused and blocks hardware keyboard movement.
        @OptIn(ExperimentalComposeUiApi::class)
        composeRule.runOnUiThread {
            val _ = inputModeManager.requestInputMode(InputMode.Keyboard)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").requestFocus()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsFocused()
        assertFalse("Focusing a HUD control must set viewportFocused = false", app.host.worldInput.viewportFocused)
        assertFalse(
            "Hardware keyboard movement must be blocked while HUD control holds focus",
            app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W)),
        )

        // Tapping a HUD control in touch mode completes a PointerEventPass.Final gesture and restores viewport focus.
        @OptIn(ExperimentalComposeUiApi::class)
        composeRule.runOnUiThread {
            val _ = inputModeManager.requestInputMode(InputMode.Touch)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").performTouchInput {
            down(center)
            up()
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsNotFocused()
        assertTrue("Completing a touch tap must restore viewportFocused = true", app.host.worldInput.viewportFocused)
        assertTrue(
            "Hardware keyboard movement must resume once viewport focus is restored",
            app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W)),
        )
        val _ = app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_W))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun escapeKeyOnFocusedHudControlRestoresViewportFocusWithoutOpeningLeaveDialog() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 102L, name = "Focus Escape World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session
        val inputModeManager = TestInputModeManager(InputMode.Keyboard)

        composeRule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides inputModeManager) {
                LinkpointApp(app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("planet_fly").requestFocus()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsFocused()
        assertFalse("HUD focus must set viewportFocused = false", app.host.worldInput.viewportFocused)

        val _ = composeRule.onNodeWithTag("planet_fly").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("planet_fly").assertIsNotFocused()
        assertTrue("Key.Escape on focused HUD control must restore viewportFocused = true", app.host.worldInput.viewportFocused)
        composeRule.onNodeWithTag("planet_leave_confirm").assertDoesNotExist()
        assertTrue(
            "Hardware keyboard movement must resume after Key.Escape clears HUD focus",
            app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W)),
        )
        val _ = app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_W))
    }

    @Test
    fun viewportFocusedPlanetScreenRoutesSpacebarADTurnShiftADStrafeAndFlyThroughWorldInput() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 104L, name = "Unified Input World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session
        val inputModeManager = TestInputModeManager(InputMode.Touch)

        composeRule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides inputModeManager) {
                LinkpointApp(app.host)
            }
        }
        composeRule.waitForIdle()

        assertTrue("Viewport should start focused", app.host.worldInput.viewportFocused)

        // Spacebar is consumed as PRIMARY_FIRE by WorldInputController
        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)))
        assertTrue("KEYCODE_SPACE must set primaryFire=true", app.host.worldInput.axes.value.primaryFire)
        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE)))
        assertFalse("Releasing KEYCODE_SPACE must clear primaryFire", app.host.worldInput.axes.value.primaryFire)

        // Plain A / D turn left and right
        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertTrue("Plain A must turn left", app.host.worldInput.axes.value.turnYaw > 0.5f)
        assertEquals(0f, app.host.worldInput.axes.value.moveStrafe, 1e-4f)
        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)))

        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_D)))
        assertTrue("Plain D must turn right", app.host.worldInput.axes.value.turnYaw < -0.5f)
        assertEquals(0f, app.host.worldInput.axes.value.moveStrafe, 1e-4f)
        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_D)))

        // Shift+A / Shift+D strafe left and right
        assertTrue(
            app.host.worldInput.onKeyEvent(
                KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, KeyEvent.META_SHIFT_ON),
            ),
        )
        assertTrue("Shift+A must strafe left", app.host.worldInput.axes.value.moveStrafe > 0.5f)
        assertEquals(0f, app.host.worldInput.axes.value.turnYaw, 1e-4f)
        assertTrue(
            app.host.worldInput.onKeyEvent(
                KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, KeyEvent.META_SHIFT_ON),
            ),
        )

        assertTrue(
            app.host.worldInput.onKeyEvent(
                KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_D, 0, KeyEvent.META_SHIFT_ON),
            ),
        )
        assertTrue("Shift+D must strafe right", app.host.worldInput.axes.value.moveStrafe < -0.5f)
        assertEquals(0f, app.host.worldInput.axes.value.turnYaw, 1e-4f)
        assertTrue(
            app.host.worldInput.onKeyEvent(
                KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_D, 0, KeyEvent.META_SHIFT_ON),
            ),
        )

        // F toggles flight state on PlanetScreen via WorldInputController
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsOff()
        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F)))
        assertTrue(app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F)))
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsOn()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun hudFocusedPlanetScreenBlocksMovementAndFlyKeysWhileSpaceAndEnterActivateFocusedButton() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 105L, name = "HUD Focus Block World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session
        val inputModeManager = TestInputModeManager(InputMode.Keyboard)

        composeRule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides inputModeManager) {
                LinkpointApp(app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("planet_fly").requestFocus()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsFocused().assertIsOff()
        assertFalse("HUD focus must set viewportFocused = false", app.host.worldInput.viewportFocused)

        // Hardware keys routed through WorldInputController must be declined with zero movement or fly changes
        val blockedKeyCodes = listOf(
            KeyEvent.KEYCODE_W,
            KeyEvent.KEYCODE_A,
            KeyEvent.KEYCODE_S,
            KeyEvent.KEYCODE_D,
            KeyEvent.KEYCODE_F,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_SPACE,
        )
        for (keyCode in blockedKeyCodes) {
            assertFalse(
                "WorldInputController must decline keyCode=$keyCode while HUD control has focus",
                app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode)),
            )
            val _ = app.host.worldInput.onKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        assertEquals(0f, app.host.worldInput.axes.value.moveForward, 1e-4f)
        assertEquals(0f, app.host.worldInput.axes.value.moveStrafe, 1e-4f)
        assertEquals(0f, app.host.worldInput.axes.value.turnYaw, 1e-4f)
        assertFalse(app.host.worldInput.axes.value.primaryFire)

        // Keys passed through to Compose must not trigger any duplicate movement or F-key flight toggle
        val _ = composeRule.onNodeWithTag("planet_fly").performKeyInput {
            pressKey(Key.W)
            pressKey(Key.A)
            pressKey(Key.S)
            pressKey(Key.D)
            pressKey(Key.F)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionRight)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsOff()

        // Spacebar and Enter activate the focused HUD button instead of jumping
        val _ = composeRule.onNodeWithTag("planet_fly").performKeyInput {
            pressKey(Key.Spacebar)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsOn()
        assertFalse("Activating focused HUD control with Spacebar must not set primaryFire", app.host.worldInput.axes.value.primaryFire)

        val _ = composeRule.onNodeWithTag("planet_fly").requestFocus()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsFocused().performKeyInput {
            pressKey(Key.Enter)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_fly").assertIsOff()
    }

    @Test
    fun dismissingLeaveConfirmInTouchModeRestoresViewportFocus() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 103L, name = "Leave Focus World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session
        val inputModeManager = TestInputModeManager(InputMode.Keyboard)

        composeRule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides inputModeManager) {
                LinkpointApp(app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("planet_leave").requestFocus()
        composeRule.waitForIdle()
        assertFalse("Focusing Leave button must set viewportFocused = false", app.host.worldInput.viewportFocused)

        val _ = composeRule.onNodeWithTag("planet_leave").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed()
        assertTrue("Opening leave confirmation must set overlayOpen = true", app.host.worldInput.overlayOpen)

        @OptIn(ExperimentalComposeUiApi::class)
        composeRule.runOnUiThread {
            val _ = inputModeManager.requestInputMode(InputMode.Touch)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("planet_leave_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("planet_leave_confirm").assertDoesNotExist()
        assertFalse("Dismissing leave confirmation must set overlayOpen = false", app.host.worldInput.overlayOpen)
        assertTrue(
            "Dismissing leave confirmation in touch mode must restore viewportFocused = true",
            app.host.worldInput.viewportFocused,
        )
    }

    @Test
    fun planetSurfaceViewIsFocusableAndNotifiesOnTouchDown() {
        val sv = PlanetSurfaceView(ApplicationProvider.getApplicationContext())
        assertTrue("PlanetSurfaceView must be focusable", sv.isFocusable)
        assertTrue("PlanetSurfaceView must be focusable in touch mode", sv.isFocusableInTouchMode)

        var touchDownCount = 0
        sv.onViewportTouchDown = { touchDownCount++ }

        val downEvent = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        val upEvent = MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_UP, 10f, 10f, 0)
        try {
            assertTrue("ACTION_DOWN should be handled", sv.onTouchEvent(downEvent))
            assertEquals("ACTION_DOWN must invoke onViewportTouchDown once", 1, touchDownCount)
            assertTrue("ACTION_UP should be handled", sv.onTouchEvent(upEvent))
            assertEquals("ACTION_UP must not re-invoke onViewportTouchDown", 1, touchDownCount)
        } finally {
            downEvent.recycle()
            upEvent.recycle()
        }
    }

    @Test
    fun cancelledPredictiveBackDoesNotOpenLeaveConfirmAndCommitOpensIt() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 104L, name = "Predictive Back World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session

        composeRule.setContent {
            LinkpointApp(app.host)
        }
        composeRule.waitForIdle()

        // Start, progress, and cancel a predictive back swipe: must NOT open leave dialog.
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT),
            )
            composeRule.activity.onBackPressedDispatcher.dispatchOnBackProgressed(
                BackEventCompat(48f, 120f, 0.55f, BackEventCompat.EDGE_LEFT),
            )
            composeRule.activity.onBackPressedDispatcher.dispatchOnBackCancelled()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("planet_leave_confirm").assertDoesNotExist()
        assertNotNull("Cancelled predictive back must keep world session active", app.host.worldSession.value)

        // Start, progress, and commit a predictive back swipe: must open leave dialog.
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT),
            )
            composeRule.activity.onBackPressedDispatcher.dispatchOnBackProgressed(
                BackEventCompat(80f, 120f, 0.85f, BackEventCompat.EDGE_LEFT),
            )
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull("Confirming leave after committed predictive back must clear world session", app.host.worldSession.value)
    }

    @Test
    fun globalRootOverlaysStaySuppressedDuringPlanetSessionAndAppearAfterLeave() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = LocalWorldSession(
            params = PlanetParams(seed = 105L, name = "Overlay Guard World"),
            displayName = "Explorer",
        )
        app.host.worldSession.value = session
        app.host.mcpPolicy.setPermission("rez_prim", McpToolPermission.ASK)

        val approvalJob = CoroutineScope(Dispatchers.IO).launch {
            val _ = app.host.mcpPolicy.authorizeAndExecuteTool(
                clientName = "Test Agent",
                toolName = "rez_prim",
                arguments = buildJsonObject {},
                bridge = app.host.mcpBridge,
            )
        }
        try {
            composeRule.setContent {
                LinkpointApp(app.host)
            }
            composeRule.waitUntil(timeoutMillis = 3_000L) {
                app.host.mcpPendingApprovals.value.isNotEmpty()
            }
            composeRule.waitForIdle()

            // Pending MCP approval card must be suppressed while PlanetScreen is active.
            composeRule.onNodeWithTag("mcp_extend_button").assertDoesNotExist()

            // Leaving the planet clears worldSession and reveals the deferred approval card.
            val _ = composeRule.onNodeWithTag("planet_leave").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("planet_leave_confirm").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            assertNull("Leaving planet must clear worldSession", app.host.worldSession.value)
            val _ = composeRule.onNodeWithTag("mcp_extend_button").assertIsDisplayed()
        } finally {
            app.host.triggerMcpKillSwitch("Test Cleanup")
            approvalJob.cancel()
        }
    }
}
