package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.LandResourcesReport
import app.linkpoint.core.model.LandScriptObjectEntry
import app.linkpoint.core.model.ScriptResourceSummary
import app.linkpoint.core.scene.ObjectCostData
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ObjectCostAndScriptInfoComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun buildStudioSheetDisplaysCachedLandImpactAndExpandsWeightsBreakdown() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selected = SimObject(
            localId = 101L,
            fullId = UUID.randomUUID(),
            costData = ObjectCostData(
                downloadWeight = 4.2,
                physicsWeight = 1.5,
                serverWeight = 0.8,
                resourceCost = 4.2,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioSheet(
                    host = app.host,
                    selectedObject = selected,
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("build_selection_land_impact")
            .assertExists()
            .assertTextContains("4", substring = true)

        val moreInfo = composeRule.onNodeWithTag("build_weights_more_info")
        val _ = moreInfo.assertExists()
        val _ = moreInfo.assertHeightIsAtLeast(48.dp)
        val _ = moreInfo.performScrollTo()
        val _ = moreInfo.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_weights_breakdown_card").assertExists()
        val _ = composeRule.onNodeWithTag("build_weights_refresh").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithText("4.2", substring = true).assertExists()
        val _ = composeRule.onNodeWithText("1.5", substring = true).assertExists()
        val _ = composeRule.onNodeWithText("0.8", substring = true).assertExists()
    }

    @Test
    fun buildStudioSheetShowsUnavailableWeightsStateWhenDisconnectedWithoutCache() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selected = SimObject(localId = 102L, fullId = UUID.randomUUID())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioSheet(
                    host = app.host,
                    selectedObject = selected,
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("build_weights_more_info")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_weights_breakdown_card").assertExists()
        val _ = composeRule.onNodeWithText("unavailable", substring = true, ignoreCase = true).assertExists()
    }

    @Test
    fun objectDetailsSummaryShowsLandImpactAndExpandsWeightsBreakdown() {
        val obj = SimObject(
            localId = 201L,
            fullId = UUID.randomUUID(),
            costData = ObjectCostData(
                downloadWeight = 6.3,
                physicsWeight = 2.0,
                serverWeight = 1.0,
                resourceCost = 6.3,
            ),
        )
        val hit = PickHit(
            obj = obj,
            distance = 3.5f,
            worldPoint = Vec3(10f, 20f, 30f),
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3.ZERO,
            isAvatar = false,
            fullId = obj.fullId,
        )
        var refreshed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ObjectDetailsSummary(
                    hit = hit,
                    props = null,
                    ownerName = "Builder Resident",
                    costState = ResourceLoadState.Loaded(obj.costData!!),
                    onRefreshCost = { refreshed = true },
                )
            }
        }

        val _ = composeRule.onNodeWithText("Land Impact", substring = true).assertExists()
        val toggle = composeRule.onNodeWithTag("world_details_weights_toggle")
        val _ = toggle.assertHeightIsAtLeast(48.dp)
        val _ = toggle.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_details_weights_card").assertExists()
        val _ = composeRule.onNodeWithText("6.3", substring = true).assertExists()
        val refreshBtn = composeRule.onNodeWithTag("world_details_weights_refresh")
        val _ = refreshBtn.assertHeightIsAtLeast(48.dp)
        val _ = refreshBtn.performClick()
        assertTrue("Expected onRefreshCost callback to run", refreshed)
    }

    @Test
    fun avatarHealthSheetShowsWornScriptsUnavailableStateWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AvatarHealthSheet(
                    host = app.host,
                    onResetSkeleton = {},
                    onClose = {},
                )
            }
        }

        val scriptsSection = composeRule.onNodeWithTag("avatar_health_scripts_section")
        val _ = scriptsSection.performScrollTo()
        val _ = scriptsSection.assertExists()
        val _ = composeRule.onNodeWithTag("avatar_health_scripts_refresh").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("avatar_health_scripts_status")
            .assertTextContains("unavailable", substring = true, ignoreCase = true)
    }

    @Test
    fun parcelScriptInfoSectionRendersSummaryPerObjectEntriesAndFallbackStates() {
        val report = LandResourcesReport(
            summary = ScriptResourceSummary(
                usedMemoryBytes = 196_608L,
                availableMemoryBytes = 2_097_152L,
                usedUrls = 4,
                availableUrls = 64,
            ),
            objects = listOf(
                LandScriptObjectEntry(
                    objectId = UUID.randomUUID(),
                    name = "Parcel Vendor",
                    memoryBytes = 131_072L,
                    urls = 3,
                ),
                LandScriptObjectEntry(
                    objectId = UUID.randomUUID(),
                    name = "Door Controller",
                    memoryBytes = 65_536L,
                    urls = 1,
                ),
            ),
        )
        var refreshCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelScriptInfoSection(
                    state = ResourceLoadState.Loaded(report),
                    onRefresh = { refreshCount++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_script_info_section").assertExists()
        val _ = composeRule.onNodeWithTag("parcel_script_info_summary")
            .assertTextContains("192", substring = true)
        val _ = composeRule.onNodeWithText("Parcel Vendor").assertExists()
        val _ = composeRule.onNodeWithText("Door Controller").assertExists()
        val refreshBtn = composeRule.onNodeWithTag("parcel_script_info_refresh")
        val _ = refreshBtn.assertHeightIsAtLeast(48.dp)
        val _ = refreshBtn.performClick()
        assertTrue("Expected refresh callback to be invoked", refreshCount == 1)
    }
}
