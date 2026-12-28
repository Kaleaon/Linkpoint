package app.linkpoint.viewer.ui

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class TransactionsCsvExportLocalizationTest {

    private fun localizedContext(languageTag: String): Context {
        val base = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(languageTag))
        return base.createConfigurationContext(config)
    }

    @Test
    fun csvExportSuccessPluralsFormatZeroOneAndManyInEnglish() {
        val ctx = localizedContext("en")
        assertEquals(
            "Exported 0 transactions to CSV.",
            ctx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 0, 0),
        )
        assertEquals(
            "Exported 1 transaction to CSV.",
            ctx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 1, 1),
        )
        assertEquals(
            "Exported 5 transactions to CSV.",
            ctx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 5, 5),
        )
    }

    @Test
    fun csvExportSuccessPluralsRespectCldrCategoriesAcrossLocales() {
        val deCtx = localizedContext("de")
        assertEquals(
            "1 Transaktion als CSV exportiert.",
            deCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 1, 1),
        )
        assertEquals(
            "0 Transaktionen als CSV exportiert.",
            deCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 0, 0),
        )

        val ruCtx = localizedContext("ru")
        assertEquals(
            "Экспортирована 1 транзакция в CSV.",
            ruCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 1, 1),
        )
        assertEquals(
            "Экспортированы 2 транзакции в CSV.",
            ruCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 2, 2),
        )
        assertEquals(
            "Экспортировано 5 транзакций в CSV.",
            ruCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 5, 5),
        )

        val arCtx = localizedContext("ar")
        val arZero = arCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 0, 0)
        val arOne = arCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 1, 1)
        val arTwo = arCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 2, 2)
        val arFew = arCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 3, 3)
        assertTrue(arZero.contains("CSV"))
        assertTrue(arOne.contains("واحدة"))
        assertTrue(arTwo.contains("معاملتين"))
        assertTrue(arFew.contains("معاملات"))

        val jaCtx = localizedContext("ja")
        assertEquals(
            "1 件の取引をCSVに出力しました。",
            jaCtx.resources.getQuantityString(R.plurals.transactions_export_csv_success, 1, 1),
        )
    }

    @Test
    fun csvExportErrorStringsAreLocalizedAcrossTier1Locales() {
        val enCtx = localizedContext("en")
        val enOpenError = enCtx.getString(R.string.transactions_export_csv_open_error)
        val enUnknownError = enCtx.getString(R.string.transactions_export_csv_unknown_error)
        assertEquals("Unable to open CSV destination", enOpenError)
        assertEquals("Unknown error", enUnknownError)

        for (tag in listOf("ar", "de", "es", "fr", "it", "ja", "ko", "pt-BR", "ru", "zh-CN")) {
            val ctx = localizedContext(tag)
            val openError = ctx.getString(R.string.transactions_export_csv_open_error)
            val unknownError = ctx.getString(R.string.transactions_export_csv_unknown_error)
            assertTrue("Expected non-blank open error for $tag", openError.isNotBlank())
            assertTrue("Expected non-blank unknown error for $tag", unknownError.isNotBlank())
            assertNotEquals("Expected translated open error for $tag", enOpenError, openError)
            assertNotEquals("Expected translated unknown error for $tag", enUnknownError, unknownError)
        }
    }

    @Test
    fun commerceCatalogCsvExportPluralsAndErrorsHaveFullTier1Parity() {
        val resDir = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val expectedQuantitiesByLocale = linkedMapOf(
            "values" to setOf("one", "other"),
            "values-ar" to setOf("zero", "one", "two", "few", "many", "other"),
            "values-de" to setOf("one", "other"),
            "values-es" to setOf("one", "many", "other"),
            "values-fr" to setOf("one", "many", "other"),
            "values-it" to setOf("one", "many", "other"),
            "values-ja" to setOf("other"),
            "values-ko" to setOf("other"),
            "values-pt-rBR" to setOf("one", "many", "other"),
            "values-ru" to setOf("one", "few", "many", "other"),
            "values-zh-rCN" to setOf("other"),
        )
        val factory = DocumentBuilderFactory.newInstance()
        for ((dirName, expectedQuantities) in expectedQuantitiesByLocale) {
            val file = File(File(resDir, dirName), "strings_commerce.xml")
            assertTrue("Expected ${file.path}", file.isFile)
            val doc = factory.newDocumentBuilder().parse(file)
            val children = doc.documentElement.childNodes
            val stringNames = mutableSetOf<String>()
            var pluralQuantities: Set<String>? = null
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                val name = node.getAttribute("name")
                if (node.tagName == "string") {
                    stringNames += name
                } else if (node.tagName == "plurals" && name == "transactions_export_csv_success") {
                    val items = node.getElementsByTagName("item")
                    val quantities = mutableSetOf<String>()
                    for (j in 0 until items.length) {
                        val item = items.item(j) as Element
                        val q = item.getAttribute("quantity")
                        val text = item.textContent ?: ""
                        assertTrue("Expected %1\$d in $dirName transactions_export_csv_success[$q]", text.contains("%1\$d"))
                        quantities += q
                    }
                    pluralQuantities = quantities
                }
            }
            assertTrue("Missing transactions_export_csv_open_error in $dirName", "transactions_export_csv_open_error" in stringNames)
            assertTrue("Missing transactions_export_csv_unknown_error in $dirName", "transactions_export_csv_unknown_error" in stringNames)
            assertTrue("Unexpected legacy <string> transactions_export_csv_success in $dirName", "transactions_export_csv_success" !in stringNames)
            assertEquals("CLDR plural quantities mismatch in $dirName", expectedQuantities, pluralQuantities)
        }
    }
}
