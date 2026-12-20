package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationStepBuilders
import app.linkpoint.core.mcp.AutomationTriggerType
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineIcon
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.UploadedAssetResult
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CompiledPoseAnim
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.net.CellularDataSaverMode
import app.linkpoint.viewer.theme.CustomThemeCodec
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedInlineStatusText
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.poser.PoseCaptureDialog
import app.linkpoint.viewer.ui.poser.PoserPublishActions
import app.linkpoint.viewer.ui.poser.PoserPublishDialog
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class InlineStatusBannerAccessibilityComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher = SemanticsMatcher.expectValue(
        SemanticsProperties.LiveRegion,
        mode,
    )

    private fun createHost(prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp))
    }

    private fun makeItem(
        name: String,
        parentId: UUID,
        ownerMask: Long = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
    ): InventoryItem = InventoryItem(
        id = UUID.randomUUID(),
        parentId = parentId,
        name = name,
        assetId = UUID.randomUUID(),
        assetType = InventoryActionLogic.ASSET_LANDMARK,
        invType = 0,
        description = "",
        ownerMask = ownerMask,
    )

    @Test
    fun themedInlineStatusBannerSupportsPoliteDefaultAndAssertiveMode() {
        var bottomClicked = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    ThemedInlineStatusBanner(
                        message = "Polite status update",
                        modifier = Modifier.testTag("banner_polite"),
                    )
                    ThemedInlineStatusBanner(
                        message = "Urgent failure notice",
                        tone = StatusBadgeTone.ERROR,
                        liveRegionMode = LiveRegionMode.Assertive,
                        modifier = Modifier.testTag("banner_assertive"),
                        bottomAction = {
                            ThemedButton(
                                onClick = { bottomClicked = true },
                                modifier = Modifier.testTag("banner_assertive_action"),
                            ) {
                                Text("Retry")
                            }
                        },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("banner_polite")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assertTextContains("Polite status update")

        val _ = composeRule.onNodeWithTag("banner_assertive")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("Urgent failure notice")

        val _ = composeRule.onNodeWithTag("banner_assertive_action")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(bottomClicked)
    }

    @Test
    fun soundScreenMeteredPausedBannerExposesPoliteLiveRegionAndReflowsAt320Dp200Percent() {
        val host = createHost("sound_metered_paused_a11y_test")
        host.setAudio { it.copy(musicOn = true, masterMuted = false) }
        host.setCellularDataSaverMode(CellularDataSaverMode.ALWAYS_ON)
        host.parcelAudio.setCustomMusicUrl("https://stream.example.test/radio.mp3")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        SoundScreen(host = host)
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            host.parcelAudio.state.value.meteredPaused
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("sound_mixer_list")
            .performScrollToNode(hasTestTag("sound_metered_paused_banner"))
        composeRule.waitForIdle()

        val banner = composeRule.onNodeWithTag("sound_metered_paused_banner")
        val playAnyway = composeRule.onNodeWithTag("sound_metered_play_anyway")

        val _ = banner
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assertTextContains("paused", substring = true, ignoreCase = true)

        val _ = playAnyway
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Verify 320dp reflow: Play anyway button sits cleanly inside the banner's width and below its top text area.
        val bannerBounds = banner.fetchSemanticsNode().boundsInRoot
        val buttonBounds = playAnyway.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected banner width <= 320px at 1f density, was ${bannerBounds.width}",
            bannerBounds.width <= 320.5f,
        )
        assertTrue(
            "Expected play anyway button to fit within banner right edge (${buttonBounds.right} <= ${bannerBounds.right})",
            buttonBounds.right <= bannerBounds.right + 0.5f,
        )
        assertTrue(
            "Expected play anyway button to stack below banner notice text (buttonTop=${buttonBounds.top}, bannerTop=${bannerBounds.top})",
            buttonBounds.top > bannerBounds.top + 24f,
        )

        val _ = composeRule.onNodeWithTag("sound_mixer_list")
            .performScrollToNode(hasTestTag("sound_metered_play_anyway"))
        composeRule.waitForIdle()
        val _ = playAnyway.performClick()
        composeRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        val afterClick = host.parcelAudio.state.value
        assertTrue(
            "Expected meteredOverrideActive=true and meteredPaused=false after clicking Play anyway, was $afterClick",
            afterClick.meteredOverrideActive && !afterClick.meteredPaused,
        )
    }

    @Test
    fun cellularBudgetWarningExposesAssertiveLiveRegion() {
        val host = createHost("cellular_budget_warning_a11y_test")
        host.meteredTrafficTracker.recordMeteredBytesForTest(60L * 1024L * 1024L)
        host.setCellularDataBudgetMb(50)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ConnectionSettingsPanel(
                        host = host,
                        presetGroup = PaletteFamily.entries.first(),
                    )
                }
            }
        }

        val warning = composeRule.onNodeWithTag("settings_cellular_budget_warning")
        val _ = warning
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("50", substring = true)
    }

    @Test
    fun inventorySharePickerBlockedItemAndFolderConfirmDialogsExposeAssertiveLiveRegion() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val packId = UUID.randomUUID()
        val nestedId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val pack = InventoryFolder(id = packId, parentId = rootId, name = "Gift Pack", typeDefault = -1, version = 1)
        val nested = InventoryFolder(id = nestedId, parentId = packId, name = "Accessories", typeDefault = -1, version = 1)
        val noCopyItem = makeItem("Unique Trophy", rootId, ownerMask = InventoryItem.PERM_TRANSFER)
        val noTransferNested = makeItem("No-Trans Hat", nestedId, ownerMask = InventoryItem.PERM_COPY)
        var state by mutableStateOf(
            InventoryState(
                rootId = rootId,
                folders = mapOf(rootId to root, packId to pack, nestedId to nested),
                items = mapOf(rootId to listOf(noCopyItem)),
                loaded = setOf(rootId, packId),
            ),
        )
        var isConnected by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        InventorySharePickerSheetContent(
                            inv = state,
                            isConnected = isConnected,
                            selfId = selfId,
                            recipientId = peerId,
                            recipientName = "Morgan Resident",
                            onFetchFolder = {},
                            onFetchSubtree = {
                                state = state.copy(
                                    items = state.items + (nestedId to listOf(noTransferNested)),
                                    loaded = state.loaded + nestedId,
                                )
                            },
                            onShareItem = { _, _, _ -> },
                            onShareFolder = { _, _, _ -> },
                            onReportFeedback = { _, _ -> },
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        // 1. Item confirmation branch: open no-copy dialog while connected, then disconnect to trigger blocked banner.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_list")
            .performScrollToNode(hasTestTag("inventory_share_picker_share_item_${noCopyItem.id}"))
        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_item_${noCopyItem.id}").performClick()
        composeRule.waitForIdle()

        composeRule.runOnUiThread { isConnected = false }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("inventory_share_picker_confirm_blocked")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))

        val _ = composeRule.onNodeWithTag("inventory_share_picker_confirm_cancel").performClick()
        composeRule.waitForIdle()

        // 2. Folder confirmation branch: reconnect and tap share on folder with unloaded nested non-transferable item.
        composeRule.runOnUiThread { isConnected = true }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("inventory_share_picker_list")
            .performScrollToNode(hasTestTag("inventory_share_picker_share_folder_$packId"))
        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_folder_$packId").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("inventory_share_picker_confirm_blocked")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("non-transferable", substring = true, ignoreCase = true)
    }

    @Test
    fun experiencePermissionErrorExposesAssertiveLiveRegionAt320Dp200Percent() {
        val host = createHost("experience_permission_error_a11y_test")
        val prompt = ExperiencePermissionPrompt(
            experienceId = UUID.randomUUID(),
            objectName = "Adventure HUD",
            ownerName = "Quest Master",
            experienceName = "Harbor Quest",
            description = "Requests teleport and animation permissions.",
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        ExperiencePermissionSheetContent(
                            host = host,
                            prompt = prompt,
                            queueSize = 1,
                            isConnected = true,
                            disconnectedMsg = "Disconnected from simulator",
                            reconnectingNotice = "Simulator rejected experience permission reply.",
                            onDisconnected = {},
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("experience_permission_error")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("Simulator rejected experience permission reply.")
    }

    @Test
    fun routinesAndRulesWarningBannerAndValidationHintsExposeExpectedLiveRegions() {
        val homeRoutine = QuickRoutine(
            id = "custom_go_home",
            name = "Return Home",
            summary = "Teleport home",
            icon = QuickRoutineIcon.PLACE,
            steps = listOf(AutomationStepBuilders.teleportHomeStep()),
            isBuiltIn = false,
        )
        val parcelRule = AutomationRule(
            id = "rule_home_loop_a11y",
            name = "Home Loop Check",
            triggerType = AutomationTriggerType.PARCEL_ENTER,
            matchValue = "Club*",
            routineId = homeRoutine.id,
            enabled = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        RoutinesAndRulesContent(
                            allRoutines = BuiltInRoutines.ALL + homeRoutine,
                            customRoutines = listOf(homeRoutine),
                            rules = listOf(parcelRule),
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
            }
        }

        // Open rule editor for the teleport-loop rule: warning banner is Assertive, save hint is Polite.
        val _ = composeRule.onNodeWithTag("automation_rule_edit_${parcelRule.id}")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("rule_teleport_loop_warning")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))

        val _ = composeRule.onNodeWithTag("rule_editor_save_hint")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun routineBuilderValidationAndSaveHintsExposePoliteLiveRegion() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        RoutinesAndRulesContent(
                            allRoutines = BuiltInRoutines.ALL,
                            customRoutines = emptyList(),
                            rules = emptyList(),
                            availableAoSetNames = emptyList(),
                            routineStatus = QuickRoutineStatus.Idle,
                            killSwitchEngaged = false,
                            bannerState = null,
                            initialTab = TAB_ROUTINES,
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
            }
        }

        val _ = composeRule.onNodeWithTag("routines_rules_new_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("routine_step_validation_hint")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        val _ = composeRule.onNodeWithTag("routine_builder_save_hint")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun customThemeStudioBannersExposeExpectedLiveRegionsAnd48DpDismissTarget() {
        val palette = Palettes.ALL.first()
        val fallbackColors = CustomThemeCodec.fallbackColorsForPalette(palette)
        val lowContrastColors = fallbackColors + ("ink2" to (fallbackColors["surf"] ?: "#101A1C"))
        val draftTheme = CustomThemeCodec.themeFromPalette(palette).copy(colors = lowContrastColors)
        val contrastWarnings = CustomThemeCodec.auditCustomThemeContrast(lowContrastColors, fallbackColors)
        assertTrue("Expected low contrast warnings for identical ink2/surf colors", contrastWarnings.isNotEmpty())

        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            CustomThemeStudioTabContent(
                                draftTheme = draftTheme,
                                fallbackColors = fallbackColors,
                                contrastWarnings = contrastWarnings,
                                errorMessage = "Invalid theme JSON payload.",
                                statusMessage = "Saved to device",
                                onDismissError = { dismissed = true },
                                onRenameTheme = {},
                                onSelectToken = {},
                            )
                        }
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("theme_studio_error_alert")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("Invalid theme JSON payload.")

        val _ = composeRule.onNodeWithTag("theme_studio_error_dismiss")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertTrue("Expected onDismissError callback to fire", dismissed)

        val _ = composeRule.onNodeWithTag("theme_studio_status_banner")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assertTextContains("Saved to device")

        val _ = composeRule.onNodeWithTag("theme_studio_contrast_warning")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun themedInlineStatusTextAndCustomSupportingTextExposeLiveRegions() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    ThemedInlineStatusText(
                        text = "Polite inline status",
                        modifier = Modifier.testTag("inline_status_polite"),
                    )
                    ThemedInlineStatusText(
                        text = "Assertive inline error",
                        liveRegionMode = LiveRegionMode.Assertive,
                        modifier = Modifier.testTag("inline_status_assertive"),
                    )
                    ThemedTextField(
                        value = "bad",
                        onValueChange = {},
                        errorMessage = "Invalid input",
                        supportingText = {
                            Text(
                                text = "Custom error supporting text",
                                modifier = Modifier.testTag("custom_supporting_error"),
                            )
                        },
                        modifier = Modifier.testTag("custom_supporting_field"),
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("inline_status_polite")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assertTextContains("Polite inline status")

        val _ = composeRule.onNodeWithTag("inline_status_assertive")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("Assertive inline error")

        val _ = composeRule.onNode(
            hasTestTag("custom_supporting_error") and hasAnyAncestor(hasLiveRegion(LiveRegionMode.Polite)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
    }

    @Test
    fun scriptDialogDisconnectAndOverLimitErrorsExposeLiveRegions() {
        val dialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "Greeter",
            ownerName = "Script Owner",
            message = "Enter a reply",
            channel = 42,
            buttons = listOf("!!llTextBox!!"),
            imageId = UUID.randomUUID(),
        )
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScriptDialogInteractionContent(
                    dialog = dialog,
                    worldInput = WorldInputController(),
                    isConnected = true,
                    onSelectButton = {},
                    onSubmitText = { true },
                    reconnectingNotice = "Simulator reconnecting — try again shortly.",
                )
            }
        }

        val _ = composeRule.onNodeWithTag("script_dialog_disconnected_notice")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))

        composeRule.onNodeWithTag("script_dialog_textbox_input")
            .performTextInput("a".repeat(260))
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("script_dialog_textbox_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun inventoryMediaPreviewErrorStatusPillAndRetryRoleExposeExpectedSemantics() {
        var retried = false
        var soundState by mutableStateOf<SoundAssetLoadState>(SoundAssetLoadState.Failed("Timeout"))
        var playbackNotice by mutableStateOf(PreviewPlaybackNotice.NONE)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryMediaPreviewSheetContent(
                    title = "Ambient Wind",
                    subtitle = "Sound",
                    kind = InventoryMediaPreviewKind.SOUND,
                    soundLoadState = soundState,
                    playbackNotice = playbackNotice,
                    canPlayLocally = true,
                    canPlayInWorld = true,
                    canStop = false,
                    onPlayLocally = {},
                    onPlayInWorld = {},
                    onStop = {},
                    onRetryLoad = { retried = true },
                    onAddToAo = null,
                    onMoreActions = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_preview_error")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))

        val _ = composeRule.onNodeWithTag("inventory_preview_retry")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertTrue(retried)

        soundState = SoundAssetLoadState.Ready(durationMs = 1500L)
        playbackNotice = PreviewPlaybackNotice.LOCAL_SOUND
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("inventory_preview_status_pill")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
    }

    @Test
    fun aoNotecardImportStatusAndPoserDialogsExposeLiveRegions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.resetAvatarPose()
        app.host.setAvatarPoseBone("mHead", BoneRotationDeg(10f, 0f, 0f))
        val quoteGate = CompletableDeferred<AssetUploadQuote>()
        val uploadGate = CompletableDeferred<UploadedAssetResult>()
        val fakeActions = object : PoserPublishActions {
            override fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim = app.host.compileCurrentPoseAnim(options)

            override suspend fun requestAnimationUploadQuote(
                name: String,
                description: String,
            ): AssetUploadQuote = quoteGate.await()

            override suspend fun uploadAnimationAsset(
                name: String,
                animBytes: ByteArray,
                description: String,
                quote: AssetUploadQuote,
            ): UploadedAssetResult = uploadGate.await()

            override fun finishPublish(assetId: UUID, playInWorld: Boolean) = Unit
        }

        var importingNotecard by mutableStateOf(true)
        var showPublish by mutableStateOf(false)
        var showCapture by mutableStateOf(false)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    AoNotecardImportStatus(
                        importingNotecard = importingNotecard,
                        importError = "Missing animation",
                    )
                    if (showCapture) {
                        PoseCaptureDialog(
                            onLandmarksCaptured = { _, _ -> },
                            onDismiss = { showCapture = false },
                            hasCameraHardwareOverride = false,
                        )
                    }
                    if (showPublish) {
                        PoserPublishDialog(
                            initialName = "Hero Pose",
                            actions = fakeActions,
                            onDismiss = { showPublish = false },
                            onPublished = { _, _, _ -> },
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("ao_notecard_importing")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        val _ = composeRule.onNodeWithTag("ao_notecard_import_error")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))

        importingNotecard = false
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        showCapture = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_status_message")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
        showCapture = false
        composeRule.waitForIdle()

        showPublish = true
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("poser_publish_request_quote_button").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("poser_publish_quoting_indicator")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        val _ = quoteGate.completeExceptionally(IllegalStateException("Quote failed"))
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_publish_error_text")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
    }
}
