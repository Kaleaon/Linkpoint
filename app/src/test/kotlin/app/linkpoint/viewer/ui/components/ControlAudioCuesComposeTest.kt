package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.GroupAccountingState
import app.linkpoint.core.model.GroupAccountingSubView
import app.linkpoint.core.model.GroupContributionResult
import app.linkpoint.core.model.GroupParcelsState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.PendingInboundTextShare
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.data.GroupSilenceDuration
import app.linkpoint.viewer.data.GroupSilenceRule
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.AdaptiveSplitCockpitPane
import app.linkpoint.viewer.ui.AppearanceBottomSheet
import app.linkpoint.viewer.ui.FolderRow
import app.linkpoint.viewer.ui.GroupChatSilencePreferenceRow
import app.linkpoint.viewer.ui.GroupLandAndMoneyTab
import app.linkpoint.viewer.ui.HeaderActionIcons
import app.linkpoint.viewer.ui.InboundShareDestinationSheetContent
import app.linkpoint.viewer.ui.InventoryActionBottomSheet
import app.linkpoint.viewer.ui.InventoryActionLogic
import app.linkpoint.viewer.ui.InventoryCreateMenuBottomSheet
import app.linkpoint.viewer.ui.InventoryCreateMenuPage
import app.linkpoint.viewer.ui.InventorySharePickerSheetContent
import app.linkpoint.viewer.ui.InventoryTarget
import app.linkpoint.viewer.ui.ItemRow
import app.linkpoint.viewer.ui.KeywordAlertsSettingsPanel
import app.linkpoint.viewer.ui.NotificationAlertsAndTonesPanel
import app.linkpoint.viewer.ui.NotificationBellButton
import app.linkpoint.viewer.ui.NotificationCenterDrawer
import app.linkpoint.viewer.ui.PlacesDrawer
import app.linkpoint.viewer.ui.QuickPrefsDrawer
import app.linkpoint.viewer.ui.ScriptCautionModal
import app.linkpoint.viewer.ui.ShareConversationDestination
import app.linkpoint.viewer.ui.SoundScreen
import app.linkpoint.viewer.ui.SplitCockpitPane
import app.linkpoint.viewer.ui.WorldTouchCockpit
import app.linkpoint.viewer.ui.WorldZenToggleButton
import app.linkpoint.viewer.world.ExternalPresentationDisplay
import app.linkpoint.viewer.world.ExternalPresentationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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
    fun themedModalDialogEmitsOpenAndCloseWithoutDuplicateCloseButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var showDialog by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showDialog) {
                        ThemedModalDialog(
                            onDismissRequest = { showDialog = false },
                        ) { dismiss ->
                            ThemedToolPanel(
                                title = "Modal Panel",
                                onClose = dismiss,
                                closeTestTag = "modal_panel_close",
                            ) {
                                Text("Modal body")
                            }
                        }
                    }
                }
            }
        }

        // Initial closed state emits nothing.
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Showing emits DRAWER_OPEN once.
        showDialog = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Closing via ToolPanelCloseButton emits only DRAWER_CLOSE (no BUTTON_TAP).
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertFalse(showDialog)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Re-showing and dismissing via Back press emits DRAWER_OPEN then DRAWER_CLOSE once.
        captured.clear()
        showDialog = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        composeRule.runOnUiThread {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "Expected active Dialog" }
            (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(showDialog)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Programmatic removal does NOT emit DRAWER_CLOSE.
        captured.clear()
        showDialog = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        showDialog = false
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
    }

    @Test
    fun themedModalDialogWithPlayTransitionSoundFalseEmitsNoTransitionAudio() {
        val captured = mutableListOf<UiInteractionSound>()
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showDialog) {
                        ThemedModalDialog(
                            onDismissRequest = { showDialog = false },
                            playTransitionSound = false,
                        ) { _ ->
                            Text("Silent modal body")
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        composeRule.runOnUiThread {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "Expected active Dialog" }
            (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(showDialog)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    fun themedModalDialogRespectsCanDismissAndSingleFireCloseCue() {
        val captured = mutableListOf<UiInteractionSound>()
        var showDialog by mutableStateOf(true)
        var canDismiss by mutableStateOf(false)
        var blockedCount = 0
        var dismissCallbackCount = 0
        var dismissHandle: (() -> Unit)? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showDialog) {
                        ThemedModalDialog(
                            onDismissRequest = {
                                dismissCallbackCount++
                                showDialog = false
                            },
                            canDismiss = canDismiss,
                            onDismissBlocked = { blockedCount++ },
                        ) { dismiss ->
                            dismissHandle = dismiss
                            Text("Guarded modal")
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Blocked dismissal invokes onDismissBlocked without emitting DRAWER_CLOSE.
        composeRule.runOnUiThread { dismissHandle?.invoke() }
        composeRule.waitForIdle()
        assertTrue(showDialog)
        assertEquals(1, blockedCount)
        assertEquals(0, dismissCallbackCount)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Allowing dismissal emits DRAWER_CLOSE once even if dismiss() is triggered twice.
        canDismiss = true
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            dismissHandle?.invoke()
            dismissHandle?.invoke()
        }
        composeRule.waitForIdle()
        assertFalse(showDialog)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @Test
    fun scriptCautionModalEmitsDrawerOpenAndCloseOnBackDismiss() {
        val captured = mutableListOf<UiInteractionSound>()
        var showCaution by mutableStateOf(true)
        val prompt = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "Vendor Box",
            objectOwner = "Merchant Resident",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showCaution) {
                        ScriptCautionModal(
                            prompt = prompt,
                            onDeny = { showCaution = false },
                            onGrant = { showCaution = false },
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        composeRule.runOnUiThread {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "Expected active ScriptCautionModal Dialog" }
            (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(showCaution)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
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
            .substringAfter("LaunchedEffect(camControlsExpanded)")
            .substringBefore("LaunchedEffect(activeTool, camControlsExpanded)")
        assertTrue(
            "camControlsExpanded effect must emit DRAWER_OPEN and DRAWER_CLOSE on transitions",
            camEffectBlock.contains("if (camControlsExpanded != prevCamControlsExpanded)") &&
                camEffectBlock.contains("performUiAudio(UiInteractionSound.DRAWER_OPEN)") &&
                camEffectBlock.contains("performUiAudio(UiInteractionSound.DRAWER_CLOSE)"),
        )
        val quickChipBlock = worldSrc
            .substringAfter("label = stringResource(R.string.world_hud_quick_chip),")
            .substringBefore("world_quick_prefs_chip")
        assertTrue(
            "world_quick_prefs_chip must pass playInteractionSound = false",
            quickChipBlock.contains("playInteractionSound = false"),
        )
        val toolsChipBlock = worldSrc
            .substringAfter("label = stringResource(R.string.shell_root_split_cockpit_tools),")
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
        val chipCaptured = mutableListOf<UiInteractionSound>()
        val buttonCaptured = mutableListOf<UiInteractionSound>()
        var chipMuted by mutableStateOf(false)
        var buttonMuted by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Column {
                    CompositionLocalProvider(LocalUiAudioFeedback provides { chipCaptured += it }) {
                        AudioMuteHudChip(
                            muted = chipMuted,
                            onToggle = { chipMuted = !chipMuted },
                            modifier = Modifier.testTag("test_audio_mute_chip"),
                        )
                    }
                    CompositionLocalProvider(LocalUiAudioFeedback provides { buttonCaptured += it }) {
                        MasterAudioMuteButton(
                            muted = buttonMuted,
                            onToggle = { buttonMuted = !buttonMuted },
                            modifier = Modifier.testTag("test_master_mute_button"),
                        )
                    }
                }
            }
        }

        // Unmuted -> Muted keeps checked = muted (Off -> On) and emits TOGGLE_OFF, matching MasterAudioMuteButton.
        val _ = composeRule.onNodeWithTag("test_audio_mute_chip").assertIsOff()
        val _ = composeRule.onNodeWithTag("test_audio_mute_chip").performClick()
        val _ = composeRule.onNodeWithTag("test_master_mute_button").performClick()
        composeRule.waitForIdle()
        assertTrue(chipMuted)
        assertTrue(buttonMuted)
        val _ = composeRule.onNodeWithTag("test_audio_mute_chip").assertIsOn()
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), chipCaptured)
        assertEquals(buttonCaptured, chipCaptured)

        // Muted -> Unmuted keeps checked = muted (On -> Off) and emits TOGGLE_ON, matching MasterAudioMuteButton.
        val _ = composeRule.onNodeWithTag("test_audio_mute_chip").performClick()
        val _ = composeRule.onNodeWithTag("test_master_mute_button").performClick()
        composeRule.waitForIdle()
        assertFalse(chipMuted)
        assertFalse(buttonMuted)
        val _ = composeRule.onNodeWithTag("test_audio_mute_chip").assertIsOff()
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF, UiInteractionSound.TOGGLE_ON), chipCaptured)
        assertEquals(buttonCaptured, chipCaptured)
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

        // Toggling UI Chimes OFF deselects and disables all five chime chips; tapping them must not mutate AudioSettings.
        val _ = composeRule.onNodeWithTag("quick_prefs_audio_ui_chimes").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.audioSettings.value.uiSoundsOn)
        val settingsBeforeTap = app.host.audioSettings.value
        for (tag in chimeTags) {
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().assertIsNotSelected().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag(tag).performClick()
        }
        composeRule.waitForIdle()
        assertEquals(settingsBeforeTap, app.host.audioSettings.value)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun worldScreenModalToolSheetHasSingleAudioOwnerWithoutDoubleEmit() {
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val modalSheetHostBlock = worldSrc
            .substringAfter("activeTool.presentationMode == WorldToolPresentationMode.MODAL_SHEET")
            .substringBefore("world_tools_drawer")
        assertTrue(
            "WorldScreen MODAL_SHEET ThemedBottomSheet must pass playTransitionSound = false so LaunchedEffect(activeTool) is the single audio owner",
            modalSheetHostBlock.contains("playTransitionSound = false"),
        )

        val captured = mutableListOf<UiInteractionSound>()
        var sheetOpen by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    val performUiAudio = rememberUiAudioPerformer()
                    var prevOpen by remember { mutableStateOf(false) }
                    LaunchedEffect(sheetOpen) {
                        if (sheetOpen != prevOpen) {
                            performUiAudio(if (sheetOpen) UiInteractionSound.DRAWER_OPEN else UiInteractionSound.DRAWER_CLOSE)
                        }
                        prevOpen = sheetOpen
                    }
                    if (sheetOpen) {
                        ThemedBottomSheet(
                            onDismissRequest = { sheetOpen = false },
                            paneTitleText = "World Tools",
                            playTransitionSound = false,
                            delegateHeaderFocus = true,
                        ) {
                            ThemedToolPanel(
                                title = "World Tools",
                                onClose = { sheetOpen = false },
                                closeTestTag = "sim_modal_tool_close",
                                embeddedInSheet = true,
                            ) {
                                Text("Tools body")
                            }
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Opening emits DRAWER_OPEN once (no duplicate from ThemedBottomSheet).
        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Closing via embedded panel close button emits DRAWER_CLOSE once (no duplicate and no BUTTON_TAP).
        val _ = composeRule.onNodeWithTag("tool_panel_close").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun placesAndNotificationDrawersRouteAllDismissPathsThroughOverlayHostOnce() {
        val placesSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PlacesDrawer.kt")
        assertTrue(
            "PlacesDrawer must route PredictiveBackDrawerContainer through dismissOverlay",
            placesSrc.contains("PredictiveBackDrawerContainer(\n            onDismiss = dismissOverlay,"),
        )
        assertFalse(
            "PlacesDrawer must not manually emit DRAWER_CLOSE",
            placesSrc.contains("UiInteractionSound.DRAWER_CLOSE"),
        )

        val notifSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        assertTrue(
            "NotificationCenterDrawer must route PredictiveBackDrawerContainer through dismissOverlay",
            notifSrc.contains("PredictiveBackDrawerContainer(\n            onDismiss = dismissOverlay,"),
        )
        assertFalse(
            "NotificationCenterDrawer must not manually emit DRAWER_CLOSE",
            notifSrc.contains("UiInteractionSound.DRAWER_CLOSE"),
        )

        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()
        var showPlaces by mutableStateOf(false)
        var showNotifications by mutableStateOf(false)
        var showCustomHost by mutableStateOf(false)
        var capturedHostDismiss: (() -> Unit)? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showPlaces) {
                        PlacesDrawer(host = app.host, onDismiss = { showPlaces = false })
                    }
                    if (showNotifications) {
                        NotificationCenterDrawer(host = app.host, onDismiss = { showNotifications = false })
                    }
                    if (showCustomHost) {
                        AccessibleModalOverlayHost(
                            paneTitle = "Predictive Host",
                            onDismiss = { showCustomHost = false },
                            overlayTestTag = "custom_overlay_host",
                        ) { _, dismissOverlay ->
                            capturedHostDismiss = dismissOverlay
                            Text("Host body")
                        }
                    }
                }
            }
        }

        // PlacesDrawer scrim tap emits DRAWER_OPEN once and DRAWER_CLOSE once.
        showPlaces = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        // Tap the exposed scrim strip at the left edge: the drawer covers
        // 90% of the width, so a centre click lands on the drawer itself.
        val _ = composeRule.onNodeWithTag("places_drawer_scrim").performTouchInput {
            click(Offset(4f, center.y))
        }
        composeRule.waitForIdle()
        assertFalse(showPlaces)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // PlacesDrawer Escape key emits DRAWER_OPEN once and DRAWER_CLOSE once.
        captured.clear()
        showPlaces = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("places_drawer_overlay").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertFalse(showPlaces)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // NotificationCenterDrawer scrim tap emits DRAWER_OPEN once and DRAWER_CLOSE once.
        captured.clear()
        showNotifications = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("notification_center_scrim").performTouchInput {
            click(Offset(4f, center.y))
        }
        composeRule.waitForIdle()
        assertFalse(showNotifications)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // NotificationCenterDrawer Escape key emits DRAWER_OPEN once and DRAWER_CLOSE once.
        captured.clear()
        showNotifications = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("notification_center_overlay").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertFalse(showNotifications)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Host-exposed dismissOverlay callback (used by PredictiveBackDrawerContainer) is single-fire.
        captured.clear()
        showCustomHost = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        composeRule.runOnUiThread {
            capturedHostDismiss?.invoke()
            capturedHostDismiss?.invoke()
        }
        composeRule.waitForIdle()
        assertFalse(showCustomHost)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun themedAlertDialogEmitsTransitionAudioWhenEnabledAndStaysSilentWhenDisabled() {
        val captured = mutableListOf<UiInteractionSound>()
        var showAlert by mutableStateOf(false)
        var playSound by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showAlert) {
                        ThemedAlertDialog(
                            onDismissRequest = { showAlert = false },
                            title = { Text("Alert Title") },
                            text = { Text("Alert Body") },
                            confirmButton = {
                                ThemedButton(
                                    onClick = { showAlert = false },
                                    modifier = Modifier.testTag("alert_confirm_btn"),
                                ) {
                                    Text("OK")
                                }
                            },
                            playTransitionSound = playSound,
                            modifier = Modifier.testTag("test_themed_alert_dialog"),
                        )
                    }
                }
            }
        }

        // Initial closed state emits nothing.
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Showing with playTransitionSound = true emits DRAWER_OPEN once.
        showAlert = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // User dismissal via Dialog back press triggers onDismissRequest and emits DRAWER_CLOSE once.
        composeRule.runOnUiThread {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "Expected active AlertDialog" }
            (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(showAlert)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Programmatic removal does NOT emit DRAWER_CLOSE.
        captured.clear()
        showAlert = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        showAlert = false
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Showing and dismissing with playTransitionSound = false emits nothing.
        captured.clear()
        playSound = false
        showAlert = true
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)
        composeRule.runOnUiThread {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "Expected active AlertDialog" }
            (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(showAlert)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    @Config(qualifiers = "w600dp-h800dp")
    fun topBarActionsEmitButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var balanceClicks = 0
        var appearanceClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Row {
                        HeaderActionIcons(
                            balance = "L$ 1,250",
                            onOpenBalance = { balanceClicks++ },
                            onOpenMyProfile = {},
                            onOpenAppearance = { appearanceClicks++ },
                            onLogout = {},
                            host = null,
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("topbar_balance_pill").performClick()
        composeRule.waitForIdle()
        assertEquals(1, balanceClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("topbar_appearance_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, appearanceClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("topbar_account_hub_button").performClick()
        composeRule.waitForIdle()
        assertTrue(
            "Tapping topbar_account_hub_button must emit BUTTON_TAP before opening the Account Hub sheet",
            captured.firstOrNull() == UiInteractionSound.BUTTON_TAP,
        )
        assertEquals(1, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @Test
    fun macAquaPanelUsesSingleCloseButtonAndRespectsPlayCloseSound() {
        val captured = mutableListOf<UiInteractionSound>()
        var standaloneClosed = false
        var silentClosed = false
        var playCloseSound by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.MAC_AQUA) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    ThemedToolPanel(
                        title = if (playCloseSound) "Standalone Aqua Panel" else "Embedded Aqua Panel",
                        onClose = {
                            if (playCloseSound) {
                                standaloneClosed = true
                            } else {
                                silentClosed = true
                            }
                        },
                        playCloseSound = playCloseSound,
                    ) {
                        Text("Aqua body")
                    }
                }
            }
        }

        // Traffic lights are purely decorative and must not expose a duplicate "Close window" node.
        composeRule.onNodeWithContentDescription("Close window").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertTrue(standaloneClosed)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Verify playCloseSound = false suppresses BUTTON_TAP on the sole ToolPanelCloseButton.
        captured.clear()
        playCloseSound = false
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertTrue(silentClosed)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    fun sharedMediaScrubberEmitsSliderDetentAcrossIntervals() {
        val mediaSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SharedMediaSheet.kt")
        val scrubberBlock = mediaSrc
            .substringAfter("val scrubberHapticTracker = remember")
            .substringBefore("shared_media_scrubber")
        assertTrue(
            "SharedMediaSheet scrubber must track detents with SliderHapticTracker and emit SLIDER_DETENT",
            scrubberBlock.contains("SliderHapticTracker(") &&
                scrubberBlock.contains("scrubberHapticTracker.onUserValueChange(") &&
                scrubberBlock.contains("performUiAudio(UiInteractionSound.SLIDER_DETENT)"),
        )

        val captured = mutableListOf<UiInteractionSound>()
        var fraction by mutableFloatStateOf(0f)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    val performUiAudio = rememberUiAudioPerformer()
                    val tracker = remember {
                        SliderHapticTracker(initialValue = fraction, valueRange = 0f..1f, steps = 0)
                    }
                    SideEffect {
                        tracker.sync(fraction, 0f..1f, 0)
                    }
                    SkinSlider(
                        value = fraction,
                        onValueChange = { frac ->
                            if (tracker.onUserValueChange(frac, 0f..1f, 0)) {
                                performUiAudio(UiInteractionSound.SLIDER_DETENT)
                            }
                            fraction = frac
                        },
                        modifier = Modifier.testTag("test_shared_media_scrubber"),
                    )
                }
            }
        }

        // Scrubbing across multiple detent intervals emits SLIDER_DETENT.
        val _ = composeRule.onNodeWithTag("test_shared_media_scrubber")
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.25f)) }
        composeRule.waitForIdle()
        ShadowLooper.idleMainLooper(50L, TimeUnit.MILLISECONDS)
        val _ = composeRule.onNodeWithTag("test_shared_media_scrubber")
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.50f)) }
        composeRule.waitForIdle()
        ShadowLooper.idleMainLooper(50L, TimeUnit.MILLISECONDS)
        val _ = composeRule.onNodeWithTag("test_shared_media_scrubber")
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.75f)) }
        composeRule.waitForIdle()
        assertEquals(
            listOf(
                UiInteractionSound.SLIDER_DETENT,
                UiInteractionSound.SLIDER_DETENT,
                UiInteractionSound.SLIDER_DETENT,
            ),
            captured,
        )
    }

    @Test
    fun themedButtonEmitsButtonTapByDefaultAndStaysSilentWhenOptedOut() {
        val captured = mutableListOf<UiInteractionSound>()
        var defaultClicks = 0
        var silentClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Column {
                        ThemedButton(
                            onClick = { defaultClicks++ },
                            modifier = Modifier.testTag("test_button_default_audio"),
                        ) {
                            Text("Default")
                        }
                        ThemedButton(
                            onClick = { silentClicks++ },
                            variant = ThemedButtonVariant.OUTLINED,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("test_button_silent_audio"),
                        ) {
                            Text("Silent")
                        }
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("test_button_default_audio").performClick()
        composeRule.waitForIdle()
        assertEquals(1, defaultClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("test_button_silent_audio").performClick()
        composeRule.waitForIdle()
        assertEquals(1, silentClicks)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    fun notificationTonePreviewButtonsSuppressButtonTapAudio() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()

        app.host.setNotifyPrivateIm(true)
        app.host.setNotifyGroupChat(true)
        app.host.setNotifyInventoryOffers(true)
        app.host.setNotifyWorldAlerts(true)
        app.host.setNotifyLocalChat(true)
        app.host.setNotifyRadarAlerts(true)
        app.host.setKeywordAlertsEnabled(true)
        val panelChannels = listOf(
            BackgroundNotificationChannel.PRIVATE_IM,
            BackgroundNotificationChannel.GROUP_CHAT,
            BackgroundNotificationChannel.INVENTORY_OFFERS,
            BackgroundNotificationChannel.WORLD_ALERTS,
            BackgroundNotificationChannel.LOCAL_CHAT,
            BackgroundNotificationChannel.RADAR_ALERTS,
            BackgroundNotificationChannel.KEYWORD_ALERTS,
        )
        for (channel in panelChannels) {
            app.host.setNotificationTone(channel, null)
        }

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            NotificationAlertsAndTonesPanel(host = app.host)
                            KeywordAlertsSettingsPanel(
                                host = app.host,
                                presetGroup = PaletteFamily.CONSOLE_AMBER,
                            )
                        }
                    }
                }
            }

            for (channel in panelChannels) {
                val _ = composeRule
                    .onNodeWithTag("sound_notif_${channel.channelId}_preview")
                    .performScrollTo()
                    .assertIsEnabled()
                    .performClick()
            }
            val _ = composeRule
                .onNodeWithTag("settings_keyword_alerts_preview_tone")
                .performScrollTo()
                .assertIsEnabled()
                .performClick()
            composeRule.waitForIdle()

            assertEquals(
                "Tone preview buttons must not emit BUTTON_TAP over previewed ringtones",
                emptyList<UiInteractionSound>(),
                captured,
            )
        } finally {
            app.host.stopNotificationTonePreview()
        }
    }

    @Test
    fun soundScreenPreviewChipsGateEnabledAndSemanticsWhenNotificationToneIsSilent() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val silentLabel = app.getString(R.string.sound_notif_tone_silent)
        val gatedChannels = listOf(
            "sound_test_chat" to BackgroundNotificationChannel.LOCAL_CHAT,
            "sound_test_im" to BackgroundNotificationChannel.PRIVATE_IM,
            "sound_test_offer" to BackgroundNotificationChannel.INVENTORY_OFFERS,
        )
        val ungatedChipTags = listOf(
            "sound_test_payment",
            "sound_test_tp",
            "sound_test_shutter",
        )

        app.host.setAudio {
            AudioSettings(
                masterMuted = false,
                uiSoundsOn = true,
            )
        }
        for ((_, channel) in gatedChannels) {
            app.host.setNotificationTone(channel, null)
        }

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    SoundScreen(host = app.host)
                }
            }

            val _ = composeRule
                .onNodeWithTag("sound_mixer_list")
                .performScrollToNode(hasTestTag("sound_test_chat"))
            composeRule.waitForIdle()

            // Audible notification tones keep all preview chips enabled without a Silent state description.
            for ((tag, _) in gatedChannels) {
                val node = composeRule.onNodeWithTag(tag).assertIsEnabled()
                assertNull(
                    "Audible chip $tag should not expose Silent stateDescription",
                    node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
                )
            }

            // Silencing LOCAL_CHAT, PRIVATE_IM, and INVENTORY_OFFERS disables their preview chips
            // and exposes the localized Silent stateDescription, while non-notification chips stay enabled.
            for ((_, channel) in gatedChannels) {
                app.host.setNotificationTone(channel, Prefs.NOTIFICATION_TONE_SILENT)
            }
            composeRule.waitForIdle()

            for ((tag, _) in gatedChannels) {
                val node = composeRule.onNodeWithTag(tag).assertIsNotEnabled()
                assertEquals(
                    silentLabel,
                    node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
                )
            }
            for (tag in ungatedChipTags) {
                val _ = composeRule.onNodeWithTag(tag).assertIsEnabled()
            }

            // Restoring LOCAL_CHAT to default re-enables sound_test_chat and clears its Silent stateDescription.
            app.host.setNotificationTone(BackgroundNotificationChannel.LOCAL_CHAT, null)
            composeRule.waitForIdle()
            val restoredChat = composeRule.onNodeWithTag("sound_test_chat").assertIsEnabled()
            assertNull(
                restoredChat.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
            )
            val _ = composeRule.onNodeWithTag("sound_test_im").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("sound_test_offer").assertIsNotEnabled()
        } finally {
            for ((_, channel) in gatedChannels) {
                app.host.setNotificationTone(channel, null)
            }
        }
    }

    @Test
    fun sharedWrappersEmitButtonTapByDefaultAndRespectOptOutAndDisabled() {
        val captured = mutableListOf<UiInteractionSound>()
        var iconDefaultClicks = 0
        var iconSilentClicks = 0
        var iconDisabledClicks = 0
        var tonalDefaultClicks = 0
        var tonalSilentClicks = 0
        var tonalDisabledClicks = 0
        var menuDefaultClicks = 0
        var menuSilentClicks = 0
        var menuDisabledClicks = 0
        var surfaceDefaultClicks = 0
        var surfaceSilentClicks = 0
        var surfaceDisabledClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        ThemedIconButton(
                            onClick = { iconDefaultClicks++ },
                            modifier = Modifier.testTag("wrapper_icon_default"),
                        ) { Text("Icon") }
                        ThemedIconButton(
                            onClick = { iconSilentClicks++ },
                            playInteractionSound = false,
                            modifier = Modifier.testTag("wrapper_icon_silent"),
                        ) { Text("IconSilent") }
                        ThemedIconButton(
                            onClick = { iconDisabledClicks++ },
                            enabled = false,
                            modifier = Modifier.testTag("wrapper_icon_disabled"),
                        ) { Text("IconDisabled") }

                        ThemedFilledTonalIconButton(
                            onClick = { tonalDefaultClicks++ },
                            modifier = Modifier.testTag("wrapper_tonal_default"),
                        ) { Text("Tonal") }
                        ThemedFilledTonalIconButton(
                            onClick = { tonalSilentClicks++ },
                            playInteractionSound = false,
                            modifier = Modifier.testTag("wrapper_tonal_silent"),
                        ) { Text("TonalSilent") }
                        ThemedFilledTonalIconButton(
                            onClick = { tonalDisabledClicks++ },
                            enabled = false,
                            modifier = Modifier.testTag("wrapper_tonal_disabled"),
                        ) { Text("TonalDisabled") }

                        ThemedDropdownMenuItem(
                            text = { Text("MenuDefault") },
                            onClick = { menuDefaultClicks++ },
                            modifier = Modifier.testTag("wrapper_menu_default"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text("MenuSilent") },
                            onClick = { menuSilentClicks++ },
                            playInteractionSound = false,
                            modifier = Modifier.testTag("wrapper_menu_silent"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text("MenuDisabled") },
                            onClick = { menuDisabledClicks++ },
                            enabled = false,
                            modifier = Modifier.testTag("wrapper_menu_disabled"),
                        )

                        ThemedClickableSurface(
                            onClick = { surfaceDefaultClicks++ },
                            modifier = Modifier.testTag("wrapper_surface_default"),
                        ) { Text("SurfaceDefault") }
                        ThemedClickableSurface(
                            onClick = { surfaceSilentClicks++ },
                            playInteractionSound = false,
                            modifier = Modifier.testTag("wrapper_surface_silent"),
                        ) { Text("SurfaceSilent") }
                        ThemedClickableSurface(
                            onClick = { surfaceDisabledClicks++ },
                            enabled = false,
                            modifier = Modifier.testTag("wrapper_surface_disabled"),
                        ) { Text("SurfaceDisabled") }
                    }
                }
            }
        }

        // Default wrappers emit BUTTON_TAP once per tap.
        for (tag in listOf(
            "wrapper_icon_default",
            "wrapper_tonal_default",
            "wrapper_menu_default",
            "wrapper_surface_default",
        )) {
            captured.clear()
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals("Expected single BUTTON_TAP for $tag", listOf(UiInteractionSound.BUTTON_TAP), captured)
        }
        assertEquals(1, iconDefaultClicks)
        assertEquals(1, tonalDefaultClicks)
        assertEquals(1, menuDefaultClicks)
        assertEquals(1, surfaceDefaultClicks)

        // Opt-out wrappers invoke onClick silently.
        for (tag in listOf(
            "wrapper_icon_silent",
            "wrapper_tonal_silent",
            "wrapper_menu_silent",
            "wrapper_surface_silent",
        )) {
            captured.clear()
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals("Expected no audio for $tag", emptyList<UiInteractionSound>(), captured)
        }
        assertEquals(1, iconSilentClicks)
        assertEquals(1, tonalSilentClicks)
        assertEquals(1, menuSilentClicks)
        assertEquals(1, surfaceSilentClicks)

        // Disabled wrappers invoke neither audio nor onClick.
        for (tag in listOf(
            "wrapper_icon_disabled",
            "wrapper_tonal_disabled",
            "wrapper_menu_disabled",
            "wrapper_surface_disabled",
        )) {
            captured.clear()
            val _ = composeRule.onNodeWithTag(tag).performScrollTo().assertIsNotEnabled().performClick()
            composeRule.waitForIdle()
            assertEquals("Expected no audio for disabled $tag", emptyList<UiInteractionSound>(), captured)
        }
        assertEquals(0, iconDisabledClicks)
        assertEquals(0, tonalDisabledClicks)
        assertEquals(0, menuDisabledClicks)
        assertEquals(0, surfaceDisabledClicks)
    }

    @Test
    fun collapsiblePanelChromeHeaderEmitsDirectionalToggleCuesAndRespectsOptOut() {
        val captured = mutableListOf<UiInteractionSound>()
        var expanded by mutableStateOf(true)
        var playToggleSound by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    ThemedToolPanel(
                        title = "Collapsible Settings",
                        collapsible = true,
                        expanded = expanded,
                        onToggleExpanded = { expanded = !expanded },
                        collapseToggleTestTag = "test_collapsible_panel_header",
                        playToggleSound = playToggleSound,
                    ) {
                        Text("Panel content")
                    }
                }
            }
        }

        // Collapsing emits TOGGLE_OFF with no extra BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("test_collapsible_panel_header").performClick()
        composeRule.waitForIdle()
        assertFalse(expanded)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        // Expanding emits TOGGLE_ON with no extra BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("test_collapsible_panel_header").performClick()
        composeRule.waitForIdle()
        assertTrue(expanded)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        // playToggleSound = false suppresses toggle audio while keeping expand/collapse behavior.
        captured.clear()
        playToggleSound = false
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_collapsible_panel_header").performClick()
        composeRule.waitForIdle()
        assertFalse(expanded)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    fun manualAudioAndCustomCueSitesEmitSingleCuePerTap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setAudio { AudioSettings(masterMuted = false, uiSoundsOn = true) }
        val captured = mutableListOf<UiInteractionSound>()
        var zenMode by mutableStateOf(false)
        var bellClicks = 0
        var tonalBellClicks = 0
        var settingsClicks = 0
        var showNotifications by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showNotifications) {
                        NotificationCenterDrawer(
                            host = app.host,
                            onDismiss = { showNotifications = false },
                            onOpenNotificationSettings = { settingsClicks++ },
                        )
                    } else {
                        Column {
                            WorldZenToggleButton(
                                zenMode = zenMode,
                                onToggleZen = { zenMode = !zenMode },
                                modifier = Modifier.testTag("test_zen_toggle"),
                            )
                            NotificationBellButton(
                                host = app.host,
                                onClick = { bellClicks++ },
                                tonalFloating = false,
                                testTagName = "test_bell_standard",
                            )
                            NotificationBellButton(
                                host = app.host,
                                onClick = { tonalBellClicks++ },
                                tonalFloating = true,
                                testTagName = "test_bell_tonal",
                            )
                            ThemedEntityIconButton(
                                icon = Icons.Filled.Edit,
                                actionLabel = "Edit",
                                entityName = "Silent Object",
                                onClick = {},
                                playInteractionSound = false,
                                modifier = Modifier.testTag("test_silent_entity_btn"),
                            )
                            ThemedOverflowActionMenu(
                                actions = listOf(
                                    OverflowMenuAction(
                                        label = "Silent Inspect",
                                        icon = Icons.Filled.Info,
                                        testTag = "test_silent_overflow_item",
                                        onClick = {},
                                    ),
                                ),
                                triggerTestTag = "test_silent_overflow_trigger",
                                playInteractionSound = false,
                            )
                            SoundScreen(host = app.host)
                        }
                    }
                }
            }
        }

        // WorldZenToggleButton emits TOGGLE_ON then TOGGLE_OFF with zero BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("test_zen_toggle").performClick()
        composeRule.waitForIdle()
        assertTrue(zenMode)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("test_zen_toggle").performClick()
        composeRule.waitForIdle()
        assertFalse(zenMode)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        // NotificationBellButton (both standard and tonalFloating) emits exactly one BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("test_bell_standard").performClick()
        composeRule.waitForIdle()
        assertEquals(1, bellClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("test_bell_tonal").performClick()
        composeRule.waitForIdle()
        assertEquals(1, tonalBellClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // AccessibleControls opt-out forwarding suppresses audio on both trigger and menu item.
        captured.clear()
        val _ = composeRule.onNodeWithTag("test_silent_entity_btn").performClick()
        val _ = composeRule.onNodeWithTag("test_silent_overflow_trigger").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_silent_overflow_item").performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // SoundScreen master mute emits TOGGLE_OFF then TOGGLE_ON with zero BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("sound_master_mute").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("sound_master_mute").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        // NotificationCenterDrawer settings button emits exactly one BUTTON_TAP.
        captured.clear()
        showNotifications = true
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithTag("notification_drawer_settings").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, settingsClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Test
    fun themedHudChipRoutesTabSwitchOnlyWhenInactiveAndPreservesOtherChipCues() {
        val captured = mutableListOf<UiInteractionSound>()
        var activeTab by mutableStateOf("first")
        var checkedState by mutableStateOf(false)
        var filterSelected by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Column {
                        ThemedHudChip(
                            label = "First",
                            role = Role.Tab,
                            selected = activeTab == "first",
                            onClick = { activeTab = "first" },
                            modifier = Modifier.testTag("hud_tab_first"),
                        )
                        ThemedHudChip(
                            label = "Second",
                            role = Role.Tab,
                            selected = activeTab == "second",
                            onClick = { activeTab = "second" },
                            modifier = Modifier.testTag("hud_tab_second"),
                        )
                        ThemedHudChip(
                            label = "Toggle",
                            checked = checkedState,
                            onClick = { checkedState = !checkedState },
                            modifier = Modifier.testTag("hud_toggle_chip"),
                        )
                        ThemedHudChip(
                            label = "Filter",
                            selected = filterSelected,
                            onClick = { filterSelected = !filterSelected },
                            modifier = Modifier.testTag("hud_filter_chip"),
                        )
                        ThemedHudChip(
                            label = "Action",
                            onClick = {},
                            modifier = Modifier.testTag("hud_action_chip"),
                        )
                    }
                }
            }
        }

        // Tapping already-active tab chip emits nothing.
        val _ = composeRule.onNodeWithTag("hud_tab_first").performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Switching to inactive tab chip emits TAB_SWITCH once.
        val _ = composeRule.onNodeWithTag("hud_tab_second").performClick()
        composeRule.waitForIdle()
        assertEquals("second", activeTab)
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Re-tapping the newly active tab chip emits nothing.
        val _ = composeRule.onNodeWithTag("hud_tab_second").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Checked toggle chip still emits TOGGLE_ON then TOGGLE_OFF.
        captured.clear()
        val _ = composeRule.onNodeWithTag("hud_toggle_chip").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)
        val _ = composeRule.onNodeWithTag("hud_toggle_chip").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)

        // Non-tab stateful chip still emits SELECTION_TICK, and plain chip emits BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("hud_filter_chip").performClick()
        val _ = composeRule.onNodeWithTag("hud_action_chip").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(UiInteractionSound.SELECTION_TICK, UiInteractionSound.BUTTON_TAP),
            captured,
        )
    }

    @Test
    fun themedUndoRedoHeaderActionsEmitsSingleButtonTapPerAction() {
        val captured = mutableListOf<UiInteractionSound>()
        var canUndo by mutableStateOf(true)
        var canRedo by mutableStateOf(true)
        var undoCount = 0
        var redoCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    ThemedUndoRedoHeaderActions(
                        canUndo = canUndo,
                        canRedo = canRedo,
                        onUndo = { undoCount++ },
                        onRedo = { redoCount++ },
                        undoTestTag = "studio_undo_btn",
                        redoTestTag = "studio_redo_btn",
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("studio_undo_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, undoCount)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("studio_redo_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, redoCount)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Disabled undo/redo emit nothing.
        captured.clear()
        canUndo = false
        canRedo = false
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("studio_undo_btn").assertIsNotEnabled().performClick()
        val _ = composeRule.onNodeWithTag("studio_redo_btn").assertIsNotEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    fun groupMutePreferenceMenuEmitsButtonTapForEveryAction() {
        val captured = mutableListOf<UiInteractionSound>()
        var activeRule by mutableStateOf<GroupSilenceRule?>(GroupSilenceRule.Indefinite)
        val silencedDurations = mutableListOf<GroupSilenceDuration>()
        var unmuteCalls = 0
        val fixedNow = 1_700_000_000_000L

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    GroupChatSilencePreferenceRow(
                        groupName = "Builders Guild",
                        activeRule = activeRule,
                        nowMs = fixedNow,
                        onSilence = { silencedDurations += it },
                        onUnmute = { unmuteCalls++ },
                    )
                }
            }
        }

        val prefMenuTags = listOf(
            "group_pref_mute_option_unmute",
            "group_pref_mute_option_15m",
            "group_pref_mute_option_1h",
            "group_pref_mute_option_until_relog",
            "group_pref_mute_option_indefinite",
        )
        for (optionTag in prefMenuTags) {
            val _ = composeRule.onNodeWithTag("group_pref_mute_selector").performClick()
            composeRule.waitForIdle()
            captured.clear()
            val _ = composeRule.onNodeWithTag(optionTag).performClick()
            composeRule.waitForIdle()
            assertEquals(
                "Selecting $optionTag must emit BUTTON_TAP",
                listOf(UiInteractionSound.BUTTON_TAP),
                captured,
            )
        }

        assertEquals(1, unmuteCalls)
        assertEquals(4, silencedDurations.size)
    }

    @Test
    fun groupAccountingPeriodButtonsEmitButtonTapWhenEnabled() {
        val captured = mutableListOf<UiInteractionSound>()
        val groupId = UUID.randomUUID()
        var currentInterval by mutableIntStateOf(0)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    GroupLandAndMoneyTab(
                        groupId = groupId,
                        personalContribution = 1024,
                        totalContributed = 4608,
                        parcelsState = GroupParcelsState(
                            groupId = groupId,
                            hasReceivedReply = true,
                            complete = true,
                        ),
                        accountingState = GroupAccountingState(
                            groupId = groupId,
                            currentInterval = currentInterval,
                        ),
                        canViewAccounting = true,
                        activeSubView = GroupAccountingSubView.PLANNING,
                        onSelectSubView = {},
                        onSelectInterval = { currentInterval = it },
                        onApplyContribution = { GroupContributionResult.Submitted },
                        onTeleportToParcel = {},
                        onRefreshParcels = {},
                        onRefreshAccounting = {},
                    )
                }
            }
        }

        val _ = composeRule
            .onNodeWithTag("group_land_and_money_tab")
            .performScrollToNode(hasAnyDescendant(hasTestTag("group_accounting_prev_period")))
        composeRule.waitForIdle()

        // Next period is disabled at interval 0 and emits no audio.
        val _ = composeRule.onNodeWithTag("group_accounting_next_period").assertIsNotEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Previous period emits BUTTON_TAP and increments interval.
        val _ = composeRule.onNodeWithTag("group_accounting_prev_period").performClick()
        composeRule.waitForIdle()
        assertEquals(1, currentInterval)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Next period is now enabled, emits BUTTON_TAP, and decrements interval.
        captured.clear()
        val _ = composeRule.onNodeWithTag("group_accounting_next_period").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(0, currentInterval)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
    @Test
    fun inventorySharePickerAndInboundShareDestinationRowsEmitButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val giftsId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val gifts = InventoryFolder(id = giftsId, parentId = rootId, name = "Gifts", typeDefault = -1, version = 1)
        val landmark = InventoryItem(
            id = UUID.randomUUID(),
            parentId = giftsId,
            name = "Harbor Landmark",
            assetId = UUID.randomUUID(),
            assetType = InventoryActionLogic.ASSET_LANDMARK,
            invType = 0,
            description = "",
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, giftsId to gifts),
            items = mapOf(giftsId to listOf(landmark)),
            loaded = setOf(rootId, giftsId),
        )
        var showInboundSheet by mutableStateOf(false)
        var sharedCount = 0
        var localSelected = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (!showInboundSheet) {
                        InventorySharePickerSheetContent(
                            inv = state,
                            isConnected = true,
                            selfId = selfId,
                            recipientId = peerId,
                            recipientName = "Alex Resident",
                            onFetchFolder = {},
                            onFetchSubtree = {},
                            onShareItem = { _, _, _ -> sharedCount++ },
                            onShareFolder = { _, _, _ -> },
                            onReportFeedback = { _, _ -> },
                            onDismiss = {},
                        )
                    } else {
                        InboundShareDestinationSheetContent(
                            share = PendingInboundTextShare(
                                text = "Meet at Caledon Oxbridge",
                                sourceAppLabel = "Chrome",
                            ),
                            conversations = listOf(
                                ShareConversationDestination.PrivateIm(
                                    id = peerId,
                                    displayName = "Alex Resident",
                                    sortTimestampMs = 1_000L,
                                ),
                            ),
                            onSelectLocalChat = { localSelected = true },
                            onSelectIm = { _, _ -> },
                            onSelectGroup = { _, _ -> },
                            onSaveAsNotecard = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        // Tapping folder row navigates into Gifts and emits BUTTON_TAP.
        val _ = composeRule.onNodeWithText("Gifts").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Tapping item share action opens confirmation and emits BUTTON_TAP + DRAWER_OPEN; confirming shares the item and emits BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_item_${landmark.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP, UiInteractionSound.DRAWER_OPEN), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_confirm")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, sharedCount)
        assertTrue(UiInteractionSound.BUTTON_TAP in captured)

        // Tapping ShareDestinationRow in InboundShareDestinationSheetContent emits BUTTON_TAP.
        showInboundSheet = true
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithTag("inbound_share_dest_local")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(localSelected)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Test
    fun audioModifierHelpersDispatchExpectedCuesAndRespectGuards() {
        val captured = mutableListOf<UiInteractionSound>()
        var toggled by mutableStateOf(false)
        var selected by mutableStateOf(false)
        var longClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Column {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .audioClickable(
                                    role = Role.Button,
                                    onClickLabel = "Tap action",
                                    onClick = {},
                                )
                                .testTag("helper_clickable"),
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .audioClickable(
                                    enabled = false,
                                    role = Role.Button,
                                    onClick = {},
                                )
                                .testTag("helper_clickable_disabled"),
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .audioClickable(
                                    role = Role.Tab,
                                    sound = null,
                                    onClick = {},
                                )
                                .testTag("helper_clickable_silent"),
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .audioCombinedClickable(
                                    role = Role.Button,
                                    onLongClick = { longClicks++ },
                                    longClickSound = UiInteractionSound.SELECTION_TICK,
                                    onClick = {},
                                )
                                .testTag("helper_combined"),
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .audioToggleable(
                                    value = toggled,
                                    role = Role.Switch,
                                    onClickLabel = "Toggle HUD",
                                    onValueChange = { toggled = it },
                                )
                                .testTag("helper_toggleable"),
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .audioSelectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClickLabel = "Pick option",
                                    onClick = { selected = true },
                                )
                                .testTag("helper_selectable"),
                        )
                    }
                }
            }
        }

        // audioClickable emits BUTTON_TAP and preserves onClickLabel.
        val clickableNode = composeRule.onNodeWithTag("helper_clickable")
        assertEquals(
            "Tap action",
            clickableNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label,
        )
        val _ = clickableNode.performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Disabled and sound = null stay silent.
        captured.clear()
        val _ = composeRule.onNodeWithTag("helper_clickable_disabled").performClick()
        val _ = composeRule.onNodeWithTag("helper_clickable_silent").performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // audioCombinedClickable emits BUTTON_TAP on click and custom longClickSound on long click.
        captured.clear()
        val _ = composeRule.onNodeWithTag("helper_combined").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("helper_combined").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(1, longClicks)
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)

        // audioToggleable emits TOGGLE_ON then TOGGLE_OFF and preserves onClickLabel.
        captured.clear()
        val toggleNode = composeRule.onNodeWithTag("helper_toggleable")
        assertEquals(
            "Toggle HUD",
            toggleNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label,
        )
        val _ = toggleNode.performClick()
        composeRule.waitForIdle()
        assertTrue(toggled)
        val _ = toggleNode.performClick()
        composeRule.waitForIdle()
        assertFalse(toggled)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)

        // audioSelectable emits SELECTION_TICK once and stays quiet when already selected.
        captured.clear()
        val selectableNode = composeRule.onNodeWithTag("helper_selectable")
        assertEquals(
            "Pick option",
            selectableNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label,
        )
        val _ = selectableNode.performClick()
        composeRule.waitForIdle()
        assertTrue(selected)
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)

        val _ = selectableNode.performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)
    }

    @Test
    fun worldTouchCockpitEmitsToggleCuesAndTabSwitchWithoutDuplicates() {
        val captured = mutableListOf<UiInteractionSound>()
        val cameraRig = CameraRig()
        var state by mutableStateOf(
            ExternalPresentationState(
                availableDisplays = listOf(
                    ExternalPresentationDisplay(
                        displayId = 3,
                        name = "AR Glasses",
                        widthPx = 1920,
                        heightPx = 1080,
                        refreshRateHz = 60f,
                    ),
                ),
                theaterModeEnabled = true,
                activeDisplayId = 3,
                activeDisplayName = "AR Glasses",
                activeDisplayWidthPx = 1920,
                activeDisplayHeightPx = 1080,
                showWornHudsOnExternalDisplay = false,
                externalSurfaceReady = true,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    WorldTouchCockpit(
                        presentationState = state,
                        cameraRig = cameraRig,
                        bodyYawRadians = 0f,
                        onToggleShowWornHuds = { show ->
                            state = state.copy(showWornHudsOnExternalDisplay = show)
                        },
                        onExitTheaterMode = {},
                        chatContent = { Text("Mock Chat Pane") },
                        radarContent = { Text("Mock Radar Pane") },
                        inventoryContent = { Text("Mock Inventory Pane") },
                        phototoolsContent = { Text("Mock Phototools Pane") },
                    )
                }
            }
        }

        // HUD switch emits single TOGGLE_ON then TOGGLE_OFF (no duplicate from inner ThemedSwitch).
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_hud_toggle").performClick()
        composeRule.waitForIdle()
        assertTrue(state.showWornHudsOnExternalDisplay)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_hud_toggle").performClick()
        composeRule.waitForIdle()
        assertFalse(state.showWornHudsOnExternalDisplay)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        // Re-selecting the active Trackpad tab emits nothing.
        captured.clear()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_tab_trackpad").performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Switching to Chat emits TAB_SWITCH; re-tapping Chat stays silent.
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_tab_chat").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        val _ = composeRule.onNodeWithTag("world_touch_cockpit_tab_chat").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Switching to Radar emits TAB_SWITCH.
        captured.clear()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_tab_radar").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
    @Test
    fun inventoryRowsCreateSheetAndActionSheetEmitExpectedAudioCues() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()
        val rootId = UUID.randomUUID()
        val outfitsId = UUID.randomUUID()
        val rootFolder = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val outfitsFolder = InventoryFolder(id = outfitsId, parentId = rootId, name = "Outfits", typeDefault = -1, version = 1)
        val notecardItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitsId,
            name = "Welcome Note",
            assetId = UUID.randomUUID(),
            assetType = InventoryActionLogic.ASSET_NOTECARD,
            invType = 7,
            description = "Notes",
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
        )
        val invState = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to rootFolder, outfitsId to outfitsFolder),
            items = mapOf(outfitsId to listOf(notecardItem)),
            loaded = setOf(rootId, outfitsId),
        )
        var multiSelect by mutableStateOf(false)
        var folderSelected by mutableStateOf(false)
        var itemSelected by mutableStateOf(false)
        var showCreateSheet by mutableStateOf(false)
        var showActionSheet by mutableStateOf(false)
        var newFolderClicked = 0
        var propertiesClicked = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Column {
                        FolderRow(
                            folder = outfitsFolder,
                            inv = invState,
                            showLocation = false,
                            isMultiSelectMode = multiSelect,
                            isSelected = folderSelected,
                            onOpen = {},
                            onOpenActions = {},
                            onToggleSelect = { folderSelected = !folderSelected },
                        )
                        ItemRow(
                            item = notecardItem,
                            inv = invState,
                            showLocation = false,
                            isMultiSelectMode = multiSelect,
                            isSelected = itemSelected,
                            onPrimaryTap = {},
                            onOpenActions = {},
                            onToggleSelect = { itemSelected = !itemSelected },
                        )
                    }
                    if (showCreateSheet) {
                        InventoryCreateMenuBottomSheet(
                            folderId = rootId,
                            folderName = "My Inventory",
                            initialPage = InventoryCreateMenuPage.ROOT,
                            onDismiss = { showCreateSheet = false },
                            onNewFolder = { newFolderClicked++ },
                            onNewNotecard = {},
                            onNewScript = {},
                            onCreateWearable = { _, _ -> },
                            onUploadLocalAsset = {},
                        )
                    }
                    if (showActionSheet) {
                        InventoryActionBottomSheet(
                            target = InventoryTarget.Item(notecardItem),
                            inv = invState,
                            host = app.host,
                            onDismiss = { showActionSheet = false },
                            onPrimaryLandmarkTeleport = {},
                            onPrimaryReadNotecard = {},
                            onPreviewTexture = {},
                            onEditNotecard = {},
                            onNewNotecard = {},
                            onWearFolderOutfit = { _, _ -> },
                            onOpenAttachmentPicker = {},
                            onOutfitNotice = {},
                            onOutfitError = {},
                            onUnpackBox = {},
                            onRezItem = {},
                            onAddAnimationToAo = {},
                            onCreateSubfolder = {},
                            onRename = {},
                            onMove = {},
                            onCopy = {},
                            onShare = {},
                            onProperties = { propertiesClicked++ },
                            onCreateLink = {},
                            onRestoreFromTrash = {},
                            onMoveToTrash = {},
                            onDeletePermanentlyRequest = {},
                            onEmptyTrashRequest = {},
                        )
                    }
                }
            }
        }

        // Normal mode taps on FolderRow and ItemRow emit BUTTON_TAP.
        val _ = composeRule.onNodeWithText("Outfits").performClick()
        val _ = composeRule.onNodeWithText("Welcome Note").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP, UiInteractionSound.BUTTON_TAP), captured)

        // Multi-select mode toggles emit TOGGLE_ON then TOGGLE_OFF.
        multiSelect = true
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithText("Outfits").performClick()
        composeRule.waitForIdle()
        assertTrue(folderSelected)
        val _ = composeRule.onNodeWithText("Outfits").performClick()
        composeRule.waitForIdle()
        assertFalse(folderSelected)
        val _ = composeRule.onNodeWithText("Welcome Note").performClick()
        composeRule.waitForIdle()
        assertTrue(itemSelected)
        assertEquals(
            listOf(
                UiInteractionSound.TOGGLE_ON,
                UiInteractionSound.TOGGLE_OFF,
                UiInteractionSound.TOGGLE_ON,
            ),
            captured,
        )

        // InventoryCreateMenuBottomSheet rows emit BUTTON_TAP.
        showCreateSheet = true
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithTag("inventory_new_folder").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, newFolderClicked)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
        showCreateSheet = false
        composeRule.waitForIdle()

        // InventoryActionBottomSheet rows emit BUTTON_TAP.
        showActionSheet = true
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithText("Properties").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, propertiesClicked)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Test
    fun groupChatSilenceSelectorEmitsButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    GroupChatSilencePreferenceRow(
                        groupName = "Builders Guild",
                        activeRule = null,
                        nowMs = 1_000L,
                        onSilence = {},
                        onUnmute = {},
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("group_pref_mute_selector").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Test
    fun themedTabEmitsTabSwitchOnlyWhenUnselectedAndRespectsSoundOverride() {
        val captured = mutableListOf<UiInteractionSound>()
        val clicks = mutableListOf<String>()
        var selectedIndex by mutableIntStateOf(0)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Row {
                        ThemedTab(
                            selected = selectedIndex == 0,
                            onClick = {
                                clicks += "first"
                                selectedIndex = 0
                            },
                            text = { Text("First") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("themed_tab_first"),
                        )
                        ThemedTab(
                            selected = selectedIndex == 1,
                            onClick = {
                                clicks += "second"
                                selectedIndex = 1
                            },
                            text = { Text("Second") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("themed_tab_second"),
                        )
                        ThemedTab(
                            selected = selectedIndex == 2,
                            onClick = {
                                clicks += "silent"
                                selectedIndex = 2
                            },
                            text = { Text("Silent") },
                            sound = null,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("themed_tab_silent"),
                        )
                    }
                }
            }
        }

        // Tapping the already selected tab invokes onClick but emits nothing.
        val _ = composeRule.onNodeWithTag("themed_tab_first").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("first"), clicks)
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Tapping an unselected tab emits TAB_SWITCH and invokes onClick.
        val _ = composeRule.onNodeWithTag("themed_tab_second").performClick()
        composeRule.waitForIdle()
        assertEquals(1, selectedIndex)
        assertEquals(listOf("first", "second"), clicks)
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Re-tapping the now-selected tab stays quiet.
        val _ = composeRule.onNodeWithTag("themed_tab_second").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Passing sound = null stays quiet even when tapping an unselected tab.
        captured.clear()
        val _ = composeRule.onNodeWithTag("themed_tab_silent").performClick()
        composeRule.waitForIdle()
        assertEquals(2, selectedIndex)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }
}
