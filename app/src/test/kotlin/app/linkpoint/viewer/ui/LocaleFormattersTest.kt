package app.linkpoint.viewer.ui

import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.viewer.ui.components.LocaleFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

class LocaleFormattersTest {

    @Test
    fun formatIntegerUsesLocaleGroupingSeparators() {
        assertEquals("12,500", LocaleFormatters.formatInteger(12_500, Locale.US))
        assertEquals("12.500", LocaleFormatters.formatInteger(12_500, Locale.GERMANY))

        val frenchGrouping = DecimalFormatSymbols.getInstance(Locale.FRANCE).groupingSeparator
        assertEquals("12${frenchGrouping}500", LocaleFormatters.formatInteger(12_500, Locale.FRANCE))
    }

    @Test
    fun formatDecimalAndSignedDecimalUseLocaleDecimalSeparators() {
        assertEquals("1.50", LocaleFormatters.formatDecimal(1.5f, decimals = 2, locale = Locale.US))
        assertEquals("1,50", LocaleFormatters.formatDecimal(1.5f, decimals = 2, locale = Locale.GERMANY))
        assertEquals("1,50", LocaleFormatters.formatDecimal(1.5f, decimals = 2, locale = Locale.FRANCE))

        assertEquals("+0.25 m", LocaleFormatters.formatSignedMeters(0.25f, locale = Locale.US))
        assertEquals("+0,25 m", LocaleFormatters.formatSignedMeters(0.25f, locale = Locale.GERMANY))
        assertEquals("-0,10 m", LocaleFormatters.formatSignedMeters(-0.10f, locale = Locale.FRANCE))
        assertEquals("+0,00 m", LocaleFormatters.formatSignedMeters(0f, locale = Locale.GERMANY))
    }

    @Test
    fun unitAndCurrencyFormattersSupportCustomLocalizedTemplates() {
        assertEquals("L$ 1,250", LocaleFormatters.formatLinden(1250, locale = Locale.US))
        assertEquals("L$ 1.250", LocaleFormatters.formatLinden(1250, locale = Locale.GERMANY))
        assertEquals("1.250 L$", LocaleFormatters.formatLinden(1250, template = "%s L$", locale = Locale.GERMANY))

        assertEquals("+L$ 1,250", LocaleFormatters.formatLinden(1250, template = "+L$ %s", locale = Locale.US))
        assertEquals("-L$ 1,250", LocaleFormatters.formatLinden(1250, template = "-L$ %s", locale = Locale.US))
        assertEquals("+L$ 1.250", LocaleFormatters.formatLinden(1250, template = "+L$ %s", locale = Locale.GERMANY))
        assertEquals("-L$ 1.250", LocaleFormatters.formatLinden(1250, template = "-L$ %s", locale = Locale.GERMANY))
        val frenchGrouping = DecimalFormatSymbols.getInstance(Locale.FRANCE).groupingSeparator
        assertEquals("+L$ 1${frenchGrouping}250", LocaleFormatters.formatLinden(1250, template = "+L$ %s", locale = Locale.FRANCE))
        assertEquals("-L$ 1${frenchGrouping}250", LocaleFormatters.formatLinden(1250, template = "-L$ %s", locale = Locale.FRANCE))

        assertEquals("64,0 mm", LocaleFormatters.formatMillimeters(64f, locale = Locale.GERMANY))
        assertEquals("4,5 m", LocaleFormatters.formatMeters(4.5f, locale = Locale.FRANCE))
        assertEquals("1,25x", LocaleFormatters.formatMultiplier(1.25f, locale = Locale.GERMANY))
        assertEquals("16,7 ms", LocaleFormatters.formatMilliseconds(16.7f, locale = Locale.GERMANY))
    }

    @Test
    fun formatByteSizeAndDurationRespectLocale() {
        assertEquals("512 B", LocaleFormatters.formatByteSize(512, locale = Locale.GERMANY))
        assertEquals("1,5 KB", LocaleFormatters.formatByteSize(1536, locale = Locale.GERMANY))
        assertEquals("1,50 MB", LocaleFormatters.formatByteSize(1536 * 1024, locale = Locale.FRANCE))
        assertEquals("2,75s", LocaleFormatters.formatDurationSeconds(2.75f, decimals = 2, locale = Locale.GERMANY))
        assertEquals("01:14", LocaleFormatters.formatMediaDuration(74_000L, locale = Locale.FRANCE))
        assertEquals("1:02:05", LocaleFormatters.formatMediaDuration(3_725_000L, locale = Locale.GERMANY))
    }

