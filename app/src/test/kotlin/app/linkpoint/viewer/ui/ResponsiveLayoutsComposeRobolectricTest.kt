package app.linkpoint.viewer.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.AdaptiveSheetArchetype
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.centeredModalMaxHeightFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose layout tests verifying:
 * 1. Under the Press layout pack (`measure = 520.dp`), primary content columns on
 *    `SettingsScreen`, `MoreScreen`, `InventoryScreen`, `GroupsScreen`, `OutfitsAppearanceScreen`,
 *    `BlockedListScreen`, and `TransactionsScreen` are constrained to `<= 520.dp` on a `1024.dp`
 *    viewport.
 * 2. `NotecardReaderSheet` and `AppearancePicker` adapt across `412.dp`, `720.dp`, and `1024.dp`
 *    breakpoints.
 * 3. `NonWorldSplitHost` renders a 56/44 split on `>= 840.dp` flat viewports and foldable `BOOK`
 *    postures, hosting detail panes on detail destinations and a switchable Radar/Map pane on
 *    other destinations.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ResponsiveLayoutsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val pressPack by lazy { LayoutPacks.byKey("press") }

    private fun assertNodeWidthAtMost(tag: String, maxWidthDp: Float) {
        val bounds = composeRule.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val measuredWidth = bounds.width.value
        assertTrue(
            "Expected node '$tag' width ($measuredWidth dp) to be > 0 and <= $maxWidthDp dp",
            measuredWidth > 0f && measuredWidth <= maxWidthDp + 1f,
        )
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsSettingsScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                SettingsScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("settings_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsMoreScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                MoreScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("more_menu_list", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsInventoryScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                InventoryScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("inventory_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsGroupsScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                GroupsScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("groups_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsOutfitsScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                OutfitsAppearanceScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("outfits_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsBlockedListScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                BlockedListScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("blocked_list_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsTransactionsScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                TransactionsScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("transactions_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port")
    fun notecardReaderRendersAsBottomSheetAt412dp() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotecardReaderBottomSheet(
                    notecardKey = "note-1",
                    title = "Welcome Note",
                    loading = false,
                    error = null,
                    body = "Hello world",
                    embeddedItems = emptyList(),
                    canEdit = false,
                    onDismiss = {},
                    onRetryLoad = {},
                    onEdit = {},
                    onTeleportSlurl = {},
                    onCopyItem = {},
                )
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_bottom_sheet").assertExists()
    }

    @Test
    @Config(qualifiers = "w720dp-h900dp-port")
    fun notecardReaderRendersAs480dpTrailingSideSheetAt720dp() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotecardReaderBottomSheet(
                    notecardKey = "note-1",
                    title = "Welcome Note",
                    loading = false,
                    error = null,
                    body = "Hello world",
                    embeddedItems = emptyList(),
                    canEdit = false,
                    onDismiss = {},
                    onRetryLoad = {},
                    onEdit = {},
                    onTeleportSlurl = {},
                    onCopyItem = {},
                )
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_trailing_side_sheet").assertIsDisplayed()
        assertNodeWidthAtMost("adaptive_trailing_side_sheet", 480f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun notecardReaderRendersAs560dpCenteredModalAt1024dp() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                NotecardReaderBottomSheet(
                    notecardKey = "note-1",
                    title = "Welcome Note",
                    loading = false,
                    error = null,
                    body = "Hello world",
                    embeddedItems = emptyList(),
                    canEdit = false,
                    onDismiss = {},
                    onRetryLoad = {},
                    onEdit = {},
                    onTeleportSlurl = {},
                    onCopyItem = {},
                )
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_centered_modal").assertIsDisplayed()
        assertNodeWidthAtMost("adaptive_centered_modal", 560f)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port")
    fun appearancePickerRendersAsBottomSheetAt412dp() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_bottom_sheet").assertExists()
    }

    @Test
    @Config(qualifiers = "w720dp-h900dp-port")
    fun appearancePickerRendersAs720dpTrailingSheetAt720dp() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_trailing_side_sheet").assertIsDisplayed()
        assertNodeWidthAtMost("adaptive_trailing_side_sheet", 720f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun appearancePickerRendersAs860dpCenteredModalAt1024dp() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AppearanceBottomSheet(host = app.host, onDismiss = {})
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_centered_modal").assertIsDisplayed()
        assertNodeWidthAtMost("adaptive_centered_modal", 860f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun nonWorldSplitHostRenders56To44SplitAndCyclesPersistentRadarMapPane() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var observedMode = PersistentSidePaneMode.BOTH
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                var paneMode by remember { mutableStateOf(PersistentSidePaneMode.BOTH) }
                NonWorldSplitHost(
                    host = app.host,
                    destination = NavDestination.MORE,
                    splitMode = SplitCockpitMode.WIDE_HORIZONTAL,
                    posture = WindowPostureState.FLAT,
                    containerOriginInWindow = Offset.Zero,
                    containerWidthPx = 1024f,
                    paneMode = paneMode,
                    onCyclePaneMode = {
                        paneMode = paneMode.next()
                        observedMode = paneMode
                    },
                    onSelectPaneMode = {
                        paneMode = it
                        observedMode = it
                    },
                ) {
                    Text("Primary More Pane")
                }
            }
        }
        repeat(4) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
        }

        val primaryWidth = composeRule.onNodeWithTag("non_world_split_primary_pane").getUnclippedBoundsInRoot().width.value
        val secondaryWidth = composeRule.onNodeWithTag("non_world_split_secondary_pane").getUnclippedBoundsInRoot().width.value
        val ratio = primaryWidth / (primaryWidth + secondaryWidth)
        assertTrue("Expected ~0.56 primary ratio, got $ratio", ratio in 0.52f..0.60f)

        val _ = composeRule.onNodeWithTag("persistent_radar_map_pane").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("persistent_pane_radar_section").assertExists()
        val _ = composeRule.onNodeWithTag("persistent_pane_map_section").assertExists()

        val modeChip = composeRule.onNodeWithTag("persistent_pane_mode_chip")
        val _ = modeChip.assertWidthIsAtLeast(48.dp)
        val _ = modeChip.assertHeightIsAtLeast(48.dp)

        // Cycle BOTH -> RADAR
        val _ = modeChip.performClick()
        repeat(4) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
        }
        assertEquals(PersistentSidePaneMode.RADAR, observedMode)
        val _ = composeRule.onNodeWithTag("persistent_pane_radar_section").assertExists()

        // Cycle RADAR -> MAP
        val _ = modeChip.performClick()
        repeat(4) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
        }
        assertEquals(PersistentSidePaneMode.MAP, observedMode)
        val _ = composeRule.onNodeWithTag("persistent_pane_map_section").assertExists()
    }

    @Test
    @Config(qualifiers = "w720dp-h900dp-port")
    fun nonWorldSplitHostRendersDetailPaneWithHingeSpacerInBookPosture() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val bookPosture = WindowPostureState(
            kind = DevicePostureKind.BOOK,
            hingeBoundsPx = HingeBoundsPx(left = 350, top = 0, right = 370, bottom = 900),
            isSeparating = true,
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalWindowPosture provides bookPosture) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    NonWorldSplitHost(
                        host = app.host,
                        destination = NavDestination.INVENTORY,
                        splitMode = SplitCockpitMode.BOOK,
                        posture = bookPosture,
                        containerOriginInWindow = Offset.Zero,
                        containerWidthPx = 720f,
                        paneMode = PersistentSidePaneMode.BOTH,
                        onCyclePaneMode = {},
                        onSelectPaneMode = {},
                    ) {
                        Text("Inventory Primary")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("posture_hinge_spacer").assertExists()
        val _ = composeRule.onNodeWithTag("non_world_detail_pane").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsAssetBlacklistScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                AssetBlacklistScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("asset_blacklist_screen", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsCalendarScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                CalendarScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("calendar_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsContactsScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                ContactsScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("contacts_screen_content", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsExperiencesScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                ExperiencesScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("experiences_screen", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsMcpControlCenterScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                McpControlCenterScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("mcp_control_center_list", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsOfflineCompanionHubScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                OfflineCompanionHubScreen(
                    host = app.host,
                    currentGridKey = "agni",
                    currentResidentName = "Test Resident",
                    onConnectAndTeleport = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("offline_hub_screen", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsRoutinesAndRulesContentTo520dpOn1024dpViewport() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                RoutinesAndRulesContent(
                    allRoutines = emptyList(),
                    customRoutines = emptyList(),
                    rules = emptyList(),
                    availableAoSetNames = emptyList(),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = {},
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("routines_rules_screen", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun alertToastHostCapsWidthTo460dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val toastId = "responsive-toast-cap-test"
        app.host.notificationPresentation.reset()
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(Modifier.fillMaxSize()) {
                        AlertToastHost(
                            host = app.host,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }
                }
            }
            app.host.notificationPresentation.onLiveNotification(
                NotificationRecord(
                    id = toastId,
                    category = NotificationCategory.ALERTS,
                    kind = NotificationKind.SIMULATOR_ALERT,
                    title = "Region Notice (responsive cap)",
                    body = "Simulator restart scheduled in 15 minutes (responsive cap).",
                    timestampMs = 1_700_000_000_000L,
                    modal = false,
                ),
            )
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("alert_toast_host").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("alert_toast_host").assertIsDisplayed()
            assertNodeWidthAtMost("alert_toast_host", 460f)
        } finally {
            app.host.dismissAlertToast(toastId)
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port")
    fun m3ExpressiveShellNavigationBarClearsDisplayCutoutInsets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        lateinit var hostView: View

        composeRule.setContent {
            hostView = LocalView.current
            val snack = remember { SnackbarHostState() }
            val state = ShellChromeState(
                title = "Chat",
                subtitle = "Connected",
                balance = "L$ 0",
                isWide = false,
                snack = snack,
                host = app.host,
                onOpenBalance = {},
                onOpenMyProfile = {},
                onOpenAppearance = {},
                onLogout = {},
                selectedDestination = NavDestination.CHAT,
                onSelectDestination = {},
            )
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.byKey("m3_expressive")) {
                M3ExpressiveShell(state = state) {
                    Text("M3 Body")
                }
            }
        }
        composeRule.waitForIdle()

        val density = hostView.resources.displayMetrics.density
        val leftCutoutDp = 36f
        val rightCutoutDp = 24f
        val bottomCutoutDp = 28f

        composeRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.captionBar(), Insets.of(0, 0, 0, 0))
                .setInsets(
                    WindowInsetsCompat.Type.displayCutout(),
                    Insets.of(
                        (leftCutoutDp * density).toInt(),
                        0,
                        (rightCutoutDp * density).toInt(),
                        (bottomCutoutDp * density).toInt(),
                    ),
                )
                .build()
            val _ = ViewCompat.dispatchApplyWindowInsets(hostView, insets)
        }
        composeRule.waitForIdle()

        val dockBounds = composeRule.onNodeWithTag("shell_m3_expressive_dock").getUnclippedBoundsInRoot()
        val firstTabTag = "nav_tab_${NavDestination.COMPACT_ITEMS.first().testTagKey}"
        val lastTabTag = "nav_tab_${NavDestination.COMPACT_ITEMS.last().testTagKey}"
        val firstTabBounds = composeRule.onNodeWithTag(firstTabTag).getUnclippedBoundsInRoot()
        val lastTabBounds = composeRule.onNodeWithTag(lastTabTag).getUnclippedBoundsInRoot()

        assertTrue(
            "Expected first NavigationBar item left (${firstTabBounds.left.value} dp) to clear left cutout ($leftCutoutDp dp)",
            firstTabBounds.left.value >= leftCutoutDp - 1f,
        )
        assertTrue(
            "Expected last NavigationBar item right (${lastTabBounds.right.value} dp) to clear right cutout ($rightCutoutDp dp from ${dockBounds.right.value} dp)",
            lastTabBounds.right.value <= dockBounds.right.value - rightCutoutDp + 1f,
        )
        assertTrue(
            "Expected NavigationBar bottom inset (${dockBounds.bottom.value - firstTabBounds.bottom.value} dp) to clear bottom cutout ($bottomCutoutDp dp)",
            dockBounds.bottom.value - firstTabBounds.bottom.value >= bottomCutoutDp - 2f,
        )
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsCacheScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                CacheScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("cache_screen", 520f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsReportAbuseScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.pendingMoreNavigation.value = 9001L to MoreScreen.REPORT_ABUSE.name
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                    MoreScreen(host = app.host)
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("report_abuse_screen_content", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.waitForIdle()
            assertNodeWidthAtMost("report_abuse_screen_content", 520f)
        } finally {
            app.host.pendingMoreNavigation.value = null
        }
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsAreaSearchScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.pendingMoreNavigation.value = 9002L to MoreScreen.AREA_SEARCH.name
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                    MoreScreen(host = app.host)
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("area_search_panel", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.waitForIdle()
            assertNodeWidthAtMost("area_search_panel", 520f)
        } finally {
            app.host.pendingMoreNavigation.value = null
        }
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun pressMeasureConstrainsAssetUploadScreenTo520dpOn1024dpViewport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = pressPack) {
                AssetUploadScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertNodeWidthAtMost("asset_upload_screen", 520f)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(qualifiers = "w720dp-h900dp-port")
    fun trailingSideSheetClearsTopAndTrailingDisplayCutouts() {
        lateinit var sheetDialogView: View
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedBottomSheet(
                    onDismissRequest = {},
                    title = "Side Sheet Cutout Check",
                    archetype = AdaptiveSheetArchetype.CONTENT_READER,
                ) {
                    sheetDialogView = LocalView.current
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("trailing_side_sheet_body"),
                    ) {
                        Text("Side sheet body")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val density = sheetDialogView.resources.displayMetrics.density
        val topCutoutDp = 44f
        val rightCutoutDp = 32f
        val bottomCutoutDp = 20f

        composeRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.captionBar(), Insets.of(0, 0, 0, 0))
                .setInsets(
                    WindowInsetsCompat.Type.displayCutout(),
                    Insets.of(
                        0,
                        (topCutoutDp * density).toInt(),
                        (rightCutoutDp * density).toInt(),
                        (bottomCutoutDp * density).toInt(),
                    ),
                )
                .build()
            val _ = ViewCompat.dispatchApplyWindowInsets(sheetDialogView, insets)
        }
        composeRule.waitForIdle()

        val sheetBounds = composeRule.onNodeWithTag("adaptive_trailing_side_sheet").getUnclippedBoundsInRoot()
        val bodyBounds = composeRule.onNodeWithTag("trailing_side_sheet_body").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected trailing side sheet body top (${bodyBounds.top.value} dp) to clear top cutout ($topCutoutDp dp)",
            bodyBounds.top.value >= topCutoutDp - 1f,
        )
        assertTrue(
            "Expected trailing side sheet body right (${bodyBounds.right.value} dp) to clear trailing cutout ($rightCutoutDp dp from ${sheetBounds.right.value} dp)",
            sheetBounds.right.value - bodyBounds.right.value >= rightCutoutDp - 2f,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port")
    fun privacyShieldScreenshotBannerClearsTopAndHorizontalDisplayCutouts() {
        lateinit var hostView: View
        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    PrivacyShieldScreenshotBanner(
                        onEnablePrivacyShield = {},
                        onDismiss = {},
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val density = hostView.resources.displayMetrics.density
        val leftCutoutDp = 36f
        val topCutoutDp = 48f
        val rightCutoutDp = 28f

        composeRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.captionBar(), Insets.of(0, 0, 0, 0))
                .setInsets(
                    WindowInsetsCompat.Type.displayCutout(),
                    Insets.of(
                        (leftCutoutDp * density).toInt(),
                        (topCutoutDp * density).toInt(),
                        (rightCutoutDp * density).toInt(),
                        0,
                    ),
                )
                .build()
            val _ = ViewCompat.dispatchApplyWindowInsets(hostView, insets)
        }
        composeRule.waitForIdle()

        val bannerBounds = composeRule.onNodeWithTag("privacy_shield_screenshot_banner").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected PrivacyShieldScreenshotBanner top (${bannerBounds.top.value} dp) to clear top cutout ($topCutoutDp dp)",
            bannerBounds.top.value >= topCutoutDp - 1f,
        )
        assertTrue(
            "Expected PrivacyShieldScreenshotBanner left (${bannerBounds.left.value} dp) to clear left cutout ($leftCutoutDp dp)",
            bannerBounds.left.value >= leftCutoutDp - 1f,
        )
        assertTrue(
            "Expected PrivacyShieldScreenshotBanner right (${bannerBounds.right.value} dp) to clear right cutout ($rightCutoutDp dp from 412 dp)",
            bannerBounds.right.value <= 412f - rightCutoutDp + 1f,
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(qualifiers = "w720dp-h900dp-port")
    fun trailingSideSheetScrimDismissesRespectsCanDismissAndDoesNotBubbleSurfaceTaps() {
        var canDismiss by mutableStateOf(false)
        var dismissCount = 0
        var blockedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedBottomSheet(
                    title = "Notecard Reader",
                    onDismissRequest = { dismissCount++ },
                    canDismiss = canDismiss,
                    onDismissBlocked = { blockedCount++ },
                    archetype = AdaptiveSheetArchetype.CONTENT_READER,
                    playTransitionSound = false,
                ) {
                    Text("Notecard body")
                }
            }
        }
        composeRule.waitForIdle()

        // Tapping inside the sheet surface must not bubble to the scrim.
        val _ = composeRule.onNodeWithTag("adaptive_trailing_side_sheet").performTouchInput {
            click(center)
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        assertEquals(0, blockedCount)

        // When canDismiss = false, tapping the exposed scrim triggers onDismissBlocked without dismissing.
        val _ = composeRule.onNodeWithTag("adaptive_trailing_side_sheet_scrim").performTouchInput {
            click(Offset(8f, 8f))
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        assertEquals(1, blockedCount)

        // When canDismiss = true, tapping the exposed scrim invokes onDismissRequest.
        composeRule.runOnUiThread { canDismiss = true }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_trailing_side_sheet_scrim").performTouchInput {
            click(Offset(8f, 8f))
        }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        assertEquals(1, blockedCount)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun centeredModalScrimDismissesRespectsCanDismissAndCapsHeight() {
        var canDismiss by mutableStateOf(false)
        var dismissCount = 0
        var blockedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedBottomSheet(
                    title = "Centered Reader",
                    onDismissRequest = { dismissCount++ },
                    canDismiss = canDismiss,
                    onDismissBlocked = { blockedCount++ },
                    scrollableBody = true,
                    archetype = AdaptiveSheetArchetype.CONTENT_READER,
                    playTransitionSound = false,
                ) {
                    Box(modifier = Modifier.height(1200.dp)) {
                        Text("Tall modal body")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val modalBounds = composeRule.onNodeWithTag("adaptive_centered_modal").getUnclippedBoundsInRoot()
        val expectedMaxHeight = centeredModalMaxHeightFor(768.dp).value
        assertTrue(
            "Expected centered modal height (${modalBounds.height.value} dp) to be <= $expectedMaxHeight dp",
            modalBounds.height.value > 0f && modalBounds.height.value <= expectedMaxHeight + 2f,
        )

        // Tapping inside the centered modal surface must not bubble to the scrim.
        val _ = composeRule.onNodeWithTag("adaptive_centered_modal").performTouchInput {
            click(center)
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        assertEquals(0, blockedCount)

        // When canDismiss = false, tapping the scrim triggers onDismissBlocked without closing.
        val _ = composeRule.onNodeWithTag("adaptive_centered_modal_scrim").performTouchInput {
            click(Offset(8f, 8f))
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        assertEquals(1, blockedCount)

        // When canDismiss = true, tapping the scrim invokes onDismissRequest.
        composeRule.runOnUiThread { canDismiss = true }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("adaptive_centered_modal_scrim").performTouchInput {
            click(Offset(8f, 8f))
        }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        assertEquals(1, blockedCount)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(qualifiers = "w720dp-h900dp-port")
    fun trailingSideSheetClearsStatusBarAndDisplayCutoutInsets() {
        lateinit var dialogView: View

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedBottomSheet(
                    title = "Inset Side Sheet",
                    onDismissRequest = {},
                    archetype = AdaptiveSheetArchetype.CONTENT_READER,
                    playTransitionSound = false,
                ) {
                    dialogView = LocalView.current
                    Text(
                        text = "Side sheet body",
                        modifier = Modifier.testTag("trailing_sheet_inset_body"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val density = dialogView.resources.displayMetrics.density
        val topCutoutDp = 48f
        val statusBarDp = 36f
        composeRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (statusBarDp * density).toInt(), 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.captionBar(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, (topCutoutDp * density).toInt(), 0, 0))
                .build()
            val _ = ViewCompat.dispatchApplyWindowInsets(dialogView, insets)
        }
        composeRule.waitForIdle()

        val bodyBounds = composeRule.onNodeWithTag("trailing_sheet_inset_body").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected trailing side sheet content top (${bodyBounds.top.value} dp) to clear status bar / cutout ($topCutoutDp dp)",
            bodyBounds.top.value >= topCutoutDp - 2f,
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun centeredModalClearsStatusBarAndCutoutInsets() {
        lateinit var dialogView: View

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedBottomSheet(
                    title = "Inset Centered Modal",
                    onDismissRequest = {},
                    scrollableBody = true,
                    archetype = AdaptiveSheetArchetype.CONTENT_READER,
                    playTransitionSound = false,
                ) {
                    dialogView = LocalView.current
                    Box(modifier = Modifier.height(900.dp)) {
                        Text("Tall centered modal")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val density = dialogView.resources.displayMetrics.density
        val topCutoutDp = 48f
        composeRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (36f * density).toInt(), 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.captionBar(), Insets.of(0, (32f * density).toInt(), 0, 0))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, (topCutoutDp * density).toInt(), 0, 0))
                .build()
            val _ = ViewCompat.dispatchApplyWindowInsets(dialogView, insets)
        }
        composeRule.waitForIdle()

        val modalBounds = composeRule.onNodeWithTag("adaptive_centered_modal").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected centered modal top (${modalBounds.top.value} dp) to clear top inset ($topCutoutDp dp)",
            modalBounds.top.value >= topCutoutDp - 2f,
        )
    }
}
