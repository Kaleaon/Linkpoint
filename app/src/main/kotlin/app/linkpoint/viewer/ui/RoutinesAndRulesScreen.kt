package app.linkpoint.viewer.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.nfc.NfcAdapter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationStepBuilders
import app.linkpoint.core.mcp.AutomationStepKind
import app.linkpoint.core.mcp.AutomationStorageCodec.intArg
import app.linkpoint.core.mcp.AutomationStorageCodec.stringArg
import app.linkpoint.core.mcp.AutomationTriggerType
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineIcon
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.mcp.QuickRoutineStep
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.viewer.AutomationBannerState
import app.linkpoint.viewer.DefaultNfcAvailabilityChecker
import app.linkpoint.viewer.LauncherShortcutPublisher
import app.linkpoint.viewer.NfcAvailabilityChecker
import app.linkpoint.viewer.NfcPairingHelper
import app.linkpoint.viewer.NfcWriteResult
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import java.util.Locale
import java.util.UUID

/** Saved outfit option shown as a quick-pick chip in [RoutineBuilderSheet]. */
data class RoutineOutfitOption(
    val name: String,
    val folderUuid: String? = null,
)

internal fun buildRoutineOutfitOptions(
    inventory: InventoryState,
    myOutfitsId: UUID?,
    locale: Locale = Locale.getDefault(),
): List<RoutineOutfitOption> {
    val nameComparator = LocaleFormatters.stringComparator(locale = locale)
    return myOutfitsId
        ?.let { inventory.children(it) }
        .orEmpty()
        .filter { it.name.isNotBlank() }
        .sortedWith { a, b ->
            val nameA = a.name.trim()
            val nameB = b.name.trim()
            val nameCmp = nameComparator.compare(nameA, nameB)
            if (nameCmp != 0) return@sortedWith nameCmp
            val exactCmp = nameA.compareTo(nameB)
            if (exactCmp != 0) exactCmp else a.id.toString().compareTo(b.id.toString())
        }
        .map { folder ->
            RoutineOutfitOption(
                name = folder.name.trim(),
                folderUuid = folder.id.toString(),
            )
        }
}

/** Landmark or recent teleport destination shown as a quick-pick chip in [RoutineBuilderSheet]. */
data class RoutineLandmarkOption(
    val label: String,
    val destination: String,
)

internal fun buildRoutineLandmarkOptions(
    favoriteLandmarks: List<InventoryItem>,
    allLandmarks: List<InventoryItem>,
    resolvedLandmarks: Map<UUID, ResolvedLandmark>,
    recentTeleportLocations: List<TeleportHistoryEntry>,
    inventory: InventoryState,
): List<RoutineLandmarkOption> {
    val seenDestinations = LinkedHashSet<String>()
    val result = mutableListOf<RoutineLandmarkOption>()

    fun addResolvedLandmark(item: InventoryItem) {
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inventory)
        val resolved = resolvedLandmarks[item.id] ?: resolvedLandmarks[target.id] ?: return
        val regionName = resolved.regionName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val slurl = MapTiles.formatSlurl(
            regionName = regionName,
            localX = resolved.localX.toInt(),
            localY = resolved.localY.toInt(),
            localZ = resolved.localZ.toInt(),
        )
        if (seenDestinations.add(slurl.lowercase())) {
            val label = item.name.trim().ifEmpty { regionName }
            result += RoutineLandmarkOption(label = label, destination = slurl)
        }
    }

    for (item in favoriteLandmarks) addResolvedLandmark(item)
    for (item in allLandmarks) addResolvedLandmark(item)
    for (entry in recentTeleportLocations) {
        val regionName = entry.regionName.trim()
        if (regionName.isEmpty()) continue
        val slurl = MapTiles.formatSlurl(
            regionName = regionName,
            localX = entry.x.toInt(),
            localY = entry.y.toInt(),
            localZ = entry.z.toInt(),
        )
        if (seenDestinations.add(slurl.lowercase())) {
            result += RoutineLandmarkOption(label = entry.displayLabel, destination = slurl)
        }
    }
    return result
}

/**
 * Full-featured **Routines & Rules** management dialog opened from [QuickRoutinesSection] in
 * [QuickPrefsDrawer] and [McpControlCenterScreen].
 */
@Composable
fun RoutinesAndRulesDialog(
    host: ViewerHost,
    onDismiss: () -> Unit,
    initialTab: String = TAB_AUTO_RULES,
) {
    val allRoutines by host.allRoutines.collectAsState()
    val customRoutines by host.customRoutines.collectAsState()
    val rules by host.automationRules.collectAsState()
    val routineStatus by host.quickRoutineStatus.collectAsState()
    val killSwitchEngaged by host.mcpKillSwitchEngaged.collectAsState()
    val bannerState by host.automationBannerState.collectAsState()
    val aoProfile by host.aoProfile.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val favoriteLandmarks by host.session.favoriteLandmarks.collectAsState()
    val allLandmarks by host.session.allLandmarks.collectAsState()
    val resolvedLandmarks by host.session.resolvedLandmarks.collectAsState()
    val recentTeleportLocations by host.recentTeleportLocations.collectAsState()

    val myOutfitsId = host.session.myOutfitsFolderId()
    LaunchedEffect(
        myOutfitsId,
        myOutfitsId != null && myOutfitsId in inv.loaded,
    ) {
        if (myOutfitsId != null && myOutfitsId !in inv.loaded) {
            val _ = fetchOutfitScreenFolders(
                cofId = null,
                myOutfitsId = myOutfitsId,
                loadedFolders = inv.loaded,
                fetchFolders = host.session::fetchInventoryFolders,
            )
        }
    }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val availableOutfits = remember(inv, myOutfitsId, activeLocaleTags, defaultLocale) {
        buildRoutineOutfitOptions(
            inventory = inv,
            myOutfitsId = myOutfitsId,
            locale = defaultLocale,
        )
    }
    val availableLandmarks = remember(
        favoriteLandmarks,
        allLandmarks,
        resolvedLandmarks,
        recentTeleportLocations,
        inv,
    ) {
        buildRoutineLandmarkOptions(
            favoriteLandmarks = favoriteLandmarks,
            allLandmarks = allLandmarks,
            resolvedLandmarks = resolvedLandmarks,
            recentTeleportLocations = recentTeleportLocations,
            inventory = inv,
        )
    }

    ThemedDialog(
        title = stringResource(R.string.automation_studio_title),
        onDismissRequest = onDismiss,
        showCloseButton = true,
        closeTestTag = "routines_rules_close_button",
        scrollableBody = false,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("routines_rules_dialog"),
    ) {
        RoutinesAndRulesContent(
            allRoutines = allRoutines,
            customRoutines = customRoutines,
            rules = rules,
            availableAoSetNames = aoProfile.sets.map { it.name },
            availableOutfits = availableOutfits,
            availableLandmarks = availableLandmarks,
            routineStatus = routineStatus,
            killSwitchEngaged = killSwitchEngaged,
            bannerState = bannerState,
            initialTab = initialTab,
            onBack = onDismiss,
            onRunRoutine = host::startQuickRoutine,
            onStopRoutine = host::stopQuickRoutine,
            onSaveRoutine = host::saveCustomRoutine,
            onDeleteRoutine = host::deleteCustomRoutine,
            onMoveCustomRoutine = host::moveCustomRoutine,
            onSaveRule = host::saveAutomationRule,
            onToggleRule = host::setAutomationRuleEnabled,
            onDeleteRule = host::deleteAutomationRule,
            onUndoBanner = host::undoLastAutomationExecution,
            onDismissBanner = host::dismissAutomationBanner,
            showTopBar = false,
        )
    }
}

