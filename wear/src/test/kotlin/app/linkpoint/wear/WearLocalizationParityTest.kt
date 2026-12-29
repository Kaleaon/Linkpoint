package app.linkpoint.wear

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import app.linkpoint.core.wear.WearPresenceKeys
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.wear.complication.buildLinkpointComplicationData
import app.linkpoint.wear.data.WearPresenceDataMapCodec
import app.linkpoint.wear.data.WearPresenceStore
import app.linkpoint.wear.locale.WearLocaleHelper
import app.linkpoint.wear.tile.handleLinkpointTileRequest
import com.google.android.gms.wearable.DataMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import androidx.wear.protolayout.material.Text as MaterialText

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WearLocalizationParityTest {
    @Before
    fun setUp() {
        WearPresenceStore.resetForTesting()
    }

    @After
    fun tearDown() {
        WearPresenceStore.resetForTesting()
    }
    private val tier1Locales: Map<String, Set<String>> = linkedMapOf(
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

    private val unnumberedFormatRegex = Regex("""(?<!%)%(?!%|\d+\$)[sdfoxegacSDX]""")
    private val positionalFormatRegex = Regex("""(?<!%)%(\d+)\$(?:[-+# 0,(]*(?:\d+)?(?:\.\d+)?)?([sdfoxegacSDX])""")

    @Test
    fun tier1LocaleCatalogsHaveFullKeyPluralPlaceholderAndConfigParity() {
        val gradleFile = resolveWearFile("build.gradle.kts")
        assertTrue("Expected wear/build.gradle.kts at ${gradleFile.path}", gradleFile.isFile)
        val gradleText = gradleFile.readText()
        assertTrue(
            "wear/build.gradle.kts must enable automatic per-app localeConfig generation (generateLocaleConfig = true)",
            Regex("""generateLocaleConfig\s*=\s*true""").containsMatchIn(gradleText),
        )
        assertTrue(
            "wear/build.gradle.kts must enable debug pseudolocales (isPseudoLocalesEnabled = true)",
            Regex("""debug\s*\{[^}]*isPseudoLocalesEnabled\s*=\s*true""", setOf(RegexOption.DOT_MATCHES_ALL))
                .containsMatchIn(gradleText),
        )

        val resDir = resolveWearFile("src/main/res")
        val resourcesProps = File(resDir, "resources.properties")
        assertTrue("Expected wear/src/main/res/resources.properties at ${resourcesProps.path}", resourcesProps.isFile)
        assertTrue(
            "wear/src/main/res/resources.properties must declare unqualifiedResLocale=en",
            resourcesProps.readLines().any { it.trim() == "unqualifiedResLocale=en" },
        )

        val baseStringsFile = File(resDir, "values/strings.xml")
        assertTrue("Expected base strings.xml at ${baseStringsFile.path}", baseStringsFile.isFile)
        val baseCatalog = parseBaseCatalog(baseStringsFile)
        assertEquals(
            "Expected wear_app_name and wear_region_unknown to be marked translatable=\"false\"",
            setOf("wear_app_name", "wear_region_unknown"),
            baseCatalog.strings.filterValues { !it.translatable }.keys,
        )

        val actualLocaleDirs = resDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values-") && File(it, "strings.xml").isFile }
            ?.map { it.name }
            ?.toSet()
            .orEmpty()
        assertEquals(
            "Expected wear/src/main/res/values-* locale directories to match Tier-1 locales 1:1",
            tier1Locales.keys,
            actualLocaleDirs,
        )

        val violations = validateTier1CatalogParity(resDir, tier1Locales)
        assertTrue(
            "Found ${violations.size} Wear OS localization parity violation(s):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun validatorDetectsMissingKeyMissingPluralQuantityAndBrokenPlaceholder() {
        val tempResDir = Files.createTempDirectory("wear-l10n-test").toFile()
        try {
            val baseDir = File(tempResDir, "values").apply { mkdirs() }
            File(baseDir, "strings.xml").writeText(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <resources>
                    <plurals name="wear_friends_count">
                        <item quantity="one">%1${'$'}d friend</item>
                        <item quantity="other">%1${'$'}d friends</item>
                    </plurals>
                    <string name="wear_action_away">Away</string>
                    <string name="wear_app_name" translatable="false">Linkpoint</string>
                    <string name="wear_unread_im_count">%1${'$'}d IM</string>
                </resources>
                """.trimIndent(),
            )

            val brokenDeDir = File(tempResDir, "values-de").apply { mkdirs() }
            File(brokenDeDir, "strings.xml").writeText(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <resources>
                    <plurals name="wear_friends_count">
                        <item quantity="other">%1${'$'}d Freunde</item>
                    </plurals>
                    <string name="wear_app_name">Linkpoint</string>
                    <string name="wear_unread_im_count">%d IM</string>
                </resources>
                """.trimIndent(),
            )

            val violations = validateTier1CatalogParity(
                resDir = tempResDir,
                expectedLocales = mapOf("values-de" to setOf("one", "other")),
            )

            assertTrue(
                "Expected missing string violation, got: $violations",
                violations.any { it.contains("Missing strings in values-de/strings.xml") && it.contains("wear_action_away") },
            )
            assertTrue(
                "Expected CLDR plural quantity violation, got: $violations",
                violations.any { it.contains("CLDR plural quantity mismatch in values-de/strings.xml/wear_friends_count") },
            )
            assertTrue(
                "Expected placeholder violation, got: $violations",
                violations.any {
                    it.contains("Placeholder mismatch in values-de/strings.xml/wear_unread_im_count") ||
                        it.contains("Unnumbered format specifier in values-de/strings.xml/wear_unread_im_count")
                },
            )
            assertTrue(
                "Expected non-translatable string violation, got: $violations",
                violations.any { it.contains("Non-translatable string wear_app_name") },
            )
        } finally {
            tempResDir.deleteRecursively()
        }
    }

    private data class BaseStringEntry(
        val translatable: Boolean,
        val formatted: Boolean,
        val placeholders: Map<Int, String>,
    )

    private data class BasePluralEntry(
        val placeholders: Map<Int, String>,
    )

    private data class BaseCatalog(
        val strings: Map<String, BaseStringEntry>,
        val plurals: Map<String, BasePluralEntry>,
    )

    private fun extractPlaceholders(text: String): Map<Int, String> {
        val result = mutableMapOf<Int, String>()
        for (match in positionalFormatRegex.findAll(text)) {
            val index = match.groupValues[1].toInt()
            val type = match.groupValues[2].lowercase()
            result[index] = type
        }
        return result
    }

    private fun parseBaseCatalog(baseFile: File): BaseCatalog {
        val factory = DocumentBuilderFactory.newInstance()
        val doc = factory.newDocumentBuilder().parse(baseFile)
        val strings = linkedMapOf<String, BaseStringEntry>()
        val plurals = linkedMapOf<String, BasePluralEntry>()
        val children = doc.documentElement.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            val name = node.getAttribute("name")
            when (node.tagName) {
                "string" -> {
                    val translatable = node.getAttribute("translatable") != "false"
                    val formatted = node.getAttribute("formatted") != "false"
                    val text = node.textContent ?: ""
                    strings[name] = BaseStringEntry(
                        translatable = translatable,
                        formatted = formatted,
                        placeholders = if (formatted) extractPlaceholders(text) else emptyMap(),
                    )
                }

                "plurals" -> {
                    val items = node.getElementsByTagName("item")
                    var otherPlaceholders = emptyMap<Int, String>()
                    for (j in 0 until items.length) {
                        val item = items.item(j) as Element
                        if (item.getAttribute("quantity") == "other") {
                            otherPlaceholders = extractPlaceholders(item.textContent ?: "")
                        }
                    }
                    plurals[name] = BasePluralEntry(placeholders = otherPlaceholders)
                }
            }
        }
        return BaseCatalog(strings = strings, plurals = plurals)
    }

    private fun validateTier1CatalogParity(
        resDir: File,
        expectedLocales: Map<String, Set<String>>,
    ): List<String> {
        val violations = mutableListOf<String>()
        val baseFile = File(resDir, "values/strings.xml")
        if (!baseFile.isFile) {
            violations += "Missing base strings.xml at ${baseFile.path}"
            return violations
        }
        val base = parseBaseCatalog(baseFile)
        val expectedTranslatableStrings = base.strings.filterValues { it.translatable }.keys
        val nonTranslatableStrings = base.strings.filterValues { !it.translatable }.keys
        val factory = DocumentBuilderFactory.newInstance()

        for ((localeDirName, expectedQuantities) in expectedLocales) {
            val localeFile = File(resDir, "$localeDirName/strings.xml")
            if (!localeFile.isFile) {
                violations += "Missing translated catalog: $localeDirName/strings.xml"
                continue
            }
            val doc = factory.newDocumentBuilder().parse(localeFile)
            val foundStrings = mutableMapOf<String, String>()
            val foundPlurals = mutableMapOf<String, Map<String, String>>()
            val children = doc.documentElement.childNodes

            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                val name = node.getAttribute("name")
                when (node.tagName) {
                    "string" -> {
                        if (name in nonTranslatableStrings) {
                            violations += "Non-translatable string $name must be omitted from $localeDirName/strings.xml"
                            continue
                        }
                        val baseEntry = base.strings[name]
                        if (baseEntry == null || !baseEntry.translatable) {
                            violations += "Extra string $name in $localeDirName/strings.xml not present in values/strings.xml"
                            continue
                        }
                        val text = node.textContent ?: ""
                        if (foundStrings.put(name, text) != null) {
                            violations += "Duplicate string $name in $localeDirName/strings.xml"
                        }
                        if (text.isBlank()) {
                            violations += "Blank translation for $name in $localeDirName/strings.xml"
                        }
                        if (baseEntry.formatted) {
                            if (unnumberedFormatRegex.containsMatchIn(text)) {
                                violations += "Unnumbered format specifier in $localeDirName/strings.xml/$name: \"$text\""
                            }
                            val actualPlaceholders = extractPlaceholders(text)
                            if (actualPlaceholders != baseEntry.placeholders) {
                                violations += "Placeholder mismatch in $localeDirName/strings.xml/$name: " +
                                    "expected=${baseEntry.placeholders} actual=$actualPlaceholders text=\"$text\""
                            }
                        }
                    }

                    "plurals" -> {
                        val baseEntry = base.plurals[name]
                        if (baseEntry == null) {
                            violations += "Extra plurals $name in $localeDirName/strings.xml not present in values/strings.xml"
                            continue
                        }
                        val items = node.getElementsByTagName("item")
                        val actualQuantities = mutableMapOf<String, String>()
                        for (j in 0 until items.length) {
                            val item = items.item(j) as Element
                            val q = item.getAttribute("quantity")
                            val text = item.textContent ?: ""
                            if (actualQuantities.put(q, text) != null) {
                                violations += "Duplicate quantity '$q' in $localeDirName/strings.xml/$name"
                            }
                            if (text.isBlank()) {
                                violations += "Blank plural '$q' for $name in $localeDirName/strings.xml"
                            }
                            if (unnumberedFormatRegex.containsMatchIn(text)) {
                                violations += "Unnumbered format specifier in $localeDirName/strings.xml/$name[$q]: \"$text\""
                            }
                            val actualPlaceholders = extractPlaceholders(text)
                            if (actualPlaceholders != baseEntry.placeholders) {
                                violations += "Placeholder mismatch in $localeDirName/strings.xml/$name[$q]: " +
                                    "expected=${baseEntry.placeholders} actual=$actualPlaceholders text=\"$text\""
                            }
                        }
                        if (foundPlurals.put(name, actualQuantities) != null) {
                            violations += "Duplicate plurals $name in $localeDirName/strings.xml"
                        }
                        if (actualQuantities.keys != expectedQuantities) {
                            violations += "CLDR plural quantity mismatch in $localeDirName/strings.xml/$name: " +
                                "expected=$expectedQuantities actual=${actualQuantities.keys}"
                        }
                    }
                }
            }

            val missingStrings = expectedTranslatableStrings - foundStrings.keys
            if (missingStrings.isNotEmpty()) {
                violations += "Missing strings in $localeDirName/strings.xml (${missingStrings.size}): $missingStrings"
            }
            val missingPlurals = base.plurals.keys - foundPlurals.keys
            if (missingPlurals.isNotEmpty()) {
                violations += "Missing plurals in $localeDirName/strings.xml (${missingPlurals.size}): $missingPlurals"
            }
        }

        return violations
    }

    @Test
    fun watchLocaleHelperWrapsContextOnApi30To32AndClearsPlatformOverrideOnApi33Plus() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()

        // API 30-32: wraps context with synced locale and updates layout direction for RTL.
        val jaContext = WearLocaleHelper.wrapContextInternal(baseContext, sdkInt = 30, languageTag = "ja")
        assertEquals("オフライン", jaContext.getString(R.string.wear_presence_offline))
        assertEquals("離席中", jaContext.getString(R.string.wear_action_away))

        val arContext = WearLocaleHelper.wrapContextInternal(baseContext, sdkInt = 31, languageTag = "ar")
        assertEquals(View.LAYOUT_DIRECTION_RTL, arContext.resources.configuration.layoutDirection)

        // Blank tag returns base context unchanged (System default fallback).
        assertSame(baseContext, WearLocaleHelper.wrapContextInternal(baseContext, sdkInt = 30, languageTag = ""))
        assertSame(baseContext, WearLocaleHelper.wrapContextInternal(baseContext, sdkInt = 32, languageTag = "   "))

        // API 33+: wrapContext returns base unchanged because LocaleManager manages Activity contexts natively.
        assertSame(baseContext, WearLocaleHelper.wrapContextInternal(baseContext, sdkInt = 33, languageTag = "ja"))

        // API 33+: applySyncedLocaleInternal writes new tags, skips no-ops, and clears override when blank.
        var platformTag = ""
        val writes = mutableListOf<String>()
        assertTrue(
            WearLocaleHelper.applySyncedLocaleInternal(
                sdkInt = 33,
                languageTag = "de",
                readPlatformTag = { platformTag },
                writePlatformTag = { tag ->
                    platformTag = tag
                    writes += tag
                    true
                },
            ),
        )
        assertEquals(listOf("de"), writes)

        // Identical tag does not rewrite platform locale.
        assertFalse(
            WearLocaleHelper.applySyncedLocaleInternal(
                sdkInt = 33,
                languageTag = "de",
                readPlatformTag = { platformTag },
                writePlatformTag = { tag ->
                    writes += tag
                    true
                },
            ),
        )
        assertEquals(listOf("de"), writes)

        // Blank tag clears previous override on API 33+.
        assertTrue(
            WearLocaleHelper.applySyncedLocaleInternal(
                sdkInt = 33,
                languageTag = "",
                readPlatformTag = { platformTag },
                writePlatformTag = { tag ->
                    platformTag = tag
                    writes += tag
                    true
                },
            ),
        )
        assertEquals(listOf("de", ""), writes)

        // API 30-32: applySyncedLocaleInternal is a safe no-op.
        assertFalse(
            WearLocaleHelper.applySyncedLocaleInternal(
                sdkInt = 30,
                languageTag = "ja",
                readPlatformTag = { "" },
                writePlatformTag = { true },
            ),
        )
    }

    @Test
    fun wearStorePersistsLanguageTagOfflineRefreshesSurfacesAndLocalizesTileAndComplication() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        var tileRefreshes = 0
        var complicationRefreshes = 0
        val appliedTags = mutableListOf<String>()
        WearPresenceStore.tileUpdateDispatcher = { tileRefreshes++ }
        WearPresenceStore.complicationUpdateDispatcher = { complicationRefreshes++ }
        WearPresenceStore.localeApplier = { _, tag -> appliedTags += tag }

        // Legacy DataMap omitting KEY_APP_LANGUAGE_TAG decodes cleanly to "".
        val legacyMap = DataMap().apply {
            putBoolean(WearPresenceKeys.CONNECTED, false)
            putLong(WearPresenceKeys.UPDATED_AT_MS, 100L)
        }
        val decodedLegacy = WearPresenceDataMapCodec.fromDataMap(legacyMap)
        assertEquals("", decodedLegacy.appLanguageTag)

        // Offline snapshot with language tag persists across cold reload and triggers refreshes.
        val offlineDe = WearPresenceSnapshot(connected = false, updatedAtMs = 200L, appLanguageTag = "de")
        WearPresenceStore.update(baseContext, offlineDe)
        assertEquals(1, tileRefreshes)
        assertEquals(1, complicationRefreshes)
        assertEquals(listOf("de"), appliedTags)

        // Cold restart preserves persisted language tag in SharedPreferences even while offline.
        WearPresenceStore.resetForTesting()
        WearPresenceStore.tileUpdateDispatcher = { tileRefreshes++ }
        WearPresenceStore.complicationUpdateDispatcher = { complicationRefreshes++ }
        WearPresenceStore.localeApplier = { _, tag -> appliedTags += tag }
        assertEquals("de", WearPresenceStore.read(baseContext).appLanguageTag)

        // Changing ONLY the language tag triggers Tile and Complication refreshes.
        WearPresenceStore.update(baseContext, offlineDe.copy(appLanguageTag = "ja"))
        assertEquals(2, tileRefreshes)
        assertEquals(2, complicationRefreshes)
        assertEquals("ja", appliedTags.last())

        // Tile renders Japanese offline strings via localized context.
        val deviceParams = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(227)
            .setScreenHeightDp(227)
            .setScreenDensity(2.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()
        val tile = handleLinkpointTileRequest(baseContext, clickableId = null, deviceConfiguration = deviceParams)
            .get(5, TimeUnit.SECONDS)
        val tileTexts = collectTileTexts(tile.tileTimeline!!.timelineEntries.first().layout!!.root!!)
        assertTrue("Expected Japanese offline string in tile, got $tileTexts", tileTexts.contains("オフライン"))

        // Complication renders Japanese offline short text when passed localized context.
        val localizedContext = WearLocaleHelper.createLocalizedContext(baseContext, "ja")
        val complication = buildLinkpointComplicationData(
            context = localizedContext,
            type = ComplicationType.SHORT_TEXT,
            snapshot = offlineDe.copy(appLanguageTag = "ja"),
        ) as ShortTextComplicationData
        assertEquals(
            "オフ",
            complication.text.getTextAt(localizedContext.resources, Instant.ofEpochSecond(1_700_000_000L)).toString(),
        )
    }

    private fun collectTileTexts(root: LayoutElementBuilders.LayoutElement): List<String> {
        val texts = mutableListOf<String>()
        fun walk(element: LayoutElementBuilders.LayoutElement) {
            when (element) {
                is MaterialText -> texts += element.text.value
                is LayoutElementBuilders.Text -> element.text?.value?.let { texts += it }
            }
            val children: List<LayoutElementBuilders.LayoutElement> = when (element) {
                is PrimaryLayout -> listOfNotNull(element.content, element.primaryChipContent)
                is LayoutElementBuilders.Box -> element.contents
                is LayoutElementBuilders.Column -> element.contents
                is LayoutElementBuilders.Row -> element.contents
                else -> emptyList()
            }
            for (child in children) {
                walk(child)
            }
        }
        walk(root)
        return texts
    }

    private fun resolveWearFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("wear", relativePath)
    }
}
