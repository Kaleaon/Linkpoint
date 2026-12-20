package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral unit tests for [MoreRouteStack] and contract tests guarding tool consolidation
 * across MoreScreens, Root, AppearancePicker, OutfitsAppearanceScreen, InfoScreens, and AreaSearchPanel.
 */
class MoreNavigationAndConsolidationTest {

    private enum class Route {
        SETTINGS,
        DEVELOPER_SETTINGS,
        DIAGNOSTICS,
        CONTROLS,
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun multiHopMoreToSettingsToDeveloperToDiagnosticsStepsBackInOrder() {
        var stack = emptyList<Route>()
        stack = MoreRouteStack.push(stack, Route.SETTINGS)
        stack = MoreRouteStack.push(stack, Route.DEVELOPER_SETTINGS)
        stack = MoreRouteStack.push(stack, Route.DIAGNOSTICS)
        assertEquals(listOf(Route.SETTINGS, Route.DEVELOPER_SETTINGS, Route.DIAGNOSTICS), stack)

        val step1 = MoreRouteStack.stepBack(stack, returnDestination = null)
        assertEquals(listOf(Route.SETTINGS, Route.DEVELOPER_SETTINGS), step1.stack)
        assertNull(step1.restoredDestination)

        val step2 = MoreRouteStack.stepBack(step1.stack, returnDestination = null)
        assertEquals(listOf(Route.SETTINGS), step2.stack)
        assertNull(step2.restoredDestination)

        val step3 = MoreRouteStack.stepBack(step2.stack, returnDestination = null)
        assertTrue(step3.stack.isEmpty())
        assertNull(step3.restoredDestination)
    }

    @Test
    fun crossTabJumpFromWorldRestoresWorldWhenLeavingRootOfMoreStack() {
        var stack = listOf(Route.SETTINGS)
        stack = MoreRouteStack.push(stack, Route.DEVELOPER_SETTINGS)

        val backToSettings = MoreRouteStack.stepBack(stack, returnDestination = NavDestination.WORLD)
        assertEquals(listOf(Route.SETTINGS), backToSettings.stack)
        assertNull("Intermediate Back must stay on Settings, not jump to World", backToSettings.restoredDestination)

        val backToWorld = MoreRouteStack.stepBack(backToSettings.stack, returnDestination = NavDestination.WORLD)
        assertTrue(backToWorld.stack.isEmpty())
        assertEquals(NavDestination.WORLD, backToWorld.restoredDestination)
    }

    @Test
    fun pushAvoidsDuplicateConsecutiveEntriesAndEncodeDecodeRoundTrips() {
        val stack = MoreRouteStack.push(listOf(Route.SETTINGS), Route.SETTINGS)
        assertEquals(listOf(Route.SETTINGS), stack)

        val multi = listOf(Route.SETTINGS, Route.CONTROLS, Route.DIAGNOSTICS)
        val encoded = MoreRouteStack.encode(multi)
        assertEquals(listOf("SETTINGS", "CONTROLS", "DIAGNOSTICS"), encoded)

        val decoded = MoreRouteStack.decode(encoded + "UNKNOWN_REMOVED_ROUTE", Route.entries)
        assertEquals(multi, decoded)

        val emptyStep = MoreRouteStack.stepBack(emptyList<Route>(), returnDestination = NavDestination.WORLD)
        assertTrue(emptyStep.stack.isEmpty())
        assertNull(emptyStep.restoredDestination)
    }

