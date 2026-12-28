package app.linkpoint.viewer.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.linkpointHeading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Semantics and source-contract tests for [Modifier.linkpointHeading],
 * [app.linkpoint.viewer.ui.components.ThemedAlertDialog], and programmatic TalkBack heading
 * semantics across system sheets and core screens (WCAG 2.2 SC 1.3.1, SC 2.4.6, SC 2.4.10).
 */
class HeadingSemanticsContractTest {

    private fun resolveViewerRoot(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer"),
            File("app/src/main/kotlin/app/linkpoint/viewer"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate viewer source root from ${File(".").absolutePath}")
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun linkpointHeadingSetsHeadingPropertyWithoutClearingDescendants() {
        val modifier = Modifier.linkpointHeading() as SemanticsModifier
        val config = modifier.semanticsConfiguration
        assertTrue(
            "Modifier.linkpointHeading() must set SemanticsProperties.Heading",
            SemanticsProperties.Heading in config,
        )
        assertFalse(
            "Modifier.linkpointHeading() must not clear descendant semantics",
            config.isClearingSemantics,
        )
        assertFalse(
            "Modifier.linkpointHeading() must not merge descendants by default",
            config.isMergingSemanticsOfDescendants,
        )

        val mergedModifier = Modifier.linkpointHeading(mergeDescendants = true) as SemanticsModifier
        val mergedConfig = mergedModifier.semanticsConfiguration
        assertTrue(
            "Modifier.linkpointHeading(mergeDescendants = true) must set SemanticsProperties.Heading",
            SemanticsProperties.Heading in mergedConfig,
        )
        assertFalse(
            "Modifier.linkpointHeading(mergeDescendants = true) must not clear descendant semantics",
            mergedConfig.isClearingSemantics,
        )
        assertTrue(
            "Modifier.linkpointHeading(mergeDescendants = true) must merge descendants when requested",
            mergedConfig.isMergingSemanticsOfDescendants,
        )

        val builtConfig = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildHeadingSemantics(),
        )
        assertTrue(
            "AccessibleControlsDefaults.buildHeadingSemantics() must set SemanticsProperties.Heading",
            SemanticsProperties.Heading in builtConfig,
        )
    }

    @Test
    fun themedAlertDialogWrapsTitleWithHeadingSemanticsAndEnforcesMinTouchTarget() {
        val themedControls = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedControls.kt")
        val dialogFn = themedControls
            .substringAfter("fun ThemedAlertDialog(")
            .substringBefore("\n/**")
        assertTrue(
            "ThemedAlertDialog must exist in ThemedControls.kt",
            themedControls.contains("fun ThemedAlertDialog("),
        )
        assertTrue(
            "ThemedAlertDialog must wrap its title slot with Modifier.semantics { heading() }",
            dialogFn.contains("Modifier.semantics { heading() }"),
        )
        assertTrue(
            "ThemedAlertDialog must enforce 48dp minimum action heights",
            dialogFn.contains("defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)"),
        )
        assertTrue(
            "ThemedAlertDialog must delegate to ThemedDialog rather than raw Material 3 AlertDialog",
            dialogFn.contains("ThemedDialog(") &&
                !Regex("""(?<!Themed)\bAlertDialog\s*\(""").containsMatchIn(dialogFn),
        )

        val confirmDestructive = readAppSource(
            "src/main/kotlin/app/linkpoint/viewer/ui/components/ConfirmDestructiveDialog.kt",
        )
        assertTrue(
            "ConfirmDestructiveDialog must delegate to ThemedDialog or ThemedAlertDialog",
            confirmDestructive.contains("ThemedDialog(") || confirmDestructive.contains("ThemedAlertDialog("),
        )
        assertFalse(
            "ConfirmDestructiveDialog must not invoke raw AlertDialog(",
            Regex("""(?<!Themed)\bAlertDialog\s*\(""").containsMatchIn(confirmDestructive),
        )
    }

    @Test
    fun zeroRawAlertDialogCallsAnywhereInViewer() {
        val viewerRoot = resolveViewerRoot()
        val ktFiles = viewerRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(viewerRoot).path }
            .toList()

        val rawAlertDialogRegex = Regex("""(?<!Themed)\b(?:androidx\.compose\.material3\.)?AlertDialog\s*\(""")
        val violations = mutableListOf<String>()

        for (file in ktFiles) {
            val relPath = file.relativeTo(viewerRoot).path.replace('\\', '/')

            file.readLines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (rawAlertDialogRegex.containsMatchIn(line)) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertEquals(
            "Expected 0 raw Material 3 AlertDialog( calls anywhere in app/src/main/kotlin/app/linkpoint/viewer/ " +
                "(use ThemedDialog, ThemedAlertDialog, or ConfirmDestructiveDialog instead):\n" +
                violations.joinToString("\n"),
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun systemSheetsAndCoreScreensExposeProgrammaticHeadings() {
        val systemDialogSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SystemDialogSheetHost.kt")
        val containerFn = systemDialogSource
            .substringAfter("private fun SystemDialogSheetContainer(")
            .substringBefore("private fun RegionRestartSheetContent(")
        assertTrue(
            "SystemDialogSheetContainer must attach linkpointHeading() to categoryLabel",
            containerFn.contains("categoryLabel.uppercase(Locale.getDefault())") &&
                containerFn.contains(".linkpointHeading()"),
        )
        val regionRestartFn = systemDialogSource
            .substringAfter("private fun RegionRestartSheetContent(")
            .substringBefore("private fun SimulatorAlertSheetContent(")
        assertTrue(
            "RegionRestartSheetContent must attach linkpointHeading() to its headline",
            regionRestartFn.contains(".linkpointHeading()"),
        )

        val rootSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val accountHubSection = rootSource
            .substringAfter("if (showAccountHub)")
            .substringBefore("// Presence Quick-Switch Strip")
        assertTrue(
            "Root.kt Account Hub sheet must attach linkpointHeading() to residentName header",
            accountHubSection.contains("text = residentName") &&
                accountHubSection.contains(".linkpointHeading()"),
        )

        val loginSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        assertTrue(
            "LoginScreen.kt must attach linkpointHeading() to overlayTitle, brandHeader, and auto-reconnect title",
            Regex("""\.linkpointHeading\(\)""").findAll(loginSource).count() >= 3,
        )

        val chatSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt")
        assertTrue(
            "ChatScreen.kt must attach linkpointHeading() to IM and group thread headers",
            Regex("""\.linkpointHeading\(\)""").findAll(chatSource).count() >= 2,
        )

        val notificationSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        assertTrue(
            "NotificationCenterUi.kt must attach linkpointHeading() to security card title and drawer header",
            Regex("""\.linkpointHeading\(\)""").findAll(notificationSource).count() >= 2,
        )

        val objectBuySource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ObjectBuySheet.kt")
        assertTrue(
            "ObjectBuySheet.kt must attach linkpointHeading() to its header title",
            objectBuySource.contains(".linkpointHeading()"),
        )

        val pickerSource = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/InventoryAssetPickerSheet.kt")
        assertTrue(
            "InventoryAssetPickerSheet.kt must attach linkpointHeading() to its header title",
            pickerSource.contains(".linkpointHeading()"),
        )
    }
}