    @Test
    fun formatTrimmedDecimalAvoidsGroupingAndTrimsActiveLocaleDecimalSeparator() {
        assertEquals("1.5", LocaleFormatters.formatTrimmedDecimal(1.5, maxDecimals = 2, locale = Locale.US))
        assertEquals("1,5", LocaleFormatters.formatTrimmedDecimal(1.5, maxDecimals = 2, locale = Locale.GERMANY))
        assertEquals("1,5", LocaleFormatters.formatTrimmedDecimal(1.5, maxDecimals = 2, locale = Locale.FRANCE))
        assertEquals("2", LocaleFormatters.formatTrimmedDecimal(2.0, maxDecimals = 2, locale = Locale.GERMANY))
        assertEquals("1000,25", LocaleFormatters.formatTrimmedDecimal(1000.25, maxDecimals = 2, locale = Locale.GERMANY))
        assertEquals("10", LocaleFormatters.formatTrimmedDecimal(10.0, maxDecimals = 0, locale = Locale.US))
    }

    @Test
    fun formatLocalizedTimeMatchesFormatStyleMediumPerLocale() {
        val sampleInstant = Instant.parse("2026-06-15T15:04:05Z")
        val epochMs = sampleInstant.toEpochMilli()

        val expectedUs = sampleInstant.atZone(ZoneOffset.UTC)
            .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withLocale(Locale.US))
        val expectedDe = sampleInstant.atZone(ZoneOffset.UTC)
            .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withLocale(Locale.GERMANY))
        val expectedFr = sampleInstant.atZone(ZoneOffset.UTC)
            .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withLocale(Locale.FRANCE))

        val actualUs = LocaleFormatters.formatLocalizedTime(epochMs, zoneId = ZoneOffset.UTC, locale = Locale.US)
        val actualDe = LocaleFormatters.formatLocalizedTime(epochMs, zoneId = ZoneOffset.UTC, locale = Locale.GERMANY)
        val actualFr = LocaleFormatters.formatLocalizedTime(epochMs, zoneId = ZoneOffset.UTC, locale = Locale.FRANCE)

        assertEquals(expectedUs, actualUs)
        assertEquals(expectedDe, actualDe)
        assertEquals(expectedFr, actualFr)
        assertNotEquals("US and German medium time should reflect 12h vs 24h conventions", actualUs, actualDe)
    }

    @Test
    fun parseDecimalDoubleAndFloatAcceptCommaAndDotDecimalsAcrossLocales() {
        val ptBr = Locale.forLanguageTag("pt-BR")
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.FRANCE, ptBr)

        for (locale in locales) {
            assertEquals(128.5, LocaleFormatters.parseDecimalDouble("128,500", locale)!!, 1e-6)
            assertEquals(128.5, LocaleFormatters.parseDecimalDouble("128.500", locale)!!, 1e-6)
            assertEquals(-45.5, LocaleFormatters.parseDecimalDouble("-45,5", locale)!!, 1e-6)
            assertEquals(45.5, LocaleFormatters.parseDecimalDouble("+45.5", locale)!!, 1e-6)
            assertEquals(0.25, LocaleFormatters.parseDecimalDouble("  0,25  ", locale)!!, 1e-6)
            assertEquals(0.5, LocaleFormatters.parseDecimalDouble(",5", locale)!!, 1e-6)
            assertEquals(0.5, LocaleFormatters.parseDecimalDouble(".5", locale)!!, 1e-6)
            assertEquals(2.0, LocaleFormatters.parseDecimalDouble("2", locale)!!, 1e-6)

            assertEquals(128.5f, LocaleFormatters.parseDecimalFloat("128,500", locale)!!, 1e-4f)
            assertEquals(128.5f, LocaleFormatters.parseDecimalFloat("128.500", locale)!!, 1e-4f)
            assertEquals(-45.5f, LocaleFormatters.parseDecimalFloat(" -45,5 ", locale)!!, 1e-4f)
            assertEquals(2.5f, LocaleFormatters.parseDecimalFloat("+2,50", locale)!!, 1e-4f)

            // Round-trip formatted values
            val formatted3 = LocaleFormatters.formatDecimal(64.25f, decimals = 3, locale = locale)
            assertEquals(64.25f, LocaleFormatters.parseDecimalFloat(formatted3, locale)!!, 1e-4f)
            val formatted1 = LocaleFormatters.formatDecimal(90.5f, decimals = 1, locale = locale)
            assertEquals(90.5f, LocaleFormatters.parseDecimalFloat(formatted1, locale)!!, 1e-4f)
        }
    }

    @Test
    fun parseDecimalRejectsBlankMalformedNonFiniteAndTrailingJunk() {
        val ptBr = Locale.forLanguageTag("pt-BR")
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.FRANCE, ptBr)
        val invalidInputs = listOf(
            "",
            "   ",
            ".",
            ",",
            "+",
            "-",
            "-.",
            "+,",
            "12,,5",
            "12..5",
            "12.,5",
            "12,.5",
            "1,234.5",
            "1.234,5",
            "1,2,3",
            "1.2.3",
            "abc",
            "12,5m",
            "12.5f",
            "12.5d",
            "12 5",
            "1e5",
            "NaN",
            "Infinity",
            "-Infinity",
        )

        for (locale in locales) {
            for (input in invalidInputs) {
                assertNull("Expected null Double for '$input' in $locale", LocaleFormatters.parseDecimalDouble(input, locale))
                assertNull("Expected null Float for '$input' in $locale", LocaleFormatters.parseDecimalFloat(input, locale))
            }
            // Float overflow rejected while finite values pass
            assertNull(LocaleFormatters.parseDecimalFloat("1" + "0".repeat(40), locale))
            assertNull(LocaleFormatters.parseDecimalDouble("1" + "0".repeat(400), locale))
        }
    }

    @Test
    fun readsDefaultLocaleDynamicallyAtCallTime() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("12,500", LocaleFormatters.formatInteger(12_500))
            assertEquals("1.50", LocaleFormatters.formatDecimal(1.5f))
            assertEquals(1.5f, LocaleFormatters.parseDecimalFloat("1.50")!!, 1e-4f)

            Locale.setDefault(Locale.GERMANY)
            assertEquals("12.500", LocaleFormatters.formatInteger(12_500))
            assertEquals("1,50", LocaleFormatters.formatDecimal(1.5f))
            assertEquals(1.5f, LocaleFormatters.parseDecimalFloat("1,50")!!, 1e-4f)
            assertTrue(LocaleFormatters.formatSignedMeters(0.25f).contains(','))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun parseDecimalRoundTripsAcrossCommaAndArabicLocales() {
        val locales = listOf(
            Locale.forLanguageTag("en"),
            Locale.forLanguageTag("de"),
            Locale.forLanguageTag("fr"),
            Locale.forLanguageTag("ru"),
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("ar-EG"),
        )
        val floatSamples = listOf(0f, 1.5f, 128.25f, -45.5f, 0.01f, 64f)
        val doubleSamples = listOf(0.0, 1.5, 128.125, -180.5, 102400.25)

        for (locale in locales) {
            for (sample in floatSamples) {
                val formatted = LocaleFormatters.formatDecimal(sample, decimals = 3, locale = locale)
                val parsed = LocaleFormatters.parseDecimalFloat(formatted, locale)
                assertNotNull("Expected non-null float for '$formatted' in $locale", parsed)
                assertEquals("Float round-trip mismatch in $locale for '$formatted'", sample, parsed!!, 0.001f)
            }
            for (sample in doubleSamples) {
                val formatted = LocaleFormatters.formatDecimal(sample, decimals = 3, locale = locale)
                val parsed = LocaleFormatters.parseDecimalDouble(formatted, locale)
                assertNotNull("Expected non-null double for '$formatted' in $locale", parsed)
                assertEquals("Double round-trip mismatch in $locale for '$formatted'", sample, parsed!!, 0.001)
            }
        }
    }

    @Test
    fun parseDecimalHandlesArabicIndicUnicodeMinusAndDirectionalMarks() {
        val arLocale = Locale.forLanguageTag("ar")

        assertEquals(12.5f, LocaleFormatters.parseDecimalFloat("١٢٫٥٠", arLocale)!!, 0.001f)
        assertEquals(12.5, LocaleFormatters.parseDecimalDouble("١٢٫٥٠", arLocale)!!, 0.001)
        assertEquals(-45.5f, LocaleFormatters.parseDecimalFloat("\u200F−٤٥٫٥\u200E", arLocale)!!, 0.001f)
        assertEquals(-45.5, LocaleFormatters.parseDecimalDouble("\u061C-٤٥٫٥", arLocale)!!, 0.001)
        assertEquals(-12.75f, LocaleFormatters.parseDecimalFloat("  −12,75  ", Locale.GERMANY)!!, 0.001f)
        assertEquals(3.25, LocaleFormatters.parseDecimalDouble("  3,25  ", Locale.FRANCE)!!, 0.001)
        assertEquals(2.5f, LocaleFormatters.parseDecimalFloat("2.5", Locale.GERMANY)!!, 0.001f)
    }

    @Test
    fun parseDecimalRejectsInvalidMultipleSeparatorsAndNonFiniteValues() {
        val invalidInputs = listOf(
            "",
            "   ",
            "\u200F\u200E",
            "abc",
            "1,2,3",
            "1.2,3",
            "1٫2,3",
            "1..5",
            "1 2",
            "NaN",
            "Infinity",
            "-Infinity",
            "1e500",
        )
        for (raw in invalidInputs) {
            assertNull("Expected null double for '$raw'", LocaleFormatters.parseDecimalDouble(raw, Locale.GERMANY))
            assertNull("Expected null float for '$raw'", LocaleFormatters.parseDecimalFloat(raw, Locale.GERMANY))
        }
        // Overflow from Double to Float should also be rejected as non-finite
        assertNull(LocaleFormatters.parseDecimalFloat("1e50", Locale.US))
    }

    @Test
    fun formatLocalizedShortTimeAndDateTimeMatchLocaleConventions() {
        val sampleInstant = Instant.parse("2026-06-15T15:04:05Z")
        val epochMs = sampleInstant.toEpochMilli()
        val locales = listOf(
            Locale.forLanguageTag("en-US"),
            Locale.forLanguageTag("de-DE"),
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("ja-JP"),
        )

        val shortTimes = mutableMapOf<Locale, String>()
        val shortDateTimes = mutableMapOf<Locale, String>()
        val mediumTimeDateTimes = mutableMapOf<Locale, String>()

        for (locale in locales) {
            val expectedShortTime = sampleInstant.atZone(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
            val expectedShortDateTime = sampleInstant.atZone(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.SHORT).withLocale(locale))
            val expectedMediumTimeDateTime = sampleInstant.atZone(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.MEDIUM).withLocale(locale))

            val actualShortTime = LocaleFormatters.formatLocalizedShortTime(
                timestampMs = epochMs,
                zoneId = ZoneOffset.UTC,
                locale = locale,
            )
            val actualShortDateTime = LocaleFormatters.formatLocalizedDateTime(
                timestampMs = epochMs,
                zoneId = ZoneOffset.UTC,
                locale = locale,
            )
            val actualMediumTimeDateTime = LocaleFormatters.formatLocalizedDateTime(
                timestampMs = epochMs,
                timeStyle = FormatStyle.MEDIUM,
                zoneId = ZoneOffset.UTC,
                locale = locale,
            )

            assertEquals("Short time mismatch for $locale", expectedShortTime, actualShortTime)
            assertEquals("Short date-time mismatch for $locale", expectedShortDateTime, actualShortDateTime)
            assertEquals("Medium-time date-time mismatch for $locale", expectedMediumTimeDateTime, actualMediumTimeDateTime)

            shortTimes[locale] = actualShortTime
            shortDateTimes[locale] = actualShortDateTime
            mediumTimeDateTimes[locale] = actualMediumTimeDateTime
        }

        val us = Locale.forLanguageTag("en-US")
        val de = Locale.forLanguageTag("de-DE")
        val ja = Locale.forLanguageTag("ja-JP")
        assertNotEquals("en-US and de-DE short time should differ", shortTimes[us], shortTimes[de])
        assertNotEquals("en-US and de-DE date-time should differ", shortDateTimes[us], shortDateTimes[de])
        assertNotEquals("de-DE and ja-JP date-time should differ", shortDateTimes[de], shortDateTimes[ja])
        assertNotEquals("en-US and de-DE medium-time date-time should differ", mediumTimeDateTimes[us], mediumTimeDateTimes[de])
    }

    @Test
    fun localizedDateTimeAndShortTimeRespondToLiveDefaultLocaleSwitches() {
        val sampleInstant = Instant.parse("2026-06-15T15:04:05Z")
        val epochMs = sampleInstant.toEpochMilli()
        val us = Locale.forLanguageTag("en-US")
        val de = Locale.forLanguageTag("de-DE")
        val ja = Locale.forLanguageTag("ja-JP")
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(us)
            val usShortTime = LocaleFormatters.formatLocalizedShortTime(epochMs, zoneId = ZoneOffset.UTC)
            val usDateTime = LocaleFormatters.formatLocalizedDateTime(epochMs, zoneId = ZoneOffset.UTC)
            assertEquals(LocaleFormatters.formatLocalizedShortTime(epochMs, zoneId = ZoneOffset.UTC, locale = us), usShortTime)
            assertEquals(LocaleFormatters.formatLocalizedDateTime(epochMs, zoneId = ZoneOffset.UTC, locale = us), usDateTime)

            Locale.setDefault(de)
            val deShortTime = LocaleFormatters.formatLocalizedShortTime(epochMs, zoneId = ZoneOffset.UTC)
            val deDateTime = LocaleFormatters.formatLocalizedDateTime(epochMs, zoneId = ZoneOffset.UTC)
            assertEquals(LocaleFormatters.formatLocalizedShortTime(epochMs, zoneId = ZoneOffset.UTC, locale = de), deShortTime)
            assertEquals(LocaleFormatters.formatLocalizedDateTime(epochMs, zoneId = ZoneOffset.UTC, locale = de), deDateTime)
            assertNotEquals(usShortTime, deShortTime)
            assertNotEquals(usDateTime, deDateTime)

            Locale.setDefault(ja)
            val jaDateTime = LocaleFormatters.formatLocalizedDateTime(epochMs, zoneId = ZoneOffset.UTC)
            assertEquals(LocaleFormatters.formatLocalizedDateTime(epochMs, zoneId = ZoneOffset.UTC, locale = ja), jaDateTime)
            assertNotEquals(deDateTime, jaDateTime)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun formatBlacklistTimestampFormatsPerLocaleAndPreservesDashPlaceholder() {
        assertEquals("—", formatBlacklistTimestamp(0L))
        assertEquals("—", formatBlacklistTimestamp(-1_000L))

        val sampleInstant = Instant.parse("2026-06-15T15:04:05Z")
        val epochMs = sampleInstant.toEpochMilli()
        val locales = listOf(
            Locale.forLanguageTag("en-US"),
            Locale.forLanguageTag("de-DE"),
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("ja-JP"),
        )
        for (locale in locales) {
            val expected = LocaleFormatters.formatLocalizedDateTime(
                timestampMs = epochMs,
                zoneId = ZoneOffset.UTC,
                locale = locale,
            )
            assertEquals(
                "Blacklist timestamp mismatch for $locale",
                expected,
                formatBlacklistTimestamp(epochMs, zoneId = ZoneOffset.UTC, locale = locale),
            )
        }

        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val usFormatted = formatBlacklistTimestamp(epochMs, zoneId = ZoneOffset.UTC)
            Locale.setDefault(Locale.GERMANY)
            val deFormatted = formatBlacklistTimestamp(epochMs, zoneId = ZoneOffset.UTC)
            assertNotEquals(usFormatted, deFormatted)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun formatReceiptTextUsesLocalizedMediumTimeDateTime() {
        val sampleInstant = Instant.parse("2026-06-15T15:04:05Z")
        val epochMs = sampleInstant.toEpochMilli()
        val notice = PaymentNotice(
            id = 42L,
            direction = PaymentDirection.OUTGOING,
            targetId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
            targetName = "Alice Resident",
            isResident = true,
            amount = 250,
            status = PaymentStatus.CONFIRMED,
            timestampMs = epochMs,
            description = "Mesh outfit",
            balanceAfter = 750,
        )
        val locales = listOf(
            Locale.forLanguageTag("en-US"),
            Locale.forLanguageTag("de-DE"),
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("ja-JP"),
        )

        for (locale in locales) {
            val expectedTimestamp = LocaleFormatters.formatLocalizedDateTime(
                timestampMs = epochMs,
                timeStyle = FormatStyle.MEDIUM,
                zoneId = ZoneOffset.UTC,
                locale = locale,
            )
            val receipt = TransactionsLogic.formatReceiptText(
                notice = notice,
                zoneId = ZoneOffset.UTC,
                locale = locale,
            )
            assertTrue(
                "Expected receipt for $locale to contain 'Timestamp: $expectedTimestamp' but was:\n$receipt",
                receipt.contains("Timestamp: $expectedTimestamp"),
            )
        }

        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val usReceipt = TransactionsLogic.formatReceiptText(notice, zoneId = ZoneOffset.UTC)
            Locale.setDefault(Locale.GERMANY)
            val deReceipt = TransactionsLogic.formatReceiptText(notice, zoneId = ZoneOffset.UTC)
            assertNotEquals(usReceipt, deReceipt)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
