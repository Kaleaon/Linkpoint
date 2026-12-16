package app.linkpoint.viewer.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.graphics.createBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h600dp", application = TestLinkpointApp::class)
class SafeAreaInsetsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun dispatchInsets(
        view: View,
        statusTop: Int = 0,
        navBottom: Int = 0,
        captionTop: Int = 0,
        cutoutLeft: Int = 0,
        cutoutTop: Int = 0,
        cutoutRight: Int = 0,
        cutoutBottom: Int = 0,
        imeBottom: Int = 0,
    ) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusTop, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBottom))
            .setInsets(WindowInsetsCompat.Type.captionBar(), Insets.of(0, captionTop, 0, 0))
            .setInsets(
                WindowInsetsCompat.Type.displayCutout(),
                Insets.of(cutoutLeft, cutoutTop, cutoutRight, cutoutBottom),
            )
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imeBottom))
            .build()
        val _ = ViewCompat.dispatchApplyWindowInsets(view, insets)
    }

    @Test
    fun shellTopBarFrameClearsDesktopCaptionBarAndSideDisplayCutouts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 300.dp)) {
                    ShellTopBarFrame(
                        host = app.host,
                        modifier = Modifier
                            .background(Color.Black)
                            .testTag("top_bar_frame"),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("top_bar_action_row"),
                        ) {
                            Text("Header Action")
                        }
                    }
                }
            }
        }

        val density = hostView.resources.displayMetrics.density
        val captionPx = (44f * density).toInt()
        val leftCutoutPx = (36f * density).toInt()
        val rightCutoutPx = (24f * density).toInt()

        composeRule.runOnUiThread {
            dispatchInsets(
                view = hostView,
                statusTop = (20f * density).toInt(),
                captionTop = captionPx,
                cutoutLeft = leftCutoutPx,
                cutoutRight = rightCutoutPx,
            )
        }
        composeRule.waitForIdle()

        val frameBounds = composeRule.onNodeWithTag("top_bar_frame").getUnclippedBoundsInRoot()
        val contentBounds = composeRule.onNodeWithTag("top_bar_action_row").getUnclippedBoundsInRoot()

        // Full-bleed top bar background starts at (0, 0) while interactive content clears captionBar and cutouts.
        assertEquals(0f, frameBounds.top.value, 1f)
        assertTrue(
            "Top bar content top (${contentBounds.top}) must clear desktop captionBar (44.dp)",
            contentBounds.top >= 43.dp,
        )
        assertTrue(
            "Top bar content left (${contentBounds.left}) must clear start display cutout (36.dp)",
            contentBounds.left >= 35.dp,
        )
        assertTrue(
            "Top bar content right (${contentBounds.right}) must clear end display cutout (24.dp from 400.dp)",
            contentBounds.right <= 377.dp,
        )
    }

    @Test
    fun scrollableShellRailClearsStartCutoutCaptionBarAndMirrorsInRtl() {
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(Modifier.size(width = 400.dp, height = 300.dp)) {
                        Row(Modifier.fillMaxSize()) {
                            ScrollableShellRail(
                                baseWidth = 88.dp,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .background(Color.DarkGray)
                                    .testTag("rtl_rail_root"),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("rtl_rail_item"),
                                ) {
                                    Text("Tab")
                                }
                            }
                        }
                    }
                }
            }
        }

        val density = hostView.resources.displayMetrics.density
        composeRule.runOnUiThread {
            dispatchInsets(
                view = hostView,
                captionTop = (40f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutRight = (48f * density).toInt(), // Start edge in RTL
            )
        }
        composeRule.waitForIdle()

        val itemBounds = composeRule.onNodeWithTag("rtl_rail_item").getUnclippedBoundsInRoot()
        assertTrue(
            "RTL rail item top (${itemBounds.top}) must clear captionBar (40.dp)",
            itemBounds.top >= 39.dp,
        )
        assertTrue(
            "RTL rail item right (${itemBounds.right}) must clear RTL start cutout (48.dp from 400.dp)",
            itemBounds.right <= 353.dp,
        )
        val itemWidth = itemBounds.right - itemBounds.left
        assertTrue(
            "Rail item width ($itemWidth) must retain full adaptive width instead of being squished by cutout",
            itemWidth >= 87.dp,
        )
    }

    @Test
    fun shellScaffoldFramePreventsDoublePaddingOnNestedSafeDrawingHudAndLiftsForIme() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        lateinit var hostView: View
        val state = ShellChromeState(
            title = "Test Region",
            subtitle = "128, 128, 25",
            balance = "L$ 0",
            isWide = false,
            snack = SnackbarHostState(),
            host = app.host,
            onOpenBalance = {},
            onOpenMyProfile = {},
            onOpenAppearance = {},
            onLogout = {},
            selectedDestination = NavDestination.WORLD,
            onSelectDestination = {},
        )

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    ShellScaffoldFrame(
                        state = state,
                        topBar = {
                            ShellTopBarFrame(
                                host = app.host,
                                modifier = Modifier.testTag("scaffold_top_bar"),
                            ) {
                                Box(Modifier.fillMaxWidth().height(48.dp))
                            }
                        },
                    ) {
                        // Simulates WorldScreen's nested WindowInsets.safeDrawing HUD container.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .testTag("nested_world_hud"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .size(48.dp)
                                    .testTag("hud_top_start_control"),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("chat_composer_box"),
                            )
                        }
                    }
                }
            }
        }

        val density = hostView.resources.displayMetrics.density
        composeRule.runOnUiThread {
            dispatchInsets(
                view = hostView,
                statusTop = (24f * density).toInt(),
                captionTop = (40f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutLeft = (32f * density).toInt(),
                cutoutRight = (20f * density).toInt(),
                imeBottom = (200f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val topBarBounds = composeRule.onNodeWithTag("scaffold_top_bar").getUnclippedBoundsInRoot()
        val hudControlBounds = composeRule.onNodeWithTag("hud_top_start_control").getUnclippedBoundsInRoot()
        val composerBounds = composeRule.onNodeWithTag("chat_composer_box").getUnclippedBoundsInRoot()

        // Top bar includes captionTop (40.dp) + 48.dp action content (plus ErrorRecoveryBanner if offline).
        assertTrue(
            "Top bar bottom (${topBarBounds.bottom}) must include captionTop (40.dp) + content (48.dp)",
            topBarBounds.bottom >= 87.dp,
        )
        // Nested WindowInsets.safeDrawing HUD starts directly below topBar with ZERO double top padding.
        assertEquals(topBarBounds.bottom.value, hudControlBounds.top.value, 2f)
        // Single start offset: cutoutLeft (32.dp) (NOT 64.dp from double padding).
        assertEquals(32f, hudControlBounds.left.value, 2f)
        // Composer bottom sits at 600 - 200 (IME) = 400.dp (NOT double-padded by navBottom + IME).
        assertEquals(400f, composerBounds.bottom.value, 2f)
    }

    @Test
    fun notificationCenterDrawerClearsDisplayCutoutsAndCaptionBars() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    NotificationCenterDrawer(
                        host = app.host,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val dialogDecorView = ShadowDialog.getLatestDialog()?.window?.decorView ?: hostView
        val density = dialogDecorView.resources.displayMetrics.density
        val dialogWidthDp = dialogDecorView.width / density
        val dialogHeightDp = dialogDecorView.height / density

        composeRule.runOnUiThread {
            dispatchInsets(
                view = dialogDecorView,
                captionTop = (44f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val closeBounds = composeRule.onNodeWithTag("notification_drawer_close").getUnclippedBoundsInRoot()
        assertTrue(
            "NotificationCenterDrawer close button top (${closeBounds.top}) must clear captionBar (44.dp)",
            closeBounds.top >= 43.dp,
        )
        assertTrue(
            "NotificationCenterDrawer close button right (${closeBounds.right}) must clear end cutout (36.dp from ${dialogWidthDp}dp)",
            closeBounds.right <= (dialogWidthDp - 35f).dp,
        )
        val drawerBounds = composeRule.onNodeWithTag("notification_center_drawer").getUnclippedBoundsInRoot()
        assertTrue(
            "NotificationCenterDrawer bottom (${drawerBounds.bottom}) must clear navBar (24.dp from ${dialogHeightDp}dp)",
            drawerBounds.bottom <= (dialogHeightDp - 23f).dp,
        )
    }

    @Test
    fun placesDrawerClearsDisplayCutoutsCaptionBarAndIme() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    PlacesDrawer(
                        host = app.host,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val dialogDecorView = ShadowDialog.getLatestDialog()?.window?.decorView ?: hostView
        val density = dialogDecorView.resources.displayMetrics.density
        val dialogWidthDp = dialogDecorView.width / density
        val dialogHeightDp = dialogDecorView.height / density

        composeRule.runOnUiThread {
            dispatchInsets(
                view = dialogDecorView,
                captionTop = (44f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
                imeBottom = (180f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val closeBounds = composeRule.onNodeWithContentDescription("Close Places").getUnclippedBoundsInRoot()
        assertTrue(
            "PlacesDrawer close button top (${closeBounds.top}) must clear captionBar (44.dp)",
            closeBounds.top >= 43.dp,
        )
        assertTrue(
            "PlacesDrawer close button right (${closeBounds.right}) must clear end cutout (36.dp from ${dialogWidthDp}dp)",
            closeBounds.right <= (dialogWidthDp - 35f).dp,
        )
        val drawerBounds = composeRule.onNodeWithTag("places_drawer").getUnclippedBoundsInRoot()
        assertTrue(
            "PlacesDrawer bottom (${drawerBounds.bottom}) must clear IME (180.dp from ${dialogHeightDp}dp)",
            drawerBounds.bottom <= (dialogHeightDp - 179f).dp,
        )
    }

    @Test
    fun snapshotPreviewSheetClearsSystemBarsCutoutsCaptionBarAndIme() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        lateinit var hostView: View
        val previewBitmap = createBitmap(64, 36)

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    SnapshotPreviewSheet(
                        host = app.host,
                        rawBitmap = previewBitmap,
                        selectedFormat = SnapshotFormat.PNG,
                        selectedResolution = SnapshotResolution.NATIVE,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val dialogDecorView = ShadowDialog.getLatestDialog()?.window?.decorView ?: hostView
        val density = dialogDecorView.resources.displayMetrics.density
        val dialogWidthDp = dialogDecorView.width / density
        val dialogHeightDp = dialogDecorView.height / density

        // First verify clearance with status bar, caption bar, side display cutouts, and navigation bar.
        composeRule.runOnUiThread {
            dispatchInsets(
                view = dialogDecorView,
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutLeft = (28f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val sheetBounds = composeRule.onNodeWithTag("snapshot_preview_sheet").getUnclippedBoundsInRoot()
        val retakeBounds = composeRule.onNodeWithTag("snapshot_preview_retake").getUnclippedBoundsInRoot()
        val closeBounds = composeRule.onNodeWithTag("snapshot_preview_close").getUnclippedBoundsInRoot()

        assertTrue(
            "SnapshotPreviewSheet top (${sheetBounds.top}) must clear captionBar (44.dp)",
            sheetBounds.top >= 43.dp,
        )
        assertTrue(
            "SnapshotPreviewSheet left (${sheetBounds.left}) must clear start cutout (28.dp)",
            sheetBounds.left >= 27.dp,
        )
        assertTrue(
            "SnapshotPreviewSheet right (${sheetBounds.right}) must clear end cutout (36.dp from ${dialogWidthDp}dp)",
            sheetBounds.right <= (dialogWidthDp - 35f).dp,
        )
        assertTrue(
            "SnapshotPreviewSheet bottom (${sheetBounds.bottom}) must clear navBar (24.dp from ${dialogHeightDp}dp)",
            sheetBounds.bottom <= (dialogHeightDp - 23f).dp,
        )
        assertTrue(
            "SnapshotPreviewSheet Retake button top (${retakeBounds.top}) must clear captionBar (44.dp)",
            retakeBounds.top >= 43.dp,
        )
        assertTrue(
            "SnapshotPreviewSheet Close button top (${closeBounds.top}) must clear captionBar (44.dp)",
            closeBounds.top >= 43.dp,
        )
        assertTrue(
            "SnapshotPreviewSheet Close button right (${closeBounds.right}) must clear end cutout (36.dp from ${dialogWidthDp}dp)",
            closeBounds.right <= (dialogWidthDp - 35f).dp,
        )

        // Next verify clearance when soft keyboard (IME) is also open.
        composeRule.runOnUiThread {
            dispatchInsets(
                view = dialogDecorView,
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutLeft = (28f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
                imeBottom = (180f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val sheetBoundsWithIme = composeRule.onNodeWithTag("snapshot_preview_sheet").getUnclippedBoundsInRoot()
        val retakeBoundsWithIme = composeRule.onNodeWithTag("snapshot_preview_retake").getUnclippedBoundsInRoot()
        val closeBoundsWithIme = composeRule.onNodeWithTag("snapshot_preview_close").getUnclippedBoundsInRoot()

        assertTrue(
            "SnapshotPreviewSheet bottom (${sheetBoundsWithIme.bottom}) must clear IME (180.dp from ${dialogHeightDp}dp)",
            sheetBoundsWithIme.bottom <= (dialogHeightDp - 179f).dp,
        )
        assertTrue(
            "SnapshotPreviewSheet Retake button top (${retakeBoundsWithIme.top}) must clear captionBar with IME open (44.dp)",
            retakeBoundsWithIme.top >= 43.dp,
        )
        assertTrue(
            "SnapshotPreviewSheet Close button top (${closeBoundsWithIme.top}) must clear captionBar with IME open (44.dp)",
            closeBoundsWithIme.top >= 43.dp,
        )
        assertTrue(
            "SnapshotPreviewSheet Close button right (${closeBoundsWithIme.right}) must clear end cutout with IME open (36.dp from ${dialogWidthDp}dp)",
            closeBoundsWithIme.right <= (dialogWidthDp - 35f).dp,
        )
    }
}
