package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.EstateAccessDeltaFlags
import app.linkpoint.core.model.RegionFlags
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTab
import app.linkpoint.viewer.ui.components.ThemedTabRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.launch
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.util.UUID

enum class EstateAdminTab(val testTag: String, val labelRes: Int) {
    ACCESS("estate_admin_tab_access", R.string.settings_estate_admin_tab_access),
    REGION("estate_admin_tab_region", R.string.settings_estate_admin_tab_region),
    DEBUG("estate_admin_tab_debug", R.string.settings_estate_admin_tab_debug),
    ESTATE("estate_admin_tab_estate", R.string.settings_estate_admin_tab_estate),
    EXPERIENCES("estate_admin_tab_experiences", R.string.settings_estate_admin_tab_experiences),
}

enum class EstateAccessListKind(
    val chipTag: String,
    val addFlag: Int,
    val removeFlag: Int,
    val isGroup: Boolean = false,
) {
    BANNED("estate_access_chip_banned", EstateAccessDeltaFlags.BANNED_AGENT_ADD, EstateAccessDeltaFlags.BANNED_AGENT_REMOVE),
    ALLOWED("estate_access_chip_allowed", EstateAccessDeltaFlags.ALLOWED_AGENT_ADD, EstateAccessDeltaFlags.ALLOWED_AGENT_REMOVE),
    GROUPS("estate_access_chip_groups", EstateAccessDeltaFlags.ALLOWED_GROUP_ADD, EstateAccessDeltaFlags.ALLOWED_GROUP_REMOVE, isGroup = true),
    MANAGERS("estate_access_chip_managers", EstateAccessDeltaFlags.MANAGER_ADD, EstateAccessDeltaFlags.MANAGER_REMOVE),
}

private enum class EstateResidentPickerMode {
    TELEPORT_HOME,
    KICK_FROM_ESTATE,
}

private data class EstateRegionDraftDefaults(
    val regionFlagsKey: Long?,
    val maxAgentsKey: Int?,
    val objectBonusKey: Float?,
    val blockTerraform: Boolean,
    val blockFly: Boolean,
    val allowDamage: Boolean,
    val restrictPush: Boolean,
    val allowLandResell: Boolean,
    val allowParcelChanges: Boolean,
    val agentLimitText: String,
    val objectBonusText: String,
    val disableScripts: Boolean,
    val disableCollisions: Boolean,
    val disablePhysics: Boolean,
)

