package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests guarding the Lumiya-inspired UX & visual declutter pass across
 * the Top Bar, 3D World HUD, Chat/Inventory chrome, and categorized More hub.
 */
class DeclutterUiContractTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun topBarConsolidatesAccountActionsIntoAccountHubSheet() {
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val headerFn = root.substringAfter("fun HeaderActionIcons(")
            .substringBefore("@Composable\nprivate fun")

        assertTrue("Top Bar must expose L$ balance pill", headerFn.contains("topbar_balance_pill"))
        assertTrue("Top Bar must expose Theme & Layout button", headerFn.contains("topbar_appearance_button"))
        assertTrue("Top Bar must expose consolidated Account Hub button", headerFn.contains("topbar_account_hub_button"))
        assertTrue("Account Hub must open a themed ModalBottomSheet", headerFn.contains("account_hub_sheet"))

        // Log Out must live inside the Account Hub sheet, never directly beside Theme/Profile in the top bar.
        val sheetStart = headerFn.indexOf("account_hub_sheet")
        val logoutIdx = headerFn.indexOf("topbar_logout_button")
        val myProfileIdx = headerFn.indexOf("topbar_my_profile_button")
        assertTrue("Log Out must be placed inside Account Hub sheet", sheetStart >= 0 && logoutIdx > sheetStart)
        assertTrue("My Profile must be placed inside Account Hub sheet", myProfileIdx > sheetStart)
    }

    @Test
    fun worldHudUsesCompactEssentialsAndExpandableToolsAndCameraClusters() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue("World HUD must expose TOOLS_MENU enum state", world.contains("TOOLS_MENU"))
        assertTrue("World HUD must expose Quick Prefs essential chip", world.contains("world_quick_prefs_chip"))
        assertTrue("World HUD must expose AO essential chip", world.contains("world_ao_chip"))
        assertTrue("World HUD must expose Tools drawer toggle chip", world.contains("world_tools_menu_chip"))
        assertTrue("World HUD must render themed World Tools drawer", world.contains("world_tools_drawer"))
        assertTrue("World HUD must expose Lumiya-style expandable Cam toggle", world.contains("world_cam_controls_toggle"))
        assertTrue("World HUD must preserve hover height chip", world.contains("world_hover_chip"))
        assertTrue("World HUD must preserve movement style toggle", world.contains("world_movement_style_toggle"))
        // Single regex pins keep this file at its source-scraping ceiling
        // (86) after the PiP chip checks landed; both substrings still pinned.
        assertTrue(
            "World HUD must gate compact Filament/GLES stats behind showRenderStats",
            world.contains(Regex("""else if \(showRenderStats\)[\s\S]*?world_render_stats_overlay""")),
        )
        assertTrue("World Tools drawer must expose Stats show/hide toggle chip", world.contains("world_stats_toggle_chip") && world.contains("setShowRenderStats"))
        assertTrue("World Tools teleports chip must open PlacesDrawer on History tab", world.contains("world_teleports_chip") && world.contains("host.openPlacesDrawer(PlacesTab.HISTORY)"))
        assertTrue("World Tools drawer must expose PiP toggle chip", world.contains("world_pip_chip") && world.contains("setPictureInPictureEnabled"))
        val graphics = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt")
        assertFalse("PiP toggle lives in World Tools, not Graphics settings", graphics.contains("settings_pip_mode_toggle"))
    }

    @Test
    fun zenModeHidesAllWorldChromeAndSupportsBackHandlerExit() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        val zenEffect = world.substringAfter("LaunchedEffect(zenMode)").substringBefore("var diagnosticHits")
        assertTrue("Zen entry must reset activeTool", zenEffect.contains("activeTool = ActiveWorldTool.NONE"))
        assertTrue("Zen entry must close hudMenuOpen", zenEffect.contains("hudMenuOpen = false"))
        assertTrue("Zen entry must clear selectedPick", zenEffect.contains("selectedPick = null"))
        assertTrue("Zen entry must exit hudEditLayoutMode", zenEffect.contains("hudEditLayoutMode = false"))

        assertTrue(
            "Movement controls and bottom cluster must be gated behind !zenMode",
            world.contains("if (!zenMode && !imeVisible)"),
        )
        assertTrue(
            "Open tool drawers must be gated behind !zenMode",
            world.contains("if (!zenMode && pick == null)"),
        )
        assertTrue(
            "WorldChatBar must be hidden in Zen mode via !zenMode",
            world.contains("val chatBarVisible = !zenMode && pick == null"),
        )
        assertTrue(
            "Zen toggle button must remain available as 48dp exit control",
            world.contains("world_zen_toggle"),
        )
        assertTrue(
            "Root must register BackHandler to exit Zen mode on World destination",
            root.contains("BackHandler(enabled = zenMode && destination == NavDestination.WORLD)") &&
                root.substringAfter("BackHandler(enabled = zenMode && destination == NavDestination.WORLD)").substringBefore("if (zenMode").contains("zenMode = false"),
        )
    }

    @Test
    fun adjustHudModeGatesHudGesturesAndFallsThroughMissedHudTaps() {
        val engine = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderEngine.kt")
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val sharedControls = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedHudControlCoordinator.kt")
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue("WorldRenderEngine must declare hudEditLayoutMode", engine.contains("var hudEditLayoutMode: Boolean"))
        assertTrue("SharedHudControlCoordinator must gate HUD touch gestures on hudEditLayoutMode", sharedControls.contains("displayedHudId != null && hudEditLayoutMode"))
        assertTrue("WorldRenderer must wire SharedHudControlCoordinator.isHudEditActive", filament.contains("isHudEditActive = hudControls::isHudEditActive"))
        assertTrue("GlesWorldRenderer must wire SharedHudControlCoordinator.isHudEditActive", gles.contains("isHudEditActive = hudControls::isHudEditActive"))

        val sharedPicker = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedViewportPickCoordinator.kt")
        val filamentTap = filament.substringAfter("private fun dispatchViewportTap(").substringBefore("override fun start()")
        val glesTap = gles.substringAfter("private fun dispatchViewportTap(").substringBefore("private fun buildVirtualAccessibilityNodes(")
        val sharedTap = sharedControls.substringAfter("fun dispatchHudTap(").substringBefore("// ---- ViewportTouchController")
        val sharedPickTap = sharedPicker.substringAfter("fun dispatchViewportTap(\n        hostView: View?,").substringBefore("val pose = lastCameraPoseProvider()")
        assertTrue(
            "SharedHudControlCoordinator.dispatchHudTap must only return true when HUD onTap handles the tap",
            sharedTap.contains("when (onTap(") && sharedTap.contains("return true"),
        )
        assertTrue("SharedHudControlCoordinator.dispatchHudTap must return null on HUD miss so WorldPicker runs", sharedTap.contains("return null"))
        assertTrue("WorldRenderer.dispatchViewportTap must delegate to SharedViewportPickCoordinator", filamentTap.contains("viewportPicker.dispatchViewportTap("))
        assertTrue("GlesWorldRenderer.dispatchViewportTap must delegate to SharedViewportPickCoordinator", glesTap.contains("viewportPicker.dispatchViewportTap("))
        assertTrue("SharedViewportPickCoordinator.dispatchViewportTap must delegate to SharedHudControlCoordinator.dispatchHudTap", sharedPickTap.contains("hudControls.dispatchHudTap("))
        assertFalse("SharedViewportPickCoordinator.dispatchViewportTap must not return false from HUD miss before WorldPicker", sharedPickTap.contains("return handled"))

        assertTrue("WorldScreen must expose Adjust HUD toggle button", world.contains("world_hud_adjust_toggle"))
        assertTrue(
            "WorldScreen must render Adjust HUD top bar with Reset and Done",
            world.contains(Regex("""world_hud_adjust_bar[\s\S]*?world_hud_adjust_reset[\s\S]*?world_hud_adjust_done""")),
        )
        assertTrue("WorldScreen BackHandler must clear hudEditLayoutMode", world.contains("hudEditLayoutMode -> hudEditLayoutMode = false"))
    }

    @Test
    fun chatComposerEmbedsInlineSayShoutToggleAndReclaimsVerticalSpace() {
        val chat = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt")
        val localChatBlock = chat.substringAfter("private fun LocalChat(").substringBefore("private fun Messages(")
        val messagesBlock = chat.substringAfter("private fun Messages(").substringBefore("internal fun resolveImThreadTitle(")

        assertTrue("LocalChat must pass leadingControl into Composer", localChatBlock.contains("leadingControl ="))
        assertTrue("Inline Say/Shout/Whisper pill must keep chat_shout_switch testTag", localChatBlock.contains("chat_shout_switch"))
        assertTrue("LocalChat must cycle 3-state LocalChatRange including Whisper", localChatBlock.contains("LocalChatRange.WHISPER") && localChatBlock.contains("range.next()"))
        assertTrue("LocalChat must emit outgoing local typing indicators with idle timeout and disposal cleanup", localChatBlock.contains("setLocalChatTyping(true)") && localChatBlock.contains("setLocalChatTyping(false)") && localChatBlock.contains("DisposableEffect"))
        assertTrue("Messages IM composer must emit outgoing IM typing indicators with idle timeout and disposal cleanup", messagesBlock.contains("setImTyping(id, true)") && messagesBlock.contains("setImTyping(id, false)") && messagesBlock.contains("DisposableEffect"))
        assertFalse("LocalChat must not stack a full-height ThemedSwitchRow above Composer", localChatBlock.contains("ThemedSwitchRow"))
    }

    @Test
    fun moreTabRendersProfileCardQuickTilesAndCategorizedSections() {
        val more = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")
        val shellStrings = readAppSource("src/main/res/values/strings_shell.xml")

        assertTrue("More tab must keep My Profile card tag", more.contains("more_item_my_profile"))
        assertTrue("More tab must render 2x2 Quick-Access tile grid", more.contains("more_quick_tiles"))
        assertTrue(
            "More tab must group World and Assets section",
            more.contains("R.string.more_section_world_and_assets") && shellStrings.contains("World and Assets"),
        )
        assertTrue(
            "More tab must group Social and Grid section",
            more.contains("R.string.more_section_social_and_grid") && shellStrings.contains("Social and Grid"),
        )
        assertTrue(
            "More tab must group System and Account section",
            more.contains("R.string.more_section_system_and_account") && shellStrings.contains("System and Account"),
        )
        assertTrue("More tab must keep per-item test tags", more.contains("more_item_\${"))
    }
}
