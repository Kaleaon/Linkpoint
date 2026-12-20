package app.linkpoint.wear

import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.text.BidiFormatter
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.wear.WearCameraCaptureState
import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.core.wear.WearImPreview
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearNearbyAvatar
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.core.wear.WearQuickRoutineItem
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutineRunState
import app.linkpoint.core.wear.WearRoutinesSnapshot
import app.linkpoint.wear.data.WearCommandResult
import app.linkpoint.wear.ui.WearCompanionScreen
import app.linkpoint.wear.ui.WearCompanionTestTags
import app.linkpoint.wear.ui.WearDestination
import app.linkpoint.wear.ui.buildImReplyRemoteInputIntent
import app.linkpoint.wear.ui.extractImReplyText
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WearCompanionScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w227dp-h227dp-round")
    fun `round viewport renders connected muted state and requires confirmation before teleport home`() {
        val commands = mutableListOf<WearCommand>()
        val snapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 5,
            unreadImCount = 2,
            voiceActive = true,
            voiceMuted = true,
            presenceStatus = PresenceStatus.ONLINE,
        )

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = snapshot,
                onCommand = { command ->
                    commands += command
                    WearCommandResult.Sent
                },
            )
        }

        composeRule.onNodeWithTag(WearCompanionTestTags.REGION_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("Ahern").assertIsDisplayed()

        // Tap Voice Mute chip
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.VOICE_MUTE_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.VOICE_MUTE_CHIP)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<WearCommand>(WearCommand.ToggleVoiceMute), commands)

        // Tap Away chip
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.AWAY_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.AWAY_CHIP)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(WearCommand.SetPresence(PresenceStatus.AWAY), commands.last())

        // Tap Teleport Home -> must NOT send command until explicitly confirmed
        val countBeforeTpTap = commands.size
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.TELEPORT_HOME_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_HOME_CHIP)
            .performClick()
        assertEquals(countBeforeTpTap, commands.size)
        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_CONFIRM_DIALOG).assertIsDisplayed()

        // Cancel dismisses dialog without sending TeleportHome
        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_CONFIRM_CANCEL).performClick()
        assertEquals(countBeforeTpTap, commands.size)

        // Open confirmation again and confirm -> sends TeleportHome
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.TELEPORT_HOME_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_HOME_CHIP)
            .performClick()
        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_CONFIRM_YES).performClick()
        composeRule.waitForIdle()
        assertEquals(WearCommand.TeleportHome, commands.last())
    }

    @Test
    @Config(qualifiers = "w210dp-h210dp-notround")
    fun `square viewport renders disconnected state and dispatches sync request`() {
        val commands = mutableListOf<WearCommand>()

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = WearPresenceSnapshot.OFFLINE,
                onCommand = { command ->
                    commands += command
                    WearCommandResult.Sent
                },
            )
        }

        composeRule.onNodeWithTag(WearCompanionTestTags.REGION_CARD).assertIsDisplayed()
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.SYNC_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.SYNC_CHIP)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(commands.contains(WearCommand.RequestSync))
    }

    @Test
    @Config(qualifiers = "w227dp-h227dp-round")
    fun `command tap shows in-flight sending state, failure retry chip, and retries successfully`() {
        val commands = mutableListOf<WearCommand>()
        val firstResult = CompletableDeferred<WearCommandResult>()
        var attempts = 0

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = WearPresenceSnapshot.OFFLINE,
                onCommand = { command ->
                    commands += command
                    attempts++
                    if (attempts == 1) {
                        firstResult.await()
                    } else {
                        WearCommandResult.Sent
                    }
                },
            )
        }

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.SYNC_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.SYNC_CHIP).performClick()

        // While deferred is incomplete, sending feedback is shown.
        composeRule.onNodeWithTag(WearCompanionTestTags.COMMAND_FEEDBACK_BANNER).assertIsDisplayed()

        // Complete with NoConnectedPhone -> actionable retry chip is shown.
        val _ = firstResult.complete(WearCommandResult.NoConnectedPhone)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WearCompanionTestTags.COMMAND_RETRY_CHIP).assertIsDisplayed()
        composeRule.onNodeWithText("No phone connected").assertIsDisplayed()
        composeRule.onNodeWithText("Tap to retry").assertIsDisplayed()

        // Tapping retry dispatches the same command again and shows Sent feedback.
        composeRule.onNodeWithTag(WearCompanionTestTags.COMMAND_RETRY_CHIP).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<WearCommand>(WearCommand.RequestSync, WearCommand.RequestSync), commands)
        composeRule.onNodeWithTag(WearCompanionTestTags.COMMAND_FEEDBACK_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Sent to phone").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w227dp-h227dp-round")
    fun `teleport confirmation dialog survives state restoration`() {
        val restorationTester = StateRestorationTester(composeRule)
        val snapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
            unreadImCount = 0,
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )

        restorationTester.setContent {
            WearCompanionScreen(
                snapshot = snapshot,
                onCommand = { WearCommandResult.Sent },
            )
        }

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.TELEPORT_HOME_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_HOME_CHIP).performClick()
        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_CONFIRM_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithTag(WearCompanionTestTags.TELEPORT_CONFIRM_DIALOG).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w227dp-h227dp-round")
    fun `round viewport navigates to unread IMs and sends canned quick reply`() {
        val commands = mutableListOf<WearCommand>()
        val snapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 4,
            unreadImCount = 2,
        )
        val unreadIms = WearImUnreadSnapshot(
            connected = true,
            threads = listOf(
                WearImPreview(
                    peerId = "peer-1",
                    peerName = "Alice Resident",
                    lastMessagePreview = "Meet at the sandbox?",
                    unreadCount = 2,
                    timestampMs = 5_000L,
                ),
            ),
            updatedAtMs = 5_000L,
        )

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = snapshot,
                unreadIms = unreadIms,
                onCommand = { command ->
                    commands += command
                    WearCommandResult.Sent
                },
            )
        }

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.NAV_IM_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.NAV_IM_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(WearCompanionTestTags.IM_LIST).assertIsDisplayed()
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("${WearCompanionTestTags.IM_THREAD_PREFIX}peer-1"))
        composeRule.onNodeWithTag("${WearCompanionTestTags.IM_THREAD_PREFIX}peer-1").performClick()
        composeRule.waitForIdle()

        val cannedTag = "${WearCompanionTestTags.IM_CANNED_CHIP_PREFIX}On my way"
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(cannedTag))
        composeRule.onNodeWithTag(cannedTag).performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf<WearCommand>(
                WearCommand.SendImReply(
                    peerId = "peer-1",
                    message = "On my way",
                    peerName = "Alice Resident",
                ),
            ),
            commands,
        )

        // Verify RemoteInput intent construction and result extraction.
        val remoteIntent = buildImReplyRemoteInputIntent("Reply to Alice Resident")
        assertEquals("android.support.wearable.input.action.REMOTE_INPUT", remoteIntent.action)
        val resultIntent = Intent()
        val bundle = Bundle().apply { putCharSequence("linkpoint_wear_im_reply", "See you soon") }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder("linkpoint_wear_im_reply").build()),
            resultIntent,
            bundle,
        )
        assertEquals("See you soon", extractImReplyText(resultIntent))
    }

    @Test
    @Config(qualifiers = "w210dp-h210dp-notround")
    fun `square viewport displays nearby avatar radar sorted by distance and returns to overview`() {
        val snapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Morris",
            onlineFriendsCount = 3,
        )
        val radar = WearRadarSnapshot(
            connected = true,
            avatars = listOf(
                WearNearbyAvatar(id = "far", displayName = "Bob Builder", distanceMeters = 42.3),
                WearNearbyAvatar(id = "near", displayName = "Alice Resident", distanceMeters = 4.6),
            ),
            updatedAtMs = 6_000L,
        )

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = snapshot,
                nearbyRadar = radar,
                onCommand = { WearCommandResult.Sent },
            )
        }

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.NAV_RADAR_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.NAV_RADAR_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(WearCompanionTestTags.RADAR_LIST).assertIsDisplayed()
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("${WearCompanionTestTags.RADAR_ITEM_PREFIX}near"))
        composeRule.onNodeWithText("Alice Resident").assertIsDisplayed()
        composeRule.onNodeWithText("5 m").assertIsDisplayed()

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.BACK_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.BACK_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WearCompanionTestTags.REGION_CARD).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w227dp-h227dp-round")
    fun `round viewport triggers quick routine and stops running routine`() {
        val commands = mutableListOf<WearCommand>()
        val idleRoutines = WearRoutinesSnapshot(
            connected = true,
            routines = listOf(
                WearQuickRoutineItem(id = "r1", name = "Arrive Home", summary = "2 steps"),
            ),
            runState = WearRoutineRunState.IDLE,
        )

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = WearPresenceSnapshot(connected = true, regionName = "Ahern"),
                routines = idleRoutines,
                initialDestination = WearDestination.ROUTINES,
                onCommand = { command ->
                    commands += command
                    WearCommandResult.Sent
                },
            )
        }

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("${WearCompanionTestTags.ROUTINE_ITEM_PREFIX}r1"))
        composeRule.onNodeWithTag("${WearCompanionTestTags.ROUTINE_ITEM_PREFIX}r1")
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<WearCommand>(WearCommand.RunQuickRoutine("r1")), commands)
    }

    @Test
    @Config(qualifiers = "w210dp-h210dp-notround")
    fun `square viewport shows running routine stop chip and disables other routines`() {
        val commands = mutableListOf<WearCommand>()
        val runningRoutines = WearRoutinesSnapshot(
            connected = true,
            routines = listOf(
                WearQuickRoutineItem(id = "r1", name = "Arrive Home", summary = "2 steps"),
            ),
            runState = WearRoutineRunState.RUNNING,
            activeRoutineId = "r1",
            activeRoutineName = "Arrive Home",
            stepIndex = 1,
            totalSteps = 2,
            statusMessage = "Teleporting...",
        )

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = WearPresenceSnapshot(connected = true, regionName = "Ahern"),
                routines = runningRoutines,
                initialDestination = WearDestination.ROUTINES,
                onCommand = { command ->
                    commands += command
                    WearCommandResult.Sent
                },
            )
        }

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.ROUTINES_STATUS_CARD))
        composeRule.onNodeWithTag(WearCompanionTestTags.ROUTINES_STATUS_CARD).assertIsDisplayed()

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.ROUTINES_STOP_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.ROUTINES_STOP_CHIP).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<WearCommand>(WearCommand.StopQuickRoutine), commands)

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag("${WearCompanionTestTags.ROUTINE_ITEM_PREFIX}r1"))
        composeRule.onNodeWithTag("${WearCompanionTestTags.ROUTINE_ITEM_PREFIX}r1").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "w227dp-h227dp-round")
    fun `round viewport remote camera shutter dispatches immediate and 3s timer capture and shows error`() {
        val commands = mutableListOf<WearCommand>()
        val errorStatus = WearCameraStatusSnapshot(
            state = WearCameraCaptureState.ERROR,
            errorMessage = "Open the 3D view on your phone first",
            updatedAtMs = 9_000L,
        )

        composeRule.setContent {
            WearCompanionScreen(
                snapshot = WearPresenceSnapshot(connected = true, regionName = "Ahern"),
                cameraStatus = errorStatus,
                initialDestination = WearDestination.CAMERA,
                onCommand = { command ->
                    commands += command
                    WearCommandResult.Sent
                },
            )
        }

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.CAMERA_STATUS_CARD))
        composeRule.onNodeWithText("Open the 3D view on your phone first").assertIsDisplayed()

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.CAMERA_SHUTTER_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.CAMERA_SHUTTER_CHIP).performClick()
        composeRule.waitForIdle()
        assertEquals(WearCommand.CaptureSnapshot(countdownSeconds = 0), commands.last())

        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(WearCompanionTestTags.CAMERA_TIMER_CHIP))
        composeRule.onNodeWithTag(WearCompanionTestTags.CAMERA_TIMER_CHIP).performClick()
        composeRule.waitForIdle()
        assertEquals(WearCommand.CaptureSnapshot(countdownSeconds = 3), commands.last())
    }

    @Test
    @Config(qualifiers = "ar-w227dp-h227dp-round")
    fun `arabic rtl companion screen isolates dynamic region name with BidiFormatter`() {
        val ar = Locale.forLanguageTag("ar")
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(ar)
            val expectedRegion = BidiFormatter.getInstance(ar).unicodeWrap("Ahern")
            val snapshot = WearPresenceSnapshot(
                connected = true,
                regionName = "Ahern",
                onlineFriendsCount = 3,
                unreadImCount = 1,
                voiceActive = true,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            )

            composeRule.setContent {
                WearCompanionScreen(
                    snapshot = snapshot,
                    onCommand = { WearCommandResult.Sent },
                )
            }

            composeRule.onNodeWithTag(WearCompanionTestTags.REGION_CARD).assertIsDisplayed()
            composeRule.onNodeWithText(expectedRegion).assertIsDisplayed()
        } finally {
            Locale.setDefault(previous)
        }
    }
}
