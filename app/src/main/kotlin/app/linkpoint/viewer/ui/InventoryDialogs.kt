package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventorySaleType
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

private val inventoryCreationDateFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private data class ShareRecipientOption(
    val id: UUID,
    val displayName: String,
    val subtitle: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResidentPickerDialog(
    target: InventoryTarget?,
    requiresNoCopyConfirm: Boolean,
    host: ViewerHost,
    onDismiss: () -> Unit,
    onConfirmShare: (recipientId: UUID, recipientName: String) -> Unit,
    dialogTitleOverride: String? = null,
    noCopyNameOverride: String? = null,
    isVerifyingShare: Boolean = false,
    shareBlockedMessage: String? = null,
) {
    val friends by host.session.friends.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val gridSearch by host.session.gridSearch.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var uuidFallback by remember { mutableStateOf("") }
    var pendingNoCopyRecipient by remember { mutableStateOf<ShareRecipientOption?>(null) }

    LaunchedEffect(friends, nearby) {
        val unknownIds =
            buildList {
                friends.forEach { if (it.name.isNullOrBlank()) add(it.id) }
                nearby.forEach { if (it.name.isNullOrBlank()) add(it.id) }
            }
        if (unknownIds.isNotEmpty()) {
            host.session.requestAvatarNames(unknownIds)
        }
    }

    LaunchedEffect(selectedTab, searchQuery) {
        if (selectedTab == 2) {
            val trimmed = searchQuery.trim()
            if (trimmed.length >= 2) {
                delay(250)
                host.session.searchPeople(trimmed)
            }
        }
    }

    val query = searchQuery.trim()
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val friendOptions =
        remember(friends, knownNames, query, activeLocaleTags, defaultLocale) {
            friends
                .map { f ->
                    val name = f.name?.takeIf { it.isNotBlank() } ?: knownNames[f.id] ?: "—"
                    val status =
                        when (f.online) {
                            true -> "Online"
                            false -> "Offline"
                            null -> "—"
                        }
                    ShareRecipientOption(id = f.id, displayName = name, subtitle = status)
                }.filter {
                    query.isEmpty() || it.displayName.contains(query, ignoreCase = true)
                }.sortedWith(
                    compareByDescending<ShareRecipientOption> { it.subtitle == "Online" }
                        .thenBy(LocaleFormatters.stringComparator(locale = defaultLocale)) { it.displayName }
                        .thenBy { it.id },
                )
        }

    val nearbyOptions =
        remember(nearby, knownNames, query, activeLocaleTags, defaultLocale) {
            nearby
                .map { n ->
                    val name = n.name?.takeIf { it.isNotBlank() } ?: knownNames[n.id] ?: "—"
                    val dist = n.distance?.let { LocaleFormatters.formatDecimal(it, decimals = 0, template = "%s m") } ?: "—"
                    ShareRecipientOption(id = n.id, displayName = name, subtitle = dist)
                }.filter {
                    query.isEmpty() || it.displayName.contains(query, ignoreCase = true)
                }.sortedWith(
                    compareBy<ShareRecipientOption, String>(LocaleFormatters.stringComparator(locale = defaultLocale)) { it.displayName }
                        .thenBy { it.id },
                )
        }

    val residentSourceLabels = residentSuggestionSourceLabels()
    val directoryOptions =
        remember(query, gridSearch.people, nearby, friends, knownNames, host.session.selfId, residentSourceLabels) {
            buildResidentSuggestions(
                query = query,
                directoryPeople = gridSearch.people,
                nearbyAvatars = nearby,
                friends = friends,
                knownNames = knownNames,
                selfId = host.session.selfId,
                sourceLabels = residentSourceLabels,
            ).take(12).map { suggestion ->
                ShareRecipientOption(
                    id = suggestion.agentId,
                    displayName = suggestion.name,
                    subtitle = suggestion.source,
                )
            }
        }

    val parsedFallbackUuid =
        remember(uuidFallback, searchQuery, host.session.selfId) {
            val candidate = parseFallbackUuid(uuidFallback) ?: parseFallbackUuid(searchQuery)
            candidate?.takeIf { it != host.session.selfId }
        }

    val canConfirmRecipient = !isVerifyingShare && shareBlockedMessage == null

    LaunchedEffect(canConfirmRecipient) {
        if (!canConfirmRecipient) {
            pendingNoCopyRecipient = null
        }
    }

    fun selectRecipient(option: ShareRecipientOption) {
        if (!canConfirmRecipient) return
        if (requiresNoCopyConfirm) {
            pendingNoCopyRecipient = option
        } else {
            onConfirmShare(option.id, option.displayName)
        }
    }

    val activeList =
        when (selectedTab) {
            0 -> friendOptions
            1 -> nearbyOptions
            else -> directoryOptions
        }

    pendingNoCopyRecipient?.let { recipient ->
        ThemedDialog(
            title = stringResource(R.string.inventory_share_nocopy_title),
            onDismissRequest = { pendingNoCopyRecipient = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        pendingNoCopyRecipient = null
                        onConfirmShare(recipient.id, recipient.displayName)
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_share_nocopy_confirm"),
                ) {
                    Text(stringResource(R.string.inventory_share_nocopy_confirm))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingNoCopyRecipient = null },
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        ) {
            Text(
                stringResource(
                    R.string.inventory_share_nocopy_body,
                    noCopyNameOverride ?: target?.name.orEmpty(),
                    recipient.displayName,
                ),
            )
        }
        return
    }

    ThemedDialog(
        title = dialogTitleOverride ?: stringResource(R.string.inventory_share_dialog_title, target?.name.orEmpty()),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        modifier = Modifier.testTag("inventory_resident_picker_dialog"),
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isVerifyingShare) {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    size = 16.dp,
                    label = stringResource(R.string.inventory_share_verifying_subfolders),
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("inventory_share_verifying_status")
                        .linkpointPoliteStatus(),
                )
            } else if (shareBlockedMessage != null) {
                Text(
                    text = shareBlockedMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("inventory_share_blocked_error")
                        .linkpointPoliteStatus(),
                )
            }
            val shareTabs = listOf(
                SubViewEntry("friends", stringResource(R.string.commerce_inv_share_tab_friends)),
                SubViewEntry("nearby", stringResource(R.string.commerce_inv_share_tab_nearby)),
                SubViewEntry("search", stringResource(R.string.commerce_inv_share_tab_search)),
            )
            ThemedSegmentedSubViewBar(
                entries = shareTabs,
                selectedId = when (selectedTab) {
                    0 -> "friends"
                    1 -> "nearby"
                    else -> "search"
                },
                onSelect = { id ->
                    selectedTab = when (id) {
                        "friends" -> 0
                        "nearby" -> 1
                        else -> 2
                    }
                },
                hideOnLcars = false,
                labelProvider = { entry ->
                    when (entry.id) {
                        "friends" -> stringResource(R.string.inventory_share_tab_friends)
                        "nearby" -> stringResource(R.string.inventory_share_tab_nearby)
                        else -> stringResource(R.string.inventory_share_tab_search)
                    }
                },
                testTagProvider = { entry ->
                    when (entry.id) {
                        "friends" -> "inventory_share_tab_friends"
                        "nearby" -> "inventory_share_tab_nearby"
                        else -> "inventory_share_tab_search"
                    }
                },
            )
            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = {
                    Text(
                        stringResource(
                            if (selectedTab == 2) {
                                R.string.inventory_share_directory_placeholder
                            } else {
                                R.string.inventory_share_search_placeholder
                            },
                        ),
                    )
                },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        ThemedIconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.inventory_share_clear_search_cd),
                            )
                        }
                    }
                },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("inventory_share_search_input"),
            )
            if (activeList.isEmpty()) {
                Text(
                    text =
                    stringResource(
                        when (selectedTab) {
                            0 -> R.string.inventory_share_empty_friends

                            1 -> R.string.inventory_share_empty_nearby

                            else -> if (query.isEmpty()) {
                                R.string.inventory_share_empty_search
                            } else {
                                R.string.inventory_share_empty_search_no_matches
                            }
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp).linkpointPoliteStatus(),
                )
            } else {
                LazyColumn(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = if (selectedTab == 2) 190.dp else 260.dp),
                ) {
                    items(activeList, key = { it.id }) { option ->
                        SafeListItem(
                            headlineContent = {
                                Text(
                                    text = option.displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = { Text(option.subtitle) },
                            leadingContent = { Icon(Icons.Filled.Person, contentDescription = null) },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .alpha(if (canConfirmRecipient) 1f else 0.5f)
                                .audioClickable(enabled = canConfirmRecipient, role = Role.Button) {
                                    selectRecipient(option)
                                },
                        )
                    }
                }
            }
            if (selectedTab == 2) {
                HorizontalDivider()
                ThemedTextField(
                    value = uuidFallback,
                    onValueChange = { uuidFallback = it },
                    label = { Text(stringResource(R.string.inventory_share_uuid_label)) },
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("inventory_share_uuid_input"),
                )
                if (parsedFallbackUuid != null) {
                    val fallbackName = knownNames[parsedFallbackUuid] ?: parsedFallbackUuid.toString().take(8)
                    ThemedButton(
                        onClick = {
                            selectRecipient(
                                ShareRecipientOption(
                                    id = parsedFallbackUuid,
                                    displayName = fallbackName,
                                    subtitle = "UUID",
                                ),
                            )
                        },
                        enabled = canConfirmRecipient,
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_share_uuid_confirm"),
                    ) {
                        Text(stringResource(R.string.inventory_share_uuid_action))
                    }
                }
            }
        }
    }
}

