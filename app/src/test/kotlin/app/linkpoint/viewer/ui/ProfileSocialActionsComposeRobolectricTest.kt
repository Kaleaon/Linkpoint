package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.model.TrackedFriendLocation
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Packet
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h900dp", application = TestLinkpointApp::class)
class ProfileSocialActionsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeCircuit: Circuit? = null

    private val selfId = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val residentId = UUID.fromString("20000000-0000-4000-8000-000000000002")
    private val groupDirectId = UUID.fromString("30000000-0000-4000-8000-000000000003")
    private val groupProfileMaskId = UUID.fromString("40000000-0000-4000-8000-000000000004")
    private val groupNoInviteId = UUID.fromString("50000000-0000-4000-8000-000000000005")
    private val officerRoleId = UUID.fromString("60000000-0000-4000-8000-000000000006")

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setConnectionState(app.host.session, ConnectionState.DISCONNECTED)
        seedFriends(app.host.session, emptyList())
        seedGroups(app.host.session, emptyList(), emptyMap(), emptyMap())
        app.host.session.clearTrackedFriendLocation()
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun setConnectionState(session: ViewerSession, state: ConnectionState) {
        val field = ViewerSession::class.java.getDeclaredField("_state")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<ConnectionState>).value = state
    }

    @Suppress("UNCHECKED_CAST")
    private fun seedFriends(session: ViewerSession, friends: List<Friend>) {
        val field = ViewerSession::class.java.getDeclaredField("_friends")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<List<Friend>>).value = friends
    }

    @Suppress("UNCHECKED_CAST")
    private fun seedGroups(
        session: ViewerSession,
        groups: List<GroupInfo>,
        profiles: Map<UUID, GroupProfile>,
        roles: Map<UUID, List<GroupRoleData>>,
    ) {
        val groupsField = ViewerSession::class.java.getDeclaredField("_groups")
        groupsField.isAccessible = true
        (groupsField.get(session) as MutableStateFlow<List<GroupInfo>>).value = groups

        val profilesField = ViewerSession::class.java.getDeclaredField("_groupProfiles")
        profilesField.isAccessible = true
        (profilesField.get(session) as MutableStateFlow<Map<UUID, GroupProfile>>).value = profiles

        val rolesField = ViewerSession::class.java.getDeclaredField("_groupRoles")
        rolesField.isAccessible = true
        (rolesField.get(session) as MutableStateFlow<Map<UUID, List<GroupRoleData>>>).value = roles
    }

    private fun configureConnectedSession(
        session: ViewerSession,
        friends: List<Friend> = emptyList(),
        groups: List<GroupInfo> = emptyList(),
        groupProfiles: Map<UUID, GroupProfile> = emptyMap(),
        groupRoles: Map<UUID, List<GroupRoleData>> = emptyMap(),
    ) {
        val sessionId = UUID.randomUUID()
        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, selfId)

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, sessionId)

        val loginField = ViewerSession::class.java.getDeclaredField("login")
        loginField.isAccessible = true
        loginField.set(
            session,
            LoginResult(
                agentId = selfId.toString(),
                sessionId = sessionId.toString(),
                secureSessionId = UUID.randomUUID().toString(),
                circuitCode = 42,
                simIp = "127.0.0.1",
                simPort = 9000,
                seedCapability = "",
                firstName = "Self",
                lastName = "Tester",
                regionX = 1000,
                regionY = 1000,
                message = "Welcome",
                buddies = emptyList(),
                inventoryRootId = null,
                mfaHash = null,
                raw = emptyMap(),
            ),
        )

        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = Circuit(
            scope = testScope,
            remote = InetSocketAddress("127.0.0.1", 9000),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuitField.set(session, activeCircuit)

        seedFriends(session, friends)
        seedGroups(session, groups, groupProfiles, groupRoles)
        setConnectionState(session, ConnectionState.CONNECTED)
    }

    @Suppress("UNCHECKED_CAST")
    private fun drainQueuedPackets(): List<Packet> {
        val circuit = activeCircuit ?: return emptyList()
        val queueField = Circuit::class.java.getDeclaredField("sendQueue")
        queueField.isAccessible = true
        val queue = queueField.get(circuit) as Channel<ByteArray>
        val packets = mutableListOf<Packet>()
        while (true) {
            val raw = queue.tryReceive().getOrNull() ?: break
            packets += PacketCodec.decode(raw, raw.size)
        }
        return packets
    }

    @Test
    fun nonFriendResidentProfileExposesRequestTpInviteToGroupAndGroupsTabInvite() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        configureConnectedSession(app.host.session)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = residentId,
                    name = "Aria Resident",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val _ = drainQueuedPackets()

        val requestTpBtn = composeRule.onNodeWithTag("profile_request_tp_btn")
        val _ = requestTpBtn.performScrollTo()
        val _ = requestTpBtn.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)

        val inviteBtn = composeRule.onNodeWithTag("profile_invite_group_btn")
        val _ = inviteBtn.performScrollTo()
        val _ = inviteBtn.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)

        val addFriendBtn = composeRule.onNodeWithTag("profile_add_friend_btn")
        val _ = addFriendBtn.performScrollTo()
        val _ = addFriendBtn.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("profile_find_on_map_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_friend_controls_btn").assertDoesNotExist()

        // Tap Request TP and confirm inline feedback + UDP packet sent
        val _ = requestTpBtn.performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("profile_status_text")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_profile_request_tp_sent, "Aria Resident"))
        assertTrue(
            "Request TP must queue ImprovedInstantMessage",
            drainQueuedPackets().any { it.messageId == Msg.ImprovedInstantMessage },
        )

        // Switch to Groups tab and verify Invite to Group button in header
        val _ = composeRule.onNodeWithTag("profile_tab_groups").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("profile_groups_invite_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun ownProfileHidesAllResidentSocialActionsAndGroupsTabInvite() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        configureConnectedSession(app.host.session)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = selfId,
                    name = "Self Tester",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("profile_offer_tp_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_request_tp_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_invite_group_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_add_friend_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_find_on_map_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_friend_controls_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_block_btn").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("profile_tab_groups").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_groups_invite_btn").assertDoesNotExist()
    }

    @Test
    fun friendProfileGatesFindOnMapAndNavigatesToMapWhenGranted() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var dismissed = false
        val friendWithoutMap = Friend(
            id = residentId,
            name = "Aria Resident",
            online = true,
            rightsGiven = FriendRights.ONLINE,
            rightsHas = FriendRights.ONLINE,
        )
        configureConnectedSession(app.host.session, friends = listOf(friendWithoutMap))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = residentId,
                    name = "Aria Resident",
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        // Friend profile hides Add Friend and shows Find on Map (disabled without MAP right) + Friend Controls
        composeRule.onNodeWithTag("profile_add_friend_btn").assertDoesNotExist()
        val findBtn = composeRule.onNodeWithTag("profile_find_on_map_btn")
        val _ = findBtn.performScrollTo()
        val _ = findBtn.assertIsDisplayed().assertIsNotEnabled().assertHeightIsAtLeast(48.dp)

        val controlsBtn = composeRule.onNodeWithTag("profile_friend_controls_btn")
        val _ = controlsBtn.performScrollTo()
        val _ = controlsBtn.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)

        // Offline friend WITH MAP right still keeps Find on Map disabled
        seedFriends(
            app.host.session,
            listOf(friendWithoutMap.copy(online = false, rightsHas = FriendRights.ONLINE or FriendRights.MAP)),
        )
        composeRule.waitForIdle()
        val _ = findBtn.performScrollTo().assertIsNotEnabled()

        // Online friend WITH MAP right enables Find on Map and switches to Map tab + tracks friend
        seedFriends(
            app.host.session,
            listOf(friendWithoutMap.copy(online = true, rightsHas = FriendRights.ONLINE or FriendRights.MAP)),
        )
        composeRule.waitForIdle()
        val _ = findBtn.performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertTrue("Find on Map must dismiss profile dialog", dismissed)
        assertEquals("MAP", app.host.activeAppTab.value)
        val tracked = app.host.session.trackedFriendLocation.value
        assertNotNull("Find on Map must start tracking friend location", tracked)
        assertEquals(residentId, tracked!!.friendId)
        assertEquals(TrackedFriendLocation.Status.SEARCHING, tracked.status)
    }

    @Test
    fun friendControlsSheetUpdatesPermissionsLiveAndRemovalRestoresAddFriend() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val friend = Friend(
            id = residentId,
            name = "Aria Resident",
            online = true,
            rightsGiven = FriendRights.ONLINE,
            rightsHas = FriendRights.ONLINE,
        )
        configureConnectedSession(app.host.session, friends = listOf(friend))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = residentId,
                    name = "Aria Resident",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Open Friend Controls sheet
        val _ = composeRule.onNodeWithTag("profile_friend_controls_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("profile_friend_controls_dialog").assertIsDisplayed()

        val onlineSwitch = composeRule.onNodeWithTag("profile_friend_right_online_$residentId")
        val mapSwitch = composeRule.onNodeWithTag("profile_friend_right_map_$residentId")
        val modifySwitch = composeRule.onNodeWithTag("profile_friend_right_modify_$residentId")

        val _ = onlineSwitch.assertIsOn().assertHeightIsAtLeast(48.dp)
        val _ = mapSwitch.assertIsOff().assertHeightIsAtLeast(48.dp)
        val _ = modifySwitch.assertIsOff().assertHeightIsAtLeast(48.dp)

        // Grant MAP and MODIFY permissions and verify immediate state update
        val _ = mapSwitch.performClick()
        composeRule.waitForIdle()
        val _ = mapSwitch.assertIsOn()
        assertEquals(
            FriendRights.ONLINE or FriendRights.MAP,
            app.host.session.friends.value.first { it.id == residentId }.rightsGiven,
        )

        val _ = modifySwitch.performClick()
        composeRule.waitForIdle()
        val _ = modifySwitch.assertIsOn()
        assertEquals(
            FriendRights.ONLINE or FriendRights.MAP or FriendRights.MODIFY,
            app.host.session.friends.value.first { it.id == residentId }.rightsGiven,
        )
        val _ = composeRule.onNodeWithTag("profile_friend_controls_status")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_profile_friend_permissions_updated, "Aria Resident"))

        // Tap Remove Friend -> cancel first -> friend remains
        val _ = composeRule.onNodeWithTag("profile_remove_friend_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_remove_confirm_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("friend_remove_cancel_button").performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.session.friends.value.any { it.id == residentId })

        // Tap Remove Friend -> confirm -> friend removed, dialog closed, Add Friend restored
        val _ = composeRule.onNodeWithTag("profile_remove_friend_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_remove_confirm_button")
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertFalse(app.host.session.friends.value.any { it.id == residentId })
        composeRule.onNodeWithTag("profile_friend_controls_dialog").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("profile_status_text")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_profile_friend_removed, "Aria Resident"))
        val _ = composeRule.onNodeWithTag("profile_add_friend_btn").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("profile_find_on_map_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_friend_controls_btn").assertDoesNotExist()
    }

    @Test
    fun inviteToGroupDialogFiltersByMemberInviteLoadsRolesAndSendsInvite() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val directGroup = GroupInfo(
            id = groupDirectId,
            name = "Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.MEMBER_INVITE,
        )
        val profileMaskGroup = GroupInfo(
            id = groupProfileMaskId,
            name = "Sky Architects",
            acceptNotices = true,
            powers = 0L,
        )
        val noInviteGroup = GroupInfo(
            id = groupNoInviteId,
            name = "Read Only Club",
            acceptNotices = true,
            powers = GroupPowers.NOTICES_RECEIVE,
        )
        val profileWithInvite = GroupProfile(
            groupId = groupProfileMaskId,
            name = "Sky Architects",
            charter = "",
            memberTitle = "Architect",
            founderId = selfId,
            insigniaId = Messages.NULL_UUID,
            membershipFee = 0,
            openEnrollment = false,
            memberCount = 12,
            roleCount = 2,
            powersMask = GroupPowers.MEMBER_INVITE,
        )
        val officerRole = GroupRoleData(
            roleId = officerRoleId,
            name = "Officer",
            title = "Officer",
            description = "Group officers",
            powers = GroupPowers.MEMBER_INVITE,
            memberCount = 2,
        )

        configureConnectedSession(
            session = app.host.session,
            groups = listOf(directGroup, profileMaskGroup, noInviteGroup),
            groupProfiles = mapOf(groupProfileMaskId to profileWithInvite),
            groupRoles = mapOf(groupProfileMaskId to listOf(officerRole)),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = residentId,
                    name = "Aria Resident",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val _ = drainQueuedPackets()

        // Open Invite to Group dialog
        val _ = composeRule.onNodeWithTag("profile_invite_group_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("profile_group_invite_dialog").assertIsDisplayed()

        // Only groups with MEMBER_INVITE (either direct powers or profile powersMask) are listed
        val _ = composeRule.onNodeWithTag("profile_group_invite_group_$groupDirectId")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("profile_group_invite_group_$groupProfileMaskId")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("profile_group_invite_group_$groupNoInviteId").assertDoesNotExist()

        // Send button disabled until a group is selected
        val _ = composeRule.onNodeWithTag("profile_group_invite_send_btn").assertIsNotEnabled()

        // Select Sky Architects -> requests roles & defaults role to Everyone
        val _ = composeRule.onNodeWithTag("profile_group_invite_group_$groupProfileMaskId").performClick()
        composeRule.waitForIdle()
        assertTrue(
            "Selecting a group must queue GroupRoleDataRequest",
            drainQueuedPackets().any { it.messageId == Msg.GroupRoleDataRequest },
        )
        val roleBtn = composeRule.onNodeWithTag("profile_group_invite_role_btn")
        val _ = roleBtn
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains(app.getString(R.string.group_invite_role_everyone))

        // Pick loaded Officer role
        val _ = roleBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("profile_group_invite_role_$officerRoleId").performClick()
        composeRule.waitForIdle()
        val _ = roleBtn.assertTextContains("Officer")

        // Send invite -> transmits UDP packet, dismisses dialog, updates profile status
        val _ = composeRule.onNodeWithTag("profile_group_invite_send_btn")
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            "Confirming group invite must queue InviteGroupRequest",
            drainQueuedPackets().any { it.messageId == Msg.InviteGroupRequest },
        )
        composeRule.onNodeWithTag("profile_group_invite_dialog").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("profile_status_text")
            .assertIsDisplayed()
            .assertTextContains(
                app.getString(R.string.social_profile_group_invite_sent, "Aria Resident", "Sky Architects"),
            )
    }

    @Test
    fun inviteToGroupDialogShowsEmptyStateWhenNoGroupsGrantMemberInvite() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val noInviteGroup = GroupInfo(
            id = groupNoInviteId,
            name = "Read Only Club",
            acceptNotices = true,
            powers = GroupPowers.NOTICES_RECEIVE,
        )
        configureConnectedSession(
            session = app.host.session,
            groups = listOf(noInviteGroup),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = residentId,
                    name = "Aria Resident",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_invite_group_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_group_invite_empty")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.social_profile_group_invite_empty))
        val _ = composeRule.onNodeWithTag("profile_group_invite_send_btn").assertIsNotEnabled()
    }

    @Test
    fun disconnectedSessionDisablesAllMutatingProfileAndFriendSheetActions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val friend = Friend(
            id = residentId,
            name = "Aria Resident",
            online = true,
            rightsGiven = FriendRights.ONLINE,
            rightsHas = FriendRights.ONLINE or FriendRights.MAP,
        )
        configureConnectedSession(app.host.session, friends = listOf(friend))
        setConnectionState(app.host.session, ConnectionState.DISCONNECTED)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProfileExtrasDialog(
                    host = app.host,
                    id = residentId,
                    name = "Aria Resident",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("profile_offer_tp_btn").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("profile_request_tp_btn").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("profile_invite_group_btn").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("profile_find_on_map_btn").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("profile_block_btn").performScrollTo().assertIsNotEnabled()

        // Groups tab invite button is also disabled while disconnected
        val _ = composeRule.onNodeWithTag("profile_tab_groups").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("profile_groups_invite_btn").assertIsNotEnabled()

        // Friend Controls sheet opens read-only with all mutating controls disabled
        val _ = composeRule.onNodeWithTag("profile_friend_controls_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("profile_friend_right_online_$residentId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("profile_friend_right_map_$residentId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("profile_friend_right_modify_$residentId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("profile_remove_friend_btn").assertIsNotEnabled()
    }
}
