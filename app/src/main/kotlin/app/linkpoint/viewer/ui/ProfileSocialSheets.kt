package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import java.util.UUID

/**
 * Filter [groups] to those where the resident holds [GroupPowers.MEMBER_INVITE],
 * combining [GroupInfo.groupPowers] with [GroupProfile.powersMask] to match the
 * Groups screen capability check.
 */
internal fun filterInvitableGroups(
    groups: List<GroupInfo>,
    groupProfiles: Map<UUID, GroupProfile>,
): List<GroupInfo> = groups.filter { group ->
    val effectivePowers = group.groupPowers or (groupProfiles[group.id]?.powersMask ?: 0L)
    GroupPowers.hasPower(effectivePowers, GroupPowers.MEMBER_INVITE)
}

/**
 * Shared friend permission toggles (`ONLINE`, `MAP`, `MODIFY`) reused by both
 * the Friends detail sheet (`PeopleScreens.kt`) and resident profile Friend Controls
 * (`ProfileExtrasDialog.kt`).
 */
@Composable
internal fun FriendPermissionsSection(
    friend: Friend,
    enabled: Boolean,
    onToggleRight: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onlineSwitchTestTag: String = "friend_right_online_${friend.id}",
    mapSwitchTestTag: String = "friend_right_map_${friend.id}",
    modifySwitchTestTag: String = "friend_right_modify_${friend.id}",
) {
    val onlineGranted = (friend.rightsGiven and FriendRights.ONLINE) != 0
    val mapGranted = (friend.rightsGiven and FriendRights.MAP) != 0
    val modifyGranted = (friend.rightsGiven and FriendRights.MODIFY) != 0

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedSectionTitle(title = stringResource(R.string.social_people_permissions))
        ThemedSwitchRow(
            title = stringResource(R.string.social_people_see_online),
            checked = onlineGranted,
            enabled = enabled,
            onCheckedChange = { onToggleRight(friend.rightsGiven xor FriendRights.ONLINE) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag(onlineSwitchTestTag),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.social_people_map_location),
            checked = mapGranted,
            enabled = enabled,
            onCheckedChange = { onToggleRight(friend.rightsGiven xor FriendRights.MAP) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag(mapSwitchTestTag),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.social_people_modify_objects),
            checked = modifyGranted,
            enabled = enabled,
            onCheckedChange = { onToggleRight(friend.rightsGiven xor FriendRights.MODIFY) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag(modifySwitchTestTag),
        )
    }
}

/**
 * Shared confirmation dialog for terminating a friendship (`TerminateFriendship`),
 * reused by both Friends (`PeopleScreens.kt`) and Profile (`ProfileExtrasDialog.kt`).
 */
@Composable
internal fun RemoveFriendConfirmationDialog(
    friendName: String?,
    isConnected: Boolean,
    onConfirmRemove: () -> Unit,
    onDismiss: () -> Unit,
    dialogTestTag: String = "friend_remove_confirm_dialog",
    confirmButtonTestTag: String = "friend_remove_confirm_button",
    cancelButtonTestTag: String = "friend_remove_cancel_button",
) {
    ThemedDialog(
        title = stringResource(R.string.social_people_remove_friend),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(dialogTestTag),
        confirmButton = {
            ThemedButton(
                enabled = isConnected,
                onClick = onConfirmRemove,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag(confirmButtonTestTag),
            ) {
                Text(stringResource(R.string.social_people_remove))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag(cancelButtonTestTag),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.social_info_cancel))
            }
        },
    ) {
        Text(
            stringResource(
                R.string.social_people_remove_from_your_friends_list,
                friendName?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.social_people_this_resident_fallback),
            ),
        )
    }
}

/**
 * Friend Controls sheet opened from a friend's resident profile, exposing live
 * `ONLINE`, `MAP`, and `MODIFY` permission switches plus a confirmed Remove Friend action.
 */
