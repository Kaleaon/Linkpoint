package app.linkpoint.viewer.ui

import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.viewer.layout.LpLayoutModel
import app.linkpoint.viewer.theme.ShadowPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Behavioral and structural contract tests verifying the shared shell chrome primitives,
 * layout/look token propagation, live chat unread badge tracking, scrollable wide-screen rails,
 * top-bar recovery banner placement, heading semantics, and localized tab labels across all 21 Linkpoint shells.
 */
class ShellErgonomicsAndA11yContractTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(4) {
            if (File(dir, "app/src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").exists()) return dir
            dir = dir.parentFile ?: return dir
        }
        return File(".")
    }

    private fun uiFile(name: String): String = File(repoRoot(), "app/src/main/kotlin/app/linkpoint/viewer/ui/$name").readText()

    private fun sliceFunction(
        src: String,
        signature: String,
    ): String {
        val start = src.indexOf(signature)
        assertTrue("Expected function $signature to exist", start >= 0)
        val bodyStart = src.indexOf('{', start)
        assertTrue("Expected opening brace for $signature", bodyStart >= 0)
        var depth = 0
        var idx = bodyStart
        while (idx < src.length) {
            when (src[idx]) {
                '{' -> {
                    depth++
                }

                '}' -> {
                    depth--
                    if (depth == 0) return src.substring(start, idx + 1)
                }
            }
            idx++
        }
        error("Unclosed function body for $signature")
    }

    @Test
    fun formatShellBadgeCount_formatsZeroOneToNinetyNineAndCap() {
        assertNull(formatShellBadgeCount(-5))
        assertNull(formatShellBadgeCount(0))
        assertEquals("1", formatShellBadgeCount(1))
        assertEquals("3", formatShellBadgeCount(3))
        assertEquals("99", formatShellBadgeCount(99))
        assertEquals("99+", formatShellBadgeCount(100))
        assertEquals("99+", formatShellBadgeCount(420))
    }

    @Test
    fun resolvePackRailBaseWidth_preservesStandardsContractsAndScalesDesktopSideDocksWithinBounds() {
        // LCARS declares a 76dp direct rail contract which must be preserved verbatim.
        assertEquals(76.dp, resolvePackRailBaseWidth(LpLayoutModel.geometryFor("lcars")))

        // Synthetic standards contract (<= 148dp) is preserved directly while respecting the min width floor.
        val directContract = LpLayoutModel.geometryFor("lcars").copy(dockRailWidthDp = 96)
        assertEquals(96.dp, resolvePackRailBaseWidth(directContract))

        // Desktop side-dock budgets (> 148dp) scale proportionally into [68dp, 120dp].
        val desktopBudget = LpLayoutModel.geometryFor("polished_glass").copy(dockRailWidthDp = 300)
        assertEquals(100.dp, resolvePackRailBaseWidth(desktopBudget))

        // Every registered pack geometry resolves within [SHELL_PACK_RAIL_MIN_WIDTH, SHELL_PACK_RAIL_MAX_BASE_WIDTH]
        // and stays within adaptive rail caps across font scales and viewport widths.
        assertTrue("Expected at least 21 pack geometries", LpLayoutModel.GEOMETRY.size >= 21)
        for ((key, geometry) in LpLayoutModel.GEOMETRY) {
            val baseWidth = resolvePackRailBaseWidth(geometry)
            assertTrue(
                "Pack $key base rail width $baseWidth must be >= $SHELL_PACK_RAIL_MIN_WIDTH",
                baseWidth >= SHELL_PACK_RAIL_MIN_WIDTH,
            )
            assertTrue(
                "Pack $key base rail width $baseWidth must be <= $SHELL_PACK_RAIL_MAX_BASE_WIDTH",
                baseWidth <= SHELL_PACK_RAIL_MAX_BASE_WIDTH,
            )
            for (fontScale in listOf(1.0f, 1.3f, 1.5f, 2.0f)) {
                for (viewportWidth in listOf(400.dp, 840.dp, 1280.dp)) {
                    val adaptive =
                        computeAdaptiveRailWidth(
                            baseWidth = baseWidth,
                            fontScale = fontScale,
                            windowWidthDp = viewportWidth,
                        )
                    assertTrue(
                        "Pack $key adaptive rail width $adaptive must be <= $SHELL_ADAPTIVE_RAIL_MAX_WIDTH",
                        adaptive <= SHELL_ADAPTIVE_RAIL_MAX_WIDTH,
                    )
                    assertTrue(
                        "Pack $key adaptive rail width $adaptive must be <= 35% of $viewportWidth",
                        adaptive <= viewportWidth * SHELL_ADAPTIVE_RAIL_MAX_VIEWPORT_FRACTION + 0.5.dp,
                    )
                }
            }
        }
    }

    @Test
    fun resolveShellChromeElevation_andRuleWidth_respectShadowPolicyAndBorderTokens() {
        assertEquals(0.dp, resolveShellChromeElevation(ShadowPolicy.NONE, 6.dp))
        assertEquals(0.dp, resolveShellChromeElevation(ShadowPolicy.BEVEL, 6.dp))
        assertEquals(6.dp, resolveShellChromeElevation(ShadowPolicy.ELEVATED, 6.dp))

        assertEquals(2.dp, resolveShellRuleWidth(2.dp))
        assertEquals(1.dp, resolveShellRuleWidth(0.dp, fallback = 1.dp))
        assertEquals(1.5.dp, resolveShellRuleWidth(0.dp, fallback = 1.5.dp))
    }

    @Test
    fun resolveShellDestinationBadges_derivesUnreadCountsFromChatUnreadStateAndSocialCounts() {
        val imSessionA = UUID.randomUUID()
        val imSessionB = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val conferenceId = UUID.randomUUID()

        assertEquals(
            mapOf(NavDestination.CHAT to 0, NavDestination.FRIENDS to 0),
            resolveShellDestinationBadges(
                chatUnread = ChatUnreadState(),
                unreadNotices = 0,
                pendingOffersCount = 0,
            ),
        )

        val unreadState =
            ChatUnreadState(
                localCount = 2,
                imCounts = mapOf(imSessionA to 3, imSessionB to 1),
                groupCounts = mapOf(groupId to 4),
                conferenceCounts = mapOf(conferenceId to 5),
            )
        assertEquals(
            mapOf(NavDestination.CHAT to 15, NavDestination.FRIENDS to 6),
            resolveShellDestinationBadges(
                chatUnread = unreadState,
                unreadNotices = 4,
                pendingOffersCount = 2,
            ),
        )

        // Negative values are defensively clamped to zero.
        assertEquals(
            mapOf(NavDestination.CHAT to 0, NavDestination.FRIENDS to 0),
            resolveShellDestinationBadges(
                chatUnread = ChatUnreadState(localCount = -2),
                unreadNotices = -3,
                pendingOffersCount = -1,
            ),
        )
    }

    @Test
    fun shellChromePrimitives_enforcesThemeTokensSemanticsAndScrollability() {
        val primitivesSrc = uiFile("ShellChromePrimitives.kt")
        val stringsShellXml = File(repoRoot(), "app/src/main/res/values/strings_shell.xml").readText()

        val requiredPrimitivesTokens =
            listOf(
                "internal data class ShellChromeState",
                "val layout: LayoutPack",
                "val look: ResolvedLook",
                "val packGeometry: LpPackGeometry",
                "val destinationBadges: Map<NavDestination, Int> = emptyMap()",
                "internal fun resolvePackRailBaseWidth(",
                "internal fun rememberPackRailWidth(",
                "internal fun resolveShellChromeElevation(",
                "internal fun resolveShellRuleWidth(",
                "internal fun ShellTabBadge(",
                "MaterialTheme.colorScheme",
                "pluralStringResource(R.plurals.shell_tab_unread_count",
                "internal fun ScrollableShellRail(",
                ".verticalScroll(rememberScrollState())",
                ".selectableGroup()",
                "internal fun ShellTopBarFrame(",
                "ErrorRecoveryBanner(host)",
                "internal fun ShellTitleHeading(",
                "stringResource(if (useRailLabel) destination.railLabelRes else destination.labelRes)",
                "LocalLinkpointLayout.current.spacingUnit",
                "LocalLinkpointLook.current.listSpacing",
                "LocalLinkpointLook.current.navIndicatorShape",
            )
        for (token in requiredPrimitivesTokens) {
            assertTrue("ShellChromePrimitives.kt must contain $token", primitivesSrc.contains(token))
        }
        assertTrue(
            primitivesSrc.contains("Modifier.semantics { heading() }") ||
                primitivesSrc.contains("modifier.semantics { heading() }"),
        )

        assertFalse(
            "ShellChromePrimitives.kt must not contain hardcoded Color(0x...) literals",
            Regex("""Color\(\s*0x""").containsMatchIn(primitivesSrc),
        )
        assertFalse(
            "ShellChromePrimitives.kt must not use CircularProgressIndicator",
            primitivesSrc.contains("CircularProgressIndicator"),
        )
        assertTrue(
            "strings_shell.xml must declare shell_tab_unread_count plural resource",
            stringsShellXml.contains("""name="shell_tab_unread_count""""),
        )
    }

    @Test
    fun allTwentyOneShells_shareStateContractTokensTopBarBannerHeadingsScrollableRailsBadgesAndLocalizedLabels() {
        val rootSrc = uiFile("Root.kt")
        val canonicalPackSrc = uiFile("CanonicalPackShells.kt")
        val designPackSrc = uiFile("DesignPackShells.kt")
        val classicSrc = uiFile("ClassicAppShells.kt")

        // Main derives live chat unread counts from session.chatUnreadState and passes ShellChromeState with layout & look tokens to all 21 shells.
        val requiredRootWiring =
            listOf(
                "rememberShellDestinationBadges(session = session)",
                "host.layoutState.collectAsState()",
                "LpLayoutModel.geometryFor(",
                "layout = LocalLinkpointLayout.current",
                "look = LocalLinkpointLook.current",
                "packGeometry =",
            )
        for (token in requiredRootWiring) {
            assertTrue("Root.kt must contain $token", rootSrc.contains(token))
        }
        assertTrue(Regex("""val chromeState\s*=\s*ShellChromeState\(""").containsMatchIn(rootSrc))

        val rootShellNames =
            listOf(
                "private fun PolishedGlassShell(",
                "private fun TerminalWireframeShell(",
                "private fun LcarsSplitFrameShell(",
                "private fun MetroPivotShell(",
                "private fun RuleAndRailShell(",
                "private fun PressEditorialShell(",
                "private fun OrbitalHudShell(",
                "private fun CompactDockShell(",
            )
        val canonicalPackShellNames =
            listOf(
                "internal fun SwissGridShell(",
                "internal fun BrutalistShell(",
                "internal fun SkeuomorphShell(",
                "internal fun CyberpunkShell(",
            )
        val designPackShellNames =
            listOf(
                "internal fun PipBoyConsoleShell(",
                "internal fun StargateCommandShell(",
                "internal fun LiquidGlassShell(",
                "internal fun M3ExpressiveShell(",
            )
        val classicShellNames =
            listOf(
                "internal fun WinampClassicShell(",
                "internal fun Win95ClassicShell(",
                "internal fun FrutigerAeroShell(",
                "internal fun PspXmbShell(",
                "internal fun MacAquaShell(",
            )

        val allShellBodies =
            buildList {
                rootShellNames.forEach { add(it to sliceFunction(rootSrc, it)) }
                canonicalPackShellNames.forEach { add(it to sliceFunction(canonicalPackSrc, it)) }
                designPackShellNames.forEach { add(it to sliceFunction(designPackSrc, it)) }
                classicShellNames.forEach { add(it to sliceFunction(classicSrc, it)) }
            }
        assertEquals("Expected all 21 layout-pack shells", 21, allShellBodies.size)

        val hardcodedLabelRegex = Regex("""\b(t|tab|selectedTab)\.label\b""")
        val hardcodedBaseWidthRegex = Regex("""baseWidth\s*=\s*\d+(\.\d+)?\.dp""")
        val hardcodedAdaptiveRailRegex = Regex("""rememberAdaptiveRailWidth\(\s*\d+(\.\d+)?\.dp""")
        val requiredShellTokens =
            listOf(
                "state: ShellChromeState",
                "navIndicatorShape",
                "spacingUnit",
                "listSpacing",
                "packGeometry",
                "dockBarHeightDp",
                "panelGapDp",
                "shellChatDropTarget(",
            )
        for ((sig, body) in allShellBodies) {
            for (token in requiredShellTokens) {
                assertTrue("$sig must reference $token", body.contains(token))
            }
            assertTrue(
                "$sig must apply look.panelBorder or layout.borderWidth on chrome frames",
                "panelBorder" in body || "borderWidth" in body,
            )
            assertTrue(
                "$sig must apply look.cardElevation or look.shadowPolicy on chrome frames",
                "cardElevation" in body || "shadowPolicy" in body,
            )
            assertNull(
                "$sig must not hardcode literal baseWidth Dp on ScrollableShellRail",
                hardcodedBaseWidthRegex.find(body),
            )
            assertNull(
                "$sig must not pass hardcoded literal Dp to rememberAdaptiveRailWidth",
                hardcodedAdaptiveRailRegex.find(body),
            )
            assertTrue(
                "$sig must mount ShellTopBarFrame(host = state.host",
                Regex("""ShellTopBarFrame\(\s*host\s*=\s*state\.host""").containsMatchIn(body),
            )
            assertFalse(
                "$sig must not mount ErrorRecoveryBanner directly outside ShellTopBarFrame",
                body.contains("ErrorRecoveryBanner("),
            )
            assertTrue(
                "$sig must apply heading semantics via ShellHeaderRow or ShellTitleHeading",
                body.contains("ShellHeaderRow(") || body.contains("ShellTitleHeading("),
            )
            assertTrue(
                "$sig must render unread badges via ShellBadgedTabIcon, ShellTabBadge, or WinampTransportTabButton",
                body.contains("ShellBadgedTabIcon(") || body.contains("ShellTabBadge(") ||
                    body.contains("badgeCount = state.badgeCount("),
            )
            assertTrue(
                "$sig must use localizedTabLabel( for tab labels",
                body.contains("localizedTabLabel(") || sig.contains("WinampClassicShell"),
            )
            assertFalse(
                "$sig must not hardcode English .label properties",
                hardcodedLabelRegex.containsMatchIn(body),
            )
        }

        // WinampTransportTabButton also uses localizedTabLabel and ShellBadgedTabIcon.
        val winampTabButton = sliceFunction(classicSrc, "private fun WinampTransportTabButton(")
        assertTrue(winampTabButton.contains("localizedTabLabel("))
        assertTrue(winampTabButton.contains("ShellBadgedTabIcon("))
        assertFalse(hardcodedLabelRegex.containsMatchIn(winampTabButton))

        // Wide-screen rails: all custom rails use ScrollableShellRail, and M3 NavigationRails scroll vertically.
        val customRailShells =
            allShellBodies.filterNot { (sig, _) ->
                sig.contains("PolishedGlassShell") || sig.contains("M3ExpressiveShell")
            }
        for ((sig, body) in customRailShells) {
            if (body.contains("_rail")) {
                assertTrue("$sig wide rail must use ScrollableShellRail", body.contains("ScrollableShellRail("))
            }
        }
        for (m3Sig in listOf("private fun PolishedGlassShell(", "internal fun M3ExpressiveShell(")) {
            val src = if (m3Sig.startsWith("private")) rootSrc else designPackSrc
            val body = sliceFunction(src, m3Sig)
            assertTrue(
                "$m3Sig NavigationRail must scroll vertically",
                body.contains(".verticalScroll(rememberScrollState())"),
            )
        }

        // Verify zero hardcoded Color(0x...) and zero CircularProgressIndicator in CanonicalPackShells, DesignPackShells & ClassicAppShells.
        val shellFiles =
            listOf(
                "CanonicalPackShells.kt" to canonicalPackSrc,
                "DesignPackShells.kt" to designPackSrc,
                "ClassicAppShells.kt" to classicSrc,
            )
        for ((name, src) in shellFiles) {
            assertFalse(
                "$name must not contain hardcoded Color(0x...) literals",
                Regex("""Color\(\s*0x""").containsMatchIn(src),
            )
            assertFalse("$name must not use CircularProgressIndicator", src.contains("CircularProgressIndicator"))
        }
    }

    @Test
    fun splitCockpitReopenHeaderVoiceAndShellChromeContractsHold() {
        val rootSrc = uiFile("Root.kt")
        val designPackSrc = uiFile("DesignPackShells.kt")
        val classicSrc = uiFile("ClassicAppShells.kt")

        // 1. Split cockpit reopen button uses themed ThemedHudChip with 48dp touch target, not FilledTonalIconButton.
        val reopenBlock =
            rootSrc
                .substringAfter("if (!isZen && canSplit && !splitCockpitEnabled)")
                .substringBefore("NavDestination.INVENTORY ->")
        assertTrue("Reopen control must use ThemedHudChip", reopenBlock.contains("ThemedHudChip("))
        assertFalse("Reopen control must not use unthemed FilledTonalIconButton", reopenBlock.contains("FilledTonalIconButton("))
        assertTrue("Reopen control must keep split_cockpit_expand tag", reopenBlock.contains("split_cockpit_expand"))
        assertTrue(
            "Reopen control must enforce 48.dp touch target",
            reopenBlock.contains("minWidth = 48.dp, minHeight = 48.dp"),
        )

        // 2. HeaderActionIcons exposes global voice status button and overflow entry backed by host.session.voice.
        val headerFn = sliceFunction(rootSrc, "internal fun HeaderActionIcons(")
        assertTrue("HeaderActionIcons must read host.session.voice", headerFn.contains("host.session.voice"))
        assertTrue("HeaderActionIcons must expose topbar_voice_status_button", headerFn.contains("topbar_voice_status_button"))
        assertTrue("HeaderActionIcons must expose topbar_voice_status_menu_item", headerFn.contains("topbar_voice_status_menu_item"))
        assertTrue("HeaderActionIcons must open VoiceControlsSheet", headerFn.contains("VoiceControlsSheet("))
        assertTrue("HeaderActionIcons must gate voice status on host != null", headerFn.contains("if (host != null)"))

        // 3. PipBoyConsoleShell retains telemetry footer on wide screens while keeping IME hiding via ShellScaffoldFrame.
        val pipBoyBody = sliceFunction(designPackSrc, "internal fun PipBoyConsoleShell(")
        assertTrue(
            "PipBoyConsoleShell must pass hideBottomBarOnWide = false to ShellScaffoldFrame",
            pipBoyBody.contains("hideBottomBarOnWide = false"),
        )
        assertTrue(
            "PipBoyConsoleShell must render shell_pipboy_telemetry_bar",
            pipBoyBody.contains("shell_pipboy_telemetry_bar"),
        )

        // 4. Win95ClassicShell constrains menu bar text with Modifier.weight(1f) beside HeaderActionIcons.
        val win95Body = sliceFunction(classicSrc, "internal fun Win95ClassicShell(")
        val menuStrip =
            win95Body
                .substringAfter("R.string.shell_classic_app_file_view_world_help")
                .substringBefore("HeaderActionIcons(state)")
        assertTrue(
            "Win95ClassicShell menu Text must use Modifier.weight(1f)",
            menuStrip.contains("Modifier.weight(1f)"),
        )
    }

    @Test
    fun shellBottomBarInsetOrderingPackRulesWideRailsAndParcelAudioBarContractsHold() {
        val primitivesSrc = uiFile("ShellChromePrimitives.kt")
        val rootSrc = uiFile("Root.kt")
        val canonicalPackSrc = uiFile("CanonicalPackShells.kt")
        val designPackSrc = uiFile("DesignPackShells.kt")
        val classicSrc = uiFile("ClassicAppShells.kt")
        val audioBarSrc = uiFile("components/ParcelAudioBar.kt")

        // 1. ShellBottomBarContainer applies safeBottomBarPadding() before heightIn(min = minHeight).
        val bottomBarHelper = sliceFunction(primitivesSrc, "internal fun ShellBottomBarContainer(")
        assertTrue(
            "ShellBottomBarContainer must apply safeBottomBarPadding() before heightIn(min = minHeight)",
            Regex("""\.safeBottomBarPadding\(\)[\s\S]*?\.heightIn\(min\s*=\s*minHeight\)""").find(bottomBarHelper) != null,
        )

        // 2. All 14 migrated bottom bars (plus M3ExpressiveShell scrollable branch) use ShellBottomBarContainer,
        // and no shell applies heightIn(min = dockBarHeight) before safeBottomBarPadding().
        val migratedBottomBarShells =
            listOf(
                canonicalPackSrc to "internal fun SwissGridShell(",
                canonicalPackSrc to "internal fun BrutalistShell(",
                canonicalPackSrc to "internal fun SkeuomorphShell(",
                canonicalPackSrc to "internal fun CyberpunkShell(",
                classicSrc to "internal fun WinampClassicShell(",
                classicSrc to "internal fun Win95ClassicShell(",
                classicSrc to "internal fun PspXmbShell(",
                designPackSrc to "internal fun PipBoyConsoleShell(",
                designPackSrc to "internal fun StargateCommandShell(",
                designPackSrc to "internal fun M3ExpressiveShell(",
                rootSrc to "private fun TerminalWireframeShell(",
                rootSrc to "private fun MetroPivotShell(",
                rootSrc to "private fun RuleAndRailShell(",
                rootSrc to "private fun PressEditorialShell(",
                rootSrc to "private fun CompactDockShell(",
            )
        val badHeightBeforePadRegex =
            Regex("""heightIn\s*\(\s*min\s*=\s*dockBarHeight\s*\)[\s\S]{0,120}safeBottomBarPadding\s*\(\s*\)""")
        for ((src, sig) in migratedBottomBarShells) {
            val body = sliceFunction(src, sig)
            assertTrue("$sig must use ShellBottomBarContainer(", "ShellBottomBarContainer(" in body)
            assertNull(
                "$sig must not apply heightIn(min = dockBarHeight) before safeBottomBarPadding()",
                badHeightBeforePadRegex.find(body),
            )
        }

        // 3. SkeuomorphShell keeps safeStartRailPadding() inside DecoratedScrollableShellRail and
        //    routes all five surface-treated shells through shared decorated chrome containers.
        val skeuoBody = sliceFunction(canonicalPackSrc, "internal fun SkeuomorphShell(")
        assertTrue(
            "SkeuomorphShell must use DecoratedScrollableShellRail with inner safeStartRailPadding(), " +
                "applySurfaceTreatment = true, and bevel3DFrame polarity on ShellTabSurface items",
            "DecoratedScrollableShellRail(" in skeuoBody &&
                "applySystemBarPadding = true" in skeuoBody &&
                ".safeStartRailPadding()" !in skeuoBody &&
                "applySystemBarPadding = false" !in skeuoBody &&
                "bevel3DFrame(raised = !active" in skeuoBody &&
                "applySurfaceTreatment = true" in skeuoBody,
        )
        val orbitalBody = sliceFunction(rootSrc, "private fun OrbitalHudShell(")
        val polishedBody = sliceFunction(rootSrc, "private fun PolishedGlassShell(")
        val macAquaBody = sliceFunction(classicSrc, "internal fun MacAquaShell(")
        val pspXmbBody = sliceFunction(classicSrc, "internal fun PspXmbShell(")
        assertTrue(
            "OrbitalHudShell, PolishedGlassShell, PspXmbShell, and MacAquaShell must route chrome through shared surface-treatment containers",
            "DecoratedScrollableShellRail(" in orbitalBody &&
                "applySurfaceTreatment = true" in orbitalBody &&
                "themedChromeSurfaceDecoration(" in polishedBody &&
                "applySurfaceTreatment = true" in polishedBody &&
                "applySurfaceTreatment = true" in pspXmbBody &&
                "DecoratedScrollableShellRail(" in macAquaBody &&
                "applySurfaceTreatment = true" in macAquaBody &&
                "macAquaPinstripe(" in macAquaBody &&
                "themedLiquidGlass(" !in macAquaBody,
        )

        // 4. LcarsSplitFrameShell keeps IME padding on the content body and uses panelGap instead of hardcoded 3.dp.
        val lcarsBody = sliceFunction(rootSrc, "private fun LcarsSplitFrameShell(")
        assertFalse(
            "LcarsSplitFrameShell must not union WindowInsets.ime on its outer frame",
            "WindowInsets.ime" in lcarsBody,
        )
        assertTrue("LcarsSplitFrameShell must apply .imePadding() on its body pane", ".imePadding()" in lcarsBody)
        assertNull(
            "LcarsSplitFrameShell must not hardcode 3.dp structural gaps",
            Regex("""(spacedBy|Spacer\(Modifier\.(height|width))\s*\(\s*3\.dp\b""").find(lcarsBody),
        )

        // 5. PspXmbShell removes .shadow(...) from its background-less ScrollableShellRail.
        val pspBody = sliceFunction(classicSrc, "internal fun PspXmbShell(")
        assertNull(
            "PspXmbShell ScrollableShellRail must not apply .shadow(",
            Regex("""ScrollableShellRail\([\s\S]*?\.shadow\([\s\S]*?\)\s*\{""").find(pspBody),
        )

        // 6. All 21 shells honor toolbarHeightDp (via ShellHeaderRow or explicit toolbarHeightDp on custom top bars).
        assertTrue(
            "ShellHeaderRow must enforce state.packGeometry.toolbarHeightDp.dp minimum height",
            Regex("""internal fun ShellHeaderRow\([\s\S]{0,1200}\.heightIn\(min\s*=\s*state\.packGeometry\.toolbarHeightDp\.dp\)""")
                .find(rootSrc) != null,
        )
        for ((src, sig) in listOf(
            rootSrc to "private fun PolishedGlassShell(",
            designPackSrc to "internal fun M3ExpressiveShell(",
            classicSrc to "internal fun Win95ClassicShell(",
        )) {
            val body = sliceFunction(src, sig)
            assertTrue("$sig custom top bar must enforce toolbarHeightDp", "toolbarHeightDp" in body)
        }

        // 7. Sub-element borders/dividers in the 10 shells derive from chromeRuleWidth instead of hardcoded 0.5-1.5dp.
        val ruleWidthShells =
            listOf(
                canonicalPackSrc to "internal fun BrutalistShell(",
                canonicalPackSrc to "internal fun SkeuomorphShell(",
                canonicalPackSrc to "internal fun CyberpunkShell(",
                designPackSrc to "internal fun PipBoyConsoleShell(",
                designPackSrc to "internal fun StargateCommandShell(",
                designPackSrc to "internal fun LiquidGlassShell(",
                rootSrc to "private fun TerminalWireframeShell(",
                rootSrc to "private fun RuleAndRailShell(",
                rootSrc to "private fun PressEditorialShell(",
                rootSrc to "private fun OrbitalHudShell(",
            )
        val hardcodedSubRuleRegex =
            Regex("""(BorderStroke|\.border)\s*\(\s*(0\.5|1|1\.25|1\.5)\.dp\b""")
        for ((src, sig) in ruleWidthShells) {
            val body = sliceFunction(src, sig)
            assertTrue("$sig must derive sub-element rules from chromeRuleWidth", "chromeRuleWidth" in body)
            assertNull(
                "$sig must not hardcode 0.5dp-1.5dp BorderStroke/border widths",
                hardcodedSubRuleRegex.find(body),
            )
        }
        val pipBoyTelemetry = sliceFunction(designPackSrc, "private fun PipBoyTelemetryCell(")
        val pipBoyGauge = sliceFunction(designPackSrc, "private fun PipBoyLinkGaugeCell(")
        assertTrue("PipBoyTelemetryCell must accept borderWidth", "borderWidth: Dp" in pipBoyTelemetry)
        assertTrue("PipBoyLinkGaugeCell must accept borderWidth", "borderWidth: Dp" in pipBoyGauge)
        assertNull("PipBoyTelemetryCell must not hardcode 1.dp border", hardcodedSubRuleRegex.find(pipBoyTelemetry))
        assertNull("PipBoyLinkGaugeCell must not hardcode 1.dp border", hardcodedSubRuleRegex.find(pipBoyGauge))

        // 8. ParcelAudioBar consumes pack geometry, rule width, surfaceTreatment, shadowPolicy, and densityTokens.
        val requiredAudioBarTokens =
            listOf(
                "LpLayoutModel.geometryFor(",
                "resolveShellRuleWidth(",
                "resolveShellChromeElevation(",
                "surfaceTreatment",
                "shadowPolicy",
                "densityTokens",
                "toolbarHeightDp",
            )
        for (token in requiredAudioBarTokens) {
            assertTrue("ParcelAudioBar.kt must reference $token", token in audioBarSrc)
        }
        assertNull(
            "ParcelAudioBar.kt must not hardcode BorderStroke(1.dp, ...)",
            Regex("""BorderStroke\s*\(\s*1\.dp\b""").find(audioBarSrc),
        )
        assertNull(
            "ParcelAudioBar.kt must not call HorizontalDivider without explicit thickness",
            Regex("""HorizontalDivider\s*\(\s*color\s*=""").find(audioBarSrc),
        )
    }
}
