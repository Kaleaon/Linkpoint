package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.AdaptiveSplitCockpitPane
import app.linkpoint.viewer.ui.AppearanceBottomSheet
import app.linkpoint.viewer.ui.NotificationCenterDrawer
import app.linkpoint.viewer.ui.PlacesDrawer
import app.linkpoint.viewer.ui.QuickPrefsDrawer
import app.linkpoint.viewer.ui.SplitCockpitPane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ControlAudioCuesComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun segmentedSubViewBarEmitsTabSwitchOnlyWhenSelectingDifferentTab() {
        val captured = mutableListOf<UiInteractionSound>()
        val entries = listOf(
            SubViewEntry(id = "local", label = "Local", shortLabel = "LOC"),
            SubViewEntry(id = "im", label = "IM", shortLabel = "IM"),
            SubViewEntry(id = "group", label = "Group", shortLabel = "GRP"),
        )
        var selected by mutableStateOf("local")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    ThemedSegmentedSubViewBar(
                        entries = entries,
                        selectedId = selected,
                        onSelect = { selected = it },
                    )
                }
            }
        }

        // Re-selecting the active tab emits nothing.
        val _ = composeRule.onNodeWithTag("subview_tab_local").performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Selecting a different tab emits TAB_SWITCH.
        val _ = composeRule.onNodeWithTag("subview_tab_im").performClick()
        composeRule.waitForIdle()
        assertEquals("im", selected)
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Re-selecting the newly active tab emits nothing.
        val _ = composeRule.onNodeWithTag("subview_tab_im").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)
    }

    @Test
    fun lcarsSpineSubViewsDispatchTabSwitchOnlyWhenSelectingDifferentSubView() {
        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val lcarsBlock = rootSrc
            .substringAfter("lcars_subview_group_")
            .substringBefore("Decorative LCARS lower spine")
        assertTrue(
            "LCARS spine must guard TAB_SWITCH with !isSubActive",
            lcarsBlock.contains("if (!isSubActive)") &&
                lcarsBlock.contains("performSubViewAudio(UiInteractionSound.TAB_SWITCH)"),
        )
    }

    @Test
    fun adaptiveSplitCockpitEmitsExpectedCuesForToolsMenuToolSwitchExpandAndCollapse() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()
        var selectedPane by mutableStateOf(SplitCockpitPane.CHAT)
        var collapsed = false
        var expandedFullScreen = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    AdaptiveSplitCockpitPane(
                        host = app.host,
                        selected = selectedPane,
                        onSelect = { selectedPane = it },
                        onCollapse = { collapsed = true },
                        onExpandFullScreen = { expandedFullScreen = true },
                    )
                }
            }
        }

        // Opening tools menu emits BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("split_cockpit_tools_menu_trigger").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Selecting a different cockpit tool emits TAB_SWITCH.
        val _ = composeRule.onNodeWithTag("split_pane_tab_sound").performClick()
        composeRule.waitForIdle()
        assertEquals(SplitCockpitPane.SOUND, selectedPane)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP, UiInteractionSound.TAB_SWITCH), captured)

        // Re-selecting the already active cockpit tool emits only BUTTON_TAP for menu open, not TAB_SWITCH.
        captured.clear()
        val _ = composeRule.onNodeWithTag("split_cockpit_tools_menu_trigger").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("split_pane_tab_sound").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Expanding to full screen emits TAB_SWITCH.
        captured.clear()
        val _ = composeRule.onNodeWithTag("split_cockpit_expand_fullscreen").performClick()
        composeRule.waitForIdle()
        assertTrue(expandedFullScreen)
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Collapsing emits only DRAWER_CLOSE (no duplicate BUTTON_TAP from ToolPanelCloseButton).
        captured.clear()
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertTrue(collapsed)
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun themedBottomSheetEmitsOpenAndCloseWithoutDuplicateCloseButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var showSheet by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showSheet) {
                        ThemedBottomSheet(
                            onDismissRequest = { showSheet = false },
                            title = "Test Sheet",
                            closeTestTag = "test_sheet_close",
                        ) {
                            Text("Sheet body")
                        }
                    }
                }
            }
        }

        // Initial closed state emits nothing.
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Showing sheet emits DRAWER_OPEN once.
        showSheet = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Closing via ToolPanelCloseButton emits only DRAWER_CLOSE (no BUTTON_TAP).
        val _ = composeRule.onNodeWithTag("tool_panel_close").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(showSheet)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Re-showing and removing without user dismiss does NOT emit DRAWER_CLOSE.
        captured.clear()
        showSheet = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        showSheet = false
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
    }

    @Test
    fun themedDialogEmitsOpenAndCloseWithoutDuplicateCloseButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var showDialog by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showDialog) {
                        ThemedDialog(
                            title = "Test Dialog",
                            onDismissRequest = { showDialog = false },
                            closeTestTag = "test_dialog_close",
                        ) {
                            Text("Dialog body")
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        showDialog = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertFalse(showDialog)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @Test
    fun themedDialogWithPlayTransitionSoundFalseEmitsNoTransitionAudio() {
        val captured = mutableListOf<UiInteractionSound>()
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showDialog) {
                        ThemedDialog(
                            title = "Silent Dialog",
                            onDismissRequest = { showDialog = false },
                            closeTestTag = "silent_dialog_close",
                            playTransitionSound = false,
                        ) {
                            Text("Body")
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)
        // Programmatic removal does not emit DRAWER_CLOSE.
        showDialog = false
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    fun rootDrawersEmitDrawerOpenAndCloseWithoutDuplicateCues() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()
        var showPlaces by mutableStateOf(false)
        var showNotifications by mutableStateOf(false)
        var showAppearance by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showPlaces) {
                        PlacesDrawer(host = app.host, onDismiss = { showPlaces = false })
                    }
                    if (showNotifications) {
                        NotificationCenterDrawer(host = app.host, onDismiss = { showNotifications = false })
                    }
                    if (showAppearance) {
                        AppearanceBottomSheet(host = app.host, onDismiss = { showAppearance = false })
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // PlacesDrawer
        showPlaces = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // NotificationCenterDrawer
        captured.clear()
        showNotifications = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("notification_drawer_close").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // AppearanceBottomSheet
        captured.clear()
        showAppearance = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("appearance_sheet_close").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @Test
    fun camControlsExpandedAndWorldHudDrawerChipsEmitSingleDrawerCueWithoutDoubleFire() {
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val camEffectBlock = worldSrc
            .substringAfter("var camControlsExpanded by remember")
            .substringBefore("var dockedDetent")
        assertTrue(
            "camControlsExpanded effect must emit DRAWER_OPEN and DRAWER_CLOSE on transitions",
            camEffectBlock.contains("if (camControlsExpanded != prevCamControlsExpanded)") &&
                camEffectBlock.contains("performUiAudio(UiInteractionSound.DRAWER_OPEN)") &&
                camEffectBlock.contains("performUiAudio(UiInteractionSound.DRAWER_CLOSE)"),
        )
        val quickChipBlock = worldSrc
            .substringAfter("label = \"Quick\",")
            .substringBefore("world_quick_prefs_chip")
        assertTrue(
            "world_quick_prefs_chip must pass playInteractionSound = false",
            quickChipBlock.contains("playInteractionSound = false"),
        )
        val toolsChipBlock = worldSrc
            .substringAfter("label = \"Tools\",")
            .substringBefore("world_tools_menu_chip")
        assertTrue(
            "world_tools_menu_chip must pass playInteractionSound = false",
            toolsChipBlock.contains("playInteractionSound = false"),
        )
        val camPanelBlock = worldSrc
            .substringAfter("val camSheetTitle = stringResource(R.string.world_cam_sheet_title)")
            .substringBefore("world_cam_sheet_close")
        assertTrue(
            "camControlsExpanded ThemedToolPanel must suppress ToolPanelCloseButton tap sound",
            camPanelBlock.contains("playCloseSound = false"),
        )

        // Verify the exact state-machine pattern in Compose for camControlsExpanded & drawer chips.
        val captured = mutableListOf<UiInteractionSound>()
        var camExpanded by mutableStateOf(false)
        var quickOpen by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    val performUiAudio = rememberUiAudioPerformer()
                    var prevCam by remember { mutableStateOf(false) }
                    LaunchedEffect(camExpanded) {
                        if (camExpanded != prevCam) {
                            performUiAudio(if (camExpanded) UiInteractionSound.DRAWER_OPEN else UiInteractionSound.DRAWER_CLOSE)
                        }
                        prevCam = camExpanded
                    }
                    var prevQuick by remember { mutableStateOf(false) }
                    LaunchedEffect(quickOpen) {
                        if (quickOpen != prevQuick) {
                            performUiAudio(if (quickOpen) UiInteractionSound.DRAWER_OPEN else UiInteractionSound.DRAWER_CLOSE)
                        }
                        prevQuick = quickOpen
                    }
                    Column {
                        ThemedHudChip(
                            label = "Quick",
                            checked = quickOpen,
                            playInteractionSound = false,
                            onClick = { quickOpen = !quickOpen },
                            modifier = Modifier.testTag("sim_quick_chip"),
                        )
                        ThemedChip(
                            selected = camExpanded,
                            playInteractionSound = false,
                            onClick = { camExpanded = !camExpanded },
                            label = { Text("Cam") },
                            modifier = Modifier.testTag("sim_cam_chip"),
                        )
                        if (camExpanded) {
                            ThemedToolPanel(
                                title = "Camera",
                                onClose = { camExpanded = false },
                                playCloseSound = false,
                                closeTestTag = "sim_cam_close",
                            ) {
                                Text("Camera body")
                            }
                        }
                    }
                }
            }
        }

        // Initial closed composition emits nothing.
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Tapping Quick chip opens (DRAWER_OPEN) then closes (DRAWER_CLOSE) without SELECTION_TICK.
        val _ = composeRule.onNodeWithTag("sim_quick_chip").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("sim_quick_chip").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Tapping Cam chip opens (DRAWER_OPEN), closing via panel close button emits only DRAWER_CLOSE.
        captured.clear()
        val _ = composeRule.onNodeWithTag("sim_cam_chip").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @Test
    fun audioMuteHudChipEmitsToggleOnAndToggleOff() {
        val captured = mutableListOf<UiInteractionSound>()
        var muted by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    AudioMuteHudChip(
                        muted = muted,
                        onToggle = { muted = !muted },
                        modifier = Modifier.testTag("test_audio_mute_chip"),
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("test_audio_mute_chip").performClick()
        composeRule.waitForIdle()
        assertTrue(muted)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        val _ = composeRule.onNodeWithTag("test_audio_mute_chip").performClick()
        composeRule.waitForIdle()
        assertFalse(muted)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)
    }

    @Test
    fun sharedButtonsEmitButtonTapByDefault() {
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Column {
                        ThemedToolPanel(
                            title = "Standalone Panel",
                            onClose = {},
                            closeTestTag = "standalone_panel_close",
                        ) {
                            Text("Body")
                        }
                        ThemedEntityIconButton(
                            icon = Icons.Filled.Edit,
                            actionLabel = "Edit",
                            entityName = "Object",
                            onClick = {},
                            modifier = Modifier.testTag("test_entity_icon_btn"),
                        )
                        ThemedCard(
                            onClick = {},
                            modifier = Modifier.testTag("test_clickable_card"),
                        ) {
                            Text("Card")
                        }
                        ThemedOverflowActionMenu(
                            actions = listOf(
                                OverflowMenuAction(
                                    label = "Inspect",
                                    icon = Icons.Filled.Info,
                                    testTag = "test_overflow_item",
                                    onClick = {},
                                ),
                            ),
                            triggerTestTag = "test_overflow_trigger",
                        )
                        ThemedHoldActionButton(
                            active = false,
                            onHoldStart = {},
                            onHoldEnd = {},
                            onAccessibleActivate = {},
                            contentDescription = "Move forward",
                            stateDescription = "Idle",
                            modifier = Modifier.testTag("test_hold_btn"),
                        ) {
                            Text("Hold")
                        }
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("test_entity_icon_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("test_clickable_card").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("test_overflow_trigger").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
        val _ = composeRule.onNodeWithTag("test_overflow_item").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP, UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("test_hold_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Test
    fun quickPrefsMasterMuteKeepsUiChimeChipsSelectedWhileUiChimesToggleControlsThem() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setAudio {
            AudioSettings(
                masterMuted = false,
                uiSoundsOn = true,
                chatSoundsOn = true,
                imAndGroupSoundsOn = true,
                inventoryAndCommerceSoundsOn = true,
                worldEventSoundsOn = true,
                cameraAndUiSoundsOn = true,
            )
        }

        val chimeTags = listOf(
            "quick_prefs_audio_chat",
            "quick_prefs_audio_im_groups",
            "quick_prefs_audio_inventory_commerce",
            "quick_prefs_audio_world_events",
            "quick_prefs_audio_camera_ui",
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                QuickPrefsDrawer(
                    host = app.host,
                    onClose = {},
                )
            }
        }

        // All five chime chips start selected.
        for (tag in chimeTags) {
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().assertIsSelected()
        }

        // Toggling Mute World Audio ON leaves all five chime chips selected while uiSoundsOn is true.
        val _ = composeRule.onNodeWithTag("quick_prefs_audio_master_mute").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.audioSettings.value.masterMuted)
        assertTrue(app.host.audioSettings.value.uiSoundsOn)
        for (tag in chimeTags) {
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().assertIsSelected()
        }

        // Toggling UI Chimes OFF deselects all five chime chips.
        val _ = composeRule.onNodeWithTag("quick_prefs_audio_ui_chimes").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.audioSettings.value.uiSoundsOn)
        for (tag in chimeTags) {
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().assertIsNotSelected()
        }
    }
}
