package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.GroupChatEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Behavioral and structural contract tests verifying the shared shell chrome primitives,
 * live chat unread badge tracking, scrollable wide-screen rails, top-bar recovery banner
 * placement, heading semantics, and localized tab labels across all 17 Linkpoint shells.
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
    fun chatUnreadBadgeTracker_tracksIncomingLocalAndGroupChatAndResetsOnChatTab() {
        val tracker = ChatUnreadBadgeTracker()
        val groupId = UUID.randomUUID()
        val seedLocal =
            listOf(
                ChatEntry(
                    id = 1L,
                    kind = ChatKind.LOCAL,
                    fromId = null,
                    fromName = "Alice",
                    text = "History",
                    outgoing = false,
                    timestampMs = 1L,
                ),
            )
        val seedGroup =
            mapOf(
                groupId to
                    listOf(
                        GroupChatEntry(
                            id = 10L,
                            groupId = groupId,
                            fromId = null,
                            fromName = "Bob",
                            text = "Old group",
                            outgoing = false,
                            timestampMs = 1L,
                        ),
                    ),
            )

        // Initial seed does not count pre-existing history as unread.
        assertEquals(0, tracker.update(seedLocal, seedGroup, NavDestination.WORLD))

        // Incoming local + incoming group increment while outgoing entries are ignored.
        val updatedLocal =
            seedLocal +
                listOf(
                    ChatEntry(
                        id = 2L,
                        kind = ChatKind.LOCAL,
                        fromId = null,
                        fromName = "Alice",
                        text = "Hello!",
                        outgoing = false,
                        timestampMs = 2L,
                    ),
                    ChatEntry(
                        id = 3L,
                        kind = ChatKind.IM,
                        fromId = null,
                        fromName = "Me",
                        text = "Self echo",
                        outgoing = true,
                        timestampMs = 3L,
                    ),
                )
        val updatedGroup =
            mapOf(
                groupId to (
                    seedGroup.getValue(groupId) +
                        listOf(
                            GroupChatEntry(
                                id = 11L,
                                groupId = groupId,
                                fromId = null,
                                fromName = "Carol",
                                text = "Group ping",
                                outgoing = false,
                                timestampMs = 4L,
                            ),
                            GroupChatEntry(
                                id = 12L,
                                groupId = groupId,
                                fromId = null,
                                fromName = "Me",
                                text = "My reply",
                                outgoing = true,
                                timestampMs = 5L,
                            ),
                        )
                    ),
            )
        assertEquals(2, tracker.update(updatedLocal, updatedGroup, NavDestination.WORLD))

        // Re-emitting the same snapshot does not double-count.
        assertEquals(2, tracker.update(updatedLocal, updatedGroup, NavDestination.FRIENDS))

        // Opening NavDestination.CHAT clears unread and treats messages arriving on NavDestination.CHAT as read.
        assertEquals(0, tracker.update(updatedLocal, updatedGroup, NavDestination.CHAT))
        val onChatTabLocal =
            updatedLocal +
                ChatEntry(
                    id = 4L,
                    kind = ChatKind.LOCAL,
                    fromId = null,
                    fromName = "Alice",
                    text = "Seen live",
                    outgoing = false,
                    timestampMs = 6L,
                )
        assertEquals(0, tracker.update(onChatTabLocal, updatedGroup, NavDestination.CHAT))

        // Switching away again only counts messages arriving after leaving NavDestination.CHAT.
        val afterLeavingLocal =
            onChatTabLocal +
                ChatEntry(
                    id = 5L,
                    kind = ChatKind.IM,
                    fromId = null,
                    fromName = "Dave",
                    text = "New IM",
                    outgoing = false,
                    timestampMs = 7L,
                )
        assertEquals(1, tracker.update(afterLeavingLocal, updatedGroup, NavDestination.MAP))
    }

    @Test
    fun shellChromePrimitives_enforcesThemeTokensSemanticsAndScrollability() {
        val primitivesSrc = uiFile("ShellChromePrimitives.kt")
        val stringsShellXml = File(repoRoot(), "app/src/main/res/values/strings_shell.xml").readText()

        assertTrue(primitivesSrc.contains("internal data class ShellChromeState"))
        assertTrue(primitivesSrc.contains("val destinationBadges: Map<NavDestination, Int> = emptyMap()"))
        assertTrue(primitivesSrc.contains("internal fun ShellTabBadge("))
        assertTrue(primitivesSrc.contains("MaterialTheme.colorScheme"))
        assertTrue(primitivesSrc.contains("pluralStringResource(R.plurals.shell_tab_unread_count"))
        assertTrue(primitivesSrc.contains("internal fun ScrollableShellRail("))
        assertTrue(primitivesSrc.contains(".verticalScroll(rememberScrollState())"))
        assertTrue(primitivesSrc.contains(".selectableGroup()"))
        assertTrue(primitivesSrc.contains("internal fun ShellTopBarFrame("))
        assertTrue(primitivesSrc.contains("ErrorRecoveryBanner(host)"))
        assertTrue(primitivesSrc.contains("internal fun ShellTitleHeading("))
        assertTrue(
            primitivesSrc.contains("Modifier.semantics { heading() }") ||
                primitivesSrc.contains("modifier.semantics { heading() }"),
        )
        assertTrue(primitivesSrc.contains("stringResource(if (useRailLabel) destination.railLabelRes else destination.labelRes)"))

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
    fun allSeventeenShells_shareStateContractTopBarBannerHeadingsScrollableRailsBadgesAndLocalizedLabels() {
        val rootSrc = uiFile("Root.kt")
        val designPackSrc = uiFile("DesignPackShells.kt")
        val classicSrc = uiFile("ClassicAppShells.kt")

        // Main derives live chat unread counts and passes ShellChromeState to all 17 shells.
        assertTrue(rootSrc.contains("rememberChatUnreadCount(session = session, selectedDestination = destination)"))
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
                designPackShellNames.forEach { add(it to sliceFunction(designPackSrc, it)) }
                classicShellNames.forEach { add(it to sliceFunction(classicSrc, it)) }
            }
        assertEquals("Expected all 17 layout-pack shells", 17, allShellBodies.size)

        val hardcodedLabelRegex = Regex("""\b(t|tab|selectedTab)\.label\b""")
        for ((sig, body) in allShellBodies) {
            assertTrue("$sig must accept ShellChromeState", body.contains("state: ShellChromeState"))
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

        // Verify zero hardcoded Color(0x...) and zero CircularProgressIndicator in DesignPackShells & ClassicAppShells.
        for ((name, src) in listOf("DesignPackShells.kt" to designPackSrc, "ClassicAppShells.kt" to classicSrc)) {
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
}
