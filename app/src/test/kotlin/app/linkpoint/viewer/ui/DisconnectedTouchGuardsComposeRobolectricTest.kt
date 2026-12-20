package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class DisconnectedTouchGuardsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun testObject(localId: Long): SimObject = SimObject(
        localId = localId,
        fullId = UUID.randomUUID(),
        pcode = PCode.PRIM,
        position = Vec3(128f, 128f, 25f),
    )

    private fun testPickHit(obj: SimObject): PickHit = PickHit(
        obj = obj,
        distance = 2.0f,
        worldPoint = obj.position,
        localPoint = Vec3.ZERO,
        faceIndex = 0,
        uv = Vec3(0.5f, 0.5f, 0f),
        isAvatar = false,
        fullId = obj.fullId,
    )

    @Test
    fun objectDetailsDialogTouchReportsReconnectingWithoutCrashingWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        val obj = testObject(501L)
        app.host.session.scene.putForTest(obj)
        val hit = testPickHit(obj)
        val expectedMsg = app.getString(R.string.shell_reconnecting_action_unavailable)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ObjectDetailsDialog(
                    host = app.host,
                    hit = hit,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("object_dialog_touch").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(expectedMsg).assertExists()
    }

    @Test
    fun objectDetailsDialogSitReportsReconnectingInsteadOfRlvaErrorWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        val obj = testObject(505L)
        app.host.session.scene.putForTest(obj)
        val hit = testPickHit(obj)
        val expectedMsg = app.getString(R.string.shell_reconnecting_action_unavailable)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ObjectDetailsDialog(
                    host = app.host,
                    hit = hit,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("object_dialog_sit").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(expectedMsg).assertExists()
        composeRule.onNodeWithText("Sit blocked by RLVa").assertDoesNotExist()
    }

    @Test
    fun objectDetailsDialogSitDisablesAndExposesRlvaLockedStateWhenSitRestricted() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.rlvaEnabled.value = true
        app.host.session.setRlvaEnabled(true)
        val _ = app.host.session.rlva.processCommand(UUID.randomUUID(), "TestRelay", "@sit=n")
        val obj = testObject(506L)
        app.host.session.scene.putForTest(obj)
        val hit = testPickHit(obj)
        val expectedLockedState = app.getString(R.string.world_rlva_locked_state)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ObjectDetailsDialog(
                    host = app.host,
                    hit = hit,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("object_dialog_sit")
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedLockedState))
    }

    @Test
    fun areaSearchPanelRowTouchReportsReconnectingWithoutCrashingWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        val obj = testObject(502L)
        app.host.session.scene.putForTest(obj)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_OBJECTS, "nearby")
        val expectedMsg = app.getString(R.string.shell_reconnecting_action_unavailable)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AreaSearchPanel(host = app.host)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(expectedMsg).fetchSemanticsNodes().isEmpty() &&
                runCatching {
                    val _ = composeRule.onNodeWithTag("area_search_touch_502").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_touch_502").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(expectedMsg).assertIsDisplayed()
    }

    @Test
    fun areaSearchPanelInspectTouchReportsReconnectingWithoutCrashingWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        val obj = testObject(503L)
        app.host.session.scene.putForTest(obj)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_OBJECTS, "inspect")
        val expectedMsg = app.getString(R.string.shell_reconnecting_action_unavailable)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AreaSearchPanel(host = app.host)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("Inspect Nearest").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithText("Inspect Nearest").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("area_search_inspect_touch").performScrollTo()
        val _ = composeRule.onNodeWithTag("area_search_inspect_touch").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(expectedMsg).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun sharedMediaSheetTouchReportsReconnectingWithoutCrashingWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        val obj = testObject(504L)
        app.host.session.scene.putForTest(obj)
        val hit = testPickHit(obj)
        val expectedMsg = app.getString(R.string.shell_reconnecting_action_unavailable)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SharedMediaSheet(
                    host = app.host,
                    hit = hit,
                    initialFaceIndex = 0,
                    onFocusCamera = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("shared_media_action_touch")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("shared_media_status_banner").assertExists()
        val _ = composeRule.onNodeWithText(expectedMsg).assertExists()
    }
}
