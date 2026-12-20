package app.linkpoint.viewer.net

/**
 * User-configurable activation policy for Linkpoint's adaptive cellular data saver.
 */
enum class CellularDataSaverMode(
    val key: String,
) {
    /** Never apply automatic cellular texture, preloader, or parcel audio throttling. */
    OFF(key = "off"),

    /** Automatically engage data saving whenever the active Android network is metered. */
    AUTO_ON_METERED(key = "auto_on_metered"),

    /** Keep data saving active even on unmetered Wi-Fi networks. */
    ALWAYS_ON(key = "always_on"),
    ;

    companion object {
        val DEFAULT: CellularDataSaverMode = AUTO_ON_METERED

        fun byKey(key: String?): CellularDataSaverMode = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Texture decode dimension cap preset applied while Cellular Data Saver is active.
 */
enum class CellularDataSaverPreset(
    val key: String,
    /** Maximum texture decode dimension (in pixels) while data saver is active. */
    val maxTextureDimension: Int,
) {
    /** Balanced clarity and cellular savings: caps texture decoding at 512 px. */
    BALANCED(key = "balanced", maxTextureDimension = 512),

    /** Strict cellular savings: caps texture decoding at 256 px. */
    STRICT(key = "strict", maxTextureDimension = 256),
    ;

    companion object {
        val DEFAULT: CellularDataSaverPreset = BALANCED

        fun byKey(key: String?): CellularDataSaverPreset = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Pure, JVM-testable policy rules for resolving effective Cellular Data Saver runtime overrides
 * without mutating saved user Wi-Fi preferences.
 */
object CellularDataSaverPolicy {
    const val BYTES_PER_MIB: Long = 1024L * 1024L
    const val MAX_BUDGET_MB: Int = 10_000
    const val DEFAULT_FOREGROUND_POLL_INTERVAL_MS: Long = 15_000L
    const val DEFAULT_BACKGROUND_POLL_INTERVAL_MS: Long = 60_000L

    /** Quick-pick session budget thresholds in MB (`0` disables budget warnings). */
    val BUDGET_OPTIONS_MB: List<Int> = listOf(0, 100, 250, 500, 1000)

    fun isActive(
        mode: CellularDataSaverMode,
        isMeteredNetwork: Boolean,
    ): Boolean = when (mode) {
        CellularDataSaverMode.OFF -> false
        CellularDataSaverMode.AUTO_ON_METERED -> isMeteredNetwork
        CellularDataSaverMode.ALWAYS_ON -> true
    }

    /**
     * Resolves the runtime texture decode ceiling without overwriting [savedDimension].
     * Never raises the user's saved Wi-Fi cap above what they already configured.
     */
    fun effectiveMaxTextureDimension(
        savedDimension: Int,
        saverActive: Boolean,
        preset: CellularDataSaverPreset,
    ): Int = if (saverActive) {
        minOf(savedDimension, preset.maxTextureDimension)
    } else {
        savedDimension
    }

    /**
     * Suspends predictive texture preloading while Cellular Data Saver is active and restores
     * [savedEnabled] when returning to an unmetered network or disabling data saver.
     */
    fun effectivePredictivePreloading(
        savedEnabled: Boolean,
        saverActive: Boolean,
    ): Boolean = savedEnabled && !saverActive

    fun clampBudgetMb(budgetMb: Int): Int = budgetMb.coerceIn(0, MAX_BUDGET_MB)

    fun bytesToMegabytes(bytes: Long): Double = bytes.coerceAtLeast(0L).toDouble() / BYTES_PER_MIB.toDouble()

    fun isBudgetExceeded(
        meteredSessionBytes: Long,
        budgetMb: Int,
    ): Boolean {
        if (budgetMb <= 0) return false
        return meteredSessionBytes >= budgetMb.toLong() * BYTES_PER_MIB
    }

    /**
     * Resolves the periodic metered traffic polling interval in milliseconds, or `null` when
     * periodic polling should be suspended (unmetered network, inactive session, or backgrounded
     * with no cellular data budget).
     */
    fun resolveTrafficPollIntervalMs(
        isMetered: Boolean,
        isSessionActive: Boolean,
        isForeground: Boolean,
        budgetMb: Int,
        foregroundIntervalMs: Long = DEFAULT_FOREGROUND_POLL_INTERVAL_MS,
        backgroundIntervalMs: Long = DEFAULT_BACKGROUND_POLL_INTERVAL_MS,
    ): Long? {
        if (!isMetered || !isSessionActive) return null
        if (isForeground) return foregroundIntervalMs
        return if (budgetMb > 0) backgroundIntervalMs else null
    }
}
