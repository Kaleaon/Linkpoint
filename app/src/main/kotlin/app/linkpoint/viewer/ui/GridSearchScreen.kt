package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AvatarClassifiedDetail
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.EventDirectoryInfo
import app.linkpoint.core.model.GridSearchCategories
import app.linkpoint.core.model.GridSearchDirectory
import app.linkpoint.core.model.GridSearchFilter
import app.linkpoint.core.model.GridSearchLandType
import app.linkpoint.core.model.GridSearchPlaceCategory
import app.linkpoint.core.model.GridSearchSortOrder
import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.MaturityRating
import app.linkpoint.core.model.ParcelDirectoryInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.calendar.EventCalendarIntents
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointAsyncStateContainer
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.resolveGridSearchLoadState
import app.linkpoint.viewer.ui.components.themedEnabledState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

@StringRes
private fun GridSearchTab.localizedLabelRes(): Int = when (this) {
    GridSearchTab.PLACES -> R.string.commerce_grid_search_section_places
    GridSearchTab.LAND_SALES -> R.string.commerce_grid_search_section_land_sales
    GridSearchTab.EVENTS -> R.string.commerce_grid_search_section_events
    GridSearchTab.GROUPS -> R.string.commerce_grid_search_section_groups
    GridSearchTab.PEOPLE -> R.string.commerce_grid_search_section_people
    GridSearchTab.CLASSIFIEDS -> R.string.commerce_grid_search_section_classifieds
}

/**
 * Theme-matched Second Life / OpenSim Grid Directory Search (Places, Land Sales, Events, Groups, People, Classifieds).
 */
private class GridSearchScreenState(
    val host: ViewerHost,
    val ctx: android.content.Context,
    val scope: kotlinx.coroutines.CoroutineScope,
    queryState: MutableState<String>,
    filtersExpandedState: MutableState<Boolean>,
    includeGeneralState: MutableState<Boolean>,
    includeModerateState: MutableState<Boolean>,
    includeAdultState: MutableState<Boolean>,
    placeCategoryState: MutableIntState,
    eventCategoryState: MutableIntState,
    classifiedCategoryState: MutableIntState,
    landTypeState: MutableState<GridSearchLandType>,
    maxPriceTextState: MutableState<String>,
    minAreaTextState: MutableState<String>,
    sortOrderState: MutableState<GridSearchSortOrder>,
    regionFilterState: MutableState<String>,
    regionDraftState: MutableState<String>,
    initialTab: GridSearchTab,
) {
    var tab by mutableStateOf(initialTab)
    var moderateAllowed by mutableStateOf(true)
    var adultAllowed by mutableStateOf(true)
    var disconnectedMsg by mutableStateOf("")
    var searchFailedMsg by mutableStateOf("")
    var currentFilter by mutableStateOf(GridSearchFilter())

    var query by queryState
    var lastRequestedTab by mutableStateOf(initialTab)
    var filtersExpanded by filtersExpandedState
    var includeGeneral by includeGeneralState
    var includeModerate by includeModerateState
    var includeAdult by includeAdultState
    var placeCategory by placeCategoryState
    var eventCategory by eventCategoryState
    var classifiedCategory by classifiedCategoryState
    var landType by landTypeState
    var maxPriceText by maxPriceTextState
    var minAreaText by minAreaTextState
    var sortOrder by sortOrderState
    var regionFilter by regionFilterState
    var categoryMenuOpen by mutableStateOf(false)
    var regionDialogOpen by mutableStateOf(false)
    var regionDraft by regionDraftState
    var profileTarget by mutableStateOf<Pair<UUID, String>?>(null)
    var eventReminderDraft by mutableStateOf<CalendarEventDraft?>(null)
    var selectedPlace by mutableStateOf<ParcelDirectoryInfo?>(null)
    var selectedEvent by mutableStateOf<Pair<EventDirectoryInfo, UUID>?>(null)
    var selectedGroup by mutableStateOf<GroupProfile?>(null)
    var confirmJoinFeeGroupId by mutableStateOf<UUID?>(null)
    var joiningGroup by mutableStateOf(false)
    var selectedClassified by mutableStateOf<AvatarClassifiedDetail?>(null)
    var inspectingItemId by mutableStateOf<String?>(null)
    var teleportingItemId by mutableStateOf<String?>(null)
    var statusMessage by mutableStateOf<String?>(null)
    var statusIsError by mutableStateOf(true)
    var showExactAlarmSettingsAction by mutableStateOf(false)

    fun teleportToParcelFromRow(itemKey: String, parcelId: UUID) {
        if (teleportingItemId != null) return
        scope.launch {
            teleportingItemId = itemKey
            statusMessage = null
            statusIsError = true
            try {
                val _ = runConnectedSessionAction(
                    session = host.session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { statusMessage = it },
                ) {
                    val _ = host.session.teleportToParcel(parcelId)
                }
            } finally {
                if (teleportingItemId == itemKey) teleportingItemId = null
            }
        }
    }

    fun submitSearch(
        targetTab: GridSearchTab = tab,
        targetQueryStart: Int = 0,
        general: Boolean = includeGeneral,
        moderate: Boolean = includeModerate,
        adult: Boolean = includeAdult,
        placesCat: Int = placeCategory,
        eventsCat: Int = eventCategory,
        classifiedsCat: Int = classifiedCategory,
        targetLandType: GridSearchLandType = landType,
        targetMaxPrice: Int? = maxPriceText.toIntOrNull(),
        targetMinArea: Int? = minAreaText.toIntOrNull(),
        targetSortOrder: GridSearchSortOrder = sortOrder,
        region: String = regionFilter,
    ) {
        statusMessage = null
        statusIsError = true
        val effectiveFilter = currentFilter.copy(
            includeGeneral = general,
            includeModerate = moderate && moderateAllowed,
            includeAdult = adult && adultAllowed,
            placeCategory = placesCat,
            eventCategory = eventsCat,
            classifiedCategory = classifiedsCat,
            landType = targetLandType,
            maxPrice = targetMaxPrice,
            minArea = targetMinArea,
            sortOrder = targetSortOrder,
            queryStart = targetQueryStart,
        ).normalized()
        val _ = runConnectedSessionAction(
            session = host.session,
            disconnectedMessage = disconnectedMsg,
            onDisconnected = { statusMessage = it },
        ) {
            try {
                host.session.searchDirectory(
                    tab = targetTab,
                    query = query,
                    filter = effectiveFilter,
                    queryStart = targetQueryStart,
                    regionFilter = region,
                )
            } catch (err: IllegalStateException) {
                throw err
            } catch (err: Exception) {
                statusMessage = err.toUserFacingError(ctx, fallbackMessage = searchFailedMsg)
            }
        }
    }

    fun updateMaturity(general: Boolean, moderate: Boolean, adult: Boolean): GridSearchFilter {
        val normalized = currentFilter.withMaturity(
            general = general,
            moderate = moderate && moderateAllowed,
            adult = adult && adultAllowed,
        )
        includeGeneral = normalized.includeGeneral
        includeModerate = normalized.includeModerate
        includeAdult = normalized.includeAdult
        return normalized
    }

    fun clearSearch() {
        query = ""
        statusMessage = null
        host.session.clearGridSearch()
    }
}

