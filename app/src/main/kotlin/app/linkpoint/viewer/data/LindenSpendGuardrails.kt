package app.linkpoint.viewer.data

import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Enforcement policy when a proposed L$ payment crosses a configured spend limit. */
enum class SpendGuardrailMode {
    /** Displays a prominent warning banner and requires explicit confirmation before sending. */
    SOFT_WARNING,

    /** Blocks sending the payment until the user raises or relaxes the configured spend limit. */
    HARD_BLOCK,
    ;

    companion object {
        fun fromWireName(raw: String?): SpendGuardrailMode = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SOFT_WARNING
    }
}

/**
 * Per-account L$ spend guardrail configuration persisted in [Prefs] under
 * `linden_spend_guardrails_v1_<accountScope>`.
 *
 * - [dailyCapLinden]: `0` disables the daily cap.
 * - [singlePaymentThresholdLinden]: `0` disables the single-payment threshold.
 * - [duplicateWindowSeconds]: `0` disables rapid duplicate-payment detection (default 60s).
 */
data class LindenSpendGuardrailConfig(
    val dailyCapLinden: Int = 0,
    val singlePaymentThresholdLinden: Int = 0,
    val mode: SpendGuardrailMode = SpendGuardrailMode.SOFT_WARNING,
    val duplicateWindowSeconds: Int = DEFAULT_DUPLICATE_WINDOW_SECONDS,
) {
    fun clamped(): LindenSpendGuardrailConfig = copy(
        dailyCapLinden = dailyCapLinden.coerceIn(0, MAX_LINDEN_LIMIT),
        singlePaymentThresholdLinden = singlePaymentThresholdLinden.coerceIn(0, MAX_LINDEN_LIMIT),
        duplicateWindowSeconds = duplicateWindowSeconds.coerceIn(0, MAX_DUPLICATE_WINDOW_SECONDS),
    )

    fun toJson(): String {
        val safe = clamped()
        return guardrailJson.encodeToString(
            LindenSpendGuardrailDto.serializer(),
            LindenSpendGuardrailDto(
                dailyCapLinden = safe.dailyCapLinden,
                singlePaymentThresholdLinden = safe.singlePaymentThresholdLinden,
                mode = safe.mode.name,
                duplicateWindowSeconds = safe.duplicateWindowSeconds,
            ),
        )
    }

    companion object {
        const val DEFAULT_DUPLICATE_WINDOW_SECONDS = 60
        const val MAX_DUPLICATE_WINDOW_SECONDS = 3_600
        const val MAX_LINDEN_LIMIT = 10_000_000

        private val guardrailJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        @Serializable
        private data class LindenSpendGuardrailDto(
            @SerialName("daily_cap_linden")
            val dailyCapLinden: Int = 0,
            @SerialName("single_payment_threshold_linden")
            val singlePaymentThresholdLinden: Int = 0,
            @SerialName("mode")
            val mode: String = SpendGuardrailMode.SOFT_WARNING.name,
            @SerialName("duplicate_window_seconds")
            val duplicateWindowSeconds: Int = DEFAULT_DUPLICATE_WINDOW_SECONDS,
        )

        fun fromJson(raw: String?): LindenSpendGuardrailConfig {
            if (raw.isNullOrBlank()) return LindenSpendGuardrailConfig()
            return runCatching {
                val dto = guardrailJson.decodeFromString(LindenSpendGuardrailDto.serializer(), raw)
                LindenSpendGuardrailConfig(
                    dailyCapLinden = dto.dailyCapLinden,
                    singlePaymentThresholdLinden = dto.singlePaymentThresholdLinden,
                    mode = SpendGuardrailMode.fromWireName(dto.mode),
                    duplicateWindowSeconds = dto.duplicateWindowSeconds,
                ).clamped()
            }.getOrElse { LindenSpendGuardrailConfig() }
        }
    }
}

