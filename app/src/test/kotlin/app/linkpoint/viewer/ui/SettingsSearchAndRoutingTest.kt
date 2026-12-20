package app.linkpoint.viewer.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class SettingsSearchAndRoutingTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun panelDescriptorsHaveUniqueKeysAndDefaultCollapseStateForNichePanels() {
        val keys = SETTINGS_PANEL_DESCRIPTORS.map { it.key }
        assertEquals("Every Settings panel key must be unique", keys.size, keys.toSet().size)
        assertEquals(19, SETTINGS_PANEL_DESCRIPTORS.size)

        val expectedCollapsed = setOf(
            SETTINGS_LOVENSE_PANEL_KEY,
            SETTINGS_ADVANCED_PANEL_KEY,
            SETTINGS_LOCAL_REGION_PANEL_KEY,
            SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
            SETTINGS_DIAGNOSTICS_PANEL_KEY,
        )
        val defaultExpanded = defaultSettingsPanelExpandedState()
        for (descriptor in SETTINGS_PANEL_DESCRIPTORS) {
            val expected = descriptor.key !in expectedCollapsed
            assertEquals(
                "Unexpected defaultExpanded state for ${descriptor.key}",
                expected,
                defaultExpanded[descriptor.key],
            )
        }
    }

    @Test
    fun resolveSettingsPanelIndexTracksKeyAcrossInsertionsAndReordering() {
        val baseNotifications = resolveSettingsPanelIndex(SETTINGS_PANEL_DESCRIPTORS, SETTINGS_NOTIFICATIONS_PANEL_KEY)
        val baseConnection = resolveSettingsPanelIndex(SETTINGS_PANEL_DESCRIPTORS, SETTINGS_CONNECTION_PANEL_KEY)
        val baseMaturity = resolveSettingsPanelIndex(SETTINGS_PANEL_DESCRIPTORS, SETTINGS_MATURITY_PANEL_KEY)

        assertTrue(baseNotifications >= 0)
        assertEquals(baseNotifications + 1, baseConnection)
        assertEquals(baseConnection + 1, baseMaturity)
        assertEquals(-1, resolveSettingsPanelIndex(SETTINGS_PANEL_DESCRIPTORS, "settings_unknown_panel"))

        val syntheticPanel = SettingsPanelDescriptor(
            key = "settings_synthetic_top_panel",
            titleRes = R.string.settings_brand_header_title,
            keywords = listOf("synthetic"),
            category = SettingsPanelCategory.OVERVIEW,
        )
        val withInsertedTop = listOf(syntheticPanel) + SETTINGS_PANEL_DESCRIPTORS
        assertEquals(
            baseNotifications + 1,
            resolveSettingsPanelIndex(withInsertedTop, SETTINGS_NOTIFICATIONS_PANEL_KEY),
        )
        assertEquals(
            baseConnection + 1,
            resolveSettingsPanelIndex(withInsertedTop, SETTINGS_CONNECTION_PANEL_KEY),
        )
        assertEquals(
            baseMaturity + 1,
            resolveSettingsPanelIndex(withInsertedTop, SETTINGS_MATURITY_PANEL_KEY),
        )

        val reversed = SETTINGS_PANEL_DESCRIPTORS.reversed()
        val lastIndex = SETTINGS_PANEL_DESCRIPTORS.lastIndex
        assertEquals(
            lastIndex - baseNotifications,
            resolveSettingsPanelIndex(reversed, SETTINGS_NOTIFICATIONS_PANEL_KEY),
        )
        assertEquals(
            lastIndex - baseConnection,
            resolveSettingsPanelIndex(reversed, SETTINGS_CONNECTION_PANEL_KEY),
        )
        assertEquals(
            lastIndex - baseMaturity,
            resolveSettingsPanelIndex(reversed, SETTINGS_MATURITY_PANEL_KEY),
        )
    }

    @Test
    fun filterSettingsPanelsMatchesTitleSubtitleAndKeywords() {
        val titles = mapOf(
            SETTINGS_LOVENSE_PANEL_KEY to "Lovense Haptics",
            SETTINGS_ADVANCED_PANEL_KEY to "Advanced & RLVa",
            SETTINGS_CONNECTION_PANEL_KEY to "Connection",
            SETTINGS_MATURITY_PANEL_KEY to "Account Maturity",
        )
        val subtitles = mapOf(
            SETTINGS_LOVENSE_PANEL_KEY to "Disabled",
            SETTINGS_ADVANCED_PANEL_KEY to "RLVa disabled",
            SETTINGS_CONNECTION_PANEL_KEY to "Auto-reconnect on Wi-Fi",
            SETTINGS_MATURITY_PANEL_KEY to "Moderate (Max: Adult)",
        )

        val all = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = "   ",
            titleProvider = { titles[it.key].orEmpty() },
            subtitleProvider = { subtitles[it.key].orEmpty() },
        )
        assertEquals(SETTINGS_PANEL_DESCRIPTORS.size, all.size)

        val byKeyword = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = "haptic",
            titleProvider = { titles[it.key].orEmpty() },
            subtitleProvider = { subtitles[it.key].orEmpty() },
        )
        assertTrue(SETTINGS_LOVENSE_PANEL_KEY in byKeyword.map { it.key })

        val byLovenseKeyword = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = "bluetooth",
            titleProvider = { titles[it.key].orEmpty() },
            subtitleProvider = { subtitles[it.key].orEmpty() },
        )
        assertEquals(listOf(SETTINGS_LOVENSE_PANEL_KEY), byLovenseKeyword.map { it.key })

        val bySubtitle = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = "auto-reconnect wi-fi",
            titleProvider = { titles[it.key].orEmpty() },
            subtitleProvider = { subtitles[it.key].orEmpty() },
        )
        assertEquals(listOf(SETTINGS_CONNECTION_PANEL_KEY), bySubtitle.map { it.key })

        val byTitle = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = "MATURITY",
            titleProvider = { titles[it.key].orEmpty() },
            subtitleProvider = { subtitles[it.key].orEmpty() },
        )
        assertEquals(listOf(SETTINGS_MATURITY_PANEL_KEY), byTitle.map { it.key })

        val none = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = "nonexistent_xyz_123",
            titleProvider = { titles[it.key].orEmpty() },
            subtitleProvider = { subtitles[it.key].orEmpty() },
        )
        assertTrue(none.isEmpty())
    }

    @Test
    fun filterSettingsPanelsMatchesPanelCategory() {
        // Category names appear in no title/keyword for these panels, so
        // only the descriptor category can match (pc searchable
        // preferences parity). Empty titles isolate category+keywords.
        fun keysFor(query: String) = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = query,
            titleProvider = { "" },
        ).map { it.key }

        assertEquals(listOf(SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY), keysFor("storage"))
        assertEquals(listOf(SETTINGS_CONNECTION_PANEL_KEY), keysFor("connectivity"))
        assertEquals(
            listOf(
                SETTINGS_LOVENSE_PANEL_KEY,
                SETTINGS_ADVANCED_PANEL_KEY,
                SETTINGS_LOCAL_REGION_PANEL_KEY,
            ),
            keysFor("integrations"),
        )
        assertEquals(
            listOf(
                SETTINGS_KEYWORD_ALERTS_PANEL_KEY,
                SETTINGS_NOTIFICATIONS_PANEL_KEY,
                SETTINGS_CHAT_TRANSLATION_PANEL_KEY,
                SETTINGS_CHAT_INTELLIGENCE_PANEL_KEY,
            ),
            keysFor("notifications"),
        )
    }

    @Test
    fun filterSettingsPanelsMatchesLocalizedCategoryAndSubtitleVocabulary() {
        // Localized category names (French here) match beside the
        // retained English enum name, and displayed-subtitle words
        // find their panel even with empty titles/keywords.
        val categories = mapOf(
            SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY to "Stockage",
            SETTINGS_CONNECTION_PANEL_KEY to "Connectivité",
        )
        val subtitles = mapOf(
            SETTINGS_KEYWORD_ALERTS_PANEL_KEY to "Highlight mentions and bypass muted channels",
            SETTINGS_SECURITY_PANEL_KEY to "No biometric or screen lock enrolled",
        )
        fun keysFor(query: String) = filterSettingsPanels(
            descriptors = SETTINGS_PANEL_DESCRIPTORS,
            query = query,
            titleProvider = { "" },
            subtitleProvider = { subtitles[it.key].orEmpty() },
            categoryProvider = { categories[it.key].orEmpty() },
            locale = Locale.FRENCH,
        ).map { it.key }

        assertEquals(listOf(SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY), keysFor("stockage"))
        assertEquals(listOf(SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY), keysFor("storage"))
        assertEquals(listOf(SETTINGS_CONNECTION_PANEL_KEY), keysFor("connectivite"))
        assertEquals(listOf(SETTINGS_KEYWORD_ALERTS_PANEL_KEY), keysFor("muted"))
        assertEquals(listOf(SETTINGS_SECURITY_PANEL_KEY), keysFor("biometric enrolled"))
    }

    @Test
    fun panelCategoryTitlesResolveDistinctly() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val titles = SettingsPanelCategory.entries.map { app.getString(it.titleRes) }
        assertTrue(titles.all { it.isNotBlank() })
        assertEquals(titles.size, titles.toSet().size)
    }

    @Test
    fun searchBarFiltersPanelsAndClearAndEmptyStateResetWork() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SETTINGS, "prefs")
        app.host.openSettingsTargetKey.value = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SettingsScreen(host = app.host)
            }
        }

        val searchInput = composeRule.onNodeWithTag("settings_search_input")
        val _ = searchInput.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        searchInput.performTextInput("Lovense")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("settings_search_clear").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("${SETTINGS_LOVENSE_PANEL_KEY}_header").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_language_picker_button").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("settings_search_clear").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_search_clear").assertDoesNotExist()
        val _ = composeRule.onNodeWithText(app.getString(R.string.settings_brand_header_title)).assertIsDisplayed()

        searchInput.performTextInput("zzzz_no_such_setting_xyz")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("settings_search_empty_state").assertIsDisplayed()
        val clearSearchLabel = app.getString(R.string.settings_search_reset_action)
        val _ = composeRule.onNodeWithText(clearSearchLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_search_empty_state").assertDoesNotExist()
        val _ = composeRule.onNodeWithText(app.getString(R.string.settings_brand_header_title)).assertIsDisplayed()
    }

    @Test
    fun collapsedNichePanelKeepsSubtitleVisibleAndExpandsOnHeaderClick() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SETTINGS, "prefs")
        app.host.openSettingsTargetKey.value = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SettingsScreen(host = app.host)
            }
        }

        composeRule.onNodeWithTag("settings_search_input").performTextInput("Backup")
        composeRule.waitForIdle()

        val backupHeader = composeRule.onNodeWithTag("${SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY}_header")
        val _ = backupHeader.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        // Live subtitle remains visible even while the panel body is collapsed
        val backupSubtitle = app.getString(R.string.settings_backup_panel_subtitle)
        val _ = composeRule.onNodeWithText(backupSubtitle, substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_backup_export_button").assertDoesNotExist()

        val _ = backupHeader.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("settings_backup_export_button").assertIsDisplayed()
    }

    @Test
    fun openSettingsTargetKeySwitchesSubViewClearsSearchExpandsTargetAndClearsKey() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SETTINGS, "cache")
        app.host.openSettingsTargetKey.value = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SettingsScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()
        assertEquals("cache", app.host.subViews.activeSubViews.value[ScreenSubViewRegistry.SCREEN_SETTINGS])

        // Trigger deep-link to a collapsed niche panel from the Cache sub-view
        app.host.openSettingsTargetKey.value = SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY
        composeRule.waitForIdle()

        assertEquals("prefs", app.host.subViews.activeSubViews.value[ScreenSubViewRegistry.SCREEN_SETTINGS])
        assertNull(app.host.openSettingsTargetKey.value)
        val _ = composeRule.onNodeWithTag("settings_backup_export_button").assertIsDisplayed()

        // Filter to a different panel, then trigger deep-link to Account Maturity
        composeRule.onNodeWithTag("settings_search_input").performTextInput("Lovense")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SETTINGS_MATURITY_PANEL_KEY).assertDoesNotExist()

        app.host.openSettingsTargetKey.value = SETTINGS_MATURITY_PANEL_KEY
        composeRule.waitForIdle()

        assertNull(app.host.openSettingsTargetKey.value)
        composeRule.onNodeWithTag("settings_search_clear").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag(SETTINGS_MATURITY_PANEL_KEY).assertIsDisplayed()
        assertFalse(
            "Sub-view must stay on prefs after deep-link routing",
            app.host.subViews.activeSubViews.value[ScreenSubViewRegistry.SCREEN_SETTINGS] == "cache",
        )
    }

    private fun localizedContext(base: Context, bcp47Tag: String): Pair<Context, Locale> {
        val locale = Locale.forLanguageTag(bcp47Tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config) to locale
    }

    @Test
    fun allDescriptorsResolveLocalizedKeywordsAndMatchConceptQueriesAcrossAll10NonEnglishLocales() {
        val baseApp = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        val localeQueries = linkedMapOf(
            "es" to listOf(
                "sombras" to SETTINGS_GRAPHICS_PANEL_KEY,
                "copia de seguridad" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
                "huella" to SETTINGS_SECURITY_PANEL_KEY,
            ),
            "fr" to listOf(
                "sécurité" to SETTINGS_SECURITY_PANEL_KEY,
                "ombres" to SETTINGS_GRAPHICS_PANEL_KEY,
                "sauvegarde" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
            ),
            "de" to listOf(
                "schatten" to SETTINGS_GRAPHICS_PANEL_KEY,
                "sicherung" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
                "fingerabdruck" to SETTINGS_SECURITY_PANEL_KEY,
            ),
            "it" to listOf(
                "ombre" to SETTINGS_GRAPHICS_PANEL_KEY,
                "sicurezza" to SETTINGS_SECURITY_PANEL_KEY,
                "ripristino" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
            ),
            "pt-BR" to listOf(
                "notificações" to SETTINGS_NOTIFICATIONS_PANEL_KEY,
                "sombras" to SETTINGS_GRAPHICS_PANEL_KEY,
                "segurança" to SETTINGS_SECURITY_PANEL_KEY,
            ),
            "ru" to listOf(
                "тени" to SETTINGS_GRAPHICS_PANEL_KEY,
                "резервная копия" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
                "безопасность" to SETTINGS_SECURITY_PANEL_KEY,
            ),
            "ja" to listOf(
                "シャドウ" to SETTINGS_GRAPHICS_PANEL_KEY,
                "バックアップ" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
                "生体認証" to SETTINGS_SECURITY_PANEL_KEY,
            ),
            "ko" to listOf(
                "그림자" to SETTINGS_GRAPHICS_PANEL_KEY,
                "백업" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
                "지문" to SETTINGS_SECURITY_PANEL_KEY,
            ),
            "zh-CN" to listOf(
                "阴影" to SETTINGS_GRAPHICS_PANEL_KEY,
                "备份" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
                "指纹" to SETTINGS_SECURITY_PANEL_KEY,
            ),
            "ar" to listOf(
                "الظلال" to SETTINGS_GRAPHICS_PANEL_KEY,
                "نسخ احتياطي" to SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY,
                "البصمة" to SETTINGS_SECURITY_PANEL_KEY,
            ),
        )

        for ((tag, queries) in localeQueries) {
            val (ctx, locale) = localizedContext(baseApp, tag)
            val titles = SETTINGS_PANEL_DESCRIPTORS.associate { it.key to ctx.getString(it.titleRes) }
            val keywords = SETTINGS_PANEL_DESCRIPTORS.associate { descriptor ->
                assertTrue("Descriptor ${descriptor.key} must declare keywordsRes", descriptor.keywordsRes != 0)
                val resolved = ctx.getString(descriptor.keywordsRes)
                assertTrue("Localized keywords for ${descriptor.key} in $tag must not be blank", resolved.isNotBlank())
                descriptor.key to resolved
            }

            for ((query, expectedPanelKey) in queries) {
                val matches = filterSettingsPanels(
                    descriptors = SETTINGS_PANEL_DESCRIPTORS,
                    query = query,
                    titleProvider = { titles[it.key].orEmpty() },
                    keywordsProvider = { keywords[it.key].orEmpty() },
                    locale = locale,
                ).map { it.key }
                assertTrue(
                    "Expected query '$query' in locale '$tag' to match $expectedPanelKey (got $matches)",
                    expectedPanelKey in matches,
                )
            }

            // Bilingual English / technical fallback tokens still match in every locale.
            for ((technicalQuery, expectedPanelKey) in listOf(
                "RLVa" to SETTINGS_ADVANCED_PANEL_KEY,
                "FPS" to SETTINGS_GRAPHICS_PANEL_KEY,
                "HUD" to SETTINGS_HUD_OVERLAY_LAYOUT_PANEL_KEY,
            )) {
                val fallbackMatches = filterSettingsPanels(
                    descriptors = SETTINGS_PANEL_DESCRIPTORS,
                    query = technicalQuery,
                    titleProvider = { titles[it.key].orEmpty() },
                    keywordsProvider = { keywords[it.key].orEmpty() },
                    locale = locale,
                ).map { it.key }
                assertTrue(
                    "Expected fallback query '$technicalQuery' in locale '$tag' to match $expectedPanelKey (got $fallbackMatches)",
                    expectedPanelKey in fallbackMatches,
                )
            }
        }
    }

    @Test
    fun diacriticFoldingMatchesAccentedAndUnaccentedQueriesIdentically() {
        val baseApp = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val pairs = listOf(
            Triple("es", "notificación", "notificacion"),
            Triple("es", "conexión", "conexion"),
            Triple("fr", "sécurité", "securite"),
            Triple("fr", "paramètres", "parametres"),
            Triple("de", "übersicht", "ubersicht"),
            Triple("de", "schlüsselwort", "schlusselwort"),
            Triple("pt-BR", "notificações", "notificacoes"),
            Triple("pt-BR", "segurança", "seguranca"),
        )

        for ((tag, accented, unaccented) in pairs) {
            val (ctx, locale) = localizedContext(baseApp, tag)
            val titles = SETTINGS_PANEL_DESCRIPTORS.associate { it.key to ctx.getString(it.titleRes) }
            val keywords = SETTINGS_PANEL_DESCRIPTORS.associate { it.key to ctx.getString(it.keywordsRes) }

            val accentedMatches = filterSettingsPanels(
                descriptors = SETTINGS_PANEL_DESCRIPTORS,
                query = accented,
                titleProvider = { titles[it.key].orEmpty() },
                keywordsProvider = { keywords[it.key].orEmpty() },
                locale = locale,
            ).map { it.key }
            val unaccentedMatches = filterSettingsPanels(
                descriptors = SETTINGS_PANEL_DESCRIPTORS,
                query = unaccented,
                titleProvider = { titles[it.key].orEmpty() },
                keywordsProvider = { keywords[it.key].orEmpty() },
                locale = locale,
            ).map { it.key }

            assertTrue(
                "Expected '$accented' in $tag to match at least one panel",
                accentedMatches.isNotEmpty(),
            )
            assertEquals(
                "Accented '$accented' and unaccented '$unaccented' in $tag must produce identical matches",
                accentedMatches,
                unaccentedMatches,
            )
        }
    }

    @Test
    fun turkishLocaleCaseFoldingAndNonLatinScriptPreservationWork() {
        val turkishLocale = Locale.forLanguageTag("tr")
        val englishLocale = Locale.ENGLISH

        val dotlessPanel = SettingsPanelDescriptor(
            key = "tr_dotless",
            titleRes = R.string.settings_graphics_panel_title,
            category = SettingsPanelCategory.GRAPHICS,
        )
        val dottedPanel = SettingsPanelDescriptor(
            key = "tr_dotted",
            titleRes = R.string.settings_connection_panel_title,
            category = SettingsPanelCategory.CONNECTIVITY,
        )
        val trTitles = mapOf(
            "tr_dotless" to "Işık",
            "tr_dotted" to "İletişim",
        )

        // In Turkish, uppercase 'I' folds to dotless 'ı' (matches "Işık", not "İletişim").
        val trDotlessMatches = filterSettingsPanels(
            descriptors = listOf(dotlessPanel, dottedPanel),
            query = "ISIK",
            titleProvider = { trTitles[it.key].orEmpty() },
            locale = turkishLocale,
        ).map { it.key }
        assertEquals(listOf("tr_dotless"), trDotlessMatches)

        // In Turkish, uppercase 'İ' folds to dotted 'i' (matches "İletişim", not "Işık").
        val trDottedMatches = filterSettingsPanels(
            descriptors = listOf(dotlessPanel, dottedPanel),
            query = "İLETİŞİM",
            titleProvider = { trTitles[it.key].orEmpty() },
            locale = turkishLocale,
        ).map { it.key }
        assertEquals(listOf("tr_dotted"), trDottedMatches)

        // In English, uppercase 'I' folds to 'i' (so "ILETISIM" matches "İletişim").
        val enMatches = filterSettingsPanels(
            descriptors = listOf(dotlessPanel, dottedPanel),
            query = "ILETISIM",
            titleProvider = { trTitles[it.key].orEmpty() },
            locale = englishLocale,
        ).map { it.key }
        assertEquals(listOf("tr_dotted"), enMatches)

        // Non-Latin scripts keep meaningful base characters (including Japanese dakuten).
        val jaVoiced = normalizeSettingsSearchText("が", Locale.JAPANESE)
        val jaUnvoiced = normalizeSettingsSearchText("か", Locale.JAPANESE)
        assertFalse("Japanese dakuten must remain distinct from unvoiced kana", jaVoiced == jaUnvoiced)
        assertEquals(
            normalizeSettingsSearchText("그림자", Locale.KOREAN),
            normalizeSettingsSearchText("그림자", Locale.KOREAN),
        )
        assertTrue(normalizeSettingsSearchText("الظلال", Locale.forLanguageTag("ar")).isNotBlank())
        assertTrue(normalizeSettingsSearchText("阴影", Locale.SIMPLIFIED_CHINESE) == "阴影")
    }

    @Test
    @Config(qualifiers = "es")
    fun dynamicPanelSubtitlesRenderLocalizedSpanishWithoutHardcodedEnglish() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SETTINGS, "prefs")
        app.host.openSettingsTargetKey.value = null
        app.host.setBatterySaverEnabled(true)
        app.host.setRlvaEnabled(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SettingsScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()

        // Graphics label on the hero banner uses Spanish Eco string (not hardcoded English)
        val _ = composeRule.onNodeWithText("30 FPS Eco ahorro", substring = true).assertIsDisplayed()

        // Search in Spanish using a localized concept query ("sombras" -> Graphics panel)
        composeRule.onNodeWithTag("settings_search_input").performTextInput("sombras")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("${SETTINGS_GRAPHICS_PANEL_KEY}_header").assertIsDisplayed()

        // Clear and search for RLVa panel -> subtitle must be Spanish "RLVa desactivado"
        val _ = composeRule.onNodeWithTag("settings_search_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_search_input").performTextInput("RLVa")
        composeRule.waitForIdle()
        val expectedRlvaDisabled = app.getString(R.string.settings_advanced_subtitle_rlva_disabled)
        assertEquals("RLVa desactivado", expectedRlvaDisabled)
        val _ = composeRule.onNodeWithText(expectedRlvaDisabled, substring = true).assertIsDisplayed()

        // Clear and search for Diagnostics panel without accent -> diacritic folding matches "diagnóstico"
        val _ = composeRule.onNodeWithTag("settings_search_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_search_input").performTextInput("diagnostico")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("${SETTINGS_DIAGNOSTICS_PANEL_KEY}_header").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("captura automática", substring = true).assertIsDisplayed()
    }

    @Test
    fun filterSettingsPanelsByCategoryScopesPanelsDeterministically() {
        assertEquals(
            SETTINGS_PANEL_DESCRIPTORS,
            filterSettingsPanelsByCategory(SETTINGS_PANEL_DESCRIPTORS, null),
        )
        for (category in SettingsPanelCategory.entries) {
            val filtered = filterSettingsPanelsByCategory(SETTINGS_PANEL_DESCRIPTORS, category)
            assertTrue("Category $category must match at least one panel", filtered.isNotEmpty())
            assertTrue("All filtered panels must belong to $category", filtered.all { it.category == category })
        }
        assertEquals(
            listOf(SETTINGS_GRAPHICS_PANEL_KEY),
            filterSettingsPanelsByCategory(SETTINGS_PANEL_DESCRIPTORS, SettingsPanelCategory.GRAPHICS).map { it.key },
        )
        assertEquals(
            listOf(
                SETTINGS_LOVENSE_PANEL_KEY,
                SETTINGS_ADVANCED_PANEL_KEY,
                SETTINGS_LOCAL_REGION_PANEL_KEY,
            ),
            filterSettingsPanelsByCategory(SETTINGS_PANEL_DESCRIPTORS, SettingsPanelCategory.INTEGRATIONS).map { it.key },
        )
    }

    @Test
    fun categoryPillsFilterPanelsCombineWithSearchResetAndDeepLink() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SETTINGS, "prefs")
        app.host.openSettingsTargetKey.value = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SettingsScreen(host = app.host)
            }
        }
        composeRule.waitForIdle()

        val allPill = composeRule.onNodeWithTag(settingsCategoryPillTag(null))
        val _ = allPill.assertIsDisplayed().assertIsSelected().assertHeightIsAtLeast(48.dp)

        // Category pills live in a ThemedFlowActionRow in the search header,
        // outside any scrollable parent: they wrap and are all displayed, so
        // performScrollTo() on a pill has no Scroll semantics parent to act on.
        for (category in SettingsPanelCategory.entries) {
            val pill = composeRule.onNodeWithTag(settingsCategoryPillTag(category))
            val _ = pill.assertIsDisplayed().assertIsNotSelected().assertHeightIsAtLeast(48.dp)
        }

        // Tap Graphics category pill -> only Graphics panel is shown
        val graphicsPill = composeRule.onNodeWithTag(settingsCategoryPillTag(SettingsPanelCategory.GRAPHICS))
        val _ = graphicsPill.assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val _ = graphicsPill.assertIsSelected()
        val _ = allPill.assertIsDisplayed().assertIsNotSelected()
        val _ = composeRule.onNodeWithTag("${SETTINGS_GRAPHICS_PANEL_KEY}_header").assertIsDisplayed()
        composeRule.onNodeWithTag("${SETTINGS_APPEARANCE_PANEL_KEY}_header").assertDoesNotExist()

        // Search for a panel in another category while Graphics is selected -> empty state
        composeRule.onNodeWithTag("settings_search_input").performTextInput("Lovense")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("settings_search_empty_state").assertIsDisplayed()

        // Empty-state reset clears both search text and category selection back to All
        val _ = composeRule.onNodeWithText(app.getString(R.string.settings_search_reset_action)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_search_empty_state").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_search_clear").assertDoesNotExist()
        val _ = allPill.assertIsDisplayed().assertIsSelected()
        val _ = composeRule.onNodeWithText(app.getString(R.string.settings_brand_header_title)).assertIsDisplayed()

        // Select Integrations category, search within it, then clear search (keeping Integrations active)
        val integrationsPill = composeRule.onNodeWithTag(settingsCategoryPillTag(SettingsPanelCategory.INTEGRATIONS))
        val _ = integrationsPill.assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        val _ = integrationsPill.assertIsSelected()
        val _ = composeRule.onNodeWithTag("${SETTINGS_LOVENSE_PANEL_KEY}_header").assertIsDisplayed()
        composeRule.onNodeWithTag("${SETTINGS_SECURITY_PANEL_KEY}_header").assertDoesNotExist()

        composeRule.onNodeWithTag("settings_search_input").performTextInput("RLVa")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("${SETTINGS_ADVANCED_PANEL_KEY}_header").assertIsDisplayed()
        composeRule.onNodeWithTag("${SETTINGS_LOVENSE_PANEL_KEY}_header").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("settings_search_clear").performClick()
        composeRule.waitForIdle()
        val _ = integrationsPill.assertIsDisplayed().assertIsSelected()
        val _ = composeRule.onNodeWithTag("${SETTINGS_LOVENSE_PANEL_KEY}_header").assertIsDisplayed()

        // Deep-link to a panel outside Integrations resets category to All, expands target, and scrolls to it
        app.host.openSettingsTargetKey.value = SETTINGS_BACKUP_RESTORE_RESET_PANEL_KEY
        composeRule.waitForIdle()
        assertNull(app.host.openSettingsTargetKey.value)
        val _ = allPill.assertIsDisplayed().assertIsSelected()
        val _ = composeRule.onNodeWithTag("settings_backup_export_button").assertIsDisplayed()

        // Switching SettingsScreen to cache sub-view hides category pills and retains full CacheSectionMode.ALL controls
        composeRule.runOnUiThread {
            app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SETTINGS, "cache")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_category_pill_bar").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("settings_cache_budget_slider").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("settings_cache_clear_current_grid").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("settings_cache_autopurge_switch").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("settings_cache_toggle_textures").performScrollTo().assertIsDisplayed()
    }
}
