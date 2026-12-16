package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.scene.SimObject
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
@Config(sdk = [35], application = TestLinkpointApp::class)
class BuildStudioFeaturesComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectingObjectShowsFeaturesTabAndSelectsViaSubViewRegistry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selected = SimObject(localId = 42L, fullId = UUID.randomUUID())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioSheet(
                    host = app.host,
                    selectedObject = selected,
                    onClose = {},
                )
            }
        }

        val featuresTab = composeRule.onNodeWithTag("build_tab_features")
        val _ = featuresTab.assertExists()
        val _ = featuresTab.performScrollTo()
        val _ = featuresTab.performClick()
        composeRule.waitForIdle()

        assertEquals("features", app.host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD))
        val _ = composeRule.onNodeWithTag("build_features_tab").assertExists()
        val _ = composeRule.onNodeWithTag("features_light_card").assertExists()
        val _ = composeRule.onNodeWithTag("features_projector_card").assertExists()
        val _ = composeRule.onNodeWithTag("features_flexible_card").assertExists()
        val _ = composeRule.onNodeWithTag("features_physics_card").assertExists()
    }

    @Test
    fun disconnectedFeaturesTabDisablesMutationsAndShowsUnknownPhysicsFallback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selected = SimObject(localId = 42L, fullId = UUID.randomUUID())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioFeaturesTab(
                    host = app.host,
                    selectedObject = selected,
                    inspectInfo = null,
                    inventoryState = InventoryState(),
                    capabilities = emptyMap(),
                    isConnected = false,
                    disconnectedMsg = "Disconnected",
                    onOpenAssetPicker = { _, _, _ -> },
                    onStatus = { _, _ -> },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("features_status_banner").assertExists()
        val _ = composeRule.onNodeWithTag("features_light_toggle").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_projector_pick").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_flexible_toggle").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_physics_apply").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_physics_current_shape")
            .assertTextContains(BuildStudioFeaturesLogic.UNKNOWN_VALUE, substring = true)
        val _ = composeRule.onNodeWithTag("features_physics_unavailable_note").assertExists()
    }

    @Test
    fun noModifyPermissionDisablesAllFeaturesMutationsEvenWhenConnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 55L, fullId = objId)
        val noModInfo = ObjectInspectInfo(
            objectId = objId,
            ownerId = UUID.randomUUID(),
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioFeaturesTab(
                    host = app.host,
                    selectedObject = selected,
                    inspectInfo = noModInfo,
                    inventoryState = InventoryState(),
                    capabilities = mapOf("GetObjectPhysicsData" to "https://sim.example.org/cap/physics"),
                    isConnected = true,
                    disconnectedMsg = "Disconnected",
                    onOpenAssetPicker = { _, _, _ -> },
                    onStatus = { _, _ -> },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("features_status_banner").assertExists()
        val _ = composeRule.onNodeWithTag("features_light_toggle").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_projector_pick").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_flexible_toggle").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_physics_shape_convex").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("features_physics_apply").assertIsNotEnabled()
    }
}
