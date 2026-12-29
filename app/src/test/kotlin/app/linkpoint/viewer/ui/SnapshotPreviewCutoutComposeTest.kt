package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.ReplayMicroVideoClip
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w480dp-h1400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnapshotPreviewCutoutComposeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun chromaGreenBackdropAutoEnablesCutoutCheckerboardAndDisablesOpaqueModes() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        host._deviceTier.value = DeviceTier.STANDARD

        val bitmap = createBitmap(128, 72, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.argb(255, 5, 199, 36))
        val selectedFormat = mutableStateOf(SnapshotFormat.JPEG)
        val clip = ReplayMicroVideoClip(
            mp4Bytes = ByteArray(64) { 1 },
            durationMs = 2_000L,
            presentationTimestampUs = 1_500_000L,
            width = 1280,
            height = 720,
        )

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SnapshotPreviewSheet(
                        host = host,
                        rawBitmap = bitmap,
                        selectedFormat = selectedFormat.value,
                        selectedResolution = SnapshotResolution.NATIVE,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = { selectedFormat.value = it },
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                        studioBackdropMode = StudioBackdropMode.CHROMA_GREEN,
                        motionReplayClip = clip,
                    )
                }
            }
            composeRule.waitForIdle()

            // Cutout controls and checkerboard preview appear automatically for CHROMA_GREEN.
            composeRule.onNodeWithTag("snapshot_preview_checkerboard").assertExists()
            composeRule.onNodeWithTag("snapshot_preview_cutout_section").assertExists()
            composeRule.onNodeWithTag("snapshot_preview_cutout_toggle").assertExists()
            composeRule.onNodeWithTag("snapshot_preview_sticker_webp_toggle").assertExists()
            composeRule.onNodeWithTag("snapshot_preview_cutout_tolerance_slider").assertExists()

            // Incompatible opaque-only modes are disabled while Transparent Cutout is active.
            composeRule.onNodeWithTag("snapshot_preview_fmt_jpeg").assertIsNotEnabled()
            composeRule.onNodeWithTag("snapshot_preview_fmt_ultra_hdr").assertIsNotEnabled()
            composeRule.onNodeWithTag("snapshot_preview_fmt_png").assertIsEnabled()
            composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").assertIsNotEnabled()
            composeRule.onNodeWithTag("snapshot_preview_animated_webp_toggle").assertIsNotEnabled()

            // Caption reflects PNG export by default.
            composeRule.onNodeWithTag("snapshot_preview_resolution_caption")
                .assertTextContains("PNG", substring = true)

            // Enabling Sticker WebP updates the caption to 512 × 512 Sticker WebP.
            composeRule.onNodeWithTag("snapshot_preview_sticker_webp_toggle")
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_resolution_caption")
                .assertTextContains("512 × 512", substring = true)
            composeRule.onNodeWithTag("snapshot_preview_resolution_caption")
                .assertTextContains("Sticker WebP", substring = true)

            // Toggling Transparent Cutout off hides checkerboard and re-enables opaque formats.
            composeRule.onNodeWithTag("snapshot_preview_cutout_toggle")
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("snapshot_preview_checkerboard").assertDoesNotExist()
            composeRule.onNodeWithTag("snapshot_preview_sticker_webp_toggle").assertDoesNotExist()
            composeRule.onNodeWithTag("snapshot_preview_fmt_jpeg").assertIsEnabled()
            composeRule.onNodeWithTag("snapshot_preview_motion_photo_toggle").assertIsEnabled()
        } finally {
            host._deviceTier.value = previousTier
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    @Test
    fun nonChromaBackdropsHideCutoutControlsAndLeaveExistingFlowsUnchanged() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val previousTier = host._deviceTier.value
        host._deviceTier.value = DeviceTier.STANDARD

        val bitmap = createBitmap(128, 72, Bitmap.Config.ARGB_8888)
        val backdrop = mutableStateOf(StudioBackdropMode.WORLD)

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SnapshotPreviewSheet(
                        host = host,
                        rawBitmap = bitmap,
                        selectedFormat = SnapshotFormat.JPEG,
                        selectedResolution = SnapshotResolution.NATIVE,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                        studioBackdropMode = backdrop.value,
                    )
                }
            }

            listOf(
                StudioBackdropMode.WORLD,
                StudioBackdropMode.STUDIO_BLACK,
                StudioBackdropMode.STUDIO_WHITE,
                StudioBackdropMode.SOFT_SLATE,
            ).forEach { mode ->
                backdrop.value = mode
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("snapshot_preview_cutout_section").assertDoesNotExist()
                composeRule.onNodeWithTag("snapshot_preview_checkerboard").assertDoesNotExist()
                composeRule.onNodeWithTag("snapshot_preview_fmt_jpeg").assertIsDisplayed().assertIsEnabled()
            }
        } finally {
            host._deviceTier.value = previousTier
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
