package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class AreaSearchPanelBehaviorTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun formatAreaSearchCoordinatesRoundsAndHandlesNonFiniteValues() {
        assertEquals("(128, 65, 2500)", formatAreaSearchCoordinates(Vec3(128.4f, 64.6f, 2500.2f)))
        assertEquals("(0, 256, 4096)", formatAreaSearchCoordinates(Vec3(0.0f, 255.8f, 4096.0f)))
        assertEquals("(0, 0, 0)", formatAreaSearchCoordinates(Vec3(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)))
    }

    @Test
    fun resolveAreaSearchTeleportFailureReasonDistinguishesDisconnectedRlvaAndUnavailable() {
        assertEquals(
            AreaSearchTeleportFailure.DISCONNECTED,
            resolveAreaSearchTeleportFailureReason(isConnected = false, canTeleportLocation = true),
        )
        assertEquals(
            AreaSearchTeleportFailure.DISCONNECTED,
            resolveAreaSearchTeleportFailureReason(isConnected = false, canTeleportLocation = false),
        )
        assertEquals(
            AreaSearchTeleportFailure.RLVA_RESTRICTED,
            resolveAreaSearchTeleportFailureReason(isConnected = true, canTeleportLocation = false),
        )
        assertEquals(
            AreaSearchTeleportFailure.UNAVAILABLE,
            resolveAreaSearchTeleportFailureReason(isConnected = true, canTeleportLocation = true),
        )
    }

    @Test
    fun areaSearchPanelShowsSkyboxCoordinatesRangeFiltersAndTeleportActions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val selfId = session.selfId
        val otherAvatarId = UUID(9L, 99L)

        session.scene.putForTest(
            SimObject(
                localId = 101L,
                fullId = UUID(9L, 101L),
                pcode = PCode.PRIM,
                position = Vec3(130.4f, 128.6f, 30.2f),
                text = "Ground Bench",
            ),
        )
        session.scene.putForTest(
            SimObject(
                localId = 102L,
                fullId = UUID(9L, 102L),
                pcode = PCode.PRIM,
                position = Vec3(128.0f, 128.0f, 400.0f),
                text = "Midair Platform",
            ),
        )
        session.scene.putForTest(
            SimObject(
                localId = 103L,
                fullId = UUID(9L, 103L),
                pcode = PCode.PRIM,
                position = Vec3(64.2f, 192.7f, 2500.4f),
                text = "High Skybox",
            ),
        )
        session.scene.putForTest(
            SimObject(
                localId = 104L,
                fullId = otherAvatarId,
                pcode = PCode.AVATAR,
                position = Vec3(135.0f, 130.0f, 30.0f),
                text = "Other Resident",
            ),
        )
        if (selfId != null) {
            session.scene.putForTest(
                SimObject(
                    localId = 105L,
                    fullId = selfId,
                    pcode = PCode.AVATAR,
                    position = Vec3(128.0f, 128.0f, 30.0f),
                    text = "Local Resident",
                ),
            )
        }

        composeRule.setContent {
            AreaSearchPanel(host = app.host)
        }
        val expectedTotal = if (selfId != null) 5 else 4
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedTotal matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }

        // Ground bench shows rounded (x, y, z) coordinates and Teleport chip >= 48.dp
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_101"))
        val _ = composeRule.onNodeWithText("(130, 129, 30)", substring = true).assertExists()
        val _ = composeRule.onNodeWithTag("area_search_teleport_101").assertExists().assertHeightIsAtLeast(48.dp)

        // Other avatar has Teleport chip
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_104"))
        val _ = composeRule.onNodeWithTag("area_search_teleport_104").assertExists()

        // Local avatar omits Teleport chip
        if (selfId != null) {
            val _ = composeRule.onNodeWithTag("area_search_results_list")
                .performScrollToNode(hasTestTag("area_search_row_105"))
            composeRule.onNodeWithTag("area_search_teleport_105").assertDoesNotExist()
        }

        // High Skybox at 2500 m is present in default Region range with rounded coordinates
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_103"))
        val _ = composeRule.onNodeWithText("(64, 193, 2500)", substring = true).assertExists()

        // Filter to 256 m: excludes Midair Platform (370 m) and High Skybox (2471 m)
        val expectedWithin256 = if (selfId != null) 3 else 2
        val chip256 = composeRule.onNodeWithTag(AreaSearchRange.RANGE_256M.testTag)
        val _ = chip256.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedWithin256 matches within 256 m", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("area_search_row_102").assertDoesNotExist()
        composeRule.onNodeWithTag("area_search_row_103").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("area_search_row_101").assertExists()

        // Filter to 512 m: includes Midair Platform, excludes High Skybox
        val expectedWithin512 = if (selfId != null) 4 else 3
        val chip512 = composeRule.onNodeWithTag(AreaSearchRange.RANGE_512M.testTag)
        val _ = chip512.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedWithin512 matches within 512 m", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_102"))
        composeRule.onNodeWithTag("area_search_row_103").assertDoesNotExist()

        // Restore Region range: skybox returns
        val chipRegion = composeRule.onNodeWithTag(AreaSearchRange.REGION.testTag)
        val _ = chipRegion.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedTotal matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_103"))

        // Tapping Teleport while disconnected shows polite status feedback
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_101"))
        val _ = composeRule.onNodeWithTag("area_search_teleport_101").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_teleport_status").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Connect to a region before teleporting").assertIsDisplayed()
    }

    @Test
    fun inlineObjectInspectorExposesTeleportButtonWithMinimumTouchTargetAndStatusFeedback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        session.scene.putForTest(
            SimObject(
                localId = 201L,
                fullId = UUID(10L, 201L),
                pcode = PCode.PRIM,
                position = Vec3(80f, 160f, 1200f),
                text = "Sky Observatory",
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_OBJECTS, "inspect")

        composeRule.setContent {
            AreaSearchPanel(host = app.host)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("Inspect Nearest").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithText("Inspect Nearest").performClick()
        composeRule.waitForIdle()

        val teleportBtn = composeRule.onNodeWithTag("area_search_inspect_teleport")
        val _ = teleportBtn.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("area_search_teleport_status").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Connect to a region before teleporting").assertIsDisplayed()
    }
}
