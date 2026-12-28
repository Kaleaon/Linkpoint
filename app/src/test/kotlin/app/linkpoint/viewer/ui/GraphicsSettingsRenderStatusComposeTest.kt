package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.VulkanAutoSelectionReason
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GraphicsSettingsRenderStatusComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun a53Capability(gpuRenderer: String = "Mali-G68"): VulkanCapabilityInfo = VulkanCapabilityInfo(
        supported = true,
        versionRaw = (1 shl 22) or (1 shl 12) or 2,
        major = 1,
        minor = 1,
        patch = 2,
        hardwareLevel = 1,
        sdkInt = 36,
        gpuRenderer = gpuRenderer,
        deviceModel = "SM-A536B",
        board = "s5e8825",
    )

    @Test
    fun autoModeDriverDenylistDisplaysRequestedActiveAndReason() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val denylistedCap = a53Capability(gpuRenderer = "Mali-G71")
        app.host.renderEngineBackend.value = RenderEngineBackend.FILAMENT
        app.host.filamentGraphicsApi.value = FilamentGraphicsApi.AUTO
        app.host.renderBackendStatus.value = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = denylistedCap,
        )

        composeRule.setContent {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                GraphicsSettingsPanel(host = app.host, presetGroup = PaletteFamily.DAYLIGHT)
            }
        }

        val statusNode = composeRule.onNodeWithTag("settings_render_engine_status")
        val _ = statusNode.performScrollTo().assertIsDisplayed()
        val _ = statusNode.assertTextContains("Requested: Filament (Auto) · Active: Filament (OpenGL ES)", substring = true)
        val _ = statusNode.assertTextContains("Mali-G71", substring = true)
        val _ = statusNode.assertTextContains("denylist", substring = true)
    }

    @Test
    fun latchedVulkanFallbackDisplaysReasonAndRetryClearsLatch() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val a53Cap = a53Capability()
        RenderBackendProbe.recordVulkanAutoFallback(app.host.prefs)
        app.host.renderEngineBackend.value = RenderEngineBackend.FILAMENT
        app.host.filamentGraphicsApi.value = FilamentGraphicsApi.AUTO
        app.host.renderBackendStatus.value = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = a53Cap,
            vulkanRuntimeFallbackActive = true,
        )
        val initialNonce = app.host.renderEngineRetryNonce.value

        composeRule.setContent {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                GraphicsSettingsPanel(host = app.host, presetGroup = PaletteFamily.DAYLIGHT)
            }
        }

        val statusNode = composeRule.onNodeWithTag("settings_render_engine_status")
        val _ = statusNode.performScrollTo().assertIsDisplayed()
        val _ = statusNode.assertTextContains("Requested: Filament (Auto) · Active: Filament (OpenGL ES)", substring = true)
        val _ = statusNode.assertTextContains("previous Vulkan native crash", substring = true)

        val retryButton = composeRule.onNodeWithTag("settings_render_engine_retry_button")
        val _ = retryButton.performScrollTo().assertIsDisplayed().assertTextContains("Retry Vulkan")
        val _ = retryButton.performClick()
        composeRule.waitForIdle()

        assertEquals("", app.host.prefs.vulkanAutoFallbackFingerprint)
        assertEquals(FilamentBackendApi.VULKAN, app.host.renderBackendStatus.value.activeFilamentApi)
        assertNull(app.host.renderBackendStatus.value.autoSelectionReason)
        assertFalse(app.host.renderBackendStatus.value.fallbackOccurred)
        assertEquals(initialNonce + 1, app.host.renderEngineRetryNonce.value)
        val _ = statusNode.assertTextContains("Requested: Filament (Auto) · Active: Filament (Vulkan)", substring = true)
    }

    @Test
    fun crashRecoveryRevertDisplaysRequestedActiveAndSupportsDismissAndRetry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val a53Cap = a53Capability()
        app.host.prefs.renderEngineBackendKey = RenderEngineBackend.OPENGL_ES.key
        app.host.prefs.filamentGraphicsApiKey = FilamentGraphicsApi.VULKAN.key
        app.host.prefs.renderCrashRecoveryNotice = RenderBackendProbe.encodeCrashRecoveryNotice(FilamentGraphicsApi.VULKAN)
        app.host.renderEngineBackend.value = RenderEngineBackend.OPENGL_ES
        app.host.filamentGraphicsApi.value = FilamentGraphicsApi.VULKAN
        app.host.renderBackendStatus.value = RenderBackendProbe.buildCrashRecoveryFallback(
            apiPreference = FilamentGraphicsApi.VULKAN,
            glesMajor = 3,
            glesMinor = 2,
            vulkanCapability = a53Cap,
        )

        composeRule.setContent {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                GraphicsSettingsPanel(host = app.host, presetGroup = PaletteFamily.DAYLIGHT)
            }
        }

        val statusNode = composeRule.onNodeWithTag("settings_render_engine_status")
        val _ = statusNode.performScrollTo().assertIsDisplayed()
        val _ = statusNode.assertTextContains("Requested: Filament (Vulkan) · Active: OpenGL ES", substring = true)
        val _ = statusNode.assertTextContains("previous Filament (Vulkan) start did not finish", substring = true)
        val _ = composeRule.onNodeWithTag("settings_render_engine_retry_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Retry Vulkan")

        val dismissButton = composeRule.onNodeWithTag("settings_render_engine_dismiss_notice_button")
        val _ = dismissButton.performScrollTo().assertIsDisplayed().assertTextContains("Dismiss")
        val _ = dismissButton.performClick()
        composeRule.waitForIdle()

        assertEquals("", app.host.prefs.renderCrashRecoveryNotice)
        assertFalse(app.host.renderBackendStatus.value.crashRecoveryReverted)
        assertFalse(app.host.renderBackendStatus.value.fallbackOccurred)
        assertEquals(RenderEngineBackend.OPENGL_ES, app.host.renderBackendStatus.value.activeBackend)
        composeRule.onNodeWithTag("settings_render_engine_dismiss_notice_button").assertDoesNotExist()
    }

    @Test
    fun crashRecoveryRetryRestoresExplicitVulkanAndClearsPersistedNotice() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val a53Cap = a53Capability()
        app.host.prefs.renderEngineBackendKey = RenderEngineBackend.OPENGL_ES.key
        app.host.prefs.filamentGraphicsApiKey = FilamentGraphicsApi.VULKAN.key
        app.host.prefs.renderCrashRecoveryNotice = RenderBackendProbe.encodeCrashRecoveryNotice(FilamentGraphicsApi.VULKAN)
        app.host.renderEngineBackend.value = RenderEngineBackend.OPENGL_ES
        app.host.filamentGraphicsApi.value = FilamentGraphicsApi.VULKAN
        app.host.renderBackendStatus.value = RenderBackendProbe.buildCrashRecoveryFallback(
            apiPreference = FilamentGraphicsApi.VULKAN,
            glesMajor = 3,
            glesMinor = 2,
            vulkanCapability = a53Cap,
        )

        composeRule.setContent {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                GraphicsSettingsPanel(host = app.host, presetGroup = PaletteFamily.DAYLIGHT)
            }
        }

        val retryButton = composeRule.onNodeWithTag("settings_render_engine_retry_button")
        val _ = retryButton.performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("", app.host.prefs.renderCrashRecoveryNotice)
        assertEquals(RenderEngineBackend.FILAMENT, app.host.renderEngineBackend.value)
        assertEquals(FilamentGraphicsApi.VULKAN, app.host.filamentGraphicsApi.value)
        assertEquals(RenderEngineBackend.FILAMENT.key, app.host.prefs.renderEngineBackendKey)
        assertEquals(FilamentGraphicsApi.VULKAN.key, app.host.prefs.filamentGraphicsApiKey)
        assertEquals(FilamentBackendApi.VULKAN, app.host.renderBackendStatus.value.activeFilamentApi)
        assertFalse(app.host.renderBackendStatus.value.crashRecoveryReverted)
        assertTrue(app.host.renderBackendStatus.value.autoSelectionReason !is VulkanAutoSelectionReason)
    }
}
