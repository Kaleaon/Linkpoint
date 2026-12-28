package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.LindenSpendGuardrailConfig
import app.linkpoint.viewer.data.SpendGuardrailMode
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h900dp", application = TestLinkpointApp::class)
class BalanceAndPaymentsDialogComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun reflectStateFlow(app: TestLinkpointApp): MutableStateFlow<ConnectionState> {
        val field = app.host.session.javaClass.getDeclaredField("_state").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        return field.get(app.host.session) as MutableStateFlow<ConnectionState>
    }

    private fun reflectBalanceFlow(app: TestLinkpointApp): MutableStateFlow<Int?> {
        val field = app.host.session.javaClass.getDeclaredField("_balance").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        return field.get(app.host.session) as MutableStateFlow<Int?>
    }

    private fun reflectBalanceReplySequenceFlow(app: TestLinkpointApp): MutableStateFlow<Long> {
        val field = app.host.session.javaClass.getDeclaredField("_balanceReplySequence").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        return field.get(app.host.session) as MutableStateFlow<Long>
    }

    @Test
    fun persistedLedgerEntriesRenderEvenWhenSessionNoticesAreEmpty() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val accountKey = app.host.activeAccountKey()
        val now = System.currentTimeMillis()
        val persistedNotice = PaymentNotice(
            id = 42L,
            targetId = UUID.randomUUID(),
            targetName = "Harbor Boutique",
            amount = 175,
            direction = PaymentDirection.OUTGOING,
            isResident = false,
            status = PaymentStatus.CONFIRMED,
            timestampMs = now - 60_000L,
        )
        // Persist a transfer and then simulate a disconnect/reconnect where session notices reset to empty.
        app.host.lindenLedger.onSessionNoticesChanged(accountKey, listOf(persistedNotice))
        app.host.lindenLedger.onSessionNoticesChanged(accountKey, emptyList())
        assertTrue(app.host.session.paymentNotices.value.isEmpty())
        assertTrue(app.host.lindenLedger.ledgerEntries.value.any { it.targetName == "Harbor Boutique" })

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BalanceAndPaymentsDialog(
                    host = app.host,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("balance_dialog_notices_list").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Harbor Boutique", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("balance_dialog_empty_notices").assertDoesNotExist()
    }

    @Test
    fun guardrailSummaryShowsModeAndDailyProgressAndOpensConfigDialog() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val accountKey = app.host.activeAccountKey()
        val now = System.currentTimeMillis()
        app.host.lindenLedger.onSessionNoticesChanged(
            accountKey,
            listOf(
                PaymentNotice(
                    id = 101L,
                    targetId = UUID.randomUUID(),
                    targetName = "Mesh Foundry",
                    amount = 200,
                    direction = PaymentDirection.OUTGOING,
                    isResident = false,
                    status = PaymentStatus.CONFIRMED,
                    timestampMs = now - 5_000L,
                ),
            ),
        )
        app.host.updateLindenSpendGuardrails(
            LindenSpendGuardrailConfig(
                dailyCapLinden = 500,
                singlePaymentThresholdLinden = 250,
                mode = SpendGuardrailMode.HARD_BLOCK,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BalanceAndPaymentsDialog(
                    host = app.host,
                    onDismiss = {},
                )
            }
        }

        val hardBlockLabel = app.getString(R.string.transactions_guardrails_mode_hard)
        val _ = composeRule.onNodeWithTag("balance_dialog_guardrails_card").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("balance_dialog_guardrails_mode")
            .assertIsDisplayed()
            .assertTextContains(hardBlockLabel, substring = true)
        val _ = composeRule.onNodeWithTag("balance_dialog_guardrails_progress")
            .assertIsDisplayed()
            .assertTextContains("200", substring = true)
            .assertTextContains("500", substring = true)

        val _ = composeRule.onNodeWithTag("balance_dialog_guardrails_button").performClick()
        composeRule.waitForIdle()

        val dailyCapField = composeRule.onNodeWithTag("guardrails_daily_cap_input")
        dailyCapField.performTextClearance()
        dailyCapField.performTextInput("750")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("guardrails_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(750, app.host.lindenLedger.spendGuardrails.value.dailyCapLinden)
        val _ = composeRule.onNodeWithTag("balance_dialog_guardrails_progress")
            .assertIsDisplayed()
            .assertTextContains("750", substring = true)
    }

    @Test
    fun openTransactionsButtonInvokesCallbackWhenProvidedAndHidesWhenNull() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var openTransactionsCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BalanceAndPaymentsDialog(
                    host = app.host,
                    onDismiss = {},
                    onOpenTransactions = { openTransactionsCount++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("balance_dialog_open_transactions_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("balance_dialog_buy_l_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("balance_dialog_history_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("balance_dialog_open_transactions_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, openTransactionsCount)
    }

    @Test
    fun openTransactionsButtonIsOmittedWhenCallbackIsNull() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BalanceAndPaymentsDialog(
                    host = app.host,
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("balance_dialog_open_transactions_button").assertDoesNotExist()
    }

    @Test
    fun refreshShowsLoadingAndConfirmsWhenReplySequenceAdvancesWithUnchangedBalance() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val stateFlow = reflectStateFlow(app)
        val balanceFlow = reflectBalanceFlow(app)
        val seqFlow = reflectBalanceReplySequenceFlow(app)
        val originalState = stateFlow.value
        val originalBalance = balanceFlow.value
        var refreshCalls = 0

        stateFlow.value = ConnectionState.CONNECTED
        balanceFlow.value = 1_200
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BalanceAndPaymentsDialogContent(
                        host = app.host,
                        onDismiss = {},
                        requestRefresh = { refreshCalls++ },
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.mainClock.autoAdvance = false

            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button")
                .performSemanticsAction(SemanticsActions.OnClick)
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()

            assertEquals(2, refreshCalls)
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_loading").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button").assertIsNotEnabled()

            // Simulate simulator reply arriving with the exact same L$ balance (1,200).
            seqFlow.value += 1L
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            val confirmedText = app.getString(R.string.commerce_balance_refresh_confirmed)
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_status")
                .assertIsDisplayed()
                .assertTextContains(confirmedText)
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button").assertIsEnabled()
            assertEquals(1_200, balanceFlow.value)
        } finally {
            composeRule.mainClock.autoAdvance = true
            stateFlow.value = originalState
            balanceFlow.value = originalBalance
        }
    }

    @Test
    fun refreshShowsTimeoutErrorAfterTimeoutWindow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val stateFlow = reflectStateFlow(app)
        val originalState = stateFlow.value

        stateFlow.value = ConnectionState.CONNECTED
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BalanceAndPaymentsDialogContent(
                        host = app.host,
                        onDismiss = {},
                        requestRefresh = {},
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.mainClock.autoAdvance = false

            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button")
                .performSemanticsAction(SemanticsActions.OnClick)
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_loading").assertIsDisplayed()

            composeRule.mainClock.advanceTimeBy(LindenPaymentModalDefaults.BALANCE_REFRESH_TIMEOUT_MS + 100L)
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            val timeoutText = app.getString(R.string.commerce_balance_refresh_timeout)
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_status")
                .assertIsDisplayed()
                .assertTextContains(timeoutText)
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button").assertIsEnabled()
        } finally {
            composeRule.mainClock.autoAdvance = true
            stateFlow.value = originalState
        }
    }

    @Test
    fun refreshShowsDisconnectedErrorWhenSessionDisconnectsInFlight() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val stateFlow = reflectStateFlow(app)
        val originalState = stateFlow.value

        stateFlow.value = ConnectionState.CONNECTED
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    BalanceAndPaymentsDialogContent(
                        host = app.host,
                        onDismiss = {},
                        requestRefresh = {},
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.mainClock.autoAdvance = false

            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button")
                .performSemanticsAction(SemanticsActions.OnClick)
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_loading").assertIsDisplayed()

            stateFlow.value = ConnectionState.RECONNECTING
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            val disconnectedText = app.getString(R.string.commerce_balance_refresh_disconnected)
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_status")
                .assertIsDisplayed()
                .assertTextContains(disconnectedText)
            val _ = composeRule.onNodeWithTag("balance_reconnecting_banner").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("balance_dialog_refresh_button").assertIsNotEnabled()
        } finally {
            composeRule.mainClock.autoAdvance = true
            stateFlow.value = originalState
        }
    }
}
