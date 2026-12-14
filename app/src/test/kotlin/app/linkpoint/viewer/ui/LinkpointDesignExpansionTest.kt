package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract & guardrail tests for the linkpoint-design D219/D220 expansion:
 * - Pip-Boy console shell with optional CRT scanline toggle
 * - Stargate Command 7-chevron shell
 * - Liquid Glass translucent capsule shell
 * - Material Design 3 Expressive shell
 * - Appearance Studio live preview card, curated combos, and CRT switch
 * - World HUD, Radar sweep, Login screen, and More hub adaptation
 */
class LinkpointDesignExpansionTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun designPackShellsExposeAllFourNewShellsAndCrtOverlayWithoutHardcodedHex() {
        val shells = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/DesignPackShells.kt")
        assertTrue("Must define CrtScanlineOverlay", shells.contains("fun CrtScanlineOverlay("))
        assertTrue("Must expose pipboy_crt_scanline_overlay testTag", shells.contains("pipboy_crt_scanline_overlay"))
        assertTrue("Must define PipBoyConsoleShell", shells.contains("fun PipBoyConsoleShell("))
        assertTrue("Must expose shell_pipboy_root testTag", shells.contains("shell_pipboy_root"))
        assertTrue("Must expose shell_pipboy_telemetry_bar testTag", shells.contains("shell_pipboy_telemetry_bar"))
        assertTrue("Must define StargateCommandShell", shells.contains("fun StargateCommandShell("))
        assertTrue("Must expose shell_stargate_root testTag", shells.contains("shell_stargate_root"))
        assertTrue("Must define LiquidGlassShell", shells.contains("fun LiquidGlassShell("))
        assertTrue("Must expose shell_liquid_glass_root testTag", shells.contains("shell_liquid_glass_root"))
        assertTrue("Must define M3ExpressiveShell", shells.contains("fun M3ExpressiveShell("))
        assertTrue("Must expose shell_m3_expressive_root testTag", shells.contains("shell_m3_expressive_root"))
        assertFalse(
            "DesignPackShells must not hardcode raw hex Color(0x...) literals",
            Regex("""Color\(\s*0x[0-9A-Fa-f]+""").containsMatchIn(shells),
        )
        assertFalse(
            "DesignPackShells must not use CircularProgressIndicator",
            shells.contains("CircularProgressIndicator"),
        )
    }

    @Test
    fun rootAndHostWireCrtPreferenceAndRouteAllFourNewNavChromes() {
        val prefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/data/Prefs.kt")
        assertTrue("Prefs must persist crtEffectsEnabled", prefs.contains("var crtEffectsEnabled: Boolean"))

        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        assertTrue(
            "ViewerHost must expose crtEffectsEnabled StateFlow",
            host.contains("val crtEffectsEnabled = MutableStateFlow("),
        )
        assertTrue("ViewerHost must expose setCrtEffectsEnabled", host.contains("fun setCrtEffectsEnabled("))

        val theme = readAppSource("src/main/kotlin/app/linkpoint/viewer/theme/Theme.kt")
        assertTrue("Theme must provide LocalCrtEffectsEnabled", theme.contains("val LocalCrtEffectsEnabled"))

        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        assertTrue("Root must collect host.crtEffectsEnabled", root.contains("host.crtEffectsEnabled.collectAsState()"))
        assertTrue(
            "Root must route NavChrome.PIP_BOY",
            Regex("""NavChrome\.PIP_BOY\s*->\s*\{?\s*PipBoyConsoleShell\(""").containsMatchIn(root),
        )
        assertTrue(
            "Root must route NavChrome.STARGATE_COMMAND",
            Regex("""NavChrome\.STARGATE_COMMAND\s*->\s*\{?\s*StargateCommandShell\(""").containsMatchIn(root),
        )
        assertTrue(
            "Root must route NavChrome.LIQUID_GLASS",
            Regex("""NavChrome\.LIQUID_GLASS\s*->\s*\{?\s*LiquidGlassShell\(""").containsMatchIn(root),
        )
        assertTrue(
            "Root must route NavChrome.M3_EXPRESSIVE",
            Regex("""NavChrome\.M3_EXPRESSIVE\s*->\s*\{?\s*M3ExpressiveShell\(""").containsMatchIn(root),
        )
    }

    @Test
    fun appearanceStudioIncludesLivePreviewFeaturedCombosAndCrtSwitch() {
        val picker = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AppearancePicker.kt")
        assertTrue("Must expose appearance_live_preview_card", picker.contains("appearance_live_preview_card"))
        assertTrue("Must expose appearance_featured_combos", picker.contains("appearance_featured_combos"))
        assertTrue("Must expose appearance_crt_scanlines_switch", picker.contains("appearance_crt_scanlines_switch"))
        assertTrue("Must render miniature CrtScanlineOverlay inside preview", picker.contains("CrtScanlineOverlay("))
        assertTrue("Must draw wireframe preview for PIP_BOY", picker.contains("NavChrome.PIP_BOY ->"))
        assertTrue("Must draw wireframe preview for STARGATE_COMMAND", picker.contains("NavChrome.STARGATE_COMMAND ->"))
        assertTrue("Must draw wireframe preview for LIQUID_GLASS", picker.contains("NavChrome.LIQUID_GLASS ->"))
        assertTrue("Must draw wireframe preview for M3_EXPRESSIVE", picker.contains("NavChrome.M3_EXPRESSIVE ->"))
    }

    @Test
    fun radarLoginMoreAndWorldHudAdaptToAllFourNewDesignPacks() {
        val radar = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt")
        assertTrue("RadarScreen must style PIP_BOY scope", radar.contains("NavChrome.PIP_BOY"))
        assertTrue("RadarScreen must style STARGATE_COMMAND scope", radar.contains("NavChrome.STARGATE_COMMAND"))
        assertTrue("RadarScreen must style LIQUID_GLASS scope", radar.contains("NavChrome.LIQUID_GLASS"))
        assertTrue("RadarScreen must style M3_EXPRESSIVE scope", radar.contains("NavChrome.M3_EXPRESSIVE"))

        val login = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        assertTrue("LoginScreen must adapt header for PIP_BOY", login.contains("login_header_pipboy"))
        assertTrue("LoginScreen must adapt header for STARGATE_COMMAND", login.contains("login_header_stargate"))
        assertTrue("LoginScreen must adapt header for LIQUID_GLASS", login.contains("login_header_liquid_glass"))
        assertTrue("LoginScreen must adapt header for M3_EXPRESSIVE", login.contains("login_header_m3_expressive"))
        assertTrue(
            "LoginScreen must apply CrtScanlineOverlay for Pip-Boy",
            login.contains("CrtScanlineOverlay(enabled = crtEnabled)"),
        )

        val more = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")
        assertTrue("MoreScreen must adapt cards for PIP_BOY", more.contains("NavChrome.PIP_BOY"))
        assertTrue("MoreScreen must adapt cards for STARGATE_COMMAND", more.contains("NavChrome.STARGATE_COMMAND"))
        assertTrue("MoreScreen must adapt cards for LIQUID_GLASS", more.contains("NavChrome.LIQUID_GLASS"))
        assertTrue("MoreScreen must adapt cards for M3_EXPRESSIVE", more.contains("NavChrome.M3_EXPRESSIVE"))

        val chrome = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt")
        assertTrue("ThemedToolChrome must adapt for PIP_BOY", chrome.contains("NavChrome.PIP_BOY"))
        assertTrue("ThemedToolChrome must adapt for STARGATE_COMMAND", chrome.contains("NavChrome.STARGATE_COMMAND"))
        assertTrue("ThemedToolChrome must adapt for LIQUID_GLASS", chrome.contains("NavChrome.LIQUID_GLASS"))
        assertTrue("ThemedToolChrome must adapt for M3_EXPRESSIVE", chrome.contains("NavChrome.M3_EXPRESSIVE"))
        assertTrue("ThemedToolChrome must adapt for WINAMP_CLASSIC", chrome.contains("NavChrome.WINAMP_CLASSIC"))
        assertTrue("ThemedToolChrome must adapt for WIN95_CLASSIC", chrome.contains("NavChrome.WIN95_CLASSIC"))
        assertTrue("ThemedToolChrome must adapt for FRUTIGER_AERO", chrome.contains("NavChrome.FRUTIGER_AERO"))
        assertTrue("ThemedToolChrome must adapt for PSP_XMB", chrome.contains("NavChrome.PSP_XMB"))
        assertTrue("ThemedToolChrome must adapt for MAC_AQUA", chrome.contains("NavChrome.MAC_AQUA"))
    }

    @Test
    fun liquidGlassAgslShadersAndToggleAreWiredWithoutHardcodedHex() {
        val shaders = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/LiquidGlassShaders.kt")
        assertTrue(
            "Must define REFRACTIVE_GLASS_AGSL shader source",
            shaders.contains("const val REFRACTIVE_GLASS_AGSL"),
        )
        assertTrue(
            "Must define FRUTIGER_AERO_GLOSS_AGSL shader source",
            shaders.contains("const val FRUTIGER_AERO_GLOSS_AGSL"),
        )
        assertTrue(
            "Must guard AGSL RuntimeShader behind API 33 (TIRAMISU)",
            shaders.contains("Build.VERSION_CODES.TIRAMISU"),
        )
        assertTrue("Must define themedLiquidGlass modifier", shaders.contains("fun Modifier.themedLiquidGlass("))
        assertTrue("Must define frutigerAeroGloss modifier", shaders.contains("fun Modifier.frutigerAeroGloss("))
        assertTrue("Must define bevel3DFrame modifier", shaders.contains("fun Modifier.bevel3DFrame("))
        assertTrue("Must define macAquaPinstripe modifier", shaders.contains("fun Modifier.macAquaPinstripe("))
        assertTrue("Must define XmbSilkWaveBackdrop composable", shaders.contains("fun XmbSilkWaveBackdrop("))
        assertTrue("Must define WinampEqVisualizer composable", shaders.contains("fun WinampEqVisualizer("))
        assertFalse(
            "LiquidGlassShaders must not hardcode raw hex Color(0x...) literals",
            Regex("""Color\(\s*0x[0-9A-Fa-f]+""").containsMatchIn(shaders),
        )

        val prefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/data/Prefs.kt")
        assertTrue("Prefs must persist glassEffectsEnabled", prefs.contains("var glassEffectsEnabled: Boolean"))

        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        assertTrue(
            "ViewerHost must expose glassEffectsEnabled StateFlow",
            host.contains("val glassEffectsEnabled = MutableStateFlow("),
        )
        assertTrue("ViewerHost must expose setGlassEffectsEnabled", host.contains("fun setGlassEffectsEnabled("))

        val theme = readAppSource("src/main/kotlin/app/linkpoint/viewer/theme/Theme.kt")
        assertTrue("Theme must provide LocalGlassEffectsEnabled", theme.contains("val LocalGlassEffectsEnabled"))

        val picker = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AppearancePicker.kt")
        assertTrue(
            "Appearance Studio must expose appearance_glass_effects_switch",
            picker.contains("appearance_glass_effects_switch"),
        )
    }

    @Test
    fun classicAppShellsAndSkinNativeControlsCoverAllFiveClassicSkins() {
        val classic = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ClassicAppShells.kt")
        assertTrue("Must define WinampClassicShell", classic.contains("fun WinampClassicShell("))
        assertTrue("Must expose shell_winamp_root testTag", classic.contains("shell_winamp_root"))
        assertTrue("Must define Win95ClassicShell", classic.contains("fun Win95ClassicShell("))
        assertTrue("Must expose shell_win95_root testTag", classic.contains("shell_win95_root"))
        assertTrue("Must define FrutigerAeroShell", classic.contains("fun FrutigerAeroShell("))
        assertTrue("Must expose shell_frutiger_aero_root testTag", classic.contains("shell_frutiger_aero_root"))
        assertTrue("Must define PspXmbShell", classic.contains("fun PspXmbShell("))
        assertTrue("Must expose shell_psp_xmb_root testTag", classic.contains("shell_psp_xmb_root"))
        assertTrue("Must define MacAquaShell", classic.contains("fun MacAquaShell("))
        assertTrue("Must expose shell_mac_aqua_root testTag", classic.contains("shell_mac_aqua_root"))
        assertFalse(
            "ClassicAppShells must not hardcode raw hex Color(0x...) literals",
            Regex("""Color\(\s*0x[0-9A-Fa-f]+""").containsMatchIn(classic),
        )
        assertFalse(
            "ClassicAppShells must not use CircularProgressIndicator",
            classic.contains("CircularProgressIndicator"),
        )

        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        assertTrue(
            "Root must route WINAMP_CLASSIC",
            Regex("""NavChrome\.WINAMP_CLASSIC\s*->\s*\{?\s*WinampClassicShell\(""").containsMatchIn(root),
        )
        assertTrue(
            "Root must route WIN95_CLASSIC",
            Regex("""NavChrome\.WIN95_CLASSIC\s*->\s*\{?\s*Win95ClassicShell\(""").containsMatchIn(root),
        )
        assertTrue(
            "Root must route FRUTIGER_AERO",
            Regex("""NavChrome\.FRUTIGER_AERO\s*->\s*\{?\s*FrutigerAeroShell\(""").containsMatchIn(root),
        )
        assertTrue(
            "Root must route PSP_XMB",
            Regex("""NavChrome\.PSP_XMB\s*->\s*\{?\s*PspXmbShell\(""").containsMatchIn(root),
        )
        assertTrue(
            "Root must route MAC_AQUA",
            Regex("""NavChrome\.MAC_AQUA\s*->\s*\{?\s*MacAquaShell\(""").containsMatchIn(root),
        )

        val controls = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/SkinNativeControls.kt")
        assertTrue("Must define SkinSwitchIndicator", controls.contains("fun SkinSwitchIndicator("))
        assertTrue("Must define SkinCheckboxIndicator", controls.contains("fun SkinCheckboxIndicator("))
        assertTrue("Must define SkinRadioIndicator", controls.contains("fun SkinRadioIndicator("))
        assertTrue("Must define SkinSlider", controls.contains("fun SkinSlider("))
        assertFalse(
            "SkinNativeControls must not hardcode raw hex Color(0x...) literals",
            Regex("""Color\(\s*0x[0-9A-Fa-f]+""").containsMatchIn(controls),
        )

        val accessible = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/AccessibleControls.kt")
        assertTrue(
            "AccessibleControls must delegate to SkinSwitchIndicator",
            accessible.contains("SkinSwitchIndicator("),
        )
        assertTrue(
            "AccessibleControls must delegate to SkinCheckboxIndicator",
            accessible.contains("SkinCheckboxIndicator("),
        )
        assertTrue("AccessibleControls must delegate to SkinRadioIndicator", accessible.contains("SkinRadioIndicator("))
        assertTrue("AccessibleControls must delegate to SkinSlider", accessible.contains("SkinSlider("))

        val login = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        assertTrue("LoginScreen must adapt header for WINAMP_CLASSIC", login.contains("login_header_winamp"))
        assertTrue("LoginScreen must adapt header for WIN95_CLASSIC", login.contains("login_header_win95"))
        assertTrue("LoginScreen must adapt header for FRUTIGER_AERO", login.contains("login_header_frutiger_aero"))
        assertTrue("LoginScreen must adapt header for PSP_XMB", login.contains("login_header_psp_xmb"))
        assertTrue("LoginScreen must adapt header for MAC_AQUA", login.contains("login_header_mac_aqua"))
    }
}