internal enum class InventoryPropertiesDismissAction {
    BLOCK,
    CONFIRM_DISCARD,
    DISMISS,
}

internal enum class InventoryPropertiesReadOnlyReason {
    LIBRARY,
    LINK,
    TRASH,
    CURRENT_OUTFIT,
}

internal data class InventoryPropertiesControlState(
    val descriptionEnabled: Boolean,
    val nextCopyEnabled: Boolean,
    val nextModifyEnabled: Boolean,
    val nextTransferEnabled: Boolean,
    val groupCopyEnabled: Boolean,
    val everyoneCopyEnabled: Boolean,
    val salePriceEnabled: Boolean,
    val enabledSaleTypes: Set<Int>,
)

internal object InventoryPropertiesEditorLogic {
    fun readOnlyReason(
        item: InventoryItem,
        inv: InventoryState,
    ): InventoryPropertiesReadOnlyReason? = when {
        inv.isLibraryItem(item) -> InventoryPropertiesReadOnlyReason.LIBRARY
        item.isLink -> InventoryPropertiesReadOnlyReason.LINK
        inv.isItemInTrash(item) -> InventoryPropertiesReadOnlyReason.TRASH
        inv.isItemInCurrentOutfit(item) -> InventoryPropertiesReadOnlyReason.CURRENT_OUTFIT
        else -> null
    }

