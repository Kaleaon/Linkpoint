package app.linkpoint.viewer

import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PaymentValidationResult
import app.linkpoint.viewer.data.LindenSpendGuardrailConfig
import app.linkpoint.viewer.data.LindenSpendGuardrailEvaluator
import app.linkpoint.viewer.data.SpendGuardrailMode
import app.linkpoint.viewer.ui.LindenPaymentModalDefaults
import app.linkpoint.viewer.ui.ObjectBuySheetLogic
import app.linkpoint.viewer.ui.PaymentModalStep
import app.linkpoint.viewer.ui.TopRecipientTotal
import app.linkpoint.viewer.ui.TransactionsLogic
import app.linkpoint.viewer.ui.TransactionsTimeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

class LindenSpendGuardrailsTest {
    private val utc = ZoneOffset.UTC
    private val baseDayStartMs = LocalDate.of(2026, 6, 15).atStartOfDay(utc).toInstant().toEpochMilli()
    private val nowMs = baseDayStartMs + 12 * 3_600_000L // 12:00:00 UTC

    private fun outgoingNotice(
        id: Long,
        amount: Int,
        timestampMs: Long,
        targetId: UUID? = UUID.randomUUID(),
        targetName: String = "Vendor",
        status: PaymentStatus = PaymentStatus.CONFIRMED,
    ): PaymentNotice = PaymentNotice(
        id = id,
        direction = PaymentDirection.OUTGOING,
        status = status,
        targetId = targetId,
        targetName = targetName,
        isResident = false,
        amount = amount,
        timestampMs = timestampMs,
    )

    @Test
    fun configRoundTripsJsonAndClampsOutOfRangeValues() {
        val raw = LindenSpendGuardrailConfig(
            dailyCapLinden = -50,
            singlePaymentThresholdLinden = 99_999_999,
            mode = SpendGuardrailMode.HARD_BLOCK,
            duplicateWindowSeconds = 9_999,
        )
        val restored = LindenSpendGuardrailConfig.fromJson(raw.toJson())
        assertEquals(0, restored.dailyCapLinden)
        assertEquals(LindenSpendGuardrailConfig.MAX_LINDEN_LIMIT, restored.singlePaymentThresholdLinden)
        assertEquals(SpendGuardrailMode.HARD_BLOCK, restored.mode)
        assertEquals(LindenSpendGuardrailConfig.MAX_DUPLICATE_WINDOW_SECONDS, restored.duplicateWindowSeconds)

        // Malformed JSON falls back to safe defaults
        assertEquals(LindenSpendGuardrailConfig(), LindenSpendGuardrailConfig.fromJson("{broken"))
    }

    @Test
    fun dailyOutflowExcludesFailedIncomingAndPriorDays() {
        val yesterdayMs = baseDayStartMs - 3_600_000L
        val notices = listOf(
            outgoingNotice(id = 1L, amount = 200, timestampMs = nowMs - 600_000L, status = PaymentStatus.CONFIRMED),
            outgoingNotice(id = 2L, amount = 150, timestampMs = nowMs - 300_000L, status = PaymentStatus.SENT),
            outgoingNotice(id = 3L, amount = 999, timestampMs = nowMs - 120_000L, status = PaymentStatus.FAILED),
            outgoingNotice(id = 4L, amount = 400, timestampMs = yesterdayMs, status = PaymentStatus.CONFIRMED),
            PaymentNotice(
                id = 5L,
                direction = PaymentDirection.INCOMING,
                status = PaymentStatus.RECEIVED,
                targetId = UUID.randomUUID(),
                targetName = "Friend",
                isResident = true,
                amount = 500,
                timestampMs = nowMs - 60_000L,
            ),
        )

        assertEquals(
            350,
            LindenSpendGuardrailEvaluator.computeTodayOutflow(notices, nowMs = nowMs, zoneId = utc),
        )
    }

