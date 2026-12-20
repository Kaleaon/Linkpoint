package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.DisplayNameFormat
import app.linkpoint.core.model.MuteEntry
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.Contacts
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.IcsEvent
import app.linkpoint.core.tools.LinkResult
import app.linkpoint.core.tools.LinkService
import app.linkpoint.core.tools.LovenseConfig
import app.linkpoint.core.tools.LovenseLocalTlsPolicy
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.LocalGridRuntime
import app.linkpoint.viewer.LocalGridService
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.PreviewCardChrome
import app.linkpoint.viewer.theme.family
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkeletonDetail
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.frutigerAeroGloss
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.themedLiquidGlass
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.math.roundToInt

private enum class BlockFilter {
    ALL,
    RESIDENTS,
    OBJECTS,
}

/**
 * Flip a single [MuteFlags] channel bit in the inverted Second Life mute bitmask
 * (`0` = muted, `1` = allowed). Keeps the entry active with [MuteFlags.ALL] when
 * all four channels are allowed so explicit unblock remains user-driven.
 */
internal fun toggleMutePropertyFlag(
    currentFlags: Long,
    propertyFlag: Long,
): Long = (currentFlags xor propertyFlag) and 0xFFFFFFFFL

internal data class BlockTargetResolution(
    val uuid: UUID? = null,
    val name: String = "",
    val nameErrorRes: Int? = null,
    val uuidErrorRes: Int? = null,
)

/**
 * Resolve the target UUID and display name for [AddBlockDialog] in Resident, Object,
 * or By-name mode, validating optional fallback UUID input and rejecting self-blocks.
 */
internal fun resolveBlockTarget(
    type: MuteType,
    query: String,
    uuidInput: String,
    selectedResident: ResidentSuggestion?,
    selectedObject: AreaSearchItem?,
    knownNames: Map<UUID, String>,
    selfId: UUID?,
): BlockTargetResolution {
    val trimmedQuery = query.trim()
    val trimmedUuid = uuidInput.trim()
    if (type == MuteType.BY_NAME) {
        return if (trimmedQuery.isEmpty()) {
            BlockTargetResolution(nameErrorRes = R.string.shell_more_block_error_empty_name)
        } else {
            BlockTargetResolution(uuid = null, name = trimmedQuery)
        }
    }

    val explicitUuid = if (trimmedUuid.isNotEmpty()) {
        val parsed = parseFallbackUuid(trimmedUuid)
            ?: return BlockTargetResolution(uuidErrorRes = R.string.shell_more_block_error_invalid_uuid)
        parsed
    } else {
        null
    }

    val resolvedId: UUID? = when (type) {
        MuteType.AGENT -> selectedResident?.agentId ?: explicitUuid ?: parseFallbackUuid(trimmedQuery)
        MuteType.OBJECT -> selectedObject?.fullId ?: explicitUuid ?: parseFallbackUuid(trimmedQuery)
        else -> explicitUuid ?: parseFallbackUuid(trimmedQuery)
    }

    if (resolvedId == null || resolvedId == MuteListCodec.NULL_UUID) {
        return BlockTargetResolution(
            nameErrorRes = if (type == MuteType.OBJECT) {
                R.string.shell_more_block_error_select_object
            } else {
                R.string.shell_more_block_error_select_resident
            },
        )
    }

    if (type == MuteType.AGENT && selfId != null && resolvedId == selfId) {
        return BlockTargetResolution(
            nameErrorRes = if (explicitUuid == null) R.string.shell_more_block_error_self else null,
            uuidErrorRes = if (explicitUuid != null) R.string.shell_more_block_error_self else null,
        )
    }

    val resolvedName = when (type) {
        MuteType.AGENT -> selectedResident?.name
        MuteType.OBJECT -> selectedObject?.name
        else -> null
    } ?: knownNames[resolvedId]?.takeIf { it.isNotBlank() }
        ?: trimmedQuery.takeIf { it.isNotEmpty() && parseFallbackUuid(it) == null }.orEmpty()

    return BlockTargetResolution(uuid = resolvedId, name = resolvedName)
}

private data class MuteFlagChipSpec(
    val flag: Long,
    @param:StringRes val labelRes: Int,
    val tagSuffix: String,
)