@Composable
internal fun ProfileFriendControlsDialog(
    host: ViewerHost,
    friend: Friend,
    residentName: String,
    isConnected: Boolean,
    onStatus: (String, Boolean) -> Unit,
    onFriendRemoved: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val canMutate = isConnected && friend.id != host.session.selfId
    var confirmRemove by remember(friend.id) { mutableStateOf(false) }
    var inlineStatus by remember(friend.id) { mutableStateOf<String?>(null) }
    var inlineStatusError by remember(friend.id) { mutableStateOf(false) }

    ThemedDialog(
        title = stringResource(R.string.social_profile_friend_controls),
        subtitle = residentName,
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("profile_friend_controls_dialog"),
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("profile_friend_controls_close_btn"),
            ) {
                Text(stringResource(R.string.social_info_close))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            inlineStatus?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (inlineStatusError) cs.error else cs.primary,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("profile_friend_controls_status"),
                )
            }

            FriendPermissionsSection(
                friend = friend,
                enabled = canMutate,
                onToggleRight = { updatedMask ->
                    val res = runCatching { host.session.grantFriendRights(friend.id, updatedMask) }
                    if (res.isSuccess) {
                        val msg = context.getString(R.string.social_profile_friend_permissions_updated, residentName)
                        inlineStatus = msg
                        inlineStatusError = false
                        onStatus(msg, false)
                    } else {
                        val msg = res.exceptionOrNull()?.message
                            ?: context.getString(R.string.social_profile_friend_permissions_failed)
                        inlineStatus = msg
                        inlineStatusError = true
                        onStatus(msg, true)
                    }
                },
                onlineSwitchTestTag = "profile_friend_right_online_${friend.id}",
                mapSwitchTestTag = "profile_friend_right_map_${friend.id}",
                modifySwitchTestTag = "profile_friend_right_modify_${friend.id}",
            )

            HorizontalDivider(color = cs.outlineVariant)

            ThemedButton(
                enabled = canMutate,
                onClick = { confirmRemove = true },
                colors = ButtonDefaults.buttonColors(containerColor = cs.error),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("profile_remove_friend_btn"),
            ) {
                Icon(Icons.Filled.PersonRemove, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.social_people_remove_friend))
            }
        }
    }

    if (confirmRemove) {
        RemoveFriendConfirmationDialog(
            friendName = residentName,
            isConnected = canMutate,
            onConfirmRemove = {
                val res = runCatching { host.session.removeFriend(friend.id) }
                if (res.isSuccess) {
                    confirmRemove = false
                    onFriendRemoved(context.getString(R.string.social_profile_friend_removed, residentName))
                } else {
                    confirmRemove = false
                    val msg = res.exceptionOrNull()?.message
                        ?: context.getString(R.string.social_profile_friend_remove_failed)
                    inlineStatus = msg
                    inlineStatusError = true
                    onStatus(msg, true)
                }
            },
            onDismiss = { confirmRemove = false },
        )
    }
}

/**
 * Reusable group-invite picker dialog for inviting a resident ([inviteeId], [inviteeName])
 * to one of the user's groups where they hold [GroupPowers.MEMBER_INVITE].
 */
