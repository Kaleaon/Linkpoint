package app.linkpoint.viewer.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Contract test verifying parity between the bundled `navigation-taxonomy.v1.json` contract
 * (mirrored from `linkpoint-design/docs/navigation-taxonomy.v1.json`) and Android's
 * [MoreSection] / [MoreScreen] definitions.
 */
class MoreHubTaxonomyContractTest {

    private companion object {
        private const val TAXONOMY_RESOURCE = "navigation/navigation-taxonomy.v1.json"

        private val TAXONOMY_CATEGORY_TO_SECTION: Map<String, MoreSection> = linkedMapOf(
            "World and Assets" to MoreSection.WORLD_AND_ASSETS,
            "Social and Grid" to MoreSection.SOCIAL_AND_GRID,
            "System and Account" to MoreSection.SYSTEM_AND_ACCOUNT,
        )

        private val SECTION_TO_STRING_NAME: Map<MoreSection, String> = mapOf(
            MoreSection.WORLD_AND_ASSETS to "more_section_world_and_assets",
            MoreSection.SOCIAL_AND_GRID to "more_section_social_and_grid",
            MoreSection.SYSTEM_AND_ACCOUNT to "more_section_system_and_account",
        )

        /**
         * Explicit mapping from canonical `navigation-taxonomy.v1.json` destination IDs
         * (including cross-platform aliases like `Objects -> AREA_SEARCH`, `Mute List -> BLOCKED`,
         * `Search -> GRID_SEARCH`, `Inventory -> INVENTORY`, `Profile -> PROFILE`) to [MoreScreen].
         */
        private val TAXONOMY_ID_TO_MORE_SCREEN: Map<String, MoreScreen> = linkedMapOf(
            "Inventory" to MoreScreen.INVENTORY,
            "Teleport" to MoreScreen.TELEPORT,
            "Outfits" to MoreScreen.OUTFITS,
            "Objects" to MoreScreen.AREA_SEARCH,
            "Parcel" to MoreScreen.PARCEL,
            "Profile" to MoreScreen.PROFILE,
            "Groups" to MoreScreen.GROUPS,
            "Notices" to MoreScreen.NOTICES,
            "Transactions" to MoreScreen.TRANSACTIONS,
            "Mute List" to MoreScreen.BLOCKED,
            "Search" to MoreScreen.GRID_SEARCH,
            "Settings" to MoreScreen.SETTINGS,
            "Cache" to MoreScreen.CACHE,
            "Diagnostics" to MoreScreen.DIAGNOSTICS,
            "Offline Grid" to MoreScreen.OFFLINE_GRID,
            "Grid Console" to MoreScreen.GRID_CONSOLE,
            "GESTURES" to MoreScreen.GESTURES,
            "ASSET_UPLOAD" to MoreScreen.ASSET_UPLOAD,
            "CONTROLS" to MoreScreen.CONTROLS,
            "DESTINATIONS" to MoreScreen.DESTINATIONS,
            "SOUND" to MoreScreen.SOUND,
            "ASSET_BLACKLIST" to MoreScreen.ASSET_BLACKLIST,
            "CALENDAR" to MoreScreen.CALENDAR,
            "MCP_AGENT" to MoreScreen.MCP_AGENT,
            "HELP_GRID_STATUS" to MoreScreen.HELP_GRID_STATUS,
            "REPORT_ABUSE" to MoreScreen.REPORT_ABUSE,
            "DEVELOPER_SETTINGS" to MoreScreen.DEVELOPER_SETTINGS,
        )

        /** Deduplicated from sectioned rows because they have dedicated surfaces (primary tab / My Profile hero card). */
        private val DEDUPLICATED_MORE_SCREENS: Set<MoreScreen> = setOf(
            MoreScreen.INVENTORY,
            MoreScreen.PROFILE,
        )

        /** Android-specific quick tile supplementing the taxonomy destinations. */
        private val ANDROID_EXTRA_QUICK_TILES: Set<MoreScreen> = setOf(
            MoreScreen.PLACES,
        )

        /** Android-specific sectioned screens supplementing v1 taxonomy destinations. */
        private val ANDROID_EXTRA_SECTIONED_SCREENS: Map<MoreScreen, MoreSection> = mapOf(
            MoreScreen.EXPERIENCES to MoreSection.SOCIAL_AND_GRID,
        )
    }

