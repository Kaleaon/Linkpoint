package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.parcel.BanLineMode
import app.linkpoint.core.parcel.ParcelOverlayFlags
import app.linkpoint.core.parcel.ParcelOverlayGrid
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.FrameRateCap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests verifying that `QuickPrefsDrawer` toggles Property Lines,
 * Land Owners, and Ban Lines modes immediately on `ViewerHost` and persists them to `Prefs`, and
 * that `WorldMinimapOverlay` renders the parcel overlay canvas when enabled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ParcelOverlayControlsComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quickPrefsDrawerTogglesParcelOverlaySettingsImmediately() {
        val application = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sp = application.getSharedPreferences("parcel_overlay_compose_test_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(application, prefs)
        assertFalse(host.showPropertyLines.value)
        assertFalse(host.showLandOwners.value)
        assertEquals(BanLineMode.HIDE, host.banLineMode.value)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                QuickPrefsDrawer(
                    host = host,
                    onClose = {},
                )
            }
        }

        composeRule.onNodeWithTag("quick_prefs_property_lines").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(host.showPropertyLines.value)
        assertTrue(host.prefs.showPropertyLines)
        assertTrue(host.renderDebugFilter.value.showPropertyLines)

        composeRule.onNodeWithTag("quick_prefs_land_owners").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(host.showLandOwners.value)
        assertTrue(host.prefs.showLandOwners)
        assertTrue(host.renderDebugFilter.value.showLandOwners)

        composeRule.onNodeWithTag("quick_prefs_ban_line_mode_proximity").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(BanLineMode.ON_PROXIMITY, host.banLineMode.value)
        assertEquals(BanLineMode.ON_PROXIMITY, host.prefs.banLineMode)
        assertEquals(BanLineMode.ON_PROXIMITY, host.renderDebugFilter.value.banLineMode)

        composeRule.onNodeWithTag("quick_prefs_ban_line_mode_collision").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(BanLineMode.ON_COLLISION, host.banLineMode.value)
        assertEquals(BanLineMode.ON_COLLISION, host.prefs.banLineMode)
        assertEquals(BanLineMode.ON_COLLISION, host.renderDebugFilter.value.banLineMode)
    }

    @Test
    fun quickPrefsDrawerCameraConstraintsToggleHasStableBoundsAndUnifiedChipTargets() {
        val application = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sp = application.getSharedPreferences("quick_prefs_layout_test_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(application, prefs)
        assertFalse(host.disableCameraConstraints.value)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                QuickPrefsDrawer(
                    host = host,
                    onClose = {},
                )
            }
        }

        val constraintsNode = composeRule.onNodeWithTag("quick_prefs_disable_camera_constraints")
            .performScrollTo()
        composeRule.waitForIdle()
        val boundsBefore = constraintsNode.getUnclippedBoundsInRoot()

        constraintsNode.performClick()
        composeRule.waitForIdle()
        assertTrue(host.disableCameraConstraints.value)
        val boundsAfter = constraintsNode.getUnclippedBoundsInRoot()
        assertEquals(boundsBefore, boundsAfter)

        val fps30Chip = composeRule.onNodeWithTag("quick_prefs_frame_rate_cap_30").performScrollTo()
        fps30Chip.assertHeightIsAtLeast(48.dp)
        fps30Chip.performClick()
        composeRule.waitForIdle()
        assertEquals(FrameRateCap.FPS_30, host.frameRateCap.value)

        val banLinesChip = composeRule.onNodeWithTag("quick_prefs_ban_line_mode_proximity").performScrollTo()
        banLinesChip.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun worldMinimapOverlayRendersParcelOverlayCanvasWhenEnabled() {
        val grid = ParcelOverlayGrid()
        val chunk0 = ByteArray(ParcelOverlayGrid.CHUNK_SIZE) { i ->
            val owner = if (i % 2 == 0) ParcelOverlayFlags.OWNER_SELF else ParcelOverlayFlags.OWNER_FOR_SALE
            val lines = if (i % 4 == 0) ParcelOverlayFlags.FLAG_WEST_LINE or ParcelOverlayFlags.FLAG_SOUTH_LINE else 0
            (owner or lines).toByte()
        }
        val _ = grid.applyChunk(0, chunk0)
        val snapshot = grid.snapshot()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("midnight")) {
                WorldMinimapOverlay(
                    state = MiniMapState(visible = true, rotateWithCamera = true),
                    selfPos = Vec3(128f, 128f, 25f),
                    selfId = null,
                    cameraYawRad = 0.7f,
                    nearbyAvatars = emptyList(),
                    rlvaCanShowMinimap = true,
                    rlvaCanShowLocation = true,
                    onTapWalk = { _, _ -> },
                    onLongPressTeleport = { _, _ -> },
                    onCycleZoom = {},
                    onToggleRotate = {},
                    onClose = {},
                    parcelOverlaySnapshot = snapshot,
                    showPropertyLines = true,
                    showLandOwners = true,
                )
            }
        }

        composeRule.onNodeWithTag("minimap_canvas").assertIsDisplayed()
        composeRule.onNodeWithTag("minimap_parcel_overlay").assertIsDisplayed()
    }
}