    /**
     * Toggle a Next-Owner permission bit while enforcing Second Life's Copy-or-Transfer invariant
     * (modeled on `ObjectPermissionsLogic.sanitizeNextOwnerMask`), preserving non-CMT bits and
     * never expanding a zero [allowedMask] to `PERM_ALL`.
     */
    fun toggleNextOwnerMask(
        currentMask: Long,
        allowedMask: Long,
        bit: Long,
        enabled: Boolean,
    ): Long {
        val nonCmtBits = currentMask and InventoryPermissions.PERM_CMT.inv()
        val desiredCmt = toggleMaskBit(currentMask, bit, enabled) and InventoryPermissions.PERM_CMT
        var sanitizedCmt = desiredCmt and allowedMask

        val hasCopy = (sanitizedCmt and InventoryPermissions.PERM_COPY) != 0L
        val hasTransfer = (sanitizedCmt and InventoryPermissions.PERM_TRANSFER) != 0L
        if (!hasCopy && !hasTransfer) {
            val canCopy = (allowedMask and InventoryPermissions.PERM_COPY) != 0L
            val canTransfer = (allowedMask and InventoryPermissions.PERM_TRANSFER) != 0L
            when (bit) {
                InventoryPermissions.PERM_COPY -> {
                    if (canTransfer) {
                        sanitizedCmt = sanitizedCmt or InventoryPermissions.PERM_TRANSFER
                    } else if (canCopy) {
                        sanitizedCmt = sanitizedCmt or InventoryPermissions.PERM_COPY
                    }
                }

                InventoryPermissions.PERM_TRANSFER -> {
                    if (canCopy) {
                        sanitizedCmt = sanitizedCmt or InventoryPermissions.PERM_COPY
                    } else if (canTransfer) {
                        sanitizedCmt = sanitizedCmt or InventoryPermissions.PERM_TRANSFER
                    }
                }

                else -> {
                    if (canTransfer) {
                        sanitizedCmt = sanitizedCmt or InventoryPermissions.PERM_TRANSFER
                    } else if (canCopy) {
                        sanitizedCmt = sanitizedCmt or InventoryPermissions.PERM_COPY
                    }
                }
            }
        }
        return nonCmtBits or sanitizedCmt
    }