    @Test
    fun softWarningAndHardBlockDailyAndSingleLimitsWorkAsExpected() {
        val ledger = listOf(
            outgoingNotice(id = 1L, amount = 400, timestampMs = nowMs - 1_000_000L),
        )
        val softConfig = LindenSpendGuardrailConfig(
            dailyCapLinden = 500,
            singlePaymentThresholdLinden = 250,
            mode = SpendGuardrailMode.SOFT_WARNING,
            duplicateWindowSeconds = 60,
        )
        val softEval = LindenSpendGuardrailEvaluator.evaluate(
            amount = 150,
            targetId = UUID.randomUUID(),
            targetName = "Shop",
            ledger = ledger,
            config = softConfig,
            nowMs = nowMs,
            zoneId = utc,
        )
        assertEquals(400, softEval.todayOutflowLinden)
        assertEquals(550, softEval.projectedDailyOutflowLinden)
        assertTrue(softEval.exceedsDailyCap)
        assertFalse(softEval.exceedsSinglePaymentThreshold)
        assertFalse(softEval.isHardBlocked)
        assertTrue(softEval.requiresExplicitConfirmation)

        // Same scenario in HARD_BLOCK mode blocks outright
        val hardEval = LindenSpendGuardrailEvaluator.evaluate(
            amount = 150,
            targetId = UUID.randomUUID(),
            targetName = "Shop",
            ledger = ledger,
            config = softConfig.copy(mode = SpendGuardrailMode.HARD_BLOCK),
            nowMs = nowMs,
            zoneId = utc,
        )
        assertTrue(hardEval.isHardBlocked)
        assertFalse(hardEval.requiresExplicitConfirmation)

        // Single-payment threshold check
        val singleEval = LindenSpendGuardrailEvaluator.evaluate(
            amount = 250,
            targetId = UUID.randomUUID(),
            targetName = "Big Vendor",
            ledger = emptyList(),
            config = softConfig,
            nowMs = nowMs,
            zoneId = utc,
        )
        assertFalse(singleEval.exceedsDailyCap)
        assertTrue(singleEval.exceedsSinglePaymentThreshold)
        assertTrue(singleEval.requiresExplicitConfirmation)
    }

    @Test
    fun rapidDuplicateDetectionMatchesTargetAndAmountWithinWindowAndIgnoresFailed() {
        val targetId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val recentConfirmed = outgoingNotice(
            id = 10L,
            amount = 50,
            timestampMs = nowMs - 20_000L,
            targetId = targetId,
            targetName = "Tip Jar",
            status = PaymentStatus.CONFIRMED,
        )
        val failedAttempt = outgoingNotice(
            id = 11L,
            amount = 75,
            timestampMs = nowMs - 10_000L,
            targetId = targetId,
            targetName = "Tip Jar",
            status = PaymentStatus.FAILED,
        )
        val staleConfirmed = outgoingNotice(
            id = 12L,
            amount = 25,
            timestampMs = nowMs - 120_000L,
            targetId = targetId,
            targetName = "Tip Jar",
            status = PaymentStatus.CONFIRMED,
        )
        val ledger = listOf(recentConfirmed, failedAttempt, staleConfirmed)
        val config = LindenSpendGuardrailConfig(duplicateWindowSeconds = 60)

        // Exact match within 60s window triggers duplicate warning
        val dupEval = LindenSpendGuardrailEvaluator.evaluate(
            amount = 50,
            targetId = targetId,
            targetName = "Tip Jar",
            ledger = ledger,
            config = config,
            nowMs = nowMs,
            zoneId = utc,
        )
        assertNotNull(dupEval.recentDuplicate)
        assertEquals(10L, dupEval.recentDuplicate?.id)
        assertTrue(dupEval.requiresExplicitConfirmation)
        assertFalse(dupEval.isHardBlocked)

        // Failed payment does not trigger duplicate warning
        val failedEval = LindenSpendGuardrailEvaluator.evaluate(
            amount = 75,
            targetId = targetId,
            targetName = "Tip Jar",
            ledger = ledger,
            config = config,
            nowMs = nowMs,
            zoneId = utc,
        )
        assertNull(failedEval.recentDuplicate)
        assertFalse(failedEval.requiresExplicitConfirmation)

        // Outside 60s window does not trigger duplicate warning
        val staleEval = LindenSpendGuardrailEvaluator.evaluate(
            amount = 25,
            targetId = targetId,
            targetName = "Tip Jar",
            ledger = ledger,
            config = config,
            nowMs = nowMs,
            zoneId = utc,
        )
        assertNull(staleEval.recentDuplicate)
    }

