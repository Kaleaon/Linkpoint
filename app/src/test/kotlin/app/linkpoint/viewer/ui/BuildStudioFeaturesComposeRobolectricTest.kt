package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.SimObject
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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

    @Test
    @Config(qualifiers = "w480dp-h1400dp")
    fun numericFieldRowsRenderHorizontallyWhenWide() {
        setEditableFeaturesTab(containerWidth = 420.dp)

        assertHorizontalRow(
            listOf(
                "features_flexible_force_x",
                "features_flexible_force_y",
                "features_flexible_force_z",
            ),
            minGap = 4.dp,
        )
        assertHorizontalRow(
            listOf(
                "features_physics_density",
                "features_physics_friction",
            ),
            minGap = 6.dp,
        )
        assertHorizontalRow(
            listOf(
                "features_physics_restitution",
                "features_physics_gravity",
            ),
            minGap = 6.dp,
        )
    }

    @Test
    @Config(qualifiers = "w480dp-h1400dp")
    fun numericFieldRowsSplitAtIntermediateWidthBetween320And360Dp() {
        setEditableFeaturesTab(containerWidth = 370.dp)

        assertVerticalColumn(
            listOf(
                "features_flexible_force_x",
                "features_flexible_force_y",
                "features_flexible_force_z",
            ),
        )
        assertHorizontalRow(
            listOf(
                "features_physics_density",
                "features_physics_friction",
            ),
            minGap = 6.dp,
        )
        assertHorizontalRow(
            listOf(
                "features_physics_restitution",
                "features_physics_gravity",
            ),
            minGap = 6.dp,
        )
    }

    @Test
    @Config(qualifiers = "w480dp-h1400dp")
    fun numericFieldRowsStackVerticallyWhenNarrow() {
        setEditableFeaturesTab(containerWidth = 300.dp)

        assertVerticalColumn(
            listOf(
                "features_flexible_force_x",
                "features_flexible_force_y",
                "features_flexible_force_z",
            ),
        )
        assertVerticalColumn(
            listOf(
                "features_physics_density",
                "features_physics_friction",
            ),
        )
        assertVerticalColumn(
            listOf(
                "features_physics_restitution",
                "features_physics_gravity",
            ),
        )
    }

    @Test
    @Config(qualifiers = "w480dp-h1400dp")
    fun numericFieldRowsAcceptDecimalUpdatesAndDisplayValidationErrors() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val invalidNumberMsg = app.getString(R.string.world_build_studio_features_invalid_number)
        setEditableFeaturesTab(containerWidth = 420.dp)

        val updates = listOf(
            "features_flexible_force_x" to "1.25",
            "features_flexible_force_y" to "-2.5",
            "features_flexible_force_z" to "3.75",
            "features_physics_density" to "950.5",
            "features_physics_friction" to "0.45",
            "features_physics_restitution" to "0.35",
            "features_physics_gravity" to "1.15",
        )
        for ((tag, value) in updates) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo()
            node.performTextReplacement(value)
            val _ = node.assertTextContains(value)
        }

        val flexibleTags = listOf(
            "features_flexible_force_x",
            "features_flexible_force_y",
            "features_flexible_force_z",
        )
        val flexX = composeRule.onNodeWithTag("features_flexible_force_x")
        val _ = flexX.performScrollTo()
        flexX.performTextReplacement("bad")
        val flexApply = composeRule.onNodeWithTag("features_flexible_apply")
        val _ = flexApply.performScrollTo()
        val _ = flexApply.performClick()
        composeRule.waitForIdle()

        val hasInvalidError = SemanticsMatcher.expectValue(SemanticsProperties.Error, invalidNumberMsg)
        val hasNoError = SemanticsMatcher.keyNotDefined(SemanticsProperties.Error)
        for (tag in flexibleTags) {
            val _ = composeRule.onNodeWithTag(tag).assert(hasInvalidError)
        }

        val _ = flexX.performScrollTo()
        flexX.performTextReplacement("0.5")
        composeRule.waitForIdle()
        for (tag in flexibleTags) {
            val _ = composeRule.onNodeWithTag(tag).assert(hasNoError)
        }

        val physicsTags = listOf(
            "features_physics_density",
            "features_physics_friction",
            "features_physics_restitution",
            "features_physics_gravity",
        )
        val densityNode = composeRule.onNodeWithTag("features_physics_density")
        val _ = densityNode.performScrollTo()
        densityNode.performTextReplacement("bad")
        val physicsApply = composeRule.onNodeWithTag("features_physics_apply")
        val _ = physicsApply.performScrollTo()
        val _ = physicsApply.performClick()
        composeRule.waitForIdle()

        for (tag in physicsTags) {
            val _ = composeRule.onNodeWithTag(tag).assert(hasInvalidError)
        }

        val _ = densityNode.performScrollTo()
        densityNode.performTextReplacement("1000")
        composeRule.waitForIdle()
        for (tag in physicsTags) {
            val _ = composeRule.onNodeWithTag(tag).assert(hasNoError)
        }
    }

    private fun setEditableFeaturesTab(containerWidth: Dp) {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(
            localId = 77L,
            fullId = objId,
            hasFlexible = true,
            flexible = FlexibleParams(),
        )
        val modifiableInfo = ObjectInspectInfo(
            objectId = objId,
            ownerId = UUID.randomUUID(),
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY,
            everyoneMask = ObjectPermissionsLogic.PERM_MODIFY,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(
                    modifier = Modifier
                        .width(containerWidth)
                        .verticalScroll(rememberScrollState()),
                ) {
                    BuildStudioFeaturesTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = modifiableInfo,
                        inventoryState = InventoryState(),
                        capabilities = emptyMap(),
                        isConnected = true,
                        disconnectedMsg = "Disconnected",
                        onOpenAssetPicker = { _, _, _ -> },
                        onStatus = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertHorizontalRow(tags: List<String>, minGap: Dp) {
        val bounds = tags.map { tag ->
            composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        }
        val firstTop = bounds.first().top
        for (i in 1 until bounds.size) {
            val prev = bounds[i - 1]
            val curr = bounds[i]
            val topDiff = if (curr.top >= firstTop) curr.top - firstTop else firstTop - curr.top
            assertTrue(
                "Expected ${tags[i]} to align horizontally with ${tags.first()} (topDiff=$topDiff)",
                topDiff <= 2.dp,
            )
            assertTrue(
                "Expected ${tags[i]} left (${curr.left}) >= ${tags[i - 1]} right (${prev.right}) + $minGap",
                curr.left - prev.right >= minGap,
            )
        }
    }

    private fun assertVerticalColumn(tags: List<String>) {
        val bounds = tags.map { tag ->
            composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        }
        for (i in 1 until bounds.size) {
            val prev = bounds[i - 1]
            val curr = bounds[i]
            assertTrue(
                "Expected ${tags[i]} top (${curr.top}) to be below ${tags[i - 1]} bottom (${prev.bottom})",
                curr.top >= prev.bottom,
            )
        }
    }
}