    fun controlState(
        item: InventoryItem,
        readOnly: Boolean,
        saving: Boolean,
    ): InventoryPropertiesControlState {
        val interactive = !readOnly && !saving
        val allowedMask = item.effectiveAllowedMask()
        val allowCopy = interactive && (allowedMask and InventoryPermissions.PERM_COPY) != 0L
        val allowModify = interactive && (allowedMask and InventoryPermissions.PERM_MODIFY) != 0L
        val allowTransfer = interactive && (allowedMask and InventoryPermissions.PERM_TRANSFER) != 0L
        val enabledSaleTypes = buildSet {
            if (interactive) {
                add(InventorySaleType.NOT_FOR_SALE)
                if (allowTransfer) {
                    add(InventorySaleType.ORIGINAL)
                    add(InventorySaleType.CONTENTS)
                    if (allowCopy) {
                        add(InventorySaleType.COPY)
                    }
                }
            }
        }
        return InventoryPropertiesControlState(
            descriptionEnabled = interactive && item.canOwnerModify,
            nextCopyEnabled = allowCopy,
            nextModifyEnabled = allowModify,
            nextTransferEnabled = allowTransfer,
            groupCopyEnabled = allowCopy,
            everyoneCopyEnabled = allowCopy,
            salePriceEnabled = interactive,
            enabledSaleTypes = enabledSaleTypes,
        )
    }

    fun isDirty(
        item: InventoryItem,
        description: String,
        nextOwnerMask: Long,
        groupMask: Long,
        everyoneMask: Long,
        saleType: Int,
        salePriceText: String,
    ): Boolean {
        val effectiveSalePrice =
            if (saleType == InventorySaleType.NOT_FOR_SALE) {
                0
            } else {
                salePriceText.toIntOrNull()?.coerceAtLeast(0) ?: 0
            }
        val initialEffectiveSalePrice =
            if (item.saleType == InventorySaleType.NOT_FOR_SALE) {
                0
            } else {
                item.salePrice.coerceAtLeast(0)
            }
        return description != item.description ||
            nextOwnerMask != item.nextOwnerMask ||
            groupMask != item.groupMask ||
            everyoneMask != item.everyoneMask ||
            saleType != item.saleType ||
            effectiveSalePrice != initialEffectiveSalePrice
    }