private fun resolveEstateRegionDraftDefaults(
    region: RegionInfo?,
    locale: Locale,
): EstateRegionDraftDefaults = EstateRegionDraftDefaults(
    regionFlagsKey = region?.effectiveRegionFlags,
    maxAgentsKey = region?.maxAgents,
    objectBonusKey = region?.objectBonusFactor,
    blockTerraform = region?.blockTerraform ?: false,
    blockFly = region?.blockFly ?: false,
    allowDamage = region?.allowDamage ?: false,
    restrictPush = region?.restrictPushObject ?: false,
    allowLandResell = region?.allowLandResell ?: true,
    allowParcelChanges = region?.allowParcelChanges ?: true,
    agentLimitText = (region?.maxAgents ?: 40).coerceAtLeast(1).toString(),
    objectBonusText = LocaleFormatters.formatTrimmedDecimal(
        value = (region?.objectBonusFactor ?: 1.0f).toDouble(),
        maxDecimals = 2,
        locale = locale,
    ),
    disableScripts = region?.disableScripts ?: false,
    disableCollisions = region?.disableCollisions ?: false,
    disablePhysics = region?.disablePhysics ?: false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EstateAdminTabs(
    host: ViewerHost,
    isConnected: Boolean,
    canManageEstate: Boolean,
    disconnectedMsg: String,
    onStatus: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val region by host.session.region.collectAsState()
    val estateAccess by host.session.estateAccess.collectAsState()
    val estateSettings by host.session.estateSettings.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val knownGroupNames by host.session.knownGroupNames.collectAsState()
    val nearbyAvatars by host.session.nearby.collectAsState()
    val groups by host.session.groups.collectAsState()

    val canEdit = isConnected && canManageEstate
    var activeTab by remember { mutableStateOf(EstateAdminTab.ACCESS) }
    var activeListKind by remember { mutableStateOf(EstateAccessListKind.BANNED) }
    var searchQuery by remember { mutableStateOf("") }

    var pendingBanTarget by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var pendingKickTarget by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var confirmTpAllHome by remember { mutableStateOf(false) }
    var residentPickerMode by remember { mutableStateOf<EstateResidentPickerMode?>(null) }
    var pendingDebugApply by remember { mutableStateOf<Triple<Boolean, Boolean, Boolean>?>(null) }

    // Trigger non-blocking name/group-name resolution whenever estate lists update.
    LaunchedEffect(estateAccess, isConnected) {
        if (isConnected) {
            val avatarIds = estateAccess.bannedAgents + estateAccess.allowedAgents + estateAccess.managers
            if (avatarIds.isNotEmpty()) host.session.requestAvatarNames(avatarIds)
            if (estateAccess.allowedGroups.isNotEmpty()) host.session.requestGroupNamesForUi(estateAccess.allowedGroups)
        }
    }

    // Region tab draft state synced to live RegionInfo.
    val currentLocale = Locale.getDefault()
    val regionDraft = resolveEstateRegionDraftDefaults(region, currentLocale)
    val regionFlagsKey = regionDraft.regionFlagsKey
    var blockTerraform by remember(regionFlagsKey) { mutableStateOf(regionDraft.blockTerraform) }
    var blockFly by remember(regionFlagsKey) { mutableStateOf(regionDraft.blockFly) }
    var allowDamage by remember(regionFlagsKey) { mutableStateOf(regionDraft.allowDamage) }
    var restrictPush by remember(regionFlagsKey) { mutableStateOf(regionDraft.restrictPush) }
    var allowLandResell by remember(regionFlagsKey) { mutableStateOf(regionDraft.allowLandResell) }
    var allowParcelChanges by remember(regionFlagsKey) { mutableStateOf(regionDraft.allowParcelChanges) }
    var agentLimitText by remember(regionDraft.maxAgentsKey) { mutableStateOf(regionDraft.agentLimitText) }
    var objectBonusText by remember(regionDraft.objectBonusKey, currentLocale) {
        mutableStateOf(regionDraft.objectBonusText)
    }

    // Debug tab draft state synced to live RegionInfo.
    var disableScripts by remember(regionFlagsKey) { mutableStateOf(regionDraft.disableScripts) }
    var disableCollisions by remember(regionFlagsKey) { mutableStateOf(regionDraft.disableCollisions) }
    var disablePhysics by remember(regionFlagsKey) { mutableStateOf(regionDraft.disablePhysics) }

    // Estate tab draft state synced to live EstateSettingsState.
    var publicAccess by remember(estateSettings.estateFlags) { mutableStateOf(estateSettings.publicAccess) }
    var allowDirectTp by remember(estateSettings.estateFlags) { mutableStateOf(estateSettings.allowDirectTeleport) }
    var blockFlyOver by remember(estateSettings.estateFlags) { mutableStateOf(estateSettings.blockFlyOver) }
    var allowVoiceChat by remember(estateSettings.estateFlags) { mutableStateOf(estateSettings.allowVoiceChat) }
    var denyAnonymous by remember(estateSettings.estateFlags) { mutableStateOf(estateSettings.denyAnonymous) }
    var denyAgeUnverified by remember(estateSettings.estateFlags) { mutableStateOf(estateSettings.denyAgeUnverified) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!canManageEstate) {
            EstateAdminReadOnlyBanner()
        }

        ThemedTabRow(
            selectedTabIndex = activeTab.ordinal,
            scrollable = true,
        ) {
            EstateAdminTab.entries.forEach { tab ->
                ThemedTab(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(tab.testTag),
                    text = {
                        Text(
                            text = stringResource(tab.labelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }

        when (activeTab) {
            EstateAdminTab.ACCESS -> {
                ThemedFlowActionRow(
                    horizontalSpacing = 8.dp,
                ) {
                    val chips = listOf(
                        EstateAccessListKind.BANNED to stringResource(R.string.settings_estate_admin_list_banned, estateAccess.bannedAgents.size),
                        EstateAccessListKind.ALLOWED to stringResource(R.string.settings_estate_admin_list_allowed, estateAccess.allowedAgents.size),
                        EstateAccessListKind.GROUPS to stringResource(R.string.settings_estate_admin_list_groups, estateAccess.allowedGroups.size),
                        EstateAccessListKind.MANAGERS to stringResource(R.string.settings_estate_admin_list_managers, estateAccess.managers.size),
                    )
                    for ((kind, label) in chips) {
                        ThemedChip(
                            selected = activeListKind == kind,
                            onClick = { activeListKind = kind },
                            label = { Text(label) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(kind.chipTag),
                        )
                    }
                }

                val activeIds = when (activeListKind) {
                    EstateAccessListKind.BANNED -> estateAccess.bannedAgents
                    EstateAccessListKind.ALLOWED -> estateAccess.allowedAgents
                    EstateAccessListKind.GROUPS -> estateAccess.allowedGroups
                    EstateAccessListKind.MANAGERS -> estateAccess.managers
                }

                fun displayLabel(id: UUID): String = if (activeListKind.isGroup) {
                    knownGroupNames[id]
                        ?: groups.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }
                        ?: host.session.knownGroupName(id)
                        ?: id.toString()
                } else {
                    knownNames[id] ?: host.session.knownName(id) ?: id.toString()
                }

                fun resolveInputTarget(raw: String): Pair<UUID, String>? {
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) return null
                    parseUuidOrNull(trimmed)?.let { id -> return id to displayLabel(id) }
                    val lower = trimmed.lowercase(Locale.getDefault())
                    return if (activeListKind.isGroup) {
                        groups.firstOrNull { it.name.lowercase(Locale.getDefault()) == lower }
                            ?.let { it.id to it.name }
                            ?: knownGroupNames.entries.firstOrNull { it.value.lowercase(Locale.getDefault()) == lower }
                                ?.let { it.key to it.value }
                    } else {
                        nearbyAvatars.firstOrNull { it.name?.lowercase(Locale.getDefault()) == lower }
                            ?.let { it.id to (it.name ?: it.id.toString()) }
                            ?: knownNames.entries.firstOrNull { it.value.lowercase(Locale.getDefault()) == lower }
                                ?.let { it.key to it.value }
                    }
                }

                val resolvedTarget = remember(searchQuery, activeListKind, nearbyAvatars, knownNames, knownGroupNames, groups) {
                    resolveInputTarget(searchQuery)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val searchPlaceholder = stringResource(
                        if (activeListKind.isGroup) {
                            R.string.settings_estate_admin_search_group_placeholder
                        } else {
                            R.string.settings_estate_admin_search_placeholder
                        },
                    )
                    ThemedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text(searchPlaceholder) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .worldTextInputFocus(host.worldInput)
                            .testTag("estate_access_search_input"),
                    )
                    ThemedButton(
                        onClick = {
                            val target = resolvedTarget ?: return@ThemedButton
                            if (activeListKind == EstateAccessListKind.BANNED) {
                                pendingBanTarget = target
                            } else if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                    host.session.updateEstateAccess(activeListKind.addFlag, target.first)
                                }
                            ) {
                                onStatus(context.getString(R.string.world_estate_status_updated_list, target.second))
                                searchQuery = ""
                            }
                        },
                        enabled = canEdit && resolvedTarget != null,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("estate_access_add_btn"),
                    ) {
                        Text(stringResource(R.string.settings_estate_admin_add_btn))
                    }
                }

                val filteredIds = remember(activeIds, searchQuery, knownNames, knownGroupNames, groups) {
                    val q = searchQuery.trim().lowercase(Locale.getDefault())
                    if (q.isEmpty()) {
                        activeIds
                    } else {
                        activeIds.filter { id ->
                            displayLabel(id).lowercase(Locale.getDefault()).contains(q) ||
                                id.toString().lowercase(Locale.getDefault()).contains(q)
                        }
                    }
                }

                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("estate_access_list_card"),
                ) {
                    if (filteredIds.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_estate_admin_empty_list),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        Column {
                            filteredIds.forEachIndexed { idx, id ->
                                val label = displayLabel(id)
                                if (idx > 0) {
                                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .padding(start = 16.dp, end = 4.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    ThemedIconButton(
                                        onClick = {
                                            if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                                    host.session.updateEstateAccess(activeListKind.removeFlag, id)
                                                }
                                            ) {
                                                onStatus(context.getString(R.string.world_estate_status_removed_from_list, label))
                                            }
                                        },
                                        enabled = canEdit,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("estate_access_remove_$id"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = stringResource(R.string.settings_estate_admin_remove_cd, label),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Quick Region Actions card (matches Stitch mockup)
                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("estate_quick_region_actions_card"),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(14.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_estate_admin_quick_actions),
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface,
                        )
                        ThemedButton(
                            onClick = { residentPickerMode = EstateResidentPickerMode.TELEPORT_HOME },
                            enabled = canEdit,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("estate_action_tp_home_resident_btn"),
                        ) {
                            Text(stringResource(R.string.settings_estate_admin_tp_home_resident))
                        }
                        ThemedButton(
                            onClick = { confirmTpAllHome = true },
                            enabled = canEdit,
                            variant = ThemedButtonVariant.OUTLINED,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("estate_action_tp_home_all_btn"),
                        ) {
                            Text(stringResource(R.string.settings_estate_admin_tp_home_all))
                        }
                        ThemedButton(
                            onClick = { residentPickerMode = EstateResidentPickerMode.KICK_FROM_ESTATE },
                            enabled = canEdit,
                            variant = ThemedButtonVariant.OUTLINED,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("estate_action_kick_estate_btn"),
                        ) {
                            Text(stringResource(R.string.settings_estate_admin_kick_estate))
                        }
                    }
                }
            }

            EstateAdminTab.REGION -> {
                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(14.dp),
                    ) {
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_region_block_terraform),
                            checked = blockTerraform,
                            enabled = canEdit,
                            testTag = "estate_region_block_terraform",
                            onCheckedChange = { blockTerraform = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_region_block_fly),
                            checked = blockFly,
                            enabled = canEdit,
                            testTag = "estate_region_block_fly",
                            onCheckedChange = { blockFly = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_region_allow_damage),
                            checked = allowDamage,
                            enabled = canEdit,
                            testTag = "estate_region_allow_damage",
                            onCheckedChange = { allowDamage = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_region_restrict_push),
                            checked = restrictPush,
                            enabled = canEdit,
                            testTag = "estate_region_restrict_push",
                            onCheckedChange = { restrictPush = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_region_allow_resell),
                            checked = allowLandResell,
                            enabled = canEdit,
                            testTag = "estate_region_allow_resell",
                            onCheckedChange = { allowLandResell = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_region_allow_parcel_changes),
                            checked = allowParcelChanges,
                            enabled = canEdit,
                            testTag = "estate_region_allow_parcel_changes",
                            onCheckedChange = { allowParcelChanges = it },
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ThemedTextField(
                                value = agentLimitText,
                                onValueChange = { agentLimitText = it.filter(Char::isDigit).take(4) },
                                label = { Text(stringResource(R.string.settings_estate_admin_region_agent_limit)) },
                                singleLine = true,
                                enabled = canEdit,
                                modifier = Modifier
                                    .weight(1f)
                                    .worldTextInputFocus(host.worldInput)
                                    .testTag("estate_region_agent_limit_input"),
                            )
                            ThemedTextField(
                                value = objectBonusText,
                                onValueChange = { objectBonusText = filterObjectBonusInput(it) },
                                label = { Text(stringResource(R.string.settings_estate_admin_region_object_bonus)) },
                                singleLine = true,
                                enabled = canEdit,
                                modifier = Modifier
                                    .weight(1f)
                                    .worldTextInputFocus(host.worldInput)
                                    .testTag("estate_region_object_bonus_input"),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        ThemedButton(
                            onClick = {
                                val limit = agentLimitText.toIntOrNull()?.coerceIn(1, 200) ?: 40
                                val bonus = LocaleFormatters.parseDecimalFloat(objectBonusText)?.coerceIn(0f, 10f) ?: 1.0f
                                val access = region?.access ?: 13
                                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                        host.session.setRegionInfo(
                                            blockTerraform = blockTerraform,
                                            blockFly = blockFly,
                                            allowDamage = allowDamage,
                                            allowLandResell = allowLandResell,
                                            agentLimit = limit,
                                            objectBonus = bonus,
                                            simAccess = access,
                                            restrictPushObject = restrictPush,
                                            allowParcelChanges = allowParcelChanges,
                                        )
                                    }
                                ) {
                                    onStatus(context.getString(R.string.world_estate_status_applied_region_settings))
                                }
                            },
                            enabled = canEdit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("estate_region_apply_btn"),
                        ) {
                            Text(stringResource(R.string.settings_estate_admin_region_apply))
                        }
                    }
                }
            }

            EstateAdminTab.DEBUG -> {
                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(14.dp),
                    ) {
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_debug_disable_scripts),
                            checked = disableScripts,
                            enabled = canEdit,
                            testTag = "estate_debug_disable_scripts",
                            onCheckedChange = { disableScripts = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_debug_disable_collisions),
                            checked = disableCollisions,
                            enabled = canEdit,
                            testTag = "estate_debug_disable_collisions",
                            onCheckedChange = { disableCollisions = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_debug_disable_physics),
                            checked = disablePhysics,
                            enabled = canEdit,
                            testTag = "estate_debug_disable_physics",
                            onCheckedChange = { disablePhysics = it },
                        )
                        Spacer(Modifier.height(4.dp))
                        ThemedButton(
                            onClick = {
                                if (disableScripts || disablePhysics) {
                                    pendingDebugApply = Triple(disableScripts, disableCollisions, disablePhysics)
                                } else if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                        host.session.setRegionDebug(disableScripts, disableCollisions, disablePhysics)
                                    }
                                ) {
                                    onStatus(context.getString(R.string.world_estate_status_applied_debug_switches))
                                }
                            },
                            enabled = canEdit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("estate_debug_apply_btn"),
                        ) {
                            Text(stringResource(R.string.settings_estate_admin_debug_apply))
                        }
                    }
                }
            }

            EstateAdminTab.ESTATE -> {
                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(14.dp),
                    ) {
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_estate_public_access),
                            checked = publicAccess,
                            enabled = canEdit,
                            testTag = "estate_setting_public_access",
                            onCheckedChange = { publicAccess = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_estate_direct_tp),
                            checked = allowDirectTp,
                            enabled = canEdit,
                            testTag = "estate_setting_direct_tp",
                            onCheckedChange = { allowDirectTp = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_estate_block_flyover),
                            checked = blockFlyOver,
                            enabled = canEdit,
                            testTag = "estate_setting_block_flyover",
                            onCheckedChange = { blockFlyOver = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_estate_allow_voice),
                            checked = allowVoiceChat,
                            enabled = canEdit,
                            testTag = "estate_setting_allow_voice",
                            onCheckedChange = { allowVoiceChat = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_estate_deny_anonymous),
                            checked = denyAnonymous,
                            enabled = canEdit,
                            testTag = "estate_setting_deny_anonymous",
                            onCheckedChange = { denyAnonymous = it },
                        )
                        EstateSwitchRow(
                            label = stringResource(R.string.settings_estate_admin_estate_deny_age),
                            checked = denyAgeUnverified,
                            enabled = canEdit,
                            testTag = "estate_setting_deny_age",
                            onCheckedChange = { denyAgeUnverified = it },
                        )
                        Spacer(Modifier.height(4.dp))
                        ThemedButton(
                            onClick = {
                                val nextFlags = buildEstateFlags(
                                    baseFlags = estateSettings.estateFlags,
                                    publicAccess = publicAccess,
                                    allowDirectTp = allowDirectTp,
                                    blockFlyOver = blockFlyOver,
                                    allowVoiceChat = allowVoiceChat,
                                    denyAnonymous = denyAnonymous,
                                    denyAgeUnverified = denyAgeUnverified,
                                )
                                val name = estateSettings.estateName.ifBlank { region?.name.orEmpty() }
                                scope.launch {
                                    if (!isConnected) {
                                        onStatus(disconnectedMsg)
                                    } else {
                                        val _ = host.session.updateEstateInfo(name, nextFlags)
                                        onStatus(context.getString(R.string.world_estate_status_applied_estate_settings))
                                    }
                                }
                            },
                            enabled = canEdit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("estate_setting_apply_btn"),
                        ) {
                            Text(stringResource(R.string.settings_estate_admin_estate_apply))
                        }
                    }
                }
            }

            EstateAdminTab.EXPERIENCES -> EstateExperiencesTabContent(host, isConnected, canManageEstate)
        }

        ThemedButton(
            onClick = {
                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                        host.session.requestEstateInfo()
                    }
                ) {
                    onStatus(context.getString(R.string.world_estate_status_requested_info))
                }
            },
            enabled = isConnected,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("estate_refresh_info_btn"),
        ) {
            Text(stringResource(R.string.settings_estate_admin_refresh_info))
        }
    }

    // Resident picker dialog for Teleport Home Resident / Kick from Estate
    residentPickerMode?.let { mode ->
        val candidates = nearbyAvatars.filter { it.id != host.session.selfId }
        ThemedDialog(
            title = stringResource(R.string.settings_estate_admin_pick_resident_title),
            onDismissRequest = { residentPickerMode = null },
            confirmButton = {
                ThemedButton(onClick = { residentPickerMode = null }, variant = ThemedButtonVariant.TEXT) {
                    Text(stringResource(R.string.settings_cache_settings_cancel))
                }
            },
        ) {
            if (candidates.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_estate_admin_no_nearby_residents),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (avatar in candidates) {
                        val label = avatar.name ?: knownNames[avatar.id] ?: avatar.id.toString()
                        ThemedButton(
                            onClick = {
                                residentPickerMode = null
                                when (mode) {
                                    EstateResidentPickerMode.TELEPORT_HOME -> {
                                        if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                                                host.session.teleportHomeUser(avatar.id)
                                            }
                                        ) {
                                            onStatus(context.getString(R.string.world_estate_status_sent_home, label))
                                        }
                                    }

                                    EstateResidentPickerMode.KICK_FROM_ESTATE -> {
                                        pendingKickTarget = avatar.id to label
                                    }
                                }
                            },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text(label)
                        }
                    }
                }
            }
        }
    }

    pendingBanTarget?.let { (targetId, label) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_estate_admin_confirm_ban_title),
            message = stringResource(R.string.settings_estate_admin_confirm_ban_message, label),
            confirmLabel = stringResource(R.string.settings_estate_admin_confirm_ban_action),
            confirmTestTag = "estate_access_ban_confirm_btn",
            dismissTestTag = "estate_access_ban_dismiss_btn",
            onDismiss = { pendingBanTarget = null },
            onConfirm = {
                pendingBanTarget = null
                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                        host.session.updateEstateAccess(EstateAccessDeltaFlags.BANNED_AGENT_ADD, targetId)
                    }
                ) {
                    onStatus(context.getString(R.string.world_estate_status_banned, label))
                    searchQuery = ""
                }
            },
        )
    }

    pendingKickTarget?.let { (targetId, label) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_estate_admin_confirm_kick_title),
            message = stringResource(R.string.settings_estate_admin_confirm_kick_message, label),
            confirmLabel = stringResource(R.string.settings_estate_admin_confirm_kick_action),
            confirmTestTag = "estate_kick_confirm_btn",
            dismissTestTag = "estate_kick_dismiss_btn",
            onDismiss = { pendingKickTarget = null },
            onConfirm = {
                pendingKickTarget = null
                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                        host.session.kickEstateUser(targetId)
                    }
                ) {
                    onStatus(context.getString(R.string.world_estate_status_kicked, label))
                }
            },
        )
    }

    if (confirmTpAllHome) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_estate_admin_confirm_tp_all_title),
            message = stringResource(R.string.settings_estate_admin_confirm_tp_all_message),
            confirmLabel = stringResource(R.string.settings_estate_admin_confirm_tp_all_action),
            confirmTestTag = "estate_tp_home_all_confirm_btn",
            dismissTestTag = "estate_tp_home_all_dismiss_btn",
            onDismiss = { confirmTpAllHome = false },
            onConfirm = {
                confirmTpAllHome = false
                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                        host.session.teleportHomeAllUsers()
                    }
                ) {
                    onStatus(context.getString(R.string.world_estate_status_teleported_all_home))
                }
            },
        )
    }

    pendingDebugApply?.let { (scripts, collisions, physics) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_estate_admin_confirm_debug_title),
            message = stringResource(R.string.settings_estate_admin_confirm_debug_message),
            confirmLabel = stringResource(R.string.settings_estate_admin_confirm_debug_action),
            confirmTestTag = "estate_debug_confirm_btn",
            dismissTestTag = "estate_debug_dismiss_btn",
            onDismiss = { pendingDebugApply = null },
            onConfirm = {
                pendingDebugApply = null
                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                        host.session.setRegionDebug(scripts, collisions, physics)
                    }
                ) {
                    onStatus(context.getString(R.string.world_estate_status_applied_debug_switches))
                }
            },
        )
    }
}

