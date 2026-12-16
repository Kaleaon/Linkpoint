package app.linkpoint.viewer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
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
import app.linkpoint.core.model.GridSearchTab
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
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.resolveGridSearchLoadState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Theme-matched Second Life / OpenSim Grid Directory Search (Places, Land Sales, Events, Groups, People, Classifieds).
 */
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
    var query by rememberSaveable { mutableStateOf(searchState.query) }
    var lastRequestedTab by remember { mutableStateOf(tab) }
    var filtersExpanded by rememberSaveable { mutableStateOf(false) }
    var includeGeneral by rememberSaveable { mutableStateOf(searchState.filter.includeGeneral) }
    var includeModerate by rememberSaveable { mutableStateOf(searchState.filter.includeModerate) }
    var includeAdult by rememberSaveable { mutableStateOf(searchState.filter.includeAdult) }
    var placeCategory by rememberSaveable { mutableIntStateOf(searchState.filter.placeCategory) }
    var eventCategory by rememberSaveable { mutableIntStateOf(searchState.filter.eventCategory) }
    var classifiedCategory by rememberSaveable { mutableIntStateOf(searchState.filter.classifiedCategory) }
    var landType by rememberSaveable { mutableStateOf(searchState.filter.landType) }
    var maxPriceText by rememberSaveable { mutableStateOf(searchState.filter.maxPrice?.toString().orEmpty()) }
    var minAreaText by rememberSaveable { mutableStateOf(searchState.filter.minArea?.toString().orEmpty()) }
    var sortOrder by rememberSaveable { mutableStateOf(searchState.filter.sortOrder) }
    var regionFilter by rememberSaveable { mutableStateOf(searchState.regionFilter) }
    var categoryMenuOpen by remember { mutableStateOf(false) }
    var regionDialogOpen by remember { mutableStateOf(false) }
    var regionDraft by rememberSaveable { mutableStateOf(searchState.regionFilter) }
    var profileTarget by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    val ctx = LocalContext.current
    val savedReminders by remember(ctx) { EventReminderStore.observe(ctx) }.collectAsState()
    var eventReminderDraft by remember { mutableStateOf<CalendarEventDraft?>(null) }
    var selectedPlace by remember { mutableStateOf<ParcelDirectoryInfo?>(null) }
    var selectedEvent by remember { mutableStateOf<Pair<EventDirectoryInfo, UUID>?>(null) }
    var selectedGroup by remember { mutableStateOf<GroupProfile?>(null) }
    var confirmJoinFeeGroupId by remember { mutableStateOf<UUID?>(null) }
    var joiningGroup by remember { mutableStateOf(false) }
    var selectedClassified by remember { mutableStateOf<AvatarClassifiedDetail?>(null) }
    var inspectingItemId by remember { mutableStateOf<String?>(null) }
    var teleportingItemId by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(true) }
    var showExactAlarmSettingsAction by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val timedOutMsg = stringResource(R.string.grid_search_timed_out)
    val searchFailedMsg = stringResource(R.string.grid_search_failed)
    val teleportLabel = stringResource(R.string.commerce_grid_search_teleport)

    val currentFilter = remember(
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
                statusMessage = err.message ?: searchFailedMsg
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
    Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.TopCenter) {
        ThemedToolPanel(
            title = "Grid Search",
            subtitle = "Search Places, Land Sales, Events, Groups, People & Classifieds across the grid",
            modifier = Modifier.fillMaxSize().widthIn(max = 760.dp).testTag("grid_search_screen"),
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(testTag = "grid_search_reconnecting_banner")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        statusMessage = null
                    },
                    label = { Text(stringResource(R.string.commerce_grid_search_search, tab.label.lowercase())) },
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
                    modifier = Modifier.weight(1f).worldTextInputFocus(host.worldInput).testTag("grid_search_input"),
                )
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
                                text = "Land Type",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (lt in GridSearchLandType.entries) {
                                    ThemedHudChip(
                                        label = lt.label,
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
                                text = "Sort",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                                        label = order.label,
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("grid_search_filter_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                            GridSearchTab.PLACES -> GridSearchPlaceCategory.fromId(placeCategory).label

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
                                    ClassifiedCategory.fromId(classifiedCategory).label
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
                            DropdownMenu(
                                expanded = categoryMenuOpen,
                                onDismissRequest = { categoryMenuOpen = false },
                            ) {
                                when (tab) {
                                    GridSearchTab.PLACES -> {
                                        for (cat in GridSearchPlaceCategory.entries) {
                                            ThemedDropdownMenuItem(
                                                text = { Text(cat.label) },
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
                                                text = { Text(cat.label) },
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
                        loadingLabel = "Searching ${tab.label.lowercase()}…",
                        loadingLayout = LinkpointLoadingLayout.Block,
                        idleContent = { EmptySearchHint("Enter a keyword and tap Find to search grid places.") },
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
                                                        statusMessage = "Parcel details unavailable for ${p.name}"
                                                    }
                                                }
                                            } finally {
                                                if (inspectingItemId == itemKey) inspectingItemId = null
                                            }
                                        }
                                    }
                                }
                                SearchResultCard(
                                    title = p.name,
                                    subtitle = buildString {
                                        append("Traffic: %.0f".format(p.dwell))
                                        if (p.forSale) append(" · For Sale")
                                        if (p.auction) append(" · Auction")
                                    },
                                    actionLabel = "Inspect",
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
                        loadingLabel = "Searching ${tab.label.lowercase()}…",
                        loadingLayout = LinkpointLoadingLayout.Block,
                        idleContent = {
                            EmptySearchHint(
                                "Tap Find to browse parcels for sale, or open Filters to narrow by type, price, and area.",
                            )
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
                                                        statusMessage = "Parcel details unavailable for ${parcel.name}"
                                                    }
                                                }
                                            } finally {
                                                if (inspectingItemId == itemKey) inspectingItemId = null
                                            }
                                        }
                                    }
                                }
                                val listingKind = when {
                                    parcel.auction -> "Auction"
                                    searchState.filter.landType == GridSearchLandType.MAINLAND -> "Mainland"
                                    searchState.filter.landType == GridSearchLandType.ESTATE -> "Estate"
                                    parcel.forSale -> "For Sale"
                                    else -> "Parcel"
                                }
                                SearchResultCard(
                                    title = parcel.name,
                                    subtitle = "${LocaleFormatters.formatLinden(parcel.salePrice, template = "L$%s")} · " +
                                        "${LocaleFormatters.formatInteger(parcel.actualArea)} m² · $listingKind",
                                    actionLabel = "Inspect",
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
                        loadingLabel = "Searching ${tab.label.lowercase()}…",
                        loadingLayout = LinkpointLoadingLayout.Block,
                        idleContent = { EmptySearchHint("Search residents by name to inspect profiles or send IMs.") },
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
                                    subtitle = if (person.online) "Online" else "Offline / Hidden",
                                    actionLabel = "Profile",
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
                        loadingLabel = "Searching ${tab.label.lowercase()}…",
                        loadingLayout = LinkpointLoadingLayout.Block,
                        idleContent = { EmptySearchHint("Search live & upcoming grid events.") },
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
                                                        statusMessage = "Event details unavailable for ${ev.name}"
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
                                    subtitle = ev.date.ifBlank { "Scheduled event #${ev.eventId}" },
                                    actionLabel = "Details",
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
                        loadingLabel = "Searching ${tab.label.lowercase()}…",
                        loadingLayout = LinkpointLoadingLayout.Block,
                        idleContent = { EmptySearchHint("Search communities and groups across the grid.") },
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
                                                        statusMessage = "Group profile unavailable for ${g.groupName}"
                                                    }
                                                }
                                            } finally {
                                                if (inspectingItemId == itemKey) inspectingItemId = null
                                            }
                                        }
                                    }
                                }
                                SearchResultCard(
                                    title = g.groupName,
                                    subtitle = buildString {
                                        append("${g.members} members")
                                        if (isMember) append(" · Member")
                                    },
                                    actionLabel = "Details",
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
                        loadingLabel = "Searching ${tab.label.lowercase()}…",
                        loadingLayout = LinkpointLoadingLayout.Block,
                        idleContent = { EmptySearchHint("Search grid classifieds.") },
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
                                    subtitle = "Listing fee: L$${c.priceForListing}",
                                    actionLabel = "Details",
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
                                                            statusMessage = "Classified details unavailable"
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
        ThemedDialog(
            title = info.name.ifBlank { "Parcel" },
            subtitle = buildString {
                append(info.simName.ifBlank { "Region ${info.gridX}, ${info.gridY}" })
                append(" (${info.localX.toInt()}, ${info.localY.toInt()}, ${info.localZ.toInt()})")
                append(" · ${info.maturityLabel}")
                append(" · Traffic: %.0f".format(info.dwell))
            },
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
                    text = info.description.ifBlank { "No description." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val meta = buildList {
                    if (info.actualArea > 0) add("Area: ${info.actualArea} m²")
                    if (info.salePrice > 0) add("For Sale: L$${info.salePrice}")
                    if (info.auctionId > 0) add("Auction #${info.auctionId}")
                }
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
                            val ownerName = host.session.knownName(ownerId) ?: "Resident"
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
                            statusMessage = "Destination coordinates unavailable for ${info.name}"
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

    // Event Inspector Sheet (resolved via EventInfoRequest -> EventInfoReply)
    selectedEvent?.let { (info, ownerId) ->
        val eventDraft = remember(info) { EventCalendarIntents.fromEventDirectoryInfo(info) }
        val existingReminder = eventDraft?.let { draft -> savedReminders.firstOrNull { it.id == draft.id } }
        ThemedDialog(
            title = info.name.ifBlank { "Event #${info.eventId}" },
            subtitle = buildList {
                info.category.takeIf { it.isNotBlank() }?.let { add(it) }
                info.date.takeIf { it.isNotBlank() }?.let { add(it) }
                if (info.durationMinutes > 0L) add("${info.durationMinutes} min")
                add(info.maturityLabel)
            }.joinToString(" · "),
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
                    text = info.description.ifBlank { "No description." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val locationLabel = buildString {
                    append(info.simName.ifBlank { "Region ${info.gridX}, ${info.gridY}" })
                    append(" (${info.localX.toInt()}, ${info.localY.toInt()}, ${info.localZ.toInt()})")
                    if (info.cover > 0L) append(" · Cover: L$${info.amount}")
                    if (info.creator.isNotBlank()) append(" · Host: ${info.creator}")
                }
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
                            val hostName = info.creator.ifBlank { host.session.knownName(ownerId) ?: "Host" }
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
                            statusMessage = "Destination coordinates unavailable for ${info.name}"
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

    // Group Inspector Sheet (resolved via GroupProfileRequest -> GroupProfileReply)
    selectedGroup?.let { profile ->
        val isMember = myGroups.any { it.id == profile.groupId }
        val needsFeeConfirmation = !isMember && profile.openEnrollment && profile.membershipFee > 0 && confirmJoinFeeGroupId == profile.groupId
        ThemedDialog(
            title = profile.name.ifBlank { "Group" },
            subtitle = buildString {
                append("${profile.memberCount} members · ${profile.roleCount} roles · ")
                append(if (profile.openEnrollment) "Open enrollment" else "Invite only")
                append(if (profile.membershipFee > 0) " · Fee: L$${profile.membershipFee}" else " · Free")
            },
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
                    text = profile.charter.ifBlank { "No group charter provided." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (needsFeeConfirmation) {
                    Text(
                        text = stringResource(R.string.commerce_grid_search_joining_has_a_membership_fee, profile.name, profile.membershipFee),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (profile.founderId != Messages.NULL_UUID) {
                    ThemedButton(
                        onClick = {
                            val founderId = profile.founderId
                            val founderName = host.session.knownName(founderId) ?: "Founder"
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
                                statusMessage = "Activated tag for ${profile.name}"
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
                                statusMessage = "Group chat started for ${profile.name}"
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
                                            statusMessage = if (ok) "Joined ${profile.name}" else "Could not join ${profile.name}"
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
                                Text(stringResource(R.string.commerce_grid_search_confirm_join_l, profile.membershipFee))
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
                                                statusMessage = if (ok) "Joined ${profile.name}" else "Could not join ${profile.name}"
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
                                Text(if (profile.membershipFee > 0) "Join (L$${profile.membershipFee})" else "Join Group")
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
            title = detail.name.ifBlank { "Classified" },
            subtitle = listOf(
                detail.parcelName.takeIf { it.isNotBlank() },
                detail.simName.takeIf { it.isNotBlank() },
                "L$${detail.priceForListing}",
            ).filterNotNull().joinToString(" · "),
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
                    text = detail.description.ifBlank { "No description." },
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
                            val creatorName = host.session.knownName(creatorId) ?: "Resident"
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
                    Modifier.clickable(
                        enabled = !isLoading && !secondaryIsLoading,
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
