package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GroupMemberCardComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun clickingMemberCardOpensProfileAndMeetsTouchAndRoleSemantics() {
        val agentId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        var openProfileClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupMemberCard(
                    agentId = agentId,
                    displayName = "Alice Resident",
                    subtitle = "Member · Online",
                    isSelf = false,
                    isFriend = false,
                    isConnected = true,
                    canAssignRoles = false,
                    canEject = false,
                    canBan = false,
                    onOpenProfile = { openProfileClicks++ },
                    onSendIm = {},
                    onOfferTeleport = {},
                    onAddFriend = {},
                    onAssignRoles = {},
                    onEject = {},
                    onBan = {},
                )
            }
        }

        val card = composeRule.onNodeWithTag("group_member_card_$agentId")
        val _ = card.assertIsDisplayed()
        val _ = card.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val _ = card.assertHeightIsAtLeast(48.dp)

        val menuBtn = composeRule.onNodeWithTag("group_member_menu_btn_$agentId")
        val _ = menuBtn.assertIsDisplayed()
        val _ = menuBtn.assertWidthIsAtLeast(48.dp)
        val _ = menuBtn.assertHeightIsAtLeast(48.dp)

        val _ = card.performClick()
        composeRule.waitForIdle()
        assertEquals(1, openProfileClicks)
    }

    @Test
    fun nonOfficerOtherMemberMenuShowsSocialActionsWithoutOfficerDivider() {
        val agentId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        var profileClicks = 0
        var imClicks = 0
        var tpClicks = 0
        var friendClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupMemberCard(
                    agentId = agentId,
                    displayName = "Bob Builder",
                    subtitle = "Host · Online",
                    isSelf = false,
                    isFriend = false,
                    isConnected = true,
                    canAssignRoles = false,
                    canEject = false,
                    canBan = false,
                    onOpenProfile = { profileClicks++ },
                    onSendIm = { imClicks++ },
                    onOfferTeleport = { tpClicks++ },
                    onAddFriend = { friendClicks++ },
                    onAssignRoles = {},
                    onEject = {},
                    onBan = {},
                )
            }
        }

        val menuBtn = composeRule.onNodeWithTag("group_member_menu_btn_$agentId")
        val _ = menuBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(0, profileClicks)

        val _ = composeRule.onNodeWithTag("group_member_action_view_profile_$agentId").assertIsDisplayed().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("group_member_action_send_im_$agentId").assertIsDisplayed().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("group_member_action_offer_teleport_$agentId").assertIsDisplayed().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("group_member_action_add_friend_$agentId").assertIsDisplayed().assertIsEnabled()

        composeRule.onNodeWithTag("group_member_menu_divider_$agentId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_member_action_assign_roles_$agentId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_member_action_eject_$agentId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_member_action_ban_$agentId").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("group_member_action_view_profile_$agentId").performClick()
        composeRule.waitForIdle()
        assertEquals(1, profileClicks)

        val _ = menuBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_member_action_send_im_$agentId").performClick()
        composeRule.waitForIdle()
        assertEquals(1, imClicks)

        val _ = menuBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_member_action_offer_teleport_$agentId").performClick()
        composeRule.waitForIdle()
        assertEquals(1, tpClicks)

        val _ = menuBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_member_action_add_friend_$agentId").performClick()
        composeRule.waitForIdle()
        assertEquals(1, friendClicks)
    }

    @Test
    fun selfRowOmitsOtherResidentSocialActionsAndKeepsViewProfileAndRoleAssignment() {
        val selfId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        var assignRolesClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupMemberCard(
                    agentId = selfId,
                    displayName = "Self Resident",
                    subtitle = "Officer · Online",
                    isSelf = true,
                    isFriend = false,
                    isConnected = true,
                    canAssignRoles = true,
                    canEject = false,
                    canBan = false,
                    onOpenProfile = {},
                    onSendIm = {},
                    onOfferTeleport = {},
                    onAddFriend = {},
                    onAssignRoles = { assignRolesClicks++ },
                    onEject = {},
                    onBan = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_member_menu_btn_$selfId").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_member_action_view_profile_$selfId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_member_menu_divider_$selfId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_member_action_assign_roles_$selfId").assertIsDisplayed()

        composeRule.onNodeWithTag("group_member_action_send_im_$selfId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_member_action_offer_teleport_$selfId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_member_action_add_friend_$selfId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_member_action_eject_$selfId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_member_action_ban_$selfId").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("group_member_action_assign_roles_$selfId").performClick()
        composeRule.waitForIdle()
        assertEquals(1, assignRolesClicks)
    }

    @Test
    fun existingFriendOmitsAddFriendButKeepsOtherSocialActions() {
        val friendId = UUID.fromString("44444444-4444-4444-4444-444444444444")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupMemberCard(
                    agentId = friendId,
                    displayName = "Carol Friend",
                    subtitle = "Member · Online",
                    isSelf = false,
                    isFriend = true,
                    isConnected = true,
                    canAssignRoles = false,
                    canEject = false,
                    canBan = false,
                    onOpenProfile = {},
                    onSendIm = {},
                    onOfferTeleport = {},
                    onAddFriend = {},
                    onAssignRoles = {},
                    onEject = {},
                    onBan = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_member_menu_btn_$friendId").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_member_action_view_profile_$friendId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_member_action_send_im_$friendId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_member_action_offer_teleport_$friendId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_member_action_add_friend_$friendId").assertDoesNotExist()
    }

    @Test
    fun officerMenuPlacesDividerBetweenSocialAndModerationActions() {
        val agentId = UUID.fromString("55555555-5555-5555-5555-555555555555")
        var assignClicks = 0
        var ejectClicks = 0
        var banClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupMemberCard(
                    agentId = agentId,
                    displayName = "Dave Member",
                    subtitle = "Member · Offline",
                    isSelf = false,
                    isFriend = false,
                    isConnected = true,
                    canAssignRoles = true,
                    canEject = true,
                    canBan = true,
                    onOpenProfile = {},
                    onSendIm = {},
                    onOfferTeleport = {},
                    onAddFriend = {},
                    onAssignRoles = { assignClicks++ },
                    onEject = { ejectClicks++ },
                    onBan = { banClicks++ },
                )
            }
        }

        val menuBtn = composeRule.onNodeWithTag("group_member_menu_btn_$agentId")
        val _ = menuBtn.performClick()
        composeRule.waitForIdle()

        val addFriendNode = composeRule.onNodeWithTag("group_member_action_add_friend_$agentId")
        val dividerNode = composeRule.onNodeWithTag("group_member_menu_divider_$agentId")
        val assignRolesNode = composeRule.onNodeWithTag("group_member_action_assign_roles_$agentId")
        val ejectNode = composeRule.onNodeWithTag("group_member_action_eject_$agentId")
        val banNode = composeRule.onNodeWithTag("group_member_action_ban_$agentId")

        val _ = addFriendNode.assertIsDisplayed()
        val _ = dividerNode.assertIsDisplayed()
        val _ = assignRolesNode.assertIsDisplayed()
        val _ = ejectNode.assertIsDisplayed()
        val _ = banNode.assertIsDisplayed()

        val addFriendBounds = addFriendNode.getUnclippedBoundsInRoot()
        val dividerBounds = dividerNode.getUnclippedBoundsInRoot()
        val assignRolesBounds = assignRolesNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected divider (${dividerBounds.top}) below social actions (${addFriendBounds.bottom})",
            dividerBounds.top >= addFriendBounds.top,
        )
        assertTrue(
            "Expected officer actions (${assignRolesBounds.top}) below divider (${dividerBounds.top})",
            assignRolesBounds.top >= dividerBounds.top,
        )

        val _ = assignRolesNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, assignClicks)

        val _ = menuBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_member_action_eject_$agentId").performClick()
        composeRule.waitForIdle()
        assertEquals(1, ejectClicks)

        val _ = menuBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_member_action_ban_$agentId").performClick()
        composeRule.waitForIdle()
        assertEquals(1, banClicks)
    }

    @Test
    fun disconnectedStateDisablesOfferTeleportAndAddFriend() {
        val agentId = UUID.fromString("66666666-6666-6666-6666-666666666666")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GroupMemberCard(
                    agentId = agentId,
                    displayName = "Eve Offline",
                    subtitle = "Member · Offline",
                    isSelf = false,
                    isFriend = false,
                    isConnected = false,
                    canAssignRoles = false,
                    canEject = false,
                    canBan = false,
                    onOpenProfile = {},
                    onSendIm = {},
                    onOfferTeleport = {},
                    onAddFriend = {},
                    onAssignRoles = {},
                    onEject = {},
                    onBan = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_member_menu_btn_$agentId").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_member_action_view_profile_$agentId").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("group_member_action_send_im_$agentId").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("group_member_action_offer_teleport_$agentId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("group_member_action_add_friend_$agentId").assertIsNotEnabled()
    }

    @Test
    fun blankKnownNamePassesEmptyStringToOpenProfileAndDashFallbackForIm() {
        assertEquals("Alice Resident" to "Alice Resident", resolveGroupMemberTargetNames("Alice Resident"))
        assertEquals("—" to "", resolveGroupMemberTargetNames(null))
        assertEquals("—" to "", resolveGroupMemberTargetNames("   "))

        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val unknownId = UUID.fromString("77777777-7777-7777-7777-777777777777")
        val (imName, profileNameArg) = resolveGroupMemberTargetNames("   ")

        app.host.openProfile(unknownId, profileNameArg)
        assertEquals(unknownId to "Resident", app.host.profileTarget.value)

        app.host.imTarget.value = unknownId to imName
        assertEquals(unknownId to "—", app.host.imTarget.value)
    }
}