    @Test
    fun settingsScreenUsesCompactAppearanceLauncherAndRemovesDuplicatedDeveloperToggles() {
        val moreSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt") +
            "\n" + readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt")
        val pickerSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AppearancePicker.kt")
        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        assertTrue("SettingsScreen must use compact AppearanceStudioLauncherCard", moreSrc.contains("AppearanceStudioLauncherCard("))
        assertTrue("SettingsScreen must open AppearanceBottomSheet", moreSrc.contains("AppearanceBottomSheet("))
        assertFalse("SettingsScreen must not embed inline AppearanceSettingsPanel", moreSrc.contains("AppearanceSettingsPanel("))
        assertTrue("AppearanceStudioLauncherCard must expose launcher testTag", pickerSrc.contains("settings_open_appearance_studio"))

        assertTrue("SettingsScreen must keep settings_open_developer_settings", moreSrc.contains("settings_open_developer_settings"))
        assertFalse("SettingsScreen must not duplicate crash capture toggle", moreSrc.contains("settings_bug_capture_toggle"))
        assertFalse("SettingsScreen must not duplicate 3D scene inspector toggle", moreSrc.contains("settings_developer_mode_toggle"))
        assertFalse("SettingsScreen must not duplicate hide-self-in-mouselook toggle", moreSrc.contains("settings_hide_self_mouselook_toggle"))
        assertFalse("SettingsScreen must not duplicate bug reports button", moreSrc.contains("settings_open_bug_reports"))

        assertTrue("MoreScreen must use saveable backStack instead of single-slot returnScreen", moreSrc.contains("var backStack by rememberSaveable("))
        assertFalse("MoreScreen must not retain single-slot returnScreen", moreSrc.contains("returnScreen"))
        assertTrue("MoreScreen must expose return tab chip", moreSrc.contains("more_return_tab_chip"))
        assertTrue("Root must track returnDestination for World -> Graphics Settings return", rootSrc.contains("var returnDestination by rememberSaveable"))
        assertTrue("Root onOpenGraphicsSettings must store NavDestination.WORLD", rootSrc.contains("returnDestination = NavDestination.WORLD"))
    }