@Composable
private fun EstateSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        ThemedSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier
                .semantics { contentDescription = label }
                .testTag(testTag),
        )
    }
}

private fun parseUuidOrNull(raw: String): UUID? = try {
    UUID.fromString(raw)
} catch (_: IllegalArgumentException) {
    null
}

private fun buildEstateFlags(
    baseFlags: Long,
    publicAccess: Boolean,
    allowDirectTp: Boolean,
    blockFlyOver: Boolean,
    allowVoiceChat: Boolean,
    denyAnonymous: Boolean,
    denyAgeUnverified: Boolean,
): Long {
    var flags = baseFlags
    fun setBit(bit: Long, on: Boolean) {
        flags = if (on) flags or bit else flags and bit.inv()
    }
    setBit(RegionFlags.EXTERNALLY_VISIBLE, publicAccess)
    setBit(RegionFlags.ALLOW_DIRECT_TELEPORT, allowDirectTp)
    setBit(RegionFlags.BLOCK_FLYOVER, blockFlyOver)
    setBit(RegionFlags.ALLOW_VOICE, allowVoiceChat)
    setBit(RegionFlags.DENY_ANONYMOUS, denyAnonymous)
    setBit(RegionFlags.DENY_AGEUNVERIFIED, denyAgeUnverified)
    return flags
}