/**
 * Core stateful UI for **Routines & Rules** matching the approved mobile studio layout:
 * segmented `Routines` / `Auto Rules` bar, toggleable rule cards, custom routine CRUD & reorder,
 * parameterized step builder sheet, rule editor sheet, and pinned Stop/Undo banner.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutinesAndRulesContent(
    allRoutines: List<QuickRoutine>,
    customRoutines: List<QuickRoutine>,
    rules: List<AutomationRule>,
    availableAoSetNames: List<String>,
    routineStatus: QuickRoutineStatus,
    killSwitchEngaged: Boolean,
    bannerState: AutomationBannerState?,
    onBack: () -> Unit,
    onRunRoutine: (QuickRoutine) -> Unit,
    onStopRoutine: () -> Unit,
    onSaveRoutine: (QuickRoutine) -> Unit,
    onDeleteRoutine: (String) -> Unit,
    onMoveCustomRoutine: (String, Int) -> Unit,
    onSaveRule: (AutomationRule) -> Unit,
    onToggleRule: (String, Boolean) -> Unit,
    onDeleteRule: (String) -> Unit,
    onUndoBanner: () -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier,
    initialTab: String = TAB_AUTO_RULES,
    showTopBar: Boolean = true,
    availableOutfits: List<RoutineOutfitOption> = emptyList(),
    availableLandmarks: List<RoutineLandmarkOption> = emptyList(),
    nfcAvailabilityChecker: NfcAvailabilityChecker = DefaultNfcAvailabilityChecker,
) {
    val cs = MaterialTheme.colorScheme
    val screenContext = LocalContext.current
    val nfcAvailable = remember(screenContext, nfcAvailabilityChecker) {
        nfcAvailabilityChecker.isNfcAvailable(screenContext)
    }
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var editingRoutine by remember { mutableStateOf<QuickRoutine?>(null) }
    var showRoutineBuilder by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<AutomationRule?>(null) }
    var showRuleEditor by remember { mutableStateOf(false) }
    var pendingDeleteRoutine by remember { mutableStateOf<QuickRoutine?>(null) }
    var pendingDeleteRule by remember { mutableStateOf<AutomationRule?>(null) }
    var nfcWriteTargetRoutine by remember { mutableStateOf<QuickRoutine?>(null) }
    var nfcStatusMessage by remember { mutableStateOf<String?>(null) }
    var nfcStatusIsError by remember { mutableStateOf(false) }
    var shortcutNotice by remember { mutableStateOf<String?>(null) }

    val routinesTabLabel = stringResource(R.string.automation_tab_routines)
    val autoRulesTabLabel = stringResource(R.string.automation_tab_auto_rules)
    val tabEntries = remember(routinesTabLabel, autoRulesTabLabel) {
        listOf(
            SubViewEntry(id = TAB_ROUTINES, label = routinesTabLabel),
            SubViewEntry(id = TAB_AUTO_RULES, label = autoRulesTabLabel),
        )
    }
    val running = routineStatus as? QuickRoutineStatus.Running

    ResponsiveScreenContainer(
        modifier = modifier.fillMaxWidth(),
        fillMaxHeight = false,
        contentModifier = Modifier.testTag("routines_rules_screen"),
        contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: embedded container inherits parent sheet padding
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(density.cardPadding),
        ) {
            // Header row (+ New button always visible; back arrow when rendered standalone)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (showTopBar) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ThemedIconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("routines_rules_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.automation_back_cd),
                            )
                        }
                        Text(
                            text = stringResource(R.string.automation_studio_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(
                            if (selectedTab == TAB_ROUTINES) {
                                R.string.automation_routines_subtitle
                            } else {
                                R.string.automation_rules_subtitle
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                ThemedButton(
                    onClick = {
                        if (selectedTab == TAB_ROUTINES) {
                            editingRoutine = null
                            showRoutineBuilder = true
                        } else {
                            editingRule = null
                            showRuleEditor = true
                        }
                    },
                    variant = ThemedButtonVariant.TEXT,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("routines_rules_new_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.automation_new_button),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Two-segment control: Routines | Auto Rules
            ThemedSegmentedSubViewBar(
                entries = tabEntries,
                selectedId = selectedTab,
                onSelect = { selectedTab = it },
                hideOnLcars = false,
                scrollable = false,
                testTagProvider = { "automation_tab_${it.id}" },
                modifier = Modifier.fillMaxWidth(),
            )

            if (killSwitchEngaged) {
                Surface(
                    color = cs.opaqueContainerColors(ContainerTone.ERROR).container,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(stringResource(R.string.quick_routines_kill_switch_notice))
                        .testTag("automation_kill_switch_banner"),
                ) {
                    Text(
                        text = stringResource(R.string.quick_routines_kill_switch_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }

            // Scrollable tab content
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                if (selectedTab == TAB_AUTO_RULES) {
                    if (rules.isEmpty()) {
                        ThemedCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                            ) {
                                Text(
                                    text = stringResource(R.string.automation_rules_empty_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.automation_rules_empty_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        for (rule in rules) {
                            val routine = allRoutines.firstOrNull { it.id == rule.routineId }
                            AutomationRuleCard(
                                rule = rule,
                                routine = routine,
                                enabled = !killSwitchEngaged,
                                onToggle = { next -> onToggleRule(rule.id, next) },
                                onEdit = {
                                    editingRule = rule
                                    showRuleEditor = true
                                },
                                onDelete = { pendingDeleteRule = rule },
                            )
                        }
                    }
                } else {
                    val notice = shortcutNotice ?: nfcStatusMessage
                    if (notice != null) {
                        ThemedInlineStatusBanner(
                            message = notice,
                            tone = if (nfcStatusIsError && shortcutNotice == null) {
                                StatusBadgeTone.ERROR
                            } else {
                                StatusBadgeTone.PRIMARY
                            },
                            liveRegionMode = LiveRegionMode.Polite,
                            modifier = Modifier.testTag("automation_routine_action_notice"),
                        )
                    }
                    // Custom routines first (editable, reorderable, deletable)
                    if (customRoutines.isNotEmpty()) {
                        ThemedSectionTitle(stringResource(R.string.automation_custom_routines_heading))
                        customRoutines.forEachIndexed { idx, routine ->
                            RoutineManageCard(
                                routine = routine,
                                isRunning = running?.routineId == routine.id,
                                canRun = running == null && !killSwitchEngaged,
                                canMoveUp = idx > 0,
                                canMoveDown = idx < customRoutines.lastIndex,
                                nfcAvailable = nfcAvailable,
                                onRun = { onRunRoutine(routine) },
                                onWriteNfcTag = if (nfcAvailable) {
                                    {
                                        shortcutNotice = null
                                        nfcStatusMessage = null
                                        nfcStatusIsError = false
                                        nfcWriteTargetRoutine = routine
                                    }
                                } else {
                                    null
                                },
                                onPinShortcut = {
                                    val pinned = LauncherShortcutPublisher.requestPinRoutineShortcut(screenContext, routine)
                                    val displayName = LocalizedQuickRoutines.localizedName(screenContext, routine)
                                    shortcutNotice = if (pinned) {
                                        screenContext.getString(R.string.automation_pin_shortcut_requested, displayName)
                                    } else {
                                        screenContext.getString(R.string.automation_pin_shortcut_unsupported)
                                    }
                                },
                                onEdit = {
                                    editingRoutine = routine
                                    showRoutineBuilder = true
                                },
                                onMoveUp = { onMoveCustomRoutine(routine.id, -1) },
                                onMoveDown = { onMoveCustomRoutine(routine.id, 1) },
                                onDelete = { pendingDeleteRoutine = routine },
                            )
                        }
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    }

                    // Built-in routines (runnable and duplicatable as custom)
                    val context = LocalContext.current
                    ThemedSectionTitle(stringResource(R.string.automation_builtin_routines_heading))
                    for (routine in allRoutines.filter { it.isBuiltIn }) {
                        RoutineManageCard(
                            routine = routine,
                            isRunning = running?.routineId == routine.id,
                            canRun = running == null && !killSwitchEngaged,
                            canMoveUp = false,
                            canMoveDown = false,
                            nfcAvailable = nfcAvailable,
                            onRun = { onRunRoutine(routine) },
                            onWriteNfcTag = if (nfcAvailable) {
                                {
                                    shortcutNotice = null
                                    nfcStatusMessage = null
                                    nfcStatusIsError = false
                                    nfcWriteTargetRoutine = routine
                                }
                            } else {
                                null
                            },
                            onPinShortcut = {
                                val pinned = LauncherShortcutPublisher.requestPinRoutineShortcut(context, routine)
                                val displayName = LocalizedQuickRoutines.localizedName(context, routine)
                                shortcutNotice = if (pinned) {
                                    context.getString(R.string.automation_pin_shortcut_requested, displayName)
                                } else {
                                    context.getString(R.string.automation_pin_shortcut_unsupported)
                                }
                            },
                            onEdit = {
                                // Duplicate built-in as a new custom routine
                                editingRoutine = routine.copy(
                                    id = "custom_${UUID.randomUUID().toString().take(8)}",
                                    name = context.getString(
                                        R.string.automation_routine_copy_name,
                                        LocalizedQuickRoutines.localizedName(context, routine),
                                    ),
                                    isBuiltIn = false,
                                )
                                showRoutineBuilder = true
                            },
                            onMoveUp = {},
                            onMoveDown = {},
                            onDelete = null,
                        )
                    }
                }
            }

            nfcWriteTargetRoutine?.let { target ->
                RoutineNfcWriteDialog(
                    routine = target,
                    statusMessage = nfcStatusMessage,
                    statusIsError = nfcStatusIsError,
                    onWriteFeedback = { message, isError, dismiss ->
                        nfcStatusMessage = message
                        nfcStatusIsError = isError
                        if (dismiss) nfcWriteTargetRoutine = null
                    },
                    onDismiss = { nfcWriteTargetRoutine = null },
                )
            }

            // Pinned execution / Undo confirmation banner at bottom (matching Stitch mockup)
            if (running != null) {
                val bannerContext = LocalContext.current
                val runningText = stringResource(
                    R.string.quick_routines_running_banner,
                    LocalizedQuickRoutines.localizedName(bannerContext, running.routineId, running.routineName),
                    running.stepIndex,
                    running.totalSteps,
                    LocalizedQuickRoutines.localizedStepLabelByRunningBanner(
                        context = bannerContext,
                        routineId = running.routineId,
                        oneBasedStepIndex = running.stepIndex,
                        fallbackLabel = running.stepLabel,
                    ),
                )
                Surface(
                    color = cs.primaryContainer.copy(alpha = 0.22f),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(runningText)
                        .testTag("routines_studio_running_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = runningText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedButton(
                            onClick = onStopRoutine,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.errorContainer,
                                contentColor = cs.onErrorContainer,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("routines_studio_stop_button"),
                        ) {
                            Text(stringResource(R.string.quick_routines_stop_button))
                        }
                    }
                }
            } else if (bannerState != null) {
                Surface(
                    color = cs.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(bannerState.message)
                        .testTag("routines_studio_undo_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = bannerState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (bannerState.canUndo) {
                            ThemedButton(
                                onClick = onUndoBanner,
                                variant = ThemedButtonVariant.TEXT,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("routines_studio_undo_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.automation_undo_button),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        } else {
                            ThemedButton(
                                onClick = onDismissBanner,
                                variant = ThemedButtonVariant.TEXT,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("routines_studio_dismiss_button"),
                            ) {
                                Text(stringResource(R.string.quick_routines_dismiss_button))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRoutineBuilder) {
        RoutineBuilderSheet(
            initialRoutine = editingRoutine,
            availableAoSetNames = availableAoSetNames,
            availableOutfits = availableOutfits,
            availableLandmarks = availableLandmarks,
            onDismiss = {
                showRoutineBuilder = false
                editingRoutine = null
            },
            onSave = { routine ->
                onSaveRoutine(routine)
                showRoutineBuilder = false
                editingRoutine = null
            },
        )
    }

    if (showRuleEditor) {
        AutomationRuleEditorSheet(
            initialRule = editingRule,
            allRoutines = allRoutines,
            onDismiss = {
                showRuleEditor = false
                editingRule = null
            },
            onSave = { rule ->
                onSaveRule(rule)
                showRuleEditor = false
                editingRule = null
            },
        )
    }

    pendingDeleteRoutine?.let { target ->
        ThemedAlertDialog(
            onDismissRequest = { pendingDeleteRoutine = null },
            title = { Text(stringResource(R.string.automation_delete_routine_title)) },
            text = {
                Text(stringResource(R.string.automation_delete_routine_body, target.name))
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        onDeleteRoutine(target.id)
                        pendingDeleteRoutine = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.errorContainer,
                        contentColor = cs.onErrorContainer,
                    ),
                    modifier = Modifier.testTag("automation_confirm_delete_routine"),
                ) {
                    Text(stringResource(R.string.automation_delete_button))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingDeleteRoutine = null },
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.automation_cancel_button))
                }
            },
        )
    }

    pendingDeleteRule?.let { target ->
        ThemedAlertDialog(
            onDismissRequest = { pendingDeleteRule = null },
            title = { Text(stringResource(R.string.automation_delete_rule_title)) },
            text = {
                Text(stringResource(R.string.automation_delete_rule_body, target.name))
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        onDeleteRule(target.id)
                        pendingDeleteRule = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.errorContainer,
                        contentColor = cs.onErrorContainer,
                    ),
                    modifier = Modifier.testTag("automation_confirm_delete_rule"),
                ) {
                    Text(stringResource(R.string.automation_delete_button))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingDeleteRule = null },
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.automation_cancel_button))
                }
            },
        )
    }
}

@Composable
private fun AutomationRuleCard(
    rule: AutomationRule,
    routine: QuickRoutine?,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val triggerText = formatTriggerDescription(rule)
    val stepsSummary = routine?.let { LocalizedQuickRoutines.localizedStepsSummary(context, it) }
        ?: stringResource(R.string.automation_rule_missing_routine)

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("automation_rule_card_${rule.id}"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = rule.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ThemedSwitch(
                    checked = rule.enabled,
                    onCheckedChange = onToggle,
                    enabled = enabled,
                    modifier = Modifier
                        .testTag("automation_rule_toggle_${rule.id}")
                        .semantics { contentDescription = rule.name },
                )
            }
            Text(
                text = triggerText,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stepsSummary,
                style = MaterialTheme.typography.bodySmall,
                color = cs.secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = onEdit,
                    variant = ThemedButtonVariant.TEXT,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("automation_rule_edit_${rule.id}"),
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.automation_edit_button))
                }
                ThemedButton(
                    onClick = onDelete,
                    variant = ThemedButtonVariant.TEXT,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("automation_rule_delete_${rule.id}"),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.automation_delete_button))
                }
            }
        }
    }
}

@Composable
private fun RoutineManageCard(
    routine: QuickRoutine,
    isRunning: Boolean,
    canRun: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    nfcAvailable: Boolean,
    onRun: () -> Unit,
    onWriteNfcTag: (() -> Unit)?,
    onPinShortcut: (() -> Unit)?,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val stepCountLabel = if (isRunning) {
        pluralStringResource(R.plurals.quick_routines_step_count_running, routine.steps.size, routine.steps.size)
    } else {
        pluralStringResource(R.plurals.quick_routines_step_count, routine.steps.size, routine.steps.size)
    }

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("automation_routine_card_${routine.id}"),
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                Icon(
                    imageVector = routine.icon.toMaterialIcon(),
                    contentDescription = null,
                    tint = if (isRunning) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = routine.localizedName(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$stepCountLabel · ${LocalizedQuickRoutines.localizedStepsSummary(context, routine)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = onRun,
                    enabled = canRun,
                    variant = ThemedButtonVariant.TONAL,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("automation_routine_run_${routine.id}"),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.automation_run_button))
                }
            }

            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 4.dp,
            ) {
                if (nfcAvailable && onWriteNfcTag != null) {
                    ThemedButton(
                        onClick = onWriteNfcTag,
                        variant = ThemedButtonVariant.TEXT,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("automation_routine_nfc_${routine.id}"),
                    ) {
                        Icon(Icons.Filled.Nfc, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.automation_nfc_write_button))
                    }
                }
                if (onPinShortcut != null) {
                    ThemedButton(
                        onClick = onPinShortcut,
                        variant = ThemedButtonVariant.TEXT,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("automation_routine_pin_${routine.id}"),
                    ) {
                        Icon(Icons.Filled.PushPin, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.automation_pin_shortcut_button))
                    }
                }
                if (!routine.isBuiltIn) {
                    ThemedIconButton(
                        onClick = onMoveUp,
                        enabled = canMoveUp,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("automation_routine_up_${routine.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowUpward,
                            contentDescription = stringResource(R.string.automation_move_up_cd),
                        )
                    }
                    ThemedIconButton(
                        onClick = onMoveDown,
                        enabled = canMoveDown,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("automation_routine_down_${routine.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowDownward,
                            contentDescription = stringResource(R.string.automation_move_down_cd),
                        )
                    }
                }
                ThemedButton(
                    onClick = onEdit,
                    variant = ThemedButtonVariant.TEXT,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("automation_routine_edit_${routine.id}"),
                ) {
                    Text(
                        stringResource(
                            if (routine.isBuiltIn) {
                                R.string.automation_duplicate_button
                            } else {
                                R.string.automation_edit_button
                            },
                        ),
                    )
                }
                if (onDelete != null) {
                    ThemedButton(
                        onClick = onDelete,
                        variant = ThemedButtonVariant.TEXT,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("automation_routine_delete_${routine.id}"),
                    ) {
                        Text(stringResource(R.string.automation_delete_button))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutineBuilderSheet(
    initialRoutine: QuickRoutine?,
    availableAoSetNames: List<String>,
    availableOutfits: List<RoutineOutfitOption>,
    availableLandmarks: List<RoutineLandmarkOption>,
    onDismiss: () -> Unit,
    onSave: (QuickRoutine) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var name by remember(initialRoutine) { mutableStateOf(initialRoutine?.name.orEmpty()) }
    var selectedIcon by remember(initialRoutine) {
        mutableStateOf(initialRoutine?.icon ?: QuickRoutineIcon.AUTO_AWESOME)
    }
    var steps by remember(initialRoutine) {
        mutableStateOf(initialRoutine?.steps ?: emptyList())
    }
    var selectedStepKind by remember { mutableStateOf(AutomationStepKind.OUTFIT) }
    var textParam by remember { mutableStateOf("") }
    var selectedOutfitFolderUuid by remember { mutableStateOf<String?>(null) }
    var isHomeTeleportSelected by remember { mutableStateOf(false) }
    var presetParam by remember { mutableStateOf("online") }
    var drawDistanceParam by remember { mutableIntStateOf(96) }
    var editingStepIndex by remember(initialRoutine) { mutableStateOf<Int?>(null) }

    val builderKinds = remember {
        listOf(
            AutomationStepKind.OUTFIT,
            AutomationStepKind.AO_SET,
            AutomationStepKind.EEP_ENVIRONMENT,
            AutomationStepKind.LANDMARK,
            AutomationStepKind.PRESENCE,
            AutomationStepKind.CAMERA,
            AutomationStepKind.WEATHER,
            AutomationStepKind.GRAPHICS,
            AutomationStepKind.STOP_MOVEMENT,
        )
    }

    fun resetComposerInputs(kind: AutomationStepKind = selectedStepKind) {
        textParam = ""
        selectedOutfitFolderUuid = null
        isHomeTeleportSelected = false
        presetParam = when (kind) {
            AutomationStepKind.PRESENCE -> "online"
            AutomationStepKind.CAMERA -> "front"
            AutomationStepKind.WEATHER -> "clear"
            AutomationStepKind.GRAPHICS -> "medium"
            AutomationStepKind.EEP_ENVIRONMENT -> "Midday"
            else -> ""
        }
        drawDistanceParam = 96
    }

    fun loadStepIntoComposer(index: Int, step: QuickRoutineStep) {
        editingStepIndex = index
        selectedOutfitFolderUuid = null
        isHomeTeleportSelected = false
        textParam = ""
        drawDistanceParam = 96
        if (AutomationStepBuilders.isTeleportHomeStep(step)) {
            selectedStepKind = AutomationStepKind.LANDMARK
            isHomeTeleportSelected = true
            return
        }
        val kind = AutomationStepKind.fromToolName(step.toolName)
        when (kind) {
            AutomationStepKind.OUTFIT -> {
                selectedStepKind = AutomationStepKind.OUTFIT
                val folderUuid = step.stringArg("folderUuid").takeIf { it.isNotBlank() }
                val query = step.stringArg("query").ifBlank {
                    folderUuid?.let { id -> availableOutfits.firstOrNull { it.folderUuid == id }?.name }.orEmpty()
                }
                textParam = query
                selectedOutfitFolderUuid = folderUuid
            }

            AutomationStepKind.AO_SET -> {
                selectedStepKind = AutomationStepKind.AO_SET
                textParam = step.stringArg("setName").ifBlank { step.stringArg("setId") }
            }

            AutomationStepKind.EEP_ENVIRONMENT -> {
                selectedStepKind = AutomationStepKind.EEP_ENVIRONMENT
                val mode = step.stringArg("mode")
                presetParam = if (mode.equals("shared", ignoreCase = true) || mode.equals("region", ignoreCase = true)) {
                    "Region"
                } else {
                    step.stringArg("preset").ifBlank { "Midday" }
                }
            }

            AutomationStepKind.LANDMARK -> {
                selectedStepKind = AutomationStepKind.LANDMARK
                textParam = step.stringArg("destination")
            }

            AutomationStepKind.PRESENCE -> {
                selectedStepKind = AutomationStepKind.PRESENCE
                presetParam = step.stringArg("presence").lowercase().ifBlank { "online" }
            }

            AutomationStepKind.CAMERA -> {
                selectedStepKind = AutomationStepKind.CAMERA
                presetParam = step.stringArg("preset").lowercase().ifBlank { "behind" }
            }

            AutomationStepKind.WEATHER -> {
                selectedStepKind = AutomationStepKind.WEATHER
                presetParam = step.stringArg("preset").lowercase().ifBlank { "clear" }
            }

            AutomationStepKind.GRAPHICS -> {
                selectedStepKind = AutomationStepKind.GRAPHICS
                presetParam = step.stringArg("graphicsPreset").lowercase().ifBlank { "medium" }
                drawDistanceParam = step.intArg("drawDistanceMeters") ?: 96
            }

            AutomationStepKind.STOP_MOVEMENT -> {
                selectedStepKind = AutomationStepKind.STOP_MOVEMENT
            }

            else -> {
                selectedStepKind = AutomationStepKind.OUTFIT
                resetComposerInputs(AutomationStepKind.OUTFIT)
            }
        }
    }

    val canCommitStep = when (selectedStepKind) {
        AutomationStepKind.OUTFIT -> textParam.isNotBlank() || !selectedOutfitFolderUuid.isNullOrBlank()
        AutomationStepKind.AO_SET -> textParam.isNotBlank()
        AutomationStepKind.LANDMARK -> isHomeTeleportSelected || textParam.isNotBlank()
        else -> true
    }

    val stepValidationHint: String? = if (canCommitStep) {
        null
    } else {
        when (selectedStepKind) {
            AutomationStepKind.OUTFIT -> stringResource(R.string.automation_hint_pick_or_enter_outfit)
            AutomationStepKind.AO_SET -> stringResource(R.string.automation_hint_pick_or_enter_ao_set)
            AutomationStepKind.LANDMARK -> stringResource(R.string.automation_hint_pick_or_enter_landmark)
            else -> null
        }
    }

    val canSaveRoutine = name.isNotBlank() && steps.isNotEmpty()
    val routineSaveHint: String? = when {
        canSaveRoutine -> null
        name.isBlank() && steps.isEmpty() -> stringResource(R.string.automation_save_hint_routine_name_and_steps)
        name.isBlank() -> stringResource(R.string.automation_save_hint_routine_name)
        else -> stringResource(R.string.automation_save_hint_routine_steps)
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(
            if (initialRoutine == null) {
                R.string.automation_builder_new_title
            } else {
                R.string.automation_builder_edit_title
            },
        ),
        scrollableBody = true,
        modifier = Modifier.testTag("routine_builder_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ThemedTextField(
                value = name,
                onValueChange = { name = it.take(64) },
                label = { Text(stringResource(R.string.automation_routine_name_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("routine_builder_name_input"),
            )

            ThemedSectionTitle(stringResource(R.string.automation_icon_section_title))
            ThemedFlowActionRow {
                for (icon in QuickRoutineIcon.entries) {
                    ThemedChip(
                        selected = selectedIcon == icon,
                        onClick = { selectedIcon = icon },
                        leadingIcon = {
                            Icon(
                                imageVector = icon.toMaterialIcon(),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        label = { Text(iconLabel(icon)) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    )
                }
            }

            ThemedSectionTitle(
                editingStepIndex?.let { idx ->
                    stringResource(R.string.automation_edit_step_section_title, idx + 1)
                } ?: stringResource(R.string.automation_add_step_section_title),
            )
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                for (kind in builderKinds) {
                    ThemedChip(
                        selected = selectedStepKind == kind,
                        onClick = {
                            selectedStepKind = kind
                            resetComposerInputs(kind)
                        },
                        label = { Text(stepKindLabel(kind)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("routine_step_kind_${kind.name.lowercase()}"),
                    )
                }
            }

            // Parameter inputs for selected step kind
            when (selectedStepKind) {
                AutomationStepKind.OUTFIT -> {
                    if (availableOutfits.isNotEmpty()) {
                        ThemedFlowActionRow(
                            horizontalSpacing = 6.dp,
                        ) {
                            for (outfit in availableOutfits) {
                                val isSelected = if (selectedOutfitFolderUuid != null && outfit.folderUuid != null) {
                                    selectedOutfitFolderUuid == outfit.folderUuid
                                } else {
                                    textParam.equals(outfit.name, ignoreCase = true)
                                }
                                ThemedChip(
                                    selected = isSelected,
                                    onClick = {
                                        textParam = outfit.name
                                        selectedOutfitFolderUuid = outfit.folderUuid
                                    },
                                    label = { Text(outfit.name) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("routine_outfit_pick_${outfit.folderUuid ?: outfit.name}"),
                                )
                            }
                        }
                    }
                    ThemedTextField(
                        value = textParam,
                        onValueChange = { next ->
                            val clean = next.take(96)
                            textParam = clean
                            selectedOutfitFolderUuid = availableOutfits
                                .firstOrNull { it.name.equals(clean.trim(), ignoreCase = true) }
                                ?.folderUuid
                        },
                        label = { Text(stringResource(R.string.automation_param_outfit_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("routine_step_param_input"),
                    )
                }

                AutomationStepKind.AO_SET -> {
                    if (availableAoSetNames.isNotEmpty()) {
                        ThemedFlowActionRow(
                            horizontalSpacing = 6.dp,
                        ) {
                            for (setName in availableAoSetNames) {
                                ThemedChip(
                                    selected = textParam.equals(setName, ignoreCase = true),
                                    onClick = { textParam = setName },
                                    label = { Text(setName) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                )
                            }
                        }
                    }
                    ThemedTextField(
                        value = textParam,
                        onValueChange = { textParam = it.take(64) },
                        label = { Text(stringResource(R.string.automation_param_ao_set_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("routine_step_param_input"),
                    )
                }

                AutomationStepKind.EEP_ENVIRONMENT -> {
                    val eepOptions = listOf("Region", "Sunrise", "Midday", "Sunset", "Midnight")
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                    ) {
                        for (opt in eepOptions) {
                            ThemedChip(
                                selected = presetParam.equals(opt, ignoreCase = true),
                                onClick = { presetParam = opt },
                                label = { Text(opt) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                AutomationStepKind.LANDMARK -> {
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                    ) {
                        ThemedChip(
                            selected = isHomeTeleportSelected,
                            onClick = {
                                isHomeTeleportSelected = true
                                textParam = ""
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Home,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            label = { Text(stringResource(R.string.automation_landmark_home_chip)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("routine_landmark_pick_home"),
                        )
                        availableLandmarks.forEachIndexed { idx, landmark ->
                            ThemedChip(
                                selected = !isHomeTeleportSelected &&
                                    textParam.equals(landmark.destination, ignoreCase = true),
                                onClick = {
                                    isHomeTeleportSelected = false
                                    textParam = landmark.destination
                                },
                                label = { Text(landmark.label) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("routine_landmark_pick_$idx"),
                            )
                        }
                    }
                    ThemedTextField(
                        value = textParam,
                        onValueChange = { next ->
                            textParam = next.take(160)
                            if (next.isNotEmpty()) {
                                isHomeTeleportSelected = false
                            }
                        },
                        label = { Text(stringResource(R.string.automation_param_landmark_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("routine_step_param_input"),
                    )
                }

                AutomationStepKind.PRESENCE -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (opt in listOf("online", "away", "busy")) {
                            ThemedChip(
                                selected = presetParam == opt,
                                onClick = { presetParam = opt },
                                label = { Text(opt.replaceFirstChar { it.uppercase() }) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                AutomationStepKind.CAMERA -> {
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                    ) {
                        for (opt in listOf("behind", "shoulder", "front", "overhead", "reset")) {
                            ThemedChip(
                                selected = presetParam == opt,
                                onClick = { presetParam = opt },
                                label = { Text(opt.replaceFirstChar { it.uppercase() }) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                AutomationStepKind.WEATHER -> {
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                    ) {
                        for (opt in listOf("clear", "light_rain", "thunderstorm", "gentle_snow", "misty_fog", "northern_lights")) {
                            ThemedChip(
                                selected = presetParam == opt,
                                onClick = { presetParam = opt },
                                label = { Text(opt.replace('_', ' ').replaceFirstChar { it.uppercase() }) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                AutomationStepKind.GRAPHICS -> {
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                    ) {
                        for (opt in listOf("low", "medium", "high", "ultra")) {
                            ThemedChip(
                                selected = presetParam == opt,
                                onClick = { presetParam = opt },
                                label = { Text(opt.replaceFirstChar { it.uppercase() }) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                    ) {
                        for (dist in listOf(64, 96, 128, 256)) {
                            ThemedChip(
                                selected = drawDistanceParam == dist,
                                onClick = { drawDistanceParam = dist },
                                label = { Text("$dist m") },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                AutomationStepKind.STOP_MOVEMENT,
                AutomationStepKind.AVATAR_POSE,
                AutomationStepKind.CINEMATIC_LOOK,
                -> Unit
            }

            if (stepValidationHint != null) {
                Text(
                    text = stepValidationHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus()
                        .testTag("routine_step_validation_hint"),
                )
            }

            val commitStep: () -> Unit = {
                val builtStep: QuickRoutineStep? = when (selectedStepKind) {
                    AutomationStepKind.OUTFIT -> {
                        val query = textParam.trim()
                        val folderUuid = selectedOutfitFolderUuid?.trim()?.takeIf { it.isNotEmpty() }
                        if (query.isEmpty() && folderUuid == null) {
                            null
                        } else {
                            AutomationStepBuilders.outfitStep(
                                outfitQuery = query,
                                folderUuid = folderUuid,
                            )
                        }
                    }

                    AutomationStepKind.AO_SET -> {
                        val setName = textParam.trim()
                        if (setName.isEmpty()) null else AutomationStepBuilders.aoSetStep(setName)
                    }

                    AutomationStepKind.EEP_ENVIRONMENT -> {
                        val mode = if (presetParam.equals("Region", ignoreCase = true)) "shared" else "preset"
                        AutomationStepBuilders.eepEnvironmentStep(mode = mode, preset = presetParam)
                    }

                    AutomationStepKind.LANDMARK -> {
                        when {
                            isHomeTeleportSelected -> AutomationStepBuilders.teleportHomeStep()
                            textParam.isNotBlank() -> AutomationStepBuilders.landmarkStep(textParam.trim())
                            else -> null
                        }
                    }

                    AutomationStepKind.PRESENCE -> AutomationStepBuilders.presenceStep(presetParam)

                    AutomationStepKind.CAMERA -> AutomationStepBuilders.cameraStep(presetParam)

                    AutomationStepKind.WEATHER -> AutomationStepBuilders.weatherStep(presetParam)

                    AutomationStepKind.GRAPHICS -> AutomationStepBuilders.graphicsStep(
                        graphicsPreset = presetParam,
                        drawDistanceMeters = drawDistanceParam,
                    )

                    AutomationStepKind.STOP_MOVEMENT -> AutomationStepBuilders.stopMovementStep()

                    AutomationStepKind.AVATAR_POSE -> AutomationStepBuilders.stopMovementStep()

                    AutomationStepKind.CINEMATIC_LOOK -> AutomationStepBuilders.stopMovementStep()
                }
                if (builtStep != null) {
                    val editIdx = editingStepIndex
                    steps = if (editIdx != null && editIdx in steps.indices) {
                        steps.toMutableList().also { it[editIdx] = builtStep }
                    } else {
                        steps + builtStep
                    }
                    editingStepIndex = null
                    resetComposerInputs(selectedStepKind)
                }
            }

            if (editingStepIndex != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = {
                            editingStepIndex = null
                            resetComposerInputs(selectedStepKind)
                        },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("routine_builder_cancel_edit_button"),
                    ) {
                        Text(stringResource(R.string.automation_cancel_edit_button))
                    }
                    ThemedButton(
                        onClick = commitStep,
                        enabled = canCommitStep,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("routine_builder_update_step_button"),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.automation_update_step_button))
                    }
                }
            } else {
                ThemedButton(
                    onClick = commitStep,
                    enabled = canCommitStep,
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("routine_builder_add_step_button"),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.automation_add_step_button))
                }
            }

            // Current steps list with edit, reorder, and delete
            if (steps.isNotEmpty()) {
                ThemedSectionTitle(stringResource(R.string.automation_steps_list_title))
                steps.forEachIndexed { idx, step ->
                    val isEditingThis = editingStepIndex == idx
                    ThemedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("routine_step_card_$idx"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "${idx + 1}. ${step.localizedLabel(initialRoutine?.id, idx)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isEditingThis) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isEditingThis) cs.primary else cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            ThemedIconButton(
                                onClick = { loadStepIntoComposer(idx, step) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("routine_step_edit_$idx"),
                            ) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = stringResource(R.string.automation_edit_step_cd),
                                )
                            }
                            ThemedIconButton(
                                onClick = {
                                    if (idx > 0) {
                                        val mutable = steps.toMutableList()
                                        val moved = mutable.removeAt(idx)
                                        mutable.add(idx - 1, moved)
                                        steps = mutable
                                        editingStepIndex = when (editingStepIndex) {
                                            idx -> idx - 1
                                            idx - 1 -> idx
                                            else -> editingStepIndex
                                        }
                                    }
                                },
                                enabled = idx > 0,
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowUpward,
                                    contentDescription = stringResource(R.string.automation_move_up_cd),
                                )
                            }
                            ThemedIconButton(
                                onClick = {
                                    if (idx < steps.lastIndex) {
                                        val mutable = steps.toMutableList()
                                        val moved = mutable.removeAt(idx)
                                        mutable.add(idx + 1, moved)
                                        steps = mutable
                                        editingStepIndex = when (editingStepIndex) {
                                            idx -> idx + 1
                                            idx + 1 -> idx
                                            else -> editingStepIndex
                                        }
                                    }
                                },
                                enabled = idx < steps.lastIndex,
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowDownward,
                                    contentDescription = stringResource(R.string.automation_move_down_cd),
                                )
                            }
                            ThemedIconButton(
                                onClick = {
                                    steps = steps.filterIndexed { i, _ -> i != idx }
                                    val currentEdit = editingStepIndex
                                    if (currentEdit == idx) {
                                        editingStepIndex = null
                                        resetComposerInputs(selectedStepKind)
                                    } else if (currentEdit != null && currentEdit > idx) {
                                        editingStepIndex = currentEdit - 1
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.automation_delete_button),
                                    tint = cs.error,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onDismiss,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.automation_cancel_button))
                }
                ThemedButton(
                    onClick = {
                        val routineId = initialRoutine?.id?.takeIf { !initialRoutine.isBuiltIn }
                            ?: "custom_${UUID.randomUUID().toString().take(8)}"
                        onSave(
                            QuickRoutine(
                                id = routineId,
                                name = name.trim().ifBlank { "Custom Routine" },
                                summary = AutomationStepBuilders.summarizeSteps(steps),
                                icon = selectedIcon,
                                steps = steps,
                                isBuiltIn = false,
                            ),
                        )
                    },
                    enabled = canSaveRoutine,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("routine_builder_save_button"),
                ) {
                    Text(stringResource(R.string.automation_save_button))
                }
            }
            if (routineSaveHint != null) {
                Text(
                    text = routineSaveHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus()
                        .testTag("routine_builder_save_hint"),
                )
            }
        }
    }
}

private val DEBOUNCE_PRESET_SECONDS = listOf(0L, 3L, 5L, 15L, 30L)
private val COOLDOWN_PRESET_SECONDS = listOf(15L, 60L, 300L)
private const val MIN_DEBOUNCE_SEC = (AutomationTriggerType.MIN_DEBOUNCE_MS / 1_000L).toInt()
private const val MAX_DEBOUNCE_SEC = (AutomationTriggerType.MAX_DEBOUNCE_MS / 1_000L).toInt()
private const val MIN_COOLDOWN_SEC = (AutomationTriggerType.MIN_COOLDOWN_MS / 1_000L).toInt()
private const val MAX_COOLDOWN_SEC = (AutomationTriggerType.MAX_COOLDOWN_MS / 1_000L).toInt()

private data class AutomationRuleEditorDefaults(
    val name: String,
    val triggerType: AutomationTriggerType,
    val matchValue: String,
    val selectedRoutineId: String,
    val debounceMs: Long,
    val cooldownMs: Long,
    val enabled: Boolean,
)

private fun resolveAutomationRuleEditorDefaults(
    initialRule: AutomationRule?,
    allRoutines: List<QuickRoutine>,
): AutomationRuleEditorDefaults {
    val triggerType = initialRule?.triggerType ?: AutomationTriggerType.REGION_ENTER
    return AutomationRuleEditorDefaults(
        name = initialRule?.name.orEmpty(),
        triggerType = triggerType,
        matchValue = initialRule?.matchValue.orEmpty(),
        selectedRoutineId = initialRule?.routineId ?: allRoutines.firstOrNull()?.id.orEmpty(),
        debounceMs = (initialRule?.debounceMs ?: triggerType.defaultDebounceMs).coerceIn(
            AutomationTriggerType.MIN_DEBOUNCE_MS,
            AutomationTriggerType.MAX_DEBOUNCE_MS,
        ),
        cooldownMs = (initialRule?.cooldownMs ?: AutomationTriggerType.DEFAULT_COOLDOWN_MS).coerceIn(
            AutomationTriggerType.MIN_COOLDOWN_MS,
            AutomationTriggerType.MAX_COOLDOWN_MS,
        ),
        enabled = initialRule?.enabled ?: true,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutomationRuleEditorSheet(
    initialRule: AutomationRule?,
    allRoutines: List<QuickRoutine>,
    onDismiss: () -> Unit,
    onSave: (AutomationRule) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val defaults = resolveAutomationRuleEditorDefaults(initialRule, allRoutines)
    var name by remember(initialRule) { mutableStateOf(defaults.name) }
    var triggerType by remember(initialRule) { mutableStateOf(defaults.triggerType) }
    var matchValue by remember(initialRule) { mutableStateOf(defaults.matchValue) }
    var selectedRoutineId by remember(initialRule, allRoutines) { mutableStateOf(defaults.selectedRoutineId) }
    var debounceMs by remember(initialRule) { mutableLongStateOf(defaults.debounceMs) }
    var cooldownMs by remember(initialRule) { mutableLongStateOf(defaults.cooldownMs) }
    var showCustomDebounceInput by remember(initialRule) { mutableStateOf(false) }
    var customDebounceText by remember(initialRule) {
        mutableStateOf((debounceMs / 1_000L).toString())
    }
    var showCustomCooldownInput by remember(initialRule) { mutableStateOf(false) }
    var customCooldownText by remember(initialRule) {
        mutableStateOf((cooldownMs / 1_000L).toString())
    }
    var enabled by remember(initialRule) { mutableStateOf(defaults.enabled) }

    val debounceSec = (debounceMs / 1_000L).toInt()
    val isCustomDebounce = debounceSec.toLong() !in DEBOUNCE_PRESET_SECONDS
    val customDebounceParsed = customDebounceText.toIntOrNull()
    val customDebounceInvalid = showCustomDebounceInput &&
        (customDebounceParsed == null || customDebounceParsed !in MIN_DEBOUNCE_SEC..MAX_DEBOUNCE_SEC)

    val cooldownSec = (cooldownMs / 1_000L).toInt()
    val isCustomCooldown = cooldownSec.toLong() !in COOLDOWN_PRESET_SECONDS
    val customCooldownParsed = customCooldownText.toIntOrNull()
    val customCooldownInvalid = showCustomCooldownInput &&
        (customCooldownParsed == null || customCooldownParsed !in MIN_COOLDOWN_SEC..MAX_COOLDOWN_SEC)

    val selectedRoutine = allRoutines.firstOrNull { it.id == selectedRoutineId }
    val blockedByLoopGuard = selectedRoutine != null &&
        triggerType.blocksTeleportSteps &&
        AutomationStepBuilders.containsTeleportStep(selectedRoutine)

    val canSaveRule = name.isNotBlank() &&
        selectedRoutine != null &&
        !blockedByLoopGuard &&
        !customDebounceInvalid &&
        !customCooldownInvalid

    val ruleSaveHint: String? = when {
        canSaveRule -> null
        name.isBlank() && selectedRoutine == null -> stringResource(R.string.automation_save_hint_rule_name_and_routine)
        name.isBlank() -> stringResource(R.string.automation_save_hint_rule_name)
        selectedRoutine == null -> stringResource(R.string.automation_save_hint_rule_routine)
        blockedByLoopGuard -> stringResource(R.string.automation_save_hint_rule_loop_guard)
        else -> stringResource(R.string.automation_save_hint_rule_custom_timing)
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(
            if (initialRule == null) {
                R.string.automation_rule_editor_new_title
            } else {
                R.string.automation_rule_editor_edit_title
            },
        ),
        scrollableBody = true,
        modifier = Modifier.testTag("rule_editor_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ThemedTextField(
                value = name,
                onValueChange = { name = it.take(64) },
                label = { Text(stringResource(R.string.automation_rule_name_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rule_editor_name_input"),
            )

            ThemedSectionTitle(stringResource(R.string.automation_trigger_section_title))
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                for (type in AutomationTriggerType.entries) {
                    ThemedChip(
                        selected = triggerType == type,
                        onClick = {
                            triggerType = type
                            debounceMs = type.defaultDebounceMs
                            showCustomDebounceInput = false
                            customDebounceText = (type.defaultDebounceMs / 1_000L).toString()
                        },
                        label = { Text(triggerTypeLabel(type)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("rule_trigger_${type.name.lowercase()}"),
                    )
                }
            }

            if (triggerType.requiresLocationMatch ||
                triggerType == AutomationTriggerType.BLUETOOTH_AUDIO_CONNECTED ||
                triggerType == AutomationTriggerType.BLUETOOTH_AUDIO_DISCONNECTED
            ) {
                ThemedTextField(
                    value = matchValue,
                    onValueChange = { matchValue = it.take(96) },
                    label = {
                        Text(
                            stringResource(
                                when (triggerType) {
                                    AutomationTriggerType.REGION_ENTER -> R.string.automation_match_region_label
                                    AutomationTriggerType.PARCEL_ENTER -> R.string.automation_match_parcel_label
                                    else -> R.string.automation_match_bt_device_label
                                },
                            ),
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rule_editor_match_input"),
                )
            }

            ThemedSectionTitle(stringResource(R.string.automation_target_routine_section_title))
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                for (routine in allRoutines) {
                    ThemedChip(
                        selected = selectedRoutineId == routine.id,
                        onClick = { selectedRoutineId = routine.id },
                        label = { Text(routine.localizedName()) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("rule_routine_pick_${routine.id}"),
                    )
                }
            }

            if (blockedByLoopGuard) {
                ThemedInlineStatusBanner(
                    message = stringResource(R.string.automation_teleport_loop_guard_warning),
                    tone = StatusBadgeTone.ERROR,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("rule_teleport_loop_warning"),
                )
            }

            ThemedSectionTitle(stringResource(R.string.automation_debounce_section_title))
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                for (sec in DEBOUNCE_PRESET_SECONDS) {
                    val ms = sec * 1_000L
                    ThemedChip(
                        selected = !showCustomDebounceInput && debounceMs == ms,
                        onClick = {
                            debounceMs = ms
                            showCustomDebounceInput = false
                            customDebounceText = sec.toString()
                        },
                        label = { Text(stringResource(R.string.automation_seconds_short, sec.toInt())) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    )
                }
                ThemedChip(
                    selected = isCustomDebounce || showCustomDebounceInput,
                    onClick = {
                        if (!showCustomDebounceInput) {
                            customDebounceText = debounceSec.toString()
                        }
                        showCustomDebounceInput = !showCustomDebounceInput
                    },
                    label = {
                        Text(
                            if (isCustomDebounce) {
                                stringResource(R.string.automation_custom_seconds_chip, debounceSec)
                            } else {
                                stringResource(R.string.automation_custom_chip)
                            },
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("rule_debounce_custom_chip"),
                )
            }
            if (showCustomDebounceInput) {
                ThemedTextField(
                    value = customDebounceText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(4)
                        customDebounceText = digits
                        val parsed = digits.toIntOrNull()
                        if (parsed != null && parsed in MIN_DEBOUNCE_SEC..MAX_DEBOUNCE_SEC) {
                            debounceMs = parsed * 1_000L
                        }
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.automation_custom_debounce_label,
                                MIN_DEBOUNCE_SEC,
                                MAX_DEBOUNCE_SEC,
                            ),
                        )
                    },
                    isError = customDebounceInvalid,
                    errorMessage = if (customDebounceInvalid) {
                        stringResource(
                            R.string.automation_custom_range_error,
                            MIN_DEBOUNCE_SEC,
                            MAX_DEBOUNCE_SEC,
                        )
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rule_debounce_custom_input"),
                )
            }

            ThemedSectionTitle(stringResource(R.string.automation_cooldown_section_title))
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                for (sec in COOLDOWN_PRESET_SECONDS) {
                    val ms = sec * 1_000L
                    ThemedChip(
                        selected = !showCustomCooldownInput && cooldownMs == ms,
                        onClick = {
                            cooldownMs = ms
                            showCustomCooldownInput = false
                            customCooldownText = sec.toString()
                        },
                        label = { Text(stringResource(R.string.automation_seconds_short, sec.toInt())) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    )
                }
                ThemedChip(
                    selected = isCustomCooldown || showCustomCooldownInput,
                    onClick = {
                        if (!showCustomCooldownInput) {
                            customCooldownText = cooldownSec.toString()
                        }
                        showCustomCooldownInput = !showCustomCooldownInput
                    },
                    label = {
                        Text(
                            if (isCustomCooldown) {
                                stringResource(R.string.automation_custom_seconds_chip, cooldownSec)
                            } else {
                                stringResource(R.string.automation_custom_chip)
                            },
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("rule_cooldown_custom_chip"),
                )
            }
            if (showCustomCooldownInput) {
                ThemedTextField(
                    value = customCooldownText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(4)
                        customCooldownText = digits
                        val parsed = digits.toIntOrNull()
                        if (parsed != null && parsed in MIN_COOLDOWN_SEC..MAX_COOLDOWN_SEC) {
                            cooldownMs = parsed * 1_000L
                        }
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.automation_custom_cooldown_label,
                                MIN_COOLDOWN_SEC,
                                MAX_COOLDOWN_SEC,
                            ),
                        )
                    },
                    isError = customCooldownInvalid,
                    errorMessage = if (customCooldownInvalid) {
                        stringResource(
                            R.string.automation_custom_range_error,
                            MIN_COOLDOWN_SEC,
                            MAX_COOLDOWN_SEC,
                        )
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rule_cooldown_custom_input"),
                )
            }

            val enabledLabel = stringResource(R.string.automation_rule_enabled_label)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = enabledLabel,
                    style = MaterialTheme.typography.bodyMedium,
                )
                ThemedSwitch(
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                    modifier = Modifier.semantics { contentDescription = enabledLabel },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onDismiss,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.automation_cancel_button))
                }
                val defaultAutoRuleName = stringResource(R.string.settings_automation_default_rule_name)
                ThemedButton(
                    onClick = {
                        val ruleId = initialRule?.id ?: "rule_${UUID.randomUUID().toString().take(8)}"
                        onSave(
                            AutomationRule(
                                id = ruleId,
                                name = name.trim().ifBlank { selectedRoutine?.name ?: defaultAutoRuleName },
                                routineId = selectedRoutineId,
                                triggerType = triggerType,
                                matchValue = if (triggerType.requiresLocationMatch) matchValue.trim() else "",
                                enabled = enabled,
                                debounceMs = debounceMs,
                                cooldownMs = cooldownMs,
                            ),
                        )
                    },
                    enabled = canSaveRule,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("rule_editor_save_button"),
                ) {
                    Text(stringResource(R.string.automation_save_button))
                }
            }
            if (ruleSaveHint != null) {
                Text(
                    text = ruleSaveHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus()
                        .testTag("rule_editor_save_hint"),
                )
            }
        }
    }
}

@Composable
private fun formatTriggerDescription(rule: AutomationRule): String = when (rule.triggerType) {
    AutomationTriggerType.REGION_ENTER -> {
        if (rule.matchValue.isNotBlank()) {
            stringResource(R.string.automation_trigger_desc_region, rule.matchValue)
        } else {
            stringResource(R.string.automation_trigger_desc_any_region)
        }
    }

    AutomationTriggerType.PARCEL_ENTER -> {
        if (rule.matchValue.isNotBlank()) {
            stringResource(R.string.automation_trigger_desc_parcel, rule.matchValue)
        } else {
            stringResource(R.string.automation_trigger_desc_any_parcel)
        }
    }

    AutomationTriggerType.BATTERY_SAVER -> stringResource(R.string.automation_trigger_desc_battery)

    AutomationTriggerType.THERMAL_THROTTLE -> stringResource(R.string.automation_trigger_desc_thermal)

    AutomationTriggerType.BATTERY_OR_THERMAL -> stringResource(R.string.automation_trigger_desc_battery_or_thermal)

    AutomationTriggerType.APP_BACKGROUND -> stringResource(
        R.string.automation_trigger_desc_background,
        (rule.debounceMs / 1_000L).toInt(),
    )

    AutomationTriggerType.BLUETOOTH_AUDIO_CONNECTED -> {
        if (rule.matchValue.isNotBlank()) {
            stringResource(R.string.automation_trigger_desc_bt_connected_device, rule.matchValue)
        } else {
            stringResource(R.string.automation_trigger_desc_bt_connected)
        }
    }

    AutomationTriggerType.BLUETOOTH_AUDIO_DISCONNECTED -> {
        if (rule.matchValue.isNotBlank()) {
            stringResource(R.string.automation_trigger_desc_bt_disconnected_device, rule.matchValue)
        } else {
            stringResource(R.string.automation_trigger_desc_bt_disconnected)
        }
    }

    AutomationTriggerType.NETWORK_WIFI -> stringResource(R.string.automation_trigger_desc_network_wifi)

    AutomationTriggerType.NETWORK_CELLULAR -> stringResource(R.string.automation_trigger_desc_network_cellular)
}

@Composable
private fun triggerTypeLabel(type: AutomationTriggerType): String = when (type) {
    AutomationTriggerType.REGION_ENTER -> stringResource(R.string.automation_trigger_region)
    AutomationTriggerType.PARCEL_ENTER -> stringResource(R.string.automation_trigger_parcel)
    AutomationTriggerType.BATTERY_SAVER -> stringResource(R.string.automation_trigger_battery)
    AutomationTriggerType.THERMAL_THROTTLE -> stringResource(R.string.automation_trigger_thermal)
    AutomationTriggerType.BATTERY_OR_THERMAL -> stringResource(R.string.automation_trigger_battery_thermal)
    AutomationTriggerType.APP_BACKGROUND -> stringResource(R.string.automation_trigger_background)
    AutomationTriggerType.BLUETOOTH_AUDIO_CONNECTED -> stringResource(R.string.automation_trigger_bt_connected)
    AutomationTriggerType.BLUETOOTH_AUDIO_DISCONNECTED -> stringResource(R.string.automation_trigger_bt_disconnected)
    AutomationTriggerType.NETWORK_WIFI -> stringResource(R.string.automation_trigger_network_wifi)
    AutomationTriggerType.NETWORK_CELLULAR -> stringResource(R.string.automation_trigger_network_cellular)
}

private tailrec fun Context.findActivityForRoutineNfc(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityForRoutineNfc()
    else -> null
}

@Composable
private fun RoutineNfcWriteDialog(
    routine: QuickRoutine,
    statusMessage: String?,
    statusIsError: Boolean,
    onWriteFeedback: (message: String, isError: Boolean, dismiss: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val targetUri = remember(routine.id) { PairingPayloadCodec.encodeRoutineTrigger(routine.id).orEmpty() }

    DisposableEffect(routine.id, targetUri, context) {
        val activity = context.findActivityForRoutineNfc()
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull()
        if (activity != null && adapter != null && targetUri.isNotEmpty()) {
            val _ = runCatching {
                adapter.enableReaderMode(
                    activity,
                    { tag ->
                        val result = NfcPairingHelper.writeUriToTag(tag, targetUri)
                        activity.runOnUiThread {
                            when (result) {
                                NfcWriteResult.Success -> onWriteFeedback(
                                    context.getString(R.string.qr_nfc_write_success),
                                    false,
                                    true,
                                )

                                NfcWriteResult.InvalidPayload -> onWriteFeedback(
                                    context.getString(R.string.qr_nfc_error_invalid_payload),
                                    true,
                                    false,
                                )

                                NfcWriteResult.TagNotWritable -> onWriteFeedback(
                                    context.getString(R.string.qr_nfc_error_not_writable),
                                    true,
                                    false,
                                )

                                is NfcWriteResult.TagTooSmall -> onWriteFeedback(
                                    context.resources.getQuantityString(
                                        R.plurals.qr_nfc_error_too_small,
                                        result.requiredBytes,
                                        result.requiredBytes,
                                        result.maxBytes,
                                    ),
                                    true,
                                    false,
                                )

                                is NfcWriteResult.IoError -> onWriteFeedback(
                                    context.getString(R.string.qr_nfc_error_failed, result.message),
                                    true,
                                    false,
                                )
                            }
                        }
                    },
                    NfcPairingHelper.READER_MODE_FLAGS,
                    null,
                )
            }
        }
        onDispose {
            if (activity != null && adapter != null) {
                val _ = runCatching { adapter.disableReaderMode(activity) }
            }
        }
    }

    ThemedAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.automation_nfc_write_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(
                        R.string.automation_nfc_write_dialog_summary,
                        routine.localizedName(),
                        targetUri,
                    ),
                )
                Text(
                    text = stringResource(R.string.qr_nfc_waiting_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.primary,
                )
                statusMessage?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusIsError) cs.error else cs.primary,
                    )
                }
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.automation_cancel_button))
            }
        },
    )
}

@Composable
private fun stepKindLabel(kind: AutomationStepKind): String = when (kind) {
    AutomationStepKind.OUTFIT -> stringResource(R.string.automation_step_outfit)
    AutomationStepKind.AO_SET -> stringResource(R.string.automation_step_ao_set)
    AutomationStepKind.EEP_ENVIRONMENT -> stringResource(R.string.automation_step_eep)
    AutomationStepKind.LANDMARK -> stringResource(R.string.automation_step_landmark)
    AutomationStepKind.PRESENCE -> stringResource(R.string.automation_step_presence)
    AutomationStepKind.CAMERA -> stringResource(R.string.automation_step_camera)
    AutomationStepKind.WEATHER -> stringResource(R.string.automation_step_weather)
    AutomationStepKind.GRAPHICS -> stringResource(R.string.automation_step_graphics)
    AutomationStepKind.STOP_MOVEMENT -> stringResource(R.string.automation_step_stop_movement)
    AutomationStepKind.AVATAR_POSE -> stringResource(R.string.automation_step_pose)
    AutomationStepKind.CINEMATIC_LOOK -> stringResource(R.string.automation_step_look)
}

@Composable
private fun iconLabel(icon: QuickRoutineIcon): String = when (icon) {
    QuickRoutineIcon.PHOTO_CAMERA -> stringResource(R.string.automation_step_camera)
    QuickRoutineIcon.MUSIC_NOTE -> stringResource(R.string.automation_icon_club)
    QuickRoutineIcon.BATTERY_SAVER -> stringResource(R.string.automation_trigger_battery)
    QuickRoutineIcon.DARK_MODE -> stringResource(R.string.automation_icon_stealth)
    QuickRoutineIcon.SHIELD -> stringResource(R.string.automation_icon_safety)
    QuickRoutineIcon.CHECKROOM -> stringResource(R.string.automation_step_outfit)
    QuickRoutineIcon.ACCESSIBILITY -> stringResource(R.string.automation_step_ao_set)
    QuickRoutineIcon.WB_SUNNY -> stringResource(R.string.automation_step_eep)
    QuickRoutineIcon.PLACE -> stringResource(R.string.automation_step_landmark)
    QuickRoutineIcon.TUNE -> stringResource(R.string.automation_step_graphics)
    QuickRoutineIcon.AUTO_AWESOME -> stringResource(R.string.automation_icon_custom)
}

const val TAB_ROUTINES = "routines"
const val TAB_AUTO_RULES = "auto_rules"
