package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.Locale
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests for multi-tab Undo/Redo across Transform, Shape, Texture,
 * Features, Object flags, and Sale settings, per-object history isolation, offline cursor
 * consistency, and non-reversible action exclusion.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioUndoRedoComposeRobolectricTest {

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
    private fun setConnectionState(session: ViewerSession, state: ConnectionState) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        val stateFlow = stateField.get(session) as MutableStateFlow<ConnectionState>
        stateFlow.value = state
    }

    private fun configureConnectedSession(session: ViewerSession) {
        setConnectionState(session, ConnectionState.CONNECTED)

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

    private fun prim(
        localId: Long,
        parentId: Long = 0L,
        position: Vec3 = Vec3(128.0f, 64.0f, 22.0f),
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = parentId,
        position = position,
        scale = Vec3(1f, 1f, 1f),
        rotation = Quat.IDENTITY,
        textures = TextureEntry(
            FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
            emptyMap(),
        ),
    )

    @Test
    fun multiTabUndoRedoReplaysFlagsTextureAndFeaturesAndReportsEditKind() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            val obj = prim(localId = 501L)
            app.host.session.scene.putForTest(obj)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = obj,
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            // Initially Undo & Redo are disabled.
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").assertIsNotEnabled()

            // 1. Toggle Physical flag on Object tab.
            val _ = composeRule.onNodeWithTag("build_flag_physical").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertTrue(((app.host.session.scene.get(501L)?.updateFlags ?: 0L) and 0x1L) != 0L)
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Undo Object flags")

            // 2. Switch to Texture tab, change Repeat U to 3.00, and apply.
            val _ = composeRule.onNodeWithTag("build_multiselect_bar").performScrollTo()
            val _ = composeRule.onNodeWithTag("build_tab_texture").performScrollTo().performClick()
            composeRule.waitForIdle()
            val repU = composeRule.onNodeWithTag("build_repeat_u")
            val _ = repU.performScrollTo()
            repU.performTextClearance()
            repU.performTextInput("3.00")
            val _ = composeRule.onNodeWithTag("build_apply_texture").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(3f, app.host.session.scene.get(501L)?.textures?.default?.repeatU ?: 0f, 0.01f)
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Undo Texture")

            // 3. Switch to Features tab and enable Point Light.
            val _ = composeRule.onNodeWithTag("build_multiselect_bar").performScrollTo()
            val _ = composeRule.onNodeWithTag("build_tab_features").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("features_light_toggle").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertNotNull(app.host.session.scene.get(501L)?.light)
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Undo Features")

            // Undo 1: reverts Features (Point Light) and reports "Undid Features edit".
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").performClick()
            composeRule.waitForIdle()
            assertNull(app.host.session.scene.get(501L)?.light)
            val _ = composeRule.onNodeWithText("Undid Features edit").assertExists()
            val _ = composeRule.onNodeWithTag("build_studio_redo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Redo Features")
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertContentDescriptionEquals("Undo Texture")

            // Undo 2: reverts Texture (Repeat U back to 1.0) and reports "Undid Texture edit".
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").performClick()
            composeRule.waitForIdle()
            assertEquals(1f, app.host.session.scene.get(501L)?.textures?.default?.repeatU ?: 0f, 0.01f)
            val _ = composeRule.onNodeWithText("Undid Texture edit").assertExists()
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertContentDescriptionEquals("Undo Object flags")

            // Undo 3: reverts Object flags (Physical back to false) and reports "Undid Object flags edit".
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").performClick()
            composeRule.waitForIdle()
            assertEquals(0L, (app.host.session.scene.get(501L)?.updateFlags ?: 0L) and 0x1L)
            val _ = composeRule.onNodeWithText("Undid Object flags edit").assertExists()
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsNotEnabled()

            // Redo 1: reapplies Object flags and reports "Redid Object flags edit".
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").performClick()
            composeRule.waitForIdle()
            assertTrue(((app.host.session.scene.get(501L)?.updateFlags ?: 0L) and 0x1L) != 0L)
            val _ = composeRule.onNodeWithText("Redid Object flags edit").assertExists()

            // Redo 2: reapplies Texture.
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").performClick()
            composeRule.waitForIdle()
            assertEquals(3f, app.host.session.scene.get(501L)?.textures?.default?.repeatU ?: 0f, 0.01f)
            val _ = composeRule.onNodeWithText("Redid Texture edit").assertExists()

            // Redo 3: reapplies Features (Point Light).
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").performClick()
            composeRule.waitForIdle()
            assertNotNull(app.host.session.scene.get(501L)?.light)
            val _ = composeRule.onNodeWithText("Redid Features edit").assertExists()
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").assertIsNotEnabled()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun perObjectHistoryIsolationAndOfflineRollbackPreserveStackConsistency() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)

            val root = prim(localId = 600L, parentId = 0L)
            val child = prim(localId = 601L, parentId = 600L)
            app.host.session.scene.putForTest(root)
            app.host.session.scene.putForTest(child)

            var activeObj by mutableStateOf(root)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = activeObj,
                        initialTab = BuildStudioTab.OBJECT,
                        editLinkedEnabled = true,
                        onSelectObject = { activeObj = it },
                        onClose = {},
                    )
                }
            }

            // Edit root: toggle Phantom.
            val _ = composeRule.onNodeWithTag("build_flag_phantom").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Undo Object flags")

            // Step to child -> child has an independent empty history stack.
            val _ = composeRule.onNodeWithTag("build_edit_linked_next").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(601L, activeObj.localId)
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsNotEnabled()

            // Non-reversible Rez action on Create tab must not enter Undo history.
            val _ = composeRule.onNodeWithTag("build_tab_create").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_rez_box").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsNotEnabled()

            // Step back to root -> root's Undo history is still intact.
            val _ = composeRule.onNodeWithTag("build_edit_linked_prev").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(600L, activeObj.localId)
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Undo Object flags")

            // Transient disconnect (reconnecting) -> Undo must not drop history cursor.
            setConnectionState(app.host.session, ConnectionState.RECONNECTING)
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").performClick()
            composeRule.waitForIdle()
            assertTrue(((app.host.session.scene.get(600L)?.updateFlags ?: 0L) and 0x400L) != 0L)
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsEnabled()

            // Reconnect -> Undo now succeeds and reverts Phantom on root.
            setConnectionState(app.host.session, ConnectionState.CONNECTED)
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").performClick()
            composeRule.waitForIdle()
            assertEquals(0L, (app.host.session.scene.get(600L)?.updateFlags ?: 0L) and 0x400L)
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsNotEnabled()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }
}
