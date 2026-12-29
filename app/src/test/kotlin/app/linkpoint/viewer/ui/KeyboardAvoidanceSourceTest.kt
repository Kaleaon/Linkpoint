package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guardrail tests ensuring every navigation shell, Zen Mode, chat composer, and custom modal
 * dialog with text inputs applies edge-to-edge IME avoidance so chat and text boxes always stay
 * visibly above the on-screen soft keyboard.
 */
class KeyboardAvoidanceSourceTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun allRootShellsAndZenModeApplyImeSafeInsets() {
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        // Helper must consume Scaffold padding before applying imePadding so bottom insets never double-count.
        assertTrue(root.contains("fun Modifier.keyboardSafeScaffoldBody("))
        assertTrue(root.contains(".consumeWindowInsets(scaffoldPadding)"))
        assertTrue(root.contains(".imePadding()"))

        // ShellScaffoldFrame must apply keyboardSafeScaffoldBody(pad) and hide bottomBar while IME is visible.
        val scaffoldFrameBlock = root
            .substringAfter("internal fun ShellScaffoldFrame(")
            .substringBefore("internal fun ShellHeaderRow(")
        assertTrue(
            "ShellScaffoldFrame must apply keyboardSafeScaffoldBody(pad)",
            scaffoldFrameBlock.contains("Modifier.keyboardSafeScaffoldBody(pad)"),
        )
        assertTrue(
            "ShellScaffoldFrame must hide bottomBar while IME is visible",
            scaffoldFrameBlock.contains("!imeVisible"),
        )

        // Zen Mode applies keyboardSafeScaffoldBody(pad) directly, 7 Root shells delegate to ShellScaffoldFrame,
        // and LCARS keeps safeAreaChromeInsets() on its outer frame while applying imePadding() to its content body.
        assertTrue(
            "Zen Mode must apply keyboardSafeScaffoldBody(pad)",
            Regex("""keyboardSafeScaffoldBody\s*\(\s*pad\s*\)""").findAll(root).count() >= 2,
        )
        val rootShellsSrc = root.substringAfter("private fun PolishedGlassShell(")
        val rootFrameUsages = Regex("""ShellScaffoldFrame\s*\(""").findAll(rootShellsSrc).count()
        assertTrue(
            "Expected all 7 Scaffold-backed Root shells to use ShellScaffoldFrame, found $rootFrameUsages",
            rootFrameUsages >= 7,
        )
        assertTrue(
            "LCARS shell must use safeAreaChromeInsets() on its outer frame and .imePadding() on its content body",
            Regex(
                """private fun LcarsSplitFrameShell\([\s\S]*?val lcarsInsets = safeAreaChromeInsets\(\)[\s\S]*?\.imePadding\(\)""",
            ).containsMatchIn(root),
        )

        // All 4 linkpoint-design shells in DesignPackShells must delegate to ShellScaffoldFrame.
        val designShells = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/DesignPackShells.kt")
        val designFrameUsages = Regex("""ShellScaffoldFrame\s*\(""").findAll(designShells).count()
        assertTrue(
            "Expected all 4 DesignPackShells to use ShellScaffoldFrame, found $designFrameUsages",
            designFrameUsages >= 4,
        )

        // All 5 classic app shells in ClassicAppShells must delegate to ShellScaffoldFrame.
        val classicShells = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ClassicAppShells.kt")
        val classicFrameUsages = Regex("""ShellScaffoldFrame\s*\(""").findAll(classicShells).count()
        assertTrue(
            "Expected all 5 ClassicAppShells to use ShellScaffoldFrame, found $classicFrameUsages",
            classicFrameUsages >= 5,
        )
    }

    @Test
    fun chatScreenAnchorsComposerAtBottomWithImeSendAndAutoScroll() {
        val chat = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt")

        assertTrue("Composer must support keyboard Send action", chat.contains("ImeAction.Send"))
        assertTrue("Composer must expose chat_composer_input testTag", chat.contains("testTag(\"chat_composer_input\")"))
        assertTrue("Transcripts must observe WindowInsets.ime to scroll latest messages into view", chat.contains("WindowInsets.ime"))

        // In LocalChat, Shout toggle is embedded inline inside Composer so the typing field sits flush above the keyboard.
        val localChatBlock = chat.substringAfter("private fun LocalChat(").substringBefore("private fun Messages(")
        val composerIdx = localChatBlock.indexOf("Composer(")
        val shoutIdx = localChatBlock.indexOf("chat_shout_switch")
        assertTrue("Expected inline chat_shout_switch inside LocalChat Composer", composerIdx >= 0 && shoutIdx > composerIdx)
        assertFalse("LocalChat should no longer render a separate ThemedSwitchRow above Composer", localChatBlock.contains("ThemedSwitchRow"))
    }

    @Test
    fun customModalDialogsWithTextInputsApplyImePadding() {
        for (relPath in listOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/LslScriptEditorDialog.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/LindenPaymentModal.kt",
        )) {
            val src = readAppSource(relPath)
            assertTrue("$relPath must set decorFitsSystemWindows = false for edge-to-edge IME handling", src.contains("decorFitsSystemWindows = false"))
            assertTrue("$relPath must use ThemedDialog (which applies .imePadding() and systemBarsPadding())", src.contains("ThemedDialog("))
        }

        // Manifest keeps adjustResize enabled for pre-API-35 / compatibility fallback.
        val manifest = readAppSource("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android:windowSoftInputMode=\"adjustResize\""))
        assertFalse(manifest.contains("adjustNothing"))
    }
}
