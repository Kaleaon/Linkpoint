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

    @Test
    fun resetClearsMemoryCancelsInFlightHydrationAndIgnoresPostResetEmptyNotices() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val root = tempFolder.newFolder("controller_reset")
        val store = LindenLedgerStore(root)
        val guardrailsA = LindenSpendGuardrailConfig(
            dailyCapLinden = 750,
            singlePaymentThresholdLinden = 150,
            mode = SpendGuardrailMode.HARD_BLOCK,
            duplicateWindowSeconds = 60,
        )
        val savedGuardrails = hashMapOf<String, LindenSpendGuardrailConfig>()
        var loadGuardrailsCalls = 0

        val accountA = canonicalAccount("agni", 'c')
        savedGuardrails[accountA] = guardrailsA

        val persistedNotice = PaymentNotice(
            id = 10L,
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.CONFIRMED,
            targetId = UUID.randomUUID(),
            targetName = "Persisted Vendor",
            isResident = false,
            amount = 90,
            timestampMs = 1_700_000_100_000L,
        )
        val _ = store.upsert(
            accountA,
            app.linkpoint.viewer.data.LindenLedgerRecord.fromPaymentNotice("prev_10", persistedNotice),
        )

        val controller = LindenLedgerController(
            store = store,
            loadGuardrails = { key ->
                loadGuardrailsCalls++
                savedGuardrails[key] ?: LindenSpendGuardrailConfig()
            },
            saveGuardrails = { key, cfg -> savedGuardrails[key] = cfg },
            scope = controllerScope,
            ioDispatcher = dispatcher,
        )

        // Start hydration, then reset before hydration completes so in-flight job is canceled.
        controller.bindAccount(accountA)
        assertEquals(guardrailsA, controller.spendGuardrails.value)
        controller.reset()
        controllerScope.advanceUntilIdle()

        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertTrue(controller.currentSessionNoticeIds.value.isEmpty())
        assertEquals(LindenSpendGuardrailConfig(), controller.spendGuardrails.value)

        // Bind and populate active session notices, then reset.
        controller.bindAccount(accountA)
        controllerScope.advanceUntilIdle()
        controller.onSessionNoticesChanged(accountA, listOf(persistedNotice.copy(id = 11L, targetName = "Live Vendor")))
        controllerScope.advanceUntilIdle()
        assertEquals(2, controller.ledgerEntries.value.size)
        assertEquals(setOf(11L), controller.currentSessionNoticeIds.value)
        assertEquals(guardrailsA, controller.spendGuardrails.value)

        controller.reset()
        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertTrue(controller.currentSessionNoticeIds.value.isEmpty())
        assertEquals(LindenSpendGuardrailConfig(), controller.spendGuardrails.value)

        // Empty session notice emission after reset must not re-bind or reload guardrails.
        val callsBeforeEmptyNotice = loadGuardrailsCalls
        controller.onSessionNoticesChanged(accountA, emptyList())
        controllerScope.advanceUntilIdle()
        assertEquals(callsBeforeEmptyNotice, loadGuardrailsCalls)
        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertEquals(LindenSpendGuardrailConfig(), controller.spendGuardrails.value)

        // Re-binding later still restores durable history and guardrails cleanly.
        controller.bindAccount(accountA)
        controllerScope.advanceUntilIdle()
        assertEquals(2, controller.ledgerEntries.value.size)
        assertEquals(guardrailsA, controller.spendGuardrails.value)
    }

    @Test
    fun clearGridEvictsMatchingMemoryAndDiskWhilePreservingOtherGrids() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val root = tempFolder.newFolder("controller_clear_grid")
        val store = LindenLedgerStore(root)
        val customGridKey = "craft-grid-1234567890abcdef"
        val accountCustom = canonicalAccount(customGridKey, 'd')
        val accountAgni = canonicalAccount("agni", 'e')

        val customGuardrails = LindenSpendGuardrailConfig(dailyCapLinden = 400)
        val agniGuardrails = LindenSpendGuardrailConfig(dailyCapLinden = 900)
        val savedGuardrails = hashMapOf(
            accountCustom to customGuardrails,
            accountAgni to agniGuardrails,
        )

        val customNotice = PaymentNotice(
            id = 1L,
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.CONFIRMED,
            targetId = UUID.randomUUID(),
            targetName = "Custom Vendor",
            isResident = false,
            amount = 50,
            timestampMs = 1_700_000_200_000L,
        )
        val agniNotice = customNotice.copy(id = 2L, targetName = "Agni Vendor", amount = 80)
        val _ = store.upsert(
            accountCustom,
            app.linkpoint.viewer.data.LindenLedgerRecord.fromPaymentNotice("custom_1", customNotice),
        )
        val _ = store.upsert(
            accountAgni,
            app.linkpoint.viewer.data.LindenLedgerRecord.fromPaymentNotice("agni_2", agniNotice),
        )

        val controller = LindenLedgerController(
            store = store,
            loadGuardrails = { savedGuardrails[it] ?: LindenSpendGuardrailConfig() },
            saveGuardrails = { key, cfg -> savedGuardrails[key] = cfg },
            scope = controllerScope,
            ioDispatcher = dispatcher,
        )

        // Active account on deleted custom grid is evicted from memory and disk, canceling in-flight hydration.
        controller.bindAccount(accountCustom)
        controller.clearGrid(customGridKey)
        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertTrue(controller.currentSessionNoticeIds.value.isEmpty())
        assertEquals(LindenSpendGuardrailConfig(), controller.spendGuardrails.value)

        controllerScope.advanceUntilIdle()
        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertTrue(store.loadAll(accountCustom).isEmpty())
        assertEquals(1, store.loadAll(accountAgni).size)

        // Deleting an unrelated custom grid keeps Agni's active in-memory state intact.
        controller.bindAccount(accountAgni)
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.ledgerEntries.value.size)
        assertEquals(agniGuardrails, controller.spendGuardrails.value)

        controller.clearGrid(customGridKey)
        assertEquals(1, controller.ledgerEntries.value.size)
        assertEquals(agniGuardrails, controller.spendGuardrails.value)
        assertEquals(1, store.loadAll(accountAgni).size)
    }

    @Test
    fun clearAccountEvictsMatchingMemorySynchronouslyAndDeletesDiskAsynchronously() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val root = tempFolder.newFolder("controller_clear_account")
        val store = LindenLedgerStore(root)
        val accountA = canonicalAccount("agni", '1')
        val accountB = canonicalAccount("agni", '2')

        val guardrailsA = LindenSpendGuardrailConfig(dailyCapLinden = 300)
        val guardrailsB = LindenSpendGuardrailConfig(dailyCapLinden = 600)
        val savedGuardrails = hashMapOf(
            accountA to guardrailsA,
            accountB to guardrailsB,
        )

        val controller = LindenLedgerController(
            store = store,
            loadGuardrails = { savedGuardrails[it] ?: LindenSpendGuardrailConfig() },
            saveGuardrails = { key, cfg -> savedGuardrails[key] = cfg },
            scope = controllerScope,
            ioDispatcher = dispatcher,
        )

        val noticeA = PaymentNotice(
            id = 1L,
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.CONFIRMED,
            targetId = UUID.randomUUID(),
            targetName = "Vendor A",
            isResident = false,
            amount = 40,
            timestampMs = 1_700_000_300_000L,
        )
        val noticeB = noticeA.copy(id = 2L, targetName = "Vendor B", amount = 60)

        controller.bindAccount(accountA)
        controllerScope.advanceUntilIdle()
        controller.onSessionNoticesChanged(accountA, listOf(noticeA))
        controllerScope.advanceUntilIdle()

        controller.bindAccount(accountB)
        controllerScope.advanceUntilIdle()
        controller.onSessionNoticesChanged(accountB, listOf(noticeB))
        controllerScope.advanceUntilIdle()

        // Removing inactive Account A leaves active Account B intact in memory and on disk.
        controller.clearAccount(accountA)
        assertEquals(1, controller.ledgerEntries.value.size)
        assertEquals(guardrailsB, controller.spendGuardrails.value)
        controllerScope.advanceUntilIdle()
        assertTrue(store.loadAll(accountA).isEmpty())
        assertEquals(1, store.loadAll(accountB).size)

        // Removing active Account B clears memory synchronously before IO coroutine runs, then deletes disk.
        controller.clearAccount(accountB)
        assertTrue(controller.ledgerEntries.value.isEmpty())
        assertTrue(controller.currentSessionNoticeIds.value.isEmpty())
        assertEquals(LindenSpendGuardrailConfig(), controller.spendGuardrails.value)
        assertEquals("Disk cleanup should be dispatched asynchronously", 1, store.loadAll(accountB).size)

        controllerScope.advanceUntilIdle()
        assertTrue(store.loadAll(accountB).isEmpty())
    }
}