    fun dismissAction(
        saving: Boolean,
        isDirty: Boolean,
    ): InventoryPropertiesDismissAction = when {
        saving -> InventoryPropertiesDismissAction.BLOCK
        isDirty -> InventoryPropertiesDismissAction.CONFIRM_DISCARD
        else -> InventoryPropertiesDismissAction.DISMISS
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun InventoryPropertiesSheet(
    item: InventoryItem,
    inv: InventoryState,
    host: ViewerHost,
    saving: Boolean,
    actionFeedback: AsyncActionFeedback = AsyncActionFeedback.Idle,
    onDismissFeedback: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (InventoryItemPropertiesUpdate) -> Unit,
    onCopiedUuid: (String) -> Unit = {},
    readOnly: Boolean = false,
) {
    val context = LocalContext.current
    val knownNames by host.session.knownNames.collectAsState()
    val creatorUuidDisplay = item.creatorId.takeUnless { it == Messages.NULL_UUID }?.toString() ?: "—"
    val itemUuidDisplay = item.id.toString()
    val assetUuidDisplay = item.assetId?.takeUnless { it == Messages.NULL_UUID }?.toString() ?: "—"

    fun copyUuidToClipboard(label: String, value: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        onCopiedUuid(label)
    }

    LaunchedEffect(item.creatorId, item.ownerId) {
        val ids = listOf(item.creatorId, item.ownerId).filter { it != Messages.NULL_UUID }
        if (ids.isNotEmpty()) {
            host.session.requestAvatarNames(ids)
        }
    }

    val computedReadOnlyReason = remember(item, inv) {
        InventoryPropertiesEditorLogic.readOnlyReason(item, inv)
    }
    val effectiveReadOnly = readOnly || computedReadOnlyReason != null
    val allowedMask = remember(item) { item.effectiveAllowedMask() }

    val controls = remember(item, effectiveReadOnly, saving) {
        InventoryPropertiesEditorLogic.controlState(
            item = item,
            readOnly = effectiveReadOnly,
            saving = saving,
        )
    }

    var description by remember(item.id, item.description) { mutableStateOf(item.description) }
    var nextOwnerMask by remember(item.id, item.nextOwnerMask) { mutableLongStateOf(item.nextOwnerMask) }
    var groupMask by remember(item.id, item.groupMask) { mutableLongStateOf(item.groupMask) }
    var everyoneMask by remember(item.id, item.everyoneMask) { mutableLongStateOf(item.everyoneMask) }
    var saleType by remember(item.id, item.saleType) { mutableIntStateOf(item.saleType) }
    var salePriceText by remember(item.id, item.salePrice) { mutableStateOf(item.salePrice.toString()) }
    var showDiscardConfirm by remember(item.id) { mutableStateOf(false) }

    val isDirty = !effectiveReadOnly && InventoryPropertiesEditorLogic.isDirty(
        item = item,
        description = description,
        nextOwnerMask = nextOwnerMask,
        groupMask = groupMask,
        everyoneMask = everyoneMask,
        saleType = saleType,
        salePriceText = salePriceText,
    )
    val latestSaving by rememberUpdatedState(saving)
    val latestIsDirty by rememberUpdatedState(isDirty)
    val requestDismiss = {
        when (InventoryPropertiesEditorLogic.dismissAction(saving = latestSaving, isDirty = latestIsDirty)) {
            InventoryPropertiesDismissAction.BLOCK -> Unit
            InventoryPropertiesDismissAction.CONFIRM_DISCARD -> showDiscardConfirm = true
            InventoryPropertiesDismissAction.DISMISS -> onDismiss()
        }
    }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { targetValue ->
            if (targetValue == SheetValue.Hidden) {
                when (InventoryPropertiesEditorLogic.dismissAction(saving = latestSaving, isDirty = latestIsDirty)) {
                    InventoryPropertiesDismissAction.BLOCK -> false

                    InventoryPropertiesDismissAction.CONFIRM_DISCARD -> {
                        showDiscardConfirm = true
                        false
                    }

                    InventoryPropertiesDismissAction.DISMISS -> true
                }
            } else {
                true
            }
        },
    )

    val creatorName =
        if (item.creatorId == Messages.NULL_UUID) {
            "—"
        } else {
            knownNames[item.creatorId] ?: "—"
        }
    val ownerName =
        if (item.ownerId == Messages.NULL_UUID) {
            "—"
        } else {
            knownNames[item.ownerId] ?: "—"
        }
    val acquiredLabel =
        remember(item.creationDate) {
            if (item.creationDate <= 0) {
                "—"
            } else {
                Instant.ofEpochSecond(item.creationDate.toLong())
                    .atZone(ZoneId.systemDefault())
                    .format(inventoryCreationDateFmt.withLocale(Locale.getDefault()))
            }
        }

    val dismissAction = InventoryPropertiesEditorLogic.dismissAction(saving = saving, isDirty = isDirty)
    ThemedBottomSheet(
        onDismissRequest = requestDismiss,
        sheetState = sheetState,
        paneTitleText = item.name,
        canDismiss = dismissAction == InventoryPropertiesDismissAction.DISMISS,
        onDismissBlocked = if (dismissAction == InventoryPropertiesDismissAction.CONFIRM_DISCARD) {
            { showDiscardConfirm = true }
        } else {
            null
        },
        modifier = Modifier.testTag("inventory_properties_sheet"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.inventory_properties_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${InventoryActionLogic.assetTypeLabel(inv, item)} · ${inv.folderBreadcrumb(item.parentId)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (effectiveReadOnly) {
                val readOnlyNoticeRes = when (computedReadOnlyReason) {
                    InventoryPropertiesReadOnlyReason.LIBRARY, null -> R.string.inventory_properties_readonly_notice
                    InventoryPropertiesReadOnlyReason.LINK -> R.string.inventory_properties_readonly_link_notice
                    InventoryPropertiesReadOnlyReason.TRASH -> R.string.inventory_properties_readonly_trash_notice
                    InventoryPropertiesReadOnlyReason.CURRENT_OUTFIT -> R.string.inventory_properties_readonly_current_outfit_notice
                }
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().testTag("inventory_properties_readonly_banner"),
                ) {
                    Text(
                        text = stringResource(readOnlyNoticeRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            HorizontalDivider()

            PropertyMetaRow(label = stringResource(R.string.inventory_properties_creator), value = creatorName)
            PropertyMetaRow(label = stringResource(R.string.inventory_properties_owner), value = ownerName)
            PropertyMetaRow(label = stringResource(R.string.inventory_properties_acquired), value = acquiredLabel)
            PropertyMetaRow(
                label = stringResource(R.string.inventory_properties_owner_perms),
                value = item.permissionSummary(),
            )

            ThemedTextField(
                value = description,
                onValueChange = { if (!effectiveReadOnly) description = it.take(127) },
                label = { Text(stringResource(R.string.inventory_properties_description)) },
                enabled = controls.descriptionEnabled,
                readOnly = effectiveReadOnly,
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("inventory_properties_description_input"),
            )

            HorizontalDivider()

            Text(
                text = stringResource(R.string.inventory_properties_next_owner),
                style = MaterialTheme.typography.titleSmall,
            )
            PermissionSwitchRow(
                label = stringResource(R.string.inventory_properties_perm_copy),
                checked = (nextOwnerMask and InventoryPermissions.PERM_COPY) != 0L,
                enabled = controls.nextCopyEnabled,
                onCheckedChange = { checked ->
                    nextOwnerMask = InventoryPropertiesEditorLogic.toggleNextOwnerMask(
                        currentMask = nextOwnerMask,
                        allowedMask = allowedMask,
                        bit = InventoryPermissions.PERM_COPY,
                        enabled = checked,
                    )
                },
                modifier = Modifier.testTag("inventory_prop_next_copy"),
            )
            PermissionSwitchRow(
                label = stringResource(R.string.inventory_properties_perm_modify),
                checked = (nextOwnerMask and InventoryPermissions.PERM_MODIFY) != 0L,
                enabled = controls.nextModifyEnabled,
                onCheckedChange = { checked ->
                    nextOwnerMask = InventoryPropertiesEditorLogic.toggleNextOwnerMask(
                        currentMask = nextOwnerMask,
                        allowedMask = allowedMask,
                        bit = InventoryPermissions.PERM_MODIFY,
                        enabled = checked,
                    )
                },
                modifier = Modifier.testTag("inventory_prop_next_modify"),
            )
            PermissionSwitchRow(
                label = stringResource(R.string.inventory_properties_perm_transfer),
                checked = (nextOwnerMask and InventoryPermissions.PERM_TRANSFER) != 0L,
                enabled = controls.nextTransferEnabled,
                onCheckedChange = { checked ->
                    nextOwnerMask = InventoryPropertiesEditorLogic.toggleNextOwnerMask(
                        currentMask = nextOwnerMask,
                        allowedMask = allowedMask,
                        bit = InventoryPermissions.PERM_TRANSFER,
                        enabled = checked,
                    )
                },
                modifier = Modifier.testTag("inventory_prop_next_transfer"),
            )

            HorizontalDivider()

            Text(
                text = stringResource(R.string.inventory_properties_group_everyone),
                style = MaterialTheme.typography.titleSmall,
            )
            PermissionSwitchRow(
                label = stringResource(R.string.inventory_properties_group_copy),
                checked = (groupMask and InventoryPermissions.PERM_COPY) != 0L,
                enabled = controls.groupCopyEnabled,
                onCheckedChange = { checked ->
                    groupMask = toggleMaskBit(groupMask, InventoryPermissions.PERM_COPY, checked)
                },
                modifier = Modifier.testTag("inventory_prop_group_copy"),
            )
            PermissionSwitchRow(
                label = stringResource(R.string.inventory_properties_everyone_copy),
                checked = (everyoneMask and InventoryPermissions.PERM_COPY) != 0L,
                enabled = controls.everyoneCopyEnabled,
                onCheckedChange = { checked ->
                    everyoneMask = toggleMaskBit(everyoneMask, InventoryPermissions.PERM_COPY, checked)
                },
                modifier = Modifier.testTag("inventory_prop_everyone_copy"),
            )

            HorizontalDivider()

            Text(
                text = stringResource(R.string.inventory_properties_for_sale),
                style = MaterialTheme.typography.titleSmall,
            )
            val saleOptions =
                listOf(
                    InventorySaleType.NOT_FOR_SALE to R.string.inventory_properties_sale_none,
                    InventorySaleType.ORIGINAL to R.string.inventory_properties_sale_original,
                    InventorySaleType.COPY to R.string.inventory_properties_sale_copy,
                    InventorySaleType.CONTENTS to R.string.inventory_properties_sale_contents,
                )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                saleOptions.forEach { (code, labelRes) ->
                    ThemedChip(
                        selected = saleType == code,
                        onClick = { if (!effectiveReadOnly) saleType = code },
                        enabled = code in controls.enabledSaleTypes,
                        label = { Text(stringResource(labelRes)) },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_prop_sale_$code"),
                    )
                }
            }
            if (saleType != InventorySaleType.NOT_FOR_SALE) {
                ThemedTextField(
                    value = salePriceText,
                    onValueChange = { raw -> if (!effectiveReadOnly) salePriceText = raw.filter { it.isDigit() }.take(7) },
                    label = { Text(stringResource(R.string.inventory_properties_sale_price)) },
                    enabled = controls.salePriceEnabled,
                    readOnly = effectiveReadOnly,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("inventory_properties_sale_price_input"),
                )
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.inventory_properties_identifiers),
                style = MaterialTheme.typography.titleSmall,
            )
            val creatorUuidLabel = stringResource(R.string.inventory_properties_creator_uuid)
            PropertyIdentifierRow(
                label = creatorUuidLabel,
                value = creatorUuidDisplay,
                copyTestTag = "inventory_properties_copy_creator_uuid",
                onCopy = if (creatorUuidDisplay != "—") {
                    { copyUuidToClipboard(creatorUuidLabel, creatorUuidDisplay) }
                } else {
                    null
                },
            )
            val itemUuidLabel = stringResource(R.string.inventory_properties_item_uuid)
            PropertyIdentifierRow(
                label = itemUuidLabel,
                value = itemUuidDisplay,
                copyTestTag = "inventory_properties_copy_item_uuid",
                onCopy = { copyUuidToClipboard(itemUuidLabel, itemUuidDisplay) },
            )
            val assetOrTargetUuidLabel = stringResource(
                if (item.isLink) {
                    R.string.inventory_properties_linked_target_uuid
                } else {
                    R.string.inventory_properties_asset_uuid
                },
            )
            PropertyIdentifierRow(
                label = assetOrTargetUuidLabel,
                value = assetUuidDisplay,
                copyTestTag = "inventory_properties_copy_asset_uuid",
                onCopy = if (assetUuidDisplay != "—") {
                    { copyUuidToClipboard(assetOrTargetUuidLabel, assetUuidDisplay) }
                } else {
                    null
                },
            )

            Spacer(modifier = Modifier.padding(top = 4.dp))

            if (saving) {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    size = 16.dp,
                    label = stringResource(R.string.loading_state_default),
                )
            }

            LinkpointInlineStatusBanner(
                feedback = actionFeedback,
                onDismiss = onDismissFeedback,
                testTag = "inventory_properties_feedback_banner",
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                ThemedButton(
                    onClick = requestDismiss,
                    enabled = !saving,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (effectiveReadOnly) R.string.social_info_close else R.string.action_cancel,
                        ),
                    )
                }
                if (!effectiveReadOnly) {
                    ThemedButton(
                        onClick = {
                            val parsedPrice =
                                if (saleType == InventorySaleType.NOT_FOR_SALE) {
                                    0
                                } else {
                                    salePriceText.toIntOrNull()?.coerceAtLeast(0) ?: 0
                                }
                            onSave(
                                InventoryItemPropertiesUpdate(
                                    description = if (item.canOwnerModify) description else null,
                                    nextOwnerMask = nextOwnerMask,
                                    groupMask = groupMask,
                                    everyoneMask = everyoneMask,
                                    saleType = saleType,
                                    salePrice = parsedPrice,
                                ),
                            )
                        },
                        enabled = !saving,
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_properties_save"),
                    ) {
                        Text(stringResource(R.string.inventory_properties_save))
                    }
                }
            }
        }
    }

    if (showDiscardConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.commerce_inventory_properties_discard_title),
            message = stringResource(R.string.commerce_inventory_properties_discard_body, item.name),
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            onDismiss = { showDiscardConfirm = false },
            confirmTestTag = "inventory_properties_discard_confirm",
            dismissTestTag = "inventory_properties_discard_cancel",
        )
    }
}

@Composable
private fun PropertyIdentifierRow(
    label: String,
    value: String,
    copyTestTag: String,
    onCopy: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SelectionContainer {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        if (onCopy != null) {
            ThemedButton(
                onClick = onCopy,
                variant = ThemedButtonVariant.OUTLINED,
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag(copyTestTag),
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.inventory_properties_copy_uuid))
            }
        }
    }
}

@Composable
private fun PropertyMetaRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    ThemedSwitchRow(
        title = label,
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
    )
}

private fun toggleMaskBit(
    mask: Long,
    bit: Long,
    enabled: Boolean,
): Long = if (enabled) mask or bit else mask and bit.inv()
