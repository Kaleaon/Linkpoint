package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import app.linkpoint.viewer.world.WorldRenderOptimization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GraphicsSettingsTierComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createHostForTier(
        prefsName: String,
        tier: DeviceTier,
        isLowRamDevice: Boolean = false,
    ): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val host = ViewerHost(app, Prefs(sp, DeviceTierDefaults.forTier(tier)))
        host._deviceHardwareProfile.value = DeviceHardwareProfile(isLowRamDevice = isLowRamDevice)
        return host
    }

    @Test
    fun graphicsSettingsDetectedTierUpdatesLiveWhenAsyncProbeReclassifiesToConstrained() {
        val host = createHostForTier("graphics_tier_live_reclassify", DeviceTier.STANDARD)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = host, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        val tierNode = composeRule.onNodeWithTag("settings_graphics_detected_tier")
        val _ = tierNode.performScrollTo()
        val _ = tierNode.assertTextContains("Mid-Range", substring = true)
        val _ = tierNode.assertTextContains("Mid", substring = true)

        composeRule.runOnUiThread {
            host.applyRuntimeDeviceTierReclassification(
                DeviceTier.CONSTRAINED,
                DeviceHardwareProfile(gpuRenderer = "PowerVR Rogue GE8320"),
            )
        }
        composeRule.waitForIdle()

        val _ = tierNode.assertTextContains("Budget", substring = true)
        val _ = tierNode.assertTextContains("Low", substring = true)
    }

    @Test
    fun graphicsSettingsDetectedTierMatchesLowRamAndHighEndProfiles() {
        val lowRamHost = createHostForTier(
            prefsName = "graphics_tier_low_ram",
            tier = DeviceTier.CONSTRAINED,
            isLowRamDevice = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = lowRamHost, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        val tierNode = composeRule.onNodeWithTag("settings_graphics_detected_tier")
        val _ = tierNode.performScrollTo()
        val _ = tierNode.assertTextContains("Low-RAM", substring = true)
        val _ = tierNode.assertTextContains("Low", substring = true)

        composeRule.runOnUiThread {
            lowRamHost.applyRuntimeDeviceTierReclassification(
                DeviceTier.HIGH_END,
                DeviceHardwareProfile(isLowRamDevice = false),
            )
        }
        composeRule.waitForIdle()

        val _ = tierNode.assertTextContains("High-End", substring = true)
        val _ = tierNode.assertTextContains("High", substring = true)
    }

    @Test
    fun freshStandardInstallMatchesMidPresetAndSelectsMidChip() {
        val host = createHostForTier("graphics_standard_mid_preset", DeviceTier.STANDARD)
        assertEquals(GraphicsPreset.MID, WorldRenderOptimization.matchingPreset(host.currentGraphicsSnapshot()))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = host, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        val _ = composeRule.onNodeWithText("Mid ·", substring = true).assertExists()
        composeRule.onNodeWithText("Custom (~Mid)", substring = true).assertDoesNotExist()
        val midChip = composeRule.onNodeWithTag("settings_graphics_preset_mid")
        val _ = midChip.performScrollTo()
        val _ = midChip.assertIsSelected()
    }

    @Test
    fun constrainedDeviceGatesDynamicResolutionAndPostFxInGraphicsSettingsPanel() {
        val host = createHostForTier("graphics_constrained_gating", DeviceTier.CONSTRAINED)
        host.renderBackendStatus.value = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        // Store user-enabled values to verify UI gating does not mutate stored preferences.
        host.setDynamicResolutionEnabled(false)
        host.setDynamicSkyIbl(true)
        host.setGlowOn(true)
        host.setAntiAliasingMode(AntiAliasingMode.TAA)
        host.setSsaoQuality(SsaoQuality.HIGH)
        host.setSsrEnabled(true)
        host.setAuroraGodRaysEnabled(true)
        host.setAuroraSkyEnabled(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = host, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        val dynRes = composeRule.onNodeWithTag("settings_dynamic_res_toggle")
        val _ = dynRes.performScrollTo()
        val _ = dynRes.assertIsOn()
        val _ = dynRes.assertIsNotEnabled()
        val _ = dynRes.assertTextContains("Constrained tier", substring = true)
        val _ = dynRes.assertTextContains("55%–80%", substring = true)

        val _ = composeRule.onNodeWithText("Custom Graphics Settings").performScrollTo()
        val lightingTab = composeRule.onNodeWithTag("settings_graphics_tab_lighting")
        val _ = lightingTab.performScrollTo()
        val _ = lightingTab.performClick()
        composeRule.waitForIdle()

        val glowToggle = composeRule.onNodeWithTag("settings_glow_toggle")
        val _ = glowToggle.performScrollTo()
        val _ = glowToggle.assertIsOff()
        val _ = glowToggle.assertIsNotEnabled()
        val _ = glowToggle.assertTextContains("Constrained tier", substring = true)

        val _ = composeRule.onNodeWithText("Ambient Occlusion (SSAO)").performScrollTo()
        val aaNone = composeRule.onNodeWithTag("settings_aa_none")
        val _ = aaNone.performScrollTo()
        val _ = aaNone.assertIsEnabled()
        val _ = aaNone.assertIsSelected()

        val aaFxaa = composeRule.onNodeWithTag("settings_aa_fxaa")
        val _ = aaFxaa.performScrollTo()
        val _ = aaFxaa.assertIsEnabled()
        val _ = aaFxaa.performClick()
        composeRule.waitForIdle()
        assertEquals(AntiAliasingMode.FXAA, host.antiAliasingMode.value)
        val _ = aaFxaa.assertIsSelected()

        val aaTaa = composeRule.onNodeWithTag("settings_aa_taa")
        val _ = aaTaa.performScrollTo()
        val _ = aaTaa.assertIsNotEnabled()

        val aaMsaa = composeRule.onNodeWithTag("settings_aa_msaa_4x")
        val _ = aaMsaa.performScrollTo()
        val _ = aaMsaa.assertIsNotEnabled()

        val ssaoOff = composeRule.onNodeWithTag("settings_ssao_off")
        val _ = ssaoOff.performScrollTo()
        val _ = ssaoOff.assertIsNotEnabled()
        val _ = ssaoOff.assertIsSelected()

        val ssaoHigh = composeRule.onNodeWithTag("settings_ssao_high")
        val _ = ssaoHigh.performScrollTo()
        val _ = ssaoHigh.assertIsNotEnabled()

        val ssrToggle = composeRule.onNodeWithTag("settings_ssr_toggle")
        val _ = ssrToggle.performScrollTo()
        val _ = ssrToggle.assertIsOff()
        val _ = ssrToggle.assertIsNotEnabled()

        val godRaysToggle = composeRule.onNodeWithTag("settings_god_rays_toggle")
        val _ = godRaysToggle.performScrollTo()
        val _ = godRaysToggle.assertIsOff()
        val _ = godRaysToggle.assertIsNotEnabled()
        composeRule.onNodeWithTag("settings_god_rays_intensity").assertDoesNotExist()

        val skyAuroraToggle = composeRule.onNodeWithTag("settings_sky_aurora_toggle")
        val _ = skyAuroraToggle.performScrollTo()
        val _ = skyAuroraToggle.assertIsOff()
        val _ = skyAuroraToggle.assertIsNotEnabled()
        composeRule.onNodeWithTag("settings_sky_aurora_intensity").assertDoesNotExist()

        val bloomSlider = composeRule.onNodeWithTag("settings_bloom_strength_slider")
        val _ = bloomSlider.performScrollTo()
        val _ = bloomSlider.assertIsNotEnabled()

        // Verify stored preferences were preserved without mutation.
        assertFalse(host.dynamicResolutionEnabled.value)
        assertTrue(host.glowOn.value)
        assertEquals(SsaoQuality.HIGH, host.ssaoQuality.value)
        assertTrue(host.ssrEnabled.value)
        assertTrue(host.auroraSettings.value.godRaysEnabled)
        assertTrue(host.auroraSettings.value.skyAuroraEnabled)
    }

    @Test
    fun constrainedDeviceGatesPostFxAndQualityOverridesInPhototoolsDrawer() {
        val host = createHostForTier("phototools_constrained_gating", DeviceTier.CONSTRAINED)
        host.renderBackendStatus.value = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        host.setDynamicSkyIbl(true)
        host.setGlowOn(true)
        host.setAntiAliasingMode(AntiAliasingMode.MSAA_4X)
        host.setSsaoQuality(SsaoQuality.MEDIUM)
        host.setSsrEnabled(true)
        host.setAuroraGodRaysEnabled(true)
        host.setAuroraSkyEnabled(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = null,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("phototools_tab_environment").performClick()
        composeRule.waitForIdle()

        val postFxNotice = composeRule.onNodeWithTag("phototools_postfx_cap_notice")
        val _ = postFxNotice.performScrollTo()
        val _ = postFxNotice.assertTextContains("Constrained device tier", substring = true)

        val previewChip = composeRule.onNodeWithTag("phototools_aurora_preview")
        val _ = previewChip.performScrollTo()
        val _ = previewChip.assertIsNotEnabled()

        val godRaysSlider = composeRule.onNodeWithTag("phototools_god_rays_slider")
        val _ = godRaysSlider.performScrollTo()
        val _ = godRaysSlider.assertIsNotEnabled()

        val skyAuroraSlider = composeRule.onNodeWithTag("phototools_aurora_intensity")
        val _ = skyAuroraSlider.performScrollTo()
        val _ = skyAuroraSlider.assertIsNotEnabled()

        val bloomSlider = composeRule.onNodeWithTag("phototools_bloom_strength")
        val _ = bloomSlider.performScrollTo()
        val _ = bloomSlider.assertIsNotEnabled()

        val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
        composeRule.waitForIdle()

        val qualityNote = composeRule.onNodeWithTag("phototools_quality_overrides_note")
        val _ = qualityNote.performScrollTo()
        val _ = qualityNote.assertTextContains("Constrained device tier", substring = true)

        val aaNone = composeRule.onNodeWithTag("phototools_aa_none")
        val _ = aaNone.performScrollTo()
        val _ = aaNone.assertIsEnabled()
        val _ = aaNone.assertIsSelected()

        val aaFxaa = composeRule.onNodeWithTag("phototools_aa_fxaa")
        val _ = aaFxaa.performScrollTo()
        val _ = aaFxaa.assertIsEnabled()

        val aaTaa = composeRule.onNodeWithTag("phototools_aa_taa")
        val _ = aaTaa.performScrollTo()
        val _ = aaTaa.assertIsNotEnabled()

        val aaMsaa = composeRule.onNodeWithTag("phototools_aa_msaa_4x")
        val _ = aaMsaa.performScrollTo()
        val _ = aaMsaa.assertIsNotEnabled()

        val ssaoMedium = composeRule.onNodeWithTag("phototools_ssao_medium")
        val _ = ssaoMedium.performScrollTo()
        val _ = ssaoMedium.assertIsNotEnabled()

        val ssrSwitch = composeRule.onNodeWithTag("phototools_ssr_switch")
        val _ = ssrSwitch.performScrollTo()
        val _ = ssrSwitch.assertIsOff()
        val _ = ssrSwitch.assertIsNotEnabled()

        // Stored preferences remain untouched.
        assertTrue(host.glowOn.value)
        assertEquals(AntiAliasingMode.MSAA_4X, host.antiAliasingMode.value)
        assertEquals(SsaoQuality.MEDIUM, host.ssaoQuality.value)
        assertTrue(host.ssrEnabled.value)
    }

    @Test
    fun pbrMaterialsToggleUpdatesPreferenceOnVulkan12AndAutoDisablesOnVulkanBelow12() {
        val host = createHostForTier("graphics_pbr_toggle_vulkan_policy", DeviceTier.STANDARD)
        host.renderBackendStatus.value = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
            vulkanCapability = VulkanCapabilityInfo(
                supported = true,
                major = 1,
                minor = 2,
                patch = 0,
                hardwareLevel = 1,
                sdkInt = 33,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = host, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        val pbrSwitch = composeRule.onNodeWithTag("settings_pbr_materials_toggle")
        val _ = pbrSwitch.performScrollTo()
        val _ = pbrSwitch.assertIsEnabled()
        val _ = pbrSwitch.assertIsOn()

        // User toggles PBR off on Vulkan 1.2+ -> persists to host and Prefs.
        val _ = pbrSwitch.performClick()
        composeRule.waitForIdle()
        assertFalse(host.pbrMaterialsEnabled.value)
        val _ = pbrSwitch.assertIsOff()

        // User toggles PBR back on.
        val _ = pbrSwitch.performClick()
        composeRule.waitForIdle()
        assertTrue(host.pbrMaterialsEnabled.value)
        val _ = pbrSwitch.assertIsOn()

        // Simulate Samsung A53B Vulkan 1.1.2 capability on active Filament Vulkan -> auto-disabled with badge and version label,
        // without mutating stored user preference.
        composeRule.runOnUiThread {
            host.renderBackendStatus.value = host.renderBackendStatus.value.copy(
                activeFilamentApi = app.linkpoint.viewer.world.FilamentBackendApi.VULKAN,
                vulkanCapability = VulkanCapabilityInfo(
                    supported = true,
                    major = 1,
                    minor = 1,
                    patch = 2,
                    hardwareLevel = 1,
                    sdkInt = 33,
                ),
            )
        }
        composeRule.waitForIdle()

        val _ = pbrSwitch.assertIsNotEnabled()
        val _ = pbrSwitch.assertIsOff()
        val _ = pbrSwitch.assertTextContains("Vulkan < 1.2", substring = true)
        val _ = pbrSwitch.assertTextContains("Vulkan 1.1.2", substring = true)
        assertTrue("Auto-disable on Vulkan < 1.2 must not mutate stored user preference", host.pbrMaterialsEnabled.value)

        // Switching the same Vulkan 1.1.2 device to Filament OpenGL ES re-enables the PBR toggle.
        composeRule.runOnUiThread {
            host.renderBackendStatus.value = host.renderBackendStatus.value.copy(
                activeFilamentApi = app.linkpoint.viewer.world.FilamentBackendApi.OPENGL_ES,
            )
        }
        composeRule.waitForIdle()

        val _ = pbrSwitch.assertIsEnabled()
        val _ = pbrSwitch.assertIsOn()
    }

    @Test
    fun predictivePreloadAndShadowDetailGatesFollowBackendTierAndBatterySaverWithoutMutatingPrefs() {
        val host = createHostForTier("graphics_preload_shadow_gating", DeviceTier.CONSTRAINED)
        host.renderBackendStatus.value = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        host.setPredictiveTexturePreloading(true)
        host.setShadowDetail(2)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = host, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        // Filament CONSTRAINED: Predictive Texture Preloading is gated off with Constrained tier badge.
        val preloadToggle = composeRule.onNodeWithTag("settings_predictive_preload_toggle")
        val _ = preloadToggle.performScrollTo()
        val _ = preloadToggle.assertIsOff()
        val _ = preloadToggle.assertIsNotEnabled()
        val _ = preloadToggle.assertTextContains("Constrained tier", substring = true)

        // Switch to Lighting tab: Filament CONSTRAINED keeps Sun / Moon enabled and selected (clamped from 2 -> 1),
        // disables Sun / Moon + Projectors with Constrained tier badge, and keeps Shadow Scale slider visible.
        val lightingTab = composeRule.onNodeWithTag("settings_graphics_tab_lighting")
        val _ = lightingTab.performScrollTo()
        val _ = lightingTab.performClick()
        composeRule.waitForIdle()

        val shadowNone = composeRule.onNodeWithTag("settings_shadow_detail_0")
        val shadowSunMoon = composeRule.onNodeWithTag("settings_shadow_detail_1")
        val shadowProjectors = composeRule.onNodeWithTag("settings_shadow_detail_2")

        val _ = shadowSunMoon.performScrollTo()
        val _ = shadowSunMoon.assertIsEnabled()
        val _ = shadowSunMoon.assertIsSelected()
        val _ = shadowProjectors.performScrollTo()
        val _ = shadowProjectors.assertIsNotEnabled()
        val _ = shadowProjectors.assertTextContains("Constrained tier", substring = true)
        val _ = composeRule.onNodeWithTag("settings_shadow_scale_slider").performScrollTo().assertExists()

        // Enable Battery Saver on Filament CONSTRAINED: Battery Saver takes precedence over Constrained tier on Projectors,
        // while Sun / Moon stays enabled and Shadow Scale slider remains visible.
        composeRule.runOnUiThread {
            host.setBatterySaverEnabled(true)
        }
        composeRule.waitForIdle()

        val _ = shadowSunMoon.performScrollTo()
        val _ = shadowSunMoon.assertIsEnabled()
        val _ = shadowSunMoon.assertIsSelected()
        val _ = shadowProjectors.performScrollTo()
        val _ = shadowProjectors.assertIsNotEnabled()
        val _ = shadowProjectors.assertTextContains("Battery Saver", substring = true)
        val _ = composeRule.onNodeWithTag("settings_shadow_scale_slider").performScrollTo().assertExists()

        // Switch to OpenGL ES 3.0 under Battery Saver + CONSTRAINED:
        // Sun / Moon is disabled with Battery Saver badge, Projectors shows Filament only, None is selected, slider hidden.
        composeRule.runOnUiThread {
            host.renderBackendStatus.value = RenderBackendStatus(
                requestedBackend = RenderEngineBackend.OPENGL_ES,
                activeBackend = RenderEngineBackend.OPENGL_ES,
                detectedGlesMajor = 3,
                detectedGlesMinor = 2,
            )
        }
        composeRule.waitForIdle()

        val _ = shadowNone.performScrollTo()
        val _ = shadowNone.assertIsSelected()
        val _ = shadowSunMoon.performScrollTo()
        val _ = shadowSunMoon.assertIsNotEnabled()
        val _ = shadowSunMoon.assertTextContains("Battery Saver", substring = true)
        val _ = shadowProjectors.performScrollTo()
        val _ = shadowProjectors.assertIsNotEnabled()
        val _ = shadowProjectors.assertTextContains("Filament only", substring = true)
        composeRule.onNodeWithTag("settings_shadow_scale_slider").assertDoesNotExist()

        // Switch to OpenGL ES 2.0 under Battery Saver + CONSTRAINED: ES 3.0+ takes precedence over Battery Saver on Sun / Moon.
        composeRule.runOnUiThread {
            host.renderBackendStatus.value = RenderBackendStatus(
                requestedBackend = RenderEngineBackend.OPENGL_ES,
                activeBackend = RenderEngineBackend.OPENGL_ES,
                detectedGlesMajor = 2,
                detectedGlesMinor = 0,
            )
        }
        composeRule.waitForIdle()

        val _ = shadowSunMoon.performScrollTo()
        val _ = shadowSunMoon.assertIsNotEnabled()
        val _ = shadowSunMoon.assertTextContains("ES 3.0+", substring = true)
        val _ = shadowProjectors.performScrollTo()
        val _ = shadowProjectors.assertIsNotEnabled()
        val _ = shadowProjectors.assertTextContains("Filament only", substring = true)
        composeRule.onNodeWithTag("settings_shadow_scale_slider").assertDoesNotExist()

        // Stored preferences remain unmutated throughout all gating transitions.
        assertTrue(host.predictiveTexturePreloading.value)
        assertEquals(2, host.shadowDetail.value)
    }

    @Test
    fun batterySaverRestoresPredictivePreloadAndShadowDetailCleanlyOnStandardFilament() {
        val host = createHostForTier("graphics_battery_saver_restore", DeviceTier.STANDARD)
        host.renderBackendStatus.value = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        host.setPredictiveTexturePreloading(true)
        host.setShadowDetail(2)
        host.setBatterySaverEnabled(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = host, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        val preloadToggle = composeRule.onNodeWithTag("settings_predictive_preload_toggle")
        val _ = preloadToggle.performScrollTo()
        val _ = preloadToggle.assertIsOff()
        val _ = preloadToggle.assertIsNotEnabled()
        val _ = preloadToggle.assertTextContains("Battery Saver", substring = true)

        // Turning Battery Saver off restores Predictive Texture Preloading and Sun / Moon + Projectors cleanly.
        composeRule.runOnUiThread {
            host.setBatterySaverEnabled(false)
        }
        composeRule.waitForIdle()

        val _ = preloadToggle.performScrollTo()
        val _ = preloadToggle.assertIsEnabled()
        val _ = preloadToggle.assertIsOn()

        val lightingTab = composeRule.onNodeWithTag("settings_graphics_tab_lighting")
        val _ = lightingTab.performScrollTo()
        val _ = lightingTab.performClick()
        composeRule.waitForIdle()

        val shadowProjectors = composeRule.onNodeWithTag("settings_shadow_detail_2")
        val _ = shadowProjectors.performScrollTo()
        val _ = shadowProjectors.assertIsEnabled()
        val _ = shadowProjectors.assertIsSelected()
        val _ = composeRule.onNodeWithTag("settings_shadow_scale_slider").performScrollTo().assertExists()

        assertTrue(host.predictiveTexturePreloading.value)
        assertEquals(2, host.shadowDetail.value)
    }
}