internal fun filterObjectBonusInput(
    raw: String,
    locale: Locale = Locale.getDefault(),
): String {
    val localeDecimalSeparator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
    var seenSeparator = false
    return buildString(raw.length.coerceAtMost(6)) {
        for (ch in raw) {
            if (length >= 6) break
            if (LocaleFormatters.isDirectionalMark(ch)) continue
            when {
                Character.digit(ch, 10) >= 0 -> append(ch)

                ch == '.' || ch == ',' || ch == '\u066B' || ch == localeDecimalSeparator -> {
                    if (!seenSeparator) {
                        seenSeparator = true
                        append(ch)
                    }
                }
            }
        }
    }
}

@Composable
private fun EstateAdminReadOnlyBanner() {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("estate_admin_read_only_banner"),
    ) {
        Text(
            text = stringResource(R.string.settings_estate_admin_read_only_notice),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun EstateExperiencesTabContent(
    host: ViewerHost,
    isConnected: Boolean,
    canManageEstate: Boolean,
) {
    val scope = rememberCoroutineScope()
    val regionExperiences by host.session.regionExperiences.collectAsState()
    LaunchedEffect(isConnected, regionExperiences.capabilitiesAvailable) {
        if (
            isConnected &&
            regionExperiences.capabilitiesAvailable &&
            !regionExperiences.loaded &&
            !regionExperiences.loading
        ) {
            val _ = host.session.refreshRegionExperiences(force = false)
        }
    }
    LandExperiencesPanel(
        scopeTag = "estate",
        categories = listOf(
            LandExperienceListKind.KEY,
            LandExperienceListKind.ALLOWED,
            LandExperienceListKind.BLOCKED,
        ),
        listsByCategory = mapOf(
            LandExperienceListKind.KEY to regionExperiences.keyIds,
            LandExperienceListKind.ALLOWED to regionExperiences.allowedIds,
            LandExperienceListKind.BLOCKED to regionExperiences.blockedIds,
        ),
        summaries = regionExperiences.summaries,
        isConnected = isConnected,
        capabilitiesAvailable = regionExperiences.capabilitiesAvailable,
        findByNameAvailable = regionExperiences.findByNameAvailable,
        canEdit = canManageEstate,
        loading = regionExperiences.loading,
        error = regionExperiences.error,
        helperTextFor = { category ->
            when (category) {
                LandExperienceListKind.KEY -> stringResource(
                    R.string.settings_land_experiences_estate_helper_key,
                )

                LandExperienceListKind.ALLOWED -> stringResource(
                    R.string.settings_land_experiences_estate_helper_allowed,
                )

                LandExperienceListKind.BLOCKED -> stringResource(
                    R.string.settings_land_experiences_estate_helper_blocked,
                )
            }
        },
        onAddExperience = { category, expId ->
            val nextKey = when (category) {
                LandExperienceListKind.KEY -> regionExperiences.keyIds.filterNot { it == expId } + expId
                else -> regionExperiences.keyIds.filterNot { it == expId }
            }
            val nextAllowed = when (category) {
                LandExperienceListKind.ALLOWED -> regionExperiences.allowedIds.filterNot { it == expId } + expId
                else -> regionExperiences.allowedIds.filterNot { it == expId }
            }
            val nextBlocked = when (category) {
                LandExperienceListKind.BLOCKED -> regionExperiences.blockedIds.filterNot { it == expId } + expId
                else -> regionExperiences.blockedIds.filterNot { it == expId }
            }
            host.session.updateRegionExperiences(
                keyIds = nextKey,
                allowedIds = nextAllowed,
                blockedIds = nextBlocked,
            )
        },
        onRemoveExperience = { category, expId ->
            val nextKey = if (category == LandExperienceListKind.KEY) {
                regionExperiences.keyIds.filterNot { it == expId }
            } else {
                regionExperiences.keyIds
            }
            val nextAllowed = if (category == LandExperienceListKind.ALLOWED) {
                regionExperiences.allowedIds.filterNot { it == expId }
            } else {
                regionExperiences.allowedIds
            }
            val nextBlocked = if (category == LandExperienceListKind.BLOCKED) {
                regionExperiences.blockedIds.filterNot { it == expId }
            } else {
                regionExperiences.blockedIds
            }
            host.session.updateRegionExperiences(
                keyIds = nextKey,
                allowedIds = nextAllowed,
                blockedIds = nextBlocked,
            )
        },
        onRefresh = {
            val _ = scope.launch {
                val _ = host.session.refreshRegionExperiences(force = true)
            }
        },
        onSearchByName = { query ->
            host.session.findExperiencesByName(query)
        },
        worldInput = host.worldInput,
    )
}
