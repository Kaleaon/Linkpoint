package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.BuildCoordinateFrame
import app.linkpoint.core.scene.BuildGridSettings
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PlanarTextureAlignSolver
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Behavioral Robolectric Compose tests for Build Studio inline Grid & Frame controls,
 * Grid Options persistence, Local/Reference frame snapped transforms, Stretch Both Sides
 * + Stretch Textures atomic Undo/Redo, and Planar face texture alignment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
class BuildStudioGridAndPlanarComposeRobolectricTest {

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
    private fun seedObjectProperties(
        session: ViewerSession,
        props: Map<UUID, ObjectInspectInfo>,
    ) {
        val backingField = ViewerSession::class.java.getDeclaredField("objectPropertiesBacking")
        backingField.isAccessible = true
        val backing = backingField.get(session)
        val clearMethod = backing.javaClass.getMethod("clear")
        val _ = clearMethod.invoke(backing)
        val setMethod = backing.javaClass.getMethod("set", Any::class.java, Any::class.java)
        for ((k, v) in props) {
            val _ = setMethod.invoke(backing, k, v)
        }
        val flowField = ViewerSession::class.java.getDeclaredField("_objectProperties")
        flowField.isAccessible = true
        val flow = flowField.get(session) as MutableStateFlow<Map<UUID, ObjectInspectInfo>>
        flow.value = props
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureConnectedSession(
        session: ViewerSession,
        props: Map<UUID, ObjectInspectInfo> = emptyMap(),
    ) {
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

        seedObjectProperties(session, props)
    }

    private fun quatFromYawDegrees(degrees: Double): Quat {
        val half = degrees * PI / 360.0
        return Quat(0f, 0f, sin(half).toFloat(), cos(half).toFloat()).normalized()
    }

    private fun samplePrim(
        localId: Long,
        position: Vec3 = Vec3(128f, 64f, 22f),
        scale: Vec3 = Vec3(2f, 1f, 1f),
        rotation: Quat = Quat.IDENTITY,
        texGen: Int = FaceAppearance.TEX_GEN_DEFAULT,
        repeatU: Float = 1f,
        repeatV: Float = 1f,
        offsetU: Float = 0f,
        offsetV: Float = 0f,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        position = position,
        scale = scale,
        rotation = rotation,
        textures = TextureEntry(
            default = FaceAppearance(
                textureId = FaceAppearance.BLANK_ID,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = repeatU,
                repeatV = repeatV,
                glow = 0f,
                offsetU = offsetU,
                offsetV = offsetV,
                texGen = texGen,
            ),
            faces = emptyMap(),
        ),
    )

    @Test
    fun gridFrameBarMeetsTouchTargetAnd360dpLayoutAndSwitchesReferencePrim() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            app.host.updateBuildGridSettings { BuildGridSettings() }

            val primA = samplePrim(localId = 801L)
            val primB = samplePrim(localId = 802L, position = Vec3(130f, 64f, 22f))
            configureConnectedSession(
                app.host.session,
                props = mapOf(
                    primA.fullId!! to ObjectInspectInfo(
                        objectId = primA.fullId!!,
                        ownerId = UUID.randomUUID(),
                        baseMask = ObjectPermissionsLogic.PERM_ALL,
                        ownerMask = ObjectPermissionsLogic.PERM_ALL,
                        name = "Wall A",
                    ),
                    primB.fullId!! to ObjectInspectInfo(
                        objectId = primB.fullId!!,
                        ownerId = UUID.randomUUID(),
                        baseMask = ObjectPermissionsLogic.PERM_ALL,
                        ownerMask = ObjectPermissionsLogic.PERM_ALL,
                        name = "Wall B",
                    ),
                ),
            )
            app.host.session.scene.putForTest(primA)
            app.host.session.scene.putForTest(primB)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = primA,
                        selectedLocalIds = listOf(primA.localId, primB.localId),
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            // All inline grid controls meet >= 48dp touch target height on 360dp viewport.
            val _ = composeRule.onNodeWithTag("build_grid_frame_bar").performScrollTo().assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("build_grid_frame_world")
                .assertIsDisplayed()
                .assertIsSelected()
                .assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_grid_frame_local")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_grid_frame_reference")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_grid_snap_toggle")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_grid_options_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            // Reference picker is hidden until Reference frame is active.
            composeRule.onNodeWithTag("build_grid_reference_selector").assertDoesNotExist()

