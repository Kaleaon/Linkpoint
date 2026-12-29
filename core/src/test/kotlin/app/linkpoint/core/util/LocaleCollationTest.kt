package app.linkpoint.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class LocaleCollationTest {

    @Test
    fun newCollatorUsesSecondaryStrengthAndFreshInstances() {
        val first = LocaleCollation.newCollator(Locale.GERMANY)
        val second = LocaleCollation.newCollator(Locale.GERMANY)

        assertNotSame("Collator must not be cached across calls", first, second)
        assertEquals(Collator.SECONDARY, first.strength)
        assertEquals(Collator.SECONDARY, second.strength)
        // Secondary strength is case-insensitive
        assertEquals(0, LocaleCollation.compare("alice", "Alice", Locale.US))
    }

    @Test
    fun sortsAccentedAndNonLatinNamesCorrectlyAcrossSevenLocales() {
        // German: Äpfel sorts before Zebra
        val de = Locale.forLanguageTag("de")
        assertEquals(
            listOf("Alpha", "Äpfel", "Zebra"),
            listOf("Zebra", "Äpfel", "Alpha").sortedWith(LocaleCollation.stringComparator(de)),
        )

        // French: Éclair sorts beside E, before Zèbre
        val fr = Locale.forLanguageTag("fr")
        assertEquals(
            listOf("Café", "Éclair", "Zèbre"),
            listOf("Zèbre", "Éclair", "Café").sortedWith(LocaleCollation.stringComparator(fr)),
        )

        // Spanish: Árbol sorts beside A, before Zapato
        val es = Locale.forLanguageTag("es")
        assertEquals(
            listOf("Árbol", "Casa", "Zapato"),
            listOf("Zapato", "Árbol", "Casa").sortedWith(LocaleCollation.stringComparator(es)),
        )

        // Portuguese (Brazil): Águia sorts beside A, before Zebra
        val ptBr = Locale.forLanguageTag("pt-BR")
        assertEquals(
            listOf("Águia", "Casa", "Zebra"),
            listOf("Zebra", "Águia", "Casa").sortedWith(LocaleCollation.stringComparator(ptBr)),
        )

        // Russian: Ёжик sorts near Е (ж < л at primary level), before Яна
        val ru = Locale.forLanguageTag("ru")
        assertEquals(
            listOf("Ёжик", "Елена", "Яна"),
            listOf("Яна", "Елена", "Ёжик").sortedWith(LocaleCollation.stringComparator(ru)),
        )

        // Simplified Chinese: Pinyin ordering (北京 Běijīng < 上海 Shànghǎi < 深圳 Shēnzhèn)
        val zhCn = Locale.forLanguageTag("zh-CN")
        assertEquals(
            listOf("北京", "上海", "深圳"),
            listOf("深圳", "上海", "北京").sortedWith(LocaleCollation.stringComparator(zhCn)),
        )

        // Arabic: أمل (Alif with Hamza) sorts before زيد (Zay)
        val ar = Locale.forLanguageTag("ar")
        assertEquals(
            listOf("أمل", "بدر", "زيد"),
            listOf("زيد", "أمل", "بدر").sortedWith(LocaleCollation.stringComparator(ar)),
        )
    }

    @Test
    fun descendingAndNullableBlankLastPlaceNullAndBlankLast() {
        val de = Locale.forLanguageTag("de")
        val input = listOf(null, "Zebra", "  ", "Äpfel", "", "Alpha")

        val asc = input.sortedWith(LocaleCollation.nullableBlankLastComparator(de, descending = false))
        assertEquals(listOf("Alpha", "Äpfel", "Zebra"), asc.take(3))
        assertTrue(asc.drop(3).all { it.isNullOrBlank() })

        val desc = input.sortedWith(LocaleCollation.nullableBlankLastComparator(de, descending = true))
        assertEquals(listOf("Zebra", "Äpfel", "Alpha"), desc.take(3))
        assertTrue(desc.drop(3).all { it.isNullOrBlank() })

        assertTrue(LocaleCollation.compareNullableBlankLast("Äpfel", null, de) < 0)
        assertTrue(LocaleCollation.compareNullableBlankLast("   ", "Zebra", de, descending = true) > 0)
        assertEquals(0, LocaleCollation.compareNullableBlankLast(null, "  ", de))
    }

    @Test
    fun resolvesDefaultLocaleDynamicallyAtCallTime() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            assertTrue(LocaleCollation.compare("Ёжик", "Яна") < 0)

            Locale.setDefault(Locale.forLanguageTag("de"))
            assertTrue(LocaleCollation.compare("Äpfel", "Zebra") < 0)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun concurrentMultiLocaleSortingIsThreadSafe() {
        val locales = listOf(
            Locale.forLanguageTag("de"),
            Locale.forLanguageTag("fr"),
            Locale.forLanguageTag("ru"),
            Locale.forLanguageTag("zh-CN"),
        )
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 32).map { index ->
                val locale = locales[index % locales.size]
                Callable {
                    when (locale.language) {
                        "de" -> assertEquals(
                            listOf("Alpha", "Äpfel", "Zebra"),
                            listOf("Zebra", "Äpfel", "Alpha").sortedWith(LocaleCollation.stringComparator(locale)),
                        )

                        "fr" -> assertEquals(
                            listOf("Café", "Éclair", "Zèbre"),
                            listOf("Zèbre", "Éclair", "Café").sortedWith(LocaleCollation.stringComparator(locale)),
                        )

                        "ru" -> assertEquals(
                            listOf("Ёжик", "Елена", "Яна"),
                            listOf("Яна", "Елена", "Ёжик").sortedWith(LocaleCollation.stringComparator(locale)),
                        )

                        "zh" -> assertEquals(
                            listOf("北京", "上海", "深圳"),
                            listOf("深圳", "上海", "北京").sortedWith(LocaleCollation.stringComparator(locale)),
                        )
                    }
                }
            }
            for (future in executor.invokeAll(tasks)) {
                future.get()
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