    @Test
    fun paymentModalAndObjectBuyGateConfirmationOnGuardrails() {
        val valid = PaymentValidationResult.Valid(100)

        // LindenPaymentModalDefaults
        assertFalse(
            LindenPaymentModalDefaults.canTransmitMoneyTransfer(
                step = PaymentModalStep.CONFIRM,
                validation = valid,
                guardrailBlocked = true,
            ),
        )
        assertFalse(
            LindenPaymentModalDefaults.canTransmitMoneyTransfer(
                step = PaymentModalStep.CONFIRM,
                validation = valid,
                requiresGuardrailAck = true,
                guardrailAcknowledged = false,
            ),
        )
        assertTrue(
            LindenPaymentModalDefaults.canTransmitMoneyTransfer(
                step = PaymentModalStep.CONFIRM,
                validation = valid,
                requiresGuardrailAck = true,
                guardrailAcknowledged = true,
            ),
        )

        // ObjectBuySheetLogic
        assertFalse(
            ObjectBuySheetLogic.canConfirmPurchase(
                price = 100,
                saleType = 2,
                balance = 500,
                contentsLoaded = true,
                submitting = false,
                guardrailBlocked = true,
            ),
        )
        assertFalse(
            ObjectBuySheetLogic.canConfirmPurchase(
                price = 100,
                saleType = 2,
                balance = 500,
                contentsLoaded = true,
                submitting = false,
                requiresGuardrailAck = true,
                guardrailAcknowledged = false,
            ),
        )
        assertTrue(
            ObjectBuySheetLogic.canConfirmPurchase(
                price = 100,
                saleType = 2,
                balance = 500,
                contentsLoaded = true,
                submitting = false,
                requiresGuardrailAck = true,
                guardrailAcknowledged = true,
            ),
        )
    }

    @Test
    fun transactionsLogicFiltersTimeWindowsComputesTopRecipientsAndCsvFilename() {
        val day0 = nowMs - 1_000L
        val day5 = nowMs - 5L * 86_400_000L
        val day20 = nowMs - 20L * 86_400_000L
        val day45 = nowMs - 45L * 86_400_000L

        val notices = listOf(
            outgoingNotice(id = 1L, amount = 100, timestampMs = day0, targetName = "Vendor A"),
            outgoingNotice(id = 2L, amount = 200, timestampMs = day5, targetName = "Vendor B"),
            outgoingNotice(id = 3L, amount = 150, timestampMs = day20, targetName = "Vendor A"),
            outgoingNotice(id = 4L, amount = 50, timestampMs = day45, targetName = "Old Shop"),
            outgoingNotice(id = 5L, amount = 900, timestampMs = day0, targetName = "Vendor C", status = PaymentStatus.FAILED),
        )

        assertEquals(
            listOf(1L),
            TransactionsLogic.filterNotices(
                notices = notices,
                subView = "all",
                query = "",
                timeWindow = TransactionsTimeWindow.SESSION,
                sessionNoticeIds = setOf(1L),
                nowMs = nowMs,
                zoneId = utc,
            ).map { it.id },
        )
        assertEquals(
            listOf(1L, 5L),
            TransactionsLogic.filterNotices(
                notices = notices,
                subView = "all",
                query = "",
                timeWindow = TransactionsTimeWindow.TODAY,
                nowMs = nowMs,
                zoneId = utc,
            ).map { it.id },
        )
        assertEquals(
            listOf(1L, 2L, 5L),
            TransactionsLogic.filterNotices(
                notices = notices,
                subView = "all",
                query = "",
                timeWindow = TransactionsTimeWindow.DAYS_7,
                nowMs = nowMs,
                zoneId = utc,
            ).map { it.id },
        )
        assertEquals(
            listOf(1L, 2L, 3L, 5L),
            TransactionsLogic.filterNotices(
                notices = notices,
                subView = "all",
                query = "",
                timeWindow = TransactionsTimeWindow.DAYS_30,
                nowMs = nowMs,
                zoneId = utc,
            ).map { it.id },
        )
        assertEquals(
            5,
            TransactionsLogic.filterNotices(
                notices = notices,
                subView = "all",
                query = "",
                timeWindow = TransactionsTimeWindow.ALL,
                nowMs = nowMs,
                zoneId = utc,
            ).size,
        )

        assertEquals(300, TransactionsLogic.computeRollingDaysOutflow(notices, days = 7L, nowMs = nowMs, zoneId = utc))
        assertEquals(
            listOf(
                TopRecipientTotal(name = "Vendor A", totalOutflow = 250, count = 2),
                TopRecipientTotal(name = "Vendor B", totalOutflow = 200, count = 1),
                TopRecipientTotal(name = "Old Shop", totalOutflow = 50, count = 1),
            ),
            TransactionsLogic.computeTopRecipients(notices, limit = 5),
        )
        assertEquals(
            "linkpoint-linden-ledger-2026-06-15.csv",
            TransactionsLogic.defaultCsvFilename(nowMs = nowMs, zoneId = utc),
        )
    }
}
