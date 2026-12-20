package app.linkpoint.viewer.ui.components

import android.graphics.Bitmap
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.model.UploadedAssetResult
import app.linkpoint.core.scene.CompiledPoseAnim
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.lens.NormalizedCropRect
import app.linkpoint.viewer.lens.VisualLensSessionTarget
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.AdaptiveSplitCockpitPane
import app.linkpoint.viewer.ui.LoginScreen
import app.linkpoint.viewer.ui.NavDestination
import app.linkpoint.viewer.ui.RootDestinationBody
import app.linkpoint.viewer.ui.SplitCockpitMode
import app.linkpoint.viewer.ui.SplitCockpitPane
import app.linkpoint.viewer.ui.SystemDialogSheetHost
import app.linkpoint.viewer.ui.WorldModalToolSheet
import app.linkpoint.viewer.ui.WornHudPanel
import app.linkpoint.viewer.ui.lens.VisualLensCropOverlay
import app.linkpoint.viewer.ui.lens.VisualLensHost
import app.linkpoint.viewer.ui.poser.PoserPublishActions
import app.linkpoint.viewer.ui.poser.PoserPublishDialog
import app.linkpoint.viewer.ui.resolveShellDestinationSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ModalTransitionAudioScopeComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class TestBackOwner : OnBackPressedDispatcherOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
        override val lifecycle: Lifecycle
            get() = registry
        override val onBackPressedDispatcher: OnBackPressedDispatcher = OnBackPressedDispatcher()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(
        session: Any,
        fieldName: String,
        value: T,
    ) {
        val field = session.javaClass.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    @Test
    fun modalTransitionAudioControllerEnforcesOneShotOpenAndCloseAndRespectsGuards() {
        val captured = mutableListOf<UiInteractionSound>()
        val controller = ModalTransitionAudioController(
            performAudio = { captured += it },
            initialEnabled = true,
            initialCanDismiss = true,
        )

        controller.emitOpenOnce()
        controller.emitOpenOnce()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        assertTrue(controller.openCueEmitted)

        controller.canDismiss = false
        controller.emitCloseOnce()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        assertFalse(controller.closeCueEmitted)

        controller.canDismiss = true
        controller.emitCloseOnce()
        controller.emitCloseOnce()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertTrue(controller.closeCueEmitted)

        // Reset allows a fresh lifecycle.
        captured.clear()
        controller.reset()
        controller.emitOpenOnce()
        controller.canDismiss = false
        controller.emitCloseOnceUnconditionally()
        controller.emitCloseOnceUnconditionally()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Restoring initialOpenEmitted = true (e.g. after configuration change) suppresses duplicate open cue.
        captured.clear()
        val restored = ModalTransitionAudioController(
            performAudio = { captured += it },
            initialEnabled = true,
            initialOpenEmitted = true,
        )
        restored.emitOpenOnce()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Disabled controller stays silent for all cues.
        val disabled = ModalTransitionAudioController(
            performAudio = { captured += it },
            initialEnabled = false,
        )
        disabled.emitOpenOnce()
        disabled.emitCloseOnce()
        disabled.emitCloseOnceUnconditionally()
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun untitledThemedBottomSheetCloseButtonEmitsDrawerCloseOnceForEmbeddedAndNonEmbeddedPanels() {
        val captured = mutableListOf<UiInteractionSound>()
        var sheetOpen by mutableStateOf(false)
        var embeddedInSheet by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (sheetOpen) {
                        ThemedBottomSheet(
                            onDismissRequest = { sheetOpen = false },
                            paneTitleText = "Untitled Sheet Panel",
                            modifier = Modifier.testTag("test_untitled_sheet"),
                            delegateHeaderFocus = true,
                        ) {
                            ThemedToolPanel(
                                title = "Untitled Sheet Panel",
                                onClose = { sheetOpen = false },
                                embeddedInSheet = embeddedInSheet,
                            ) {
                                Text("Sheet body")
                            }
                        }
                    }
                }
            }
        }

        // Case 1: embeddedInSheet = true (SharedMediaSheet, ChatScreen voice controls)
        embeddedInSheet = true
        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("tool_panel_close").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // Case 2: embeddedInSheet = false (Root voice controls, ChatScreen group roster)
        captured.clear()
        embeddedInSheet = false
        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("tool_panel_close").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // Case 3: Programmatic removal does NOT emit DRAWER_CLOSE.
        captured.clear()
        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        sheetOpen = false
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun accessibleModalOverlayHostWithNestedToolPanelEmitsSingleDrawerCloseWithoutButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var overlayOpen by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (overlayOpen) {
                        AccessibleModalOverlayHost(
                            paneTitle = "Grid Splash Web",
                            onDismiss = { overlayOpen = false },
                            overlayTestTag = "test_grid_splash_overlay",
                            scrimTestTag = "test_grid_splash_scrim",
                        ) { headerFocusRequester, dismissOverlay ->
                            ThemedToolPanel(
                                title = "Grid Splash",
                                onClose = dismissOverlay,
                                headerFocusRequester = headerFocusRequester,
                            ) {
                                Text("Splash content")
                            }
                        }
                    }
                }
            }
        }

        // X button close emits only DRAWER_CLOSE (no BUTTON_TAP, no duplicate DRAWER_CLOSE).
        overlayOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertFalse(overlayOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // Scrim tap emits only DRAWER_CLOSE once.
        captured.clear()
        overlayOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("test_grid_splash_scrim").performTouchInput {
            click(Offset(4f, 4f))
        }
        composeRule.waitForIdle()
        assertFalse(overlayOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Escape key emits only DRAWER_CLOSE once.
        captured.clear()
        overlayOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("test_grid_splash_overlay").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertFalse(overlayOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @Test
    fun themedModalDialogAndThemedDialogPropagateScopeAndRespectCanDismiss() {
        val captured = mutableListOf<UiInteractionSound>()
        var showModalDialog by mutableStateOf(false)
        var showThemedDialog by mutableStateOf(false)
        var canDismiss by mutableStateOf(false)
        var blockedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showModalDialog) {
                        ThemedModalDialog(
                            onDismissRequest = { showModalDialog = false },
                            canDismiss = canDismiss,
                            onDismissBlocked = { blockedCount++ },
                        ) { dismiss ->
                            ThemedToolPanel(
                                title = "Modal Tool",
                                onClose = dismiss,
                            ) {
                                Text("Modal body")
                            }
                        }
                    }
                    if (showThemedDialog) {
                        ThemedDialog(
                            title = "Standard Dialog",
                            onDismissRequest = { showThemedDialog = false },
                            closeTestTag = "test_themed_dialog_close",
                        ) {
                            Text("Dialog body")
                        }
                    }
                }
            }
        }

        // ThemedModalDialog with canDismiss = false blocks DRAWER_CLOSE and suppresses BUTTON_TAP.
        showModalDialog = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertTrue(showModalDialog)
        assertEquals(1, blockedCount)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Enabling canDismiss emits DRAWER_CLOSE once with zero BUTTON_TAP.
        canDismiss = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()
        assertFalse(showModalDialog)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // ThemedDialog emits DRAWER_OPEN once and DRAWER_CLOSE once on close button tap.
        captured.clear()
        showThemedDialog = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        val _ = composeRule.onNodeWithContentDescription("Close Standard Dialog").performClick()
        composeRule.waitForIdle()
        assertFalse(showThemedDialog)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @Test
    fun systemDialogSheetHostEmitsSingleOpenAndCloseCuesAcrossAllSevenDockedPromptTypes() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val session = host.session
        val captured = mutableListOf<UiInteractionSound>()

        fun clearAllQueues() {
            setSessionFlow(session, "_notifications", emptyList<NotificationRecord>())
            setSessionFlow(session, "_offers", emptyList<PendingOffer>())
            setSessionFlow(session, "_scriptPermissions", emptyList<ScriptPermissionPrompt>())
            setSessionFlow(session, "_experiencePermissions", emptyList<ExperiencePermissionPrompt>())
            setSessionFlow(session, "_dialogs", emptyList<ScriptDialog>())
        }

        clearAllQueues()

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                        SystemDialogSheetHost(host = host)
                    }
                }
            }

            composeRule.waitForIdle()
            assertEquals(emptyList<UiInteractionSound>(), captured)

            val cases: List<Pair<String, () -> Unit>> = listOf(
                "RegionRestartAlert" to {
                    setSessionFlow(
                        session,
                        "_notifications",
                        listOf(
                            NotificationRecord(
                                id = UUID.randomUUID().toString(),
                                kind = NotificationKind.SIMULATOR_ALERT,
                                category = NotificationCategory.ALERTS,
                                title = "Region restart in 5 minutes",
                                body = "This region will restart for maintenance.",
                                timestampMs = 1_000L,
                                status = NotificationStatus.UNREAD,
                            ),
                        ),
                    )
                },
                "TeleportOffer" to {
                    setSessionFlow(
                        session,
                        "_offers",
                        listOf(
                            PendingOffer.Lure(
                                id = UUID.randomUUID(),
                                fromName = "Alex Resident",
                                text = "Join me at the sandbox!",
                            ),
                        ),
                    )
                },
                "InventoryOrSocialOffer" to {
                    setSessionFlow(
                        session,
                        "_offers",
                        listOf<PendingOffer>(
                            PendingOffer.InventoryOffer(
                                id = UUID.randomUUID(),
                                fromName = "Alex Resident",
                                text = "Gift Box",
                                fromId = UUID.randomUUID(),
                            ),
                        ),
                    )
                },
                "ScriptPermission" to {
                    setSessionFlow(
                        session,
                        "_scriptPermissions",
                        listOf(
                            ScriptPermissionPrompt(
                                taskId = UUID.randomUUID(),
                                itemId = UUID.randomUUID(),
                                objectName = "Dance HUD",
                                objectOwner = "Alex Resident",
                                questions = 0x0010,
                            ),
                        ),
                    )
                },
                "ExperiencePermission" to {
                    setSessionFlow(
                        session,
                        "_experiencePermissions",
                        listOf(
                            ExperiencePermissionPrompt(
                                experienceId = UUID.randomUUID(),
                                objectId = UUID.randomUUID(),
                                objectName = "Portal Gate",
                                experienceName = "Adventure World",
                            ),
                        ),
                    )
                },
                "SimulatorAlert" to {
                    setSessionFlow(
                        session,
                        "_notifications",
                        listOf(
                            NotificationRecord(
                                id = UUID.randomUUID().toString(),
                                kind = NotificationKind.SIMULATOR_ALERT,
                                category = NotificationCategory.ALERTS,
                                title = "Parcel Notice",
                                body = "Welcome to the parcel.",
                                timestampMs = 2_000L,
                                status = NotificationStatus.UNREAD,
                            ),
                        ),
                    )
                },
                "ScriptDialogPrompt" to {
                    setSessionFlow(
                        session,
                        "_dialogs",
                        listOf(
                            ScriptDialog(
                                objectId = UUID.randomUUID(),
                                objectName = "Jukebox",
                                ownerName = "Alex Resident",
                                message = "Pick a song",
                                channel = -42,
                                imageId = UUID(0, 0),
                                buttons = listOf("Play", "Stop"),
                            ),
                        ),
                    )
                },
            )

            for ((label, seedPrompt) in cases) {
                captured.clear()
                seedPrompt()
                composeRule.waitForIdle()
                assertEquals(
                    "Expected single DRAWER_OPEN on entry for $label",
                    listOf(UiInteractionSound.DRAWER_OPEN),
                    captured,
                )

                val _ = composeRule.onNodeWithTag("system_dialog_close")
                    .performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                assertEquals(
                    "Expected single DRAWER_OPEN + DRAWER_CLOSE without BUTTON_TAP for $label",
                    listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE),
                    captured,
                )
                assertEquals(
                    "Close button must not emit BUTTON_TAP for $label",
                    0,
                    captured.count { it == UiInteractionSound.BUTTON_TAP },
                )

                clearAllQueues()
                composeRule.waitForIdle()
            }
        } finally {
            clearAllQueues()
        }
    }

    @Test
    fun loginScreenStartupOverlaysEmitDrawerOpenAndDrawerCloseWithoutButtonTap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val owner = TestBackOwner()
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(
                    LocalOnBackPressedDispatcherOwner provides owner,
                    LocalUiAudioFeedback provides { captured += it },
                ) {
                    LoginScreen(host = host)
                }
            }
        }

        composeRule.waitForIdle()
        captured.clear()

        // Opening Settings overlay emits DRAWER_OPEN.
        val _ = composeRule.onNodeWithTag("login_settings_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("startup_settings_back").assertIsDisplayed()
        assertEquals(1, captured.count { it == UiInteractionSound.DRAWER_OPEN })
        assertEquals(0, captured.count { it == UiInteractionSound.DRAWER_CLOSE })

        // Dismissing via header Back button emits DRAWER_CLOSE once and zero BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("startup_settings_back").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // Re-opening Settings and dismissing via PredictiveBackContentHost emits DRAWER_CLOSE once and zero BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("login_settings_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("startup_settings_back").assertIsDisplayed()
        assertEquals(1, captured.count { it == UiInteractionSound.DRAWER_OPEN })

        captured.clear()
        composeRule.runOnUiThread {
            owner.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @Test
    fun worldScreenDockedSheetSurfaceDoesNotAutoEmitTransitionAudio() {
        val captured = mutableListOf<UiInteractionSound>()
        var showDocked by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showDocked) {
                        ThemedDockedSheetSurface(paneTitleText = "World Docked Tool") {
                            Text("Docked tool content")
                        }
                    }
                }
            }
        }

        showDocked = true
        composeRule.waitForIdle()
        showDocked = false
        composeRule.waitForIdle()
        assertEquals(
            "ThemedDockedSheetSurface must stay opt-in so WorldScreen does not double-fire drawer cues",
            emptyList<UiInteractionSound>(),
            captured,
        )
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalTestApi::class)
    @Test
    fun themedBottomSheetRoutesBlockedDismissalsWithoutLatchingCloseAudio() {
        val captured = mutableListOf<UiInteractionSound>()
        var sheetOpen by mutableStateOf(false)
        var canDismiss by mutableStateOf(false)
        var withBlockedHandler by mutableStateOf(true)
        var blockedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (sheetOpen) {
                        ThemedBottomSheet(
                            onDismissRequest = { sheetOpen = false },
                            paneTitleText = "Guarded Sheet",
                            canDismiss = canDismiss,
                            onDismissBlocked = if (withBlockedHandler) {
                                { blockedCount++ }
                            } else {
                                null
                            },
                            modifier = Modifier.testTag("test_guarded_sheet"),
                        ) {
                            Text(
                                text = "Guarded Sheet Body",
                                modifier = Modifier.testTag("test_guarded_sheet_body"),
                            )
                        }
                    }
                }
            }
        }

        // 1. Blocked dismissal with onDismissBlocked on Escape & Back emits zero DRAWER_CLOSE and stays unlatched.
        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("test_guarded_sheet_body").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertTrue(sheetOpen)
        assertEquals(1, blockedCount)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        composeRule.runOnUiThread {
            (ShadowDialog.getLatestDialog() as? ComponentDialog)?.onBackPressedDispatcher?.onBackPressed()
        }
        composeRule.waitForIdle()
        assertTrue(sheetOpen)
        assertEquals(2, blockedCount)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // 2. Subsequent clean dismissal still emits DRAWER_CLOSE exactly once.
        canDismiss = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_guarded_sheet_body").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // 3. Blocked dismissal without onDismissBlocked (e.g. busy/saving) stays silent and does not latch.
        captured.clear()
        blockedCount = 0
        canDismiss = false
        withBlockedHandler = false
        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("test_guarded_sheet_body").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertTrue(sheetOpen)
        assertEquals(0, blockedCount)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        canDismiss = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("test_guarded_sheet_body").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun themedBottomSheetHeaderCloseRespectsCanDismissAndInvokesOnDismissBlocked() {
        val captured = mutableListOf<UiInteractionSound>()
        var sheetOpen by mutableStateOf(false)
        var canDismiss by mutableStateOf(false)
        var blockedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (sheetOpen) {
                        ThemedBottomSheet(
                            onDismissRequest = { sheetOpen = false },
                            title = "Guarded Header Sheet",
                            onClose = { sheetOpen = false },
                            closeTestTag = "guarded_header_sheet_close",
                            canDismiss = canDismiss,
                            onDismissBlocked = { blockedCount++ },
                            paneTitleText = "Guarded Header Sheet",
                        ) {
                            Text("Guarded Header Sheet Body")
                        }
                    }
                }
            }
        }

        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Clicking header close when canDismiss = false blocks dismissal, emits zero DRAWER_CLOSE/BUTTON_TAP, and invokes onDismissBlocked.
        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(sheetOpen)
        assertEquals(1, blockedCount)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Once canDismiss becomes true, clicking header close emits DRAWER_CLOSE once with zero BUTTON_TAP.
        canDismiss = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(1, blockedCount)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @Test
    fun poserPublishDialogSuppressesCloseAudioDuringUploadWithoutLatching() {
        val captured = mutableListOf<UiInteractionSound>()
        var dialogOpen by mutableStateOf(false)
        val uploadDeferred = CompletableDeferred<UploadedAssetResult>()
        val fakeActions = object : PoserPublishActions {
            override fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim = CompiledPoseAnim(
                animBytes = byteArrayOf(1, 2, 3, 4),
                keyframeAnim = KeyframeAnim(
                    version = 1,
                    subVersion = 0,
                    basePriority = options.priority,
                    duration = 1.0f,
                    emoteName = "",
                    loopInPoint = 0f,
                    loopOutPoint = 1.0f,
                    loop = options.loop,
                    easeInDuration = options.easeInSec,
                    easeOutDuration = options.easeOutSec,
                    handPose = options.handPose,
                    joints = emptyList(),
                ),
                jointCount = 1,
                priority = options.priority,
                loop = options.loop,
                durationSec = 1.0f,
            )

            override suspend fun requestAnimationUploadQuote(
                name: String,
                description: String,
            ): AssetUploadQuote = AssetUploadQuote(
                assetType = "animation",
                inventoryType = "animation",
                assetTypeCode = 20,
                invTypeCode = 19,
                folderId = UUID.randomUUID(),
                name = name,
                description = description,
                nextOwnerMask = 0,
                uploaderUrl = "https://example.invalid/upload",
                uploadPrice = 10,
            )

            override suspend fun uploadAnimationAsset(
                name: String,
                animBytes: ByteArray,
                description: String,
                quote: AssetUploadQuote,
            ): UploadedAssetResult = uploadDeferred.await()

            override fun finishPublish(
                assetId: UUID,
                playInWorld: Boolean,
            ) = Unit
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (dialogOpen) {
                        PoserPublishDialog(
                            initialName = "Test Pose",
                            actions = fakeActions,
                            onDismiss = { dialogOpen = false },
                            onPublished = { _, _, _ -> dialogOpen = false },
                        )
                    }
                }
            }
        }

        dialogOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Advance to ConfirmFee then Uploading.
        val _ = composeRule.onNodeWithTag("poser_publish_request_quote_button").performClick()
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        try {
            val _ = composeRule.onNodeWithTag("poser_publish_confirm_upload_button").performClick()
            repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
            captured.clear()

            // Attempting to dismiss via header close button or Back during Uploading emits zero DRAWER_CLOSE.
            val _ = composeRule.onNodeWithTag("tool_panel_close")
                .performSemanticsAction(SemanticsActions.OnClick)
            repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
            assertTrue(dialogOpen)
            assertEquals(0, captured.count { it == UiInteractionSound.DRAWER_CLOSE })

            composeRule.runOnUiThread {
                (ShadowDialog.getLatestDialog() as? ComponentDialog)?.onBackPressedDispatcher?.onBackPressed()
            }
            repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
            assertTrue(dialogOpen)
            assertEquals(0, captured.count { it == UiInteractionSound.DRAWER_CLOSE })

            // Upload exits Uploading step back to Configure so canDismiss becomes true again.
            val _ = uploadDeferred.completeExceptionally(IllegalStateException("Upload failed"))
            repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        captured.clear()

        // Subsequent valid dismissal emits DRAWER_CLOSE once with zero BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(dialogOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun wornHudPanelInThemedBottomSheetEmitsSingleDrawerOpenAndCloseWithoutButtonTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var sheetOpen by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (sheetOpen) {
                        ThemedBottomSheet(
                            onDismissRequest = { sheetOpen = false },
                            paneTitleText = "Worn HUDs",
                            playTransitionSound = true,
                            delegateHeaderFocus = true,
                            modifier = Modifier.testTag("test_worn_hud_sheet"),
                        ) {
                            WornHudPanel(
                                wornHuds = emptyList(),
                                visibleHudIds = emptyList(),
                                detachedHuds = emptyList(),
                                viewportHeightPx = 800,
                                hudScaleFor = { 1f },
                                canReattach = { false },
                                hasSharedMedia = { false },
                                statusMessage = null,
                                statusIsError = false,
                                onShowAll = {},
                                onHideAll = {},
                                onOpenScaleAndPadding = {},
                                onToggleHudVisibility = {},
                                onOpenHudMedia = {},
                                onAdjustHud = {},
                                onDetachHud = {},
                                onReattachHud = {},
                                onClose = { sheetOpen = false },
                            )
                        }
                    }
                }
            }
        }

        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // Programmatic removal stays silent.
        captured.clear()
        sheetOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        sheetOpen = false
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
    }

    @Test
    fun splitCockpitExpandAndCollapseEmitSymmetricDrawerOpenAndCloseCues() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()
        var expanded by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (!expanded) {
                        RootDestinationBody(
                            host = app.host,
                            currentDestination = NavDestination.WORLD,
                            isZen = false,
                            canSplit = true,
                            splitMode = SplitCockpitMode.WIDE_HORIZONTAL,
                            splitCockpitEnabled = false,
                            mountWorldViewport = false,
                            returnDestination = null,
                            toggleZen = {},
                            onExpandSplitCockpit = { expanded = true },
                            onSelectDestination = {},
                            onReturnToDestination = {},
                            worldViewport = { _, _, _, _ -> },
                        )
                    } else {
                        AdaptiveSplitCockpitPane(
                            host = app.host,
                            selected = SplitCockpitPane.CHAT,
                            onSelect = {},
                            onCollapse = { expanded = false },
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        captured.clear()

        // Expanding emits DRAWER_OPEN once with zero BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("split_cockpit_expand").performClick()
        composeRule.waitForIdle()
        assertTrue(expanded)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Collapsing emits DRAWER_CLOSE once with zero BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(expanded)
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
    }

    @Test
    fun visualLensHostEmitsSingleDrawerOpenAndDrawerCloseWithoutButtonTap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()
        var open by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (open) {
                        VisualLensHost(
                            host = app.host,
                            target = VisualLensSessionTarget.ViewportLens,
                            surfaceViewProvider = { null },
                            onDismiss = { open = false },
                        )
                    }
                }
            }
        }

        open = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(open)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @Test
    fun visualLensCropOverlayCancelEmitsDrawerCloseOnlyWhenDismissingSession() {
        val captured = mutableListOf<UiInteractionSound>()
        var open by mutableStateOf(false)
        var showingCrop by mutableStateOf(true)
        var hasScanResult by mutableStateOf(false)
        val snapshot = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImageBitmap()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (open) {
                        val transitionAudio = rememberModalTransitionAudioController(lifecycleKey = open)
                        ProvideModalTransitionAudioScope(transitionAudio) {
                            if (showingCrop) {
                                VisualLensCropOverlay(
                                    snapshotImage = snapshot,
                                    cropRect = NormalizedCropRect.DEFAULT,
                                    onCropChange = {},
                                    onConfirmScan = {},
                                    onRecapture = {},
                                    onCancel = {
                                        if (hasScanResult) {
                                            showingCrop = false
                                        } else {
                                            transitionAudio.emitCloseOnce()
                                            open = false
                                        }
                                    },
                                    playCancelInteractionSound = hasScanResult,
                                )
                            } else {
                                Text("Returned to sheet", modifier = Modifier.testTag("returned_to_sheet"))
                            }
                        }
                    }
                }
            }
        }

        // Case 1: Initial crop overlay (no scanResult yet) dismisses session with single DRAWER_CLOSE and zero BUTTON_TAP.
        hasScanResult = false
        showingCrop = true
        open = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("visual_lens_crop_cancel").performClick()
        composeRule.waitForIdle()
        assertFalse(open)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // Case 2: Re-cropping after a scan exists returns to sheet without emitting DRAWER_CLOSE.
        captured.clear()
        hasScanResult = true
        showingCrop = true
        open = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("visual_lens_crop_cancel").performClick()
        composeRule.waitForIdle()
        assertTrue(open)
        assertFalse(showingCrop)
        assertEquals(0, captured.count { it == UiInteractionSound.DRAWER_CLOSE })
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun worldModalToolSheetToolsMenuSuppressesHeaderButtonTapWhileParentOwnsDrawerAudio() {
        val captured = mutableListOf<UiInteractionSound>()
        var toolsOpen by mutableStateOf(false)
        var prevToolsOpen by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    val performUiAudio = rememberUiAudioPerformer()
                    LaunchedEffect(toolsOpen) {
                        if (toolsOpen != prevToolsOpen) {
                            if (toolsOpen) {
                                performUiAudio(UiInteractionSound.DRAWER_OPEN)
                            } else {
                                performUiAudio(UiInteractionSound.DRAWER_CLOSE)
                            }
                        }
                        prevToolsOpen = toolsOpen
                    }
                    if (toolsOpen) {
                        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        val focusRequester = remember { FocusRequester() }
                        WorldModalToolSheet(
                            onDismissRequest = { toolsOpen = false },
                            isToolsMenu = true,
                            paneTitleText = "World Tools",
                            sheetState = sheetState,
                            accentColor = Color.Cyan,
                            closeTestTag = "world_tools_close_button",
                            playTransitionSound = false,
                            headerFocusRequester = focusRequester,
                        ) {
                            Text("Tools menu body")
                        }
                    }
                }
            }
        }

        toolsOpen = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(toolsOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun titledThemedBottomSheetPreservesDefaultPlayHeaderCloseSoundBehavior() {
        val captured = mutableListOf<UiInteractionSound>()
        var sheetOpen by mutableStateOf(false)
        var playTransitionSound by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (sheetOpen) {
                        ThemedBottomSheet(
                            onDismissRequest = { sheetOpen = false },
                            title = "Default Header Sheet",
                            playTransitionSound = playTransitionSound,
                        ) {
                            Text("Sheet body")
                        }
                    }
                }
            }
        }

        // Default with playTransitionSound = true: DRAWER_OPEN + DRAWER_CLOSE, zero BUTTON_TAP.
        playTransitionSound = true
        sheetOpen = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)

        // Default with playTransitionSound = false: playHeaderCloseSound defaults to true (BUTTON_TAP).
        captured.clear()
        playTransitionSound = false
        sheetOpen = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("tool_panel_close")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(sheetOpen)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Test
    fun rootDestinationBodySelectionAndReturnEmitTabSwitchOnlyWhenDestinationChanges() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val captured = mutableListOf<UiInteractionSound>()
        var destination by mutableStateOf(NavDestination.WORLD)
        var splitPaneTab by mutableStateOf(SplitCockpitPane.CHAT)
        var returnDestination by mutableStateOf<NavDestination?>(null)
        var triggerFocusChat: (() -> Unit)? = null
        var triggerReturn: ((NavDestination) -> Unit)? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    val performUiAudio = rememberUiAudioPerformer()
                    val handleSelectDestination: (NavDestination) -> Unit = { tapped ->
                        val resolved = resolveShellDestinationSelection(
                            tapped = tapped,
                            currentDestination = destination,
                            currentSplitPane = splitPaneTab,
                            isSplitCockpitOpen = false,
                        )
                        if (resolved.destination != destination || resolved.splitPaneTab != splitPaneTab) {
                            performUiAudio(UiInteractionSound.TAB_SWITCH)
                        }
                        destination = resolved.destination
                        splitPaneTab = resolved.splitPaneTab
                    }
                    val onReturn: (NavDestination) -> Unit = { target ->
                        handleSelectDestination(target)
                        returnDestination = null
                    }
                    triggerReturn = onReturn
                    RootDestinationBody(
                        host = app.host,
                        currentDestination = destination,
                        isZen = false,
                        canSplit = false,
                        splitMode = SplitCockpitMode.NONE,
                        splitCockpitEnabled = false,
                        mountWorldViewport = true,
                        returnDestination = returnDestination,
                        toggleZen = {},
                        onExpandSplitCockpit = {},
                        onSelectDestination = handleSelectDestination,
                        onReturnToDestination = onReturn,
                        worldViewport = { _, _, _, focusChat ->
                            triggerFocusChat = focusChat
                        },
                    )
                }
            }
        }

        composeRule.waitForIdle()
        captured.clear()

        // Selecting a different destination (WORLD -> CHAT) emits TAB_SWITCH once.
        composeRule.runOnUiThread { triggerFocusChat?.invoke() }
        composeRule.waitForIdle()
        assertEquals(NavDestination.CHAT, destination)
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Selecting the same destination (CHAT -> CHAT) stays silent.
        captured.clear()
        composeRule.runOnUiThread { triggerFocusChat?.invoke() }
        composeRule.waitForIdle()
        assertEquals(NavDestination.CHAT, destination)
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Returning to a different destination (CHAT -> WORLD) emits TAB_SWITCH once and clears returnDestination.
        returnDestination = NavDestination.WORLD
        composeRule.waitForIdle()
        captured.clear()
        composeRule.runOnUiThread { triggerReturn?.invoke(NavDestination.WORLD) }
        composeRule.waitForIdle()
        assertEquals(NavDestination.WORLD, destination)
        assertEquals(null, returnDestination)
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Returning to the already-active destination (WORLD -> WORLD) stays silent.
        captured.clear()
        composeRule.runOnUiThread { triggerReturn?.invoke(NavDestination.WORLD) }
        composeRule.waitForIdle()
        assertEquals(NavDestination.WORLD, destination)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }
}
