package app.linkpoint.viewer.ui

import android.Manifest
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.UploadedAssetResult
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.BodyLandmark3D
import app.linkpoint.core.scene.BodyLandmarkType
import app.linkpoint.core.scene.CompiledPoseAnim
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceHeadEulerDeg
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.poser.POSER_HAND_POSE_OPTIONS
import app.linkpoint.viewer.ui.poser.PoseCaptureDialog
import app.linkpoint.viewer.ui.poser.PoseCaptureMode
import app.linkpoint.viewer.ui.poser.PoserPublishActions
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Behavioral Robolectric Compose UI tests for Avatar Poser Studio `.anim` publishing, local
 * `.anim` export gating, fee quote confirmation, and camera-permission-declined fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PoserDrawerPublishAndCaptureComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun poserDrawerDisplaysPublishExportCaptureAndGatesOnActiveBones() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 900.dp)) {
                    PoserDrawer(
                        host = host,
                        onClose = {},
                    )
                }
            }
        }

        // Capture Pose is always enabled; Publish Animation and Export .anim are disabled with no posed bones
        val _ = composeRule.onNodeWithTag("poser_capture_pose_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val _ = composeRule.onNodeWithTag("poser_publish_anim_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("poser_export_anim_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()

        // Selecting a built-in preset poses bones and enables both Publish Animation and Export .anim
        val _ = composeRule.onNodeWithTag("poser_preset_relaxed").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_publish_anim_button").performScrollTo().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("poser_export_anim_button").performScrollTo().assertIsEnabled()
    }

    @Test
    fun publishFlowShowsFeeQuoteConfirmationBeforeUploadAndPlaysInWorld() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        val animationsFolderId = UUID.randomUUID()
        val uploadedAssetId = UUID.randomUUID()
        var quoteRequests = 0
        var uploadCalls = 0
        var uploadedBytes: ByteArray? = null
        val playedIds = ArrayList<UUID>()

        val fakeActions = object : PoserPublishActions {
            override fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim = host.compileCurrentPoseAnim(options)

            override suspend fun requestAnimationUploadQuote(
                name: String,
                description: String,
            ): AssetUploadQuote {
                quoteRequests++
                return AssetUploadQuote(
                    assetType = "animation",
                    inventoryType = "animation",
                    assetTypeCode = 20,
                    invTypeCode = 19,
                    folderId = animationsFolderId,
                    name = name,
                    description = description,
                    nextOwnerMask = 581632,
                    uploaderUrl = "https://example.invalid/upload",
                    uploadPrice = 10,
                )
            }

            override suspend fun uploadAnimationAsset(
                name: String,
                animBytes: ByteArray,
                description: String,
                quote: AssetUploadQuote,
            ): UploadedAssetResult {
                uploadCalls++
                uploadedBytes = animBytes
                return UploadedAssetResult(
                    assetId = uploadedAssetId,
                    inventoryItemId = UUID.randomUUID(),
                    folderId = animationsFolderId,
                )
            }

            override fun finishPublish(assetId: UUID, playInWorld: Boolean) {
                if (playInWorld) {
                    host.setAvatarPoserEnabled(false)
                    playedIds += assetId
                }
            }
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 900.dp)) {
                    PoserDrawer(
                        host = host,
                        onClose = {},
                        publishActionsOverride = fakeActions,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("poser_preset_wave").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(host.avatarPoseState.value.enabled)

        // Open Publish Animation dialog and request quote
        val _ = composeRule.onNodeWithTag("poser_publish_anim_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_publish_request_quote_button").performClick()
        composeRule.waitForIdle()

        // Fee quote confirmation must appear BEFORE upload is invoked
        assertEquals(1, quoteRequests)
        assertEquals(0, uploadCalls)
        val _ = composeRule.onNodeWithTag("poser_publish_fee_confirm_section").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_publish_quoted_fee_text")
            .assertIsDisplayed()
            .assertTextContains("L$ 10", substring = true)

        // Confirm upload
        val _ = composeRule.onNodeWithTag("poser_publish_confirm_upload_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, uploadCalls)
        val payload = uploadedBytes
        assertTrue("Uploaded payload must be non-empty", payload != null && payload.isNotEmpty())
        val decoded = AnimDecoder.decode(payload!!)
        assertEquals(4, decoded.basePriority)
        assertTrue(decoded.loop)

        // Post-upload playback disables local selfPoserOverrides and plays the uploaded asset
        assertFalse(host.avatarPoseState.value.enabled)
        assertEquals(listOf(uploadedAssetId), playedIds)
    }

    @Test
    fun decliningCameraOrMissingHardwareKeepsPickPhotoAndPoserWorking() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 900.dp)) {
                    PoserDrawer(
                        host = host,
                        onClose = {},
                        hasCameraHardwareOverride = false,
                        cameraPermissionGrantedOverride = false,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("poser_capture_pose_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_capture_dialog_body").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()

        // Shows friendly unavailable/fallback message without crashing, and Pick Photo stays enabled
        val _ = composeRule.onNodeWithTag("poser_capture_status_message").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_capture_pick_photo_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()

        // Dismiss dialog and verify sliders/presets/export still work cleanly
        val _ = composeRule.onNodeWithTag("poser_capture_cancel_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_preset_heroic").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_export_anim_button").performScrollTo().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("poser_publish_anim_button").performScrollTo().assertIsEnabled()
    }

    @Test
    fun faceCaptureModeDefaultsToFrontCameraMirrorsExpressionAndSupportsUndoRedo() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        var observedMode: PoseCaptureMode? = null
        var observedFrontCamera: Boolean? = null

        val fakeFaceFrame = FaceCaptureFrame(
            blendshapes = mapOf(
                "mouthSmileLeft" to 0.9f,
                "mouthSmileRight" to 0.9f,
                "eyeBlinkLeft" to 1.0f,
                "jawOpen" to 0.4f,
            ),
            headEulerDeg = FaceHeadEulerDeg(pitchDeg = -4f, yawDeg = 12f, rollDeg = 5f),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 900.dp)) {
                    PoserDrawer(
                        host = host,
                        onClose = {},
                        hasCameraHardwareOverride = true,
                        cameraPermissionGrantedOverride = true,
                        liveFaceFrameOverride = fakeFaceFrame,
                        liveCameraPreviewOverride = { mode, useFront ->
                            observedMode = mode
                            observedFrontCamera = useFront
                        },
                    )
                }
            }
        }

        // Apply a body preset first so we verify Face Capture merges without erasing body limbs
        val _ = composeRule.onNodeWithTag("poser_preset_wave").performScrollTo().performClick()
        composeRule.waitForIdle()
        val bodyShoulderBefore = host.avatarPoseState.value.rotations["mShoulderRight"]
        assertTrue(bodyShoulderBefore != null)

        // Open Capture Pose dialog and switch to Face mode
        val _ = composeRule.onNodeWithTag("poser_capture_pose_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_mode_face").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Face mode defaults to Front Camera; verify camera toggle switches between Front and Back
        val _ = composeRule.onNodeWithTag("poser_capture_camera_switch_button")
            .assertIsDisplayed()
            .assertTextContains("Front", substring = true)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_camera_switch_button")
            .assertTextContains("Back", substring = true)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_camera_switch_button")
            .assertTextContains("Front", substring = true)

        // Start Live Camera preview and capture the mirrored face frame
        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()
        assertEquals(PoseCaptureMode.FACE, observedMode)
        assertEquals(true, observedFrontCamera)

        val _ = composeRule.onNodeWithTag("poser_capture_frame_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        // Verify mirrored facial capture updated Bento face joints while preserving body shoulder
        val afterCapture = host.avatarPoseState.value
        assertEquals(bodyShoulderBefore, afterCapture.rotations["mShoulderRight"])
        assertTrue("Front camera mirror should map left blink to right eyelid", (afterCapture.rotations["mFaceEyeLidUpperRight"]?.pitchDeg ?: 0f) > 15f)
        assertTrue("Face capture should populate Bento position offsets", (afterCapture.positions["mFaceLipCornerLeft"]?.z ?: 0f) > 0.004f)
        assertEquals(-12f, afterCapture.rotations["mHead"]!!.yawDeg, 0.2f)

        // Verify Bento Face group is selectable in Poser Drawer
        val _ = composeRule.onNodeWithTag("poser_group_face").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_joint_mFaceJaw").performScrollTo().assertIsDisplayed()

        // Verify Undo and Redo in Poser Drawer header revert and restore the face capture
        val _ = composeRule.onNodeWithTag("poser_undo_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertTrue("Undo should clear face capture position offsets", host.avatarPoseState.value.positions.isEmpty())
        assertEquals(bodyShoulderBefore, host.avatarPoseState.value.rotations["mShoulderRight"])

        val _ = composeRule.onNodeWithTag("poser_redo_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertTrue("Redo should restore face capture position offsets", (host.avatarPoseState.value.positions["mFaceLipCornerLeft"]?.z ?: 0f) > 0.004f)
    }

    @Test
    fun publishDialogEmoteFallbackSelectorCompilesIntoAnimHeader() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        var capturedEmote = ""
        val fakeActions = object : PoserPublishActions {
            override fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim {
                capturedEmote = options.emoteName
                return host.compileCurrentPoseAnim(options)
            }

            override suspend fun requestAnimationUploadQuote(name: String, description: String): AssetUploadQuote = AssetUploadQuote(
                assetType = "animation",
                inventoryType = "animation",
                assetTypeCode = 20,
                invTypeCode = 19,
                folderId = UUID.randomUUID(),
                name = name,
                description = description,
                nextOwnerMask = 581632,
                uploaderUrl = "https://example.invalid/upload",
                uploadPrice = 10,
            )

            override suspend fun uploadAnimationAsset(
                name: String,
                animBytes: ByteArray,
                description: String,
                quote: AssetUploadQuote,
            ): UploadedAssetResult = UploadedAssetResult(
                assetId = UUID.randomUUID(),
                inventoryItemId = UUID.randomUUID(),
                folderId = quote.folderId,
            )

            override fun finishPublish(assetId: UUID, playInWorld: Boolean) {}
        }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 900.dp)) {
                    PoserDrawer(
                        host = host,
                        onClose = {},
                        publishActionsOverride = fakeActions,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("poser_preset_relaxed").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_publish_anim_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_publish_emote_express_smile").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_publish_request_quote_button").performClick()
        composeRule.waitForIdle()

        assertEquals("express_smile", capturedEmote)
    }

    @Test
    fun publishDialogPreservesFormFieldsAndConfirmFeeQuoteAcrossStateRestoration() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        val animationsFolderId = UUID.randomUUID()
        val uploadedAssetId = UUID.randomUUID()
        val compiledOptionsHistory = ArrayList<PoseAnimExportOptions>()
        var uploadCalls = 0

        val fakeActions = object : PoserPublishActions {
            override fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim {
                compiledOptionsHistory += options
                return host.compileCurrentPoseAnim(options)
            }

            override suspend fun requestAnimationUploadQuote(
                name: String,
                description: String,
            ): AssetUploadQuote = AssetUploadQuote(
                assetType = "animation",
                inventoryType = "animation",
                assetTypeCode = 20,
                invTypeCode = 19,
                folderId = animationsFolderId,
                name = name,
                description = description,
                nextOwnerMask = 581632,
                uploaderUrl = "https://example.invalid/upload",
                uploadPrice = 10,
            )

            override suspend fun uploadAnimationAsset(
                name: String,
                animBytes: ByteArray,
                description: String,
                quote: AssetUploadQuote,
            ): UploadedAssetResult {
                uploadCalls++
                return UploadedAssetResult(
                    assetId = uploadedAssetId,
                    inventoryItemId = UUID.randomUUID(),
                    folderId = animationsFolderId,
                )
            }

            override fun finishPublish(assetId: UUID, playInWorld: Boolean) {}
        }

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 900.dp)) {
                    PoserDrawer(
                        host = host,
                        onClose = {},
                        publishActionsOverride = fakeActions,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("poser_preset_wave").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_publish_anim_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Mutate name, priority, loop, ease-in/out sliders, hand pose, and emote
        composeRule.onNodeWithTag("poser_publish_name_input").performTextClearance()
        composeRule.onNodeWithTag("poser_publish_name_input").performTextInput("Moonwalk Pose")
        val _ = composeRule.onNodeWithTag("poser_publish_priority_6").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("poser_publish_loop_switch").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("poser_publish_ease_in_step_inc").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("poser_publish_ease_out_step_inc").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("poser_publish_ease_out_step_inc").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("poser_publish_hand_pose_3").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("poser_publish_emote_express_smile").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Advance to ConfirmFee
        val _ = composeRule.onNodeWithTag("poser_publish_request_quote_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_publish_fee_confirm_section").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_publish_quoted_fee_text")
            .assertIsDisplayed()
            .assertTextContains("L$ 10", substring = true)
            .assertTextContains("Moonwalk Pose", substring = true)
        assertEquals(1, compiledOptionsHistory.size)

        // Simulate configuration change / activity recreation
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        // Publish dialog must stay open on ConfirmFee without auto-uploading, and re-compile from saved options
        assertEquals(0, uploadCalls)
        assertEquals(2, compiledOptionsHistory.size)
        val restoredOptions = compiledOptionsHistory.last()
        assertEquals(6, restoredOptions.priority)
        assertFalse(restoredOptions.loop)
        assertEquals(0.4f, restoredOptions.easeInSec, 0.05f)
        assertEquals(0.5f, restoredOptions.easeOutSec, 0.05f)
        assertEquals(3, restoredOptions.handPose)
        assertEquals("express_smile", restoredOptions.emoteName)

        val _ = composeRule.onNodeWithTag("poser_publish_fee_confirm_section").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_publish_quoted_fee_text")
            .assertIsDisplayed()
            .assertTextContains("L$ 10", substring = true)
            .assertTextContains("Moonwalk Pose", substring = true)

        // Step back to Configure and verify all edited form values survived restoration
        val _ = composeRule.onNodeWithTag("poser_publish_cancel_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_publish_name_input")
            .performScrollTo()
            .assertTextContains("Moonwalk Pose", substring = true)
        val _ = composeRule.onNodeWithTag("poser_publish_priority_6").performScrollTo().assertIsSelected()
        val _ = composeRule.onNodeWithTag("poser_publish_loop_switch").performScrollTo().assertIsOff()
        val _ = composeRule.onNodeWithTag("poser_publish_ease_in_value_pill")
            .performScrollTo()
            .assertTextContains("0.4s", substring = true)
        val _ = composeRule.onNodeWithTag("poser_publish_ease_out_value_pill")
            .performScrollTo()
            .assertTextContains("0.5s", substring = true)
        val _ = composeRule.onNodeWithTag("poser_publish_hand_pose_3").performScrollTo().assertIsSelected()
        val _ = composeRule.onNodeWithTag("poser_publish_emote_express_smile").performScrollTo().assertIsSelected()
    }

    @Test
    fun publishDialogFallsBackToConfigureWithoutChargingWhenInterruptedDuringQuoting() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        val pendingQuote = CompletableDeferred<AssetUploadQuote>()
        var uploadCalls = 0

        val fakeActions = object : PoserPublishActions {
            override fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim = host.compileCurrentPoseAnim(options)

            override suspend fun requestAnimationUploadQuote(
                name: String,
                description: String,
            ): AssetUploadQuote = pendingQuote.await()

            override suspend fun uploadAnimationAsset(
                name: String,
                animBytes: ByteArray,
                description: String,
                quote: AssetUploadQuote,
            ): UploadedAssetResult {
                uploadCalls++
                return UploadedAssetResult(
                    assetId = UUID.randomUUID(),
                    inventoryItemId = UUID.randomUUID(),
                    folderId = quote.folderId,
                )
            }

            override fun finishPublish(assetId: UUID, playInWorld: Boolean) {}
        }

        val registryState = mutableStateOf(SaveableStateRegistry(null) { true })
        val mountedState = mutableStateOf(true)
        composeRule.setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registryState.value) {
                if (mountedState.value) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        Box(modifier = Modifier.size(412.dp, 900.dp)) {
                            PoserDrawer(
                                host = host,
                                onClose = {},
                                publishActionsOverride = fakeActions,
                            )
                        }
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("poser_preset_relaxed").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_publish_anim_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("poser_publish_name_input").performTextClearance()
        composeRule.onNodeWithTag("poser_publish_name_input").performTextInput("Interrupted Pose")
        val _ = composeRule.onNodeWithTag("poser_publish_priority_5").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Pause auto-advance while the indeterminate Quoting spinner is active
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("poser_publish_request_quote_button").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("poser_publish_quoting_indicator").assertIsDisplayed()

        // Simulate rotation interrupting in-flight quoting: save state, dispose, and restore into a fresh registry
        val savedState = composeRule.runOnUiThread {
            val saved = registryState.value.performSave()
            mountedState.value = false
            saved
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnUiThread {
            registryState.value = SaveableStateRegistry(savedState) { true }
            mountedState.value = true
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        // Must return to Configure with form inputs intact and never trigger upload
        assertEquals(0, uploadCalls)
        composeRule.onNodeWithTag("poser_publish_quoting_indicator").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("poser_publish_request_quote_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_publish_name_input")
            .performScrollTo()
            .assertTextContains("Interrupted Pose", substring = true)
        val _ = composeRule.onNodeWithTag("poser_publish_priority_5").performScrollTo().assertIsSelected()
    }

    @Test
    fun captureDialogPreservesLiveCameraFrontToggleAndStatusAcrossRestorationAndMirrorsBodyCapture() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetAvatarPose()

        var observedFrontCamera: Boolean? = null
        var onLandmarksCallback: ((Map<BodyLandmarkType, BodyLandmark3D>) -> Unit)? = null
        var onErrorCallback: ((Throwable) -> Unit)? = null

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.size(412.dp, 900.dp)) {
                    PoserDrawer(
                        host = host,
                        onClose = {},
                        hasCameraHardwareOverride = true,
                        cameraPermissionGrantedOverride = true,
                        liveCameraPreviewOverride = { _, useFront ->
                            observedFrontCamera = useFront
                        },
                        onLiveCaptureCallbacksReadyOverride = { onLandmarks, onError ->
                            onLandmarksCallback = onLandmarks
                            onErrorCallback = onError
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Open Capture Pose dialog from PoserDrawer so showCaptureDialog persistence is also exercised
        val _ = composeRule.onNodeWithTag("poser_capture_pose_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Switch body capture to Front Camera and activate Live Camera
        val _ = composeRule.onNodeWithTag("poser_capture_camera_switch_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("Back", substring = true)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_camera_switch_button")
            .assertTextContains("Front", substring = true)

        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()
        assertEquals(true, observedFrontCamera)

        // Surface a status message before rotation
        composeRule.runOnUiThread {
            onErrorCallback?.invoke(IllegalStateException("Low light warning"))
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_status_message")
            .assertIsDisplayed()
            .assertTextContains("Low light warning", substring = true)

        // Simulate configuration change
        observedFrontCamera = null
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        // Verify dialog stayed open and liveCameraActive, useFrontCamera, and statusMessage all survived
        assertEquals(true, observedFrontCamera)
        val _ = composeRule.onNodeWithTag("poser_capture_dialog_body").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_capture_camera_switch_button")
            .assertIsDisplayed()
            .assertTextContains("Front", substring = true)
        val _ = composeRule.onNodeWithTag("poser_capture_frame_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("poser_capture_status_message")
            .assertIsDisplayed()
            .assertTextContains("Low light warning", substring = true)

        // Deliver asymmetric arm landmarks (left arm raised, right arm neutral) and capture from front camera.
        // With mirrorCamera = true, the raised left arm must mirror onto the avatar's right arm.
        val sampleLandmarks = mapOf(
            BodyLandmarkType.LEFT_SHOULDER to BodyLandmark3D(-0.2f, 0.5f, 0f, 0.95f),
            BodyLandmarkType.RIGHT_SHOULDER to BodyLandmark3D(0.2f, 0.5f, 0f, 0.95f),
            BodyLandmarkType.LEFT_ELBOW to BodyLandmark3D(-0.2f, 0.9f, 0f, 0.95f),
            BodyLandmarkType.RIGHT_ELBOW to BodyLandmark3D(0.2f, 0.2f, 0f, 0.95f),
            BodyLandmarkType.LEFT_WRIST to BodyLandmark3D(-0.2f, 1.2f, 0f, 0.95f),
            BodyLandmarkType.RIGHT_WRIST to BodyLandmark3D(0.2f, 0.0f, 0f, 0.95f),
            BodyLandmarkType.LEFT_HIP to BodyLandmark3D(-0.12f, 0.0f, 0f, 0.95f),
            BodyLandmarkType.RIGHT_HIP to BodyLandmark3D(0.12f, 0.0f, 0f, 0.95f),
        )
        composeRule.runOnUiThread {
            onLandmarksCallback?.invoke(sampleLandmarks)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("poser_capture_status_message").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("poser_capture_frame_button")
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertTrue("Front-camera body capture must apply avatar pose", host.avatarPoseState.value.enabled)
        assertNotNull(host.avatarPoseState.value.rotations["mShoulderRight"])
    }

    @Test
    fun captureDialogPassesMirrorCameraTrueWhenCapturingFromFrontCamera() {
        var onLandmarksCallback: ((Map<BodyLandmarkType, BodyLandmark3D>) -> Unit)? = null
        var capturedMirrorFlag: Boolean? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PoseCaptureDialog(
                    onLandmarksCaptured = { _, mirrorCamera ->
                        capturedMirrorFlag = mirrorCamera
                    },
                    onDismiss = {},
                    hasCameraHardwareOverride = true,
                    cameraPermissionGrantedOverride = true,
                    liveCameraPreviewOverride = { _, _ -> },
                    onLiveCaptureCallbacksReady = { onLandmarks, _ ->
                        onLandmarksCallback = onLandmarks
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("poser_capture_camera_switch_button").performClick()
        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()

        composeRule.runOnUiThread {
            onLandmarksCallback?.invoke(
                mapOf(
                    BodyLandmarkType.LEFT_SHOULDER to BodyLandmark3D(-0.2f, 0.5f, 0f, 0.95f),
                    BodyLandmarkType.RIGHT_SHOULDER to BodyLandmark3D(0.2f, 0.5f, 0f, 0.95f),
                ),
            )
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_capture_frame_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(true, capturedMirrorFlag)
    }

    @Test
    fun captureDialogSurfacesMlKitFrameFailureWithLocalizedFallbackAndClearsOnValidFrame() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val expectedFallback = app.getString(R.string.world_poser_capture_detection_failed)

        var onLandmarksCallback: ((Map<BodyLandmarkType, BodyLandmark3D>) -> Unit)? = null
        var onErrorCallback: ((Throwable) -> Unit)? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PoseCaptureDialog(
                    onLandmarksCaptured = { _, _ -> },
                    onDismiss = {},
                    hasCameraHardwareOverride = true,
                    cameraPermissionGrantedOverride = true,
                    liveCameraPreviewOverride = { _, _ -> },
                    onLiveCaptureCallbacksReady = { onLandmarks, onError ->
                        onLandmarksCallback = onLandmarks
                        onErrorCallback = onError
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()

        // Blank exception message must fall back to the localized error resource
        composeRule.runOnUiThread {
            onErrorCallback?.invoke(RuntimeException(""))
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_status_message")
            .assertIsDisplayed()
            .assertTextContains(expectedFallback, substring = true)

        // Rapid consecutive error inside throttle window must not overwrite the active error
        composeRule.runOnUiThread {
            onErrorCallback?.invoke(RuntimeException("Throttled duplicate error"))
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_status_message")
            .assertIsDisplayed()
            .assertTextContains(expectedFallback, substring = true)

        // Valid landmark frame clears the error and resets throttle
        val validFrame = mapOf(
            BodyLandmarkType.NOSE to BodyLandmark3D(0f, 0.7f, 0f, 0.99f),
            BodyLandmarkType.LEFT_SHOULDER to BodyLandmark3D(-0.2f, 0.5f, 0f, 0.99f),
            BodyLandmarkType.RIGHT_SHOULDER to BodyLandmark3D(0.2f, 0.5f, 0f, 0.99f),
        )
        composeRule.runOnUiThread {
            onLandmarksCallback?.invoke(validFrame)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("poser_capture_status_message").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("poser_capture_frame_button").assertIsEnabled()

        // Subsequent error after a valid frame is reported immediately
        composeRule.runOnUiThread {
            onErrorCallback?.invoke(IllegalStateException("ML Kit detector error"))
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("poser_capture_status_message")
            .assertIsDisplayed()
            .assertTextContains("ML Kit detector error", substring = true)
    }

    @Test
    fun poserPublishHandPoseAndErrorStringsExistInAllElevenLocales() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        for (option in POSER_HAND_POSE_OPTIONS) {
            val resolved = app.getString(option.labelRes)
            assertTrue("HandPoseOption(${option.id}) labelRes must resolve to non-blank text", resolved.isNotBlank())
        }

        val requiredKeys = setOf(
            "world_poser_capture_detection_failed",
            "world_poser_publish_default_name",
            "world_poser_publish_error_compile",
            "world_poser_publish_error_quote",
            "world_poser_publish_error_upload",
            "world_poser_publish_hand_pose_fist",
            "world_poser_publish_hand_pose_open_palm",
            "world_poser_publish_hand_pose_peace",
            "world_poser_publish_hand_pose_point",
            "world_poser_publish_hand_pose_relaxed",
            "world_poser_publish_hand_pose_spread",
        )
        val expectedLocaleDirs = listOf(
            "values",
            "values-ar",
            "values-de",
            "values-es",
            "values-fr",
            "values-it",
            "values-ja",
            "values-ko",
            "values-pt-rBR",
            "values-ru",
            "values-zh-rCN",
        )
        val resRoot = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()

        for (localeDir in expectedLocaleDirs) {
            val xmlFile = File(resRoot, "$localeDir/strings_world.xml")
            assertTrue("Missing $xmlFile", xmlFile.isFile)
            val doc = factory.newDocumentBuilder().parse(xmlFile)
            val nodes = doc.getElementsByTagName("string")
            val presentKeys = HashSet<String>(nodes.length)
            for (i in 0 until nodes.length) {
                val name = nodes.item(i).attributes?.getNamedItem("name")?.nodeValue
                val text = nodes.item(i).textContent?.trim().orEmpty()
                if (!name.isNullOrEmpty() && text.isNotEmpty()) {
                    presentKeys += name
                }
            }
            val missing = requiredKeys - presentKeys
            assertTrue("Locale $localeDir/strings_world.xml missing keys: $missing", missing.isEmpty())
        }
    }

    @Test
    fun poseCaptureDialogPermanentDenialOpensSettingsAndAutoResumesLiveCapture() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)

        val fakeLifecycleOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        fakeLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

        var livePreviewOpened = false

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    PoseCaptureDialog(
                        onLandmarksCaptured = { _, _ -> },
                        onDismiss = {},
                        hasCameraHardwareOverride = true,
                        hasRequestedCameraPermission = { true },
                        markCameraPermissionRequested = {},
                        liveCameraPreviewOverride = { _, _ -> livePreviewOpened = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("camera_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.camera_permission_recovery_pose_title)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("camera_permission_open_settings_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), started.data)
        assertFalse(livePreviewOpened)

        composeRule.runOnIdle {
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
            fakeLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertTrue("Live camera preview should auto-resume after Settings grant", livePreviewOpened)
    }

    @Test
    fun poseCaptureDialogRecoveryDismissShowsDeniedMessageAndKeepsPickPhotoUsable() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PoseCaptureDialog(
                    onLandmarksCaptured = { _, _ -> },
                    onDismiss = {},
                    hasCameraHardwareOverride = true,
                    hasRequestedCameraPermission = { true },
                    markCameraPermissionRequested = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_capture_live_camera_button").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("camera_permission_recovery_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("camera_permission_dismiss_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("poser_capture_status_message")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.world_poser_capture_camera_denied))
        val _ = composeRule.onNodeWithTag("poser_capture_pick_photo_button")
            .assertIsDisplayed()
            .assertIsEnabled()
    }
}