            // Switch to Reference frame: defaults to last-selected prim (Wall B).
            val _ = composeRule.onNodeWithTag("build_grid_frame_reference").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_grid_reference_selector")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertTextContains("Wall B", substring = true)

            // Switch reference prim to Wall A via dropdown.
            val _ = composeRule.onNodeWithTag("build_grid_reference_selector").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_grid_reference_item_${primA.localId}").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_grid_reference_selector")
                .assertTextContains("Wall A", substring = true)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun gridOptionsDialogValidatesSavesPersistsAcrossReloadAndFormatsGermanLocale() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            app.host.updateBuildGridSettings { BuildGridSettings() }

            val obj = samplePrim(localId = 810L)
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

            // Open Grid Options dialog.
            val _ = composeRule.onNodeWithTag("build_grid_options_button").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_grid_options_dialog").assertIsDisplayed()

            // Reject out-of-range grid unit (0) without closing dialog.
            composeRule.onNodeWithTag("build_grid_opt_units").performTextReplacement("0")
            val _ = composeRule.onNodeWithTag("build_grid_opt_save").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_grid_options_dialog").assertIsDisplayed()

            // Enter valid German comma-decimal values, enable sub-units, and bump precision to 4.
            composeRule.onNodeWithTag("build_grid_opt_units").performTextReplacement("0,25")
            composeRule.onNodeWithTag("build_grid_opt_rotation_step").performTextReplacement("15,5")
            val _ = composeRule.onNodeWithTag("build_grid_opt_sub_units").performClick()
            val _ = composeRule.onNodeWithTag("build_grid_opt_precision_inc").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("build_grid_opt_save").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("build_grid_options_dialog").assertDoesNotExist()

            // Verify persistence in SharedPreferences via Prefs.
            val reloaded = app.host.prefs.loadBuildGridSettings()
            assertEquals(0.25f, reloaded.gridUnitMeters, 1e-4f)
            assertEquals(15.5f, reloaded.rotationStepDegrees, 1e-4f)
            assertTrue(reloaded.snapToSubUnits)
            assertEquals(4, reloaded.decimalPrecision)

            // Verify position input uses 4 decimals with German comma separator.
            val _ = composeRule.onNodeWithTag("build_pos_x")
                .performScrollTo()
                .assertTextContains("128,0000")
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun localFrameSnappedNudgeOn37DegreeWallMovesAlongLocalAxisAndSupportsUndoRedo() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            app.host.updateBuildGridSettings {
                BuildGridSettings(
                    frame = BuildCoordinateFrame.LOCAL,
                    snapEnabled = true,
                    gridUnitMeters = 0.5f,
                    snapToSubUnits = false,
                )
            }

            val yawDeg = 37.0
            val wall = samplePrim(
                localId = 820L,
                position = Vec3(100f, 100f, 20f),
                rotation = quatFromYawDegrees(yawDeg),
            )
            app.host.session.scene.putForTest(wall)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = wall,
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            // Nudge +X along Local frame by 0.5m (snapped grid unit) and apply.
            val _ = composeRule.onNodeWithTag("build_pos_x_inc").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_apply_transform").performScrollTo().performClick()
            composeRule.waitForIdle()

            val expectedX = (100.0 + 0.5 * cos(yawDeg * PI / 180.0)).toFloat()
            val expectedY = (100.0 + 0.5 * sin(yawDeg * PI / 180.0)).toFloat()
            val moved = app.host.session.scene.get(wall.localId)
            assertNotNull(moved)
            assertEquals(expectedX, moved!!.position.x, 1e-2f)
            assertEquals(expectedY, moved.position.y, 1e-2f)
            assertEquals(20f, moved.position.z, 1e-2f)

            // One-tap Undo restores original world position.
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            val undone = app.host.session.scene.get(wall.localId)!!
            assertEquals(100f, undone.position.x, 1e-2f)
            assertEquals(100f, undone.position.y, 1e-2f)

            // One-tap Redo reapplies the Local +X nudge.
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            val redone = app.host.session.scene.get(wall.localId)!!
            assertEquals(expectedX, redone.position.x, 1e-2f)
            assertEquals(expectedY, redone.position.y, 1e-2f)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun stretchSingleSideAndStretchTexturesCommitAndUndoRedoAtomically() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            app.host.updateBuildGridSettings {
                BuildGridSettings(
                    frame = BuildCoordinateFrame.WORLD,
                    snapEnabled = false,
                    stretchBothSides = true,
                    stretchTextures = false,
                )
            }

            val prim = samplePrim(
                localId = 830L,
                position = Vec3(120f, 60f, 22f),
                scale = Vec3(2f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
            )
            app.host.session.scene.putForTest(prim)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = prim,
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            // Toggle Stretch Both Sides OFF and Stretch Textures ON (both >= 48dp tall).
            val _ = composeRule.onNodeWithTag("build_size_stretch_both_sides")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            val _ = composeRule.onNodeWithTag("build_size_stretch_textures")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()

            // Double X size from 2.000 -> 4.000 and apply transform.
            val sizeX = composeRule.onNodeWithTag("build_size_x")
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("4.000")
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_apply_transform").performScrollTo().performClick()
            composeRule.waitForIdle()

            // Verify scale doubled, position shifted by +1.0m (half of +2.0m), and default repeatU scaled 2x.
            val stretched = app.host.session.scene.get(prim.localId)!!
            assertEquals(4f, stretched.scale.x, 1e-3f)
            assertEquals(121f, stretched.position.x, 1e-3f)
            assertEquals(2f, stretched.textures!!.default.repeatU, 1e-3f)
            assertEquals(1f, stretched.textures!!.default.repeatV, 1e-3f)

            // Single Undo restores BOTH transform and texture repeats atomically.
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            val undone = app.host.session.scene.get(prim.localId)!!
            assertEquals(2f, undone.scale.x, 1e-3f)
            assertEquals(120f, undone.position.x, 1e-3f)
            assertEquals(1f, undone.textures!!.default.repeatU, 1e-3f)

            // Single Redo reapplies BOTH transform and texture repeats atomically.
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            val redone = app.host.session.scene.get(prim.localId)!!
            assertEquals(4f, redone.scale.x, 1e-3f)
            assertEquals(121f, redone.position.x, 1e-3f)
            assertEquals(2f, redone.textures!!.default.repeatU, 1e-3f)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun alignPlanarFacesAlignsSelectedPlanarPrimsToLastSelectedReference() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)

            val primA = samplePrim(
                localId = 841L,
                position = Vec3(100.37f, 64f, 22f),
                scale = Vec3(2f, 2f, 0.25f),
                texGen = FaceAppearance.TEX_GEN_PLANAR,
                repeatU = 1f,
                repeatV = 1f,
                offsetU = 0.2f,
                offsetV = -0.15f,
            )
            val primB = samplePrim(
                localId = 842L,
                position = Vec3(102.0f, 64f, 22f),
                scale = Vec3(2f, 2f, 0.25f),
                texGen = FaceAppearance.TEX_GEN_PLANAR,
                repeatU = 1f,
                repeatV = 1f,
                offsetU = 0.1f,
                offsetV = 0.05f,
            )
            app.host.session.scene.putForTest(primA)
            app.host.session.scene.putForTest(primB)

            val expected = PlanarTextureAlignSolver.solve(
                scene = app.host.session.scene,
                selectedLocalIds = listOf(primA.localId, primB.localId),
                faceIndex = -1,
            )
            val expectedA = expected.updates.first { it.localId == primA.localId }

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = primA,
                        selectedLocalIds = listOf(primA.localId, primB.localId),
                        initialTab = BuildStudioTab.TEXTURE,
                        onClose = {},
                    )
                }
            }

            val _ = composeRule.onNodeWithTag("build_align_planar_faces")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()

            val updatedA = app.host.session.scene.get(primA.localId)!!
            val updatedB = app.host.session.scene.get(primB.localId)!!
            assertEquals(expectedA.updatedTextureEntry.default.offsetU, updatedA.textures!!.default.offsetU, 1e-3f)
            assertEquals(expectedA.updatedTextureEntry.default.offsetV, updatedA.textures!!.default.offsetV, 1e-3f)
            // Reference prim B remains unchanged.
            assertEquals(0.1f, updatedB.textures!!.default.offsetU, 1e-3f)
            assertEquals(0.05f, updatedB.textures!!.default.offsetV, 1e-3f)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }
}
