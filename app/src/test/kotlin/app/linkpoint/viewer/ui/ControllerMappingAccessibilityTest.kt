package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import app.linkpoint.viewer.input.GamepadButtonCatalog
import app.linkpoint.viewer.input.WorldAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ControllerMappingAccessibilityTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun everyHotspotContentDescriptionStartsWithVisibleLabel() {
        val actions: List<WorldAction?> = listOf(null) + WorldAction.entries
        for (spec in GamepadButtonCatalog.ALL_BUTTONS) {
            for (action in actions) {
                val visibleLabel = ControllerMappingAccessibility.hotspotVisibleLabel(spec, action)
                val description = ControllerMappingAccessibility.hotspotContentDescription(spec, action)
                assertTrue(
                    "Expected '$description' to start with visible label '$visibleLabel' for ${spec.shortGlyph}/${action?.name}",
                    description.startsWith(visibleLabel),
                )
            }
        }
    }

    @Test
    fun everyPickerChipContentDescriptionStartsWithVisibleGlyph() {
        val actions: List<WorldAction?> = listOf(null) + WorldAction.entries
        for (spec in GamepadButtonCatalog.ALL_BUTTONS) {
            for (action in actions) {
                val description = ControllerMappingAccessibility.pickerChipContentDescription(spec, action)
                assertTrue(
                    "Expected picker description '$description' to start with visible glyph '${spec.shortGlyph}'",
                    description.startsWith(spec.shortGlyph),
                )
                if (action != null) {
                    assertTrue(
                        "Expected picker description '$description' to mention current action '${action.label}'",
                        description.contains(action.label),
                    )
                }
            }
        }
    }

    @Test
    fun hotspotStateDescriptionIncludesSelectionPressedQuantizedPullAndBinding() {
        assertEquals(
            "Bound",
            ControllerMappingAccessibility.hotspotStateDescription(
                pressed = false,
                selected = false,
                isBound = true,
            ),
        )
        assertEquals(
            "Selected, Unbound",
            ControllerMappingAccessibility.hotspotStateDescription(
                pressed = false,
                selected = true,
                isBound = false,
            ),
        )
        assertEquals(
            "Selected, Pressed, Pulled 50%, Bound",
            ControllerMappingAccessibility.hotspotStateDescription(
                pressed = true,
                selected = true,
                isBound = true,
                analogPull = 0.54f,
            ),
        )
        // Slight analog drift below 5% quantizes to 0% and is omitted
        assertEquals(
            "Bound",
            ControllerMappingAccessibility.hotspotStateDescription(
                pressed = false,
                selected = false,
                isBound = true,
                analogPull = 0.03f,
            ),
        )
        assertEquals(
            "Pulled 100%, Bound",
            ControllerMappingAccessibility.hotspotStateDescription(
                pressed = false,
                selected = false,
                isBound = true,
                analogPull = 1.2f,
            ),
        )
    }

    @Test
    fun analogStickCanvasSemanticsExposeRoleImageAndQuantizedDeflection() {
        // Centered under slight drift
        val centeredConfig = SemanticsConfiguration().apply(
            ControllerMappingAccessibility.buildAnalogStickCanvasSemantics(
                stickTitle = "Left Stick",
                roleLabel = "Move & Strafe",
                axisX = 0.02f,
                axisY = -0.03f,
            ),
        )
        assertEquals(Role.Image, centeredConfig[SemanticsProperties.Role])
        assertEquals(
            listOf("Left Stick, Move & Strafe, centered"),
            centeredConfig[SemanticsProperties.ContentDescription],
        )

        // Deflected to 10% quantized steps
        val deflectedConfig = SemanticsConfiguration().apply(
            ControllerMappingAccessibility.buildAnalogStickCanvasSemantics(
                stickTitle = "Right Stick",
                roleLabel = "Camera Rotate",
                axisX = -0.34f,
                axisY = 0.78f,
            ),
        )
        assertEquals(Role.Image, deflectedConfig[SemanticsProperties.Role])
        assertEquals(
            listOf("Right Stick, Camera Rotate, left 30%, down 80%"),
            deflectedConfig[SemanticsProperties.ContentDescription],
        )

        // Slight drift around 50% produces identical announcement
        val d1 = ControllerMappingAccessibility.analogStickContentDescription(
            stickTitle = "Left Stick",
            roleLabel = "Move & Strafe",
            axisX = 0.51f,
            axisY = 0f,
        )
        val d2 = ControllerMappingAccessibility.analogStickContentDescription(
            stickTitle = "Left Stick",
            roleLabel = "Move & Strafe",
            axisX = 0.54f,
            axisY = 0f,
        )
        assertEquals("Left Stick, Move & Strafe, right 50%", d1)
        assertEquals(d1, d2)

        // Non-finite axis values safely fall back to centered
        assertEquals(
            "Left Stick, Move & Strafe, centered",
            ControllerMappingAccessibility.analogStickContentDescription(
                stickTitle = "Left Stick",
                roleLabel = "Move & Strafe",
                axisX = Float.NaN,
                axisY = Float.POSITIVE_INFINITY,
            ),
        )
    }

    @Test
    fun narrowViewportsStackControllerClustersBelow420Dp() {
        assertTrue(ControllerMappingAccessibility.shouldStackControllerClusters(244f))
        assertTrue(ControllerMappingAccessibility.shouldStackControllerClusters(320f))
        assertTrue(ControllerMappingAccessibility.shouldStackControllerClusters(419.9f))
        assertFalse(ControllerMappingAccessibility.shouldStackControllerClusters(420f))
        assertFalse(ControllerMappingAccessibility.shouldStackControllerClusters(600f))
    }

    @Test
    fun controllerMappingDiagramWiresSelectableReflowAndStickSemantics() {
        val source = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ControllerMappingDiagram.kt").readText()
        assertTrue(source.contains("ControllerMappingAccessibility.shouldStackControllerClusters"))
        assertTrue(source.contains("ControllerMappingAccessibility.hotspotContentDescription"))
        assertTrue(source.contains("ControllerMappingAccessibility.hotspotStateDescription"))
        assertTrue(source.contains("ControllerMappingAccessibility.pickerChipContentDescription"))
        assertTrue(source.contains("ControllerMappingAccessibility.buildAnalogStickCanvasSemantics"))
        assertTrue(source.contains(".audioSelectable("))
        assertFalse(
            "Old mismatched contentDescription override must be removed",
            source.contains("contentDescription = \"\${spec.fullName}: \${boundAction?.label ?: \"Unbound\"}\""),
        )
    }

    @Test
    fun visualGamepadButtonPickerGridWiresChipFocusTracking() {
        val diagramSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ControllerMappingDiagram.kt").readText()
        val pickerGridSource = diagramSource.substringAfter("fun VisualGamepadButtonPickerGrid(")
        assertTrue(
            "VisualGamepadButtonPickerGrid must expose optional onButtonFocusChanged callback",
            pickerGridSource.contains("onButtonFocusChanged: ((Int, Boolean) -> Unit)? = null"),
        )
        assertTrue(
            "VisualGamepadButtonPickerGrid chips must report focus changes via onFocusChanged",
            pickerGridSource.contains(".onFocusChanged { onButtonFocusChanged?.invoke(code, it.isFocused) }"),
        )

        val settingsSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ControlsSettingsScreen.kt").readText()
        val pickerCallSource = settingsSource
            .substringAfter("VisualGamepadButtonPickerGrid(")
            .substringBefore("dismissButton =")
        assertTrue(
            "ControlsSettingsScreen must connect VisualGamepadButtonPickerGrid focus to trackButtonFocus",
            pickerCallSource.contains("onButtonFocusChanged =") &&
                pickerCallSource.contains("trackButtonFocus(\"visual_pick_pad_\$code\", focused)"),
        )
    }
}
