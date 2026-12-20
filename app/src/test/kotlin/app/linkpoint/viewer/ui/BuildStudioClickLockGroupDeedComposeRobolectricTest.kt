package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.SimObject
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests for Build Studio Click Action, Locked toggle + transform/delete
 * guards, Group selector, and Deed to Group with confirmation dialog.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioClickLockGroupDeedComposeRobolectricTest {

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
    private fun configureConnectedSession(
        session: ViewerSession,
        groups: List<GroupInfo> = emptyList(),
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

        val groupsField = ViewerSession::class.java.getDeclaredField("_groups")
        groupsField.isAccessible = true
        val groupsFlow = groupsField.get(session) as MutableStateFlow<List<GroupInfo>>
        groupsFlow.value = groups

        seedObjectProperties(session, props)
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

    @Test
    fun disconnectedObjectTabShowsAllTenClickActionsAndLockedDisabledWith48dpTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selected = SimObject(
            localId = 42L,
            fullId = UUID.randomUUID(),
            clickAction = ClickAction.SIT,
        )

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
        composeRule.waitForIdle()

        val lockedToggle = composeRule.onNodeWithTag("build_flag_locked")
        val _ = lockedToggle.performScrollTo()
        val _ = lockedToggle.assertIsNotEnabled()

        val allClickActionTags = listOf(
            "build_click_action_touch",
            "build_click_action_sit",
            "build_click_action_buy",
            "build_click_action_pay",
            "build_click_action_open",
            "build_click_action_play",
            "build_click_action_open_media",
            "build_click_action_zoom",
            "build_click_action_none",
            "build_click_action_ignore",
        )
        for (tag in allClickActionTags) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo()
            val _ = node.assertHeightIsAtLeast(48.dp)
            val _ = node.assertIsNotEnabled()
        }
        val _ = composeRule.onNodeWithTag("build_click_action_sit").assertIsSelected()
    }

    @Test
    fun connectedObjectTabClickActionSelectionUpdatesLocalSceneObject() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 77L, fullId = objId, clickAction = ClickAction.TOUCH)
        app.host.session.scene.putForTest(selected)
        configureConnectedSession(app.host.session)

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
        composeRule.waitForIdle()

        val payChip = composeRule.onNodeWithTag("build_click_action_pay")
        val _ = payChip.performScrollTo()
        val _ = payChip.assertIsEnabled()
        val _ = payChip.performClick()
        composeRule.waitForIdle()

        assertEquals(ClickAction.PAY, app.host.session.scene.get(selected.localId)?.clickAction)
        val _ = composeRule.onNodeWithTag("build_click_action_pay").assertIsSelected()
    }

    @Test
    fun lockedObjectDisablesTransformEditsAndShowsLockedDeleteWarning() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val selected = SimObject(localId = 88L, fullId = objId)
        app.host.session.scene.putForTest(selected)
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
                    ownerId = ownerId,
                    baseMask = ObjectPermissionsLogic.PERM_ALL,
                    ownerMask = lockedMask,
                    name = "Protected Chair",
                ),
            ),
        )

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
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_locked_notice").performScrollTo().assertExists()
        val _ = composeRule.onNodeWithTag("build_pos_x").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("build_apply_transform").performScrollTo().assertIsNotEnabled()

        // Switch to Create tab and tap Delete -> should warn that the object is locked
        composeRule.runOnUiThread {
            app.host.subViews.select(ScreenSubViewRegistry.SCREEN_BUILD, "create")
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("build_delete").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("Delete Locked Object?").assertExists()
        val _ = composeRule.onNodeWithTag("build_delete_confirm").assertExists()
    }

    @Test
    fun permissionsTabGroupPickerAssignsSelectedGroup() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val selected = SimObject(localId = 95L, fullId = objId)
        app.host.session.scene.putForTest(selected)
        val guild = GroupInfo(
            id = groupId,
            name = "Parcel Managers",
            acceptNotices = true,
            powers = GroupPowers.GP_OBJECT_DEED,
        )
        configureConnectedSession(
            session = app.host.session,
            groups = listOf(guild),
            props = mapOf(
                objId to ObjectInspectInfo(
                    objectId = objId,
                    ownerId = ownerId,
                    groupId = null,
                    baseMask = ObjectPermissionsLogic.PERM_ALL,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupMask = 0L,
                    name = "Security Orb",
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioSheet(
                    host = app.host,
                    selectedObject = selected,
                    initialTab = BuildStudioTab.PERMISSIONS,
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_perm_group_select").performScrollTo().performClick()
        composeRule.waitForIdle()

        val option = composeRule.onNodeWithTag("build_group_option_$groupId")
        val _ = option.assertHeightIsAtLeast(48.dp)
        val _ = option.performClick()
        composeRule.waitForIdle()

        assertEquals(groupId, app.host.session.objectProperties.value[objId]?.groupId)
        val _ = composeRule.onNodeWithTag("build_perm_group_name")
            .performScrollTo()
            .assertTextContains("Parcel Managers", substring = true)
    }

    @Test
    fun permissionsTabGroupSelectionAndDeedRequireConfirmationDialog() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val selected = SimObject(localId = 99L, fullId = objId)
        app.host.session.scene.putForTest(selected)
        val buildersGroup = GroupInfo(
            id = groupId,
            name = "Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.GP_OBJECT_DEED,
        )
        configureConnectedSession(
            session = app.host.session,
            groups = listOf(buildersGroup),
            props = mapOf(
                objId to ObjectInspectInfo(
                    objectId = objId,
                    ownerId = ownerId,
                    groupId = groupId,
                    baseMask = ObjectPermissionsLogic.PERM_ALL,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupMask = ObjectPermissionsLogic.GROUP_SHARE_MASK,
                    name = "Parcel Radio",
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioSheet(
                    host = app.host,
                    selectedObject = selected,
                    initialTab = BuildStudioTab.PERMISSIONS,
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_perm_group_name")
            .performScrollTo()
            .assertTextContains("Builders Guild", substring = true)
        val groupSelectBtn = composeRule.onNodeWithTag("build_perm_group_select")
        val _ = groupSelectBtn.performScrollTo().assertHeightIsAtLeast(48.dp).assertIsEnabled()

        val deedBtn = composeRule.onNodeWithTag("build_perm_deed")
        val _ = deedBtn.performScrollTo().assertHeightIsAtLeast(48.dp).assertIsEnabled()

        // Single tap opens confirmation dialog and MUST NOT deed yet
        val _ = deedBtn.performClick()
        composeRule.waitForIdle()
        assertNotNull(
            "Single tap on Deed must open confirmation without transferring ownership yet",
            app.host.session.objectProperties.value[objId]?.ownerId,
        )
        val _ = composeRule.onNodeWithTag("build_deed_confirm").assertExists()

        // Confirming executes the deed and updates ownership state to group-owned
        val _ = composeRule.onNodeWithTag("build_deed_confirm").performClick()
        composeRule.waitForIdle()
        assertNull(app.host.session.objectProperties.value[objId]?.ownerId)
        assertEquals(groupId, app.host.session.objectProperties.value[objId]?.groupId)
    }

    @Test
    fun permissionsTabDisablesDeedWhenNotSharedWithGroup() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val selected = SimObject(localId = 100L, fullId = objId)
        app.host.session.scene.putForTest(selected)
        val buildersGroup = GroupInfo(
            id = groupId,
            name = "Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.GP_OBJECT_DEED,
        )
        configureConnectedSession(
            session = app.host.session,
            groups = listOf(buildersGroup),
            props = mapOf(
                objId to ObjectInspectInfo(
                    objectId = objId,
                    ownerId = ownerId,
                    groupId = groupId,
                    baseMask = ObjectPermissionsLogic.PERM_ALL,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupMask = 0L,
                    name = "Unshared Radio",
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BuildStudioSheet(
                    host = app.host,
                    selectedObject = selected,
                    initialTab = BuildStudioTab.PERMISSIONS,
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("build_perm_deed").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("build_perm_deed_hint").performScrollTo().assertExists()
    }
}
