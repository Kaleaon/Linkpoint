package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.RegionRestartState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class RegionRestartEvacuationComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleRestartRecord(id: String = "alert:restart:1"): NotificationRecord = NotificationRecord(
        id = id,
        category = NotificationCategory.ALERTS,
        kind = NotificationKind.SIMULATOR_ALERT,
        title = "Simulator Alert",
        body = "This region will restart for rolling maintenance. Teleport to a safe region before the timer reaches zero.",
        timestampMs = 1_000_000L,
        status = NotificationStatus.UNREAD,
        sessionBound = true,
    )

    @Test
    fun restartSheetTicksCountdownSelectsLandmarkAndInvokesTeleportToLandmark() {
        val nowMs = AtomicLong(1_000_000L)
        val bayCityAssetId = UUID.randomUUID()
        val ahernAssetId = UUID.randomUUID()
        val favItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Bay City Harbor",
            description = "",
            assetId = bayCityAssetId,
            invType = 3,
            assetType = 3,
        )
        val otherItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Ahern Courtyard",
            description = "",
            assetId = ahernAssetId,
            invType = 3,
            assetType = 3,
        )
        val landmarks = buildRestartLandmarkOptions(
            favorites = listOf(favItem),
            allLandmarks = listOf(favItem, otherItem),
            inventory = InventoryState(),
            fallbackName = "Landmark",
        )
        assertEquals(2, landmarks.size)
        assertTrue(landmarks[0].isFavorite)

        val restartState = RegionRestartState(
            regionName = "Caledon Oxbridge",
            restartAtMs = 1_000_000L + 272_000L, // 04:32
            rawMessage = "This region will restart for rolling maintenance.",
            notificationId = "alert:restart:1",
            updatedAtMs = 1_000_000L,
        )

        var teleportedLandmark: RegionRestartLandmarkOption? = null
        var teleportHomeClicked = false
        var stayClicked = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                RegionRestartEvacuationSheet(
                    record = sampleRestartRecord(),
                    restartState = restartState,
                    landmarks = landmarks,
                    onTeleportToLandmark = { teleportedLandmark = it },
                    onTeleportHome = { teleportHomeClicked = true },
                    onStay = { stayClicked = true },
                    onDismiss = {},
                    nowMsProvider = { nowMs.get() },
                )
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("region_restart_headline").assertTextContains("Caledon Oxbridge is restarting")
        val _ = composeRule.onNodeWithTag("region_restart_countdown").assertTextContains("04:32")

        // Advance 1 second on Compose's test clock and verify live countdown tick
        nowMs.addAndGet(1_000L)
        composeRule.mainClock.advanceTimeBy(1_050L)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("region_restart_countdown").assertTextContains("04:31")

        // Advance another second
        nowMs.addAndGet(1_000L)
        composeRule.mainClock.advanceTimeBy(1_050L)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("region_restart_countdown").assertTextContains("04:30")

        // Verify 48dp minimum touch targets on controls
        val _ = composeRule.onNodeWithTag("region_restart_landmark_selector").performScrollTo().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("region_restart_teleport_landmark").performScrollTo().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("region_restart_teleport_home").performScrollTo().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("region_restart_stay").performScrollTo().assertHeightIsAtLeast(48.dp)

        // Open landmark selector, pick second landmark, and tap Teleport to Landmark
        val selectorNode = composeRule.onNodeWithTag("region_restart_landmark_selector")
        val _ = selectorNode
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = selectorNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        val _ = composeRule.onNodeWithTag("region_restart_landmark_option_$ahernAssetId").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = selectorNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        val _ = composeRule.onNodeWithTag("region_restart_teleport_landmark").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(ahernAssetId, teleportedLandmark?.assetId)
        assertEquals("Ahern Courtyard", teleportedLandmark?.name)

        val _ = composeRule.onNodeWithTag("region_restart_teleport_home").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("region_restart_stay").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(teleportHomeClicked)
        assertTrue(stayClicked)
    }

    @Test
    fun restartSheetKeepsTeleportHomeStayAndDismissFunctionalWithoutLandmarks() {
        var teleportHomeCount = 0
        var stayCount = 0
        var dismissCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                RegionRestartEvacuationSheet(
                    record = sampleRestartRecord(),
                    restartState = RegionRestartState(
                        regionName = "Da Boom",
                        restartAtMs = null,
                        rawMessage = "Da Boom is shutting down for maintenance.",
                        notificationId = "alert:restart:1",
                        updatedAtMs = 1_000_000L,
                    ),
                    landmarks = emptyList(),
                    onTeleportToLandmark = {},
                    onTeleportHome = { teleportHomeCount++ },
                    onStay = { stayCount++ },
                    onDismiss = { dismissCount++ },
                )
            }
        }

        composeRule.onNodeWithTag("region_restart_landmark_selector").assertDoesNotExist()
        composeRule.onNodeWithTag("region_restart_teleport_landmark").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("region_restart_teleport_home")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("region_restart_stay")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("region_restart_dismiss")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, teleportHomeCount)
        assertEquals(1, stayCount)
        assertEquals(1, dismissCount)
    }

    @Test
    fun notificationCenterRestartCardDisplaysLiveCountdownAndLandmarkEvacuation() {
        val nowMs = AtomicLong(5_000_000L)
        val landmarkAssetId = UUID.randomUUID()
        val landmarks = listOf(
            RegionRestartLandmarkOption(
                itemId = UUID.randomUUID(),
                assetId = landmarkAssetId,
                name = "Bay City Harbor",
                isFavorite = true,
            ),
        )
        var selectedForTeleport: RegionRestartLandmarkOption? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                NotificationRegionRestartEvacuationSection(
                    item = sampleRestartRecord("alert:notif:1"),
                    restartState = RegionRestartState(
                        regionName = "Caledon Oxbridge",
                        restartAtMs = 5_000_000L + 90_000L, // 01:30
                        rawMessage = "Region will restart in 90 seconds.",
                        notificationId = "alert:notif:1",
                        updatedAtMs = 5_000_000L,
                    ),
                    landmarks = landmarks,
                    isConnected = true,
                    onTeleportToLandmark = { selectedForTeleport = it },
                    onTeleportHome = {},
                    onStay = {},
                    onDismiss = {},
                    nowMsProvider = { nowMs.get() },
                )
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("notif_region_restart_countdown").assertTextContains("01:30")
        nowMs.addAndGet(1_000L)
        composeRule.mainClock.advanceTimeBy(1_050L)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("notif_region_restart_countdown").assertTextContains("01:29")

        val _ = composeRule.onNodeWithTag("notif_region_restart_landmark_selector").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("notif_region_restart_teleport_landmark")
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(landmarkAssetId, selectedForTeleport?.assetId)
    }
}
