package app.linkpoint.viewer.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.Insets
import androidx.core.graphics.createBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.AdaptiveSheetArchetype
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDockedSheetSurface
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
    fun shellBottomBarClearsLandscapeDisplayCutoutsAndNavBarInLtr() {
        verifyShellBottomBarSafeArea(LayoutDirection.Ltr)
    }

    @Test
    fun shellBottomBarClearsLandscapeDisplayCutoutsAndNavBarInRtl() {
        verifyShellBottomBarSafeArea(LayoutDirection.Rtl)
    }

    private fun verifyShellBottomBarSafeArea(layoutDirection: LayoutDirection) {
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
                CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                    Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                        SwissGridShell(state = state) {
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }

        val density = hostView.resources.displayMetrics.density
        composeRule.runOnUiThread {
            dispatchInsets(
                view = hostView,
                navBottom = (24f * density).toInt(),
                cutoutLeft = (40f * density).toInt(),
                cutoutRight = (28f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onNodeWithTag("shell_swiss_root").getUnclippedBoundsInRoot()
        val barBounds = composeRule.onNodeWithTag("shell_swiss_bar").getUnclippedBoundsInRoot()
        val firstTabBounds = composeRule
            .onNodeWithTag("nav_tab_${NavDestination.COMPACT_ITEMS.first().testTagKey}")
            .getUnclippedBoundsInRoot()
        val lastTabBounds = composeRule
            .onNodeWithTag("nav_tab_${NavDestination.COMPACT_ITEMS.last().testTagKey}")
            .getUnclippedBoundsInRoot()

        // Outer shell spans full edge-to-edge viewport while inner safeBottomBarPadding clears cutouts and nav bar.
        assertEquals(0f, rootBounds.left.value, 1f)
        assertEquals(400f, rootBounds.right.value, 1f)
        assertEquals(600f, rootBounds.bottom.value, 1f)
        assertEquals(40f, barBounds.left.value, 2f)
        assertEquals(372f, barBounds.right.value, 2f)
        assertEquals(576f, barBounds.bottom.value, 2f)

        val minTabLeft = minOf(firstTabBounds.left.value, lastTabBounds.left.value)
        val maxTabRight = maxOf(firstTabBounds.right.value, lastTabBounds.right.value)
        val maxTabBottom = maxOf(firstTabBounds.bottom.value, lastTabBounds.bottom.value)

        // Tabs clear left cutout (40.dp), right cutout (28.dp), and nav bar (24.dp) without double padding.
        assertEquals(40f, minTabLeft, 2f)
        assertEquals(372f, maxTabRight, 2f)
        assertEquals(576f, maxTabBottom, 2f)
    }

    @Test
    fun themedDockedSheetSurfaceClearsLandscapeCutoutsNavBarAndImeInLtr() {
        verifyThemedDockedSheetSafeArea(LayoutDirection.Ltr)
    }

    @Test
    fun themedDockedSheetSurfaceClearsLandscapeCutoutsNavBarAndImeInRtl() {
        verifyThemedDockedSheetSafeArea(LayoutDirection.Rtl)
    }

    private fun verifyThemedDockedSheetSafeArea(layoutDirection: LayoutDirection) {
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                    Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                        ThemedDockedSheetSurface(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .testTag("docked_sheet_surface"),
                            applyNavigationBarsPadding = true,
                            applyImePadding = true,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("docked_sheet_body"),
                            ) {
                                Text("Sheet Body")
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
                navBottom = (24f * density).toInt(),
                cutoutLeft = (40f * density).toInt(),
                cutoutRight = (28f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val surfaceBounds = composeRule.onNodeWithTag("docked_sheet_surface").getUnclippedBoundsInRoot()
        val bodyBounds = composeRule.onNodeWithTag("docked_sheet_body").getUnclippedBoundsInRoot()

        // Full-bleed sheet surface extends to edges while body clears horizontal cutouts and nav bar.
        assertEquals(0f, surfaceBounds.left.value, 1f)
        assertEquals(400f, surfaceBounds.right.value, 1f)
        assertEquals(600f, surfaceBounds.bottom.value, 1f)
        assertEquals(40f, bodyBounds.left.value, 2f)
        assertEquals(372f, bodyBounds.right.value, 2f)
        assertEquals(576f, bodyBounds.bottom.value, 2f)

        // Dispatch IME insets and verify body lifts above IME without double-counting navBar + IME.
        composeRule.runOnUiThread {
            dispatchInsets(
                view = hostView,
                navBottom = (24f * density).toInt(),
                cutoutLeft = (40f * density).toInt(),
                cutoutRight = (28f * density).toInt(),
                imeBottom = (180f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val imeBodyBounds = composeRule.onNodeWithTag("docked_sheet_body").getUnclippedBoundsInRoot()
        assertEquals(40f, imeBodyBounds.left.value, 2f)
        assertEquals(372f, imeBodyBounds.right.value, 2f)
        assertEquals(420f, imeBodyBounds.bottom.value, 2f)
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

    @Test
    fun defaultThemedDialogClearsSystemBarsCutoutsCaptionBarAndIme() {
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    ThemedDialog(
                        title = "Safe Area Dialog",
                        onDismissRequest = {},
                        widthFraction = 1f,
                        fillMaxHeight = true,
                        closeTestTag = "default_themed_dialog_close",
                        confirmButton = {
                            ThemedButton(
                                onClick = {},
                                modifier = Modifier.testTag("default_themed_dialog_confirm"),
                            ) {
                                Text("Confirm")
                            }
                        },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .testTag("default_themed_dialog_body"),
                        ) {
                            Text("Dialog Body")
                        }
                    }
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
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutLeft = (28f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val closeBounds = composeRule.onNodeWithTag("tool_panel_close").getUnclippedBoundsInRoot()
        val bodyBounds = composeRule.onNodeWithTag("default_themed_dialog_body").getUnclippedBoundsInRoot()
        val confirmBounds = composeRule.onNodeWithTag("default_themed_dialog_confirm").getUnclippedBoundsInRoot()

        assertTrue(
            "ThemedDialog close button top (${closeBounds.top}) must clear captionBar (44.dp)",
            closeBounds.top >= 43.dp,
        )
        assertTrue(
            "ThemedDialog close button right (${closeBounds.right}) must clear end cutout (36.dp from ${dialogWidthDp}dp)",
            closeBounds.right <= (dialogWidthDp - 35f).dp,
        )
        assertTrue(
            "ThemedDialog body left (${bodyBounds.left}) must clear start cutout (28.dp)",
            bodyBounds.left >= 27.dp,
        )
        assertTrue(
            "ThemedDialog confirm button bottom (${confirmBounds.bottom}) must clear navBar (24.dp from ${dialogHeightDp}dp)",
            confirmBounds.bottom <= (dialogHeightDp - 23f).dp,
        )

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

        val closeBoundsWithIme = composeRule.onNodeWithTag("tool_panel_close").getUnclippedBoundsInRoot()
        val confirmBoundsWithIme = composeRule.onNodeWithTag("default_themed_dialog_confirm").getUnclippedBoundsInRoot()

        assertTrue(
            "ThemedDialog confirm button bottom (${confirmBoundsWithIme.bottom}) must clear IME (180.dp from ${dialogHeightDp}dp)",
            confirmBoundsWithIme.bottom <= (dialogHeightDp - 179f).dp,
        )
        assertTrue(
            "ThemedDialog close button top (${closeBoundsWithIme.top}) must clear captionBar with IME open (44.dp)",
            closeBoundsWithIme.top >= 43.dp,
        )
        assertTrue(
            "ThemedDialog close button right (${closeBoundsWithIme.right}) must clear end cutout with IME open (36.dp from ${dialogWidthDp}dp)",
            closeBoundsWithIme.right <= (dialogWidthDp - 35f).dp,
        )
    }

    @Test
    fun customDecorFitsThemedDialogStillClearsSafeAreaInsets() {
        lateinit var dialogView: View

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    ThemedDialog(
                        title = "Custom Props Dialog",
                        onDismissRequest = {},
                        widthFraction = 1f,
                        fillMaxHeight = true,
                        properties = DialogProperties(
                            usePlatformDefaultWidth = false,
                            decorFitsSystemWindows = true,
                        ),
                        closeTestTag = "custom_props_dialog_close",
                    ) {
                        dialogView = LocalView.current
                        Box(Modifier.fillMaxWidth().height(80.dp))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val density = dialogView.resources.displayMetrics.density
        val dialogWidthDp = dialogView.width / density

        // Simulate Android 15+ enforced edge-to-edge delivering unconsumed insets into a
        // Dialog whose caller explicitly passed decorFitsSystemWindows = true.
        composeRule.runOnUiThread {
            dispatchInsets(
                view = dialogView,
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutLeft = (28f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val closeBounds = composeRule.onNodeWithTag("tool_panel_close").getUnclippedBoundsInRoot()
        assertTrue(
            "Custom DialogProperties ThemedDialog close button top (${closeBounds.top}) must clear captionBar (44.dp)",
            closeBounds.top >= 43.dp,
        )
        assertTrue(
            "Custom DialogProperties ThemedDialog close button right (${closeBounds.right}) must clear end cutout (36.dp from ${dialogWidthDp}dp)",
            closeBounds.right <= (dialogWidthDp - 35f).dp,
        )
    }

    @Test
    fun defaultThemedAlertDialogClearsSystemBarsCutoutsCaptionBarAndIme() {
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    ThemedAlertDialog(
                        onDismissRequest = {},
                        title = {
                            Text(
                                text = "Safe Area Alert",
                                modifier = Modifier.testTag("default_alert_title"),
                            )
                        },
                        text = {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(520.dp)
                                    .testTag("default_alert_body"),
                            ) {
                                Text("Alert Body")
                            }
                        },
                        confirmButton = {
                            ThemedButton(
                                onClick = {},
                                modifier = Modifier.testTag("default_alert_confirm"),
                            ) {
                                Text("OK")
                            }
                        },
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
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                navBottom = (24f * density).toInt(),
                cutoutLeft = (28f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val titleBounds = composeRule.onNodeWithTag("default_alert_title").getUnclippedBoundsInRoot()
        val confirmBounds = composeRule.onNodeWithTag("default_alert_confirm").getUnclippedBoundsInRoot()

        assertTrue(
            "ThemedAlertDialog title top (${titleBounds.top}) must clear captionBar (44.dp)",
            titleBounds.top >= 43.dp,
        )
        assertTrue(
            "ThemedAlertDialog title left (${titleBounds.left}) must clear start cutout (28.dp)",
            titleBounds.left >= 27.dp,
        )
        assertTrue(
            "ThemedAlertDialog confirm button right (${confirmBounds.right}) must clear end cutout (36.dp from ${dialogWidthDp}dp)",
            confirmBounds.right <= (dialogWidthDp - 35f).dp,
        )
        assertTrue(
            "ThemedAlertDialog confirm button bottom (${confirmBounds.bottom}) must clear navBar (24.dp from ${dialogHeightDp}dp)",
            confirmBounds.bottom <= (dialogHeightDp - 23f).dp,
        )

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

        val titleBoundsWithIme = composeRule.onNodeWithTag("default_alert_title").getUnclippedBoundsInRoot()
        val confirmBoundsWithIme = composeRule.onNodeWithTag("default_alert_confirm").getUnclippedBoundsInRoot()

        assertTrue(
            "ThemedAlertDialog confirm button bottom (${confirmBoundsWithIme.bottom}) must clear IME (180.dp from ${dialogHeightDp}dp)",
            confirmBoundsWithIme.bottom <= (dialogHeightDp - 179f).dp,
        )
        assertTrue(
            "ThemedAlertDialog title top (${titleBoundsWithIme.top}) must clear captionBar with IME open (44.dp)",
            titleBoundsWithIme.top >= 43.dp,
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(qualifiers = "w720dp-h900dp-port")
    fun themedBottomSheetTrailingSideSheetClearsTopCaptionCutoutsNavBarAndIme() {
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedBottomSheet(
                    onDismissRequest = {},
                    title = "Trailing Reader",
                    closeTestTag = "trailing_sheet_close",
                    archetype = AdaptiveSheetArchetype.CONTENT_READER,
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Spacer(Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("trailing_sheet_footer"),
                        ) {
                            Text("Footer Action")
                        }
                    }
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
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                cutoutTop = (36f * density).toInt(),
                cutoutRight = (32f * density).toInt(),
                navBottom = (24f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("adaptive_trailing_side_sheet").assertIsDisplayed()
        val sheetBounds = composeRule.onNodeWithTag("adaptive_trailing_side_sheet").getUnclippedBoundsInRoot()
        val closeBounds = composeRule.onNodeWithTag("tool_panel_close").getUnclippedBoundsInRoot()
        val footerBounds = composeRule.onNodeWithTag("trailing_sheet_footer").getUnclippedBoundsInRoot()

        // Full-height side sheet chrome stays flush with the top edge while header/close/footer clear insets.
        assertEquals(0f, sheetBounds.top.value, 1f)
        assertTrue(
            "TRAILING_SIDE_SHEET close button top (${closeBounds.top}) must clear captionBar/top cutout (44.dp)",
            closeBounds.top >= 43.dp,
        )
        assertTrue(
            "TRAILING_SIDE_SHEET close button right (${closeBounds.right}) must clear end cutout (32.dp from ${dialogWidthDp}dp)",
            closeBounds.right <= (dialogWidthDp - 31f).dp,
        )
        assertTrue(
            "TRAILING_SIDE_SHEET footer bottom (${footerBounds.bottom}) must clear navBar (24.dp from ${dialogHeightDp}dp)",
            footerBounds.bottom <= (dialogHeightDp - 23f).dp,
        )

        composeRule.runOnUiThread {
            dispatchInsets(
                view = dialogDecorView,
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                cutoutTop = (36f * density).toInt(),
                cutoutRight = (32f * density).toInt(),
                navBottom = (24f * density).toInt(),
                imeBottom = (220f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val closeBoundsWithIme = composeRule.onNodeWithTag("tool_panel_close").getUnclippedBoundsInRoot()
        val footerBoundsWithIme = composeRule.onNodeWithTag("trailing_sheet_footer").getUnclippedBoundsInRoot()

        assertTrue(
            "TRAILING_SIDE_SHEET footer bottom (${footerBoundsWithIme.bottom}) must clear IME (220.dp from ${dialogHeightDp}dp)",
            footerBoundsWithIme.bottom <= (dialogHeightDp - 219f).dp,
        )
        assertTrue(
            "TRAILING_SIDE_SHEET close button top (${closeBoundsWithIme.top}) must clear captionBar with IME open (44.dp)",
            closeBoundsWithIme.top >= 43.dp,
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun themedBottomSheetCenteredModalClearsAllSafeAreaInsets() {
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedBottomSheet(
                    onDismissRequest = {},
                    title = "Centered Reader",
                    closeTestTag = "centered_modal_close",
                    scrollableBody = true,
                    archetype = AdaptiveSheetArchetype.CONTENT_READER,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(720.dp)
                            .testTag("centered_modal_body"),
                    ) {
                        Text("Tall Centered Content")
                    }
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
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                navBottom = (28f * density).toInt(),
                cutoutLeft = (40f * density).toInt(),
                cutoutRight = (36f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("adaptive_centered_modal").assertIsDisplayed()
        val modalBounds = composeRule.onNodeWithTag("adaptive_centered_modal").getUnclippedBoundsInRoot()
        val closeBounds = composeRule.onNodeWithTag("tool_panel_close").getUnclippedBoundsInRoot()

        assertTrue(
            "CENTERED_MODAL top (${modalBounds.top}) must clear captionBar (44.dp) + 24.dp outer padding",
            modalBounds.top >= 67.dp,
        )
        assertTrue(
            "CENTERED_MODAL bottom (${modalBounds.bottom}) must clear navBar (28.dp) + 24.dp outer padding from ${dialogHeightDp}dp",
            modalBounds.bottom <= (dialogHeightDp - 51f).dp,
        )
        assertTrue(
            "CENTERED_MODAL left (${modalBounds.left}) must clear start cutout (40.dp) + 24.dp outer padding",
            modalBounds.left >= 63.dp,
        )
        assertTrue(
            "CENTERED_MODAL right (${modalBounds.right}) must clear end cutout (36.dp) + 24.dp outer padding from ${dialogWidthDp}dp",
            modalBounds.right <= (dialogWidthDp - 59f).dp,
        )
        assertTrue(
            "CENTERED_MODAL close button top (${closeBounds.top}) must clear captionBar (44.dp) + 24.dp outer padding",
            closeBounds.top >= 67.dp,
        )
        assertTrue(
            "CENTERED_MODAL close button right (${closeBounds.right}) must clear end cutout (36.dp) + 24.dp outer padding from ${dialogWidthDp}dp",
            closeBounds.right <= (dialogWidthDp - 59f).dp,
        )
    }

    @Test
    fun privacyShieldScreenshotBannerClearsStatusBarCaptionBarAndHorizontalCutouts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val bannerTitle = app.getString(R.string.privacy_shield_screenshot_banner_title)
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    PrivacyShieldScreenshotBanner(
                        onEnablePrivacyShield = {},
                        onDismiss = {},
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }

        val density = hostView.resources.displayMetrics.density
        composeRule.runOnUiThread {
            dispatchInsets(
                view = hostView,
                statusTop = (24f * density).toInt(),
                captionTop = (44f * density).toInt(),
                cutoutLeft = (36f * density).toInt(),
                cutoutRight = (28f * density).toInt(),
            )
        }
        composeRule.waitForIdle()

        val titleBounds = composeRule.onNodeWithText(bannerTitle).getUnclippedBoundsInRoot()
        val enableBounds = composeRule.onNodeWithTag("privacy_shield_screenshot_banner_enable").getUnclippedBoundsInRoot()
        val dismissBounds = composeRule.onNodeWithTag("privacy_shield_screenshot_banner_dismiss").getUnclippedBoundsInRoot()

        assertTrue(
            "PrivacyShieldScreenshotBanner title top (${titleBounds.top}) must clear desktop captionBar (44.dp) + 12.dp vertical padding",
            titleBounds.top >= 55.dp,
        )
        assertTrue(
            "PrivacyShieldScreenshotBanner title left (${titleBounds.left}) must clear start cutout (36.dp) + 16.dp horizontal padding",
            titleBounds.left >= 51.dp,
        )
        assertTrue(
            "PrivacyShieldScreenshotBanner enable button top (${enableBounds.top}) must clear desktop captionBar (44.dp) + 12.dp vertical padding",
            enableBounds.top >= 55.dp,
        )
        assertTrue(
            "PrivacyShieldScreenshotBanner dismiss button top (${dismissBounds.top}) must clear desktop captionBar (44.dp) + 12.dp vertical padding",
            dismissBounds.top >= 55.dp,
        )
        assertTrue(
            "PrivacyShieldScreenshotBanner dismiss button right (${dismissBounds.right}) must clear end cutout (28.dp) + 16.dp horizontal padding from 400.dp",
            dismissBounds.right <= 357.dp,
        )
    }
}