/** Result of evaluating a proposed L$ payment against daily spend limits and recent outgoing receipts. */
data class SpendGuardrailEvaluation(
    val todayOutflowLinden: Int,
    val projectedDailyOutflowLinden: Int,
    val dailyCapLinden: Int,
    val singlePaymentThresholdLinden: Int,
    val exceedsDailyCap: Boolean,
    val exceedsSinglePaymentThreshold: Boolean,
    val recentDuplicate: PaymentNotice?,
    val mode: SpendGuardrailMode,
) {
    /** True when the configured limit mode forbids sending the payment outright. */
    val isHardBlocked: Boolean
        get() = mode == SpendGuardrailMode.HARD_BLOCK && (exceedsDailyCap || exceedsSinglePaymentThreshold)

    /** True when the user must explicitly acknowledge a spend limit or duplicate-payment warning. */
    val requiresExplicitConfirmation: Boolean
        get() = !isHardBlocked && (exceedsDailyCap || exceedsSinglePaymentThreshold || recentDuplicate != null)

    val hasAnyAlert: Boolean
        get() = isHardBlocked || requiresExplicitConfirmation
}

/** Pure, deterministic evaluator for daily L$ spend totals, limit guardrails, and duplicate alerts. */
object LindenSpendGuardrailEvaluator {
    /**
     * Computes today's cumulative outgoing L$ spend in [zoneId], strictly excluding [PaymentStatus.FAILED]
     * entries and non-outgoing notices.
     */
    fun computeTodayOutflow(
        notices: List<PaymentNotice>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Int {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        var total = 0L
        for (notice in notices) {
            if (notice.direction != PaymentDirection.OUTGOING) continue
            if (notice.status == PaymentStatus.FAILED) continue
            val noticeDate = Instant.ofEpochMilli(notice.timestampMs).atZone(zoneId).toLocalDate()
            if (noticeDate == today) {
                total += notice.amount.coerceAtLeast(0).toLong()
            }
        }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Returns the most recent outgoing non-failed [PaymentNotice] matching [targetId] (or [targetName]
     * when UUID is unavailable) and [amount] within [windowSeconds] of [nowMs], or `null` if none.
     */
    fun findRecentDuplicate(
        notices: List<PaymentNotice>,
        targetId: UUID?,
        targetName: String,
        amount: Int,
        windowSeconds: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): PaymentNotice? {
        if (windowSeconds <= 0 || amount <= 0) return null
        val windowMs = windowSeconds.toLong() * 1_000L
        val cleanName = targetName.trim()
        var best: PaymentNotice? = null
        for (notice in notices) {
            if (notice.direction != PaymentDirection.OUTGOING) continue
            if (notice.status == PaymentStatus.FAILED) continue
            if (notice.amount != amount) continue
            val ageMs = nowMs - notice.timestampMs
            if (ageMs < 0L || ageMs > windowMs) continue
            val sameTarget = when {
                targetId != null && notice.targetId != null -> notice.targetId == targetId

                cleanName.isNotEmpty() && notice.targetName.isNotBlank() ->
                    notice.targetName.trim().equals(cleanName, ignoreCase = true)

                else -> false
            }
            if (!sameTarget) continue
            if (best == null || notice.timestampMs > best.timestampMs) {
                best = notice
            }
        }
        return best
    }

    fun evaluate(
        amount: Int,
        targetId: UUID?,
        targetName: String,
        ledger: List<PaymentNotice>,
        config: LindenSpendGuardrailConfig,
        checkDuplicate: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): SpendGuardrailEvaluation {
        val safeConfig = config.clamped()
        val safeAmount = amount.coerceAtLeast(0)
        val todayOutflow = computeTodayOutflow(ledger, nowMs = nowMs, zoneId = zoneId)
        val projected = (todayOutflow.toLong() + safeAmount.toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        val exceedsDaily = safeConfig.dailyCapLinden > 0 &&
            safeAmount > 0 &&
            projected > safeConfig.dailyCapLinden
        val exceedsSingle = safeConfig.singlePaymentThresholdLinden > 0 &&
            safeAmount >= safeConfig.singlePaymentThresholdLinden
        val duplicate = if (checkDuplicate) {
            findRecentDuplicate(
                notices = ledger,
                targetId = targetId,
                targetName = targetName,
                amount = safeAmount,
                windowSeconds = safeConfig.duplicateWindowSeconds,
                nowMs = nowMs,
            )
        } else {
            null
        }
        return SpendGuardrailEvaluation(
            todayOutflowLinden = todayOutflow,
            projectedDailyOutflowLinden = projected,
            dailyCapLinden = safeConfig.dailyCapLinden,
            singlePaymentThresholdLinden = safeConfig.singlePaymentThresholdLinden,
            exceedsDailyCap = exceedsDaily,
            exceedsSinglePaymentThreshold = exceedsSingle,
            recentDuplicate = duplicate,
            mode = safeConfig.mode,
        )
    }
}
