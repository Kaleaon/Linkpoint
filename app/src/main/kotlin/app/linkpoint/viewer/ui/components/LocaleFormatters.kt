package app.linkpoint.viewer.ui.components

import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Stateless, locale-aware formatting helpers for user-facing Compose UI text.
 *
 * Every function resolves [Locale.getDefault] at call time (instead of caching a top-level
 * formatter) so Android per-app language switches take effect immediately without restarting
 * the process. Pass an explicit [locale] in unit tests for deterministic assertions.
 */
object LocaleFormatters {

    /** Format an [Int] with locale-appropriate grouping separators (e.g., `12,500` or `12.500`). */
    fun formatInteger(
        value: Int,
        locale: Locale = Locale.getDefault(),
    ): String = NumberFormat.getIntegerInstance(locale).format(value)

    /** Format a [Long] with locale-appropriate grouping separators. */
    fun formatInteger(
        value: Long,
        locale: Locale = Locale.getDefault(),
    ): String = NumberFormat.getIntegerInstance(locale).format(value)

    /**
     * Format a floating-point [value] with [decimals] fixed fractional digits using [locale].
     * Supply a localized [template] (default `"%s"`) so translators can control spacing and unit order.
     */
    fun formatDecimal(
        value: Double,
        decimals: Int = 2,
        template: String = "%s",
        locale: Locale = Locale.getDefault(),
    ): String {
        val formatted = String.format(locale, "%.${decimals.coerceAtLeast(0)}f", value)
        return applyTemplate(formatted, template, locale)
    }

    /** Convenience overload for [Float] values. */
    fun formatDecimal(
        value: Float,
        decimals: Int = 2,
        template: String = "%s",
        locale: Locale = Locale.getDefault(),
    ): String = formatDecimal(value.toDouble(), decimals = decimals, template = template, locale = locale)

    /**
     * Format a floating-point [value] with an explicit `+`/`-` sign and [decimals] fractional digits.
     */
    fun formatSignedDecimal(
        value: Double,
        decimals: Int = 2,
        template: String = "%s",
        locale: Locale = Locale.getDefault(),
    ): String {
        val formatted = String.format(locale, "%+.${decimals.coerceAtLeast(0)}f", value)
        return applyTemplate(formatted, template, locale)
    }

    /** Convenience overload for [Float] values. */
    fun formatSignedDecimal(
        value: Float,
        decimals: Int = 2,
        template: String = "%s",
        locale: Locale = Locale.getDefault(),
    ): String = formatSignedDecimal(value.toDouble(), decimals = decimals, template = template, locale = locale)

    /**
     * Format a decimal without grouping separators and trim trailing fractional zeros and the
     * active [locale] decimal separator (for editable numeric inputs that must round-trip cleanly).
     */
    fun formatTrimmedDecimal(
        value: Double,
        maxDecimals: Int = 2,
        locale: Locale = Locale.getDefault(),
    ): String {
        val decimalSeparator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        val raw = String.format(locale, "%.${maxDecimals.coerceAtLeast(0)}f", value)
        if (decimalSeparator !in raw) return raw
        return raw.trimEnd('0').trimEnd(decimalSeparator)
    }

    /** Format a Linden Dollar amount with locale-aware grouping separators (default `"L$ %s"`). */
    fun formatLinden(
        amount: Int,
        template: String = "L$ %s",
        locale: Locale = Locale.getDefault(),
    ): String = applyTemplate(formatInteger(amount, locale), template, locale)

    /** Format a byte count into B / KB / MB using [locale] and optional localized unit templates. */
    fun formatByteSize(
        bytes: Int,
        bytesTemplate: String = "%s B",
        kilobytesTemplate: String = "%s KB",
        megabytesTemplate: String = "%s MB",
        locale: Locale = Locale.getDefault(),
    ): String = when {
        bytes < 1024 -> applyTemplate(formatInteger(bytes, locale), bytesTemplate, locale)
        bytes < 1024 * 1024 -> formatDecimal(bytes / 1024.0, decimals = 1, template = kilobytesTemplate, locale = locale)
        else -> formatDecimal(bytes / (1024.0 * 1024.0), decimals = 2, template = megabytesTemplate, locale = locale)
    }

    /** Format a duration in seconds with [decimals] fixed fractional digits (default `"%ss"`). */
    fun formatDurationSeconds(
        seconds: Float,
        decimals: Int = 2,
        template: String = "%ss",
        locale: Locale = Locale.getDefault(),
    ): String = formatDecimal(seconds, decimals = decimals, template = template, locale = locale)

    /** Format a millisecond media playback position as `MM:SS` (or `H:MM:SS` when >= 1 hour). */
    fun formatMediaDuration(
        positionMs: Long,
        locale: Locale = Locale.getDefault(),
    ): String {
        val totalSeconds = positionMs.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(locale, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(locale, "%02d:%02d", minutes, seconds)
        }
    }

    /** Format an epoch-millisecond timestamp using the locale's [FormatStyle.MEDIUM] time style. */
    fun formatLocalizedTime(
        timestampMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = Instant.ofEpochMilli(timestampMs)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withLocale(locale))

    /** Format millimeters with 1 decimal place (default `"%s mm"`). */
    fun formatMillimeters(
        millimeters: Float,
        template: String = "%s mm",
        locale: Locale = Locale.getDefault(),
    ): String = formatDecimal(millimeters, decimals = 1, template = template, locale = locale)

    /** Format meters with 1 decimal place (default `"%s m"`). */
    fun formatMeters(
        meters: Float,
        template: String = "%s m",
        locale: Locale = Locale.getDefault(),
    ): String = formatDecimal(meters, decimals = 1, template = template, locale = locale)

    /** Format signed meters with 2 decimal places (default `"%s m"`). */
    fun formatSignedMeters(
        meters: Float,
        template: String = "%s m",
        locale: Locale = Locale.getDefault(),
    ): String = formatSignedDecimal(meters, decimals = 2, template = template, locale = locale)

    /** Format a scale/speed multiplier with 2 decimal places (default `"%sx"`). */
    fun formatMultiplier(
        multiplier: Float,
        template: String = "%sx",
        locale: Locale = Locale.getDefault(),
    ): String = formatDecimal(multiplier, decimals = 2, template = template, locale = locale)

    /** Format milliseconds with 1 decimal place (default `"%s ms"`). */
    fun formatMilliseconds(
        milliseconds: Float,
        template: String = "%s ms",
        locale: Locale = Locale.getDefault(),
    ): String = formatDecimal(milliseconds, decimals = 1, template = template, locale = locale)

    /** Format a multi-argument [pattern] using the active or supplied [locale]. */
    fun format(
        pattern: String,
        vararg args: Any?,
        locale: Locale = Locale.getDefault(),
    ): String = String.format(locale, pattern, *args)

    private fun applyTemplate(
        formattedValue: String,
        template: String,
        locale: Locale,
    ): String = if (template == "%s") {
        formattedValue
    } else {
        String.format(locale, template, formattedValue)
    }
}
