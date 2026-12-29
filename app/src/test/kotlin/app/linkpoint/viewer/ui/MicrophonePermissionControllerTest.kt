package app.linkpoint.viewer.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class MicrophonePermissionControllerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun `resolveMicrophonePermissionAction covers all grant, prior-request, and rationale combinations`() {
        val cases = listOf(
            Triple(true, false, false) to Pair(MicrophonePermissionAction.GRANTED, false),
            Triple(true, false, true) to Pair(MicrophonePermissionAction.GRANTED, false),
            Triple(true, true, false) to Pair(MicrophonePermissionAction.GRANTED, false),
            Triple(true, true, true) to Pair(MicrophonePermissionAction.GRANTED, false),
            Triple(false, false, false) to Pair(MicrophonePermissionAction.REQUEST_RUNTIME_PERMISSION, false),
            Triple(false, false, true) to Pair(MicrophonePermissionAction.REQUEST_RUNTIME_PERMISSION, false),
            Triple(false, true, true) to Pair(MicrophonePermissionAction.REQUEST_RUNTIME_PERMISSION, false),
            Triple(false, true, false) to Pair(MicrophonePermissionAction.SHOW_SETTINGS_RECOVERY, true),
        )
        for ((input, expected) in cases) {
            val (isGranted, alreadyRequested, shouldShowRationale) = input
            val (expectedAction, expectedPermanent) = expected
            assertEquals(
                "Action mismatch for isGranted=$isGranted alreadyRequested=$alreadyRequested shouldShowRationale=$shouldShowRationale",
                expectedAction,
                resolveMicrophonePermissionAction(
                    isGranted = isGranted,
                    alreadyRequested = alreadyRequested,
                    shouldShowRationale = shouldShowRationale,
                ),
            )
            assertEquals(
                "Permanent denial mismatch for isGranted=$isGranted alreadyRequested=$alreadyRequested shouldShowRationale=$shouldShowRationale",
                expectedPermanent,
                isMicrophonePermissionPermanentlyDenied(
                    isGranted = isGranted,
                    alreadyRequested = alreadyRequested,
                    shouldShowRationale = shouldShowRationale,
                ),
            )
        }
    }

    @Test
    fun `buildAppDetailsSettingsIntent and launchAppDetailsSettings target package with new task flag for non-activity context`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val intent = buildAppDetailsSettingsIntent(app.packageName)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), intent.data)

        assertTrue(launchAppDetailsSettings(app))
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), started.data)
        assertTrue((started.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }

    @Test
    fun `first denial with rationale invokes onDenied without showing recovery dialog`() {
        var alreadyRequested = false
        var shouldShowRationale = false
        var promptLaunches = 0
        var grantedCount = 0
        var deniedCount = 0
        var requester: MicrophonePermissionRequester? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                requester = rememberMicrophonePermissionRequester(
                    reason = MicrophonePermissionReason.VOICE,
                    hasRequestedPermission = { alreadyRequested },
                    markPermissionRequested = { alreadyRequested = true },
                    checkPermission = { false },
                    shouldShowRationale = { shouldShowRationale },
                    launchPermissionRequest = { onResult ->
                        promptLaunches++
                        // After a single denial on Android 11+, shouldShowRationale becomes true.
                        shouldShowRationale = true
                        onResult(false)
                    },
                    openSettings = { true },
                )
            }
        }

        composeRule.runOnIdle {
            requester!!.request(
                onGranted = { grantedCount++ },
                onDenied = { deniedCount++ },
            )
        }
        composeRule.waitForIdle()

        assertTrue(alreadyRequested)
        assertEquals(1, promptLaunches)
        assertEquals(0, grantedCount)
        assertEquals(1, deniedCount)
        composeRule.onNodeWithTag("mic_permission_recovery_dialog").assertDoesNotExist()
    }

    @Test
    fun `second denial without rationale displays voice recovery dialog and cancel preserves fallback`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var alreadyRequested = true
        var shouldShowRationale = true
        var promptLaunches = 0
        var grantedCount = 0
        var deniedCount = 0
        var requester: MicrophonePermissionRequester? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                requester = rememberMicrophonePermissionRequester(
                    reason = MicrophonePermissionReason.VOICE,
                    hasRequestedPermission = { alreadyRequested },
                    markPermissionRequested = { alreadyRequested = true },
                    checkPermission = { false },
                    shouldShowRationale = { shouldShowRationale },
                    launchPermissionRequest = { onResult ->
                        promptLaunches++
                        // Second denial permanently denies on Android 11+: rationale becomes false.
                        shouldShowRationale = false
                        onResult(false)
                    },
                    openSettings = { true },
                )
            }
        }

        composeRule.runOnIdle {
            requester!!.request(
                onGranted = { grantedCount++ },
                onDenied = { deniedCount++ },
            )
        }
        composeRule.waitForIdle()

        assertEquals(1, promptLaunches)
        assertEquals(0, grantedCount)
        assertEquals(0, deniedCount)
        val _ = composeRule.onNodeWithTag("mic_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.mic_permission_recovery_voice_title)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("mic_permission_open_settings_button").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("mic_permission_dismiss_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.waitForIdle()
        assertEquals(0, grantedCount)
        assertEquals(1, deniedCount)
        composeRule.onNodeWithTag("mic_permission_recovery_dialog").assertDoesNotExist()
    }

    @Test
    fun `permanent denial for dictation opens settings and auto-resumes continuation on grant`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        var hasMic = false
        var settingsOpened = 0
        var grantedCount = 0
        var deniedCount = 0
        var requester: MicrophonePermissionRequester? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    requester = rememberMicrophonePermissionRequester(
                        reason = MicrophonePermissionReason.DICTATION,
                        hasRequestedPermission = { true },
                        markPermissionRequested = {},
                        checkPermission = { hasMic },
                        shouldShowRationale = { false },
                        launchPermissionRequest = { error("Should not launch runtime prompt when permanently denied") },
                        openSettings = {
                            settingsOpened++
                            true
                        },
                    )
                }
            }
        }

        composeRule.runOnIdle {
            requester!!.request(
                onGranted = { grantedCount++ },
                onDenied = { deniedCount++ },
            )
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("mic_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.mic_permission_recovery_dictation_title)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("mic_permission_open_settings_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, settingsOpened)
        assertEquals(0, grantedCount)
        assertEquals(0, deniedCount)
        composeRule.onNodeWithTag("mic_permission_recovery_dialog").assertDoesNotExist()

        // Simulate switching to Android Settings, granting RECORD_AUDIO, and returning.
        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            hasMic = true
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertEquals(1, grantedCount)
        assertEquals(0, deniedCount)

        // Subsequent resume must not re-run the already-consumed continuation.
        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(1, grantedCount)
    }

    @Test
    fun `returning from settings without granting permission clears pending continuation`() {
        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        var hasMic = false
        var grantedCount = 0
        var requester: MicrophonePermissionRequester? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    requester = rememberMicrophonePermissionRequester(
                        reason = MicrophonePermissionReason.VOICE,
                        hasRequestedPermission = { true },
                        markPermissionRequested = {},
                        checkPermission = { hasMic },
                        shouldShowRationale = { false },
                        launchPermissionRequest = {},
                        openSettings = { true },
                    )
                }
            }
        }

        composeRule.runOnIdle {
            requester!!.request(onGranted = { grantedCount++ })
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("mic_permission_open_settings_button").performClick()
        composeRule.waitForIdle()

        // Return without granting RECORD_AUDIO.
        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(0, grantedCount)

        // Even if permission is granted later, the cleared continuation must not run.
        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            hasMic = true
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(0, grantedCount)
    }

    @Test
    fun `leaving composition clears pending continuation`() {
        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        var mounted by mutableStateOf(true)
        var hasMic = false
        var grantedCount = 0
        var requester: MicrophonePermissionRequester? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    if (mounted) {
                        requester = rememberMicrophonePermissionRequester(
                            reason = MicrophonePermissionReason.VOICE,
                            hasRequestedPermission = { true },
                            markPermissionRequested = {},
                            checkPermission = { hasMic },
                            shouldShowRationale = { false },
                            launchPermissionRequest = {},
                            openSettings = { true },
                        )
                    }
                }
            }
        }

        composeRule.runOnIdle {
            requester!!.request(onGranted = { grantedCount++ })
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("mic_permission_open_settings_button").performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            mounted = false
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            hasMic = true
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(0, grantedCount)
    }

    @Test
    fun `resolveRuntimePermissionAction covers all eight combinations for CAMERA and RECORD_AUDIO`() {
        val cases = listOf(
            Triple(true, false, false) to Pair(RuntimePermissionAction.GRANTED, false),
            Triple(true, false, true) to Pair(RuntimePermissionAction.GRANTED, false),
            Triple(true, true, false) to Pair(RuntimePermissionAction.GRANTED, false),
            Triple(true, true, true) to Pair(RuntimePermissionAction.GRANTED, false),
            Triple(false, false, false) to Pair(RuntimePermissionAction.REQUEST_RUNTIME_PERMISSION, false),
            Triple(false, false, true) to Pair(RuntimePermissionAction.REQUEST_RUNTIME_PERMISSION, false),
            Triple(false, true, true) to Pair(RuntimePermissionAction.REQUEST_RUNTIME_PERMISSION, false),
            Triple(false, true, false) to Pair(RuntimePermissionAction.SHOW_SETTINGS_RECOVERY, true),
        )
        for (permission in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) {
            for ((input, expected) in cases) {
                val (isGranted, alreadyRequested, shouldShowRationale) = input
                val (expectedAction, expectedPermanent) = expected
                assertEquals(
                    "Action mismatch for permission=$permission isGranted=$isGranted alreadyRequested=$alreadyRequested shouldShowRationale=$shouldShowRationale",
                    expectedAction,
                    resolveRuntimePermissionAction(
                        isGranted = isGranted,
                        alreadyRequested = alreadyRequested,
                        shouldShowRationale = shouldShowRationale,
                    ),
                )
                assertEquals(
                    "Permanent denial mismatch for permission=$permission isGranted=$isGranted alreadyRequested=$alreadyRequested shouldShowRationale=$shouldShowRationale",
                    expectedPermanent,
                    isRuntimePermissionPermanentlyDenied(
                        isGranted = isGranted,
                        alreadyRequested = alreadyRequested,
                        shouldShowRationale = shouldShowRationale,
                    ),
                )
            }
        }
    }

    @Test
    fun `permanent denial for sound upload shows sound-recording copy and auto-resumes on grant`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        var hasMic = false
        var settingsOpened = 0
        var grantedCount = 0
        var requester: MicrophonePermissionRequester? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    requester = rememberMicrophonePermissionRequester(
                        reason = MicrophonePermissionReason.SOUND_UPLOAD,
                        hasRequestedPermission = { true },
                        markPermissionRequested = {},
                        checkPermission = { hasMic },
                        shouldShowRationale = { false },
                        launchPermissionRequest = { error("Should not launch runtime prompt when permanently denied") },
                        openSettings = {
                            settingsOpened++
                            true
                        },
                    )
                }
            }
        }

        composeRule.runOnIdle {
            requester!!.request(onGranted = { grantedCount++ })
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("mic_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.mic_permission_recovery_sound_upload_title)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("mic_permission_open_settings_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, settingsOpened)
        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            hasMic = true
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(1, grantedCount)
    }

    @Test
    fun `camera permanent denial opens settings and auto-resumes capture on grant`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val fakeLifecycleOwner = FakeLifecycleOwner()
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        var hasCamera = false
        var settingsOpened = 0
        var grantedCount = 0
        var deniedCount = 0
        var requester: CameraPermissionRequester? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    requester = rememberCameraPermissionRequester(
                        reason = CameraPermissionReason.TEXTURE_CAPTURE,
                        hasRequestedPermission = { true },
                        markPermissionRequested = {},
                        checkPermission = { hasCamera },
                        shouldShowRationale = { false },
                        launchPermissionRequest = { error("Should not launch runtime prompt when permanently denied") },
                        openSettings = {
                            settingsOpened++
                            true
                        },
                    )
                }
            }
        }

        composeRule.runOnIdle {
            requester!!.request(
                onGranted = { grantedCount++ },
                onDenied = { deniedCount++ },
            )
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("camera_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.camera_permission_recovery_texture_title)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("camera_permission_dismiss_button").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("camera_permission_open_settings_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, settingsOpened)
        assertEquals(0, grantedCount)
        assertEquals(0, deniedCount)

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            hasCamera = true
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(1, grantedCount)
        assertEquals(0, deniedCount)
    }
}
