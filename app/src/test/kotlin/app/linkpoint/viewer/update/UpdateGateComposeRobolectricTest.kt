package app.linkpoint.viewer.update

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class UpdateGateComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleRelease(tag: String = "v2.0.0.260") = ReleaseInfo(
        tag = tag,
        name = "Linkpoint $tag",
        run = runFromVersion(tag),
        apk = ReleaseAsset(
            name = "Linkpoint-$tag.apk",
            downloadUrl = "https://example.invalid/Linkpoint-$tag.apk",
            sizeBytes = 1024L,
            sha256 = null,
        ),
    )

    private fun createTempApk(app: TestLinkpointApp, name: String = "Linkpoint-test.apk"): File {
        val dir = File(app.cacheDir, "updates").apply { val _ = mkdirs() }
        return File(dir, name).apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
    }

    @Test
    fun readyToInstallDialogDisplaysInstallSkipAndLaterButtonsAndLaunchesInstallerOnClick() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app)
        val launched = mutableListOf<File>()
        val controller = UpdateController(
            app = app,
            prefs = prefs,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            appInForeground = MutableStateFlow(true),
            notificationPoster = object : UpdateNotificationPoster {
                override fun postReadyToInstall(release: ReleaseInfo) = Unit
                override fun cancel() = Unit
            },
            ioDispatcher = Dispatchers.Unconfined,
            signerVerifier = { true },
            canRequestInstall = { true },
            launchInstaller = { launched += it },
        )
        val release = sampleRelease()
        val apk = createTempApk(app, "Linkpoint-ready-install.apk")
        controller.setStateForTest(UpdateUiState.ReadyToInstall(release, apk))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                UpdateGate(controller = controller, runAutoCheck = false)
            }
        }

        val _ = composeRule.onNodeWithTag("update_ready_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("update_ready_install_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("update_ready_skip_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("update_ready_later_button").assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("update_ready_install_button").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(apk), launched)
        assertEquals(UpdateUiState.Idle, controller.state.value)
    }

    @Test
    fun readyToInstallDialogSkipButtonRecordsSkippedTagAndDeletesApk() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app).apply { updateSkippedTag = "" }
        val controller = UpdateController(
            app = app,
            prefs = prefs,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            appInForeground = MutableStateFlow(true),
            notificationPoster = object : UpdateNotificationPoster {
                override fun postReadyToInstall(release: ReleaseInfo) = Unit
                override fun cancel() = Unit
            },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val release = sampleRelease("v2.0.0.261")
        val apk = createTempApk(app, "Linkpoint-ready-skip.apk")
        controller.setStateForTest(UpdateUiState.ReadyToInstall(release, apk))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                UpdateGate(controller = controller, runAutoCheck = false)
            }
        }

        val _ = composeRule.onNodeWithTag("update_ready_skip_button").performClick()
        composeRule.waitForIdle()

        assertEquals("v2.0.0.261", prefs.updateSkippedTag)
        assertEquals(UpdateUiState.Idle, controller.state.value)
        assertFalse(apk.exists())
    }

    @Test
    fun readyToInstallDialogLaterButtonDismissesAndDeletesApk() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app).apply { updateSkippedTag = "" }
        val controller = UpdateController(
            app = app,
            prefs = prefs,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            appInForeground = MutableStateFlow(true),
            notificationPoster = object : UpdateNotificationPoster {
                override fun postReadyToInstall(release: ReleaseInfo) = Unit
                override fun cancel() = Unit
            },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val release = sampleRelease("v2.0.0.262")
        val apk = createTempApk(app, "Linkpoint-ready-later.apk")
        controller.setStateForTest(UpdateUiState.ReadyToInstall(release, apk))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                UpdateGate(controller = controller, runAutoCheck = false)
            }
        }

        val _ = composeRule.onNodeWithTag("update_ready_later_button").performClick()
        composeRule.waitForIdle()

        assertEquals("", prefs.updateSkippedTag)
        assertEquals(UpdateUiState.Idle, controller.state.value)
        assertFalse(apk.exists())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun downloadingDialogStaysOpenOnEscapeKey() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app)
        val controller = UpdateController(
            app = app,
            prefs = prefs,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            appInForeground = MutableStateFlow(true),
            notificationPoster = object : UpdateNotificationPoster {
                override fun postReadyToInstall(release: ReleaseInfo) = Unit
                override fun cancel() = Unit
            },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val release = sampleRelease("v2.0.0.263")
        val downloadingState = UpdateUiState.Downloading(release = release, downloaded = 512L, total = 1024L)
        controller.setStateForTest(downloadingState)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                UpdateGate(controller = controller, runAutoCheck = false)
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("update_downloading_dialog").assertIsDisplayed()
        val _ = composeRule.onNode(isHeading() and isFocusable()).performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertEquals(downloadingState, controller.state.value)
        val _ = composeRule.onNodeWithTag("update_downloading_dialog").assertIsDisplayed()
    }
}
