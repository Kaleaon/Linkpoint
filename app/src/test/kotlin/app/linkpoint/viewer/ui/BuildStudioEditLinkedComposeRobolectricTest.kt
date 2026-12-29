package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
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
 * Behavioral Robolectric Compose tests for Build Studio Edit linked toggle, Previous/Next
 * part stepper, root-vs-child coordinate labels, touch target sizing, and live delink safety.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioEditLinkedComposeRobolectricTest {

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
    )

    @Test
    fun singleUnlinkedPrimHidesEditLinkedStripAndShowsRegionPos() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)
            val single = prim(localId = 101L, parentId = 0L, position = Vec3(128.5f, 64.2f, 23.0f))
            app.host.session.scene.putForTest(single)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = single,
                        initialTab = BuildStudioTab.OBJECT,
                        editLinkedEnabled = false,
                        onClose = {},
                    )
                }
            }

            composeRule.onNodeWithTag("build_edit_linked_bar").assertDoesNotExist()
            composeRule.onNodeWithTag("build_edit_linked_prev").assertDoesNotExist()
            composeRule.onNodeWithTag("build_edit_linked_next").assertDoesNotExist()
            val _ = composeRule.onNodeWithText("Region Pos 128.5, 64.2, 23.0").assertIsDisplayed()
            val _ = composeRule.onNodeWithText("Region Pos (m)").performScrollTo().assertIsDisplayed()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun multiPrimLinksetTogglesEditLinkedStepsWithWrappingAndUpdatesCoordinateLabels() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)

            val root = prim(localId = 200L, parentId = 0L, position = Vec3(100.0f, 50.0f, 25.0f))
            val childA = prim(localId = 205L, parentId = 200L, position = Vec3(0.5f, -0.2f, 1.0f))
            val childB = prim(localId = 210L, parentId = 200L, position = Vec3(-1.5f, 0.4f, 0.0f))
            app.host.session.scene.putForTest(root)
            app.host.session.scene.putForTest(childB)
            app.host.session.scene.putForTest(childA)

            var editLinked by mutableStateOf(false)
            var activeObj by mutableStateOf(root)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = activeObj,
                        initialTab = BuildStudioTab.OBJECT,
                        editLinkedEnabled = editLinked,
                        onToggleEditLinked = { enabled ->
                            editLinked = enabled
                            if (!enabled) {
                                activeObj = app.host.session.scene.linksetRoot(activeObj) ?: activeObj
                            }
                        },
                        onSelectObject = { next -> activeObj = next },
                        onClose = {},
                    )
                }
            }

            // Edit linked strip is visible, stepper hidden while toggle is off, Region Pos shown
            val _ = composeRule.onNodeWithTag("build_edit_linked_bar").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("build_edit_linked_toggle").assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("build_edit_linked_prev").assertDoesNotExist()
            composeRule.onNodeWithTag("build_edit_linked_next").assertDoesNotExist()
            val _ = composeRule.onNodeWithText("Region Pos 100.0, 50.0, 25.0").assertIsDisplayed()
            val _ = composeRule.onNodeWithText("Region Pos (m)").performScrollTo().assertIsDisplayed()

            // Turn on Edit linked -> reveals Prev/Next (>=48.dp) and Root (1 of 3)
            val _ = composeRule.onNodeWithTag("build_edit_linked_toggle").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_edit_linked_prev")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_edit_linked_next")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("build_edit_linked_badge").assertTextContains("Root (1 of 3)")

            // Step Next -> childA (localId 205), shows Child 2 of 3 and Local Offset
            val _ = composeRule.onNodeWithTag("build_edit_linked_next").performClick()
            composeRule.waitForIdle()
            assertEquals(205L, activeObj.localId)
            val _ = composeRule.onNodeWithTag("build_edit_linked_badge").assertTextContains("Child 2 of 3")
            val _ = composeRule.onNodeWithText("Local Offset 0.5, -0.2, 1.0").assertIsDisplayed()
            val _ = composeRule.onNodeWithText("Local Offset (m)").performScrollTo().assertIsDisplayed()

            // Step Next -> childB (localId 210), shows Child 3 of 3
            val _ = composeRule.onNodeWithTag("build_edit_linked_next").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(210L, activeObj.localId)
            val _ = composeRule.onNodeWithTag("build_edit_linked_badge").assertTextContains("Child 3 of 3")

            // Step Next wraps around to Root (1 of 3)
            val _ = composeRule.onNodeWithTag("build_edit_linked_next").performClick()
            composeRule.waitForIdle()
            assertEquals(200L, activeObj.localId)
            val _ = composeRule.onNodeWithTag("build_edit_linked_badge").assertTextContains("Root (1 of 3)")

            // Step Prev wraps around to Child 3 of 3
            val _ = composeRule.onNodeWithTag("build_edit_linked_prev").performClick()
            composeRule.waitForIdle()
            assertEquals(210L, activeObj.localId)
            val _ = composeRule.onNodeWithTag("build_edit_linked_badge").assertTextContains("Child 3 of 3")

            // Turning Edit linked off while a child is selected snaps back to root and restores Region Pos
            val _ = composeRule.onNodeWithTag("build_edit_linked_toggle").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(200L, activeObj.localId)
            composeRule.onNodeWithTag("build_edit_linked_prev").assertDoesNotExist()
            val _ = composeRule.onNodeWithText("Region Pos 100.0, 50.0, 25.0").assertIsDisplayed()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun delinkingChildRecomputesLinksetSafelyWithoutStaleCounts() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)

            val root = prim(localId = 300L, parentId = 0L, position = Vec3(80.0f, 80.0f, 22.0f))
            val child = prim(localId = 301L, parentId = 300L, position = Vec3(1.0f, 0.0f, 0.0f))
            app.host.session.scene.putForTest(root)
            app.host.session.scene.putForTest(child)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = child,
                        initialTab = BuildStudioTab.OBJECT,
                        editLinkedEnabled = true,
                        onClose = {},
                    )
                }
            }

            val _ = composeRule.onNodeWithTag("build_edit_linked_badge").assertTextContains("Child 2 of 2")
            val _ = composeRule.onNodeWithText("Local Offset 1.0, 0.0, 0.0").assertIsDisplayed()

            // Simulate simulator delinking the child (parentId becomes 0L)
            val delinked = child.copy(parentId = 0L, position = Vec3(81.0f, 80.0f, 22.0f))
            app.host.session.scene.putForTest(delinked)
            composeRule.waitForIdle()

            // Edit linked strip disappears safely and coordinate label flips to Region Pos
            composeRule.onNodeWithTag("build_edit_linked_bar").assertDoesNotExist()
            val _ = composeRule.onNodeWithText("Region Pos 81.0, 80.0, 22.0").assertIsDisplayed()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun editLinkedSteppingAndTogglePreserveActiveTabAndSyncCallback() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
            configureConnectedSession(app.host.session)

            val root = prim(localId = 400L, parentId = 0L, position = Vec3(100.0f, 50.0f, 25.0f))
            val childA = prim(localId = 401L, parentId = 400L, position = Vec3(1.0f, 0.0f, 0.0f))
            val childB = prim(localId = 402L, parentId = 400L, position = Vec3(-1.0f, 0.0f, 0.0f))
            app.host.session.scene.putForTest(root)
            app.host.session.scene.putForTest(childA)
            app.host.session.scene.putForTest(childB)

            var editLinked by mutableStateOf(true)
            var activeObj by mutableStateOf<SimObject?>(root)
            var syncedTab by mutableStateOf(BuildStudioTab.OBJECT)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BuildStudioSheet(
                        host = app.host,
                        selectedObject = activeObj,
                        initialTab = BuildStudioTab.OBJECT,
                        editLinkedEnabled = editLinked,
                        onToggleEditLinked = { enabled ->
                            editLinked = enabled
                            if (!enabled) {
                                activeObj = activeObj?.let { app.host.session.scene.linksetRoot(it) ?: it }
                            }
                        },
                        onSelectObject = { next -> activeObj = next },
                        onSelectTab = { nextTab -> syncedTab = nextTab },
                        onClose = {},
                    )
                }
            }

            val tabsToVerify = listOf(
                BuildStudioTab.TEXTURE,
                BuildStudioTab.SHAPE,
                BuildStudioTab.CONTENTS,
                BuildStudioTab.PERMISSIONS,
                BuildStudioTab.FEATURES,
            )

            for (tab in tabsToVerify) {
                val tabTag = "build_tab_${tab.name.lowercase()}"
                val _ = composeRule.onNodeWithTag(tabTag).performScrollTo().performClick()
                composeRule.waitForIdle()
                assertEquals(tab, syncedTab)
                assertEquals(
                    tab.name.lowercase(),
                    app.host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD),
                )

                val beforeStepId = activeObj?.localId
                val _ = composeRule.onNodeWithTag("build_edit_linked_next").performScrollTo().performClick()
                composeRule.waitForIdle()
                assertEquals(
                    tab.name.lowercase(),
                    app.host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD),
                )
                assertEquals(tab, syncedTab)
                assert(activeObj?.localId != beforeStepId)

                val _ = composeRule.onNodeWithTag("build_edit_linked_prev").performScrollTo().performClick()
                composeRule.waitForIdle()
                assertEquals(beforeStepId, activeObj?.localId)
                assertEquals(
                    tab.name.lowercase(),
                    app.host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD),
                )
            }

            // Select Texture on a child prim, then turn Edit Linked off -> snaps to root while preserving Texture tab
            val _ = composeRule.onNodeWithTag("build_tab_texture").performScrollTo().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("build_edit_linked_next").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(401L, activeObj?.localId)

            val _ = composeRule.onNodeWithTag("build_edit_linked_toggle").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(400L, activeObj?.localId)
            assertEquals(
                "texture",
                app.host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD),
            )

            // Clearing selectedObject forces Create tab
            activeObj = null
            composeRule.waitForIdle()
            assertEquals(
                "create",
                app.host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD),
            )
        } finally {
            Locale.setDefault(previousLocale)
        }
    }
}
