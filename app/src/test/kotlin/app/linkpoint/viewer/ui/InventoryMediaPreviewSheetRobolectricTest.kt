package app.linkpoint.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.InventorySoundPreviewController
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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
                    canStop = true,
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
                    canStop = false,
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
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()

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
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()

        // Tap Play Locally: sets local-only animation overlay in SceneStore without network traffic.
        val _ = composeRule.onNodeWithTag("inventory_preview_play_local").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(animAssetId, app.host.session.scene.localPreviewAnimation(selfAvatarId))
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsEnabled()

        // Tap Stop: clears local-only animation overlay and disables Stop again.
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertNull(app.host.session.scene.localPreviewAnimation(selfAvatarId))
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()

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
                        canStop = playbackNotice == PreviewPlaybackNotice.LOCAL_SOUND,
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
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Secondary action row emits BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("inventory_preview_more_actions").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Once local sound preview is idle, Stop is disabled and emits no BUTTON_TAP.
        captured.clear()
        composeRule.runOnUiThread {
            playbackNotice = PreviewPlaybackNotice.NONE
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()
        assertEquals(emptyList<UiInteractionSound>(), captured)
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
                        canStop = true,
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

    @Test
    fun soundPreviewDisplaysInlineWarningForEveryFailureNoticeAndDisablesStop() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val cases = listOf(
            InventorySoundPreviewController.PlayResult.MUTED to R.string.inventory_preview_status_sound_muted,
            InventorySoundPreviewController.PlayResult.VOICE_OR_CALL_ACTIVE to R.string.inventory_preview_status_voice_or_call_active,
            InventorySoundPreviewController.PlayResult.SYSTEM_POLICY_BLOCKED to R.string.inventory_preview_status_system_policy_blocked,
            InventorySoundPreviewController.PlayResult.AUDIO_FOCUS_DENIED to R.string.inventory_preview_status_audio_focus_denied,
            InventorySoundPreviewController.PlayResult.ASSET_UNAVAILABLE to R.string.inventory_preview_status_asset_unavailable,
            InventorySoundPreviewController.PlayResult.APP_BACKGROUNDED to R.string.inventory_preview_status_playback_failed,
            InventorySoundPreviewController.PlayResult.PLAYBACK_FAILED to R.string.inventory_preview_status_playback_failed,
        )
        assertEquals(PreviewPlaybackNotice.NONE, InventorySoundPreviewController.PlayResult.STARTED.toPlaybackNotice())

        var notice by mutableStateOf(PreviewPlaybackNotice.NONE)
        composeRule.setContent {
            MaterialTheme {
                InventoryMediaPreviewSheetContent(
                    title = "Temple Bell",
                    subtitle = "Sound · 0:04",
                    kind = InventoryMediaPreviewKind.SOUND,
                    soundLoadState = SoundAssetLoadState.Ready(4_000L),
                    playbackNotice = notice,
                    canPlayLocally = true,
                    canPlayInWorld = true,
                    canStop = notice == PreviewPlaybackNotice.LOCAL_SOUND,
                    onPlayLocally = {},
                    onPlayInWorld = {},
                    onStop = {},
                    onRetryLoad = {},
                    onAddToAo = null,
                    onMoreActions = {},
                )
            }
        }

        for ((result, expectedStringRes) in cases) {
            composeRule.runOnUiThread {
                notice = result.toPlaybackNotice()
            }
            composeRule.waitForIdle()
            val expectedText = app.getString(expectedStringRes)
            val _ = composeRule.onNodeWithTag("inventory_preview_status_pill").assertIsDisplayed()
            val _ = composeRule.onNodeWithText(expectedText).assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()
        }
    }

    @Test
    fun soundPreviewStopDisabledAfterWorldSoundAndEnabledOnlyWhenLocalSoundActive() {
        var notice by mutableStateOf(PreviewPlaybackNotice.NONE)
        var canStop by mutableStateOf(false)

        composeRule.setContent {
            MaterialTheme {
                InventoryMediaPreviewSheetContent(
                    title = "Thunder Clap",
                    subtitle = "Sound · 0:03",
                    kind = InventoryMediaPreviewKind.SOUND,
                    soundLoadState = SoundAssetLoadState.Ready(3_000L),
                    playbackNotice = notice,
                    canPlayLocally = true,
                    canPlayInWorld = true,
                    canStop = canStop,
                    onPlayLocally = {},
                    onPlayInWorld = {},
                    onStop = {},
                    onRetryLoad = {},
                    onAddToAo = null,
                    onMoreActions = {},
                )
            }
        }

        // Idle -> Stop disabled
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()

        // World sound triggered -> status pill shown, Stop remains disabled (one-shot packet)
        composeRule.runOnUiThread {
            notice = PreviewPlaybackNotice.WORLD_SOUND
            canStop = false
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_preview_status_pill").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()

        // Local sound active -> Stop enabled
        composeRule.runOnUiThread {
            notice = PreviewPlaybackNotice.LOCAL_SOUND
            canStop = true
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsEnabled()

        // Local sound completed -> status pill gone and Stop disabled
        composeRule.runOnUiThread {
            notice = PreviewPlaybackNotice.NONE
            canStop = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_preview_status_pill").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()
    }

    @Test
    fun soundPreviewKeepsActionButtonVerticalPositionStableAcrossAllStatusTransitions() {
        var loadState by mutableStateOf<SoundAssetLoadState>(SoundAssetLoadState.Loading)
        var notice by mutableStateOf(PreviewPlaybackNotice.NONE)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MaterialTheme {
                InventoryMediaPreviewSheetContent(
                    title = "Harbor Foghorn",
                    subtitle = "Sound · 0:05",
                    kind = InventoryMediaPreviewKind.SOUND,
                    soundLoadState = loadState,
                    playbackNotice = notice,
                    canPlayLocally = loadState is SoundAssetLoadState.Ready,
                    canPlayInWorld = true,
                    canStop = notice == PreviewPlaybackNotice.LOCAL_SOUND,
                    onPlayLocally = {},
                    onPlayInWorld = {},
                    onStop = {},
                    onRetryLoad = {},
                    onAddToAo = null,
                    onMoreActions = {},
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        val initialLocalTop = composeRule.onNodeWithTag("inventory_preview_play_local").getUnclippedBoundsInRoot().top
        val initialWorldTop = composeRule.onNodeWithTag("inventory_preview_play_world").getUnclippedBoundsInRoot().top
        val initialStopTop = composeRule.onNodeWithTag("inventory_preview_stop").getUnclippedBoundsInRoot().top

        val transitions: List<Pair<SoundAssetLoadState, PreviewPlaybackNotice>> = listOf(
            SoundAssetLoadState.Ready(5_000L) to PreviewPlaybackNotice.NONE,
            SoundAssetLoadState.Failed("HTTP 503") to PreviewPlaybackNotice.NONE,
            SoundAssetLoadState.Ready(5_000L) to PreviewPlaybackNotice.LOCAL_SOUND,
            SoundAssetLoadState.Ready(5_000L) to PreviewPlaybackNotice.PLAYBACK_FAILED,
            SoundAssetLoadState.Ready(5_000L) to PreviewPlaybackNotice.WORLD_SOUND,
            SoundAssetLoadState.Ready(5_000L) to PreviewPlaybackNotice.NONE,
        )

        for ((nextLoadState, nextNotice) in transitions) {
            composeRule.runOnUiThread {
                loadState = nextLoadState
                notice = nextNotice
            }
            composeRule.mainClock.advanceTimeByFrame()

            assertEquals(
                "Play Locally Y shifted for ($nextLoadState, $nextNotice)",
                initialLocalTop,
                composeRule.onNodeWithTag("inventory_preview_play_local").getUnclippedBoundsInRoot().top,
            )
            assertEquals(
                "Play in World Y shifted for ($nextLoadState, $nextNotice)",
                initialWorldTop,
                composeRule.onNodeWithTag("inventory_preview_play_world").getUnclippedBoundsInRoot().top,
            )
            assertEquals(
                "Stop Y shifted for ($nextLoadState, $nextNotice)",
                initialStopTop,
                composeRule.onNodeWithTag("inventory_preview_stop").getUnclippedBoundsInRoot().top,
            )
        }
    }

    @Test
    fun worldSoundNoticeDurationClampsBoundsAndUsesFallbackWhenZero() {
        assertEquals(WORLD_SOUND_NOTICE_FALLBACK_MS, worldSoundNoticeDurationMs(0L))
        assertEquals(WORLD_SOUND_NOTICE_FALLBACK_MS, worldSoundNoticeDurationMs(-100L))
        assertEquals(WORLD_SOUND_NOTICE_MIN_MS, worldSoundNoticeDurationMs(300L))
        assertEquals(4_200L, worldSoundNoticeDurationMs(4_200L))
        assertEquals(WORLD_SOUND_NOTICE_MAX_MS, worldSoundNoticeDurationMs(25_000L))
    }

    @Test
    fun worldSoundNoticeAutoClearsAfterDurationAndResetsTimerOnRapidRetap() {
        val soundId = UUID.randomUUID()
        var notice by mutableStateOf(PreviewPlaybackNotice.NONE)
        var triggerNonce by mutableIntStateOf(0)

        composeRule.setContent {
            MaterialTheme {
                WorldSoundNoticeAutoClearEffect(
                    kind = InventoryMediaPreviewKind.SOUND,
                    assetId = soundId,
                    triggerNonce = triggerNonce,
                    durationMs = 2_000L,
                    onExpire = {
                        if (notice == PreviewPlaybackNotice.WORLD_SOUND) {
                            notice = PreviewPlaybackNotice.NONE
                        }
                    },
                )
                InventoryMediaPreviewSheetContent(
                    title = "Bell",
                    subtitle = "Sound · 0:02",
                    kind = InventoryMediaPreviewKind.SOUND,
                    soundLoadState = SoundAssetLoadState.Ready(2_000L),
                    playbackNotice = notice,
                    canPlayLocally = true,
                    canPlayInWorld = true,
                    canStop = false,
                    onPlayLocally = {},
                    onPlayInWorld = {
                        notice = PreviewPlaybackNotice.WORLD_SOUND
                        triggerNonce++
                    },
                    onStop = {},
                    onRetryLoad = {},
                    onAddToAo = null,
                    onMoreActions = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_preview_status_pill").assertDoesNotExist()
        composeRule.mainClock.autoAdvance = false

        // First tap on Play in World shows WORLD_SOUND notice while Stop stays disabled.
        val _ = composeRule.onNodeWithTag("inventory_preview_play_world").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_preview_status_pill").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_preview_stop").assertIsNotEnabled()

        // Advance 1200ms (< 2000ms) and tap again: timer must reset for a full 2000ms.
        composeRule.mainClock.advanceTimeBy(1_200L)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_preview_status_pill").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_preview_play_world").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        // Advance 1200ms after second tap (2400ms+ since first tap, ~1200ms since second): still visible.
        composeRule.mainClock.advanceTimeBy(1_200L)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_preview_status_pill").assertIsDisplayed()

        // Advance remaining 900ms (> 2000ms since second tap): notice auto-clears.
        composeRule.mainClock.advanceTimeBy(900L)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_preview_status_pill").assertDoesNotExist()
    }
}