@Composable
internal fun InviteResidentToGroupDialog(
    host: ViewerHost,
    inviteeId: UUID,
    inviteeName: String,
    onInvited: (String) -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val groups by host.session.groups.collectAsState()
    val groupProfiles by host.session.groupProfiles.collectAsState()
    val groupRolesMap by host.session.groupRoles.collectAsState()
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val canInviteTarget = isConnected && inviteeId != host.session.selfId && inviteeId != Messages.NULL_UUID

    val invitableGroups = remember(groups, groupProfiles) {
        filterInvitableGroups(groups, groupProfiles)
    }

    var selectedGroupId by remember(inviteeId) { mutableStateOf<UUID?>(null) }
    var selectedRoleId by remember(inviteeId) { mutableStateOf(Messages.NULL_UUID) }
    var roleMenuExpanded by remember(inviteeId) { mutableStateOf(false) }

    LaunchedEffect(invitableGroups, selectedGroupId) {
        if (selectedGroupId != null && invitableGroups.none { it.id == selectedGroupId }) {
            selectedGroupId = null
            selectedRoleId = Messages.NULL_UUID
        }
    }

    val selectedGroup = remember(invitableGroups, selectedGroupId) {
        selectedGroupId?.let { gid -> invitableGroups.firstOrNull { it.id == gid } }
    }
    val roles = selectedGroup?.let { groupRolesMap[it.id].orEmpty() }.orEmpty()
    val everyoneLabel = stringResource(R.string.group_invite_role_everyone)
    val selectedRoleLabel = roles.firstOrNull { it.roleId == selectedRoleId }?.name?.ifBlank { null }
        ?: everyoneLabel

    ThemedDialog(
        title = stringResource(R.string.social_profile_group_invite_title, inviteeName),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        modifier = Modifier.testTag("profile_group_invite_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = canInviteTarget && selectedGroup != null,
                onClick = {
                    val group = selectedGroup ?: return@ThemedButton
                    val res = runCatching {
                        host.session.inviteGroupMember(
                            groupId = group.id,
                            inviteeId = inviteeId,
                            roleId = selectedRoleId,
                        )
                    }
                    if (res.isSuccess) {
                        onInvited(
                            context.getString(
                                R.string.social_profile_group_invite_sent,
                                inviteeName,
                                group.name,
                            ),
                        )
                    } else {
                        onError(
                            res.exceptionOrNull()?.message
                                ?: context.getString(R.string.social_profile_group_invite_failed),
                        )
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("profile_group_invite_send_btn"),
            ) {
                Text(stringResource(R.string.group_invite_send))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("profile_group_invite_cancel_btn"),
            ) {
                Text(stringResource(R.string.social_info_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (invitableGroups.isEmpty()) {
                Text(
                    text = stringResource(R.string.social_profile_group_invite_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("profile_group_invite_empty"),
                )
            } else {
                ThemedSectionTitle(title = stringResource(R.string.social_profile_group_invite_select_group))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    invitableGroups.forEach { group ->
                        val isSelected = selectedGroupId == group.id
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isSelected) cs.subtleContainerTint(ContainerTone.PRIMARY) else cs.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) cs.primary else cs.outlineVariant.copy(alpha = 0.6f),
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .audioSelectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        selectedGroupId = group.id
                                        selectedRoleId = Messages.NULL_UUID
                                        roleMenuExpanded = false
                                        if (isConnected) {
                                            val _ = runCatching { host.session.requestGroupRoles(group.id) }
                                        }
                                    },
                                )
                                .testTag("profile_group_invite_group_${group.id}"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Groups,
                                    contentDescription = null,
                                    tint = if (isSelected) cs.primary else cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = group.name.ifBlank { "—" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (selectedGroup != null) {
                    HorizontalDivider(color = cs.outlineVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.group_invite_role_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Box {
                            ThemedButton(
                                onClick = { roleMenuExpanded = true },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("profile_group_invite_role_btn"),
                            ) {
                                Text(selectedRoleLabel)
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Filled.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            ThemedDropdownMenu(
                                expanded = roleMenuExpanded,
                                onDismissRequest = { roleMenuExpanded = false },
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text(everyoneLabel) },
                                    onClick = {
                                        selectedRoleId = Messages.NULL_UUID
                                        roleMenuExpanded = false
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("profile_group_invite_role_everyone"),
                                )
                                roles.filter { it.roleId != Messages.NULL_UUID }.forEach { role ->
                                    ThemedDropdownMenuItem(
                                        text = { Text(role.name.ifBlank { role.title.ifBlank { "—" } }) },
                                        onClick = {
                                            selectedRoleId = role.roleId
                                            roleMenuExpanded = false
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("profile_group_invite_role_${role.roleId}"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
