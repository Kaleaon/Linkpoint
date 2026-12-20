package app.linkpoint.viewer.ui

import android.webkit.WebView
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.HudOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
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
        composeRule.onNodeWithTag("shared_media_back").assertDoesNotExist()
        composeRule.onNodeWithTag("shared_media_forward").assertDoesNotExist()
        composeRule.onNodeWithTag("shared_media_home").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("shared_media_reload")
            .assertExists()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun policyNoticeBannerShowsDismissWithoutRetryAndDismissClearsBanner() {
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
        composeRule.onNodeWithTag("shared_media_banner_retry").assertDoesNotExist()
        val dismissBtn = composeRule.onNodeWithTag("shared_media_banner_dismiss")
        val _ = dismissBtn
            .assertExists()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("shared_media_status_banner").assertDoesNotExist()
    }

    @Test
    fun retryableBannerExposesRetryAndDismissWhilePoliteBannerUsesPoliteLiveRegion() {
        var status by mutableStateOf<SharedMediaStatus?>(SharedMediaRecovery.pageLoadError())
        var retryClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                status?.let { current ->
                    SharedMediaStatusBanner(
                        status = current,
                        onRetry = {
                            retryClicks++
                            status = null
                        },
                        onDismiss = { status = null },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("shared_media_status_banner")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        val _ = composeRule.onNodeWithTag("shared_media_banner_retry")
            .assertExists()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryClicks)
        composeRule.onNodeWithTag("shared_media_status_banner").assertDoesNotExist()

        status = SharedMediaRecovery.politeInfo(R.string.world_shared_media_status_touched_face, 2)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("shared_media_status_banner")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("shared_media_banner_retry").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("shared_media_banner_dismiss")
            .assertExists()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun webViewRenderProcessGoneShowsInCanvasRecoveryClearsRefAndRetryRemountsFreshWebView() {
        val activeUrl = "https://public4.example/kiosk"
        var generation by mutableIntStateOf(0)
        var activeStatus by mutableStateOf<SharedMediaStatus?>(null)
        var webViewRef: WebView? = null
        val mountedWebViews = mutableListOf<WebView>()
        var openExternalClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (activeStatus?.isFatalCanvas == true) {
                    SharedMediaRecoveryOverlay(
                        status = activeStatus!!,
                        canOpenExternal = SharedMediaLogic.isHttpOrHttps(activeUrl),
                        onRetry = {
                            activeStatus = null
                            generation++
                        },
                        onOpenExternal = { openExternalClicks++ },
                    )
                } else {
                    SharedMediaWebViewCanvas(
                        url = activeUrl,
                        isMuted = false,
                        gridCacheKey = "test-grid",
                        generation = generation,
                        webViewStorage = null,
                        onWebViewReady = { wv ->
                            webViewRef = wv
                            mountedWebViews += wv
                        },
                        onWebViewDisposed = { disposed ->
                            if (webViewRef === disposed) {
                                webViewRef = null
                            }
                        },
                        onPageTitleChanged = {},
                        onNavStateChanged = { _, _, _ -> },
                        onInterceptNavigation = { false },
                        onError = { status -> activeStatus = status },
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, mountedWebViews.size)
        val firstWebView = mountedWebViews.first()
        assertNotNull(webViewRef)

        val client = Shadows.shadowOf(firstWebView).webViewClient
        assertTrue(client.onRenderProcessGone(firstWebView, null))
        composeRule.waitForIdle()

        assertNull("Expected onRenderProcessGone to clear webViewRef", webViewRef)
        val _ = composeRule.onNodeWithTag("shared_media_recovery_overlay")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        val _ = composeRule.onNodeWithTag("shared_media_recovery_open_external")
            .assertExists()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("shared_media_recovery_retry")
            .assertExists()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, mountedWebViews.size)
        val secondWebView = mountedWebViews[1]
        assertNotSame("Retry must mount a fresh WebView instance", firstWebView, secondWebView)
        assertTrue("webViewRef must point to the newly mounted WebView", webViewRef === secondWebView)
        assertEquals(activeUrl, Shadows.shadowOf(secondWebView).lastLoadedUrl)
        assertEquals(0, openExternalClicks)
    }

    @Test
    fun exoPlayerPlaybackErrorShowsLocalizedRecoveryAndRetryRecreatesPlayer() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val streamUrl = "https://public4.example/live.mp4"
        var reloadNonce by mutableIntStateOf(0)
        var activeStatus by mutableStateOf<SharedMediaStatus?>(null)
        val createdPlayers = mutableListOf<ExoPlayer>()
        val disposedPlayers = mutableListOf<ExoPlayer>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (activeStatus?.isFatalCanvas == true) {
                    SharedMediaRecoveryOverlay(
                        status = activeStatus!!,
                        canOpenExternal = SharedMediaLogic.isHttpOrHttps(streamUrl),
                        onRetry = {
                            activeStatus = null
                            reloadNonce++
                        },
                        onOpenExternal = {},
                    )
                } else {
                    SharedMediaExoPlayerCanvas(
                        host = app.host,
                        url = streamUrl,
                        reloadNonce = reloadNonce,
                        autoLoop = false,
                        volume = 1f,
                        onPlayerReady = { exo -> createdPlayers += exo },
                        onPlayerDisposed = { exo -> disposedPlayers += exo },
                        onPlayingChanged = {},
                        onError = { status -> activeStatus = status },
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, createdPlayers.size)
        val firstPlayer = createdPlayers.first()

        val timeoutError = PlaybackException(
            "timed out",
            null,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )
        activeStatus = SharedMediaRecovery.classifyPlaybackException(timeoutError)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("shared_media_recovery_overlay").assertExists()
        val _ = composeRule.onNodeWithText("timed out", substring = true, ignoreCase = true).assertExists()
        composeRule.onNodeWithText(timeoutError.errorCodeName, substring = true).assertDoesNotExist()
        assertFalse(
            "Recovery status must not expose raw PlaybackException.errorCodeName",
            app.getString(activeStatus!!.message.resId).contains(timeoutError.errorCodeName),
        )

        val _ = composeRule.onNodeWithTag("shared_media_recovery_retry")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, createdPlayers.size)
        assertNotSame("Retry must recreate a fresh ExoPlayer instance", firstPlayer, createdPlayers[1])
        assertTrue("First ExoPlayer must be disposed on recovery", disposedPlayers.contains(firstPlayer))
    }

    @Test
    fun playPauseResumeClearsStaleErrorBanner() {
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

        composeRule.waitForIdle()
        // Trigger a disconnected-session error banner via Touch
        val _ = composeRule.onNodeWithTag("shared_media_action_touch")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("shared_media_status_banner").assertExists()

        // Pause, then resume via Play/Pause pill -> stale error banner clears immediately
        val playPause = composeRule.onNodeWithTag("shared_media_play_pause")
        val _ = playPause.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = playPause.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("shared_media_status_banner").assertDoesNotExist()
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

    @Test
    fun buildHudMenuMediaPickHitTransformsCenterUvFromFaceTextureEntry() {
        val defaultAppearance = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            offsetU = 0f,
            offsetV = 0f,
            rotation = 0f,
        )
        val transformedFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2.5f,
            repeatV = 0.5f,
            glow = 0f,
            offsetU = 0.25f,
            offsetV = -0.15f,
            rotation = 0.75f,
        )
        val textures = TextureEntry(
            default = defaultAppearance,
            faces = mapOf(2 to transformedFace),
        )
        val primWithTextures = SimObject(
            localId = 800L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            textures = textures,
        )

        val identityHit = SharedMediaLogic.buildHudMenuMediaPickHit(primWithTextures, faceIndex = 0)
        assertEquals(Vec3(0.5f, 0.5f, 0f), identityHit.st)
        assertEquals(Vec3(0.5f, 0.5f, 0f), identityHit.uv)

        val transformedHit = SharedMediaLogic.buildHudMenuMediaPickHit(primWithTextures, faceIndex = 2)
        val expectedUv = HudLayout.stCoords(0.5f, 0.5f, transformedFace)
        assertEquals(2, transformedHit.faceIndex)
        assertEquals(Vec3(0.5f, 0.5f, 0f), transformedHit.st)
        assertEquals(expectedUv.x, transformedHit.uv.x, 1e-6f)
        assertEquals(expectedUv.y, transformedHit.uv.y, 1e-6f)
        assertEquals(expectedUv.z, transformedHit.uv.z, 1e-6f)

        val primWithoutTextures = SimObject(
            localId = 801L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            textures = null,
        )
        val fallbackHit = SharedMediaLogic.buildHudMenuMediaPickHit(primWithoutTextures, faceIndex = 1)
        assertEquals(Vec3(0.5f, 0.5f, 0f), fallbackHit.st)
        assertEquals(Vec3(0.5f, 0.5f, 0f), fallbackHit.uv)
    }

    @Test
    fun hudMenuDropdownReactsToLateArrivingMediaAndBuildsTransformedUvPickHit() {
        val scene = SceneStore()
        val rootId = 900L
        val childFullId = UUID.randomUUID()
        val transformedFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2f,
            repeatV = 3f,
            glow = 0f,
            offsetU = 0.2f,
            offsetV = -0.1f,
            rotation = 0.5f,
        )
        val defaultFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val hudRoot = SimObject(
            localId = rootId,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
        )
        val hudChild = SimObject(
            localId = 901L,
            fullId = childFullId,
            parentId = rootId,
            pcode = PCode.PRIM,
            textures = TextureEntry(default = defaultFace, faces = mapOf(1 to transformedFace)),
        )
        scene.putForTest(hudRoot)
        scene.putForTest(hudChild)

        val wornHuds = listOf(
            HudOption(
                localId = rootId,
                pointId = AttachmentPoint.HUD_TOP_LEFT,
                label = "Wardrobe HUD",
                pointName = "HUD Top Left",
                fullId = hudRoot.fullId,
            ),
        )
        var capturedHit: PickHit? = null
        var capturedFace = -1

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                val sceneStructuralRevision by scene.structuralRevision.collectAsState()
                val hudMediaByLocalId = remember(scene, wornHuds, sceneStructuralRevision) {
                    wornHuds.associate { option ->
                        option.localId to SharedMediaLogic.findFirstLinksetMediaFace(
                            scene = scene,
                            rootLocalId = option.localId,
                        )
                    }
                }
                WornHudPanel(
                    wornHuds = wornHuds,
                    visibleHudIds = listOf(rootId),
                    detachedHuds = emptyList(),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { false },
                    hasSharedMedia = { option -> hudMediaByLocalId[option.localId] != null },
                    statusMessage = null,
                    statusIsError = false,
                    onShowAll = {},
                    onHideAll = {},
                    onOpenScaleAndPadding = {},
                    onToggleHudVisibility = {},
                    onOpenHudMedia = { option ->
                        val hudMediaMatch = hudMediaByLocalId[option.localId]
                            ?: SharedMediaLogic.findFirstLinksetMediaFace(
                                scene = scene,
                                rootLocalId = option.localId,
                            )
                        if (hudMediaMatch != null) {
                            val (mediaObj, faceIndex) = hudMediaMatch
                            capturedFace = faceIndex
                            capturedHit = SharedMediaLogic.buildHudMenuMediaPickHit(mediaObj, faceIndex)
                        }
                    },
                    onAdjustHud = {},
                    onDetachHud = {},
                    onReattachHud = {},
                    onClose = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_hud_media_$rootId").assertDoesNotExist()

        // Media metadata arrives asynchronously while the HUD menu is already open.
        val lateMedia = MediaEntry(
            homeUrl = "https://example.com/hud-media",
            currentUrl = "https://example.com/hud-media",
            firstClickInteract = true,
        )
        scene.applyObjectMedia(
            fullId = childFullId,
            entries = listOf(null, lateMedia),
            version = "x-mv:0000000001/$childFullId",
        )
        composeRule.waitForIdle()

        val mediaButton = composeRule.onNodeWithTag("world_hud_media_$rootId")
        val _ = mediaButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = mediaButton.performClick()
        composeRule.waitForIdle()

        assertEquals(1, capturedFace)
        assertNotNull(capturedHit)
        val hit = capturedHit!!
        val expectedUv = HudLayout.stCoords(0.5f, 0.5f, transformedFace)
        assertEquals(901L, hit.obj.localId)
        assertEquals(1, hit.faceIndex)
        assertEquals(Vec3(0.5f, 0.5f, 0f), hit.st)
        assertEquals(expectedUv.x, hit.uv.x, 1e-6f)
        assertEquals(expectedUv.y, hit.uv.y, 1e-6f)
        assertEquals(expectedUv.z, hit.uv.z, 1e-6f)
    }

    @Test
    fun hudMenuReactivelyRevealsMediaButtonWhenMediaArrivesAndUsesTransformedCenterUv() {
        val scene = SceneStore()
        val hudRootId = UUID.randomUUID()
        val hudChildId = UUID.randomUUID()
        val defaultFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val mediaFaceAppearance = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2f,
            repeatV = 3f,
            glow = 0f,
            offsetU = 0.2f,
            offsetV = -0.1f,
            rotation = 0.5f,
        )
        val hudRoot = SimObject(
            localId = 800L,
            fullId = hudRootId,
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
        )
        val hudChild = SimObject(
            localId = 801L,
            fullId = hudChildId,
            parentId = 800L,
            pcode = PCode.PRIM,
            textures = TextureEntry(default = defaultFace, faces = mapOf(2 to mediaFaceAppearance)),
        )
        scene.putForTest(hudRoot)
        scene.putForTest(hudChild)

        val hudOption = HudOption(
            localId = 800L,
            pointId = AttachmentPoint.HUD_TOP_LEFT,
            label = "Wardrobe HUD",
            pointName = "HUD Top Left",
            fullId = hudRootId,
        )

        var openedHit: PickHit? = null
        var openedFaceIndex: Int? = null

        val wornHuds = listOf(hudOption)
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                val sceneStructuralRevision by scene.structuralRevision.collectAsState()
                val hudMediaByLocalId = remember(scene, wornHuds, sceneStructuralRevision) {
                    wornHuds.associate { option ->
                        option.localId to SharedMediaLogic.findFirstLinksetMediaFace(
                            scene = scene,
                            rootLocalId = option.localId,
                        )
                    }
                }
                WornHudPanel(
                    wornHuds = wornHuds,
                    visibleHudIds = listOf(800L),
                    detachedHuds = emptyList(),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { false },
                    hasSharedMedia = { option -> hudMediaByLocalId[option.localId] != null },
                    statusMessage = null,
                    statusIsError = false,
                    onShowAll = {},
                    onHideAll = {},
                    onOpenScaleAndPadding = {},
                    onToggleHudVisibility = {},
                    onOpenHudMedia = { option ->
                        val hudMediaMatch = hudMediaByLocalId[option.localId]
                            ?: SharedMediaLogic.findFirstLinksetMediaFace(
                                scene = scene,
                                rootLocalId = option.localId,
                            )
                        if (hudMediaMatch != null) {
                            val (mediaObj, faceIndex) = hudMediaMatch
                            openedHit = SharedMediaLogic.buildHudMenuMediaPickHit(mediaObj, faceIndex)
                            openedFaceIndex = faceIndex
                        }
                    },
                    onAdjustHud = {},
                    onDetachHud = {},
                    onReattachHud = {},
                    onClose = {},
                )
            }
        }

        composeRule.onNodeWithTag("world_hud_media_800").assertDoesNotExist()

        val childMedia = MediaEntry(
            homeUrl = "https://example.com/wardrobe",
            currentUrl = "https://example.com/wardrobe",
            firstClickInteract = false,
        )
        scene.applyObjectMedia(
            fullId = hudChildId,
            entries = listOf(null, null, childMedia),
            version = "x-mv:0000000001/$hudChildId",
        )
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_hud_media_800")
            .assertExists()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val hit = openedHit
        assertNotNull("Expected tapping HUD Media button to emit a PickHit", hit)
        assertEquals(2, openedFaceIndex)
        assertEquals(801L, hit!!.obj.localId)
        assertEquals(hudChildId, hit.fullId)
        assertEquals(Vec3(0.5f, 0.5f, 0f), hit.st)
        val expectedUv = HudLayout.stCoords(0.5f, 0.5f, mediaFaceAppearance)
        assertEquals(expectedUv.x, hit.uv.x, 1e-6f)
        assertEquals(expectedUv.y, hit.uv.y, 1e-6f)
        assertEquals(expectedUv.z, hit.uv.z, 1e-6f)
    }

    @Test
    fun videoOverlayRendersTitleScrubberAndTimestampsWithAccessibleSemantics() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "https://example.com/sample.mp4",
            currentUrl = "https://example.com/sample.mp4",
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

        val _ = composeRule.onNodeWithTag("shared_media_video_overlay")
            .assertExists()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("shared_media_video_overlay_content")
            .assertExists()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("shared_media_video_title")
            .assertExists()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("shared_media_scrubber")
            .assertExists()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Media playback position")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "00:00 of 00:00"))
        val _ = composeRule.onNodeWithTag("shared_media_video_timestamps")
            .assertExists()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("shared_media_video_position")
            .assertExists()
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("shared_media_video_duration")
            .assertExists()
            .assertIsDisplayed()
    }
}
