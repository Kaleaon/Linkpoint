package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.BuildTransformClipboard
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.Locale
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests for Build Studio locale-aware decimal formatting, parsing,
 * and inline field validation across Object transform and Texture repeat inputs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioLocaleValidationComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var activeCircuit: Circuit? = null

    @After
    fun tearDown() {
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureConnectedSession(session: ViewerSession) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        val stateFlow = stateField.get(session) as MutableStateFlow<ConnectionState>
        stateFlow.value = ConnectionState.CONNECTED

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, UUID.randomUUID())

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, UUID.randomUUID())

        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = Circuit(
            scope = testScope,
            remote = InetSocketAddress("127.0.0.1", 9000),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuitField.set(session, activeCircuit)
    }

    private fun sampleObject(): SimObject = SimObject(
        localId = 42L,
        fullId = UUID.randomUUID(),
        position = Vec3(128.5f, 64.25f, 23f),
        scale = Vec3(1.5f, 1.5f, 0.75f),
        rotation = Quat.IDENTITY,
    )

    @Test
    fun objectTransformValidatesMalformedInputAndAcceptsCommaDecimalsUnderGermanLocale() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = sampleObject(),
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            // Initialized with comma decimal separator under Locale.GERMANY
            val posX = composeRule.onNodeWithTag("build_pos_x")
            val _ = posX.performScrollTo()
            val _ = posX.assertTextContains("128,500")

            // Malformed input blocks submission and surfaces inline error + error status banner
            posX.performTextReplacement("12,,5")
            val applyBtn = composeRule.onNodeWithTag("build_apply_transform")
            val _ = applyBtn.performScrollTo()
            val _ = applyBtn.performClick()
            composeRule.waitForIdle()

            val _ = posX.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
            val _ = composeRule.onNodeWithTag("build_status_error").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("build_status_success").assertDoesNotExist()

            // Editing the field clears its inline error immediately
            val _ = posX.performScrollTo()
            posX.performTextReplacement("129,750")
            composeRule.waitForIdle()
            val _ = posX.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

            // Valid comma decimal submits and shows success banner
            val _ = applyBtn.performScrollTo()
            val _ = applyBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_status_success").performScrollTo().assertIsDisplayed()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun textureRepeatValidatesMalformedInputAndAcceptsCommaDecimalsUnderFrenchLocale() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = sampleObject(),
                        initialTab = BuildStudioTab.TEXTURE,
                        onClose = {},
                    )
                }
            }

            val repU = composeRule.onNodeWithTag("build_repeat_u")
            val _ = repU.performScrollTo()
            val _ = repU.assertTextContains("1,00")

            // Malformed input blocks Apply Texture and surfaces inline error + error banner
            repU.performTextReplacement("abc")
            val applyTexBtn = composeRule.onNodeWithTag("build_apply_texture")
            val _ = applyTexBtn.performScrollTo()
            val _ = applyTexBtn.performClick()
            composeRule.waitForIdle()

            val _ = repU.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
            val _ = composeRule.onNodeWithTag("build_status_error").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("build_status_success").assertDoesNotExist()

            // Fixing with a valid comma decimal clears the error and succeeds
            val _ = repU.performScrollTo()
            repU.performTextReplacement("2,50")
            composeRule.waitForIdle()
            val _ = repU.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

            val _ = applyTexBtn.performScrollTo()
            val _ = applyTexBtn.performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_status_success").performScrollTo().assertIsDisplayed()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun transformCopyAndPasteCarriesValuesAcrossObjectsUnderGermanLocale() {
        val previousLocale = Locale.getDefault()
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        try {
            Locale.setDefault(Locale.GERMANY)
            app.host.buildTransformClipboard.value = BuildTransformClipboard()
            configureConnectedSession(app.host.session)

            val firstObject = SimObject(
                localId = 42L,
                fullId = UUID.randomUUID(),
                position = Vec3(128.5f, 64.25f, 23f),
                scale = Vec3(1.5f, 2.25f, 0.75f),
                rotation = Quat.fromEulerDegrees(xDeg = 15f, yDeg = 30f, zDeg = 45f),
            )
            val secondObject = SimObject(
                localId = 99L,
                fullId = UUID.randomUUID(),
                position = Vec3(10f, 20f, 30f),
                scale = Vec3(0.5f, 0.5f, 0.5f),
                rotation = Quat.IDENTITY,
            )
            var selected by mutableStateOf(firstObject)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = selected,
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            // Paste actions start disabled when clipboard is empty
            val _ = composeRule.onNodeWithTag("build_paste_pos").performScrollTo().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("build_paste_size").performScrollTo().assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("build_paste_rot").performScrollTo().assertIsNotEnabled()

            // Copy all three transform groups from first prim
            val _ = composeRule.onNodeWithTag("build_copy_pos").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_paste_pos").performScrollTo().assertIsEnabled()

            val _ = composeRule.onNodeWithTag("build_copy_size").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_paste_size").performScrollTo().assertIsEnabled()

            val _ = composeRule.onNodeWithTag("build_copy_rot").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_paste_rot").performScrollTo().assertIsEnabled()

            assertEquals(Vec3(128.5f, 64.25f, 23f), app.host.buildTransformClipboard.value.position)
            assertEquals(Vec3(1.5f, 2.25f, 0.75f), app.host.buildTransformClipboard.value.size)

            // Switch selection to second prim; fields reset while clipboard persists
            selected = secondObject
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("build_pos_x").performScrollTo().assertTextContains("10,000")
            val _ = composeRule.onNodeWithTag("build_size_x").performScrollTo().assertTextContains("0,500")
            val _ = composeRule.onNodeWithTag("build_rot_x").performScrollTo().assertTextContains("0,0")

            // Unapplied edit in Size X must survive pasting Position
            val sizeX = composeRule.onNodeWithTag("build_size_x")
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("3,250")
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("build_paste_pos").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_pos_x").performScrollTo().assertTextContains("128,500")
            val _ = composeRule.onNodeWithTag("build_pos_y").performScrollTo().assertTextContains("64,250")
            val _ = composeRule.onNodeWithTag("build_pos_z").performScrollTo().assertTextContains("23,000")
            val _ = sizeX.performScrollTo().assertTextContains("3,250")
            val _ = composeRule.onNodeWithTag("build_status_success").performScrollTo().assertIsDisplayed()

            // Paste Size and Rotation
            val _ = composeRule.onNodeWithTag("build_paste_size").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_size_x").performScrollTo().assertTextContains("1,500")
            val _ = composeRule.onNodeWithTag("build_size_y").performScrollTo().assertTextContains("2,250")
            val _ = composeRule.onNodeWithTag("build_size_z").performScrollTo().assertTextContains("0,750")

            val _ = composeRule.onNodeWithTag("build_paste_rot").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_rot_x").performScrollTo().assertTextContains("15,0")
            val _ = composeRule.onNodeWithTag("build_rot_y").performScrollTo().assertTextContains("30,0")
            val _ = composeRule.onNodeWithTag("build_rot_z").performScrollTo().assertTextContains("45,0")
            val _ = composeRule.onNodeWithTag("build_status_success").performScrollTo().assertIsDisplayed()
        } finally {
            app.host.buildTransformClipboard.value = BuildTransformClipboard()
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun transformCopyRejectsMalformedInputPreservesClipboardAndClearsOnLogout() {
        val previousLocale = Locale.getDefault()
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        try {
            Locale.setDefault(Locale.GERMANY)
            app.host.buildTransformClipboard.value = BuildTransformClipboard()
            configureConnectedSession(app.host.session)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = sampleObject(),
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            // Seed clipboard with valid position
            val _ = composeRule.onNodeWithTag("build_copy_pos").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(Vec3(128.5f, 64.25f, 23f), app.host.buildTransformClipboard.value.position)

            // Malformed input on Copy sets inline error, shows error banner, and preserves clipboard
            val posX = composeRule.onNodeWithTag("build_pos_x")
            val _ = posX.performScrollTo()
            posX.performTextReplacement("12,,5")
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("build_copy_pos").performScrollTo().performClick()
            composeRule.waitForIdle()

            val _ = posX.performScrollTo().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
            val _ = composeRule.onNodeWithTag("build_status_error").performScrollTo().assertIsDisplayed()
            assertEquals(Vec3(128.5f, 64.25f, 23f), app.host.buildTransformClipboard.value.position)

            // Pasting restores formatted value and clears the inline error
            val _ = composeRule.onNodeWithTag("build_paste_pos").performScrollTo().performClick()
            composeRule.waitForIdle()

            val _ = posX.performScrollTo().assertTextContains("128,500")
            val _ = posX.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
            val _ = composeRule.onNodeWithTag("build_status_success").performScrollTo().assertIsDisplayed()

            // Session logout resets the transform clipboard
            app.host.logout()
            assertEquals(BuildTransformClipboard(), app.host.buildTransformClipboard.value)
        } finally {
            app.host.buildTransformClipboard.value = BuildTransformClipboard()
            Locale.setDefault(previousLocale)
        }
    }
}
