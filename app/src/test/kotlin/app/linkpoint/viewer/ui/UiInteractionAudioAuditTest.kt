package app.linkpoint.viewer.ui

import app.linkpoint.core.UiInteractionAudioScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Zero-raw static audit guardrail ensuring every interactive control in
 * `app/src/main/kotlin/app/linkpoint/viewer/ui/` routes through `Modifier.audioClickable`,
 * `Modifier.audioSelectable`, `Modifier.audioToggleable`, or shared `Themed*` audio primitives
 * rather than raw `.clickable`, `.selectable`, or `.toggleable`.
 */
class UiInteractionAudioAuditTest {

    @Test
    fun zeroRawClickableSelectableOrToggleableInUiScreens() {
        val uiRoot = UiInteractionAudioScanner.resolveUiRoot()
        val violations = UiInteractionAudioScanner.scanDirectory(uiRoot)

        assertTrue(
            "Raw .clickable/.selectable/.toggleable modifiers found in app/src/main/kotlin/app/linkpoint/viewer/ui/ " +
                "outside allowlisted audio primitives (${UiInteractionAudioScanner.ALLOWED_AUDIO_PRIMITIVE_FILES}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun scannerRejectsRawModifiersInUiScreensAndAcceptsAudioModifiersAndAllowlistedPrimitives() {
        val screenWithViolations =
            """
            package app.linkpoint.viewer.ui
            import androidx.compose.ui.Modifier
            fun SampleScreen() {
                val a = Modifier.clickable(role = Role.Button) { }
                val b = Modifier.selectable(selected = false, role = Role.Tab) { }
                val c = Modifier.toggleable(value = true, role = Role.Switch) { }
                val d = Modifier.audioClickable(role = Role.Button) { }
                val e = Modifier.audioSelectable(selected = false, role = Role.Tab) { }
                val f = Modifier.audioToggleable(value = true, role = Role.Switch) { }
                // Modifier.clickable { }
                val literal = ".toggleable(value = false)"
            }
            """.trimIndent()

        val violations = UiInteractionAudioScanner.scanSource("SampleScreen.kt", screenWithViolations)
        assertEquals(listOf("clickable", "selectable", "toggleable"), violations.map { it.modifierName })

        for (allowedFile in UiInteractionAudioScanner.ALLOWED_AUDIO_PRIMITIVE_FILES) {
            assertTrue(
                "Allowlisted primitive $allowedFile must be exempt",
                UiInteractionAudioScanner.scanSource(allowedFile, screenWithViolations).isEmpty(),
            )
        }
    }
}
