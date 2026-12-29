package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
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
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.Locale
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests for the Build Studio Size aspect-ratio lock toggle,
 * proportional text edits and step nudges, German comma-decimal locale formatting,
 * locked-object disablement, Paste/Undo/Redo re-anchoring, and editObjectTransform submission.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioSizeAspectRatioLockComposeRobolectricTest {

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

    private fun sampleObject(
        localId: Long = 101L,
        scale: Vec3 = Vec3(1.5f, 1.0f, 0.75f),
        updateFlags: Long = 0L,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        position = Vec3(128.5f, 64.25f, 23f),
        scale = scale,
        rotation = Quat.IDENTITY,
        updateFlags = updateFlags,
    )

    @Test
    fun lockRatioToggleSynchronizesTextEditsStepNudgesPartialInputAndSubmitsTransform() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            val obj = sampleObject(localId = 101L, scale = Vec3(1.5f, 1.0f, 0.75f))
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

            // Starts unlocked with accessible 48dp touch target
            val lockBtn = composeRule.onNodeWithTag("build_size_lock_ratio")
            val _ = lockBtn.performScrollTo()
            val _ = lockBtn.assertIsEnabled()
            val _ = lockBtn.assertIsOff()
            val _ = lockBtn.assertContentDescriptionEquals("Lock size aspect ratio")
            val _ = lockBtn.assertWidthIsAtLeast(48.dp)
            val _ = lockBtn.assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("build_size_lock_ratio_hint").assertDoesNotExist()

            // Unlocked edit changes only the edited axis
            val sizeX = composeRule.onNodeWithTag("build_size_x")
            val sizeY = composeRule.onNodeWithTag("build_size_y")
            val sizeZ = composeRule.onNodeWithTag("build_size_z")
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("2.000")
            composeRule.waitForIdle()
            val _ = sizeX.assertTextContains("2.000")
            val _ = sizeY.performScrollTo().assertTextContains("1.000")
            val _ = sizeZ.performScrollTo().assertTextContains("0.750")

            // Reset X back to 1.500 then enable aspect-ratio lock
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("1.500")
            composeRule.waitForIdle()

            val _ = lockBtn.performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = lockBtn.assertIsOn()
            val _ = lockBtn.assertContentDescriptionEquals("Unlock size aspect ratio")
            val _ = composeRule.onNodeWithTag("build_size_lock_ratio_hint").performScrollTo().assertIsDisplayed()

            // Incomplete/invalid partial input preserves user text without overwriting sibling axes
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("3.")
            composeRule.waitForIdle()
            val _ = sizeX.assertTextContains("3.")
            val _ = sizeY.performScrollTo().assertTextContains("1.000")
            val _ = sizeZ.performScrollTo().assertTextContains("0.750")

            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("0")
            composeRule.waitForIdle()
            val _ = sizeX.assertTextContains("0")
            val _ = sizeY.performScrollTo().assertTextContains("1.000")
            val _ = sizeZ.performScrollTo().assertTextContains("0.750")

            // Valid positive text edit scales all three axes proportionally (2x)
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("3.000")
            composeRule.waitForIdle()
            val _ = sizeX.assertTextContains("3.000")
            val _ = sizeY.performScrollTo().assertTextContains("2.000")
            val _ = sizeZ.performScrollTo().assertTextContains("1.500")

            // Step nudge (+0.1m on Y) updates X, Y, Z proportionally without rounding drift
            val _ = composeRule.onNodeWithTag("build_size_step_0.1m").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_size_y_inc").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = sizeX.performScrollTo().assertTextContains("3.150")
            val _ = sizeY.performScrollTo().assertTextContains("2.100")
            val _ = sizeZ.performScrollTo().assertTextContains("1.575")

            // Apply Transform submits the proportionally scaled Vec3 to session.editObjectTransform
            val _ = composeRule.onNodeWithTag("build_apply_transform").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_status_success").performScrollTo().assertIsDisplayed()
            val updated = app.host.session.scene.get(101L)
            assertNotNull(updated)
            assertEquals(3.15f, updated!!.scale.x, 1e-3f)
            assertEquals(2.10f, updated.scale.y, 1e-3f)
            assertEquals(1.575f, updated.scale.z, 1e-3f)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun lockRatioFormatsCommaDecimalsUnderGermanLocale() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            val obj = sampleObject(localId = 102L, scale = Vec3(1.5f, 1.0f, 0.75f))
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

            val _ = composeRule.onNodeWithTag("build_size_lock_ratio").performScrollTo().performClick()
            composeRule.waitForIdle()

            // Trailing comma does not clobber sibling axes
            val sizeX = composeRule.onNodeWithTag("build_size_x")
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("3,")
            composeRule.waitForIdle()
            val _ = sizeX.assertTextContains("3,")
            val _ = composeRule.onNodeWithTag("build_size_y").performScrollTo().assertTextContains("1,000")
            val _ = composeRule.onNodeWithTag("build_size_z").performScrollTo().assertTextContains("0,750")

            // German comma decimal scales all axes with comma decimals
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("3,000")
            composeRule.waitForIdle()
            val _ = sizeX.assertTextContains("3,000")
            val _ = composeRule.onNodeWithTag("build_size_y").performScrollTo().assertTextContains("2,000")
            val _ = composeRule.onNodeWithTag("build_size_z").performScrollTo().assertTextContains("1,500")
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun lockedObjectDisablesLockRatioToggle() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            val objId = UUID.randomUUID()
            val lockedObj = SimObject(
                localId = 103L,
                fullId = objId,
                position = Vec3(128.5f, 64.25f, 23f),
                scale = Vec3(1.5f, 1.0f, 0.75f),
                rotation = Quat.IDENTITY,
            )
            val lockedMask = ObjectPermissionsLogic.computeLockOwnerMask(
                ownerMask = ObjectPermissionsLogic.PERM_ALL,
                baseMask = ObjectPermissionsLogic.PERM_ALL,
                locked = true,
            )
            configureConnectedSession(
                session = app.host.session,
                props = mapOf(
                    objId to ObjectInspectInfo(
                        objectId = objId,
                        ownerId = UUID.randomUUID(),
                        baseMask = ObjectPermissionsLogic.PERM_ALL,
                        ownerMask = lockedMask,
                        name = "Locked Table",
                    ),
                ),
            )
            app.host.session.scene.putForTest(lockedObj)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = lockedObj,
                        initialTab = BuildStudioTab.OBJECT,
                        onClose = {},
                    )
                }
            }

            val _ = composeRule.onNodeWithTag("build_size_lock_ratio").performScrollTo().assertIsNotEnabled()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun lockRatioClampsUniformlyAtLowerAndUpperBounds() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            val obj = sampleObject(localId = 105L, scale = Vec3(1.5f, 1.0f, 0.75f))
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

            val _ = composeRule.onNodeWithTag("build_size_lock_ratio").performScrollTo().performClick()
            composeRule.waitForIdle()

            val sizeX = composeRule.onNodeWithTag("build_size_x")
            val sizeY = composeRule.onNodeWithTag("build_size_y")
            val sizeZ = composeRule.onNodeWithTag("build_size_z")

            // Lower bound: requesting X = 0.01 clamps Z at 0.01 and X at 0.020
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("0.01")
            composeRule.waitForIdle()
            val _ = sizeX.assertTextContains("0.020")
            val _ = sizeY.performScrollTo().assertTextContains("0.013")
            val _ = sizeZ.performScrollTo().assertTextContains("0.010")

            // Upper bound: requesting Z = 50 clamps X at 64.000 and Z at 32.000
            val _ = sizeZ.performScrollTo()
            sizeZ.performTextReplacement("50")
            composeRule.waitForIdle()
            val _ = sizeX.performScrollTo().assertTextContains("64.000")
            val _ = sizeY.performScrollTo().assertTextContains("42.667")
            val _ = sizeZ.performScrollTo().assertTextContains("32.000")
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun pasteAndUndoRedoReanchorScaleRatio() {
        val previousLocale = Locale.getDefault()
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        try {
            Locale.setDefault(Locale.ENGLISH)
            app.host.buildTransformClipboard.value = BuildTransformClipboard(size = Vec3(4.0f, 2.0f, 1.0f))
            configureConnectedSession(app.host.session)
            val obj = sampleObject(localId = 104L, scale = Vec3(1.0f, 1.0f, 1.0f))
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

            // Lock ratio at 1:1:1
            val _ = composeRule.onNodeWithTag("build_size_lock_ratio").performScrollTo().performClick()
            composeRule.waitForIdle()

            // Paste 4:2:1 size -> re-anchors ratio to 4:2:1
            val _ = composeRule.onNodeWithTag("build_paste_size").performScrollTo().performClick()
            composeRule.waitForIdle()
            val sizeX = composeRule.onNodeWithTag("build_size_x")
            val sizeY = composeRule.onNodeWithTag("build_size_y")
            val sizeZ = composeRule.onNodeWithTag("build_size_z")
            val _ = sizeX.performScrollTo().assertTextContains("4.000")
            val _ = sizeY.performScrollTo().assertTextContains("2.000")
            val _ = sizeZ.performScrollTo().assertTextContains("1.000")

            // Editing X to 8.000 scales using the pasted 4:2:1 ratio -> (8, 4, 2)
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("8.000")
            composeRule.waitForIdle()
            val _ = sizeY.performScrollTo().assertTextContains("4.000")
            val _ = sizeZ.performScrollTo().assertTextContains("2.000")

            // Apply transform so it enters Undo history
            val _ = composeRule.onNodeWithTag("build_apply_transform").performScrollTo().performClick()
            composeRule.waitForIdle()

            // Undo back to 1:1:1 -> re-anchors ratio to 1:1:1
            val _ = composeRule.onNodeWithTag("build_studio_undo_button").performClick()
            composeRule.waitForIdle()
            val _ = sizeX.performScrollTo().assertTextContains("1.000")
            val _ = sizeY.performScrollTo().assertTextContains("1.000")
            val _ = sizeZ.performScrollTo().assertTextContains("1.000")

            // Editing X to 2.000 after undo scales using 1:1:1 -> (2, 2, 2)
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("2.000")
            composeRule.waitForIdle()
            val _ = sizeY.performScrollTo().assertTextContains("2.000")
            val _ = sizeZ.performScrollTo().assertTextContains("2.000")

            // Redo back to 8:4:2 -> re-anchors ratio to 4:2:1
            val _ = composeRule.onNodeWithTag("build_studio_redo_button").performClick()
            composeRule.waitForIdle()
            val _ = sizeX.performScrollTo().assertTextContains("8.000")
            val _ = sizeY.performScrollTo().assertTextContains("4.000")
            val _ = sizeZ.performScrollTo().assertTextContains("2.000")

            // Editing X to 4.000 after redo scales using 4:2:1 -> (4, 2, 1)
            val _ = sizeX.performScrollTo()
            sizeX.performTextReplacement("4.000")
            composeRule.waitForIdle()
            val _ = sizeY.performScrollTo().assertTextContains("2.000")
            val _ = sizeZ.performScrollTo().assertTextContains("1.000")
        } finally {
            app.host.buildTransformClipboard.value = BuildTransformClipboard()
            Locale.setDefault(previousLocale)
        }
    }
}