private val MUTE_FLAG_SPECS = listOf(
    MuteFlagChipSpec(MuteFlags.TEXT_CHAT, R.string.shell_more_mute_flag_text, "text"),
    MuteFlagChipSpec(MuteFlags.VOICE_CHAT, R.string.shell_more_mute_flag_voice, "voice"),
    MuteFlagChipSpec(MuteFlags.PARTICLES, R.string.shell_more_mute_flag_particles, "particles"),
    MuteFlagChipSpec(MuteFlags.OBJECT_SOUNDS, R.string.shell_more_mute_flag_sounds, "sounds"),
)

@Composable
private fun MuteFlagChipsRow(
    flags: Long,
    tagPrefix: String,
    onToggleFlag: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (spec in MUTE_FLAG_SPECS) {
            val muted = (flags and spec.flag) == 0L
            ThemedChip(
                selected = muted,
                onClick = { onToggleFlag(spec.flag) },
                label = { Text(stringResource(spec.labelRes)) },
                modifier = Modifier.testTag("${tagPrefix}_${spec.tagSuffix}"),
            )
        }
    }
}

@Composable
internal fun BlockedListScreen(host: ViewerHost) {
    val entries by host.session.muteList.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_MUTE_LIST] ?: "all"
    val filter = when (activeSubView) {
        "residents" -> BlockFilter.RESIDENTS
        "objects" -> BlockFilter.OBJECTS
        else -> BlockFilter.ALL
    }
    var search by rememberSaveable { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = java.util.Locale.getDefault()
    val filtered =
        remember(entries, filter, search, activeLocaleTags, defaultLocale) {
            val q = search.trim().lowercase()
            entries
                .filter { e ->
                    val typeOk =
                        when (filter) {
                            BlockFilter.ALL -> true
                            BlockFilter.RESIDENTS -> e.type == MuteType.AGENT || e.type == MuteType.BY_NAME
                            BlockFilter.OBJECTS -> e.type == MuteType.OBJECT
                        }
                    val queryOk =
                        q.isEmpty() ||
                            e.name.lowercase().contains(q) ||
                            (
                                e.id != MuteListCodec.NULL_UUID &&
                                    e.id
                                        .toString()
                                        .lowercase()
                                        .contains(q)
                                )
                    typeOk && queryOk
                }.sortedWith(
                    compareBy<MuteEntry> { it.type.code }
                        .thenBy(LocaleFormatters.stringComparator(locale = defaultLocale)) { it.name }
                        .thenBy { it.id },
                )
        }

    ResponsiveScreenContainer(
        modifier = Modifier.fillMaxSize(),
        maxWidth = 760.dp,
        contentModifier = Modifier.testTag("blocked_list_screen_content"),
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedTextField(
                        value = search,
                        onValueChange = { search = it },
                        label = { Text(stringResource(R.string.shell_more_filter_blocked_residents_objects)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("blocked_search_input"),
                    )
                    ThemedButton(
                        onClick = { showAddDialog = true },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("blocked_add_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) { Text(stringResource(R.string.shell_more_add_block)) }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (filtered.isEmpty()) {
                LinkpointStateBlock(
                    message = if (entries.isEmpty()) {
                        stringResource(R.string.social_blocked_list_empty)
                    } else {
                        stringResource(R.string.social_blocked_list_filter_empty)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(
                        filtered,
                        key = { e -> "${e.type.code}:${e.id}:${e.name}" },
                    ) { entry ->
                        val displayName =
                            entry.name.ifBlank {
                                host.session.knownName(entry.id) ?: "—"
                            }
                        val typeLabel = stringResource(entry.type.labelRes())
                        val detail =
                            buildString {
                                append(typeLabel)
                                if (entry.id != MuteListCodec.NULL_UUID) {
                                    append(" · ")
                                    append(entry.id)
                                }
                            }
                        Column(Modifier.fillMaxWidth()) {
                            SafeListItem(
                                headlineContent = {
                                    Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingContent = {
                                    ThemedButton(
                                        onClick = { host.session.unmuteEntry(entry) },
                                        modifier = Modifier.testTag("blocked_unblock_${entry.id}_${entry.name}"),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) { Text(stringResource(R.string.shell_more_unblock)) }
                                },
                            )
                            if (entry.type != MuteType.BY_NAME && entry.id != MuteListCodec.NULL_UUID) {
                                MuteFlagChipsRow(
                                    flags = entry.flags,
                                    tagPrefix = "blocked_flag_${entry.id}",
                                    onToggleFlag = { flag ->
                                        host.session.muteEntity(
                                            id = entry.id,
                                            name = entry.name,
                                            isObject = entry.type == MuteType.OBJECT,
                                            flags = toggleMutePropertyFlag(entry.flags, flag),
                                            muteType = entry.type,
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddBlockDialog(
            host = host,
            onDismiss = { showAddDialog = false },
            onAdd = { uuid, name, type, flags ->
                when (type) {
                    MuteType.BY_NAME -> host.session.muteByName(name)

                    MuteType.OBJECT -> if (uuid != null) {
                        host.session.muteEntity(
                            id = uuid,
                            name = name,
                            isObject = true,
                            flags = flags,
                            muteType = MuteType.OBJECT,
                        )
                    }

                    else -> if (uuid != null) {
                        host.session.muteEntity(
                            id = uuid,
                            name = name,
                            isObject = false,
                            flags = flags,
                            muteType = type,
                        )
                    }
                }
                showAddDialog = false
            },
        )
    }
}

@Composable
private fun AddBlockDialog(
    host: ViewerHost,
    onDismiss: () -> Unit,
    onAdd: (uuid: UUID?, name: String, type: MuteType, flags: Long) -> Unit,
) {
    val ctx = LocalContext.current
    val nearbyAvatars by host.session.nearby.collectAsState()
    val friends by host.session.friends.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val gridSearch by host.session.gridSearch.collectAsState()

    var selectedType by remember { mutableStateOf(MuteType.AGENT) }
    var query by remember { mutableStateOf("") }
    var uuidInput by remember { mutableStateOf("") }
    var selectedResident by remember { mutableStateOf<ResidentSuggestion?>(null) }
    var selectedObject by remember { mutableStateOf<AreaSearchItem?>(null) }
    var flags by remember { mutableStateOf(MuteFlags.DEFAULT) }
    var nameError by remember { mutableStateOf<String?>(null) }
    var uuidError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedType, query) {
        if (selectedType == MuteType.AGENT) {
            val trimmed = query.trim()
            if (trimmed.length >= 2) {
                delay(250)
                host.session.searchPeople(trimmed)
            }
        }
    }

    val residentSourceLabels = residentSuggestionSourceLabels()
    val residentSuggestions =
        remember(selectedType, query, gridSearch.people, nearbyAvatars, friends, knownNames, host.session.selfId, residentSourceLabels) {
            if (selectedType != MuteType.AGENT) {
                emptyList()
            } else {
                buildResidentSuggestions(
                    query = query,
                    directoryPeople = gridSearch.people,
                    nearbyAvatars = nearbyAvatars,
                    friends = friends,
                    knownNames = knownNames,
                    selfId = host.session.selfId,
                    sourceLabels = residentSourceLabels,
                ).take(8)
            }
        }

    val refPos by rememberQuantizedAgentPosition(host.session.agentPosition)
    val debouncedObjectQuery by rememberDebouncedValue(query, AREA_SEARCH_DEBOUNCE_MS)
    val debouncedKnownNames by rememberDebouncedValue(knownNames, AREA_SEARCH_DEBOUNCE_MS)
    val objectSuggestions by produceState<List<AreaSearchItem>>(
        initialValue = emptyList(),
        keys = arrayOf(selectedType, debouncedObjectQuery, debouncedKnownNames, refPos),
    ) {
        value = if (selectedType != MuteType.OBJECT) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
                AreaSearchEngine.search(
                    scene = host.session.scene,
                    referencePos = refPos,
                    query = AreaSearchQuery(
                        text = debouncedObjectQuery,
                        includeObjects = true,
                        includeAvatars = false,
                    ),
                    nameLookup = { host.session.knownName(it) },
                ).filter { it.fullId != null && it.fullId != MuteListCodec.NULL_UUID }
                    .take(8)
            }
        }
    }

    ThemedDialog(
        title = stringResource(R.string.shell_more_add_to_block_list),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                onClick = {
                    val resolution = resolveBlockTarget(
                        type = selectedType,
                        query = query,
                        uuidInput = uuidInput,
                        selectedResident = selectedResident,
                        selectedObject = selectedObject,
                        knownNames = knownNames,
                        selfId = host.session.selfId,
                    )
                    if (resolution.nameErrorRes != null || resolution.uuidErrorRes != null) {
                        nameError = resolution.nameErrorRes?.let { ctx.getString(it) }
                        uuidError = resolution.uuidErrorRes?.let { ctx.getString(it) }
                    } else {
                        onAdd(
                            resolution.uuid,
                            resolution.name,
                            selectedType,
                            if (selectedType == MuteType.BY_NAME) MuteFlags.DEFAULT else flags,
                        )
                    }
                },
            ) { Text(stringResource(R.string.shell_more_block)) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) {
                Text(stringResource(R.string.shell_login_cancel))
            }
        },
    ) {
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (t in listOf(MuteType.AGENT, MuteType.OBJECT, MuteType.BY_NAME)) {
                ThemedChip(
                    selected = selectedType == t,
                    onClick = {
                        selectedType = t
                        selectedResident = null
                        selectedObject = null
                        nameError = null
                        uuidError = null
                    },
                    label = { Text(stringResource(t.labelRes())) },
                    modifier = Modifier.testTag("block_type_${t.name.lowercase()}"),
                )
            }
        }
        ThemedTextField(
            value = query,
            onValueChange = {
                query = it
                nameError = null
                val trimmed = it.trim()
                if (selectedResident != null && !selectedResident!!.name.contains(trimmed, ignoreCase = true)) {
                    selectedResident = null
                }
                if (selectedObject != null && !selectedObject!!.name.contains(trimmed, ignoreCase = true)) {
                    selectedObject = null
                }
            },
            label = {
                Text(
                    stringResource(
                        when (selectedType) {
                            MuteType.AGENT -> R.string.shell_more_block_search_residents
                            MuteType.OBJECT -> R.string.shell_more_block_search_objects
                            else -> R.string.shell_more_block_exact_name
                        },
                    ),
                )
            },
            leadingIcon = if (selectedType != MuteType.BY_NAME) {
                {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                    )
                }
            } else {
                null
            },
            isError = nameError != null,
            supportingText = nameError?.let { err -> { Text(err) } },
            singleLine = true,
            modifier =
            Modifier
                .fillMaxWidth()
                .linkpointFieldError(nameError)
                .testTag("block_name_input"),
        )
        if (selectedType == MuteType.AGENT) {
            if (residentSuggestions.isEmpty()) {
                Text(
                    text = stringResource(R.string.shell_more_block_no_residents),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        residentSuggestions.forEachIndexed { index, suggestion ->
                            val isSelected = selectedResident?.agentId == suggestion.agentId
                            SafeListItem(
                                headlineContent = {
                                    Text(suggestion.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(suggestion.source, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingContent = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .background(
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .audioClickable(role = Role.Button) {
                                        selectedResident = suggestion
                                        uuidInput = ""
                                        nameError = null
                                        uuidError = null
                                    }
                                    .testTag("block_resident_suggestion_${suggestion.agentId}"),
                            )
                            if (index < residentSuggestions.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        } else if (selectedType == MuteType.OBJECT) {
            if (objectSuggestions.isEmpty()) {
                Text(
                    text = stringResource(R.string.shell_more_block_no_objects),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        objectSuggestions.forEachIndexed { index, obj ->
                            val objId = obj.fullId ?: return@forEachIndexed
                            val isSelected = selectedObject?.fullId == objId
                            val subtitle = buildString {
                                append("${obj.distanceMeters.roundToInt()} m")
                                obj.ownerName?.takeIf { it.isNotBlank() }?.let {
                                    append(" · ")
                                    append(it)
                                }
                            }
                            SafeListItem(
                                headlineContent = {
                                    Text(obj.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingContent = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .background(
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .audioClickable(role = Role.Button) {
                                        selectedObject = obj
                                        uuidInput = ""
                                        nameError = null
                                        uuidError = null
                                    }
                                    .testTag("block_object_suggestion_$objId"),
                            )
                            if (index < objectSuggestions.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        }
        if (selectedType != MuteType.BY_NAME) {
            MuteFlagChipsRow(
                flags = flags,
                tagPrefix = "block_dialog_flag",
                onToggleFlag = { flag -> flags = toggleMutePropertyFlag(flags, flag) },
                modifier = Modifier.fillMaxWidth(),
            )
            ThemedTextField(
                value = uuidInput,
                onValueChange = {
                    uuidInput = it
                    uuidError = null
                    if (it.isNotBlank()) {
                        selectedResident = null
                        selectedObject = null
                    }
                },
                label = { Text(stringResource(R.string.shell_more_block_uuid_optional)) },
                isError = uuidError != null,
                supportingText = uuidError?.let { err -> { Text(err) } },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .linkpointFieldError(uuidError)
                    .testTag("block_uuid_input"),
            )
        }
    }
}
