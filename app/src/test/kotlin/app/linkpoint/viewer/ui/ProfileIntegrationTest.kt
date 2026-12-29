package app.linkpoint.viewer.ui

import app.linkpoint.core.net.Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Regression guardrails for full self and resident profiles (Firestorm / Official Viewer parity):
 * - Every resident profile entry point routes through [ProfileExtrasDialog] (About, Picks,
 *   Classifieds, Private Notes) instead of a read-only summary dialog.
 * - Self-profile ("My Profile") entry points exist across all 8 Layout Pack shells, People,
 *   and More, plus resident profile entry points in Local/Group Chat, IM headers, Area Search,
 *   World Object Details, Contacts, and Grid Search.
 * - Pick and classified teleports run via host-scoped [app.linkpoint.viewer.ViewerHost.teleportToLocation]
 *   so dismissing the dialog never cancels the teleport coroutine.
 */
class ProfileIntegrationTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromRoot = File("app/$relativePath")
        if (fromRoot.exists()) return fromRoot
        return direct
    }

    @Test
    fun profileSupportHelpersParseCategoriesUuidsAndLocationsCleanly() {
        assertEquals(ClassifiedCategory.SPECIAL_ATTRACTION, ClassifiedCategory.fromId(4))
        assertEquals(ClassifiedCategory.SHOPPING, ClassifiedCategory.fromId(999))

        assertNull(parseOptionalUuid("").getOrThrow())
        assertNull(parseOptionalUuid(Messages.NULL_UUID.toString()).getOrThrow())
        val sample = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00")
        assertEquals(sample, parseOptionalUuid("  $sample  ").getOrThrow())
        assertTrue(parseOptionalUuid("not-a-uuid").isFailure)

        val (lx, ly, lz) = globalToLocalCoords(256128.0, 256064.0, 22.5)
        assertEquals(128f, lx, 1e-3f)
        assertEquals(64f, ly, 1e-3f)
        assertEquals(22.5f, lz, 1e-3f)
        assertEquals("Ahern (128, 64, 22)", formatGlobalLocation("Ahern", 256128.0, 256064.0, 22.5))
    }

    @Test
    fun profileDialogDelegatesToFullTabbedProfileExtrasDialogWithActions() {
        val infoSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertTrue(
            "ProfileDialog must delegate to ProfileExtrasDialog so all callers get full profiles",
            infoSrc.contains("ProfileExtrasDialog("),
        )
        assertTrue(
            "ProfileDialog must preserve Pay L$ resident action",
            infoSrc.contains("host.openPaymentModal(PaymentTarget.Resident("),
        )
        assertTrue(
            "ProfileDialog must wire Send IM action",
            infoSrc.contains("host.imTarget.value = id to"),
        )
    }

    @Test
    fun profileExtrasDialogExposesFullDesktopParityTabsEditingAndSocialActions() {
        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ProfileExtrasDialog.kt").readText()
        val supportSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ProfileExtrasSupport.kt").readText()
        val pickerSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ProfileInventoryTexturePicker.kt").readText()
        assertTrue("Must use theme-adaptive ThemedDialog", src.contains("ThemedDialog"))
        assertFalse("Dialog must not hardcode Color(...) literals", Regex("""\bColor\s*\(""").containsMatchIn(src))
        assertFalse("Support must not hardcode Color(...) literals", Regex("""\bColor\s*\(""").containsMatchIn(supportSrc))
        assertFalse("Picker must not hardcode Color(...) literals", Regex("""\bColor\s*\(""").containsMatchIn(pickerSrc))
        assertFalse("Must not use raw Material Switch", Regex("""\bSwitch\s*\(""").containsMatchIn(src))
        assertFalse("Must not use raw Material Checkbox", Regex("""\bCheckbox\s*\(""").containsMatchIn(src))

        // Core 5 tabs (About, Groups, Picks, Classifieds, Notes)
        assertTrue("Must expose About tab", src.contains("profile_tab_about"))
        assertTrue("Must expose Groups tab", src.contains("profile_tab_groups"))
        assertTrue("Must expose Picks tab", src.contains("profile_tab_picks"))
        assertTrue("Must expose Classifieds tab", src.contains("profile_tab_classifieds"))
        assertTrue("Must expose Notes tab", src.contains("profile_tab_notes"))

        // Display name editing, Groups inspector, and Inventory Texture Picker
        assertTrue("Must expose Edit Display Name action gated by capability", src.contains("profile_edit_display_name_btn"))
        assertTrue("Must guard Edit Display Name behind canSetDisplayName", src.contains("host.session.canSetDisplayName"))
        assertTrue("Must mount InventoryTexturePickerDialog", src.contains("InventoryTexturePickerDialog("))
        assertTrue("Must allow picking SL portrait from inventory", src.contains("profile_pick_sl_portrait_btn"))
        assertTrue("Must allow clearing SL portrait", src.contains("profile_clear_sl_portrait_btn"))
        assertTrue("Must allow toggling manual UUID fields", src.contains("profile_advanced_uuid_toggle"))
        assertTrue("Group inspector must fetch full group profile via requestGroupProfileAsync", pickerSrc.contains("requestGroupProfileAsync("))
        assertTrue("Texture picker must expose search input", pickerSrc.contains("profile_texture_picker_search"))
        assertTrue("Texture picker must expose Clear Portrait action", pickerSrc.contains("profile_texture_picker_clear_btn"))

        // About: portraits, SL + FL bio & image editing, publish flag, partner jump, copy UUID
        assertTrue("Must display SL portrait preview", src.contains("profile_sl_portrait"))
        assertTrue("Must display FL portrait preview", src.contains("profile_fl_portrait"))
        assertTrue("Must allow jumping to Partner profile", src.contains("profile_partner_btn"))
        assertTrue("Must allow copying resident UUID", src.contains("profile_copy_uuid_btn"))
        assertTrue("Must allow editing Second Life bio", src.contains("profile_bio_input"))
        assertTrue("Must allow editing First Life bio", src.contains("profile_fl_bio_input"))
        assertTrue("Must allow editing First Life photo UUID", src.contains("profile_fl_image_uuid_input"))
        assertTrue("Must expose search visibility toggle", src.contains("profile_allow_publish_switch"))
        assertTrue("Must pass First Life bio when updating own profile", src.contains("flAbout ="))

        // Picks: create, edit, relocate, delete, host-scoped teleport
        assertTrue("Must allow editing existing picks", src.contains("profile_pick_edit_btn"))
        assertTrue("Must allow relocating or preserving pick coordinates", src.contains("profile_pick_relocate_switch"))

        // Classifieds: create, edit, fee, category, auto-renew, mature, relocate, host-scoped teleport
        assertTrue("Must allow editing existing classifieds", src.contains("profile_classified_edit_btn"))
        assertTrue("Must allow configuring classified listing fee", src.contains("profile_classified_fee_input"))
        assertTrue("Must allow configuring classified auto-renew flag", src.contains("profile_classified_autorenew_switch"))
        assertTrue("Must allow configuring classified mature flag", src.contains("profile_classified_mature_switch"))
        assertTrue("Must allow relocating or preserving classified coordinates", src.contains("profile_classified_relocate_switch"))

        // Notes & social actions
        assertTrue("Must allow saving private notes", src.contains("profile_save_notes_btn"))
        assertTrue("Must expose Offer TP action", src.contains("profile_offer_tp_btn"))
        assertTrue("Must expose Add Friend action", src.contains("profile_add_friend_btn"))
        assertTrue("Must expose Block/Unblock action", src.contains("profile_block_btn"))
        assertTrue(
            "Must teleport via host.teleportToLocation so dialog dismissal cannot cancel teleport",
            Regex("""host\.teleportToLocation\(""").findAll(src).count() >= 2,
        )
    }

    @Test
    fun myProfileAndResidentEntryPointsAreWiredAcrossShellsAndScreens() {
        val rootSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        assertTrue("Root must collect host.profileTarget", rootSrc.contains("host.profileTarget.collectAsState()"))
        assertTrue("Root must mount ProfileDialog for profileTarget", rootSrc.contains("ProfileDialog("))
        assertTrue("HeaderActionIcons must expose topbar_my_profile_button", rootSrc.contains("topbar_my_profile_button"))
        assertTrue(
            "HeaderActionIcons(ShellChromeState) must forward state.onOpenMyProfile",
            rootSrc.contains("onOpenMyProfile = state.onOpenMyProfile"),
        )
        assertTrue(
            "ShellHeaderRow must default trailingActions to HeaderActionIcons(state)",
            rootSrc.contains("trailingActions: @Composable () -> Unit = { HeaderActionIcons(state) }"),
        )
        val shellHeaderOrActions = Regex("""(ShellHeaderRow\(\s*state\s*=\s*state|HeaderActionIcons\(\s*state\s*\))""")
        val rootShellsSrc = rootSrc.substringAfter("private fun PolishedGlassShell(")
        assertEquals(
            "All Root Layout Pack shell branches (including LcarsSplitFrameShell wide + compact) must render ShellHeaderRow or HeaderActionIcons(state)",
            9,
            shellHeaderOrActions.findAll(rootShellsSrc).count(),
        )
        val designShellsSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/DesignPackShells.kt").readText()
        assertEquals(
            "All 4 DesignPackShells must render ShellHeaderRow or HeaderActionIcons(state)",
            4,
            shellHeaderOrActions.findAll(designShellsSrc).count(),
        )
        val classicShellsSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ClassicAppShells.kt").readText()
        assertEquals(
            "All 5 ClassicAppShells must render ShellHeaderRow or HeaderActionIcons(state)",
            5,
            shellHeaderOrActions.findAll(classicShellsSrc).count(),
        )

        val moreSrc = listOf("MoreScreens.kt", "ContactsScreen.kt", "ProfileScreen.kt")
            .joinToString("\n") { resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/$it").readText() }
        assertTrue("MoreScreen must expose My Profile entry", moreSrc.contains("more_item_my_profile"))
        assertTrue("MoreScreen My Profile entry must call host.openOwnProfile()", moreSrc.contains("host.openOwnProfile()"))
        assertTrue("ContactsScreen must expose Open Profile button", moreSrc.contains("contact_open_profile_"))

        val peopleSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt").readText()
        assertTrue("FriendsScreen must expose My Profile button", peopleSrc.contains("people_my_profile_button"))
        assertTrue("FriendsScreen My Profile button must call host::openOwnProfile", peopleSrc.contains("host::openOwnProfile"))

        val chatSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        val chatRichSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatRichContent.kt").readText()
        assertTrue("IM conversation header must expose profile button", chatSrc.contains("im_open_profile_button"))
        assertTrue("ChatScreen must open message action sheet on message interaction", chatSrc.contains("ChatMessageActionSheet("))
        assertTrue("Message action sheet must expose Open Profile action", chatRichSrc.contains("chat_message_action_profile"))
        assertTrue("Group roster panel must expose participant profile action", chatRichSrc.contains("group_roster_profile_"))
        assertTrue("ChatScreen must call host.openProfile", chatSrc.contains("host.openProfile("))

        val areaSearchSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/AreaSearchPanel.kt").readText()
        assertTrue("AreaSearchPanel must expose profile button", areaSearchSrc.contains("area_search_profile_btn"))
        assertTrue("AreaSearchPanel must call host.openProfile", areaSearchSrc.contains("host.openProfile("))

        val worldSheetSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldActionSheet.kt").readText()
        assertTrue("WorldActionSheet details must expose Owner Profile button", worldSheetSrc.contains("world_details_owner_profile"))
        assertTrue("WorldActionSheet details must expose Creator Profile button", worldSheetSrc.contains("world_details_creator_profile"))

        val searchSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt").readText()
        assertTrue("GridSearchScreen must open parcel details", searchSrc.contains("requestParcelInfo("))
        assertTrue("GridSearchScreen must expose parcel detail dialog", searchSrc.contains("grid_search_place_dialog"))
        assertTrue("GridSearchScreen must allow teleporting to parcels", searchSrc.contains("grid_search_place_teleport"))
        assertTrue("GridSearchScreen must allow opening parcel owner profile", searchSrc.contains("grid_search_place_owner_profile"))
        assertTrue("GridSearchScreen must open event details", searchSrc.contains("requestEventInfo("))
        assertTrue("GridSearchScreen must expose event detail dialog", searchSrc.contains("grid_search_event_dialog"))
        assertTrue("GridSearchScreen must allow teleporting to events", searchSrc.contains("grid_search_event_teleport"))
        assertTrue("GridSearchScreen must allow opening event host profile", searchSrc.contains("grid_search_event_host_profile"))
        assertTrue("GridSearchScreen must open group details", searchSrc.contains("requestGroupProfileAsync("))
        assertTrue("GridSearchScreen must expose group detail dialog", searchSrc.contains("grid_search_group_dialog"))
        assertTrue("GridSearchScreen must expose group founder profile action", searchSrc.contains("grid_search_group_founder_profile"))
        assertTrue("GridSearchScreen must allow joining open groups", searchSrc.contains("grid_search_group_join"))
        assertTrue("GridSearchScreen must confirm positive group membership fees", searchSrc.contains("grid_search_group_join_confirm"))
        assertTrue("GridSearchScreen must disable joins for invite-only groups", searchSrc.contains("grid_search_group_invite_only"))
        assertTrue("GridSearchScreen must open classified details", searchSrc.contains("requestClassifiedDetail("))
        assertTrue("GridSearchScreen must allow teleporting to classifieds", searchSrc.contains("grid_search_classified_teleport"))
        assertTrue("GridSearchScreen must allow opening classified creator profile", searchSrc.contains("grid_search_classified_creator_profile"))
        assertTrue("GridSearchScreen must support Land Sales tab", searchSrc.contains("GridSearchTab.LAND_SALES"))
        assertTrue(
            "GridSearchScreen must scope advanced filter drawer to Land Sales",
            searchSrc.contains("grid_search_filter_drawer") &&
                searchSrc.contains("val supportsAdvancedFilters = tab == GridSearchTab.LAND_SALES"),
        )
        assertFalse(
            "GridSearchScreen must not duplicate maturity controls inside filter drawer",
            searchSrc.contains("grid_search_filter_maturity_"),
        )
        assertFalse(
            "GridSearchScreen must not duplicate category chip strip inside filter drawer",
            searchSrc.contains("CategoryChipStrip"),
        )
        assertFalse(
            "GridSearchScreen must not stack top-level SkeletonCardList above LinkpointAsyncStateContainer",
            searchSrc.contains("SkeletonCardList"),
        )
        assertTrue("GridSearchScreen must expose pagination controls", searchSrc.contains("grid_search_pagination"))
        assertTrue("GridSearchScreen place dialog must expose Show on Map", searchSrc.contains("grid_search_place_show_on_map"))
        assertTrue("GridSearchScreen event dialog must expose Show on Map", searchSrc.contains("grid_search_event_show_on_map"))
        assertTrue("GridSearchScreen classified dialog must expose Show on Map", searchSrc.contains("grid_search_classified_show_on_map"))
        assertTrue("GridSearchScreen must call host.openLocationOnMap", searchSrc.contains("host.openLocationOnMap("))
        assertTrue("GridSearchScreen result buttons must meet 48dp minimum height", !searchSrc.contains("minHeight = 40.dp"))
    }
}
