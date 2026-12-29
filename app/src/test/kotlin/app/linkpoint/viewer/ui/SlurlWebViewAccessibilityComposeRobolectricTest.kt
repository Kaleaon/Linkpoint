package app.linkpoint.viewer.ui

import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class SlurlWebViewAccessibilityComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun controllerTransitionsTrackLoadingProgressHistoryAndActions() {
        val controller = SlurlWebViewController()
        var backCalls = 0
        var reloadCalls = 0
        controller.onGoBack = { backCalls++ }
        controller.onReload = { reloadCalls++ }

        assertFalse(controller.canGoBack)
        assertFalse(controller.isLoading)
        assertEquals(0, controller.loadProgress)

        // goBack() is a no-op when history is empty
        controller.goBack()
        assertEquals(0, backCalls)

        controller.onPageStarted(canGoBack = false)
        assertTrue(controller.isLoading)
        assertEquals(0, controller.loadProgress)
        assertFalse(controller.canGoBack)

        controller.onProgressChanged(newProgress = 45, canGoBack = true)
        assertTrue(controller.isLoading)
        assertEquals(45, controller.loadProgress)
        assertTrue(controller.canGoBack)

        controller.goBack()
        assertEquals(1, backCalls)

        controller.onProgressChanged(newProgress = 100, canGoBack = true)
        assertFalse(controller.isLoading)
        assertEquals(100, controller.loadProgress)
        assertTrue(controller.canGoBack)

        controller.onPageFinished(canGoBack = true)
        assertFalse(controller.isLoading)
        assertEquals(100, controller.loadProgress)
        assertTrue(controller.canGoBack)

        controller.reload()
        assertEquals(1, reloadCalls)

        controller.onError()
        assertFalse(controller.isLoading)
        assertEquals(0, controller.loadProgress)
        assertFalse(controller.canGoBack)

        controller.onPageStarted(canGoBack = true)
        controller.reset()
        assertFalse(controller.isLoading)
        assertEquals(0, controller.loadProgress)
        assertFalse(controller.canGoBack)
    }

    @Test
    fun slurlWebViewSetsContentDescriptionAndAnnouncesPoliteLoadingState() {
        val controller = SlurlWebViewController()
        composeRule.setContent {
            MaterialTheme {
                SlurlWebView(
                    url = "https://secondlife.com/destinations",
                    reloadKey = "test-loading",
                    onSlurlSelected = {},
                    controller = controller,
                    contentDescription = "Second Life destinations guide",
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("test_slurl_webview"),
                )
            }
        }

        val _ = composeRule.onNodeWithTag("slurl_webview_android_view")
            .assertContentDescriptionEquals("Second Life destinations guide")

        composeRule.runOnUiThread {
            controller.onPageStarted(canGoBack = false)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("slurl_webview_loading_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.runOnUiThread {
            controller.onProgressChanged(newProgress = 60, canGoBack = false)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("slurl_webview_loading_banner")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Loading page (60%)…")

        composeRule.runOnUiThread {
            controller.onPageFinished(canGoBack = true)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slurl_webview_loading_banner").assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun slurlWebViewInsideAccessibleModalOverlayHostCoordinatesBackAndEscape() {
        val controller = SlurlWebViewController()
        var open by mutableStateOf(true)
        var backInvocations = 0

        composeRule.setContent {
            MaterialTheme {
                if (open) {
                    AccessibleModalOverlayHost(
                        paneTitle = "Second Life · Destinations",
                        onDismiss = { open = false },
                        overlayTestTag = "grid_splash_web_dialog_overlay",
                    ) { headerFocusRequester, dismissOverlay ->
                        ThemedToolPanel(
                            title = "Second Life · Destinations",
                            onClose = dismissOverlay,
                            headerFocusRequester = headerFocusRequester,
                            fillHeight = true,
                            headerActions = {
                                IconButton(
                                    onClick = { controller.goBack() },
                                    enabled = controller.canGoBack,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("grid_splash_webview_back"),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Go back to previous page",
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("grid_splash_web_dialog"),
                        ) {
                            SlurlWebView(
                                url = "https://secondlife.com/destinations",
                                reloadKey = "test-modal",
                                onSlurlSelected = {},
                                controller = controller,
                                contentDescription = "Second Life destinations guide",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .testTag("grid_destinations_webview"),
                            )
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("grid_splash_webview_back")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Simulate web history becoming available and intercept goBack hook
        composeRule.runOnUiThread {
            controller.onGoBack = {
                backInvocations++
                controller.canGoBack = false
            }
            controller.onPageFinished(canGoBack = true)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("grid_splash_webview_back").assertIsEnabled()

        // System Back should step back in WebView history instead of dismissing the modal
        composeRule.runOnUiThread {
            val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals("Back press with history must call controller.goBack()", 1, backInvocations)
        assertTrue("Modal must stay open when Back consumed by WebView history", open)
        assertFalse(controller.canGoBack)

        // Re-enable history and verify hardware Escape dismisses modal immediately
        composeRule.runOnUiThread {
            controller.onPageFinished(canGoBack = true)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("grid_splash_web_dialog_overlay").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertFalse("Escape must dismiss modal immediately", open)
    }

    @Test
    fun slurlWebViewErrorFallbackReflowsWithoutOverflowAt200PercentFontScaleAnd320DpWidth() {
        var reloadClicks = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                MaterialTheme {
                    Box(
                        modifier = Modifier
                            .width(320.dp)
                            .height(420.dp)
                            .testTag("error_container"),
                    ) {
                        SlurlWebViewErrorFallback(
                            errorMessage = "Unable to load web preview",
                            url = "https://secondlife.com/destinations",
                            onReload = { reloadClicks++ },
                            onOpenInBrowser = {},
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("slurl_webview_error_alert")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        val containerBounds = composeRule.onNodeWithTag("error_container").getUnclippedBoundsInRoot()
        val reloadNode = composeRule.onNodeWithTag("slurl_webview_error_reload")
        val openBrowserNode = composeRule.onNodeWithTag("slurl_webview_error_open_browser")

        val _ = reloadNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = openBrowserNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        val reloadBounds = reloadNode.getUnclippedBoundsInRoot()
        val openBrowserBounds = openBrowserNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Reload button must not clip past 320.dp container width (right=${reloadBounds.right}, containerRight=${containerBounds.right})",
            reloadBounds.right <= containerBounds.right + 1.dp,
        )
        assertTrue(
            "Open in Browser button must not clip past 320.dp container width (right=${openBrowserBounds.right}, containerRight=${containerBounds.right})",
            openBrowserBounds.right <= containerBounds.right + 1.dp,
        )

        val _ = reloadNode.performClick()
        assertEquals(1, reloadClicks)
    }
}
