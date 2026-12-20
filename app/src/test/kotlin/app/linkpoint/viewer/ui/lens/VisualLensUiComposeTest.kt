package app.linkpoint.viewer.ui.lens

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.chat.TranslationResult
import app.linkpoint.core.chat.TranslationSkipReason
import app.linkpoint.core.login.Grid
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerUriRouteTarget
import app.linkpoint.viewer.ViewerUriRouter
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.lens.NormalizedCropRect
import app.linkpoint.viewer.lens.VisualLensActionItem
import app.linkpoint.viewer.lens.VisualLensEngineFailure
import app.linkpoint.viewer.lens.VisualLensFallbackReason
import app.linkpoint.viewer.lens.VisualLensLinkExtractor
import app.linkpoint.viewer.lens.VisualLensOcrEngine
import app.linkpoint.viewer.lens.VisualLensQrEngine
import app.linkpoint.viewer.lens.VisualLensScanResult
import app.linkpoint.viewer.lens.VisualLensScanState
import app.linkpoint.viewer.lens.VisualLensScanner
import app.linkpoint.viewer.lens.VisualLensSessionTarget
import app.linkpoint.viewer.lens.VisualLensSourceKind
import app.linkpoint.viewer.lens.VisualLensTranslationErrorReason
import app.linkpoint.viewer.lens.VisualLensTranslationState
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.PhototoolsCaptureMode
import app.linkpoint.viewer.ui.PhototoolsDrawer
import app.linkpoint.viewer.ui.WorldActionSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualLensUiComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun worldActionSheet_displaysScanSignChipAndInvokesCallbackForTappedPrim() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val obj = SimObject(
            localId = 42L,
            fullId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            position = Vec3(128f, 128f, 25f),
        )
        val hit = PickHit(
            obj = obj,
            distance = 3f,
            worldPoint = Vec3(128f, 128f, 25f),
            localPoint = Vec3.ZERO,
            faceIndex = 1,
            uv = Vec3(0.5f, 0.5f, 0f),
            isAvatar = false,
            fullId = obj.fullId,
        )
        var scannedHit: PickHit? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldActionSheet(
                    host = host,
                    hit = hit,
                    avatarComplexity = null,
                    onFocusCamera = {},
                    onScanSign = { scannedHit = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("world_action_scan_sign").assertIsDisplayed().performClick()
        assertEquals(hit, scannedHit)
    }

    @Test
    fun phototoolsDrawer_switchesToLensModeAndTriggersOpenVisualLens() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var captureMode by mutableStateOf(PhototoolsCaptureMode.PHOTO)
        var lensOpened = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = null,
                    captureMode = captureMode,
                    onSelectCaptureMode = { captureMode = it },
                    onOpenVisualLens = { lensOpened += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("phototools_mode_lens").assertIsDisplayed().performClick()
        assertEquals(PhototoolsCaptureMode.LENS, captureMode)
        composeRule.onNodeWithTag("phototools_lens_caption").assertIsDisplayed()
        composeRule.onNodeWithTag("phototools_lens_capture").assertIsDisplayed().performClick()
        assertEquals(1, lensOpened)
    }

    @Test
    fun visualLensSheet_routesLinksThroughViewerUriRouterAndHandlesTranslationAndSourceSwitch() {
        val routedTeleports = mutableListOf<SlurlDestination>()
        val routedWebCautions = mutableListOf<Triple<String, String, String?>>()
        val router = ViewerUriRouter(
            object : ViewerUriRouteTarget {
                override val isConnected: Boolean = true
                override val customGrids: List<Grid> = emptyList()
                override fun onDisconnectedTeleport(destination: SlurlDestination, resolvedGridKey: String?) = Unit
                override fun onConfirmTeleport(destination: SlurlDestination) {
                    routedTeleports += destination
                }
                override fun onOpenWorldMap(destination: SlurlDestination) = Unit
                override fun onOpenProfile(agentId: UUID) = Unit
                override fun onOpenIm(agentId: UUID) = Unit
                override fun onOpenGroupProfile(groupId: UUID) = Unit
                override fun onOpenGroupChat(groupId: UUID) = Unit
                override fun onOpenParcelInfo(parcelId: UUID) = Unit
                override fun onConfirmChatCommand(channel: Int, message: String) = Unit
                override fun onOpenWebUrlCaution(url: String, host: String, sourceLabel: String?) {
                    routedWebCautions += Triple(url, host, sourceLabel)
                }
                override fun onRecordBreadcrumb(category: String, message: String) = Unit
            },
        )

        val ocrText = "Bienvenidos a secondlife://Ahern/128/128/25 y https://example.org/info"
        val actions = VisualLensLinkExtractor.extractActions(ocrText, emptyList())
        val result = VisualLensScanResult(
            extractedText = ocrText,
            qrPayloads = emptyList(),
            actionItems = actions,
            sourceKind = VisualLensSourceKind.PRIM_TEXTURE,
            fallbackReason = VisualLensFallbackReason.NONE,
        )

        var translationState by mutableStateOf<VisualLensTranslationState>(VisualLensTranslationState.Idle)
        var switchedToCrop = 0
        var downloadConfirmed = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensSheet(
                    title = "Storefront Sign",
                    scanState = VisualLensScanState.Content(result = result),
                    translationState = translationState,
                    canSwitchToPrimTexture = true,
                    statusNotice = null,
                    onSwitchToViewportCrop = { switchedToCrop += 1 },
                    onSwitchToPrimTexture = {},
                    onRetryScan = {},
                    onRecaptureViewport = {},
                    onActionItemClick = { item ->
                        if (item is VisualLensActionItem.ViewerUri) {
                            val _ = router.routeAction(item.action, sourceLabel = "Storefront Sign")
                        }
                    },
                    onCopyText = {},
                    onShareText = {},
                    onTranslate = {
                        translationState = VisualLensTranslationState.ModelDownloadRequired(
                            sourceLanguage = "es",
                            targetLanguage = "en",
                            estimatedSizeMb = 30,
                            isMeteredConnection = true,
                            wifiOnlyEnabled = true,
                            isLowStorage = false,
                        )
                    },
                    onToggleShowOriginal = {
                        val cur = translationState
                        if (cur is VisualLensTranslationState.Translated) {
                            translationState = cur.copy(showingOriginal = !cur.showingOriginal)
                        }
                    },
                    onConfirmModelDownload = {
                        downloadConfirmed += 1
                        translationState = VisualLensTranslationState.Translated(
                            translatedText = "Welcome to secondlife://Ahern/128/128/25 and https://example.org/info",
                            sourceLanguage = "es",
                            targetLanguage = "en",
                            showingOriginal = false,
                        )
                    },
                    onDismiss = {},
                )
            }
        }

        // Verify SLURL and Web URL route safely through ViewerUriRouter confirmation callbacks.
        composeRule.onNodeWithTag("visual_lens_action_0").assertIsDisplayed().performClick()
        assertEquals(1, routedTeleports.size)
        assertEquals("Ahern", routedTeleports.single().region)

        composeRule.onNodeWithTag("visual_lens_action_1").assertIsDisplayed().performClick()
        assertEquals(1, routedWebCautions.size)
        assertEquals("https://example.org/info", routedWebCautions.single().first)
        assertEquals("example.org", routedWebCautions.single().second)

        // Verify source switch button works.
        composeRule.onNodeWithTag("visual_lens_source_crop").assertIsDisplayed().performClick()
        assertEquals(1, switchedToCrop)

        // Verify Translate surfaces model download prompt, then confirms and preserves embedded URIs.
        composeRule.onNodeWithTag("visual_lens_translate").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("visual_lens_model_download_prompt").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("visual_lens_model_download_confirm").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, downloadConfirmed)

        composeRule.onNodeWithTag("visual_lens_translated_badge").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("visual_lens_extracted_text")
            .performScrollTo()
            .assertTextContains("Welcome to secondlife://Ahern/128/128/25 and https://example.org/info")

        // Verify toggling back to original text.
        composeRule.onNodeWithTag("visual_lens_toggle_translation").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("visual_lens_extracted_text")
            .performScrollTo()
            .assertTextContains(ocrText)
        assertNotNull(SlurlParser.parseAction("secondlife://Ahern/128/128/25"))
        assertTrue(actions.size == 2)
    }

    @Test
    fun cropStepHelpers_clampNudgeExpandAndShrinkWithinBoundsAndMinSpan() {
        val nudgedLeft = nudgeCropRect(NormalizedCropRect(0.01f, 0.20f, 0.41f, 0.60f), dx = -0.10f, dy = 0f)
        assertEquals(0f, nudgedLeft.left, 0.0001f)
        assertEquals(0.40f, nudgedLeft.width, 0.0001f)

        var shrunk = NormalizedCropRect.DEFAULT
        repeat(30) {
            shrunk = shrinkCropRect(shrunk)
        }
        assertEquals(NormalizedCropRect.MIN_SPAN, shrunk.width, 0.0001f)
        assertEquals(NormalizedCropRect.MIN_SPAN, shrunk.height, 0.0001f)
        assertTrue(shrunk.left >= 0f && shrunk.right <= 1f)
        assertTrue(shrunk.top >= 0f && shrunk.bottom <= 1f)

        var expanded = NormalizedCropRect(0f, 0f, 0.20f, 0.20f)
        repeat(30) {
            expanded = expandCropRect(expanded)
        }
        assertEquals(0f, expanded.left, 0.0001f)
        assertEquals(0f, expanded.top, 0.0001f)
        assertEquals(1f, expanded.right, 0.0001f)
        assertEquals(1f, expanded.bottom, 0.0001f)
    }

    @Test
    fun visualLensCropOverlay_singlePointerControlsMoveResizeAndResetCropWithinMinTouchTarget() {
        var cropRect by mutableStateOf(NormalizedCropRect(0.25f, 0.25f, 0.65f, 0.65f))
        var scanned = 0
        var cancelled = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensCropOverlay(
                    snapshotImage = ImageBitmap(64, 64),
                    cropRect = cropRect,
                    onCropChange = { cropRect = it },
                    onConfirmScan = { scanned += 1 },
                    onRecapture = {},
                    onCancel = { cancelled += 1 },
                )
            }
        }

        val controlTags = listOf(
            "visual_lens_crop_move_left",
            "visual_lens_crop_move_right",
            "visual_lens_crop_move_up",
            "visual_lens_crop_move_down",
            "visual_lens_crop_shrink",
            "visual_lens_crop_expand",
            "visual_lens_crop_cancel",
            "visual_lens_crop_reset",
            "visual_lens_crop_recapture",
            "visual_lens_crop_scan",
        )
        controlTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }

        val initial = cropRect
        composeRule.onNodeWithTag("visual_lens_crop_move_right").performClick()
        assertTrue(cropRect.left > initial.left)
        assertEquals(initial.width, cropRect.width, 0.001f)

        val afterRight = cropRect
        composeRule.onNodeWithTag("visual_lens_crop_expand").performClick()
        assertTrue(cropRect.width > afterRight.width)
        assertTrue(cropRect.height > afterRight.height)

        val afterExpand = cropRect
        composeRule.onNodeWithTag("visual_lens_crop_shrink").performClick()
        assertTrue(cropRect.width < afterExpand.width)
        assertTrue(cropRect.height < afterExpand.height)

        composeRule.onNodeWithTag("visual_lens_crop_reset").performClick()
        assertEquals(NormalizedCropRect.DEFAULT, cropRect)

        composeRule.onNodeWithTag("visual_lens_crop_scan").performClick()
        assertEquals(1, scanned)
        composeRule.onNodeWithTag("visual_lens_crop_cancel").performClick()
        assertEquals(1, cancelled)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun visualLensCropOverlay_keyboardResizeAndEscapeCancelWork() {
        var cropRect by mutableStateOf(NormalizedCropRect(0.25f, 0.25f, 0.65f, 0.65f))
        var cancelled = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensCropOverlay(
                    snapshotImage = ImageBitmap(64, 64),
                    cropRect = cropRect,
                    onCropChange = { cropRect = it },
                    onConfirmScan = {},
                    onRecapture = {},
                    onCancel = { cancelled += 1 },
                )
            }
        }

        val canvas = composeRule.onNodeWithTag("visual_lens_crop_canvas")
        val initial = cropRect

        val _ = canvas.requestFocus().performKeyInput {
            pressKey(Key.Plus)
        }
        composeRule.waitForIdle()
        assertTrue(cropRect.width > initial.width)
        assertTrue(cropRect.height > initial.height)

        val afterPlus = cropRect
        val _ = canvas.performKeyInput {
            pressKey(Key.Minus)
        }
        composeRule.waitForIdle()
        assertTrue(cropRect.width < afterPlus.width)
        assertTrue(cropRect.height < afterPlus.height)

        val afterMinus = cropRect
        val _ = canvas.performKeyInput {
            pressKey(Key.Equals)
        }
        composeRule.waitForIdle()
        assertTrue(cropRect.width > afterMinus.width)

        val beforeShift = cropRect
        val _ = canvas.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.DirectionRight)
            }
        }
        composeRule.waitForIdle()
        assertTrue(cropRect.width > beforeShift.width)
        assertEquals(beforeShift.height, cropRect.height, 0.001f)

        val afterShiftRight = cropRect
        val _ = canvas.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.DirectionDown)
            }
        }
        composeRule.waitForIdle()
        assertTrue(cropRect.height > afterShiftRight.height)
        assertEquals(afterShiftRight.width, cropRect.width, 0.001f)

        val _ = canvas.performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertEquals(1, cancelled)
    }

    @Test
    fun visualLensCropOverlay_exposesPaneTitleStateDescriptionCustomActionsAndNoDuplicateImageDesc() {
        var cropRect by mutableStateOf(NormalizedCropRect(0.20f, 0.25f, 0.70f, 0.65f))
        var scanned = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensCropOverlay(
                    snapshotImage = ImageBitmap(64, 64),
                    cropRect = cropRect,
                    onCropChange = { cropRect = it },
                    onConfirmScan = { scanned += 1 },
                    onRecapture = {},
                    onCancel = {},
                )
            }
        }

        val overlayNode = composeRule.onNodeWithTag("visual_lens_crop_overlay").fetchSemanticsNode()
        assertEquals(
            "Frame Sign or QR Code",
            overlayNode.config.getOrNull(SemanticsProperties.PaneTitle),
        )

        // Background Image must not duplicate the crop canvas contentDescription.
        assertEquals(
            1,
            composeRule.onAllNodesWithContentDescription("Viewport snapshot crop area").fetchSemanticsNodes().size,
        )

        val canvasConfig = composeRule.onNodeWithTag("visual_lens_crop_canvas").fetchSemanticsNode().config
        val stateDesc = canvasConfig.getOrNull(SemanticsProperties.StateDescription)
        assertNotNull(stateDesc)
        assertTrue("Expected width percentage in '$stateDesc'", stateDesc!!.contains("50%"))
        assertTrue("Expected height percentage in '$stateDesc'", stateDesc.contains("40%"))
        assertTrue("Expected left percentage in '$stateDesc'", stateDesc.contains("20%"))
        assertTrue("Expected top percentage in '$stateDesc'", stateDesc.contains("25%"))

        val actions = canvasConfig[SemanticsActions.CustomActions]
        val labels = actions.map { it.label }
        assertTrue(labels.contains("Move Left"))
        assertTrue(labels.contains("Move Right"))
        assertTrue(labels.contains("Move Up"))
        assertTrue(labels.contains("Move Down"))
        assertTrue(labels.contains("Expand"))
        assertTrue(labels.contains("Shrink"))
        assertTrue(labels.contains("Reset"))
        assertTrue(labels.contains("Scan Area"))

        val widthBefore = cropRect.width
        assertTrue(actions.first { it.label == "Expand" }.action())
        composeRule.waitForIdle()
        assertTrue(cropRect.width > widthBefore)

        assertTrue(actions.first { it.label == "Scan Area" }.action())
        assertEquals(1, scanned)
    }

    @Test
    fun visualLensCropOverlay_narrowViewportWrapsBottomControlsWithoutClipping() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(width = 320.dp, height = 640.dp)) {
                    VisualLensCropOverlay(
                        snapshotImage = ImageBitmap(64, 64),
                        cropRect = NormalizedCropRect.DEFAULT,
                        onCropChange = {},
                        onConfirmScan = {},
                        onRecapture = {},
                        onCancel = {},
                    )
                }
            }
        }

        val overlayBounds = composeRule.onNodeWithTag("visual_lens_crop_overlay").getUnclippedBoundsInRoot()
        val moveLeftBounds = composeRule.onNodeWithTag("visual_lens_crop_move_left").assertIsDisplayed().getUnclippedBoundsInRoot()
        val expandBounds = composeRule.onNodeWithTag("visual_lens_crop_expand").assertIsDisplayed().getUnclippedBoundsInRoot()
        val cancelBounds = composeRule.onNodeWithTag("visual_lens_crop_cancel").assertIsDisplayed().getUnclippedBoundsInRoot()
        val resetBounds = composeRule.onNodeWithTag("visual_lens_crop_reset").assertIsDisplayed().getUnclippedBoundsInRoot()
        val recaptureBounds = composeRule.onNodeWithTag("visual_lens_crop_recapture").assertIsDisplayed().getUnclippedBoundsInRoot()
        val scanBounds = composeRule.onNodeWithTag("visual_lens_crop_scan").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue("Adjustment chips should wrap onto multiple rows at 320dp", expandBounds.top > moveLeftBounds.top)
        listOf(moveLeftBounds, expandBounds, cancelBounds, resetBounds, recaptureBounds, scanBounds).forEach { bounds ->
            assertTrue("Chip right ${bounds.right} exceeded overlay right ${overlayBounds.right}", bounds.right <= overlayBounds.right + 1.dp)
            assertTrue("Chip left ${bounds.left} was clipped past overlay left ${overlayBounds.left}", bounds.left >= overlayBounds.left - 1.dp)
        }
    }

    @Test
    fun visualLensCropOverlay_fallbackBannerUsesPoliteLiveRegionOnlyWhenDynamic() {
        var fallbackBanner by mutableStateOf<String?>(null)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensCropOverlay(
                    snapshotImage = ImageBitmap(64, 64),
                    cropRect = NormalizedCropRect.DEFAULT,
                    onCropChange = {},
                    onConfirmScan = {},
                    onRecapture = {},
                    onCancel = {},
                    fallbackBannerText = fallbackBanner,
                )
            }
        }

        val staticHintNode = composeRule.onNodeWithTag("visual_lens_crop_hint").assertIsDisplayed().fetchSemanticsNode()
        assertNull(staticHintNode.config.getOrNull(SemanticsProperties.LiveRegion))

        fallbackBanner = "Texture unavailable — using viewport capture"
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("visual_lens_crop_fallback_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun visualLensSheet_dynamicNoticesExposePoliteAndAssertiveLiveRegions() {
        var scanState by mutableStateOf<VisualLensScanState>(
            VisualLensScanState.Empty(
                sourceKind = VisualLensSourceKind.VIEWPORT_CROP,
                fallbackReason = VisualLensFallbackReason.SHARED_MEDIA_FACE,
            ),
        )
        var translationState by mutableStateOf<VisualLensTranslationState>(VisualLensTranslationState.Idle)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensSheet(
                    title = "Storefront Sign",
                    scanState = scanState,
                    translationState = translationState,
                    canSwitchToPrimTexture = false,
                    statusNotice = null,
                    onSwitchToViewportCrop = {},
                    onSwitchToPrimTexture = {},
                    onRetryScan = {},
                    onRecaptureViewport = {},
                    onActionItemClick = {},
                    onCopyText = {},
                    onShareText = {},
                    onTranslate = {},
                    onToggleShowOriginal = {},
                    onConfirmModelDownload = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("visual_lens_empty_notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("visual_lens_fallback_reason")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        scanState = VisualLensScanState.Content(
            result = VisualLensScanResult(
                extractedText = "Hola mundo",
                qrPayloads = emptyList(),
                actionItems = emptyList(),
                sourceKind = VisualLensSourceKind.VIEWPORT_CROP,
                fallbackReason = VisualLensFallbackReason.SHARED_MEDIA_FACE,
            ),
        )
        translationState = VisualLensTranslationState.ModelDownloadRequired(
            sourceLanguage = "es",
            targetLanguage = "en",
            estimatedSizeMb = 30,
            isMeteredConnection = false,
            wifiOnlyEnabled = false,
            isLowStorage = true,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("visual_lens_model_download_prompt")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("visual_lens_model_download_low_storage")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        translationState = VisualLensTranslationState.Skipped(TranslationSkipReason.SAME_LANGUAGE)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("visual_lens_translation_notice")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        translationState = VisualLensTranslationState.Error(VisualLensTranslationErrorReason.TRANSLATION_FAILED)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("visual_lens_translation_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    @Test
    fun visualLensHost_fullScanFailureClearsStaleResultsAndShowsErrorCardWithRecoveryControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var ocrAttempt = 0
        var qrAttempt = 0
        val scanner = VisualLensScanner(
            ocrEngine = VisualLensOcrEngine {
                ocrAttempt += 1
                if (ocrAttempt == 1) {
                    "Stale Sign Result"
                } else {
                    throw IllegalStateException("OCR engine exploded")
                }
            },
            qrEngine = VisualLensQrEngine {
                qrAttempt += 1
                if (qrAttempt == 1) {
                    null
                } else {
                    throw IllegalStateException("QR engine exploded")
                }
            },
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensHost(
                    host = host,
                    target = VisualLensSessionTarget.ViewportLens,
                    surfaceViewProvider = { null },
                    onDismiss = {},
                    scannerOverride = scanner,
                    captureSnapshot = { createBitmap(64, 64, Bitmap.Config.ARGB_8888) },
                )
            }
        }

        // First scan succeeds and renders content.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_crop_scan").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("visual_lens_crop_scan").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_extracted_text").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("visual_lens_extracted_text").assertTextContains("Stale Sign Result")

        // Second scan fails in both engines -> stale text is cleared and dedicated error card appears.
        composeRule.onNodeWithTag("visual_lens_source_crop").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_crop_scan").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("visual_lens_crop_scan").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_error_state").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("visual_lens_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("visual_lens_error_message")
            .assertTextContains(app.getString(R.string.visual_lens_error_scan_failed))
        composeRule.onNodeWithTag("visual_lens_error_retry").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("visual_lens_error_adjust_crop").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("visual_lens_error_recapture").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertTrue(composeRule.onAllNodesWithTag("visual_lens_extracted_text").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("visual_lens_empty_state").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun visualLensSheet_partialEngineFailureDisplaysAvailableResultsAndLocalizedNotice() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val actions = VisualLensLinkExtractor.extractActions(
            ocrText = "",
            qrPayloads = listOf("https://linkpoint.app/qr"),
        )
        val result = VisualLensScanResult(
            extractedText = "",
            qrPayloads = listOf("https://linkpoint.app/qr"),
            actionItems = actions,
            sourceKind = VisualLensSourceKind.VIEWPORT_CROP,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensSheet(
                    title = "Visual Lens",
                    scanState = VisualLensScanState.Content(
                        result = result,
                        failedEngines = setOf(VisualLensEngineFailure.OCR),
                    ),
                    translationState = VisualLensTranslationState.Idle,
                    canSwitchToPrimTexture = false,
                    statusNotice = null,
                    onSwitchToViewportCrop = {},
                    onSwitchToPrimTexture = {},
                    onRetryScan = {},
                    onRecaptureViewport = {},
                    onActionItemClick = {},
                    onCopyText = {},
                    onShareText = {},
                    onTranslate = {},
                    onToggleShowOriginal = {},
                    onConfirmModelDownload = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("visual_lens_partial_failure_notice")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.visual_lens_partial_ocr_failed))
        composeRule.onNodeWithTag("visual_lens_action_0").assertIsDisplayed()
    }

    @Test
    fun visualLensHost_connectedUriTapDismisses_disconnectedShowsNoticeAndCopyFallback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val agentId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val openedProfiles = mutableListOf<UUID>()
        var connected = false
        val router = ViewerUriRouter(
            object : ViewerUriRouteTarget {
                override val isConnected: Boolean get() = connected
                override val customGrids: List<Grid> = emptyList()
                override fun onDisconnectedTeleport(destination: SlurlDestination, resolvedGridKey: String?) = Unit
                override fun onConfirmTeleport(destination: SlurlDestination) = Unit
                override fun onOpenWorldMap(destination: SlurlDestination) = Unit
                override fun onOpenProfile(agentId: UUID) {
                    openedProfiles += agentId
                }
                override fun onOpenIm(agentId: UUID) = Unit
                override fun onOpenGroupProfile(groupId: UUID) = Unit
                override fun onOpenGroupChat(groupId: UUID) = Unit
                override fun onOpenParcelInfo(parcelId: UUID) = Unit
                override fun onConfirmChatCommand(channel: Int, message: String) = Unit
                override fun onOpenWebUrlCaution(url: String, host: String, sourceLabel: String?) = Unit
                override fun onRecordBreadcrumb(category: String, message: String) = Unit
            },
        )
        val scanner = VisualLensScanner(
            ocrEngine = VisualLensOcrEngine { "Profile: secondlife:///app/agent/$agentId/about" },
            qrEngine = VisualLensQrEngine { null },
        )
        var dismissCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensHost(
                    host = host,
                    target = VisualLensSessionTarget.ViewportLens,
                    surfaceViewProvider = { null },
                    onDismiss = { dismissCount += 1 },
                    scannerOverride = scanner,
                    uriRouterOverride = router,
                    captureSnapshot = { createBitmap(64, 64, Bitmap.Config.ARGB_8888) },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_crop_scan").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("visual_lens_crop_scan").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_action_0").fetchSemanticsNodes().isNotEmpty()
        }

        // Disconnected: tapping Agent chip keeps sheet open, shows connection-required notice & Copy Link chip.
        composeRule.onNodeWithTag("visual_lens_action_0").assertIsDisplayed().performClick()
        assertEquals(0, dismissCount)
        assertTrue(openedProfiles.isEmpty())
        composeRule.onNodeWithTag("visual_lens_status")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.visual_lens_action_requires_connection))
        composeRule.onNodeWithTag("visual_lens_status_copy_link")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Connected: tapping Agent chip opens profile and dismisses VisualLensHost.
        connected = true
        composeRule.onNodeWithTag("visual_lens_action_0").performClick()
        assertEquals(listOf(agentId), openedProfiles)
        assertEquals(1, dismissCount)
    }

    @Test
    fun visualLensHost_recaptureReplacesSnapshotAndRecyclesOldBitmap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val firstBitmap = createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val secondBitmap = createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        var captureCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensHost(
                    host = host,
                    target = VisualLensSessionTarget.ViewportLens,
                    surfaceViewProvider = { null },
                    onDismiss = {},
                    captureSnapshot = {
                        captureCount += 1
                        if (captureCount == 1) firstBitmap else secondBitmap
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_crop_recapture").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, captureCount)
        assertFalse(firstBitmap.isRecycled)

        composeRule.onNodeWithTag("visual_lens_crop_recapture")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) { captureCount == 2 && firstBitmap.isRecycled }
        assertTrue(firstBitmap.isRecycled)
        assertFalse(secondBitmap.isRecycled)
    }

    @Test
    fun visualLensHost_translationErrorShowsLocalizedMessageWithRetryAndNeverRawException() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val scanner = VisualLensScanner(
            ocrEngine = VisualLensOcrEngine { "Hola residentes" },
            qrEngine = VisualLensQrEngine { null },
        )
        var translateAttempts = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                VisualLensHost(
                    host = host,
                    target = VisualLensSessionTarget.ViewportLens,
                    surfaceViewProvider = { null },
                    onDismiss = {},
                    scannerOverride = scanner,
                    captureSnapshot = { createBitmap(64, 64, Bitmap.Config.ARGB_8888) },
                    translateAdHoc = { _, _ ->
                        translateAttempts += 1
                        when (translateAttempts) {
                            1 -> ChatTranslationController.AdHocTranslationOutcome(
                                result = TranslationResult.Error("RAW_SECRET_MLKIT_STACKTRACE"),
                                isMeteredConnection = false,
                                wifiOnlyEnabled = true,
                                isLowStorage = false,
                            )

                            2 -> throw IllegalStateException("RAW_UNCAUGHT_TRANSLATION_BOOM")

                            else -> ChatTranslationController.AdHocTranslationOutcome(
                                result = TranslationResult.Translated(
                                    translatedText = "Hello residents",
                                    sourceLanguage = "es",
                                    targetLanguage = "en",
                                ),
                                isMeteredConnection = false,
                                wifiOnlyEnabled = true,
                                isLowStorage = false,
                            )
                        }
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_crop_scan").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("visual_lens_crop_scan").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_translate").fetchSemanticsNodes().isNotEmpty()
        }

        // Attempt 1: TranslationResult.Error -> localized error message, never raw string.
        composeRule.onNodeWithTag("visual_lens_translate").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_translation_error").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("visual_lens_translation_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.visual_lens_translation_error_failed))
        assertTrue(composeRule.onAllNodesWithText("RAW_SECRET_MLKIT_STACKTRACE", substring = true).fetchSemanticsNodes().isEmpty())

        // Attempt 2 via Retry chip: thrown exception -> localized error message, never e.message.
        composeRule.onNodeWithTag("visual_lens_translation_retry")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { translateAttempts == 2 }
        composeRule.onNodeWithTag("visual_lens_translation_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.visual_lens_translation_error_failed))
        assertTrue(composeRule.onAllNodesWithText("RAW_UNCAUGHT_TRANSLATION_BOOM", substring = true).fetchSemanticsNodes().isEmpty())

        // Attempt 3 via Retry chip: succeeds and displays translated text.
        composeRule.onNodeWithTag("visual_lens_translation_retry").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("visual_lens_translated_badge").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("visual_lens_extracted_text")
            .performScrollTo()
            .assertTextContains("Hello residents")
    }
}