    @Test
    fun outfitsInventoryAndAreaSearchConsolidateDuplicateToolsAndRemoveDeadScreens() {
        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val infoSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt")
        val areaSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AreaSearchPanel.kt")
        val moreSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")

        assertTrue("Unified shell must keep Outfits tab tag", rootSrc.contains("outfits_tab_outfits"))
        assertTrue("Unified shell must keep Appearance tab tag", rootSrc.contains("outfits_tab_appearance"))
        assertFalse("Unified shell must remove redundant Body Shape tab tag", rootSrc.contains("outfits_tab_shape"))
        assertFalse("Unified shell must remove redundant Body Shape Studio tab tag", rootSrc.contains("outfits_tab_shape_studio"))
        assertFalse("OutfitsAppearanceScreen must remove BodyShapeSlidersTab", outfitsSrc.contains("fun BodyShapeSlidersTab"))
        assertFalse("OutfitsAppearanceScreen must remove BodyShapeStudioTab", outfitsSrc.contains("fun BodyShapeStudioTab"))
        assertFalse("OutfitsAppearanceScreen must remove Wear & Rez tab", outfitsSrc.contains("outfits_tab_wear"))
        assertFalse("OutfitsAppearanceScreen must remove Upload tab", outfitsSrc.contains("outfits_tab_upload"))
        assertFalse("OutfitsAppearanceScreen must remove InventoryWearAndRezTab", outfitsSrc.contains("InventoryWearAndRezTab"))
        assertFalse("OutfitsAppearanceScreen must remove TextureUploadTab", outfitsSrc.contains("TextureUploadTab"))

        val dialogsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/InventoryDialogs.kt")
        val worldSheetSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldActionSheet.kt")

        assertTrue(
            "InventoryScreen must support slot attachment via AttachmentPointPickerDialog",
            infoSrc.contains("AttachmentPointPickerDialog(") && infoSrc.contains("inventory_sheet_attach_slot"),
        )
        assertFalse("InventoryActionBottomSheet must not render inline 56-chip AttachmentPoints.ALL strip", infoSrc.contains("AttachmentPoints.ALL"))
        assertTrue("InventoryScreen must support detach", infoSrc.contains("detachInventoryItem") && infoSrc.contains("inventory_sheet_detach_item"))
        assertTrue("InventoryScreen must support rez", infoSrc.contains("rezInventoryItem") && infoSrc.contains("inventory_sheet_rez_item"))
        assertTrue("InventoryScreen must retain asset upload", infoSrc.contains("inventory_upload_asset"))

        assertTrue("InventoryActionBottomSheet must retain single Share row", infoSrc.contains("inventory_sheet_share"))
        assertFalse("InventoryActionBottomSheet must remove duplicate Give to resident row", infoSrc.contains("inventory_sheet_give_to_resident"))
        assertFalse("InfoScreens must remove GiveInventoryItemDialog", infoSrc.contains("fun GiveInventoryItemDialog("))
        assertTrue("InventoryActionBottomSheet must retain single Properties row", infoSrc.contains("inventory_sheet_properties"))
        assertFalse("InventoryActionBottomSheet must remove duplicate Item Properties row", infoSrc.contains("inventory_sheet_item_properties"))
        assertFalse("InfoScreens must remove ItemPropertiesDialog", infoSrc.contains("fun ItemPropertiesDialog("))

        assertTrue(
            "ResidentPickerDialog must support directory search and UUID fallback",
            dialogsSrc.contains("inventory_share_tab_search") &&
                dialogsSrc.contains("host.session.searchPeople") &&
                dialogsSrc.contains("parseFallbackUuid("),
        )
        assertTrue(
            "InventoryPropertiesSheet must expose Creator, Item, and Asset UUID copy buttons",
            dialogsSrc.contains("inventory_properties_copy_creator_uuid") &&
                dialogsSrc.contains("inventory_properties_copy_item_uuid") &&
                dialogsSrc.contains("inventory_properties_copy_asset_uuid"),
        )

        assertFalse("WorldActionSheet must remove global Quick-Touch chip", worldSheetSrc.contains("world_action_quick_touch"))
        assertTrue(
            "WorldActionSheet must group object chips into Primary, Build & Inventory, and Danger & Moderation",
            worldSheetSrc.contains("ThemedSectionTitle(stringResource(R.string.theme_studio_token_pri))") &&
                worldSheetSrc.contains("title = stringResource(R.string.world_action_section_build_inventory)") &&
                worldSheetSrc.contains("title = stringResource(R.string.world_action_section_danger_moderation)"),
        )
        assertTrue(
            "WorldActionSheet must group avatar chips into Interact and Moderation",
            worldSheetSrc.contains("ThemedSectionTitle(stringResource(R.string.world_action_section_interact))") &&
                worldSheetSrc.contains("title = stringResource(R.string.world_action_section_moderation)"),
        )

        assertFalse("MoreScreens must remove MoreScreen.OBJECTS", moreSrc.contains("MoreScreen.OBJECTS"))
        assertFalse("InfoScreens must delete ParcelScreen", infoSrc.contains("fun ParcelScreen("))
        assertFalse("InfoScreens must delete ObjectsScreen", infoSrc.contains("fun ObjectsScreen("))

        assertTrue("AreaSearchPanel must support sitOn", areaSrc.contains("session.sitOn(") && areaSrc.contains("area_search_sit_"))
        assertTrue("AreaSearchPanel must support standUp", areaSrc.contains("session.standUp()") && areaSrc.contains("area_search_stand_"))
        assertTrue("AreaSearchPanel must open ObjectDetailsDialog", areaSrc.contains("ObjectDetailsDialog(") && areaSrc.contains("area_search_inspect_"))
    }

    @Test
    fun areaSearchResultRowUsesEventSeatForSitStandAndOverflowMenuForSecondaryActions() {
        val areaSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AreaSearchPanel.kt")
        val rowStart = areaSrc.indexOf("private fun AreaSearchResultRow(")
        assertTrue("AreaSearchResultRow must exist in AreaSearchPanel.kt", rowStart >= 0)
        val rowSrc = areaSrc.substring(rowStart)

        assertTrue(
            "AreaSearchResultRow must use Icons.Filled.EventSeat for sit and stand controls",
            rowSrc.contains("Icons.Filled.EventSeat") &&
                rowSrc.indexOf("Icons.Filled.EventSeat") != rowSrc.lastIndexOf("Icons.Filled.EventSeat"),
        )
        assertTrue(
            "AreaSearchResultRow must render DropdownMenu with Icons.Filled.MoreVert for secondary actions",
            rowSrc.contains("Icons.Filled.MoreVert") &&
                rowSrc.contains("DropdownMenu(") &&
                rowSrc.contains("DropdownMenuItem(") &&
                rowSrc.contains("area_search_more_"),
        )
        assertTrue(
            "AreaSearchResultRow must render primary actions as labeled 48dp ThemedHudChip controls",
            rowSrc.contains("ThemedHudChip(") && rowSrc.contains("minHeight = 48.dp"),
        )
        for (tag in listOf(
            "area_search_row_",
            "area_search_touch_",
            "area_search_sit_",
            "area_search_stand_",
            "area_search_inspect_",
            "area_search_profile_btn",
            "area_search_more_",
        )) {
            assertTrue("AreaSearchResultRow must preserve testTag $tag", rowSrc.contains(tag))
        }
        assertTrue(
            "AreaSearchResultRow must hide overflow trigger when no secondary actions exist",
            rowSrc.contains("hasOverflowActions"),
        )
        assertTrue(
            "AreaSearchPanel must resolve the current seat object from scene parentId per row",
            areaSrc.contains("resolveSeatedObjectLocalId(") &&
                rowSrc.contains("isSeatedOnItem"),
        )
    }

