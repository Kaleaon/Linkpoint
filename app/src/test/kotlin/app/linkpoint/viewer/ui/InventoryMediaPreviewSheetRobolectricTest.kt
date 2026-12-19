package app.linkpoint.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.LocalUiAudioFeedback
import app.linkpoint.viewer.ui.components.UiInteractionSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class InventoryMediaPreviewSheetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun soundPreviewSheetShowsDurationStatusControlsAnd48dpTouchTargets() {
        var localClicks = 0
        var worldClicks = 0
        var stopClicks = 0
        var moreClicks = 0

        composeRule.setContent {
            MaterialTheme {
                InventoryMediaPreviewSheetContent(
                    title = "Wind Chimes Ambient",
                    subtitle = buildPreviewMetadataSubtitle(
                        typeLabel = "Sound",
                        permissionSummary = "Copy · Mod · Trans",
                        durationMs = 6_000L,
                    ),
                    kind = InventoryMediaPreviewKind.SOUND,
                    soundLoadState = SoundAssetLoadState.Ready(6_000L),
                    playbackNotice = PreviewPlaybackNotice.LOCAL_SOUND,
                    canPlayLocally = true,
                    canPlayInWorld = true,
                    onPlayLocally = { localClicks++ },
                    onPlayInWorld = { worldClicks++ },
                    onStop = { stopClicks++ },
                    onRetryLoad = {},
                    onAddToAo = null,
                    onMoreActions = { moreClicks++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_preview_title").assertTextContains("Wind Chimes Ambient")
        val _ = composeRule.onNodeWithTag("inventory_preview_subtitle").assertTextContains("0:06", substring = true)
        val _ = composeRule.onNodeWithTag("inventory_preview_status_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_preview_add_to_ao").assertDoesNotExist()

        val playLocal = composeRule.onNodeWithTag("inventory_preview_play_local")
        val _ = playLocal.assertHeightIsAtLeast(48.dp)
        val _ = playLocal.performClick()

        val playWorld = composeRule.onNodeWithTag("inventory_preview_play_world")
        val _ = playWorld.assertHeightIsAtLeast(48.dp)
        val _ = playWorld.performClick()

        val stopBtn = composeRule.onNodeWithTag("inventory_preview_stop")
        val _ = stopBtn.assertHeightIsAtLeast(48.dp)
        val _ = stopBtn.performClick()

        val moreRow = composeRule.onNodeWithTag("inventory_preview_more_actions")
        val _ = moreRow.assertHeightIsAtLeast(48.dp)
        val _ = moreRow.performClick()

        assertEquals(1, localClicks)
        assertEquals(1, worldClicks)
        assertEquals(1, stopClicks)
        assertEquals(1, moreClicks)
    }

    @Test
    fun soundPreviewSheetDisplaysLoadingAndRetryControlOnFailure() {
        var retries = 0
        var loadState by mutableStateOf<SoundAssetLoadState>(SoundAssetLoadState.Loading)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MaterialTheme {
                InventoryMediaPreviewSheetContent(
                    title = "Rainforest Canopy Loop",
                    subtitle = "Sound · Copy",
                    kind = InventoryMediaPreviewKind.SOUND,
                    soundLoadState = loadState,
                    playbackNotice = PreviewPlaybackNotice.NONE,
                    canPlayLocally = loadState is SoundAssetLoadState.Ready,
                    canPlayInWorld = true,
                    onPlayLocally = {},
                    onPlayInWorld = {},
                    onStop = {},
                    onRetryLoad = { retries++ },
                    onAddToAo = null,
                    onMoreActions = {},
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("inventory_preview_loading").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_preview_play_local").assertIsNotEnabled()

        composeRule.runOnUiThread {
            loadState = SoundAssetLoadState.Failed("HTTP 503")
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("inventory_preview_error").assertIsDisplayed()
        val retryBtn = composeRule.onNodeWithTag("inventory_preview_retry")
        val _ = retryBtn.assertIsDisplayed()
        val _ = retryBtn.assertHeightIsAtLeast(48.dp)
        val _ = retryBtn.performClick()
        assertEquals(1, retries)
    }

    @Test
    fun animationPreviewSheetPlaysLocallyAndCleansUpOnStopAndDismiss() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selfAvatarId = UUID.randomUUID()
        val animAssetId = UUID.randomUUID()
        val animItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Victory Dance",
            description = "",
            assetId = animAssetId,
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            flags = 0,
            ownerMask = 0x7FFF_FFFFL,
        )
        var showSheet by mutableStateOf(true)
        var aoAdded = false

        composeRule.setContent {
            MaterialTheme {
                if (showSheet) {
                    InventoryMediaPreviewSheet(
                        item = animItem,
                        inv = InventoryState(),
                        host = app.host,
                        onDismiss = { showSheet = false },
                        onOpenMoreActions = {},
                        onAddAnimationToAo = { aoAdded = true },
                        selfAvatarIdOverride = selfAvatarId,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val addToAo = composeRule.onNodeWithTag("inventory_preview_add_to_ao")
        val _ = addToAo.assertIsDisplayed()
        val _ = addToAo.assertHeightIsAtLeast(48.dp)

        // Tap Play Locally: sets local-only animation overlay in SceneStore without network traffic.
        val _ = composeRule.onNodeWithTag("inventory_preview_play_local").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(animAssetId, app.host.session.scene.localPreviewAnimation(selfAvatarId))

        // Tap Stop: clears local-only animation overlay.
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertNull(app.host.session.scene.localPreviewAnimation(selfAvatarId))

        // Play locally again and then dismiss the sheet: DisposableEffect clears the overlay.
        val _ = composeRule.onNodeWithTag("inventory_preview_play_local").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(animAssetId, app.host.session.scene.localPreviewAnimation(selfAvatarId))

        val _ = addToAo.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(aoAdded)
        assertNull(app.host.session.scene.localPreviewAnimation(selfAvatarId))
    }

    @Test
    fun soundPreviewSuppressesButtonTapOnPlayAndActiveStopWhileSecondaryRowEmitsTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var playbackNotice by mutableStateOf(PreviewPlaybackNotice.LOCAL_SOUND)

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    InventoryMediaPreviewSheetContent(
                        title = "Ocean Surf Loop",
                        subtitle = "Sound · 0:08",
                        kind = InventoryMediaPreviewKind.SOUND,
                        soundLoadState = SoundAssetLoadState.Ready(8_000L),
                        playbackNotice = playbackNotice,
                        canPlayLocally = true,
                        canPlayInWorld = true,
                        onPlayLocally = {},
                        onPlayInWorld = {},
                        onStop = {},
                        onRetryLoad = {},
                        onAddToAo = null,
                        onMoreActions = {},
                    )
                }
            }
        }

        // Play locally, Play in world, and Stop while local sound preview is active emit zero BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("inventory_preview_play_local").performClick()
        val _ = composeRule.onNodeWithTag("inventory_preview_play_world").performClick()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Secondary action row emits BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("inventory_preview_more_actions").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Once local sound preview is idle, Stop emits BUTTON_TAP normally.
        captured.clear()
        composeRule.runOnUiThread {
            playbackNotice = PreviewPlaybackNotice.NONE
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)
    }

    @Test
    fun animationPreviewKeepsButtonTapOnPlayStopAddToAoAndMoreActions() {
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    InventoryMediaPreviewSheetContent(
                        title = "Salute",
                        subtitle = "Animation",
                        kind = InventoryMediaPreviewKind.ANIMATION,
                        soundLoadState = SoundAssetLoadState.Ready(0L),
                        playbackNotice = PreviewPlaybackNotice.LOCAL_ANIMATION,
                        canPlayLocally = true,
                        canPlayInWorld = true,
                        onPlayLocally = {},
                        onPlayInWorld = {},
                        onStop = {},
                        onRetryLoad = {},
                        onAddToAo = {},
                        onMoreActions = {},
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_preview_play_local").performClick()
        val _ = composeRule.onNodeWithTag("inventory_preview_play_world").performClick()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").performClick()
        val _ = composeRule.onNodeWithTag("inventory_preview_add_to_ao").performClick()
        val _ = composeRule.onNodeWithTag("inventory_preview_more_actions").performClick()
        composeRule.waitForIdle()

        assertEquals(
            List(5) { UiInteractionSound.BUTTON_TAP },
            captured,
        )
    }
}
