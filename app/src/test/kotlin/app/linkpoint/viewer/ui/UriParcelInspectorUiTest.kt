package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ParcelDirectoryInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.UriParcelInspectorState
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests for [UriParcelInspectorDialog], verifying Show on Map,
 * regionHandle teleport fallback, disabled states, and >= 48dp touch targets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class UriParcelInspectorUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleParcel(
        simName: String = "Sandbox",
        globalX: Float = 256_000f + 40f,
        globalY: Float = 256_000f + 50f,
        globalZ: Float = 25f,
    ): ParcelDirectoryInfo = ParcelDirectoryInfo(
        parcelId = UUID.fromString("99999999-8888-7777-6666-555555555555"),
        ownerId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
        name = "Test Plaza",
        description = "Community sandbox parcel",
        actualArea = 4096,
        billableArea = 4096,
        flags = 0,
        globalX = globalX,
        globalY = globalY,
        globalZ = globalZ,
        simName = simName,
        snapshotId = Messages.NULL_UUID,
        dwell = 12f,
        salePrice = 0,
        auctionId = 0,
    )

    @Test
    fun showOnMapDismissesDialogAndOpensMapTabWithParcelCoordinates() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.consumePendingMapDestination()
        host.pendingTeleportPrompt.value = null
        host.parcelInspectorState.value = UriParcelInspectorState.Loaded(sampleParcel())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                UriParcelInspectorDialog(host)
            }
        }

        val _ =
            composeRule
                .onNodeWithTag("uri_parcel_inspector_show_on_map")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        composeRule.waitForIdle()

        assertNull(host.parcelInspectorState.value)
        assertNull(host.pendingTeleportPrompt.value)
        assertEquals(SlurlDestination("Sandbox", 40, 50, 25), host.pendingMapDestination.value)
        assertEquals("MAP", host.activeAppTab.value)
    }

    @Test
    fun blankSimNameWithRegionHandleDisablesShowOnMapAndShowsTeleportFallback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.consumePendingMapDestination()
        host.pendingTeleportPrompt.value = null
        val parcel = sampleParcel(simName = "", globalX = 256_040f, globalY = 256_050f, globalZ = 25f)
        host.parcelInspectorState.value = UriParcelInspectorState.Loaded(parcel)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                UriParcelInspectorDialog(host)
            }
        }

        val _ =
            composeRule
                .onNodeWithTag("uri_parcel_inspector_show_on_map")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsNotEnabled()
                .assertHeightIsAtLeast(48.dp)

        val _ =
            composeRule
                .onNodeWithTag("uri_parcel_inspector_teleport")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        composeRule.waitForIdle()

        assertNull(host.parcelInspectorState.value)
        assertNull(host.pendingTeleportPrompt.value)
        assertNull(host.pendingMapDestination.value)
    }

    @Test
    fun blankSimNameWithoutRegionHandleDisablesShowOnMapAndHidesTeleport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.parcelInspectorState.value =
            UriParcelInspectorState.Loaded(
                sampleParcel(simName = "", globalX = 0f, globalY = 0f, globalZ = 25f),
            )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                UriParcelInspectorDialog(host)
            }
        }

        val _ =
            composeRule
                .onNodeWithTag("uri_parcel_inspector_show_on_map")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsNotEnabled()
        composeRule.onNodeWithTag("uri_parcel_inspector_teleport").assertDoesNotExist()
    }
}
