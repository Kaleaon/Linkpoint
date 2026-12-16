package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests verifying WCAG 2.2 accessibility semantics, focus-ready
 * controls, assertive error announcements, canvas naming, mute state descriptions, and 320dp
 * transport row reflow in [SharedMediaSheet].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w412dp-h915dp")
class SharedMediaSheetAccessibilityComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun buildHit(
        mediaEntries: List<MediaEntry?>,
        faceIndex: Int = 0,
    ): PickHit {
        val obj = SimObject(
            localId = 1001L,
            fullId = UUID(0x1001L, 0x2002L),
            mediaEntries = mediaEntries,
        )
        return PickHit(
            obj = obj,
            distance = 4.5f,
            worldPoint = Vec3(128f, 128f, 25f),
            localPoint = Vec3.ZERO,
            faceIndex = faceIndex,
            uv = Vec3(0.5f, 0.5f, 0f),
            isAvatar = false,
            fullId = obj.fullId,
        )
    }

    @Test
    fun editableAddressBarExposesLocalizedLabelAndAccessibleReloadButton() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(entry))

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

        val _ = composeRule.onNodeWithTag("shared_media_address_bar").assertExists()
        val _ = composeRule.onNodeWithTag("shared_media_url_input").assertExists()
        val _ = composeRule.onNodeWithText("Media URL").assertExists()
        val _ = composeRule.onNodeWithTag("shared_media_reload")
            .assertExists()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun readOnlyAddressBarExposesAccessibleLabelWhenNavigationDisabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_MINI,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(entry))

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

        val _ = composeRule.onNodeWithTag("shared_media_address_bar").assertExists()
        val _ = composeRule.onNodeWithTag("shared_media_url_readonly")
            .assertExists()
            .assertContentDescriptionContains("Media URL", substring = true)
        composeRule.onNodeWithTag("shared_media_url_input").assertDoesNotExist()
        composeRule.onNodeWithTag("shared_media_reload").assertDoesNotExist()
    }

    @Test
    fun detailsChipExposesToggleSemanticsAndOneShotChipsRemainNonToggleable() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(entry))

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

        val detailsChip = composeRule.onNodeWithTag("shared_media_action_details")
        val _ = detailsChip.performScrollTo()
        val _ = detailsChip.assertIsNotSelected()
        val _ = detailsChip.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = detailsChip.assertIsSelected()

        val notSelectable = SemanticsMatcher("does not expose Selected semantics") { node ->
            SemanticsProperties.Selected !in node.config &&
                SemanticsProperties.ToggleableState !in node.config
        }
        val _ = composeRule.onNodeWithTag("shared_media_action_touch").assert(notSelectable)
        val _ = composeRule.onNodeWithTag("shared_media_action_focus").assert(notSelectable)
    }

    @Test
    fun muteButtonExposesStateDescriptionAnd48dpTouchTarget() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(entry))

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

        val muteBtn = composeRule.onNodeWithTag("shared_media_mute")
        val _ = muteBtn.performScrollTo()
        val _ = muteBtn
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Unmuted"))

        val _ = muteBtn.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = muteBtn.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Muted"))
    }

    @Test
    fun multiFaceRowExposesSelectableGroupAndWebViewCanvasExposesAccessibleName() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val face0 = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val face1 = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(face0, face1))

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

        val _ = composeRule.onNodeWithTag("shared_media_face_row")
            .assertExists()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("shared_media_webview").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithTag("shared_media_webview")
            .assertContentDescriptionContains("Shared media web page")
    }

    @Test
    fun errorStatusBannerUsesAssertiveLiveRegion() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "http://127.0.0.1/blocked",
            currentUrl = "http://127.0.0.1/blocked",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(entry))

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

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("shared_media_status_banner").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithTag("shared_media_status_banner")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    @Test
    @Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w320dp-h800dp")
    fun transportRowReflowsOntoTwoCenteredRowsAt320dpWithoutClipping() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(entry))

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

        val rowNode = composeRule.onNodeWithTag("shared_media_transport_row")
        val _ = rowNode.performScrollTo()
        val rowBounds = rowNode.getUnclippedBoundsInRoot()

        val tags = listOf(
            "shared_media_back",
            "shared_media_forward",
            "shared_media_home",
            "shared_media_play_pause",
            "shared_media_stop",
            "shared_media_mute",
        )
        val boundsByTag = tags.associateWith { tag ->
            val node = composeRule.onNodeWithTag(tag)
            val _ = node
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            node.getUnclippedBoundsInRoot()
        }

        for ((tag, bounds) in boundsByTag) {
            assertTrue(
                "$tag left (${bounds.left}) should be >= row left (${rowBounds.left})",
                bounds.left >= rowBounds.left - 1.dp,
            )
            assertTrue(
                "$tag right (${bounds.right}) should be <= row right (${rowBounds.right})",
                bounds.right <= rowBounds.right + 1.dp,
            )
        }

        val backBounds = boundsByTag.getValue("shared_media_back")
        val muteBounds = boundsByTag.getValue("shared_media_mute")
        assertTrue(
            "Expected transport controls to wrap onto a second row at 320dp (back.top=${backBounds.top}, mute.top=${muteBounds.top})",
            muteBounds.top > backBounds.top,
        )
    }

    @Test
    @Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w320dp-h800dp")
    fun transportRowStaysOnOneRowAt320dpWhenNavigationDisabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_MINI,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(entry))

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

        val rowNode = composeRule.onNodeWithTag("shared_media_transport_row")
        val _ = rowNode.performScrollTo()
        val rowBounds = rowNode.getUnclippedBoundsInRoot()

        val playBounds = composeRule.onNodeWithTag("shared_media_play_pause")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val stopBounds = composeRule.onNodeWithTag("shared_media_stop")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val muteBounds = composeRule.onNodeWithTag("shared_media_mute")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()

        assertTrue(playBounds.left >= rowBounds.left - 1.dp)
        assertTrue(muteBounds.right <= rowBounds.right + 1.dp)
        assertTrue(
            "Expected 3 transport buttons to remain on a single row at 320dp",
            playBounds.top == stopBounds.top && stopBounds.top == muteBounds.top,
        )
    }

    @Test
    fun hudSharedMediaSheetHidesFocusCameraShowsHudSubtitleAndKeepsTouchAction() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "about:blank",
            currentUrl = "about:blank",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val hit = buildHit(listOf(null, entry), faceIndex = 1)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SharedMediaSheet(
                    host = app.host,
                    hit = hit,
                    initialFaceIndex = 1,
                    onFocusCamera = {},
                    onDismiss = {},
                    isHud = true,
                )
            }
        }

        composeRule.onNodeWithTag("shared_media_action_focus").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("shared_media_action_touch")
            .assertExists()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithText("HUD · Face 1", substring = true).assertExists()
        composeRule.onNodeWithText("4.5 m", substring = true).assertDoesNotExist()
    }

    @Test
    fun findFirstLinksetMediaFaceScansRootAndChildPrims() {
        val scene = SceneStore()
        val childMedia = MediaEntry(
            homeUrl = "https://example.com/wardrobe",
            currentUrl = "https://example.com/wardrobe",
            firstClickInteract = false,
        )
        val hudRoot = SimObject(
            localId = 700L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
        )
        val hudChild = SimObject(
            localId = 701L,
            fullId = UUID.randomUUID(),
            parentId = 700L,
            pcode = PCode.PRIM,
            mediaEntries = listOf(null, null, childMedia),
        )
        val nonMediaHud = SimObject(
            localId = 710L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_BOTTOM_RIGHT,
        )
        scene.putForTest(hudRoot)
        scene.putForTest(hudChild)
        scene.putForTest(nonMediaHud)

        val found = SharedMediaLogic.findFirstLinksetMediaFace(scene, 700L)
        assertNotNull(found)
        assertEquals(701L, found!!.first.localId)
        assertEquals(2, found.second)

        assertNull(SharedMediaLogic.findFirstLinksetMediaFace(scene, 710L))
        assertNull(SharedMediaLogic.findFirstLinksetMediaFace(scene, 999L))
    }
}