    @Test
    fun areaSearchResolveSeatedObjectLocalIdMatchesCurrentSeatAndLinksetRootOnly() {
        val scene = app.linkpoint.core.scene.SceneStore()
        val selfId = java.util.UUID.randomUUID()
        val chairId = java.util.UUID.randomUUID()
        val sofaRootId = java.util.UUID.randomUUID()
        val sofaCushionId = java.util.UUID.randomUUID()

        fun sendUpdate(spec: app.linkpoint.core.mock.ObjectSpec) {
            scene.process(
                app.linkpoint.core.net.Received(
                    app.linkpoint.core.net.Msg.ObjectUpdate,
                    app.linkpoint.core.mock.ObjectPackets.full(spec),
                ),
            )
        }

        sendUpdate(
            app.linkpoint.core.mock.ObjectSpec(
                localId = 100L,
                fullId = chairId,
                parent = 0L,
                pcode = app.linkpoint.core.scene.PCode.PRIM,
                position = app.linkpoint.core.scene.Vec3(128f, 128f, 25f),
            ),
        )
        sendUpdate(
            app.linkpoint.core.mock.ObjectSpec(
                localId = 200L,
                fullId = sofaRootId,
                parent = 0L,
                pcode = app.linkpoint.core.scene.PCode.PRIM,
                position = app.linkpoint.core.scene.Vec3(130f, 128f, 25f),
            ),
        )
        sendUpdate(
            app.linkpoint.core.mock.ObjectSpec(
                localId = 201L,
                fullId = sofaCushionId,
                parent = 200L,
                pcode = app.linkpoint.core.scene.PCode.PRIM,
                position = app.linkpoint.core.scene.Vec3(0f, 0f, 0.5f),
            ),
        )

        // Ground-sitting: avatar has parentId == 0 -> no object row matches.
        sendUpdate(
            app.linkpoint.core.mock.ObjectSpec(
                localId = 1L,
                fullId = selfId,
                parent = 0L,
                pcode = app.linkpoint.core.scene.PCode.AVATAR,
                position = app.linkpoint.core.scene.Vec3(128f, 128f, 25f),
            ),
        )
        org.junit.Assert.assertEquals(null, resolveSeatedObjectLocalId(scene, selfId, isSeated = true))

        // Seated on chair root prim #100 -> matches 100L only.
        sendUpdate(
            app.linkpoint.core.mock.ObjectSpec(
                localId = 1L,
                fullId = selfId,
                parent = 100L,
                pcode = app.linkpoint.core.scene.PCode.AVATAR,
                position = app.linkpoint.core.scene.Vec3(0f, 0f, 0.5f),
            ),
        )
        org.junit.Assert.assertEquals(100L, resolveSeatedObjectLocalId(scene, selfId, isSeated = true))
        org.junit.Assert.assertEquals(null, resolveSeatedObjectLocalId(scene, selfId, isSeated = false))

        // Seated on child prim #201 of sofa linkset #200 -> resolves to root prim #200.
        sendUpdate(
            app.linkpoint.core.mock.ObjectSpec(
                localId = 1L,
                fullId = selfId,
                parent = 201L,
                pcode = app.linkpoint.core.scene.PCode.AVATAR,
                position = app.linkpoint.core.scene.Vec3(0f, 0f, 0.5f),
            ),
        )
        org.junit.Assert.assertEquals(200L, resolveSeatedObjectLocalId(scene, selfId, isSeated = true))
    }
}
