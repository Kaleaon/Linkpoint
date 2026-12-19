package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * JVM contract tests verifying that the offline My World flow (`PlanetScreen` and the
 * `DestinationKind.LINKPOINT_WORLD` branch in `LoginScreen`) uses themed controls,
 * `LocalLinkpointLook`, localized string resources, ellipsized compact header layout,
 * and WCAG 2.2 focus/semantics support via `ThemedHoldActionButton` + `linkpointFocusable`.
 */
class PlanetScreenContractTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun planetScreenUsesThemedControlsAndLocalLinkpointLookWithoutRawM3Surfaces() {
        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt").readText()

        assertFalse("PlanetScreen must not import raw Material 3 Surface", src.contains("import androidx.compose.material3.Surface"))
        assertFalse("PlanetScreen must not import raw Material 3 Button", src.contains("import androidx.compose.material3.Button"))
        assertFalse("PlanetScreen must not import raw Material 3 OutlinedButton", src.contains("import androidx.compose.material3.OutlinedButton"))
        assertTrue("PlanetScreen must consume LocalLinkpointLook.current", src.contains("LocalLinkpointLook.current"))
        assertTrue("PlanetScreen header must use ThemedCard", src.contains("ThemedCard("))
        assertTrue("PlanetScreen must constrain header text Column with weight(1f)", src.contains("Modifier.weight(1f)"))
        assertTrue("PlanetScreen header text must ellipsize single-line text", src.contains("TextOverflow.Ellipsis"))
        assertTrue("PlanetScreen Fly button must expose localized stateDescription semantics", src.contains("stateDescription = flyStateDescription"))
    }

    @Test
    fun planetScreenPreservesAllRequiredTestTagsAndLocalizedStrings() {
        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt").readText()

        val requiredTags = listOf(
            "planet_surface",
            "planet_renderer_unavailable",
            "planet_leave",
            "planet_jump",
            "planet_descend",
            "planet_fly",
            "planet_turn_left",
            "planet_turn_right",
            "planet_look_up",
            "planet_look_down",
            "planet_strafe_left",
            "planet_strafe_right",
            "planet_forward",
            "planet_back",
        )
        for (tag in requiredTags) {
            assertTrue("PlanetScreen must preserve testTag '$tag'", src.contains("\"$tag\""))
        }

        val forbiddenHardcodedLiterals = listOf(
            "\"Leave\"",
            "\"Fly\"",
            "\"Fly ✓\"",
            "\"Look ↑\"",
            "\"Look ↓\"",
            "\"grounded\"",
            "\"airborne\"",
            "\"Turn left\"",
            "\"Turn right\"",
            "\"Strafe left\"",
            "\"Strafe right\"",
            "\"Move forward\"",
            "\"Move backward\"",
            "\"Held\"",
            "\"Released\"",
        )
        for (literal in forbiddenHardcodedLiterals) {
            assertFalse("PlanetScreen must not hardcode English literal $literal", src.contains(literal))
        }
    }

    @Test
    fun loginScreenMyWorldBranchUsesThemedControlsAndLocalizedResources() {
        val loginSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()
        val myWorldBranch = loginSrc
            .substringAfter("if (grid.kind == DestinationKind.LINKPOINT_WORLD) {")
            .substringBefore("} else {")

        assertTrue("My World branch must use ThemedTextField", myWorldBranch.contains("ThemedTextField("))
        assertTrue("My World branch must use ThemedButton", myWorldBranch.contains("ThemedButton("))
        assertTrue("My World branch must preserve world_display_name_input tag", myWorldBranch.contains("\"world_display_name_input\""))
        assertTrue("My World branch must preserve world_enter_button tag", myWorldBranch.contains("\"world_enter_button\""))
        assertTrue("My World branch must use shell_login_world_display_name", myWorldBranch.contains("R.string.shell_login_world_display_name"))
        assertTrue("My World branch must use shell_login_world_offline_planet_desc", myWorldBranch.contains("R.string.shell_login_world_offline_planet_desc"))
        assertTrue("My World branch must use shell_login_world_enter", myWorldBranch.contains("R.string.shell_login_world_enter"))
    }

    @Test
    fun themedHoldActionButtonUsesWcagTwoColorFocusRing() {
        val accessibleSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/components/AccessibleControls.kt").readText()
        val holdButtonBody = accessibleSrc.substringAfter("fun ThemedHoldActionButton(")
        val usesGlobalFocusIndication = holdButtonBody.contains("LocalFocusRingShape") &&
            holdButtonBody.contains("LocalIndication.current")
        val usesLinkpointFocusable = holdButtonBody.contains(".linkpointFocusable(")
        assertTrue(
            "ThemedHoldActionButton must use global LocalFocusRingShape + LocalIndication or Modifier.linkpointFocusable for WCAG two-color focus rings",
            usesGlobalFocusIndication || usesLinkpointFocusable,
        )
    }
}
