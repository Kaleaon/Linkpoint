package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelOverlayFlags
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.model.ParcelSelectionBounds
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ParcelBoundsSelectorUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val ownerId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var activeCircuit: Circuit? = null

    @After
    fun tearDown() {
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    private fun sampleParcel(owner: UUID? = ownerId) = ParcelInfo(
        localId = 14,
        name = "Harbor Lot",
        description = "Waterfront parcel",
        areaSqm = 1024,
        ownerId = owner,
        maxPrims = 351,
        totalPrims = 12,
        musicUrl = "",
        mediaUrl = "",
        parcelFlags = ParcelFlags.ALLOW_FLY,
    )

    @Suppress("UNCHECKED_CAST")
    private fun configureSession(
        session: ViewerSession,
        state: ConnectionState,
        selfId: UUID,
        parcel: ParcelInfo? = null,
    ) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        (stateField.get(session) as MutableStateFlow<ConnectionState>).value = state

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, selfId)

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, UUID.randomUUID())

        val parcelField = ViewerSession::class.java.getDeclaredField("_parcel")
        parcelField.isAccessible = true
        (parcelField.get(session) as MutableStateFlow<ParcelInfo?>).value = parcel

        val overlayField = ViewerSession::class.java.getDeclaredField("_parcelOverlay")
        overlayField.isAccessible = true
        val sampleQuadrant = ByteArray(ParcelOverlayGrid.QUADRANT_SIZE) {
            (ParcelOverlayFlags.OWNERSHIP_SELF or ParcelOverlayFlags.WEST_LINE or ParcelOverlayFlags.SOUTH_LINE).toByte()
        }
        (overlayField.get(session) as MutableStateFlow<ParcelOverlayGrid>).value =
            ParcelOverlayGrid.EMPTY.withQuadrant(0, sampleQuadrant)

        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = if (state == ConnectionState.CONNECTED) {
            Circuit(
                scope = testScope,
                remote = InetSocketAddress("127.0.0.1", 9001),
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
        } else {
            null
        }
        circuitField.set(session, activeCircuit)
    }

    @Suppress("UNCHECKED_CAST")
    private fun bumpParcelRevision(session: ViewerSession) {
        val revField = ViewerSession::class.java.getDeclaredField("_parcelPropertiesRevision")
        revField.isAccessible = true
        val revFlow = revField.get(session) as MutableStateFlow<Long>
        revFlow.value = revFlow.value + 1L
    }

    @Suppress("UNCHECKED_CAST")
    private fun emitSimulatorAlert(
        session: ViewerSession,
        message: String,
    ) {
        val notifField = ViewerSession::class.java.getDeclaredField("_liveNotifications")
        notifField.isAccessible = true
        val notifFlow = notifField.get(session) as MutableSharedFlow<NotificationRecord>
        val _ = notifFlow.tryEmit(
            NotificationRecord(
                id = "alert:test:${System.nanoTime()}",
                category = NotificationCategory.ALERTS,
                kind = NotificationKind.SIMULATOR_ALERT,
                title = "Simulator Alert",
                subtitle = "",
                body = message,
                timestampMs = System.currentTimeMillis(),
                status = NotificationStatus.UNREAD,
                modal = false,
            ),
        )
    }

    @Test
    fun dragSelectionSnapsTo4mGridUpdatesAreaAndMeets48dpTouchTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val parcel = sampleParcel(owner = ownerId)
        configureSession(app.host.session, ConnectionState.CONNECTED, ownerId, parcel = parcel)

        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParcelBoundsSelectorSection(
                    host = app.host,
                    parcel = parcel,
                    onFeedback = {},
                )
            }
        }

        // Before selection, Subdivide & Join are disabled and area shows placeholder
        val _ = composeRule.onNodeWithTag("parcel_subdivide_btn").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_join_btn").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_selection_area_text").assertTextContains("—", substring = true)

        // Verify 48dp minimum heights on interactive controls
        val controlTags = listOf(
            "parcel_grid_mode_select",
            "parcel_grid_mode_pan",
            "parcel_grid_zoom_in",
            "parcel_grid_zoom_out",
            "parcel_grid_reset",
            "parcel_subdivide_btn",
            "parcel_join_btn",
        )
        for (tag in controlTags) {
            val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("Expected $tag height >= 48dp, got ${bounds.height}", bounds.height >= 48.dp)
        }

        // Drag across the 2D parcel grid canvas (from 25%, 75% to 50%, 50%)
        val _ = composeRule.onNodeWithTag("parcel_grid_canvas").performScrollTo().performTouchInput {
            swipe(
                start = Offset(width * 0.25f, height * 0.75f),
                end = Offset(width * 0.50f, height * 0.50f),
                durationMillis = 120L,
            )
        }
        composeRule.waitForIdle()

        // Bounds & area updated to 4m-snapped values (touch slop shifts start slightly, all edges must be 4m multiples)
        val boundsNode = composeRule.onNodeWithTag("parcel_selection_bounds_text").fetchSemanticsNode()
        val boundsText = boundsNode.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
        val match = Regex("""W (\d+)m · S (\d+)m · E (\d+)m · N (\d+)m""").find(boundsText)
        assertTrue("Expected 4m-snapped bounds format, got: $boundsText", match != null)
        val (w, s, e, n) = match!!.destructured.let { listOf(it.component1().toInt(), it.component2().toInt(), it.component3().toInt(), it.component4().toInt()) }
        assertEquals(0, w % 4)
        assertEquals(0, s % 4)
        assertEquals(0, e % 4)
        assertEquals(0, n % 4)
        assertTrue(w < e && s < n)
        assertEquals(128, e)
        assertEquals(128, n)
        val expectedArea = BuyLandModalDefaults.formatWholeNumber((e - w) * (n - s))
        val _ = composeRule.onNodeWithTag("parcel_selection_area_text").assertTextContains("$expectedArea m²", substring = true)
        val _ = composeRule.onNodeWithTag("parcel_subdivide_btn").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("parcel_join_btn").assertIsEnabled()

        // Zoom in updates zoom indicator, Reset clears selection and restores 1.0x
        val _ = composeRule.onNodeWithTag("parcel_grid_zoom_in").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_grid_zoom_label").assertTextContains("1.5×", substring = true)

        val _ = composeRule.onNodeWithTag("parcel_grid_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_grid_zoom_label").assertTextContains("1.0×", substring = true)
        val _ = composeRule.onNodeWithTag("parcel_selection_area_text").assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("parcel_subdivide_btn").assertIsNotEnabled()
    }

    @Test
    fun disablesSubdivideAndJoinWhenDisconnectedOrUnauthorized() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val parcel = sampleParcel(owner = ownerId)
        val presetBounds = ParcelSelectionBounds(16f, 16f, 48f, 48f)

        // Disconnected
        configureSession(app.host.session, ConnectionState.DISCONNECTED, ownerId, parcel = parcel)
        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParcelBoundsSelectorSection(
                    host = app.host,
                    parcel = parcel,
                    onFeedback = {},
                    initialSelection = presetBounds,
                )
            }
        }
        val _ = composeRule.onNodeWithTag("parcel_bounds_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_subdivide_btn").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_join_btn").assertIsNotEnabled()
    }

    @Test
    fun disablesSubdivideAndJoinWhenConnectedButUnauthorized() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val otherParcel = sampleParcel(owner = otherId)
        val presetBounds = ParcelSelectionBounds(16f, 16f, 48f, 48f)

        configureSession(app.host.session, ConnectionState.CONNECTED, ownerId, parcel = otherParcel)
        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParcelBoundsSelectorSection(
                    host = app.host,
                    parcel = otherParcel,
                    onFeedback = {},
                    initialSelection = presetBounds,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_bounds_unauthorized_notice").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_subdivide_btn").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_join_btn").assertIsNotEnabled()
    }

    @Test
    fun subdivideRequiresConfirmationAndSurfacesParcelPropertiesConfirmation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val parcel = sampleParcel(owner = ownerId)
        val presetBounds = ParcelSelectionBounds(16f, 32f, 48f, 64f)
        val feedbackEvents = mutableListOf<AsyncActionFeedback>()

        configureSession(app.host.session, ConnectionState.CONNECTED, ownerId, parcel = parcel)
        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParcelBoundsSelectorSection(
                    host = app.host,
                    parcel = parcel,
                    onFeedback = { feedbackEvents.add(it) },
                    initialSelection = presetBounds,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_subdivide_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_confirm_subdivide").assertIsDisplayed()

        // Confirm subdivide
        val _ = composeRule.onNodeWithTag("parcel_confirm_subdivide").performClick()
        composeRule.waitForIdle()
        assertTrue(
            feedbackEvents.any {
                it is AsyncActionFeedback.Running &&
                    it.label.orEmpty().contains("Sending subdivide request", ignoreCase = true)
            },
        )

        // Simulate ParcelProperties update from simulator
        bumpParcelRevision(app.host.session)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            feedbackEvents.any {
                it is AsyncActionFeedback.Success && it.message.contains("Parcel subdivided", ignoreCase = true)
            }
        }
        val lastEvent = feedbackEvents.last()
        assertTrue(
            lastEvent is AsyncActionFeedback.Success && lastEvent.message.contains("Parcel subdivided", ignoreCase = true),
        )
    }

    @Test
    fun joinRequiresConfirmationAndSurfacesSimulatorAlertAndClearsSelection() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val parcel = sampleParcel(owner = ownerId)
        val presetBounds = ParcelSelectionBounds(0f, 0f, 64f, 64f)
        val feedbackEvents = mutableListOf<AsyncActionFeedback>()

        configureSession(app.host.session, ConnectionState.CONNECTED, ownerId, parcel = parcel)
        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParcelBoundsSelectorSection(
                    host = app.host,
                    parcel = parcel,
                    onFeedback = { feedbackEvents.add(it) },
                    initialSelection = presetBounds,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_join_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_confirm_join").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_confirm_join").performClick()
        composeRule.waitForIdle()

        // Simulate simulator AlertMessage rejection
        val simError = "Unable to join parcels with different owners."
        emitSimulatorAlert(app.host.session, simError)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            feedbackEvents.any { it is AsyncActionFeedback.Error && it.message == simError }
        }
        assertEquals(AsyncActionFeedback.Error(simError), feedbackEvents.last())
        composeRule.waitForIdle()
        // Stale selection cleared after rejection
        val _ = composeRule.onNodeWithTag("parcel_selection_area_text").assertTextContains("—", substring = true)
    }

    @Test
    fun buildParcelGridCanvasSemanticsPopulatesDescriptionsAndCustomActions() {
        val triggered = mutableListOf<String>()
        val config = SemanticsConfiguration()
        val builder = ParcelGridAccessibility.buildParcelGridCanvasSemantics(
            canvasDescription = "Parcel Bounds Selector (4m Grid)",
            canvasState = "Select · 1.0× · W 16m · S 16m · E 32m · N 32m",
            panNorthLabel = "Pan north",
            panSouthLabel = "Pan south",
            panEastLabel = "Pan east",
            panWestLabel = "Pan west",
            zoomInLabel = "Zoom In",
            zoomOutLabel = "Zoom Out",
            selectLabel = "Select",
            resetLabel = "Reset",
            onPanNorth = { triggered += "north" },
            onPanSouth = { triggered += "south" },
            onPanEast = { triggered += "east" },
            onPanWest = { triggered += "west" },
            onZoomIn = { triggered += "zoom_in" },
            onZoomOut = { triggered += "zoom_out" },
            onSelect = { triggered += "select" },
            onReset = { triggered += "reset" },
        )
        config.builder()

        assertEquals(
            listOf("Parcel Bounds Selector (4m Grid)"),
            config[SemanticsProperties.ContentDescription],
        )
        assertEquals(
            "Select · 1.0× · W 16m · S 16m · E 32m · N 32m",
            config[SemanticsProperties.StateDescription],
        )
        val actions = config[SemanticsActions.CustomActions]
        assertEquals(
            listOf("Pan north", "Pan south", "Pan east", "Pan west", "Zoom In", "Zoom Out", "Select", "Reset"),
            actions.map { it.label },
        )
        actions.forEach { action ->
            assertTrue("Expected custom action ${action.label} to return true", action.action())
        }
        assertEquals(
            listOf("north", "south", "east", "west", "zoom_in", "zoom_out", "select", "reset"),
            triggered,
        )
    }

    @Test
    fun handleParcelGridKeyEventRoutesDirectionalZoomConfirmResetAndIgnoresKeyUp() {
        val events = mutableListOf<String>()
        fun dispatch(key: Key, type: KeyEventType = KeyEventType.KeyDown): Boolean = ParcelGridAccessibility.handleParcelGridKeyEvent(
            key = key,
            type = type,
            onMoveNorth = { events += "north" },
            onMoveSouth = { events += "south" },
            onMoveEast = { events += "east" },
            onMoveWest = { events += "west" },
            onZoomIn = { events += "zoom_in" },
            onZoomOut = { events += "zoom_out" },
            onConfirm = { events += "confirm" },
            onReset = { events += "reset" },
        )

        assertTrue(dispatch(Key.DirectionUp))
        assertTrue(dispatch(Key.DirectionDown))
        assertTrue(dispatch(Key.DirectionRight))
        assertTrue(dispatch(Key.DirectionLeft))
        assertTrue(dispatch(Key.Plus))
        assertTrue(dispatch(Key.Minus))
        assertTrue(dispatch(Key.Enter))
        assertTrue(dispatch(Key.Spacebar))
        assertTrue(dispatch(Key.R))
        assertTrue(dispatch(Key.Escape))

        assertFalse(dispatch(Key.DirectionUp, KeyEventType.KeyUp))
        assertFalse(dispatch(Key.Enter, KeyEventType.KeyUp))
        assertFalse(dispatch(Key.A, KeyEventType.KeyDown))

        assertEquals(
            listOf("north", "south", "east", "west", "zoom_in", "zoom_out", "confirm", "confirm", "reset", "reset"),
            events,
        )
    }

    @Test
    fun keyboardPanAndSelectionClampToRegionOn4mGrid() {
        // At 1x zoom, viewport spans full 256m so center stays at 128m
        assertEquals(128f to 128f, ParcelGridAccessibility.panCenter(128f, 128f, 32f, -32f, zoom = 1f))

        // At 2x zoom, valid center range is 64..192 on 4m boundaries
        assertEquals(192f to 64f, ParcelGridAccessibility.panCenter(184f, 72f, 32f, -32f, zoom = 2f))

        // At 1.5x zoom, clamped center still lands on 4m boundaries
        val (clampedX, clampedY) = ParcelGridAccessibility.panCenter(160f, 96f, 64f, -64f, zoom = 1.5f)
        assertTrue(ParcelSelectionBounds.isAlignedToGrid(clampedX))
        assertTrue(ParcelSelectionBounds.isAlignedToGrid(clampedY))
        assertTrue(clampedX in 0f..256f && clampedY in 0f..256f)

        // Initializing selection with null creates a valid 4m-snapped 16x16 box
        val initial = ParcelGridAccessibility.nudgeOrInitSelection(null, centerX = 128f, centerY = 128f, deltaX = 4f, deltaY = 0f)
        assertTrue(initial.isValid())
        assertEquals(ParcelSelectionBounds(120f, 120f, 136f, 136f), initial)

        // Nudging clamps to 0..256 without shrinking or going off-grid
        val eastClamped = ParcelGridAccessibility.nudgeOrInitSelection(
            current = ParcelSelectionBounds(240f, 0f, 256f, 16f),
            centerX = 128f,
            centerY = 128f,
            deltaX = 16f,
            deltaY = -16f,
        )
        assertTrue(eastClamped.isValid())
        assertEquals(ParcelSelectionBounds(240f, 0f, 256f, 16f), eastClamped)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun parcelGridCanvasExposesSemanticsFocusabilityAndKeyboardControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val parcel = sampleParcel(owner = ownerId)
        configureSession(app.host.session, ConnectionState.CONNECTED, ownerId, parcel = parcel)

        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParcelBoundsSelectorSection(
                    host = app.host,
                    parcel = parcel,
                    onFeedback = {},
                )
            }
        }

        val canvasNode = composeRule.onNodeWithTag("parcel_grid_canvas").performScrollTo()
        val semantics = canvasNode.fetchSemanticsNode().config
        assertTrue(
            "Expected parcel_grid_canvas to be focusable",
            semantics.contains(SemanticsProperties.Focused),
        )
        assertTrue(
            "Expected non-empty contentDescription",
            semantics[SemanticsProperties.ContentDescription].any { it.isNotBlank() },
        )
        assertTrue(
            "Expected non-empty stateDescription",
            semantics[SemanticsProperties.StateDescription].isNotBlank(),
        )
        val actions = semantics[SemanticsActions.CustomActions]
        assertEquals(8, actions.size)

        // Keyboard focus + arrow key initializes 4m-snapped selection, Plus zooms in, R resets
        val _ = canvasNode.requestFocus().performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.Plus)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_selection_bounds_text").assertTextContains("W 120m · S 120m · E 136m · N 136m", substring = true)
        val _ = composeRule.onNodeWithTag("parcel_grid_zoom_label").assertTextContains("1.5×", substring = true)

        val _ = canvasNode.performKeyInput {
            pressKey(Key.DirectionRight)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_selection_bounds_text").assertTextContains("W 124m · S 120m · E 140m · N 136m", substring = true)

        val _ = canvasNode.performKeyInput {
            pressKey(Key.R)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_grid_zoom_label").assertTextContains("1.0×", substring = true)
        val _ = composeRule.onNodeWithTag("parcel_selection_area_text").assertTextContains("—", substring = true)

        // TalkBack custom action Select initializes selection at center
        val selectAction = canvasNode.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .first { it.label == "Select" }
        composeRule.runOnIdle {
            assertTrue(selectAction.action())
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_selection_bounds_text").assertTextContains("W 120m · S 120m · E 136m · N 136m", substring = true)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun keyboardConfirmWhileDisconnectedSelectsBoundsWithoutThrowing() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val parcel = sampleParcel(owner = ownerId)
        configureSession(app.host.session, ConnectionState.DISCONNECTED, ownerId, parcel = parcel)

        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ParcelBoundsSelectorSection(
                    host = app.host,
                    parcel = parcel,
                    onFeedback = {},
                )
            }
        }

        val canvasNode = composeRule.onNodeWithTag("parcel_grid_canvas").performScrollTo()
        val _ = canvasNode.requestFocus().performKeyInput {
            pressKey(Key.Enter)
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("parcel_selection_bounds_text").assertTextContains("W 120m · S 120m · E 136m · N 136m", substring = true)
        val _ = composeRule.onNodeWithTag("parcel_subdivide_btn").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_join_btn").assertIsNotEnabled()
    }
}