    private fun loadBundledTaxonomyJson(): String {
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream(TAXONOMY_RESOURCE)) {
            "Missing bundled taxonomy resource: $TAXONOMY_RESOURCE"
        }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun loadEnglishShellStrings(): Map<String, String> {
        val candidates = listOf(
            File("src/main/res/values/strings_shell.xml"),
            File("app/src/main/res/values/strings_shell.xml"),
        )
        val xmlFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate values/strings_shell.xml from ${File(".").absolutePath}")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("string")
        val map = mutableMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as org.w3c.dom.Element
            map[el.getAttribute("name")] = el.textContent
        }
        return map
    }

    private fun JsonArray.toStringList(): List<String> = map { it.jsonPrimitive.content }

    private fun validateTaxonomyParity(taxonomyJson: String): List<String> {
        val violations = mutableListOf<String>()
        val root = Json.parseToJsonElement(taxonomyJson).jsonObject
        val categories = root.getValue("moreCategories").jsonArray.toStringList()

        val mappedSections = mutableListOf<MoreSection>()
        for (category in categories) {
            val section = TAXONOMY_CATEGORY_TO_SECTION[category]
            if (section == null) {
                violations += "Unmapped canonical category: '$category'"
            } else {
                mappedSections += section
            }
        }
        if (mappedSections != MoreSection.entries) {
            violations += "MoreSection order mismatch: expected $mappedSections from taxonomy, actual ${MoreSection.entries}"
        }

        val destinations = root.getValue("moreHubDestinations").jsonArray
        val seenAndroidScreens = mutableSetOf<MoreScreen>()
        for (destElem in destinations) {
            val entry = destElem.jsonObject
            val id = entry.getValue("id").jsonPrimitive.content
            val category = entry.getValue("category").jsonPrimitive.content
            val platforms = entry.getValue("platforms").jsonArray.toStringList()

            if ("android" !in platforms) {
                if (id in TAXONOMY_ID_TO_MORE_SCREEN) {
                    violations += "Non-Android taxonomy entry '$id' must not be mapped to MoreScreen"
                }
                if (MoreScreen.entries.any { it.name.equals(id, ignoreCase = true) }) {
                    violations += "Non-Android taxonomy entry '$id' must not exist in MoreScreen"
                }
                continue
            }

            val expectedSection = TAXONOMY_CATEGORY_TO_SECTION[category]
            if (expectedSection == null) {
                violations += "Android destination '$id' references unknown category '$category'"
                continue
            }

            val screen = TAXONOMY_ID_TO_MORE_SCREEN[id]
            if (screen == null) {
                violations += "Android destination '$id' (category '$category') is unmapped in TAXONOMY_ID_TO_MORE_SCREEN"
                continue
            }

            seenAndroidScreens += screen
            when {
                screen in DEDUPLICATED_MORE_SCREENS -> {
                    if (screen.section != null || screen.isQuickTile) {
                        violations += "Deduplicated screen ${screen.name} ('$id') must have section=null and isQuickTile=false"
                    }
                }

                screen.isQuickTile -> {
                    if (screen.section != null) {
                        violations += "Quick tile ${screen.name} ('$id') must not also appear as a sectioned row (section=${screen.section})"
                    }
                }

                else -> {
                    if (screen.section != expectedSection) {
                        violations += "Destination '$id' (${screen.name}) assigned to ${screen.section}, expected $expectedSection ('$category')"
                    }
                }
            }
        }

        for ((screen, expectedSection) in ANDROID_EXTRA_SECTIONED_SCREENS) {
            if (screen.isQuickTile || screen.section != expectedSection) {
                violations += "Android extra screen ${screen.name} assigned to section=${screen.section} (isQuickTile=${screen.isQuickTile}), expected $expectedSection"
            }
        }

        val accountedScreens = seenAndroidScreens + ANDROID_EXTRA_QUICK_TILES + ANDROID_EXTRA_SECTIONED_SCREENS.keys
        val unaccountedScreens = MoreScreen.entries.toSet() - accountedScreens
        if (unaccountedScreens.isNotEmpty()) {
            violations += "MoreScreen entries not accounted for in taxonomy contract: $unaccountedScreens"
        }

        return violations
    }

    @Test
    fun bundledNavigationTaxonomyMatchesMoreSectionsAndMoreScreenEnum() {
        val rawJson = loadBundledTaxonomyJson()
        val violations = validateTaxonomyParity(rawJson)
        assertTrue(
            "Taxonomy parity violations found:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )

        val root = Json.parseToJsonElement(rawJson).jsonObject
        val expectedCategoryTitles = root.getValue("moreCategories").jsonArray.toStringList()
        val englishStrings = loadEnglishShellStrings()
        val actualCategoryTitles = MoreSection.entries.map { section ->
            val key = requireNotNull(SECTION_TO_STRING_NAME[section]) { "Missing string key for $section" }
            requireNotNull(englishStrings[key]) { "Missing English string '$key' in values/strings_shell.xml" }
        }
        assertEquals(
            "English strings_shell.xml More section titles must match canonical moreCategories in order",
            expectedCategoryTitles,
            actualCategoryTitles,
        )
    }

    @Test
    fun designOnlyLoginEntryIsExcludedFromAndroidMoreHub() {
        val root = Json.parseToJsonElement(loadBundledTaxonomyJson()).jsonObject
        val destinations = root.getValue("moreHubDestinations").jsonArray
        val loginEntry = destinations
            .map { it.jsonObject }
            .firstOrNull { it.getValue("id").jsonPrimitive.content == "Login" }
        assertTrue("Bundled taxonomy must retain design-only Login entry", loginEntry != null)
        val platforms = loginEntry!!.getValue("platforms").jsonArray.toStringList()
        assertEquals(listOf("design"), platforms)
        assertFalse("Login must not be mapped in Android taxonomy map", "Login" in TAXONOMY_ID_TO_MORE_SCREEN)
        assertFalse("Login must not exist in MoreScreen enum", MoreScreen.entries.any { it.name == "LOGIN" })
    }

    @Test
    fun validatorFailsWhenMockCategoryMismatchesCanonicalTaxonomy() {
        val root = Json.parseToJsonElement(loadBundledTaxonomyJson()).jsonObject.toMutableMap()
        root["moreCategories"] = buildJsonArray {
            add(JsonPrimitive("Avatar & Creation"))
            add(JsonPrimitive("Social and Grid"))
            add(JsonPrimitive("System and Account"))
        }
        val violations = validateTaxonomyParity(JsonObject(root).toString())
        assertTrue(
            "Expected validator to fail on legacy/mismatched category name",
            violations.any { it.contains("Avatar & Creation") },
        )
    }

    @Test
    fun validatorFailsWhenMockDestinationIsUnmapped() {
        val root = Json.parseToJsonElement(loadBundledTaxonomyJson()).jsonObject.toMutableMap()
        val destinations = root.getValue("moreHubDestinations").jsonArray.toMutableList()
        destinations += buildJsonObject {
            put("id", "UNMAPPED_TOOL")
            put("label", "Unmapped Tool")
            put("category", "System and Account")
            put("platforms", buildJsonArray { add(JsonPrimitive("android")) })
        }
        root["moreHubDestinations"] = JsonArray(destinations)
        val violations = validateTaxonomyParity(JsonObject(root).toString())
        assertTrue(
            "Expected validator to fail on unmapped Android-visible destination",
            violations.any { it.contains("UNMAPPED_TOOL") && it.contains("unmapped") },
        )
    }

    @Test
    fun validatorFailsWhenMockDestinationHasWrongSection() {
        val root = Json.parseToJsonElement(loadBundledTaxonomyJson()).jsonObject.toMutableMap()
        val destinations = root.getValue("moreHubDestinations").jsonArray.map { elem ->
            val entry = elem.jsonObject
            if (entry.getValue("id").jsonPrimitive.content == "Cache") {
                JsonObject(entry.toMutableMap().apply { put("category", JsonPrimitive("World and Assets")) })
            } else {
                entry
            }
        }
        root["moreHubDestinations"] = JsonArray(destinations)
        val violations = validateTaxonomyParity(JsonObject(root).toString())
        assertTrue(
            "Expected validator to fail when destination category disagrees with MoreScreen.section",
            violations.any { it.contains("Cache") && it.contains("WORLD_AND_ASSETS") },
        )
    }
}
