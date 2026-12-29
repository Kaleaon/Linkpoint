package app.linkpoint.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.GroupAccountDetailEntry
import app.linkpoint.core.model.GroupAccountDetails
import app.linkpoint.core.model.GroupAccountSummary
import app.linkpoint.core.model.GroupAccountTransaction
import app.linkpoint.core.model.GroupAccountTransactions
import app.linkpoint.core.model.GroupAccountingState
import app.linkpoint.core.model.GroupAccountingSubView
import app.linkpoint.core.model.GroupContributionResult
import app.linkpoint.core.model.GroupParcelInfo
import app.linkpoint.core.model.GroupParcelsState
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GroupLandAndMoneyTabRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

    @Test
    fun landAndMoneyTabNavigationRendersTabContent() {
        var selectedTabId by mutableStateOf("overview")
        val tabs = listOf(
            SubViewEntry("overview", "Overview"),
            SubViewEntry("notices", "Notices"),
            SubViewEntry("members", "Members"),
            SubViewEntry("roles", "Roles"),
            SubViewEntry("bans", "Bans"),
            SubViewEntry("land_and_money", "Land & L$"),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                if (selectedTabId != "land_and_money") {
                    ThemedSegmentedSubViewBar(
                        entries = tabs,
                        selectedId = selectedTabId,
                        onSelect = { selectedTabId = it },
                        hideOnLcars = false,
                        scrollable = true,
                        testTagProvider = { "group_tab_${it.id}" },
                    )
                } else {
                    GroupLandAndMoneyTab(
                        groupId = groupId,
                        personalContribution = 1024,
                        totalContributed = 4608,
                        parcelsState = GroupParcelsState(groupId = groupId, hasReceivedReply = true, complete = true),
                        accountingState = GroupAccountingState(groupId = groupId),
                        canViewAccounting = false,
                        activeSubView = GroupAccountingSubView.PLANNING,
                        onSelectSubView = {},
                        onSelectInterval = {},
                        onApplyContribution = { GroupContributionResult.Submitted },
                        onTeleportToParcel = {},
                        onRefreshParcels = {},
                        onRefreshAccounting = {},
                    )
                }
            }
        }

        val landTab = composeRule.onNodeWithTag("group_tab_land_and_money")
        val _ = landTab.performScrollTo()
        val _ = landTab.performClick()
        composeRule.waitForIdle()

        assertEquals("land_and_money", selectedTabId)
        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").assertExists()
        val _ = composeRule.onNodeWithTag("group_land_tier_panel").assertExists()
    }

    @Test
    fun contributionValidationRejectsInvalidInputAndSubmitsValidAmount() {
        var submittedAmount: Int? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 1024,
                    totalContributed = 4608,
                    parcelsState = GroupParcelsState(
                        groupId = groupId,
                        totalLandInUse = 4096,
                        hasReceivedReply = true,
                        complete = true,
                    ),
                    accountingState = GroupAccountingState(groupId = groupId),
                    canViewAccounting = false,
                    activeSubView = GroupAccountingSubView.PLANNING,
                    onSelectSubView = {},
                    onSelectInterval = {},
                    onApplyContribution = { amount ->
                        submittedAmount = amount
                        GroupContributionResult.Submitted
                    },
                    onTeleportToParcel = {},
                    onRefreshParcels = {},
                    onRefreshAccounting = {},
                )
            }
        }

        val input = composeRule.onNodeWithTag("group_land_contribution_input")
        val applyButton = composeRule.onNodeWithTag("group_land_contribution_apply")
        val _ = applyButton.assertHeightIsAtLeast(48.dp)
        val _ = applyButton.assertWidthIsAtLeast(48.dp)

        input.performTextClearance()
        input.performTextInput("-512")
        val _ = applyButton.performClick()
        composeRule.waitForIdle()

        assertNull("Negative contribution must be rejected", submittedAmount)
        val _ = composeRule.onNodeWithTag("group_land_contribution_error").assertIsDisplayed()

        input.performTextClearance()
        input.performTextInput("2048")
        val _ = applyButton.performClick()
        composeRule.waitForIdle()

        assertEquals(2048, submittedAmount)
        val _ = composeRule.onNodeWithTag("group_land_contribution_status").assertIsDisplayed()
    }

    @Test
    fun parcelListRendersRowsAndInvokesTeleportWithAccessibleTouchTargets() {
        var teleportedParcel: GroupParcelInfo? = null
        val parcels = listOf(
            GroupParcelInfo(
                ownerId = groupId,
                name = "Emerald Plaza",
                actualArea = 3072,
                simName = "Caledon Oxbridge",
                globalX = 256_128f,
                globalY = 256_128f,
                globalZ = 24f,
            ),
            GroupParcelInfo(
                ownerId = groupId,
                name = "Guild Workshop",
                actualArea = 1024,
                simName = "Babbage Palisade",
                globalX = 256_200f,
                globalY = 256_100f,
                globalZ = 28f,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 1024,
                    totalContributed = 4608,
                    parcelsState = GroupParcelsState(
                        groupId = groupId,
                        parcels = parcels,
                        totalLandInUse = 4096,
                        hasReceivedReply = true,
                        complete = true,
                    ),
                    accountingState = GroupAccountingState(groupId = groupId),
                    canViewAccounting = false,
                    activeSubView = GroupAccountingSubView.PLANNING,
                    onSelectSubView = {},
                    onSelectInterval = {},
                    onApplyContribution = { GroupContributionResult.Submitted },
                    onTeleportToParcel = { teleportedParcel = it },
                    onRefreshParcels = {},
                    onRefreshAccounting = {},
                )
            }
        }

        val _ = composeRule.onNodeWithText("Emerald Plaza").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Guild Workshop").assertIsDisplayed()
        val teleportButton = composeRule.onNodeWithTag("group_land_parcel_teleport_0")
        val _ = teleportButton.assertHeightIsAtLeast(48.dp)
        val _ = teleportButton.assertWidthIsAtLeast(48.dp)
        val _ = teleportButton.performClick()
        composeRule.waitForIdle()

        assertEquals("Emerald Plaza", teleportedParcel?.name)
        assertEquals("Caledon Oxbridge", teleportedParcel?.simName)
    }

    @Test
    fun unloadedValuesRenderEmDashFallbacksAndPlanningEmptyStateWithRefresh() {
        var refreshCount = 0
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 0,
                    totalContributed = null,
                    parcelsState = GroupParcelsState(
                        groupId = groupId,
                        parcels = emptyList(),
                        loading = false,
                        hasReceivedReply = false,
                    ),
                    accountingState = GroupAccountingState(
                        groupId = groupId,
                        summary = null,
                        loadingSummary = false,
                    ),
                    canViewAccounting = true,
                    activeSubView = GroupAccountingSubView.PLANNING,
                    onSelectSubView = {},
                    onSelectInterval = {},
                    onApplyContribution = { GroupContributionResult.Submitted },
                    onTeleportToParcel = {},
                    onRefreshParcels = {},
                    onRefreshAccounting = { refreshCount++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_land_metric_in_use").assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("group_land_metric_contributed").assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("group_land_metric_available").assertTextContains("—", substring = true)
        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").performScrollToKey("grp_land_accounting_card_$groupId")
        val _ = composeRule.onNodeWithTag("group_accounting_planning_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("group_accounting_planning_table").assertDoesNotExist()
        val _ = composeRule.onNode(
            hasText("Refresh") and hasAnyAncestor(hasTestTag("group_accounting_planning_empty")),
        ).performClick()
        composeRule.waitForIdle()
        assertEquals(1, refreshCount)
    }

    @Test
    fun missingAccountablePermissionShowsNoticeAndHidesAccountingTables() {
        var accountingSubViewRequested = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 512,
                    totalContributed = 1024,
                    parcelsState = GroupParcelsState(groupId = groupId, hasReceivedReply = true, complete = true),
                    accountingState = GroupAccountingState(groupId = groupId),
                    canViewAccounting = false,
                    activeSubView = GroupAccountingSubView.PLANNING,
                    onSelectSubView = { accountingSubViewRequested = true },
                    onSelectInterval = {},
                    onApplyContribution = { GroupContributionResult.Submitted },
                    onTeleportToParcel = {},
                    onRefreshParcels = {},
                    onRefreshAccounting = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_land_tier_panel").assertExists()
        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").performScrollToKey("grp_land_accounting_card_$groupId")
        val _ = composeRule.onNodeWithTag("group_land_accounting_permission_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("group_accounting_planning_table").assertDoesNotExist()
        composeRule.onNodeWithTag("group_accounting_subtab_planning").assertDoesNotExist()
        assertTrue(!accountingSubViewRequested)
    }

    @Test
    fun authorizedOfficerCanSwitchAccountingSubViewsAndStepIntervals() {
        var activeSubView by mutableStateOf(GroupAccountingSubView.PLANNING)
        var currentInterval by mutableIntStateOf(0)
        val summary = GroupAccountSummary(
            groupId = groupId,
            requestId = UUID.randomUUID(),
            intervalDays = 7,
            currentInterval = 0,
            startDate = "Dec 8 – Dec 14",
            balance = 12_450,
            totalCredits = 3_200,
            totalDebits = 850,
            landTaxCurrent = 90,
            parcelDirFeeCurrent = 30,
            nonExemptMembers = 100,
        )
        val details = GroupAccountDetails(
            groupId = groupId,
            requestId = UUID.randomUUID(),
            intervalDays = 7,
            currentInterval = 0,
            startDate = "Dec 8 – Dec 14",
            items = listOf(GroupAccountDetailEntry("Land & Directory Fees", -120)),
        )
        val transactions = GroupAccountTransactions(
            groupId = groupId,
            requestId = UUID.randomUUID(),
            intervalDays = 7,
            currentInterval = 0,
            startDate = "Dec 8 – Dec 14",
            items = listOf(GroupAccountTransaction("Dec 10 12:00", "Alice Resident", 5008, "Guild Crest", 450)),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 1024,
                    totalContributed = 4608,
                    parcelsState = GroupParcelsState(groupId = groupId, hasReceivedReply = true, complete = true),
                    accountingState = GroupAccountingState(
                        groupId = groupId,
                        currentInterval = currentInterval,
                        summary = summary.copy(currentInterval = currentInterval),
                        details = details.copy(currentInterval = currentInterval),
                        transactions = transactions.copy(currentInterval = currentInterval),
                    ),
                    canViewAccounting = true,
                    activeSubView = activeSubView,
                    onSelectSubView = { activeSubView = it },
                    onSelectInterval = { currentInterval = it },
                    onApplyContribution = { GroupContributionResult.Submitted },
                    onTeleportToParcel = {},
                    onRefreshParcels = {},
                    onRefreshAccounting = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").performScrollToKey("grp_land_accounting_card_$groupId")
        val _ = composeRule.onNodeWithTag("group_accounting_planning_table").assertIsDisplayed()
        val nextBtn = composeRule.onNodeWithTag("group_accounting_next_period")
        val _ = nextBtn.assertIsNotEnabled()

        val prevBtn = composeRule.onNodeWithTag("group_accounting_prev_period")
        val _ = prevBtn.assertHeightIsAtLeast(48.dp)
        val _ = prevBtn.assertWidthIsAtLeast(48.dp)
        val _ = prevBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(1, currentInterval)

        val _ = composeRule.onNodeWithTag("group_accounting_subtab_details").performClick()
        composeRule.waitForIdle()
        assertEquals(GroupAccountingSubView.DETAILS, activeSubView)
        val _ = composeRule.onNodeWithTag("group_accounting_details_list").assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("group_accounting_subtab_sales").performClick()
        composeRule.waitForIdle()
        assertEquals(GroupAccountingSubView.SALES, activeSubView)
        val _ = composeRule.onNodeWithTag("group_accounting_sales_list").assertIsDisplayed()
    }

    @Test
    fun accountingPeriodNavigationButtonsAcceptFocusWhenEnabled() {
        var currentInterval by mutableIntStateOf(1)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 1024,
                    totalContributed = 4608,
                    parcelsState = GroupParcelsState(groupId = groupId, hasReceivedReply = true, complete = true),
                    accountingState = GroupAccountingState(
                        groupId = groupId,
                        currentInterval = currentInterval,
                    ),
                    canViewAccounting = true,
                    activeSubView = GroupAccountingSubView.PLANNING,
                    onSelectSubView = {},
                    onSelectInterval = { currentInterval = it },
                    onApplyContribution = { GroupContributionResult.Submitted },
                    onTeleportToParcel = {},
                    onRefreshParcels = {},
                    onRefreshAccounting = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").performScrollToKey("grp_land_accounting_card_$groupId")

        val prevBtn = composeRule.onNodeWithTag("group_accounting_prev_period")
        val _ = prevBtn.assertIsDisplayed()
        val _ = prevBtn.assertWidthIsAtLeast(48.dp)
        val _ = prevBtn.assertHeightIsAtLeast(48.dp)
        val _ = prevBtn.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        val _ = prevBtn.assertIsFocused()

        val nextBtn = composeRule.onNodeWithTag("group_accounting_next_period")
        val _ = nextBtn.assertIsDisplayed()
        val _ = nextBtn.assertWidthIsAtLeast(48.dp)
        val _ = nextBtn.assertHeightIsAtLeast(48.dp)
        val _ = nextBtn.performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        val _ = nextBtn.assertIsFocused()

        val _ = nextBtn.performClick()
        composeRule.waitForIdle()
        assertEquals(0, currentInterval)
    }

    @Test
    fun offlineContributionShowsConnectionErrorInErrorColorWithAssertiveLiveRegion() {
        var expectedErrorColor = Color.Unspecified

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                expectedErrorColor = MaterialTheme.colorScheme.error
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 1024,
                    totalContributed = 4608,
                    parcelsState = GroupParcelsState(groupId = groupId, hasReceivedReply = true, complete = true),
                    accountingState = GroupAccountingState(groupId = groupId),
                    canViewAccounting = false,
                    activeSubView = GroupAccountingSubView.PLANNING,
                    onSelectSubView = {},
                    onSelectInterval = {},
                    onApplyContribution = { GroupContributionResult.NotConnected },
                    onTeleportToParcel = {},
                    onRefreshParcels = {},
                    onRefreshAccounting = {},
                )
            }
        }

        val input = composeRule.onNodeWithTag("group_land_contribution_input")
        val applyButton = composeRule.onNodeWithTag("group_land_contribution_apply")
        input.performTextClearance()
        input.performTextInput("2048")
        val _ = applyButton.performClick()
        composeRule.waitForIdle()

        val errorNode = composeRule.onNodeWithTag("group_land_contribution_error")
        val _ = errorNode.assertIsDisplayed()
        val _ = errorNode.assertTextContains("Not connected to simulator", substring = true)
        composeRule.onNodeWithTag("group_land_contribution_status").assertDoesNotExist()

        val semanticsNode = errorNode.fetchSemanticsNode()
        assertEquals(LiveRegionMode.Assertive, semanticsNode.config[SemanticsProperties.LiveRegion])
        val layoutResults = mutableListOf<TextLayoutResult>()
        val _ = semanticsNode.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layoutResults)
        assertTrue(layoutResults.isNotEmpty())
        assertEquals(expectedErrorColor, layoutResults.first().layoutInput.style.color)
    }

    @Test
    fun staleIntervalSnapshotsAreIgnoredForHeaderLoadingAndErrorsAcrossSubViews() {
        var activeSubView by mutableStateOf(GroupAccountingSubView.DETAILS)
        var accountingState by mutableStateOf(
            GroupAccountingState(
                groupId = groupId,
                currentInterval = 1,
                summary = GroupAccountSummary(
                    groupId = groupId,
                    requestId = UUID.randomUUID(),
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "Stale Week 0",
                    balance = 9999,
                    totalCredits = 500,
                    totalDebits = 100,
                ),
                details = GroupAccountDetails(
                    groupId = groupId,
                    requestId = UUID.randomUUID(),
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "Stale Week 0",
                    items = listOf(GroupAccountDetailEntry("Stale Land Tax", -90)),
                ),
                transactions = GroupAccountTransactions(
                    groupId = groupId,
                    requestId = UUID.randomUUID(),
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "Stale Week 0",
                    items = listOf(GroupAccountTransaction("10:00", "Alice", 5008, "Stale Item", 250)),
                ),
                loadingDetails = true,
                loadingTransactions = true,
            ),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupLandAndMoneyTab(
                    groupId = groupId,
                    personalContribution = 1024,
                    totalContributed = 4608,
                    parcelsState = GroupParcelsState(groupId = groupId, hasReceivedReply = true, complete = true),
                    accountingState = accountingState,
                    canViewAccounting = true,
                    activeSubView = activeSubView,
                    onSelectSubView = { activeSubView = it },
                    onSelectInterval = {},
                    onApplyContribution = { GroupContributionResult.Submitted },
                    onTeleportToParcel = {},
                    onRefreshParcels = {},
                    onRefreshAccounting = {},
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").performScrollToKey("grp_land_accounting_card_$groupId")
        composeRule.mainClock.advanceTimeByFrame()

        // Details shows loading and "1 wk ago" instead of stale week 0 date/rows
        val _ = composeRule.onNodeWithTag("group_accounting_period_label").assertTextContains("1 wk ago", substring = true)
        val _ = composeRule.onNodeWithTag("group_accounting_details_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("group_accounting_details_list").assertDoesNotExist()

        // Details error shows even though stale week 0 snapshot is still present
        accountingState = accountingState.copy(loadingDetails = false, detailsError = "Details timed out")
        composeRule.mainClock.advanceTimeBy(50L)
        val _ = composeRule.onNodeWithTag("group_accounting_details_error").assertIsDisplayed()
        val _ = composeRule.onNode(
            hasText("Details timed out") and hasAnyAncestor(hasTestTag("group_accounting_details_error")),
        ).assertExists()

        // Sales shows loading even though stale week 0 snapshot is present
        activeSubView = GroupAccountingSubView.SALES
        composeRule.mainClock.advanceTimeBy(50L)
        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").performScrollToKey("grp_land_accounting_card_$groupId")
        composeRule.mainClock.advanceTimeBy(50L)
        val _ = composeRule.onNodeWithTag("group_accounting_period_label").assertTextContains("1 wk ago", substring = true)
        val _ = composeRule.onNodeWithTag("group_accounting_sales_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("group_accounting_sales_list").assertDoesNotExist()

        // Sales error shows independently of detailsError
        accountingState = accountingState.copy(loadingTransactions = false, transactionsError = "Sales timed out")
        composeRule.mainClock.advanceTimeBy(50L)
        val _ = composeRule.onNodeWithTag("group_accounting_sales_error").assertIsDisplayed()
        val _ = composeRule.onNode(
            hasText("Sales timed out") and hasAnyAncestor(hasTestTag("group_accounting_sales_error")),
        ).assertExists()

        // Planning ignores stale week 0 summary and shows empty state with Refresh
        activeSubView = GroupAccountingSubView.PLANNING
        composeRule.mainClock.advanceTimeBy(50L)
        val _ = composeRule.onNodeWithTag("group_land_and_money_tab").performScrollToKey("grp_land_accounting_card_$groupId")
        composeRule.mainClock.advanceTimeBy(50L)
        val _ = composeRule.onNodeWithTag("group_accounting_planning_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("group_accounting_planning_table").assertDoesNotExist()
    }
}