@Composable
fun GridSearchScreen(host: ViewerHost) {
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val accountMaturity by host.session.accountMaturity.collectAsState()
    val activeMaturityLimit = accountMaturity.current
    val moderateAllowed = activeMaturityLimit?.allows(MaturityRating.MODERATE) ?: true
    val adultAllowed = activeMaturityLimit?.allows(MaturityRating.ADULT) ?: true
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val searchState by host.session.gridSearch.collectAsState()
    val myGroups by host.session.groups.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_SEARCH] ?: "places"
    val tab = when (activeSubView) {
        "land_sales" -> GridSearchTab.LAND_SALES
        "events" -> GridSearchTab.EVENTS
        "groups" -> GridSearchTab.GROUPS
        "people" -> GridSearchTab.PEOPLE
        "classifieds" -> GridSearchTab.CLASSIFIEDS
        else -> GridSearchTab.PLACES
    }
    val queryState = rememberSaveable { mutableStateOf(searchState.query) }
    val filtersExpandedState = rememberSaveable { mutableStateOf(false) }
    val includeGeneralState = rememberSaveable { mutableStateOf(searchState.filter.includeGeneral) }
    val includeModerateState = rememberSaveable { mutableStateOf(searchState.filter.includeModerate) }
    val includeAdultState = rememberSaveable { mutableStateOf(searchState.filter.includeAdult) }
    val placeCategoryState = rememberSaveable { mutableIntStateOf(searchState.filter.placeCategory) }
    val eventCategoryState = rememberSaveable { mutableIntStateOf(searchState.filter.eventCategory) }
    val classifiedCategoryState = rememberSaveable { mutableIntStateOf(searchState.filter.classifiedCategory) }
    val landTypeState = rememberSaveable { mutableStateOf(searchState.filter.landType) }
    val maxPriceTextState = rememberSaveable { mutableStateOf(searchState.filter.maxPrice?.toString().orEmpty()) }
    val minAreaTextState = rememberSaveable { mutableStateOf(searchState.filter.minArea?.toString().orEmpty()) }
    val sortOrderState = rememberSaveable { mutableStateOf(searchState.filter.sortOrder) }
    val regionFilterState = rememberSaveable { mutableStateOf(searchState.regionFilter) }
    val regionDraftState = rememberSaveable { mutableStateOf(searchState.regionFilter) }
    val ctx = LocalContext.current
    val activeGridScope by host.activeGridCacheKey.collectAsState()
    val savedReminders by remember(ctx, activeGridScope) {
        EventReminderStore.observe(ctx, gridScope = activeGridScope)
    }.collectAsState()
    val scope = rememberCoroutineScope()
    val timedOutMsg = stringResource(R.string.grid_search_timed_out)
    val searchFailedMsg = stringResource(R.string.grid_search_failed)
    val teleportLabel = stringResource(R.string.commerce_grid_search_teleport)
    val localizedTabLabel = stringResource(tab.localizedLabelRes())
    val searchingTabLabel = stringResource(R.string.commerce_grid_search_searching, localizedTabLabel)
    val inspectLabel = stringResource(R.string.commerce_grid_search_action_inspect)
    val profileLabel = stringResource(R.string.commerce_grid_search_action_profile)
    val detailsLabel = stringResource(R.string.commerce_grid_search_action_details)
    val forSaleLabel = stringResource(R.string.commerce_grid_search_badge_for_sale)
    val auctionLabel = stringResource(R.string.commerce_grid_search_badge_auction)
    val mainlandLabel = stringResource(R.string.commerce_grid_search_land_type_mainland)
    val estateLabel = stringResource(R.string.commerce_grid_search_land_type_estate)
    val parcelFallbackLabel = stringResource(R.string.commerce_grid_search_fallback_parcel)
    val onlineStatusLabel = stringResource(R.string.presence_status_online)
    val offlineHiddenStatusLabel = stringResource(R.string.commerce_grid_search_status_offline_hidden)
    val memberBadgeLabel = stringResource(R.string.commerce_grid_search_badge_member)

    val state = remember(host, ctx, scope) {
        GridSearchScreenState(
            host = host,
            ctx = ctx,
            scope = scope,
            queryState = queryState,
            filtersExpandedState = filtersExpandedState,
            includeGeneralState = includeGeneralState,
            includeModerateState = includeModerateState,
            includeAdultState = includeAdultState,
            placeCategoryState = placeCategoryState,
            eventCategoryState = eventCategoryState,
            classifiedCategoryState = classifiedCategoryState,
            landTypeState = landTypeState,
            maxPriceTextState = maxPriceTextState,
            minAreaTextState = minAreaTextState,
            sortOrderState = sortOrderState,
            regionFilterState = regionFilterState,
            regionDraftState = regionDraftState,
            initialTab = tab,
        )
    }
    state.tab = tab
    state.moderateAllowed = moderateAllowed
    state.adultAllowed = adultAllowed
    state.disconnectedMsg = disconnectedMsg
    state.searchFailedMsg = searchFailedMsg

    with(state) {
        val computedFilter = remember(
            includeGeneral,
            includeModerate,
            includeAdult,
            moderateAllowed,
            adultAllowed,
            placeCategory,
            eventCategory,
            classifiedCategory,
            landType,
            maxPriceText,
            minAreaText,
            sortOrder,
        ) {
            GridSearchFilter(
                includeGeneral = includeGeneral,
                includeModerate = includeModerate && moderateAllowed,
                includeAdult = includeAdult && adultAllowed,
                placeCategory = placeCategory,
                eventCategory = eventCategory,
                classifiedCategory = classifiedCategory,
                landType = landType,
                maxPrice = maxPriceText.toIntOrNull(),
                minArea = minAreaText.toIntOrNull(),
                sortOrder = sortOrder,
            ).normalized()
        }
        currentFilter = computedFilter
        val supportsAdvancedFilters = tab == GridSearchTab.LAND_SALES
        val activeAdvancedFilterCount = remember(landType, maxPriceText, minAreaText, sortOrder) {
            var count = 0
            if (landType != GridSearchLandType.ALL) count++
            if ((maxPriceText.toIntOrNull() ?: 0) > 0) count++
            if ((minAreaText.toIntOrNull() ?: 0) > 0) count++
            if (sortOrder != GridSearchSortOrder.DEFAULT) count++
            count
        }

        LaunchedEffect(isConnected) {
            if (isConnected && statusMessage == disconnectedMsg) {
                statusMessage = null
            }
        }

        LaunchedEffect(moderateAllowed, adultAllowed) {
            val clampedModerate = includeModerate && moderateAllowed
            val clampedAdult = includeAdult && adultAllowed
            if (clampedModerate != includeModerate || clampedAdult != includeAdult) {
                val normalized = currentFilter.withMaturity(
                    general = includeGeneral,
                    moderate = clampedModerate,
                    adult = clampedAdult,
                )
                includeGeneral = normalized.includeGeneral
                includeModerate = normalized.includeModerate
                includeAdult = normalized.includeAdult
            }
        }

        LaunchedEffect(tab) {
            if (tab != lastRequestedTab) {
                lastRequestedTab = tab
                categoryMenuOpen = false
                filtersExpanded = false
                if (query.isNotBlank() || tab == GridSearchTab.LAND_SALES) {
                    submitSearch(targetTab = tab, targetQueryStart = 0)
                }
            }
        }

        val currentTabHasResults = when (tab) {
            GridSearchTab.PLACES -> searchState.places.isNotEmpty()
            GridSearchTab.LAND_SALES -> searchState.landSales.isNotEmpty()
            GridSearchTab.EVENTS -> searchState.events.isNotEmpty()
            GridSearchTab.GROUPS -> searchState.groups.isNotEmpty()
            GridSearchTab.PEOPLE -> searchState.people.isNotEmpty()
            GridSearchTab.CLASSIFIEDS -> searchState.classifieds.isNotEmpty()
        }
        val showPaginationBar = searchState.tab == tab && (currentTabHasResults || searchState.queryStart > 0)
        ResponsiveScreenContainer(
            modifier = Modifier.fillMaxSize(),
            maxWidth = 760.dp,
        ) {
            ThemedToolPanel(
                title = stringResource(R.string.commerce_grid_search_title),
                subtitle = stringResource(R.string.commerce_grid_search_subtitle),
                modifier = Modifier.fillMaxSize().testTag("grid_search_screen"),
            ) {
                if (!isConnected) {
                    SimulatorReconnectingBanner(testTag = "grid_search_reconnecting_banner")
                }
                FilterControlsSection(
                    isConnected = isConnected,
                    searchState = searchState,
                    localizedTabLabel = localizedTabLabel,
                    supportsAdvancedFilters = supportsAdvancedFilters,
                    activeAdvancedFilterCount = activeAdvancedFilterCount,
                )
                ResultsAndPaginationSection(
                    columnScope = this,
                    isConnected = isConnected,
                    searchState = searchState,
                    myGroups = myGroups,
                    showPaginationBar = showPaginationBar,
                    timedOutMsg = timedOutMsg,
                    searchingTabLabel = searchingTabLabel,
                    teleportLabel = teleportLabel,
                    inspectLabel = inspectLabel,
                    profileLabel = profileLabel,
                    detailsLabel = detailsLabel,
                    forSaleLabel = forSaleLabel,
                    auctionLabel = auctionLabel,
                    mainlandLabel = mainlandLabel,
                    estateLabel = estateLabel,
                    parcelFallbackLabel = parcelFallbackLabel,
                    onlineStatusLabel = onlineStatusLabel,
                    offlineHiddenStatusLabel = offlineHiddenStatusLabel,
                    memberBadgeLabel = memberBadgeLabel,
                )
            }
        }

        RegionAndPlaceInspectorSheets(
            isConnected = isConnected,
            searchState = searchState,
            parcelFallbackLabel = parcelFallbackLabel,
            teleportLabel = teleportLabel,
        )
        EventInspectorSheetSection(
            isConnected = isConnected,
            savedReminders = savedReminders,
            activeGridScope = activeGridScope,
            teleportLabel = teleportLabel,
        )
        GroupAndSecondarySheetsSection(
            isConnected = isConnected,
            myGroups = myGroups,
            savedReminders = savedReminders,
            activeGridScope = activeGridScope,
            teleportLabel = teleportLabel,
        )
    }
}

private val GRID_SEARCH_STACK_WIDTH_THRESHOLD_DP = 420.dp
private val GRID_SEARCH_ADVANCED_STACK_WIDTH_THRESHOLD_DP = 480.dp
private const val GRID_SEARCH_STACK_FONT_SCALE_THRESHOLD = 1.3f

internal fun shouldStackGridSearchControls(
    measuredWidthDp: Dp?,
    fontScale: Float,
    supportsAdvancedFilters: Boolean,
): Boolean {
    if (fontScale >= GRID_SEARCH_STACK_FONT_SCALE_THRESHOLD) return true
    val width = measuredWidthDp ?: return false
    val threshold = if (supportsAdvancedFilters) {
        GRID_SEARCH_ADVANCED_STACK_WIDTH_THRESHOLD_DP
    } else {
        GRID_SEARCH_STACK_WIDTH_THRESHOLD_DP
    }
    return width < threshold
}

