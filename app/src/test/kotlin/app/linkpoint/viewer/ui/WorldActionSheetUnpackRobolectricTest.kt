package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests verifying that [WorldActionSheet]'s Unpack action
 * resolves and passes the linkset root prim (`worldActionRoot`) rather than a tapped child prim.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class WorldActionSheetUnpackRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeCircuit: Circuit? = null

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.session.scene.clear()
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureConnectedSession(
        session: ViewerSession,
        selfId: UUID,
        objectProps: Map<UUID, ObjectPropertiesInfo> = emptyMap(),
    ) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        val stateFlow = stateField.get(session) as MutableStateFlow<ConnectionState>
        stateFlow.value = ConnectionState.CONNECTED

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, selfId)

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, UUID.randomUUID())

        val propsField = ViewerSession::class.java.getDeclaredField("_objectProperties")
        propsField.isAccessible = true
        val propsFlow = propsField.get(session) as MutableStateFlow<Map<UUID, ObjectPropertiesInfo>>
        propsFlow.value = objectProps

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

    @Test
    fun tappingUnpackOnChildPrimPassesLinksetRootPrimAndRootName() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val rootFullId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val childFullId = UUID.fromString("33333333-3333-4333-8333-333333333333")

        val rootPrim = SimObject(
            localId = 100L,
            fullId = rootFullId,
            parentId = 0L,
            ownerId = selfId,
            position = Vec3(128f, 128f, 25f),
        )
        val childPrim = SimObject(
            localId = 101L,
            fullId = childFullId,
            parentId = rootPrim.localId,
            ownerId = selfId,
            position = Vec3(0f, 0f, 0.5f),
        )

        app.host.session.scene.clear()
        app.host.session.scene.putForTest(rootPrim)
        app.host.session.scene.putForTest(childPrim)
        configureConnectedSession(
            session = app.host.session,
            selfId = selfId,
            objectProps = mapOf(
                rootFullId to ObjectPropertiesInfo(objectId = rootFullId, name = "Multi-Prim Outfit Box", ownerId = selfId),
                childFullId to ObjectPropertiesInfo(objectId = childFullId, name = "Box Lid", ownerId = selfId),
            ),
        )

        val unpackedCalls = mutableListOf<Pair<SimObject, String?>>()
        val childHit = PickHit(
            obj = childPrim,
            distance = 3.5f,
            worldPoint = Vec3(128f, 128f, 25.5f),
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3.ZERO,
            isAvatar = false,
            fullId = childFullId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldActionSheet(
                    host = app.host,
                    hit = childHit,
                    avatarComplexity = null,
                    onFocusCamera = {},
                    onUnpackRezzedObject = { target, name -> unpackedCalls += target to name },
                    onDismiss = {},
                )
            }
        }

        val buildAccordion = composeRule.onNodeWithTag("world_action_accordion_build_inventory")
        val _ = buildAccordion.performScrollTo().assertIsDisplayed()
        val _ = buildAccordion.performClick()
        composeRule.waitForIdle()

        val unpackChip = composeRule.onNodeWithTag("world_action_unpack")
        val _ = unpackChip.performScrollTo().assertIsDisplayed()
        val _ = unpackChip.performClick()
        composeRule.waitForIdle()

        assertEquals(1, unpackedCalls.size)
        assertEquals("Unpack must target the linkset root prim", rootPrim.localId, unpackedCalls.single().first.localId)
        assertEquals("Unpack must pass the root prim's fullId", rootFullId, unpackedCalls.single().first.fullId)
        assertEquals("Multi-Prim Outfit Box", unpackedCalls.single().second)
    }

    @Test
    fun tappingUnpackOnStandalonePrimPassesPrimItself() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val soloFullId = UUID.fromString("44444444-4444-4444-8444-444444444444")

        val soloPrim = SimObject(
            localId = 200L,
            fullId = soloFullId,
            parentId = 0L,
            ownerId = selfId,
            position = Vec3(128f, 128f, 25f),
        )

        app.host.session.scene.clear()
        app.host.session.scene.putForTest(soloPrim)
        configureConnectedSession(
            session = app.host.session,
            selfId = selfId,
            objectProps = mapOf(
                soloFullId to ObjectPropertiesInfo(objectId = soloFullId, name = "Single Prim Box", ownerId = selfId),
            ),
        )

        val unpackedCalls = mutableListOf<Pair<SimObject, String?>>()
        val soloHit = PickHit(
            obj = soloPrim,
            distance = 2.0f,
            worldPoint = Vec3(128f, 128f, 25f),
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3.ZERO,
            isAvatar = false,
            fullId = soloFullId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldActionSheet(
                    host = app.host,
                    hit = soloHit,
                    avatarComplexity = null,
                    onFocusCamera = {},
                    onUnpackRezzedObject = { target, name -> unpackedCalls += target to name },
                    onDismiss = {},
                )
            }
        }

        val buildAccordion = composeRule.onNodeWithTag("world_action_accordion_build_inventory")
        val _ = buildAccordion.performScrollTo().assertIsDisplayed()
        val _ = buildAccordion.performClick()
        composeRule.waitForIdle()

        val unpackChip = composeRule.onNodeWithTag("world_action_unpack")
        val _ = unpackChip.performScrollTo().assertIsDisplayed()
        val _ = unpackChip.performClick()
        composeRule.waitForIdle()

        assertEquals(1, unpackedCalls.size)
        assertEquals(soloPrim.localId, unpackedCalls.single().first.localId)
        assertEquals("Single Prim Box", unpackedCalls.single().second)
    }
}
