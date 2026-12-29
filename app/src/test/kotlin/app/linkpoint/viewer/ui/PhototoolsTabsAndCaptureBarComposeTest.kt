package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.DensityProfile
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoRecordingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PhototoolsTabsAndCaptureBarComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tabsDefaultToCaptureHideCameraWhenRigNullAndFallbackWhenRigClears() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var rig by mutableStateOf<CameraRig?>(CameraRig())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = rig,
                )
            }
        }

        // All 4 tabs present when cameraRig != null, defaulting to CAPTURE.
        val _ = composeRule.onNodeWithTag("phototools_tab_capture")
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_tab_environment")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_tab_look")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_tab_camera")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_backend_capability_chip").assertIsDisplayed()

        // Switch to CAMERA tab.
        val _ = composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_tab_camera").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_fov_slider").performScrollTo().assertIsDisplayed()

        // When cameraRig becomes null, CAMERA tab disappears and selection falls back to CAPTURE.
        rig = null
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phototools_tab_camera").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("phototools_tab_capture").assertIsSelected()
        val _ = composeRule.onNodeWithTag("phototools_backend_capability_chip").assertIsDisplayed()
    }

    @Test
    fun tabsRemainVisibleInLcarsLayoutPack() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val lcarsPack = LayoutPacks.ALL.first { it.key == "lcars" }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = lcarsPack) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = CameraRig(),
                )
            }
        }

        val _ = composeRule.onNodeWithTag("phototools_tab_capture").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("phototools_tab_environment").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("phototools_tab_look").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("phototools_tab_camera").assertIsDisplayed()
    }

    @Test
    fun pinnedPhotoCaptureBarStaysVisibleAndClickableAcrossAllTabsAndScrollOffsets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var capture2dClicks = 0
        var capture360Clicks = 0
        var uploadClicks = 0
        var hideHudClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                // Constrained height forces ENVIRONMENT and LOOK tab bodies to scroll.
                Box(modifier = Modifier.fillMaxWidth().height(380.dp)) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = CameraRig(),
                        captureMode = PhototoolsCaptureMode.PHOTO,
                        onCapture2d = { capture2dClicks++ },
                        onCapture360 = { capture360Clicks++ },
                        onUploadSnapshotToSl = { uploadClicks++ },
                        onHideHud = { hideHudClicks++ },
                    )
                }
            }
        }

        // Verify pinned capture bar works on CAPTURE tab with >= 48.dp touch targets.
        val _ = composeRule.onNodeWithTag("phototools_pinned_capture_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("phototools_capture_2d")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        val _ = composeRule.onNodeWithTag("phototools_capture_360")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_upload_sl")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("phototools_hide_hud")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Switch to ENVIRONMENT, scroll to bottom (weather chips), and trigger 360° Pano without scrolling back.
        val _ = composeRule.onNodeWithTag("phototools_tab_environment").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_weather_clear").performScrollTo()
        val _ = composeRule.onNodeWithTag("phototools_capture_360").assertIsDisplayed().performClick()

        // Switch to LOOK, scroll to bottom (SSR switch), and trigger Upload to SL without scrolling back.
        val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_ssr_switch").performScrollTo()
        val _ = composeRule.onNodeWithTag("phototools_upload_sl").assertIsDisplayed().performClick()

        // Switch to CAMERA, scroll to bottom (reset cam), and trigger Hide HUD without scrolling back.
        val _ = composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_reset_cam").performScrollTo()
        val _ = composeRule.onNodeWithTag("phototools_hide_hud").assertIsDisplayed().performClick()

        composeRule.waitForIdle()
        assertEquals(1, capture2dClicks)
        assertEquals(1, capture360Clicks)
        assertEquals(1, uploadClicks)
        assertEquals(1, hideHudClicks)
    }

    @Test
    fun pinnedVideoCaptureBarAndTimerStayReachableFromCameraTab() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var videoState by mutableStateOf(VideoRecordingSnapshot())
        var startClicks = 0
        var stopClicks = 0
        var hideHudClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.fillMaxWidth().height(380.dp)) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = CameraRig(),
                        captureMode = PhototoolsCaptureMode.VIDEO,
                        videoRecordingSupported = true,
                        videoRecordingState = videoState,
                        onStartVideoRecording = {
                            startClicks++
                            videoState = videoState.copy(
                                state = VideoRecordingState.RECORDING,
                                elapsedMs = 7_000L,
                            )
                        },
                        onStopVideoRecording = {
                            stopClicks++
                            videoState = videoState.copy(
                                state = VideoRecordingState.IDLE,
                                elapsedMs = 0L,
                            )
                        },
                        onHideHud = { hideHudClicks++ },
                    )
                }
            }
        }

        // Move to CAMERA tab and start/stop recording directly from pinned bar while viewing duration badge.
        val _ = composeRule.onNodeWithTag("phototools_tab_camera").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("phototools_reset_cam").performScrollTo()

        val _ = composeRule.onNodeWithTag("phototools_video_record_toggle")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, startClicks)
        val _ = composeRule.onNodeWithTag("phototools_video_timer", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals("00:07")

        val _ = composeRule.onNodeWithTag("phototools_video_record_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(1, stopClicks)

        val _ = composeRule.onNodeWithTag("phototools_hide_hud")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, hideHudClicks)
    }

    @Test
    fun lookTabGroupsStudioPortraitAndBackdropSeparatelyFromGlesQualityOverrides() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.renderBackendStatus.value = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.OPENGL_ES,
            activeBackend = RenderEngineBackend.OPENGL_ES,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        host.resetCinematicLook()
        val studioHeading = app.getString(R.string.world_phototools_studio_portrait_backdrop)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PhototoolsDrawer(
                    host = host,
                    cameraRig = null,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
        composeRule.waitForIdle()

        // Studio Portrait & Backdrop section groups heading, Isolate Self switch, and backdrop chips together.
        val studioSection = composeRule.onNodeWithTag("phototools_studio_portrait_section")
        val _ = studioSection.performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText(studioHeading).assertIsDisplayed()

        val isolateSwitch = composeRule.onNodeWithTag("phototools_isolate_self")
        val _ = isolateSwitch.performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        val _ = isolateSwitch.assertIsOn()
        assertTrue(host.cinematicLook.value.isolateSelfOnly)

        val _ = composeRule.onNodeWithTag("phototools_quality_overrides_note").performScrollTo()
        val greenBackdrop = composeRule.onNodeWithTag(
            "phototools_backdrop_${StudioBackdropMode.CHROMA_GREEN.name.lowercase()}",
        )
        val _ = greenBackdrop.performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(StudioBackdropMode.CHROMA_GREEN, host.cinematicLook.value.studioBackdrop)

        // Verify both controls are descendants of the dedicated studio section container,
        // distinct from the GLES-disabled Quality Overrides below.
        val _ = composeRule.onNode(
            hasTestTag("phototools_isolate_self") and hasAnyAncestor(hasTestTag("phototools_studio_portrait_section")),
        ).assertExists()
        val _ = composeRule.onNode(
            hasTestTag("phototools_backdrop_${StudioBackdropMode.CHROMA_GREEN.name.lowercase()}") and
                hasAnyAncestor(hasTestTag("phototools_studio_portrait_section")),
        ).assertExists()
        val _ = composeRule.onNodeWithTag("phototools_quality_overrides_note").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
    fun photoCaptureBarReflowsWithoutOverflowAt360dpAcrossComfortableUppercaseAndWinamp() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val testPacks = listOf(
            LayoutPacks.ALL.first { it.key == "swiss" },
            LayoutPacks.ALL.first { it.key == "lcars" }.copy(densityProfile = DensityProfile.COMFORTABLE),
            LayoutPacks.ALL.first { it.key == "winamp" }.copy(densityProfile = DensityProfile.COMFORTABLE),
        )
        var currentPack by mutableStateOf(testPacks.first())
        var capturing by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = currentPack) {
                Box(modifier = Modifier.width(360.dp).testTag("phototools_360_panel")) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = CameraRig(),
                        captureMode = PhototoolsCaptureMode.PHOTO,
                        capturing = capturing,
                    )
                }
            }
        }

        for (pack in testPacks) {
            currentPack = pack
            for (isCapturing in listOf(false, true)) {
                capturing = isCapturing
                composeRule.waitForIdle()
                val labelPrefix = "${pack.key}(capturing=$isCapturing)"
                assertControlFitsWithoutOverflow(
                    node = composeRule.onNodeWithTag("phototools_capture_2d"),
                    panelTag = "phototools_360_panel",
                    label = "$labelPrefix phototools_capture_2d",
                    minHeight = 48.dp,
                    expectTextLayout = true,
                )
                assertControlFitsWithoutOverflow(
                    node = composeRule.onNodeWithTag("phototools_capture_360"),
                    panelTag = "phototools_360_panel",
                    label = "$labelPrefix phototools_capture_360",
                    minHeight = 48.dp,
                    expectTextLayout = true,
                )
                assertControlFitsWithoutOverflow(
                    node = composeRule.onNodeWithTag("phototools_upload_sl"),
                    panelTag = "phototools_360_panel",
                    label = "$labelPrefix phototools_upload_sl",
                    minHeight = 48.dp,
                    expectTextLayout = true,
                )
            }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
    fun videoCaptureBarReflowsWithoutOverflowAt360dpAcrossIdleRecordingStoppingAndReplayArmed() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val winampComfortable = LayoutPacks.ALL
            .first { it.key == "winamp" }
            .copy(densityProfile = DensityProfile.COMFORTABLE)
        var videoState by mutableStateOf(VideoRecordingSnapshot(state = VideoRecordingState.IDLE))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = winampComfortable) {
                Box(modifier = Modifier.width(360.dp).testTag("phototools_360_panel")) {
                    PhototoolsDrawer(
                        host = host,
                        cameraRig = CameraRig(),
                        captureMode = PhototoolsCaptureMode.VIDEO,
                        videoRecordingSupported = true,
                        videoRecordingState = videoState,
                    )
                }
            }
        }

        val nonReplayStates = listOf(
            VideoRecordingSnapshot(state = VideoRecordingState.IDLE, elapsedMs = 0L),
            VideoRecordingSnapshot(state = VideoRecordingState.RECORDING, elapsedMs = 12_000L),
            VideoRecordingSnapshot(state = VideoRecordingState.STOPPING, elapsedMs = 12_000L),
        )
        for (snapshot in nonReplayStates) {
            videoState = snapshot
            composeRule.waitForIdle()
            val prefix = "video(${snapshot.state})"
            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_video_record_toggle"),
                panelTag = "phototools_360_panel",
                label = "$prefix phototools_video_record_toggle",
                minHeight = 48.dp,
                expectTextLayout = true,
            )
            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_video_timer", useUnmergedTree = true),
                panelTag = "phototools_360_panel",
                label = "$prefix phototools_video_timer",
                minHeight = null,
                expectTextLayout = true,
            )
            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_video_replay_toggle"),
                panelTag = "phototools_360_panel",
                label = "$prefix phototools_video_replay_toggle",
                minHeight = 48.dp,
                expectTextLayout = true,
            )
            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_hide_hud"),
                panelTag = "phototools_360_panel",
                label = "$prefix phototools_hide_hud",
                minHeight = 48.dp,
                expectTextLayout = false,
            )
        }

        // Replay-armed state: Replay Armed, Save Clip, and Hide HUD.
        videoState = VideoRecordingSnapshot(state = VideoRecordingState.ARMED_REPLAY)
        composeRule.waitForIdle()
        assertControlFitsWithoutOverflow(
            node = composeRule.onNodeWithTag("phototools_video_replay_toggle"),
            panelTag = "phototools_360_panel",
            label = "video(REPLAY_ARMED) phototools_video_replay_toggle",
            minHeight = 48.dp,
            expectTextLayout = true,
        )
        assertControlFitsWithoutOverflow(
            node = composeRule.onNodeWithTag("phototools_video_replay_save"),
            panelTag = "phototools_360_panel",
            label = "video(REPLAY_ARMED) phototools_video_replay_save",
            minHeight = 48.dp,
            expectTextLayout = true,
        )
        assertControlFitsWithoutOverflow(
            node = composeRule.onNodeWithTag("phototools_hide_hud"),
            panelTag = "phototools_360_panel",
            label = "video(REPLAY_ARMED) phototools_hide_hud",
            minHeight = 48.dp,
            expectTextLayout = false,
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
    fun environmentHeaderReflowsAndEnforces48dpTargetsAt360dpUnlockedAndRlvaLocked() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val winampComfortable = LayoutPacks.ALL
            .first { it.key == "winamp" }
            .copy(densityProfile = DensityProfile.COMFORTABLE)
        val expectedHeading = app.getString(R.string.world_phototools_section_eep_sky).uppercase()
        val prevRlvaEnabled = host.rlvaEnabled.value
        val lockSource = UUID.randomUUID()

        try {
            host.rlvaEnabled.value = false
            host.session.setRlvaEnabled(false)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = winampComfortable) {
                    Box(modifier = Modifier.width(360.dp).testTag("phototools_360_panel")) {
                        PhototoolsDrawer(
                            host = host,
                            cameraRig = CameraRig(),
                        )
                    }
                }
            }

            val _ = composeRule.onNodeWithTag("phototools_tab_environment").performClick()
            composeRule.waitForIdle()

            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithText(expectedHeading),
                panelTag = "phototools_360_panel",
                label = "env(unlocked) heading",
                minHeight = null,
                expectTextLayout = true,
            )
            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_my_environments"),
                panelTag = "phototools_360_panel",
                label = "env(unlocked) phototools_my_environments",
                minHeight = 48.dp,
                expectTextLayout = true,
            )
            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_open_eep_studio"),
                panelTag = "phototools_360_panel",
                label = "env(unlocked) phototools_open_eep_studio",
                minHeight = 48.dp,
                expectTextLayout = true,
            )

            // Enable RLVa @setenv=n lock and verify Locked (RLVa) chip still fits with >= 48dp height.
            host.session.setRlvaEnabled(true)
            val _ = host.session.rlva.processCommand(lockSource, "Collar", "@setenv=n")
            host.rlvaEnabled.value = true
            composeRule.waitForIdle()

            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_my_environments"),
                panelTag = "phototools_360_panel",
                label = "env(rlva_locked) phototools_my_environments",
                minHeight = 48.dp,
                expectTextLayout = true,
            )
            assertControlFitsWithoutOverflow(
                node = composeRule.onNodeWithTag("phototools_open_eep_studio"),
                panelTag = "phototools_360_panel",
                label = "env(rlva_locked) phototools_open_eep_studio",
                minHeight = 48.dp,
                expectTextLayout = true,
            )
        } finally {
            val _ = host.session.rlva.processCommand(lockSource, "Collar", "@clear")
            host.session.setRlvaEnabled(prevRlvaEnabled)
            host.rlvaEnabled.value = prevRlvaEnabled
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
    fun lookTabSectionTitleDoesNotCrowdOutBackendCapabilityBadgeAt360dp() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val prevStatus = host.renderBackendStatus.value
        val testPacks = listOf(
            LayoutPacks.ALL.first { it.key == "win95" },
            LayoutPacks.ALL.first { it.key == "winamp" }.copy(densityProfile = DensityProfile.COMFORTABLE),
        )
        var currentPack by mutableStateOf(testPacks.first())

        try {
            // ES 2.0 forces BackendCapabilityBadge("ES 3.0+") next to ThemedSectionTitle in Look tab.
            host.renderBackendStatus.value = RenderBackendStatus(
                requestedBackend = RenderEngineBackend.OPENGL_ES,
                activeBackend = RenderEngineBackend.OPENGL_ES,
                detectedGlesMajor = 2,
                detectedGlesMinor = 0,
            )

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = currentPack) {
                    Box(modifier = Modifier.width(360.dp).testTag("phototools_360_panel")) {
                        PhototoolsDrawer(
                            host = host,
                            cameraRig = null,
                        )
                    }
                }
            }

            val _ = composeRule.onNodeWithTag("phototools_tab_look").performClick()
            composeRule.waitForIdle()

            for (pack in testPacks) {
                currentPack = pack
                composeRule.waitForIdle()
                assertControlFitsWithoutOverflow(
                    node = composeRule.onNodeWithText("ES 3.0+"),
                    panelTag = "phototools_360_panel",
                    label = "${pack.key} ES 3.0+ badge",
                    minHeight = null,
                    expectTextLayout = true,
                )
                assertControlFitsWithoutOverflow(
                    node = composeRule.onNodeWithTag("phototools_reset_cinematic"),
                    panelTag = "phototools_360_panel",
                    label = "${pack.key} phototools_reset_cinematic",
                    minHeight = null,
                    expectTextLayout = true,
                )
            }
        } finally {
            host.renderBackendStatus.value = prevStatus
        }
    }

    private fun assertControlFitsWithoutOverflow(
        node: SemanticsNodeInteraction,
        panelTag: String,
        label: String,
        minHeight: Dp?,
        expectTextLayout: Boolean,
    ) {
        val _ = node.assertIsDisplayed()
        if (minHeight != null) {
            val _ = node.assertHeightIsAtLeast(minHeight)
        }
        val bounds = node.getUnclippedBoundsInRoot()
        val panelBounds = composeRule.onNodeWithTag(panelTag).getUnclippedBoundsInRoot()
        assertTrue(
            "$label should have positive width, got ${bounds.width}",
            bounds.width > 0.dp,
        )
        assertTrue(
            "$label left (${bounds.left}) should stay inside panel left (${panelBounds.left})",
            bounds.left >= panelBounds.left - 0.5.dp,
        )
        assertTrue(
            "$label right (${bounds.right}) should stay inside panel right (${panelBounds.right})",
            bounds.right <= panelBounds.right + 0.5.dp,
        )
        if (expectTextLayout) {
            val layoutResults = collectTextLayoutResults(node.fetchSemanticsNode())
            assertTrue("$label should expose at least one TextLayoutResult", layoutResults.isNotEmpty())
            for (layout in layoutResults) {
                assertFalse(
                    "$label text '${layout.layoutInput.text}' was ellipsized (size=${layout.size}, " +
                        "multiParagraphWidth=${layout.multiParagraph.width})",
                    (0 until layout.lineCount).any { layout.isLineEllipsized(it) },
                )
                assertFalse(
                    "$label text '${layout.layoutInput.text}' overflowed vertically (size=${layout.size})",
                    layout.didOverflowHeight,
                )
            }
        }
    }

    private fun collectTextLayoutResults(root: SemanticsNode): List<TextLayoutResult> {
        val results = mutableListOf<TextLayoutResult>()
        fun visit(node: SemanticsNode) {
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { action ->
                val _ = action.invoke(results)
            }
            for (child in node.children) {
                visit(child)
            }
        }
        visit(root)
        return results
    }
}
