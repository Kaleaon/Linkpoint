package app.linkpoint.viewer

import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.viewer.data.LindenLedgerStore
import app.linkpoint.viewer.data.LindenSpendGuardrailConfig
import app.linkpoint.viewer.data.SpendGuardrailMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class LindenLedgerControllerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun canonicalAccount(grid: String, hexChar: Char): String = "${grid}_${hexChar.toString().repeat(64)}"

    @Test
    fun hydratesPersistedHistoryRetainsOnDisconnectAndIsolatesAccountSwitch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val root = tempFolder.newFolder("controller_ledger")
        val store = LindenLedgerStore(root)
        val savedGuardrails = HashMap<String, LindenSpendGuardrailConfig>()

        val accountA = canonicalAccount("agni", 'a')
        val accountB = canonicalAccount("agni", 'b')

        val controller = LindenLedgerController(
            store = store,
            loadGuardrails = { savedGuardrails[it] ?: LindenSpendGuardrailConfig() },
            saveGuardrails = { key, cfg -> savedGuardrails[key] = cfg },
            scope = controllerScope,
            ioDispatcher = dispatcher,
        )

        // Bind Account A and configure spend guardrails
        controller.bindAccount(accountA)
        controllerScope.advanceUntilIdle()
        controller.updateSpendGuardrails(
            accountA,
            LindenSpendGuardrailConfig(
                dailyCapLinden = 500,
                singlePaymentThresholdLinden = 200,
                mode = SpendGuardrailMode.HARD_BLOCK,
                duplicateWindowSeconds = 45,
            ),
        )
        assertEquals(500, controller.spendGuardrails.value.dailyCapLinden)

        // Emit SENT payment, then reconcile in place to CONFIRMED
        val sent = PaymentNotice(
            id = 1L,
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.SENT,
            targetId = UUID.randomUUID(),
            targetName = "Vendor A",
            isResident = false,
            amount = 120,
            timestampMs = 1_700_000_000_000L,
        )
        controller.onSessionNoticesChanged(accountA, listOf(sent))
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.ledgerEntries.value.size)
        assertEquals(PaymentStatus.SENT, controller.ledgerEntries.value.first().status)

        val confirmed = sent.copy(status = PaymentStatus.CONFIRMED, balanceAfter = 880)
        controller.onSessionNoticesChanged(accountA, listOf(confirmed))
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.ledgerEntries.value.size)
        assertEquals(PaymentStatus.CONFIRMED, controller.ledgerEntries.value.first().status)
        assertEquals(1, store.loadAll(accountA).size)

        // Simulate disconnect (session.paymentNotices resets to emptyList)
        controller.onSessionNoticesChanged(accountA, emptyList())
        controllerScope.advanceUntilIdle()
        assertEquals("Persisted history must survive disconnect", 1, controller.ledgerEntries.value.size)
        assertTrue(controller.currentSessionNoticeIds.value.isEmpty())

        // Switch to Account B: Account A's receipts and guardrails must not leak
        controller.bindAccount(accountB)
        controllerScope.advanceUntilIdle()
        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertEquals(0, controller.spendGuardrails.value.dailyCapLinden)

        // Record a receipt on Account B
        val noticeB = PaymentNotice(
            id = 1L,
            direction = PaymentDirection.INCOMING,
            status = PaymentStatus.RECEIVED,
            targetId = UUID.randomUUID(),
            targetName = "Payer B",
            isResident = true,
            amount = 75,
            timestampMs = 1_700_000_010_000L,
        )
        controller.onSessionNoticesChanged(accountB, listOf(noticeB))
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.ledgerEntries.value.size)

        // Switch back to Account A and verify hydration restores Account A's persisted record & guardrails
        controller.bindAccount(accountA)
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.ledgerEntries.value.size)
        assertEquals("Vendor A", controller.ledgerEntries.value.first().targetName)
        assertEquals(PaymentStatus.CONFIRMED, controller.ledgerEntries.value.first().status)
        assertEquals(500, controller.spendGuardrails.value.dailyCapLinden)

        // Clear history for Account A leaves Account B untouched
        controller.clearHistory(accountA)
        controllerScope.advanceUntilIdle()
        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertEquals(1, store.loadAll(accountB).size)
    }
}