@Composable
private fun GridSearchScreenState.SearchQueryTextField(
    searchState: GridSearchState,
    localizedTabLabel: String,
    modifier: Modifier = Modifier,
) {
    ThemedTextField(
        value = query,
        onValueChange = {
            query = it
            statusMessage = null
        },
        label = { Text(stringResource(R.string.commerce_grid_search_search, localizedTabLabel)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(
            onSearch = {
                if (!searchState.searching) submitSearch(targetQueryStart = 0)
            },
        ),
        trailingIcon = if (query.isNotEmpty() || searchState.hasSearched || searchState.searching) {
            {
                ThemedIconButton(
                    onClick = { clearSearch() },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("grid_search_clear"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.commerce_grid_search_clear),
                    )
                }
            }
        } else {
            null
        },
        modifier = modifier.worldTextInputFocus(host.worldInput).testTag("grid_search_input"),
    )
}

@Composable
private fun GridSearchScreenState.SearchActionButtons(
    isConnected: Boolean,
    searchState: GridSearchState,
    supportsAdvancedFilters: Boolean,
    activeAdvancedFilterCount: Int,
) {
    ThemedButton(
        onClick = { submitSearch(targetTab = tab, targetQueryStart = 0) },
        enabled = isConnected && !searchState.searching,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("grid_search_submit"),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.commerce_grid_search_find))
    }
    if (supportsAdvancedFilters) {
        ThemedButton(
            onClick = { filtersExpanded = !filtersExpanded },
            variant = if (filtersExpanded || activeAdvancedFilterCount > 0) {
                ThemedButtonVariant.TONAL
            } else {
                ThemedButtonVariant.OUTLINED
            },
            stateDescription = stringResource(
                if (filtersExpanded) {
                    R.string.settings_panel_state_expanded
                } else {
                    R.string.settings_panel_state_collapsed
                },
            ),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("grid_search_filter_toggle"),
        ) {
            Text(
                if (activeAdvancedFilterCount > 0) {
                    stringResource(R.string.commerce_grid_search_filters_count, activeAdvancedFilterCount)
                } else {
                    stringResource(R.string.commerce_grid_search_filters)
                },
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (filtersExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun GridSearchScreenState.FilterControlsSection(
    isConnected: Boolean,
    searchState: GridSearchState,
    localizedTabLabel: String,
    supportsAdvancedFilters: Boolean,
    activeAdvancedFilterCount: Int,
) {
    val density = LocalDensity.current
    var measuredWidthDp by remember { mutableStateOf<Dp?>(null) }
    val stackControls = shouldStackGridSearchControls(
        measuredWidthDp = measuredWidthDp,
        fontScale = density.fontScale,
        supportsAdvancedFilters = supportsAdvancedFilters,
    )

    // Measure panel width with onSizeChanged rather than BoxWithConstraints (SubcomposeLayout)
    // so IntrinsicSize.Min parents such as LCARS PanelSpineContainer can measure safely.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { size ->
                if (size.width > 0) {
                    val widthDp = with(density) { size.width.toDp() }
                    if (measuredWidthDp != widthDp) {
                        measuredWidthDp = widthDp
                    }
                }
            },
    ) {
        if (stackControls) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchQueryTextField(
                    searchState = searchState,
                    localizedTabLabel = localizedTabLabel,
                    modifier = Modifier.fillMaxWidth(),
                )
                ThemedFlowActionRow {
                    SearchActionButtons(
                        isConnected = isConnected,
                        searchState = searchState,
                        supportsAdvancedFilters = supportsAdvancedFilters,
                        activeAdvancedFilterCount = activeAdvancedFilterCount,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchQueryTextField(
                    searchState = searchState,
                    localizedTabLabel = localizedTabLabel,
                    modifier = Modifier.weight(1f),
                )
                SearchActionButtons(
                    isConnected = isConnected,
                    searchState = searchState,
                    supportsAdvancedFilters = supportsAdvancedFilters,
                    activeAdvancedFilterCount = activeAdvancedFilterCount,
                )
            }
        }
    }

    AnimatedVisibility(visible = filtersExpanded && supportsAdvancedFilters) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("grid_search_filter_drawer"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.commerce_grid_search_land_type),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (lt in GridSearchLandType.entries) {
                            ThemedHudChip(
                                label = stringResource(lt.labelRes()),
                                selected = landType == lt,
                                role = Role.RadioButton,
                                onClick = { landType = lt },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("grid_search_filter_land_type_${lt.name.lowercase()}"),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ThemedTextField(
                        value = maxPriceText,
                        onValueChange = { maxPriceText = it.filter(Char::isDigit) },
                        label = { Text(stringResource(R.string.commerce_grid_search_max_price)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .worldTextInputFocus(host.worldInput)
                            .testTag("grid_search_filter_max_price"),
                    )
                    ThemedTextField(
                        value = minAreaText,
                        onValueChange = { minAreaText = it.filter(Char::isDigit) },
                        label = { Text(stringResource(R.string.commerce_grid_search_min_area)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .worldTextInputFocus(host.worldInput)
                            .testTag("grid_search_filter_min_area"),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.commerce_grid_search_sort),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        val landSorts = listOf(
                            GridSearchSortOrder.DEFAULT,
                            GridSearchSortOrder.PRICE_ASC,
                            GridSearchSortOrder.PRICE_DESC,
                            GridSearchSortOrder.PER_METER_ASC,
                            GridSearchSortOrder.AREA_DESC,
                            GridSearchSortOrder.NAME_ASC,
                        )
                        for (order in landSorts) {
                            ThemedHudChip(
                                label = stringResource(order.labelRes()),
                                selected = sortOrder == order,
                                role = Role.RadioButton,
                                onClick = { sortOrder = order },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("grid_search_filter_sort_${order.name.lowercase()}"),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    ThemedButton(
                        onClick = {
                            landType = GridSearchLandType.ALL
                            maxPriceText = ""
                            minAreaText = ""
                            sortOrder = GridSearchSortOrder.DEFAULT
                            submitSearch(
                                targetTab = GridSearchTab.LAND_SALES,
                                targetQueryStart = 0,
                                targetLandType = GridSearchLandType.ALL,
                                targetMaxPrice = null,
                                targetMinArea = null,
                                targetSortOrder = GridSearchSortOrder.DEFAULT,
                            )
                        },
                        enabled = !searchState.searching &&
                            (activeAdvancedFilterCount > 0 || maxPriceText.isNotEmpty() || minAreaText.isNotEmpty()),
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_filter_reset"),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_reset_filters))
                    }
                    ThemedButton(
                        onClick = {
                            filtersExpanded = false
                            submitSearch(
                                targetTab = GridSearchTab.LAND_SALES,
                                targetQueryStart = 0,
                            )
                        },
                        enabled = isConnected && !searchState.searching,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_filter_apply"),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_apply_filters))
                    }
                }
            }
        }
    }

    if (tab != GridSearchTab.PEOPLE) {
        val anyLabel = stringResource(R.string.commerce_grid_search_category_any)
        ThemedFlowActionRow(
            modifier = Modifier.testTag("grid_search_filter_row"),
            horizontalSpacing = 6.dp,
        ) {
            ThemedHudChip(
                label = stringResource(R.string.commerce_grid_search_maturity_g_short),
                checked = includeGeneral,
                accessibilityLabel = stringResource(R.string.commerce_grid_search_maturity_general),
                onClick = {
                    val next = updateMaturity(!includeGeneral, includeModerate, includeAdult)
                    if (query.isNotBlank() || searchState.hasSearched || tab == GridSearchTab.LAND_SALES) {
                        submitSearch(
                            targetQueryStart = 0,
                            general = next.includeGeneral,
                            moderate = next.includeModerate,
                            adult = next.includeAdult,
                        )
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("grid_search_maturity_g"),
            )
            ThemedHudChip(
                label = stringResource(R.string.commerce_grid_search_maturity_m_short),
                checked = includeModerate && moderateAllowed,
                enabled = moderateAllowed,
                accessibilityLabel = stringResource(R.string.commerce_grid_search_maturity_moderate),
                onClick = {
                    val next = updateMaturity(includeGeneral, !includeModerate, includeAdult)
                    if (query.isNotBlank() || searchState.hasSearched || tab == GridSearchTab.LAND_SALES) {
                        submitSearch(
                            targetQueryStart = 0,
                            general = next.includeGeneral,
                            moderate = next.includeModerate,
                            adult = next.includeAdult,
                        )
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("grid_search_maturity_m"),
            )
            ThemedHudChip(
                label = stringResource(R.string.commerce_grid_search_maturity_a_short),
                checked = includeAdult && adultAllowed,
                enabled = adultAllowed,
                accessibilityLabel = stringResource(R.string.commerce_grid_search_maturity_adult),
                onClick = {
                    val next = updateMaturity(includeGeneral, includeModerate, !includeAdult)
                    if (query.isNotBlank() || searchState.hasSearched || tab == GridSearchTab.LAND_SALES) {
                        submitSearch(
                            targetQueryStart = 0,
                            general = next.includeGeneral,
                            moderate = next.includeModerate,
                            adult = next.includeAdult,
                        )
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("grid_search_maturity_a"),
            )

            if (tab == GridSearchTab.PLACES || tab == GridSearchTab.EVENTS || tab == GridSearchTab.CLASSIFIEDS) {
                val selectedCategoryLabel = when (tab) {
                    GridSearchTab.PLACES -> stringResource(GridSearchPlaceCategory.fromId(placeCategory).labelRes())

                    GridSearchTab.EVENTS -> {
                        if (eventCategory == GridSearchFilter.EVENT_CATEGORY_ALL) {
                            anyLabel
                        } else {
                            GridSearchCategories.EVENTS
                                .firstOrNull { it.id == eventCategory }
                                ?.label
                                ?: anyLabel
                        }
                    }

                    else -> {
                        if (classifiedCategory.toLong() == GridSearchDirectory.CLASSIFIED_CATEGORY_ANY) {
                            anyLabel
                        } else {
                            stringResource(ClassifiedCategory.fromId(classifiedCategory).labelRes)
                        }
                    }
                }
                val isCategoryFiltered = when (tab) {
                    GridSearchTab.PLACES -> placeCategory != GridSearchDirectory.PLACE_CATEGORY_ANY
                    GridSearchTab.EVENTS -> eventCategory != GridSearchFilter.EVENT_CATEGORY_ALL
                    else -> classifiedCategory.toLong() != GridSearchDirectory.CLASSIFIED_CATEGORY_ANY
                }
                Box {
                    ThemedHudChip(
                        label = stringResource(R.string.commerce_grid_search_category_chip, selectedCategoryLabel),
                        active = isCategoryFiltered,
                        stateDescription = selectedCategoryLabel,
                        onClick = { categoryMenuOpen = true },
                        trailingContent = {
                            Icon(
                                imageVector = Icons.Filled.ArrowDropDown,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_category_chip"),
                    )
                    ThemedDropdownMenu(
                        expanded = categoryMenuOpen,
                        onDismissRequest = { categoryMenuOpen = false },
                    ) {
                        when (tab) {
                            GridSearchTab.PLACES -> {
                                for (cat in GridSearchPlaceCategory.entries) {
                                    ThemedDropdownMenuItem(
                                        text = { Text(stringResource(cat.labelRes())) },
                                        onClick = {
                                            categoryMenuOpen = false
                                            placeCategory = cat.id
                                            if (query.isNotBlank() || searchState.hasSearched) {
                                                submitSearch(targetQueryStart = 0, placesCat = cat.id)
                                            }
                                        },
                                    )
                                }
                            }

                            GridSearchTab.EVENTS -> {
                                for (cat in GridSearchCategories.EVENTS) {
                                    val optionLabel = if (cat.id == GridSearchFilter.EVENT_CATEGORY_ALL) {
                                        anyLabel
                                    } else {
                                        cat.label
                                    }
                                    ThemedDropdownMenuItem(
                                        text = { Text(optionLabel) },
                                        onClick = {
                                            categoryMenuOpen = false
                                            eventCategory = cat.id
                                            if (query.isNotBlank() || searchState.hasSearched) {
                                                submitSearch(targetQueryStart = 0, eventsCat = cat.id)
                                            }
                                        },
                                    )
                                }
                            }

                            else -> {
                                ThemedDropdownMenuItem(
                                    text = { Text(anyLabel) },
                                    onClick = {
                                        categoryMenuOpen = false
                                        classifiedCategory = GridSearchFilter.CLASSIFIED_CATEGORY_ALL
                                        if (query.isNotBlank() || searchState.hasSearched) {
                                            submitSearch(
                                                targetQueryStart = 0,
                                                classifiedsCat = GridSearchFilter.CLASSIFIED_CATEGORY_ALL,
                                            )
                                        }
                                    },
                                )
                                for (cat in ClassifiedCategory.entries) {
                                    ThemedDropdownMenuItem(
                                        text = { Text(stringResource(cat.labelRes)) },
                                        onClick = {
                                            categoryMenuOpen = false
                                            classifiedCategory = cat.id
                                            if (query.isNotBlank() || searchState.hasSearched) {
                                                submitSearch(
                                                    targetQueryStart = 0,
                                                    classifiedsCat = cat.id,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (tab == GridSearchTab.PLACES) {
                val regionLabel = regionFilter.ifBlank { anyLabel }
                ThemedHudChip(
                    label = stringResource(R.string.commerce_grid_search_region_chip, regionLabel),
                    active = regionFilter.isNotBlank(),
                    stateDescription = regionLabel,
                    onClick = {
                        regionDraft = regionFilter
                        regionDialogOpen = true
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_region_chip"),
                )
            }
        }
    }

    statusMessage?.let { msg ->
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = msg,
                style = MaterialTheme.typography.labelMedium,
                color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("grid_search_status_message"),
            )
            if (showExactAlarmSettingsAction) {
                ThemedButton(
                    onClick = { val _ = EventReminderScheduler.openExactAlarmSettings(ctx) },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_exact_alarm_settings_button"),
                ) {
                    Text(stringResource(R.string.event_reminder_exact_alarm_settings_action))
                }
            }
        }
    }
}

@Composable
private fun GridSearchScreenState.ResultsAndPaginationSection(
    columnScope: ColumnScope,
    isConnected: Boolean,
    searchState: GridSearchState,
    myGroups: List<GroupInfo>,
    showPaginationBar: Boolean,
    timedOutMsg: String,
    searchingTabLabel: String,
    teleportLabel: String,
    inspectLabel: String,
    profileLabel: String,
    detailsLabel: String,
    forSaleLabel: String,
    auctionLabel: String,
    mainlandLabel: String,
    estateLabel: String,
    parcelFallbackLabel: String,
    onlineStatusLabel: String,
    offlineHiddenStatusLabel: String,
    memberBadgeLabel: String,
) {
    with(columnScope) {
        val emptyClearAction: @Composable () -> Unit = {
            ThemedButton(
                onClick = ::clearSearch,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("grid_search_empty_clear"),
            ) {
                Text(stringResource(R.string.commerce_grid_search_clear_action))
            }
        }

        when (tab) {
            GridSearchTab.PLACES -> {
                val placesState = resolveGridSearchLoadState(searchState, GridSearchTab.PLACES, searchState.places)
                LinkpointAsyncStateContainer(
                    state = placesState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    loadingLabel = searchingTabLabel,
                    loadingLayout = LinkpointLoadingLayout.Block,
                    idleContent = { EmptySearchHint(stringResource(R.string.commerce_grid_search_idle_places)) },
                    emptyMessage = stringResource(R.string.commerce_grid_search_no_places),
                    emptyAction = emptyClearAction,
                    timeoutMessage = timedOutMsg,
                    onRetry = { submitSearch(targetTab = GridSearchTab.PLACES, targetQueryStart = searchState.queryStart) },
                    testTagPrefix = "grid_search_places",
                ) { results ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(results, key = { it.parcelId }) { p ->
                            val itemKey = "place:${p.parcelId}"
                            val isInspecting = inspectingItemId == itemKey
                            val isTeleporting = teleportingItemId == itemKey
                            val openPlaceInspector: () -> Unit = {
                                if (!isInspecting) {
                                    scope.launch {
                                        inspectingItemId = itemKey
                                        statusMessage = null
                                        statusIsError = true
                                        try {
                                            var info: ParcelDirectoryInfo? = null
                                            val dispatched = runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { statusMessage = it },
                                            ) {
                                                info = host.session.requestParcelInfo(p.parcelId)
                                            }
                                            if (dispatched) {
                                                if (info != null) {
                                                    selectedPlace = info
                                                } else {
                                                    statusMessage = ctx.getString(
                                                        R.string.commerce_grid_search_parcel_details_unavailable,
                                                        LocaleFormatters.isolateBidi(p.name),
                                                    )
                                                }
                                            }
                                        } finally {
                                            if (inspectingItemId == itemKey) inspectingItemId = null
                                        }
                                    }
                                }
                            }
                            val trafficText = stringResource(
                                R.string.commerce_grid_search_traffic,
                                LocaleFormatters.formatInteger(p.dwell.roundToInt()),
                            )
                            SearchResultCard(
                                title = p.name,
                                subtitle = listOfNotNull(
                                    trafficText,
                                    forSaleLabel.takeIf { p.forSale },
                                    auctionLabel.takeIf { p.auction },
                                ).joinToString(" · "),
                                actionLabel = inspectLabel,
                                onAction = openPlaceInspector,
                                isLoading = isInspecting,
                                secondaryActionLabel = teleportLabel,
                                onSecondaryAction = { teleportToParcelFromRow(itemKey, p.parcelId) },
                                secondaryIsLoading = isTeleporting,
                                secondaryEnabled = isConnected && teleportingItemId == null && !isInspecting,
                                secondaryActionTestTag = "grid_search_place_row_teleport",
                            )
                        }
                    }
                }
            }

            GridSearchTab.LAND_SALES -> {
                val landSalesState = resolveGridSearchLoadState(
                    searchState,
                    GridSearchTab.LAND_SALES,
                    searchState.landSales,
                )
                LinkpointAsyncStateContainer(
                    state = landSalesState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    loadingLabel = searchingTabLabel,
                    loadingLayout = LinkpointLoadingLayout.Block,
                    idleContent = {
                        EmptySearchHint(stringResource(R.string.commerce_grid_search_idle_land_sales))
                    },
                    emptyMessage = stringResource(R.string.commerce_grid_search_no_places),
                    emptyAction = emptyClearAction,
                    timeoutMessage = timedOutMsg,
                    onRetry = {
                        submitSearch(
                            targetTab = GridSearchTab.LAND_SALES,
                            targetQueryStart = searchState.queryStart,
                        )
                    },
                    testTagPrefix = "grid_search_land_sales",
                ) { results ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(results, key = { it.parcelId }) { parcel ->
                            val itemKey = "land:${parcel.parcelId}"
                            val isInspecting = inspectingItemId == itemKey
                            val isTeleporting = teleportingItemId == itemKey
                            val openLandInspector: () -> Unit = {
                                if (!isInspecting) {
                                    scope.launch {
                                        inspectingItemId = itemKey
                                        statusMessage = null
                                        statusIsError = true
                                        try {
                                            var info: ParcelDirectoryInfo? = null
                                            val dispatched = runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { statusMessage = it },
                                            ) {
                                                info = host.session.requestParcelInfo(parcel.parcelId)
                                            }
                                            if (dispatched) {
                                                if (info != null) {
                                                    selectedPlace = info
                                                } else {
                                                    statusMessage = ctx.getString(
                                                        R.string.commerce_grid_search_parcel_details_unavailable,
                                                        LocaleFormatters.isolateBidi(parcel.name),
                                                    )
                                                }
                                            }
                                        } finally {
                                            if (inspectingItemId == itemKey) inspectingItemId = null
                                        }
                                    }
                                }
                            }
                            val listingKind = when {
                                parcel.auction -> auctionLabel
                                searchState.filter.landType == GridSearchLandType.MAINLAND -> mainlandLabel
                                searchState.filter.landType == GridSearchLandType.ESTATE -> estateLabel
                                parcel.forSale -> forSaleLabel
                                else -> parcelFallbackLabel
                            }
                            SearchResultCard(
                                title = parcel.name,
                                subtitle = listOf(
                                    LocaleFormatters.formatLinden(parcel.salePrice, template = "L$%s"),
                                    stringResource(
                                        R.string.commerce_grid_search_meta_area,
                                        LocaleFormatters.formatInteger(parcel.actualArea),
                                    ),
                                    listingKind,
                                ).joinToString(" · "),
                                actionLabel = inspectLabel,
                                onAction = openLandInspector,
                                isLoading = isInspecting,
                                secondaryActionLabel = teleportLabel,
                                onSecondaryAction = { teleportToParcelFromRow(itemKey, parcel.parcelId) },
                                secondaryIsLoading = isTeleporting,
                                secondaryEnabled = isConnected && teleportingItemId == null && !isInspecting,
                                secondaryActionTestTag = "grid_search_land_row_teleport",
                            )
                        }
                    }
                }
            }

            GridSearchTab.PEOPLE -> {
                val peopleState = resolveGridSearchLoadState(searchState, GridSearchTab.PEOPLE, searchState.people)
                LinkpointAsyncStateContainer(
                    state = peopleState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    loadingLabel = searchingTabLabel,
                    loadingLayout = LinkpointLoadingLayout.Block,
                    idleContent = { EmptySearchHint(stringResource(R.string.commerce_grid_search_idle_people)) },
                    emptyMessage = stringResource(R.string.commerce_grid_search_no_people),
                    emptyAction = emptyClearAction,
                    timeoutMessage = timedOutMsg,
                    onRetry = { submitSearch(targetTab = GridSearchTab.PEOPLE, targetQueryStart = searchState.queryStart) },
                    testTagPrefix = "grid_search_people",
                ) { results ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(results, key = { it.agentId }) { person ->
                            SearchResultCard(
                                title = person.fullName,
                                subtitle = if (person.online) onlineStatusLabel else offlineHiddenStatusLabel,
                                actionLabel = profileLabel,
                                onAction = { profileTarget = person.agentId to person.fullName },
                            )
                        }
                    }
                }
            }

            GridSearchTab.EVENTS -> {
                val eventsState = resolveGridSearchLoadState(searchState, GridSearchTab.EVENTS, searchState.events)
                LinkpointAsyncStateContainer(
                    state = eventsState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    loadingLabel = searchingTabLabel,
                    loadingLayout = LinkpointLoadingLayout.Block,
                    idleContent = { EmptySearchHint(stringResource(R.string.commerce_grid_search_idle_events)) },
                    emptyMessage = stringResource(R.string.commerce_grid_search_no_events),
                    emptyAction = emptyClearAction,
                    timeoutMessage = timedOutMsg,
                    onRetry = { submitSearch(targetTab = GridSearchTab.EVENTS, targetQueryStart = searchState.queryStart) },
                    testTagPrefix = "grid_search_events",
                ) { results ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(results, key = { it.eventId }) { ev ->
                            val itemKey = "event:${ev.eventId}"
                            val isInspecting = inspectingItemId == itemKey
                            val openEventInspector: () -> Unit = {
                                if (!isInspecting) {
                                    scope.launch {
                                        inspectingItemId = itemKey
                                        statusMessage = null
                                        statusIsError = true
                                        try {
                                            var info: EventDirectoryInfo? = null
                                            val dispatched = runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { statusMessage = it },
                                            ) {
                                                info = host.session.requestEventInfo(ev.eventId)
                                            }
                                            if (dispatched) {
                                                val resolved = info
                                                if (resolved != null) {
                                                    selectedEvent = resolved to ev.ownerId
                                                } else {
                                                    statusMessage = ctx.getString(
                                                        R.string.commerce_grid_search_event_details_unavailable,
                                                        LocaleFormatters.isolateBidi(ev.name),
                                                    )
                                                }
                                            }
                                        } finally {
                                            if (inspectingItemId == itemKey) inspectingItemId = null
                                        }
                                    }
                                }
                            }
                            SearchResultCard(
                                title = ev.name,
                                subtitle = ev.date.ifBlank {
                                    stringResource(
                                        R.string.commerce_grid_search_scheduled_event_number,
                                        LocaleFormatters.formatInteger(ev.eventId),
                                    )
                                },
                                actionLabel = detailsLabel,
                                onAction = openEventInspector,
                                isLoading = isInspecting,
                            )
                        }
                    }
                }
            }

            GridSearchTab.GROUPS -> {
                val groupsState = resolveGridSearchLoadState(searchState, GridSearchTab.GROUPS, searchState.groups)
                LinkpointAsyncStateContainer(
                    state = groupsState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    loadingLabel = searchingTabLabel,
                    loadingLayout = LinkpointLoadingLayout.Block,
                    idleContent = { EmptySearchHint(stringResource(R.string.commerce_grid_search_idle_groups)) },
                    emptyMessage = stringResource(R.string.commerce_grid_search_no_groups),
                    emptyAction = emptyClearAction,
                    timeoutMessage = timedOutMsg,
                    onRetry = { submitSearch(targetTab = GridSearchTab.GROUPS, targetQueryStart = searchState.queryStart) },
                    testTagPrefix = "grid_search_groups",
                ) { results ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(results, key = { it.groupId }) { g ->
                            val isMember = myGroups.any { it.id == g.groupId }
                            val itemKey = "group:${g.groupId}"
                            val isInspecting = inspectingItemId == itemKey
                            val openGroupInspector: () -> Unit = {
                                if (!isInspecting) {
                                    scope.launch {
                                        inspectingItemId = itemKey
                                        statusMessage = null
                                        statusIsError = true
                                        confirmJoinFeeGroupId = null
                                        try {
                                            var profile: GroupProfile? = null
                                            val dispatched = runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { statusMessage = it },
                                            ) {
                                                profile = host.session.requestGroupProfileAsync(g.groupId)
                                            }
                                            if (dispatched) {
                                                if (profile != null) {
                                                    selectedGroup = profile
                                                } else {
                                                    statusMessage = ctx.getString(
                                                        R.string.commerce_grid_search_group_profile_unavailable,
                                                        LocaleFormatters.isolateBidi(g.groupName),
                                                    )
                                                }
                                            }
                                        } finally {
                                            if (inspectingItemId == itemKey) inspectingItemId = null
                                        }
                                    }
                                }
                            }
                            val membersText = pluralStringResource(
                                R.plurals.commerce_grid_search_members_count,
                                g.members,
                                LocaleFormatters.formatInteger(g.members),
                            )
                            SearchResultCard(
                                title = g.groupName,
                                subtitle = listOfNotNull(
                                    membersText,
                                    memberBadgeLabel.takeIf { isMember },
                                ).joinToString(" · "),
                                actionLabel = detailsLabel,
                                onAction = openGroupInspector,
                                isLoading = isInspecting,
                            )
                        }
                    }
                }
            }

            GridSearchTab.CLASSIFIEDS -> {
                val classifiedsState = resolveGridSearchLoadState(
                    searchState,
                    GridSearchTab.CLASSIFIEDS,
                    searchState.classifieds,
                )
                LinkpointAsyncStateContainer(
                    state = classifiedsState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    loadingLabel = searchingTabLabel,
                    loadingLayout = LinkpointLoadingLayout.Block,
                    idleContent = { EmptySearchHint(stringResource(R.string.commerce_grid_search_idle_classifieds)) },
                    emptyMessage = stringResource(R.string.commerce_grid_search_no_classifieds),
                    emptyAction = emptyClearAction,
                    timeoutMessage = timedOutMsg,
                    onRetry = { submitSearch(targetTab = GridSearchTab.CLASSIFIEDS, targetQueryStart = searchState.queryStart) },
                    testTagPrefix = "grid_search_classifieds",
                ) { results ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(results, key = { it.classifiedId }) { c ->
                            val itemKey = "classified:${c.classifiedId}"
                            val isInspecting = inspectingItemId == itemKey
                            SearchResultCard(
                                title = c.name,
                                subtitle = stringResource(
                                    R.string.commerce_grid_search_listing_fee,
                                    LocaleFormatters.formatLinden(c.priceForListing, template = "L$%s"),
                                ),
                                actionLabel = detailsLabel,
                                isLoading = isInspecting,
                                onAction = {
                                    if (!isInspecting) {
                                        scope.launch {
                                            inspectingItemId = itemKey
                                            statusMessage = null
                                            statusIsError = true
                                            try {
                                                var detail: AvatarClassifiedDetail? = null
                                                val dispatched = runConnectedSessionAction(
                                                    session = host.session,
                                                    disconnectedMessage = disconnectedMsg,
                                                    onDisconnected = { statusMessage = it },
                                                ) {
                                                    detail = host.session.requestClassifiedDetail(c.classifiedId)
                                                }
                                                if (dispatched) {
                                                    if (detail != null) {
                                                        selectedClassified = detail
                                                    } else {
                                                        statusMessage = ctx.getString(
                                                            R.string.commerce_grid_search_classified_details_unavailable,
                                                        )
                                                    }
                                                }
                                            } finally {
                                                if (inspectingItemId == itemKey) inspectingItemId = null
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        if (showPaginationBar) {
            val pageNumber = GridSearchDirectory.pageNumber(searchState.queryStart, tab)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .testTag("grid_search_pagination_bar"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ThemedButton(
                    onClick = {
                        val prevStart = GridSearchDirectory.previousQueryStart(searchState.queryStart, tab)
                        submitSearch(targetQueryStart = prevStart)
                    },
                    enabled = isConnected && !searchState.searching && searchState.queryStart > 0,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_prev_page"),
                ) {
                    Text(stringResource(R.string.commerce_grid_search_previous_page))
                }
                Text(
                    text = stringResource(R.string.commerce_grid_search_page_number, pageNumber),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("grid_search_page_label"),
                )
                ThemedButton(
                    onClick = {
                        val nextStart = GridSearchDirectory.nextQueryStart(searchState.queryStart, tab)
                        submitSearch(targetQueryStart = nextStart)
                    },
                    enabled = isConnected && !searchState.searching && searchState.hasMore,
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_next_page"),
                ) {
                    Text(stringResource(R.string.commerce_grid_search_next_page))
                }
            }
        }
    }
}

@Composable
private fun GridSearchScreenState.RegionAndPlaceInspectorSheets(
    isConnected: Boolean,
    searchState: GridSearchState,
    parcelFallbackLabel: String,
    teleportLabel: String,
) {
    if (regionDialogOpen) {
        ThemedDialog(
            title = stringResource(R.string.commerce_grid_search_region_dialog_title),
            subtitle = stringResource(R.string.commerce_grid_search_region_dialog_subtitle),
            onDismissRequest = { regionDialogOpen = false },
            maxWidth = 460.dp,
            modifier = Modifier.testTag("grid_search_region_dialog"),
        ) {
            ThemedTextField(
                value = regionDraft,
                onValueChange = { regionDraft = it },
                label = { Text(stringResource(R.string.commerce_grid_search_region_input_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        val nextRegion = regionDraft.trim()
                        regionFilter = nextRegion
                        regionDialogOpen = false
                        if (query.isNotBlank() || searchState.hasSearched) {
                            submitSearch(targetQueryStart = 0, region = nextRegion)
                        }
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("grid_search_region_input"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ThemedButton(
                    onClick = {
                        regionDraft = ""
                        regionFilter = ""
                        regionDialogOpen = false
                        if (query.isNotBlank() || searchState.hasSearched) {
                            submitSearch(targetQueryStart = 0, region = "")
                        }
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_region_clear"),
                ) {
                    Text(stringResource(R.string.commerce_grid_search_clear_action))
                }
                ThemedButton(
                    onClick = {
                        val nextRegion = regionDraft.trim()
                        regionFilter = nextRegion
                        regionDialogOpen = false
                        if (query.isNotBlank() || searchState.hasSearched) {
                            submitSearch(targetQueryStart = 0, region = nextRegion)
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_region_apply"),
                ) {
                    Text(stringResource(R.string.commerce_grid_search_region_apply))
                }
            }
        }
    }

    // Place Inspector Sheet (resolved via ParcelInfoRequest -> ParcelInfoReply)
    selectedPlace?.let { info ->
        val regionText = info.simName.ifBlank {
            stringResource(
                R.string.commerce_grid_search_region_coords,
                LocaleFormatters.formatInteger(info.gridX),
                LocaleFormatters.formatInteger(info.gridY),
            )
        }
        val coordsText = LocaleFormatters.isolateLtr(
            "(${LocaleFormatters.formatInteger(info.localX.toInt())}, " +
                "${LocaleFormatters.formatInteger(info.localY.toInt())}, " +
                "${LocaleFormatters.formatInteger(info.localZ.toInt())})",
        )
        val trafficText = stringResource(
            R.string.commerce_grid_search_traffic,
            LocaleFormatters.formatInteger(info.dwell.roundToInt()),
        )
        ThemedDialog(
            title = info.name.ifBlank { parcelFallbackLabel },
            subtitle = listOf(
                "${LocaleFormatters.isolateBidi(regionText)} $coordsText",
                info.maturityLabel,
                trafficText,
            ).joinToString(" · "),
            onDismissRequest = { selectedPlace = null },
            maxWidth = 520.dp,
            scrollableBody = false,
            modifier = Modifier.testTag("grid_search_place_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = info.description.ifBlank { stringResource(R.string.commerce_grid_search_no_description) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val areaMeta = if (info.actualArea > 0) {
                    stringResource(
                        R.string.commerce_grid_search_meta_area,
                        LocaleFormatters.formatInteger(info.actualArea),
                    )
                } else {
                    null
                }
                val saleMeta = if (info.salePrice > 0) {
                    stringResource(
                        R.string.commerce_grid_search_meta_for_sale,
                        LocaleFormatters.formatLinden(info.salePrice, template = "L$%s"),
                    )
                } else {
                    null
                }
                val auctionMeta = if (info.auctionId > 0) {
                    stringResource(
                        R.string.commerce_grid_search_meta_auction,
                        LocaleFormatters.formatInteger(info.auctionId),
                    )
                } else {
                    null
                }
                val meta = listOfNotNull(areaMeta, saleMeta, auctionMeta)
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (info.ownerId != Messages.NULL_UUID) {
                    ThemedButton(
                        onClick = {
                            val ownerId = info.ownerId
                            val ownerName = host.session.knownName(ownerId)
                                ?: ctx.getString(R.string.notif_fallback_resident)
                            selectedPlace = null
                            profileTarget = ownerId to ownerName
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_place_owner_profile"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_owner_profile))
                    }
                }
                ThemedButton(
                    onClick = {
                        val sim = info.simName
                        val dest = SlurlDestination(
                            region = sim,
                            x = info.localX.toInt(),
                            y = info.localY.toInt(),
                            z = info.localZ.toInt(),
                        )
                        selectedPlace = null
                        host.openLocationOnMap(dest)
                    },
                    enabled = info.simName.isNotBlank(),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_place_show_on_map"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.commerce_grid_search_show_on_map))
                }
                ThemedButton(
                    onClick = {
                        val label = "${info.name.ifBlank { info.simName }} (${info.localX.toInt()}, ${info.localY.toInt()}, ${info.localZ.toInt()})"
                        val handle = info.regionHandle
                        if (handle != 0L) {
                            if (runConnectedSessionAction(
                                    session = host.session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = {
                                        statusIsError = true
                                        statusMessage = it
                                    },
                                ) {
                                    host.session.teleportByRegionHandle(
                                        regionHandle = handle,
                                        x = info.localX,
                                        y = info.localY,
                                        z = info.localZ,
                                        destinationLabel = label,
                                    )
                                }
                            ) {
                                selectedPlace = null
                            }
                        } else if (info.simName.isNotBlank()) {
                            if (isConnected) {
                                selectedPlace = null
                                host.teleportToLocation(info.simName, info.localX, info.localY, info.localZ)
                            } else {
                                statusIsError = true
                                statusMessage = disconnectedMsg
                            }
                        } else {
                            selectedPlace = null
                            statusIsError = true
                            statusMessage = ctx.getString(
                                R.string.commerce_grid_search_destination_coords_unavailable,
                                LocaleFormatters.isolateBidi(info.name),
                            )
                        }
                    },
                    enabled = isConnected && (info.regionHandle != 0L || info.simName.isNotBlank()),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_place_teleport"),
                ) {
                    Text(stringResource(R.string.commerce_grid_search_teleport))
                }
            }
        }
    }
}

@Composable
private fun GridSearchScreenState.EventInspectorSheetSection(
    isConnected: Boolean,
    savedReminders: List<ScheduledEventReminder>,
    activeGridScope: String,
    teleportLabel: String,
) {
    // Event Inspector Sheet (resolved via EventInfoRequest -> EventInfoReply)
    selectedEvent?.let { (info, ownerId) ->
        val eventDraft = remember(info, activeGridScope) {
            EventCalendarIntents.fromEventDirectoryInfo(info, gridScope = activeGridScope)
        }
        val existingReminder = eventDraft?.let { draft ->
            savedReminders.firstOrNull {
                it.id == draft.id || it.id == "event_${info.eventId}"
            }
        }
        val durationText = if (info.durationMinutes > 0L) {
            stringResource(
                R.string.commerce_grid_search_duration_minutes,
                LocaleFormatters.formatInteger(info.durationMinutes),
            )
        } else {
            null
        }
        ThemedDialog(
            title = info.name.ifBlank {
                stringResource(
                    R.string.commerce_grid_search_fallback_event,
                    LocaleFormatters.formatInteger(info.eventId),
                )
            },
            subtitle = listOfNotNull(
                info.category.takeIf { it.isNotBlank() },
                info.date.takeIf { it.isNotBlank() },
                durationText,
                info.maturityLabel,
            ).joinToString(" · "),
            onDismissRequest = { selectedEvent = null },
            maxWidth = 520.dp,
            scrollableBody = false,
            modifier = Modifier.testTag("grid_search_event_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = info.description.ifBlank { stringResource(R.string.commerce_grid_search_no_description) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val eventRegionText = info.simName.ifBlank {
                    stringResource(
                        R.string.commerce_grid_search_region_coords,
                        LocaleFormatters.formatInteger(info.gridX),
                        LocaleFormatters.formatInteger(info.gridY),
                    )
                }
                val eventCoordsText = LocaleFormatters.isolateLtr(
                    "(${LocaleFormatters.formatInteger(info.localX.toInt())}, " +
                        "${LocaleFormatters.formatInteger(info.localY.toInt())}, " +
                        "${LocaleFormatters.formatInteger(info.localZ.toInt())})",
                )
                val coverMeta = if (info.cover > 0L) {
                    stringResource(
                        R.string.commerce_grid_search_meta_cover,
                        LocaleFormatters.formatLinden(info.amount.toInt(), template = "L$%s"),
                    )
                } else {
                    null
                }
                val hostMeta = if (info.creator.isNotBlank()) {
                    stringResource(
                        R.string.commerce_grid_search_meta_host,
                        LocaleFormatters.isolateBidi(info.creator),
                    )
                } else {
                    null
                }
                val locationLabel = listOfNotNull(
                    "${LocaleFormatters.isolateBidi(eventRegionText)} $eventCoordsText",
                    coverMeta,
                    hostMeta,
                ).joinToString(" · ")
                Text(
                    text = locationLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = {
                        val draft = eventDraft ?: return@ThemedButton
                        scope.launch {
                            val _ = EventCalendarIntents.openNativeCalendarOrFallbackIcs(ctx, draft)
                        }
                    },
                    enabled = eventDraft != null,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_event_save_calendar"),
                    variant = ThemedButtonVariant.TONAL,
                ) {
                    Text(stringResource(R.string.event_action_save_to_calendar))
                }
                ThemedButton(
                    onClick = {
                        val draft = eventDraft ?: return@ThemedButton
                        eventReminderDraft = draft
                    },
                    enabled = eventDraft != null,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_event_remind_me"),
                    variant = if (existingReminder != null) {
                        ThemedButtonVariant.PRIMARY
                    } else {
                        ThemedButtonVariant.OUTLINED
                    },
                ) {
                    Text(
                        stringResource(
                            if (existingReminder != null) {
                                R.string.event_action_reminder_set
                            } else {
                                R.string.event_action_remind_me
                            },
                        ),
                    )
                }
                if (ownerId != Messages.NULL_UUID) {
                    ThemedButton(
                        onClick = {
                            val hostName = info.creator.ifBlank {
                                host.session.knownName(ownerId)
                                    ?: ctx.getString(R.string.commerce_grid_search_fallback_host)
                            }
                            selectedEvent = null
                            profileTarget = ownerId to hostName
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_event_host_profile"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_host_profile))
                    }
                }
                ThemedButton(
                    onClick = {
                        val dest = SlurlDestination(
                            region = info.simName,
                            x = info.localX.toInt(),
                            y = info.localY.toInt(),
                            z = info.localZ.toInt(),
                        )
                        selectedEvent = null
                        host.openLocationOnMap(dest)
                    },
                    enabled = info.simName.isNotBlank(),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_event_show_on_map"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.commerce_grid_search_show_on_map))
                }
                ThemedButton(
                    onClick = {
                        val label = "${info.name.ifBlank { info.simName }} (${info.localX.toInt()}, ${info.localY.toInt()}, ${info.localZ.toInt()})"
                        val handle = info.regionHandle
                        if (handle != 0L) {
                            if (runConnectedSessionAction(
                                    session = host.session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = {
                                        statusIsError = true
                                        statusMessage = it
                                    },
                                ) {
                                    host.session.teleportByRegionHandle(
                                        regionHandle = handle,
                                        x = info.localX,
                                        y = info.localY,
                                        z = info.localZ,
                                        destinationLabel = label,
                                    )
                                }
                            ) {
                                selectedEvent = null
                            }
                        } else if (info.simName.isNotBlank()) {
                            if (isConnected) {
                                selectedEvent = null
                                host.teleportToLocation(info.simName, info.localX, info.localY, info.localZ)
                            } else {
                                statusIsError = true
                                statusMessage = disconnectedMsg
                            }
                        } else {
                            selectedEvent = null
                            statusIsError = true
                            statusMessage = ctx.getString(
                                R.string.commerce_grid_search_destination_coords_unavailable,
                                LocaleFormatters.isolateBidi(info.name),
                            )
                        }
                    },
                    enabled = isConnected && (info.regionHandle != 0L || info.simName.isNotBlank()),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grid_search_event_teleport"),
                ) {
                    Text(stringResource(R.string.commerce_grid_search_teleport))
                }
            }
        }
    }

    eventReminderDraft?.let { draft ->
        val existing = savedReminders.firstOrNull { it.id == draft.id }
        val scheduledMsg = stringResource(R.string.event_reminder_scheduled_feedback)
        val approximateMsg = stringResource(R.string.event_reminder_scheduled_approximate_feedback)
        val canceledMsg = stringResource(R.string.event_reminder_canceled_feedback)
        val permDeniedMsg = stringResource(R.string.event_reminder_permission_denied_notice)
        EventReminderPickerDialog(
            draft = draft,
            existingReminder = existing,
            onSelectLeadTime = { lead ->
                val reminder = ScheduledEventReminder.fromDraft(draft, lead)
                val usedExact = EventReminderScheduler.scheduleReminder(ctx, reminder)
                val feedback = resolveReminderScheduleFeedback(
                    usedExactAlarm = usedExact,
                    hasNotificationPermission = EventReminderScheduler.hasNotificationPermission(ctx),
                    exactScheduledMessage = scheduledMsg,
                    approximateScheduledMessage = approximateMsg,
                    permissionDeniedMessage = permDeniedMsg,
                )
                statusIsError = feedback.isError
                statusMessage = feedback.message
                showExactAlarmSettingsAction = feedback.showExactAlarmSettingsAction
                eventReminderDraft = null
            },
            onCancelReminder = {
                EventReminderScheduler.cancelReminder(ctx, draft.id)
                statusIsError = false
                statusMessage = canceledMsg
                showExactAlarmSettingsAction = false
                eventReminderDraft = null
            },
            onDismiss = { eventReminderDraft = null },
        )
    }
}

@Composable
private fun GridSearchScreenState.GroupAndSecondarySheetsSection(
    isConnected: Boolean,
    myGroups: List<GroupInfo>,
    savedReminders: List<ScheduledEventReminder>,
    activeGridScope: String,
    teleportLabel: String,
) {
    // Group Inspector Sheet (resolved via GroupProfileRequest -> GroupProfileReply)
    selectedGroup?.let { profile ->
        val isMember = myGroups.any { it.id == profile.groupId }
        val needsFeeConfirmation = !isMember && profile.openEnrollment && profile.membershipFee > 0 && confirmJoinFeeGroupId == profile.groupId
        val membersCountText = pluralStringResource(
            R.plurals.commerce_grid_search_members_count,
            profile.memberCount,
            LocaleFormatters.formatInteger(profile.memberCount),
        )
        val rolesCountText = pluralStringResource(
            R.plurals.commerce_grid_search_roles_count,
            profile.roleCount,
            LocaleFormatters.formatInteger(profile.roleCount),
        )
        val enrollmentText = stringResource(
            if (profile.openEnrollment) {
                R.string.commerce_grid_search_open_enrollment
            } else {
                R.string.commerce_grid_search_invite_only
            },
        )
        val feeText = if (profile.membershipFee > 0) {
            stringResource(
                R.string.commerce_grid_search_meta_fee,
                LocaleFormatters.formatLinden(profile.membershipFee, template = "L$%s"),
            )
        } else {
            stringResource(R.string.commerce_grid_search_meta_free)
        }
        ThemedDialog(
            title = profile.name.ifBlank { stringResource(R.string.commerce_grid_search_fallback_group) },
            subtitle = listOf(membersCountText, rolesCountText, enrollmentText, feeText).joinToString(" · "),
            onDismissRequest = {
                selectedGroup = null
                confirmJoinFeeGroupId = null
            },
            maxWidth = 520.dp,
            scrollableBody = false,
            modifier = Modifier.testTag("grid_search_group_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = profile.charter.ifBlank { stringResource(R.string.commerce_grid_search_no_group_charter) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (needsFeeConfirmation) {
                    Text(
                        text = stringResource(
                            R.string.commerce_grid_search_joining_has_a_membership_fee,
                            LocaleFormatters.isolateBidi(profile.name),
                            LocaleFormatters.formatInteger(profile.membershipFee),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            ThemedFlowActionRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (profile.founderId != Messages.NULL_UUID) {
                    ThemedButton(
                        onClick = {
                            val founderId = profile.founderId
                            val founderName = host.session.knownName(founderId)
                                ?: ctx.getString(R.string.commerce_grid_search_fallback_founder)
                            selectedGroup = null
                            confirmJoinFeeGroupId = null
                            profileTarget = founderId to founderName
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_group_founder_profile"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_owner_profile))
                    }
                }
                if (isMember) {
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            if (runConnectedSessionAction(
                                    session = host.session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = {
                                        statusIsError = true
                                        statusMessage = it
                                    },
                                ) {
                                    host.session.activateGroup(profile.groupId)
                                }
                            ) {
                                statusIsError = false
                                statusMessage = ctx.getString(
                                    R.string.commerce_grid_search_activated_tag,
                                    LocaleFormatters.isolateBidi(profile.name),
                                )
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_group_activate"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_activate_tag))
                    }
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            if (runConnectedSessionAction(
                                    session = host.session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = {
                                        statusIsError = true
                                        statusMessage = it
                                    },
                                ) {
                                    host.session.startGroupSession(profile.groupId)
                                }
                            ) {
                                host.groupTarget.value = profile.groupId to profile.name
                                statusIsError = false
                                statusMessage = ctx.getString(
                                    R.string.commerce_grid_search_group_chat_started,
                                    LocaleFormatters.isolateBidi(profile.name),
                                )
                                selectedGroup = null
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_group_chat"),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_group_chat))
                    }
                } else if (profile.openEnrollment) {
                    if (needsFeeConfirmation) {
                        ThemedButton(
                            onClick = { confirmJoinFeeGroupId = null },
                            enabled = !joiningGroup,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.commerce_grid_search_cancel))
                        }
                        ThemedButton(
                            enabled = isConnected && !joiningGroup,
                            onClick = {
                                scope.launch {
                                    joiningGroup = true
                                    try {
                                        var ok = false
                                        val dispatched = runConnectedSessionAction(
                                            session = host.session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = {
                                                statusIsError = true
                                                statusMessage = it
                                            },
                                        ) {
                                            ok = host.session.joinGroup(profile.groupId)
                                        }
                                        if (dispatched) {
                                            statusIsError = !ok
                                            statusMessage = ctx.getString(
                                                if (ok) {
                                                    R.string.commerce_grid_search_joined_group
                                                } else {
                                                    R.string.commerce_grid_search_could_not_join_group
                                                },
                                                LocaleFormatters.isolateBidi(profile.name),
                                            )
                                            if (ok) {
                                                confirmJoinFeeGroupId = null
                                                selectedGroup = null
                                            }
                                        }
                                    } finally {
                                        joiningGroup = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("grid_search_group_join_confirm"),
                        ) {
                            if (joiningGroup) {
                                CrystalLoader(
                                    size = 16.dp,
                                    variant = CrystalLoaderVariant.Inline,
                                    contentDescription = null,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.commerce_grid_search_joining_group))
                            } else {
                                Text(
                                    stringResource(
                                        R.string.commerce_grid_search_confirm_join_l,
                                        LocaleFormatters.formatInteger(profile.membershipFee),
                                    ),
                                )
                            }
                        }
                    } else {
                        ThemedButton(
                            enabled = isConnected && !joiningGroup,
                            onClick = {
                                if (profile.membershipFee > 0) {
                                    confirmJoinFeeGroupId = profile.groupId
                                } else {
                                    scope.launch {
                                        joiningGroup = true
                                        try {
                                            var ok = false
                                            val dispatched = runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = {
                                                    statusIsError = true
                                                    statusMessage = it
                                                },
                                            ) {
                                                ok = host.session.joinGroup(profile.groupId)
                                            }
                                            if (dispatched) {
                                                statusIsError = !ok
                                                statusMessage = ctx.getString(
                                                    if (ok) {
                                                        R.string.commerce_grid_search_joined_group
                                                    } else {
                                                        R.string.commerce_grid_search_could_not_join_group
                                                    },
                                                    LocaleFormatters.isolateBidi(profile.name),
                                                )
                                                if (ok) selectedGroup = null
                                            }
                                        } finally {
                                            joiningGroup = false
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("grid_search_group_join"),
                        ) {
                            if (joiningGroup) {
                                CrystalLoader(
                                    size = 16.dp,
                                    variant = CrystalLoaderVariant.Inline,
                                    contentDescription = null,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.commerce_grid_search_joining_group))
                            } else {
                                Text(
                                    if (profile.membershipFee > 0) {
                                        stringResource(
                                            R.string.commerce_grid_search_join_with_fee,
                                            LocaleFormatters.formatLinden(profile.membershipFee, template = "L$%s"),
                                        )
                                    } else {
                                        stringResource(R.string.commerce_grid_search_join_group)
                                    },
                                )
                            }
                        }
                    }
                } else {
                    ThemedButton(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_group_invite_only"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_invite_only))
                    }
                }
            }
        }
    }

    selectedClassified?.let { detail ->
        val lx = ((detail.posGlobalX % 256.0) + 256.0) % 256.0
        val ly = ((detail.posGlobalY % 256.0) + 256.0) % 256.0
        ThemedDialog(
            title = detail.name.ifBlank { stringResource(R.string.commerce_grid_search_fallback_classified) },
            subtitle = listOfNotNull(
                detail.parcelName.takeIf { it.isNotBlank() }?.let { LocaleFormatters.isolateBidi(it) },
                detail.simName.takeIf { it.isNotBlank() }?.let { LocaleFormatters.isolateBidi(it) },
                LocaleFormatters.formatLinden(detail.priceForListing, template = "L$%s"),
            ).joinToString(" · "),
            onDismissRequest = { selectedClassified = null },
            maxWidth = 520.dp,
            scrollableBody = false,
            modifier = Modifier.testTag("grid_search_classified_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = detail.description.ifBlank { stringResource(R.string.commerce_grid_search_no_description) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (detail.creatorId != Messages.NULL_UUID) {
                    ThemedButton(
                        onClick = {
                            val creatorId = detail.creatorId
                            val creatorName = host.session.knownName(creatorId)
                                ?: ctx.getString(R.string.notif_fallback_resident)
                            selectedClassified = null
                            profileTarget = creatorId to creatorName
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_classified_creator_profile"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_creator_profile))
                    }
                }
                if (detail.simName.isNotBlank()) {
                    ThemedButton(
                        onClick = {
                            val dest = SlurlDestination(
                                region = detail.simName,
                                x = lx.toInt(),
                                y = ly.toInt(),
                                z = detail.posGlobalZ.toInt(),
                            )
                            selectedClassified = null
                            host.openLocationOnMap(dest)
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_classified_show_on_map"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_show_on_map))
                    }
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            if (isConnected) {
                                val sim = detail.simName
                                val tz = detail.posGlobalZ.toFloat()
                                selectedClassified = null
                                host.teleportToLocation(sim, lx.toFloat(), ly.toFloat(), tz)
                            } else {
                                statusIsError = true
                                statusMessage = disconnectedMsg
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_search_classified_teleport"),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_teleport))
                    }
                }
            }
        }
    }

    profileTarget?.let { (id, name) ->
        ProfileDialog(host = host, id = id, name = name, onDismiss = { profileTarget = null })
    }
}

@Composable
internal fun SearchResultCard(
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: () -> Unit,
    isLoading: Boolean = false,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    secondaryIsLoading: Boolean = false,
    secondaryEnabled: Boolean = true,
    secondaryActionTestTag: String? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (actionLabel != null) {
                    val rowEnabled = !isLoading && !secondaryIsLoading
                    Modifier
                        .themedEnabledState(rowEnabled)
                        .audioClickable(
                            enabled = rowEnabled,
                            role = Role.Button,
                            onClick = onAction,
                        )
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (actionLabel != null) {
                if (isLoading) {
                    ThemedButton(
                        onClick = {},
                        enabled = false,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .linkpointPoliteStatus()
                            .testTag("grid_search_result_loading"),
                    ) {
                        CrystalLoader(
                            size = 16.dp,
                            variant = CrystalLoaderVariant.Inline,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.commerce_grid_search_loading))
                    }
                } else {
                    ThemedEntityActionButton(
                        actionLabel = actionLabel,
                        entityName = title,
                        onClick = onAction,
                        style = EntityActionButtonStyle.OUTLINED,
                    )
                }
            }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                if (secondaryIsLoading) {
                    ThemedButton(
                        onClick = {},
                        enabled = false,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .linkpointPoliteStatus()
                            .testTag("grid_search_result_loading"),
                    ) {
                        CrystalLoader(
                            size = 16.dp,
                            variant = CrystalLoaderVariant.Inline,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.commerce_grid_search_loading))
                    }
                } else {
                    ThemedEntityActionButton(
                        actionLabel = secondaryActionLabel,
                        entityName = title,
                        onClick = onSecondaryAction,
                        modifier = if (secondaryActionTestTag != null) {
                            Modifier.testTag(secondaryActionTestTag)
                        } else {
                            Modifier
                        },
                        style = EntityActionButtonStyle.TONAL,
                        enabled = secondaryEnabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptySearchHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(vertical = 12.dp)
            .linkpointPoliteStatus(),
    )
}
