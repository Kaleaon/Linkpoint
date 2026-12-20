package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.CustomSnapshotSize
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PhototoolsCompositionAndCustomResolutionComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun phototoolsDrawerTogglesGuidesFrameMaskAndCustomResolutionControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var guideMode by mutableStateOf(CompositionGuideMode.OFF)
        var showMask by mutableStateOf(false)
        var resolution by mutableStateOf(SnapshotResolution.NATIVE)
        var customSize by mutableStateOf(CustomSnapshotSize(width = 1440, height = 1800, lockAspectRatio = true))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = null,
                    captureMode = PhototoolsCaptureMode.PHOTO,
                    selectedResolution = resolution,
                    onSelectResolution = { resolution = it },
                    compositionGuideMode = guideMode,
                    onSelectCompositionGuideMode = { guideMode = it },
                    showAspectFrameMask = showMask,
                    onToggleAspectFrameMask = { showMask = it },
                    customSnapshotSize = customSize,
                    onCustomSnapshotSizeChange = { customSize = it },
                )
            }
        }

        // Guide chips toggle state cleanly
        val _ = composeRule.onNodeWithTag("phototools_guide_off").performScrollTo().assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_guide_rule_of_thirds").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CompositionGuideMode.RULE_OF_THIRDS, guideMode)
        val _ = composeRule.onNodeWithTag("phototools_guide_rule_of_thirds").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_guide_off").assertIsNotSelected()

        val _ = composeRule.onNodeWithTag("phototools_guide_golden_ratio").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CompositionGuideMode.GOLDEN_RATIO, guideMode)

        val _ = composeRule.onNodeWithTag("phototools_guide_center_crosshair").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(CompositionGuideMode.CENTER_CROSSHAIR, guideMode)

        // Frame Mask toggle chip flips state
        val _ = composeRule.onNodeWithTag("phototools_frame_mask_chip").performScrollTo().assertIsNotSelected().performClick()
        composeRule.waitForIdle()
        assertTrue(showMask)
        val _ = composeRule.onNodeWithTag("phototools_frame_mask_chip").assertIsSelected()

        // Custom dimension strip is hidden until Custom resolution is selected
        composeRule.onNodeWithTag("phototools_custom_dimensions_row").assertDoesNotExist()

        // Selecting Custom reveals Width, Height, 48dp Lock Aspect, and 48dp Swap Orientation controls
        val _ = composeRule.onNodeWithTag("phototools_res_custom").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(SnapshotResolution.CUSTOM, resolution)
        val _ = composeRule.onNodeWithTag("phototools_custom_dimensions_row").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("phototools_custom_lock_aspect")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertFalse(customSize.lockAspectRatio)

        val _ = composeRule.onNodeWithTag("phototools_custom_swap_orientation")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1800, customSize.width)
        assertEquals(1440, customSize.height)
    }

    @Test
    fun phototoolsCompositionOverlayRendersOnlyWhenVisibleAndActive() {
        var visible by mutableStateOf(true)
        var guideMode by mutableStateOf(CompositionGuideMode.OFF)
        var showMask by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(360.dp, 640.dp)) {
                    PhototoolsCompositionOverlay(
                        visible = visible,
                        guideMode = guideMode,
                        showAspectFrameMask = showMask,
                        resolution = SnapshotResolution.PORTRAIT_4_5,
                        customSnapshotSize = CustomSnapshotSize(),
                        deviceTier = DeviceTier.STANDARD,
                    )
                }
            }
        }

        // Hidden when both guideMode == OFF and showAspectFrameMask == false
        composeRule.onNodeWithTag("world_phototools_composition_overlay").assertDoesNotExist()

        // Visible when Rule of Thirds enabled
        guideMode = CompositionGuideMode.RULE_OF_THIRDS
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_phototools_composition_overlay").assertIsDisplayed()

        // Hidden during 360 capture (visible = false)
        visible = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_phototools_composition_overlay").assertDoesNotExist()

        // Visible when Frame Mask alone is enabled
        visible = true
        guideMode = CompositionGuideMode.OFF
        showMask = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_phototools_composition_overlay").assertIsDisplayed()
    }

    @Test
    fun snapshotPreviewSheetCustomEditsUpdateDimensionsAndInvalidateUploadQuote() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val bitmap = createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        var resolution by mutableStateOf(SnapshotResolution.CUSTOM)
        var customSize by mutableStateOf(CustomSnapshotSize(width = 1440, height = 1800, lockAspectRatio = true))
        var is360 by mutableStateOf(false)

        val stubQuote = AssetUploadQuote(
            assetType = "texture",
            inventoryType = "snapshot",
            assetTypeCode = 0,
            invTypeCode = 15,
            folderId = UUID.randomUUID(),
            name = "Test",
            description = "",
            nextOwnerMask = 581632,
            uploaderUrl = "https://sim.example/upload",
            uploadPrice = 10,
            state = "upload",
        )

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    CompositionLocalProvider(
                        LocalSnapshotUploadQuoteProvider provides { _, _ -> stubQuote },
                    ) {
                        SnapshotPreviewSheet(
                            host = host,
                            rawBitmap = bitmap,
                            selectedFormat = SnapshotFormat.JPEG,
                            selectedResolution = resolution,
                            customSnapshotSize = customSize,
                            onCustomSnapshotSizeChange = { customSize = it },
                            hideHudBeforeCapture = false,
                            retaking = false,
                            onSelectFormat = {},
                            onSelectResolution = { resolution = it },
                            onHideHudBeforeCaptureChange = {},
                            onRetake = {},
                            onDismiss = {},
                            is360Panorama = is360,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Initial caption reflects 1440 x 1800 custom size
            val _ = composeRule.onNodeWithTag("snapshot_preview_resolution_caption")
                .assertTextContains("1440 × 1800", substring = true)

            // Step 1: request quote -> fee shows L$10
            val _ = composeRule.onNodeWithTag("snapshot_preview_upload_action").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    val _ = composeRule.onNodeWithTag("snapshot_preview_fee")
                        .assertTextContains("L$10", substring = true)
                    true
                }.getOrDefault(false)
            }

            // Editing width with aspect-ratio lock updates height proportionally and invalidates quote
            composeRule.onNodeWithTag("snapshot_preview_custom_width")
                .performScrollTo()
                .performTextReplacement("800")
            composeRule.waitForIdle()
            assertEquals(800, customSize.width)
            assertEquals(1000, customSize.height)
            val _ = composeRule.onNodeWithTag("snapshot_preview_resolution_caption")
                .performScrollTo()
                .assertTextContains("800 × 1000", substring = true)
            val _ = composeRule.onNodeWithTag("snapshot_preview_fee")
                .performScrollTo()
                .assertTextContains("Quote on upload", substring = true)

            // Re-quote, then toggle aspect-lock -> invalidates quote again
            val _ = composeRule.onNodeWithTag("snapshot_preview_upload_action").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    val _ = composeRule.onNodeWithTag("snapshot_preview_fee")
                        .assertTextContains("L$10", substring = true)
                    true
                }.getOrDefault(false)
            }
            val _ = composeRule.onNodeWithTag("snapshot_preview_custom_lock_aspect").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertFalse(customSize.lockAspectRatio)
            val _ = composeRule.onNodeWithTag("snapshot_preview_fee")
                .performScrollTo()
                .assertTextContains("Quote on upload", substring = true)

            // 360 panorama mode hides custom dimension inputs and locks to native panorama dimensions
            is360 = true
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_custom_dimensions_row").assertDoesNotExist()
            val _ = composeRule.onNodeWithTag("snapshot_preview_resolution_caption")
                .performScrollTo()
                .assertTextContains("320 × 180", substring = true)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
