package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ScreenSubViewRegistry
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
 * Behavioral Robolectric Compose tests for the Build Studio Align tab, quick Align jump action
 * in `build_multiselect_bar`, multi-object batch Undo/Redo, locked object skipping, and >= 48dp
 * touch targets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioAlignComposeRobolectricTest {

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
    private fun configureConnectedSession(session: ViewerSession, agentId: UUID = UUID.randomUUID()) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, agentId)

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

    @Suppress("UNCHECKED_CAST")
    private fun setObjectProperties(session: ViewerSession, props: Map<UUID, ObjectInspectInfo>) {
        val field = ViewerSession::class.java.getDeclaredField("_objectProperties")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<Map<UUID, ObjectInspectInfo>>).value = props
    }

    private fun prim(
        localId: Long,
        parentId: Long = 0L,
        position: Vec3 = Vec3(100f, 100f, 25f),
        scale: Vec3 = Vec3(2f, 2f, 2f),
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = parentId,
        position = position,
        scale = scale,
        rotation = Quat.IDENTITY,
        textures = TextureEntry(
            FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
            emptyMap(),
        ),
    )

    @Test
    fun singleSelectionDisablesAlignActionsAndShowsGuidance() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            val single = prim(localId = 101L)
            app.host.session.scene.putForTest(single)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = single,
                        selectedLocalIds = listOf(single.localId),
                        initialTab = BuildStudioTab.ALIGN,
                        onClose = {},
                    )
                }
            }

            composeRule.onNodeWithTag("build_bar_align").assertDoesNotExist()
            val _ = composeRule.onNodeWithTag("build_align_single_guidance").assertExists()
            val _ = composeRule.onNodeWithTag("build_align_edge_min").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("build_align_edge_center").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("build_align_edge_max").assertIsNotEnabled()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun quickAlignJumpFlushUndoAndRedoWorkEndToEndWithMinTouchTargets() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            val p1 = prim(localId = 201L, position = Vec3(10f, 50f, 25f), scale = Vec3(2f, 2f, 2f)) // [9, 11]
            val p2 = prim(localId = 202L, position = Vec3(20f, 50f, 25f), scale = Vec3(2f, 2f, 2f)) // [19, 21]
            val p3 = prim(localId = 203L, position = Vec3(30f, 50f, 25f), scale = Vec3(2f, 2f, 2f)) // [29, 31]
            app.host.session.scene.putForTest(p1)
            app.host.session.scene.putForTest(p2)
            app.host.session.scene.putForTest(p3)

            var selectedTab: BuildStudioTab? = null
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = p3,
                        selectedLocalIds = listOf(201L, 202L, 203L),
                        initialTab = BuildStudioTab.OBJECT,
                        onSelectTab = { selectedTab = it },
                        onClose = {},
                    )
                }
            }

            // Quick Align button appears in build_multiselect_bar and meets 48dp height.
            val _ = composeRule.onNodeWithTag("build_bar_align")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            assertEquals(BuildStudioTab.ALIGN, selectedTab)
            assertEquals("align", app.host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD))

            // Verify >= 48dp touch targets on mode chips, axis buttons, and edge actions.
            val _ = composeRule.onNodeWithTag("build_align_mode_flush").assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_align_mode_stack").assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_align_mode_distribute").assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_align_axis_x").assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_align_axis_y").assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_align_axis_z").assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_align_edge_max").assertHeightIsAtLeast(48.dp)

            // Execute Flush + X + Max -> p1 & p2 snap to x=30 (matching p3's maxX=31).
            val _ = composeRule.onNodeWithTag("build_align_edge_max").performScrollTo().performClick()
            composeRule.waitForIdle()

            assertEquals(30f, app.host.session.scene.get(201L)?.position?.x ?: 0f, 1e-3f)
            assertEquals(30f, app.host.session.scene.get(202L)?.position?.x ?: 0f, 1e-3f)
            assertEquals(30f, app.host.session.scene.get(203L)?.position?.x ?: 0f, 1e-3f)
            val _ = composeRule.onNodeWithText("Aligned 2 linksets to +X Max · Tap Undo to revert").assertExists()

            // Header Undo restores all moved roots in one batch action.
            val _ = composeRule.onNodeWithTag("build_studio_undo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Undo Align")
                .performClick()
            composeRule.waitForIdle()

            assertEquals(10f, app.host.session.scene.get(201L)?.position?.x ?: 0f, 1e-3f)
            assertEquals(20f, app.host.session.scene.get(202L)?.position?.x ?: 0f, 1e-3f)
            val _ = composeRule.onNodeWithText("Undid alignment (2 linksets restored)").assertExists()

            // Header Redo reapplies the batch alignment.
            val _ = composeRule.onNodeWithTag("build_studio_redo_button")
                .assertIsEnabled()
                .assertContentDescriptionEquals("Redo Align")
                .performClick()
            composeRule.waitForIdle()

            assertEquals(30f, app.host.session.scene.get(201L)?.position?.x ?: 0f, 1e-3f)
            assertEquals(30f, app.host.session.scene.get(202L)?.position?.x ?: 0f, 1e-3f)
            val _ = composeRule.onNodeWithText("Redid alignment (2 linksets updated)").assertExists()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun lockedObjectsRemainUnchangedAndReportSkippedCount() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            val agentId = UUID.randomUUID()
            configureConnectedSession(app.host.session, agentId = agentId)

            val movable = prim(localId = 301L, position = Vec3(10f, 50f, 25f), scale = Vec3(2f, 2f, 2f))
            val locked = prim(localId = 302L, position = Vec3(30f, 50f, 25f), scale = Vec3(2f, 2f, 2f))
            app.host.session.scene.putForTest(movable)
            app.host.session.scene.putForTest(locked)

            setObjectProperties(
                app.host.session,
                mapOf(
                    locked.fullId!! to ObjectInspectInfo(
                        objectId = locked.fullId!!,
                        ownerId = agentId,
                        ownerMask = ObjectPermissionsLogic.PERM_COPY, // missing PERM_MOVE -> locked
                    ),
                ),
            )

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = movable,
                        selectedLocalIds = listOf(301L, 302L),
                        initialTab = BuildStudioTab.ALIGN,
                        onClose = {},
                    )
                }
            }

            // Flush X Max -> movable snaps to 30, locked stays unchanged at 30 and is reported as skipped.
            val _ = composeRule.onNodeWithTag("build_align_edge_max").performScrollTo().performClick()
            composeRule.waitForIdle()

            assertEquals(30f, app.host.session.scene.get(301L)?.position?.x ?: 0f, 1e-3f)
            assertEquals(30f, app.host.session.scene.get(302L)?.position?.x ?: 0f, 1e-3f)
            val _ = composeRule.onNodeWithText("Aligned 1 linkset to +X Max · Skipped 1 locked").assertExists()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }
}
