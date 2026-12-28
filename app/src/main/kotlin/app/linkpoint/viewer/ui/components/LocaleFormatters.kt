package app.linkpoint.viewer.ui.components

import app.linkpoint.core.util.LocaleCollation
import app.linkpoint.viewer.locale.AppLanguages
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs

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

    /**
     * Parse a user-entered decimal string into a finite [Double] using [locale].
     *
     * Trims whitespace and Unicode directional marks, accepts an optional leading `+`, `-`,
     * Unicode minus `−` (`U+2212`), or [locale] minus sign, converts Unicode decimal digits via
     * [Character.digit], and normalizes at most one decimal separator matching `.`, `,`, `٫`
     * (`U+066B`), or the active [locale]'s [DecimalFormatSymbols.decimalSeparator]. Returns `null`
     * for blank strings, strings without digits, multiple or mixed separators, non-finite values
     * (`NaN`, `Infinity`, overflow), or trailing/non-numeric characters.
     */
    fun parseDecimalDouble(
        raw: String,
        locale: Locale = Locale.getDefault(),
    ): Double? = normalizeDecimalString(raw, locale)?.toDoubleOrNull()?.takeIf(Double::isFinite)

    /**
     * Parse a user-entered decimal string into a finite [Float] using [locale].
     *
     * See [parseDecimalDouble] for supported digits, separators, and rejection rules.
     */
    fun parseDecimalFloat(
        raw: String,
        locale: Locale = Locale.getDefault(),
    ): Float? = normalizeDecimalString(raw, locale)?.toFloatOrNull()?.takeIf(Float::isFinite)

    /**
     * Format a Linden Dollar amount with locale-aware grouping separators (default `"L$ %s"`).
     * Wraps the formatted currency token in LRI/PDI when [locale] is RTL so `L$` and digits stay
     * visually atomic, while leaving LTR outputs unchanged.
     */
    fun formatLinden(
        amount: Int,
        template: String = "L$ %s",
        locale: Locale = Locale.getDefault(),
    ): String = isolateLtr(applyTemplate(formatInteger(amount, locale), template, locale), locale)

    /**
     * Format the unknown/unavailable Linden Dollar fallback (`"L$ —"`), wrapped in LRI/PDI when
     * [locale] is RTL so the currency prefix and em-dash stay visually atomic while leaving LTR
     * outputs unchanged.
     */
    fun lindenFallback(locale: Locale = Locale.getDefault()): String = isolateLtr(LINDEN_FALLBACK, locale)

    /**
     * Return a locale-aware directional flow arrow: `"←"` in RTL locales (matching `values-ar`
     * string catalogs) and `"→"` in LTR locales.
     */
    fun directionalArrow(locale: Locale = Locale.getDefault()): String = if (isRtlLocale(locale)) RTL_ARROW else LTR_ARROW

    /**
     * Format a signed Linden Dollar amount as an atomic LTR currency token (isolated with LRI/PDI
     * when [locale] is RTL). Negative values render with a leading `-` before `L$` (e.g.,
     * `-L$ 250` or `-L$250`), while non-negative values render with `+L$` when
     * [alwaysShowPositiveSign] is `true` or plain `L$` otherwise.
     */
    fun formatSignedLinden(
        amount: Int,
        alwaysShowPositiveSign: Boolean = false,
        spaceAfterSymbol: Boolean = true,
        locale: Locale = Locale.getDefault(),
    ): String {
        val separator = if (spaceAfterSymbol) " " else ""
        val magnitude = formatInteger(abs(amount.toLong()), locale)
        val formatted = when {
            amount < 0 -> "-L$$separator$magnitude"
            alwaysShowPositiveSign -> "+L$$separator$magnitude"
            else -> "L$$separator$magnitude"
        }
        return isolateLtr(formatted, locale)
    }

    /** Returns `true` when [locale] uses a Right-to-Left script (e.g. Arabic, Hebrew, Persian). */
    fun isRtlLocale(locale: Locale = Locale.getDefault()): Boolean = AppLanguages.isRtl(AppLanguages.SYSTEM_DEFAULT_TAG, systemLocale = locale)

    /**
     * Wrap an inherently Left-to-Right token (such as an `L$` currency value, signed number,
     * timestamp, or URL) in Unicode LRI/PDI (`U+2066`..`U+2069`) when [locale] is RTL.
     *
     * Returns [text] unchanged for LTR locales, empty strings, or strings already wrapped in an
     * outer LRI/PDI isolate.
     */
    fun isolateLtr(
        text: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (text.isEmpty() || !isRtlLocale(locale) || hasOuterIsolate(text, LRI)) return text
        return "$LRI$text$PDI"
    }

    /**
     * Wrap a dynamic identifier (such as an avatar, group, object, parcel, or region name) in
     * Unicode FSI/PDI (`U+2068`..`U+2069`) when [locale] is RTL so its own script direction is
     * inferred independently without scrambling surrounding prose.
     *
     * Returns [text] unchanged for LTR locales, empty strings, or strings already wrapped in an
     * outer directional isolate (`LRI`, `RLI`, or `FSI` matched with `PDI`).
     */
    fun isolateBidi(
        text: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (text.isEmpty() || !isRtlLocale(locale) || hasOuterIsolate(text)) return text
        return "$FSI$text$PDI"
    }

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

    /** Format an epoch-millisecond timestamp using the locale's [FormatStyle.SHORT] time style. */
    fun formatLocalizedShortTime(
        timestampMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = Instant.ofEpochMilli(timestampMs)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))

    /**
     * Format an epoch-millisecond timestamp using locale-appropriate date and time styles
     * (defaulting to [FormatStyle.SHORT] for both date and time).
     */
    fun formatLocalizedDateTime(
        timestampMs: Long,
        dateStyle: FormatStyle = FormatStyle.SHORT,
        timeStyle: FormatStyle = FormatStyle.SHORT,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = Instant.ofEpochMilli(timestampMs)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofLocalizedDateTime(dateStyle, timeStyle).withLocale(locale))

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

    /**
     * Parse a user-entered floating-point string safely under [locale], accepting both
     * the active locale's decimal separator (e.g. `,` in de/fr/es/pt-BR/ru/it) and `.`
     * while rejecting NaN, infinity, and trailing non-numeric characters.
     */
    fun parseDecimal(
        input: String,
        locale: Locale = Locale.getDefault(),
    ): Double? {
        val trimmed = input.trim().replace("\u00A0", "").replace(" ", "")
        if (trimmed.isEmpty()) return null
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val decSep = symbols.decimalSeparator
        val grpSep = symbols.groupingSeparator
        val normalized = buildString(trimmed.length) {
            var seenDecimal = false
            for (i in trimmed.indices) {
                val ch = trimmed[i]
                when {
                    ch in '0'..'9' -> append(ch)

                    (ch == '+' || ch == '-') && i == 0 -> append(ch)

                    ch == decSep || ch == '.' -> {
                        if (seenDecimal) return null
                        seenDecimal = true
                        append('.')
                    }

                    ch == grpSep && grpSep != decSep && grpSep != '.' -> {
                        // Ignore valid grouping separators before decimal point
                        if (seenDecimal) return null
                    }

                    else -> return null
                }
            }
        }
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** Convenience [Float] overload of [parseDecimal]. */
    fun parseFloat(
        input: String,
        locale: Locale = Locale.getDefault(),
    ): Float? = parseDecimal(input, locale)?.toFloat()?.takeIf { it.isFinite() }

    /**
     * Compare two non-null strings using [locale] collation at [java.text.Collator.SECONDARY]
     * strength (case-insensitive, accent-aware). Resolves [Locale.getDefault] at call time.
     */
    fun compareStrings(
        a: String,
        b: String,
        locale: Locale = Locale.getDefault(),
        descending: Boolean = false,
    ): Int = LocaleCollation.compare(a, b, locale = locale, descending = descending)

    /**
     * Compare two nullable strings using [locale] collation at [java.text.Collator.SECONDARY]
     * strength, trimming whitespace and always placing `null` or blank values last (regardless of
     * [descending]). Resolves [Locale.getDefault] at call time.
     */
    fun compareNullableStringsBlankLast(
        a: String?,
        b: String?,
        locale: Locale = Locale.getDefault(),
        descending: Boolean = false,
    ): Int = LocaleCollation.compareNullableBlankLast(a, b, locale = locale, descending = descending)

    /**
     * Return a single-sort-pass [Comparator] for non-null strings using [locale] collation at
     * [java.text.Collator.SECONDARY] strength. Resolves [Locale.getDefault] at call time.
     */
    fun stringComparator(
        locale: Locale = Locale.getDefault(),
        descending: Boolean = false,
    ): Comparator<String> = LocaleCollation.stringComparator(locale = locale, descending = descending)

    /**
     * Return a single-sort-pass [Comparator] for nullable strings using [locale] collation at
     * [java.text.Collator.SECONDARY] strength, trimming whitespace and always placing `null` or
     * blank values last (regardless of [descending]). Resolves [Locale.getDefault] at call time.
     */
    fun nullableBlankLastComparator(
        locale: Locale = Locale.getDefault(),
        descending: Boolean = false,
    ): Comparator<String?> = LocaleCollation.nullableBlankLastComparator(locale = locale, descending = descending)

    private fun normalizeDecimalString(
        raw: String,
        locale: Locale,
    ): String? {
        val trimmed = raw.filterNot(::isDirectionalMark).trim()
        if (trimmed.isEmpty()) return null
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val localeDecimalSeparator = symbols.decimalSeparator
        val localeMinusSign = symbols.minusSign
        val normalized = StringBuilder(trimmed.length)
        var startIndex = 0
        when (trimmed[0]) {
            '+' -> {
                normalized.append('+')
                startIndex = 1
            }

            '-', UNICODE_MINUS, localeMinusSign -> {
                normalized.append('-')
                startIndex = 1
            }
        }
        var seenDecimalSeparator = false
        var seenDigit = false
        for (i in startIndex until trimmed.length) {
            val ch = trimmed[i]
            val digit = Character.digit(ch, 10)
            when {
                digit >= 0 -> {
                    seenDigit = true
                    normalized.append('0' + digit)
                }

                ch == '.' || ch == ',' || ch == ARABIC_DECIMAL_SEPARATOR || ch == localeDecimalSeparator -> {
                    if (seenDecimalSeparator) return null
                    seenDecimalSeparator = true
                    normalized.append('.')
                }

                else -> return null
            }
        }
        if (!seenDigit) return null
        return normalized.toString()
    }

    private fun hasOuterIsolate(
        text: String,
        openingMark: Char? = null,
    ): Boolean {
        if (text.length < 2 || text.last() != PDI) return false
        val first = text.first()
        if (openingMark != null) {
            if (first != openingMark) return false
        } else if (first != LRI && first != RLI && first != FSI) {
            return false
        }
        var depth = 0
        for (i in 0 until text.lastIndex) {
            when (text[i]) {
                LRI, RLI, FSI -> depth++

                PDI -> {
                    depth--
                    if (depth <= 0) return false
                }
            }
        }
        return depth == 1
    }

    internal const val LRI: Char = '\u2066'
    internal const val RLI: Char = '\u2067'
    internal const val FSI: Char = '\u2068'
    internal const val PDI: Char = '\u2069'

    internal fun isDirectionalMark(ch: Char): Boolean = ch == '\u061C' ||
        ch == '\u200E' ||
        ch == '\u200F' ||
        ch == '\uFEFF' ||
        ch in '\u202A'..'\u202E' ||
        ch in '\u2066'..'\u2069'

    private const val ARABIC_DECIMAL_SEPARATOR: Char = '\u066B'
    private const val UNICODE_MINUS: Char = '\u2212'
    private const val LINDEN_FALLBACK: String = "L$ —"
    private const val LTR_ARROW: String = "\u2192"
    private const val RTL_ARROW: String = "\u2190"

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
