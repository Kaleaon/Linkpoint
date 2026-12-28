package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupBanListState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupMembersState
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.model.GroupTitle
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp", application = TestLinkpointApp::class)
class GroupDialogsAndLoadersComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var activeCircuit: Circuit? = null

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher = SemanticsMatcher.expectValue(
        SemanticsProperties.LiveRegion,
        mode,
    )

    private fun hasButtonRole(): SemanticsMatcher = SemanticsMatcher.expectValue(
        SemanticsProperties.Role,
        Role.Button,
    )

    @After
    fun tearDown() {
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    private fun setSessionDisconnected(session: ViewerSession) {
        setSessionFlow(session, "_state", ConnectionState.RECONNECTING)
        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = null
        circuitField.set(session, null)
    }

    private fun setSessionConnected(session: ViewerSession, agentId: UUID = UUID.randomUUID()) {
        val sessionId = UUID.randomUUID()
        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, agentId)

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, sessionId)

        val loginField = ViewerSession::class.java.getDeclaredField("login")
        loginField.isAccessible = true
        loginField.set(
            session,
            LoginResult(
                agentId = agentId.toString(),
                sessionId = sessionId.toString(),
                secureSessionId = UUID.randomUUID().toString(),
                circuitCode = 1234,
                simIp = "127.0.0.1",
                simPort = 9000,
                seedCapability = "",
                firstName = "Test",
                lastName = "Resident",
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

        setSessionFlow(session, "_state", ConnectionState.CONNECTED)
    }

    @Test
    fun roleEditorDialogPreservesInputOnDisconnectAndSavesOnReconnect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000001")
        setSessionDisconnected(app.host.session)
        var dismissed = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoleEditorDialog(
                    host = app.host,
                    groupId = groupId,
                    existingRole = null,
                    isOwnersRole = false,
                    effectivePowers = GroupPowers.ROLE_CREATE or GroupPowers.ROLE_PROPERTIES or GroupPowers.ROLE_CHANGE_ACTIONS,
                    onDismiss = { dismissed++ },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_role_editor_reconnecting_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("group_role_name_input").performTextInput("Builders")
        composeRule.onNodeWithTag("group_role_title_input").performTextInput("Master Builder")
        composeRule.onNodeWithTag("group_role_description_input").performTextInput("Can build on parcel")

        val _ = composeRule.onNodeWithTag("group_role_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(0, dismissed)
        val _ = composeRule.onNodeWithTag("group_role_editor_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains(app.getString(R.string.shell_reconnecting_action_unavailable))
        val _ = composeRule.onNodeWithTag("group_role_name_input").performScrollTo().assertTextContains("Builders")
        val _ = composeRule.onNodeWithTag("group_role_title_input").performScrollTo().assertTextContains("Master Builder")
        val _ = composeRule.onNodeWithTag("group_role_description_input").performScrollTo().assertTextContains("Can build on parcel")

        setSessionConnected(app.host.session)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_role_editor_reconnecting_banner").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("group_role_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun editGroupInfoDialogPreservesFieldsOnDisconnectAndSavesOnReconnect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000002")
        val group = GroupInfo(id = groupId, name = "Architects", acceptNotices = true)
        setSessionDisconnected(app.host.session)
        var dismissed = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EditGroupInfoDialog(
                    host = app.host,
                    group = group,
                    profile = null,
                    onDismiss = { dismissed++ },
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_edit_info_reconnecting_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("group_edit_charter_input").performTextInput("Weekly build jam charter")
        composeRule.onNodeWithTag("group_edit_fee_input").performTextInput("5")

        val _ = composeRule.onNodeWithTag("group_edit_info_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(0, dismissed)
        val _ = composeRule.onNodeWithTag("group_edit_info_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains(app.getString(R.string.shell_reconnecting_action_unavailable))
        val _ = composeRule.onNodeWithTag("group_edit_charter_input").performScrollTo().assertTextContains("Weekly build jam charter")
        val _ = composeRule.onNodeWithTag("group_edit_fee_input").performScrollTo().assertTextContains("50")

        setSessionConnected(app.host.session)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_edit_info_reconnecting_banner").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("group_edit_info_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun deleteRoleConfirmDialogHandlesDisconnectRejectionAndSuccess() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000003")
        val roleId = UUID.fromString("50000000-0000-0000-0000-000000000031")
        val role = GroupRoleData(
            roleId = roleId,
            name = "Officers",
            title = "Officer",
            description = "Group officers",
            powers = 0L,
            memberCount = 1,
        )

        setSessionDisconnected(app.host.session)
        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(GroupInfo(id = groupId, name = "Guild Hall", acceptNotices = true, powers = GroupPowers.ROLE_DELETE)),
        )
        setSessionFlow(app.host.session, "_groupRoles", mapOf(groupId to listOf(role)))
        setSessionFlow(app.host.session, "_groupProfiles", emptyMap<UUID, GroupProfile>())
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupsScreen(app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$groupId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_tab_roles").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_role_delete_$roleId").performClick()
        composeRule.waitForIdle()

        // Disconnected -> banner shown, confirm keeps dialog open with inline error.
        val _ = composeRule.onNodeWithTag("group_role_delete_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_role_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_role_delete_error")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains(app.getString(R.string.shell_reconnecting_action_unavailable))

        // Connected, but role matches ownerRole -> deleteGroupRole returns false -> stays open with rejection copy.
        setSessionConnected(app.host.session)
        setSessionFlow(
            app.host.session,
            "_groupProfiles",
            mapOf(
                groupId to GroupProfile(
                    groupId = groupId,
                    name = "Guild Hall",
                    charter = "",
                    memberTitle = "Member",
                    founderId = Messages.NULL_UUID,
                    insigniaId = Messages.NULL_UUID,
                    membershipFee = 0,
                    openEnrollment = false,
                    memberCount = 1,
                    roleCount = 1,
                    ownerRole = roleId,
                ),
            ),
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_role_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_role_delete_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.group_role_delete_rejected))

        // Connected and deletable role -> returns true and dismisses dialog.
        setSessionFlow(
            app.host.session,
            "_groupProfiles",
            mapOf(
                groupId to GroupProfile(
                    groupId = groupId,
                    name = "Guild Hall",
                    charter = "",
                    memberTitle = "Member",
                    founderId = Messages.NULL_UUID,
                    insigniaId = Messages.NULL_UUID,
                    membershipFee = 0,
                    openEnrollment = false,
                    memberCount = 1,
                    roleCount = 1,
                    ownerRole = UUID.randomUUID(),
                ),
            ),
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_role_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_role_delete_confirm_button").assertDoesNotExist()
    }

    @Test
    fun assignMemberRolesDialogHandlesDisconnectRejectionAndSuccess() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000004")
        val memberId = UUID.fromString("50000000-0000-0000-0000-000000000041")
        val officerRoleId = UUID.fromString("50000000-0000-0000-0000-000000000042")
        val member = GroupMember(
            agentId = memberId,
            contribution = 0,
            onlineStatus = "Online",
            agentPowers = 0L,
            title = "Member",
            isOwner = false,
        )
        val officerRole = GroupRoleData(
            roleId = officerRoleId,
            name = "Officers",
            title = "Officer",
            description = "",
            powers = 0L,
            memberCount = 0,
        )

        setSessionDisconnected(app.host.session)
        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(
                GroupInfo(
                    id = groupId,
                    name = "Craft Guild",
                    acceptNotices = true,
                    powers = GroupPowers.ROLE_ASSIGN_MEMBER or GroupPowers.ROLE_REMOVE_MEMBER,
                ),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_groupMembers",
            mapOf(
                groupId to GroupMembersState(
                    groupId = groupId,
                    totalCount = 1,
                    members = listOf(member),
                    loading = false,
                    complete = true,
                ),
            ),
        )
        setSessionFlow(app.host.session, "_groupRoles", mapOf(groupId to listOf(officerRole)))
        setSessionFlow(app.host.session, "_knownNames", mapOf(memberId to "Jamie Builder"))
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupsScreen(app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$groupId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_tab_members").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_member_menu_btn_$memberId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_member_action_assign_roles_$memberId").performClick()
        composeRule.waitForIdle()

        // Disconnected: banner shown, toggle role, save stays open with error.
        val _ = composeRule.onNodeWithTag("group_assign_roles_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_assign_role_switch_$officerRoleId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_assign_roles_save_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_assign_roles_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains(app.getString(R.string.shell_reconnecting_action_unavailable))

        // Connected with no net changes -> updateMemberRoles returns false -> stays open with rejection message.
        setSessionConnected(app.host.session)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_assign_role_switch_$officerRoleId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_assign_roles_save_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_assign_roles_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.group_assign_roles_rejected))

        // Toggle role back ON while connected -> updateMemberRoles returns true -> dismisses dialog.
        val _ = composeRule.onNodeWithTag("group_assign_role_switch_$officerRoleId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_assign_roles_save_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_assign_roles_save_button").assertDoesNotExist()
    }

    @Test
    fun postNoticeAndInviteDialogsPreserveInputOnDisconnectAndSendOnReconnect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000005")
        val friendId = UUID.fromString("50000000-0000-0000-0000-000000000051")
        val titleRoleId = UUID.fromString("50000000-0000-0000-0000-000000000052")

        setSessionDisconnected(app.host.session)
        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(
                GroupInfo(
                    id = groupId,
                    name = "Events Crew",
                    acceptNotices = true,
                    powers = GroupPowers.NOTICES_SEND or GroupPowers.MEMBER_INVITE,
                ),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_groupTitles",
            mapOf(groupId to listOf(GroupTitle(roleId = titleRoleId, title = "Event Host", selected = true))),
        )
        setSessionFlow(
            app.host.session,
            "_friends",
            listOf(Friend(id = friendId, name = "Sam Resident", online = true, rightsGiven = 0, rightsHas = 0)),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupsScreen(app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$groupId").performClick()
        composeRule.waitForIdle()

        // 1. PostGroupNoticeDialog: disconnected -> banner + inline error + draft preserved -> reconnect -> dismisses.
        val _ = composeRule.onNodeWithTag("group_card_post_notice").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_post_notice_reconnecting_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("group_post_notice_subject").performTextInput("Friday Party")
        composeRule.onNodeWithTag("group_post_notice_body").performTextInput("Meet at the stage")
        val _ = composeRule.onNodeWithTag("group_post_notice_send").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_post_notice_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assertTextContains(app.getString(R.string.shell_reconnecting_action_unavailable))
        val _ = composeRule.onNodeWithTag("group_post_notice_subject").performScrollTo().assertTextContains("Friday Party")
        val _ = composeRule.onNodeWithTag("group_post_notice_body").performScrollTo().assertTextContains("Meet at the stage")

        setSessionConnected(app.host.session)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_post_notice_send").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_post_notice_send").assertDoesNotExist()

        // 2. InviteGroupMemberDialog: disconnected -> banner + inline error + selection preserved -> reconnect -> dismisses.
        setSessionDisconnected(app.host.session)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_card_invite_member").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_invite_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_invite_candidate_$friendId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_invite_send_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_invite_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains(app.getString(R.string.shell_reconnecting_action_unavailable))

        setSessionConnected(app.host.session)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_invite_send_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_invite_send_button").assertDoesNotExist()
    }

    @Test
    fun inlineTitleChipsAndPreferenceTogglesShowSnackbarWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000006")
        val roleId = UUID.fromString("50000000-0000-0000-0000-000000000061")
        val disconnectedText = app.getString(R.string.shell_reconnecting_action_unavailable)

        setSessionDisconnected(app.host.session)
        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(GroupInfo(id = groupId, name = "Builders", acceptNotices = true, listInProfile = true)),
        )
        setSessionFlow(
            app.host.session,
            "_groupTitles",
            mapOf(groupId to listOf(GroupTitle(roleId = roleId, title = "Architect", selected = false))),
        )
        setSessionFlow(
            app.host.session,
            "_groupRoles",
            mapOf(
                groupId to listOf(
                    GroupRoleData(
                        roleId = roleId,
                        name = "Architect",
                        title = "Architect",
                        description = "",
                        powers = 0L,
                        memberCount = 1,
                    ),
                ),
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "roles")

        lateinit var snackbarHostState: SnackbarHostState
        composeRule.setContent {
            snackbarHostState = remember { SnackbarHostState() }
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalSnackbarHostState provides snackbarHostState) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        GroupsScreen(app.host)
                        SnackbarHost(hostState = snackbarHostState)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Roles subview title chip -> snackbar.
        val _ = composeRule.onNodeWithTag("group_roles_title_$roleId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(disconnectedText).assertIsDisplayed()
        snackbarHostState.currentSnackbarData?.dismiss()
        composeRule.waitForIdle()

        // Switch to Groups subview and open group detail Overview tab.
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_row_$groupId").performClick()
        composeRule.waitForIdle()

        // 2. Detail Overview title chip -> snackbar.
        val _ = composeRule.onNodeWithTag("group_title_$roleId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(disconnectedText).assertIsDisplayed()
        snackbarHostState.currentSnackbarData?.dismiss()
        composeRule.waitForIdle()

        // 3. Receive notices toggle -> snackbar.
        val _ = composeRule.onNodeWithTag("group_toggle_receive_notices").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(disconnectedText).assertIsDisplayed()
        snackbarHostState.currentSnackbarData?.dismiss()
        composeRule.waitForIdle()

        // 4. Show in profile toggle -> snackbar.
        val _ = composeRule.onNodeWithTag("group_toggle_show_in_profile").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText(disconnectedText).assertIsDisplayed()
    }

    @Test
    fun archivedNoticeBodyShowsErrorAndRetryOnDisconnectAndTimeoutThenRecovers() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000007")
        val noticeId = UUID.fromString("50000000-0000-0000-0000-000000000071")
        val summary = GroupNoticeSummary(
            groupId = groupId,
            noticeId = noticeId,
            timestamp = 1_700_100_000L,
            fromName = "Alice Officer",
            subject = "Server Maintenance",
            hasAttachment = false,
            assetType = 0,
        )

        setSessionDisconnected(app.host.session)
        setSessionFlow(app.host.session, "_groups", listOf(GroupInfo(id = groupId, name = "Ops Team", acceptNotices = true)))
        setSessionFlow(app.host.session, "_groupNoticeSummaries", mapOf(groupId to listOf(summary)))
        setSessionFlow(app.host.session, "_groupNotices", emptyList<GroupNotice>())
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupsScreen(app.host)
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$groupId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_tab_notices").performClick()
        composeRule.waitForIdle()

        // Expanding while disconnected clears loading immediately and shows inline error + >= 48dp Retry button.
        val _ = composeRule.onNodeWithTag("group_notice_row_$noticeId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_notice_loading_$noticeId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("group_notice_error_$noticeId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_notice_error_message_$noticeId")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
        val _ = composeRule.onNodeWithTag("group_notice_retry_$noticeId")
            .assertIsDisplayed()
            .assert(hasButtonRole())
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertHeightIsAtLeast(48.dp)

        // Reconnect, tap Retry -> loading appears, then after 10s timeout -> transitions to timeout error + Retry.
        setSessionConnected(app.host.session)
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("group_notice_retry_$noticeId").performClick()
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("group_notice_loading_$noticeId")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        composeRule.mainClock.advanceTimeBy(GROUP_INLINE_LOAD_TIMEOUT_MS + 500L)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_notice_loading_$noticeId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("group_notice_error_$noticeId").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.group_notice_load_timeout)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_notice_retry_$noticeId")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Tap Retry and deliver notice body -> inline body renders cleanly.
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("group_notice_retry_$noticeId").performClick()
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        setSessionFlow(
            app.host.session,
            "_groupNotices",
            listOf(
                GroupNotice(
                    id = noticeId,
                    groupId = groupId,
                    groupName = "Ops Team",
                    senderName = "Alice Officer",
                    subject = "Server Maintenance",
                    body = "Restart completed successfully.",
                    timestampMs = summary.timestamp * 1000L,
                ),
            ),
        )
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_notice_loading_$noticeId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_notice_error_$noticeId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("group_notice_inline_body_$noticeId").assertIsDisplayed()
    }

    @Test
    fun emptyTitlesAndRolesTransitionOnDisconnectAndTimeoutAndRecoverOnReconnectAndRetry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000008")
        val roleId = UUID.fromString("50000000-0000-0000-0000-000000000081")

        setSessionDisconnected(app.host.session)
        setSessionFlow(app.host.session, "_groups", listOf(GroupInfo(id = groupId, name = "Explorers", acceptNotices = true)))
        setSessionFlow(app.host.session, "_groupTitles", emptyMap<UUID, List<GroupTitle>>())
        setSessionFlow(app.host.session, "_groupRoles", emptyMap<UUID, List<GroupRoleData>>())
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "roles")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupsScreen(app.host)
            }
        }
        composeRule.waitForIdle()

        // Disconnected in Roles subview -> both titles and roles show localized error and >= 48dp Retry buttons.
        val _ = composeRule.onNodeWithTag("group_roles_titles_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roles_titles_retry")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("group_roles_list_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roles_list_retry")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Reconnect -> automatic reload transitions both to loading state, then timeout transitions to retryable error.
        composeRule.mainClock.autoAdvance = false
        setSessionConnected(app.host.session)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("group_roles_titles_loading")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        val _ = composeRule.onNodeWithTag("group_roles_list_loading")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Polite))

        composeRule.mainClock.advanceTimeBy(GROUP_INLINE_LOAD_TIMEOUT_MS + 500L)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_roles_titles_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.group_role_title_load_timeout)).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_roles_list_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(app.getString(R.string.group_roles_load_timeout)).assertIsDisplayed()

        // Tap Retry and deliver titles + roles -> chips and role row appear.
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("group_roles_titles_retry").performClick()
        val _ = composeRule.onNodeWithTag("group_roles_list_retry").performClick()
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()

        setSessionFlow(
            app.host.session,
            "_groupTitles",
            mapOf(groupId to listOf(GroupTitle(roleId = roleId, title = "Scout", selected = true))),
        )
        setSessionFlow(
            app.host.session,
            "_groupRoles",
            mapOf(
                groupId to listOf(
                    GroupRoleData(
                        roleId = roleId,
                        name = "Scouts",
                        title = "Scout",
                        description = "Pathfinders",
                        powers = 0L,
                        memberCount = 2,
                    ),
                ),
            ),
        )
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_roles_title_$roleId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_role_row_$roleId").assertIsDisplayed()

        // Also verify Group Detail Overview empty groupTitles and Roles tab empty groupRoles on disconnect.
        setSessionDisconnected(app.host.session)
        setSessionFlow(app.host.session, "_groupTitles", emptyMap<UUID, List<GroupTitle>>())
        setSessionFlow(app.host.session, "_groupRoles", emptyMap<UUID, List<GroupRoleData>>())
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$groupId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_detail_titles_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_detail_titles_retry")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val _ = composeRule.onNodeWithTag("group_tab_roles").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_detail_roles_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_detail_roles_error_message")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
        val _ = composeRule.onNodeWithTag("group_detail_roles_retry")
            .assertIsDisplayed()
            .assert(hasButtonRole())
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun groupBanListErrorAndInlineLoaderExposeLiveRegionsWithIndependentRetryRole() {
        val groupId = UUID.fromString("50000000-0000-0000-0000-000000000099")
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LazyColumn {
                    groupBansTabContent(
                        banListState = GroupBanListState(
                            groupId = groupId,
                            entries = emptyList(),
                            loading = false,
                            error = "Ban list fetch failed",
                        ),
                        canBanAccess = true,
                        knownNames = emptyMap(),
                        actionError = null,
                        onAddBan = {},
                        onUnban = {},
                        onRefresh = {},
                    )
                    item(key = "loader_err") {
                        GroupInlineLoaderStateView(
                            state = GroupInlineLoadState(
                                status = GroupInlineLoadStatus.FAILED,
                                errorMessage = "Unable to load roles",
                            ),
                            loadingText = "Loading roles…",
                            onRetry = {},
                            loadingTestTag = "test_loader_loading",
                            errorTestTag = "test_loader_error",
                            retryTestTag = "test_loader_retry",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_bans_error")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("Ban list fetch failed")

        val _ = composeRule.onNodeWithTag("test_loader_error_message")
            .assertIsDisplayed()
            .assert(hasLiveRegion(LiveRegionMode.Assertive))
            .assertTextContains("Unable to load roles")

        val _ = composeRule.onNodeWithTag("test_loader_retry")
            .assertIsDisplayed()
            .assert(hasButtonRole())
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }
}
