package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards verifying that [WorldScreen] wires all Phototools snapshot/upload/EEP
 * callbacks and mounts [EepEditorDialog], and that [EepEditorDialog] follows the Ktheme
 * [ThemedToolPanel] + [ThemedHudChip] + [ThemedLabeledSlider] contract without raw Material
 * TabRow or Slider widgets.
 */
class PhototoolsAndEepStudioTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun worldScreenWiresAllPhototoolsCallbacksAndMountsEepEditorDialog() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        val drawerStart = world.indexOf("\n    PhototoolsDrawer(")
        assertTrue("WorldScreen must render PhototoolsDrawer", drawerStart >= 0)
        val drawerBlock = world.substring(drawerStart, (drawerStart + 1_200).coerceAtMost(world.length))

        for (requiredArg in listOf(
            "selectedFormat =",
            "selectedResolution =",
            "onSelectFormat =",
            "onSelectResolution =",
            "onUploadSnapshotToSl =",
            "onOpenEepEditor =",
        )) {
            assertTrue(
                "PhototoolsDrawer call in WorldScreen must pass '$requiredArg'",
                drawerBlock.contains(requiredArg),
            )
        }

        for ((message, snippet) in listOf(
            "WorldScreen must render WorldPhototoolsDrawer for ActiveWorldTool.PHOTOTOOLS" to
                "ActiveWorldTool.PHOTOTOOLS -> WorldPhototoolsDrawer(",
            "WorldScreen must save 2D snapshots with SnapshotCapture.save2dSnapshot" to
                "SnapshotCapture.save2dSnapshot(",
            "WorldScreen must still update cached viewport snapshot for bug reports" to
                "updateCachedViewportSnapshot",
            "WorldScreen must capture a frozen surface frame with SnapshotCapture.captureSurfaceBitmap for SL upload preview" to
                "SnapshotCapture.captureSurfaceBitmap(",
            "WorldScreen must route SL snapshot uploads through SnapshotPreviewSheet" to
                "SnapshotPreviewSheet(",
            "WorldScreen must mount EepEditorDialog via ActiveWorldTool.EEP_EDITOR" to
                "ActiveWorldTool.EEP_EDITOR -> EepEditorDialog(",
            "WorldScreen must dismiss active tools (including EEP editor) when zenMode activates" to
                "activeTool = ActiveWorldTool.NONE",
        )) {
            assertTrue(message, world.contains(snippet))
        }
    }

    @Test
    fun eepEditorDialogUsesThemedToolPanelRoleTabsAndLabeledSliders() {
        val eep = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt")

        assertTrue("EepEditorDialog must wrap content in ThemedToolPanel", eep.contains("ThemedToolPanel("))
        assertTrue("EepEditorDialog must render tabs with ThemedHudChip", eep.contains("ThemedHudChip("))
        assertTrue("EepEditorDialog tabs must declare Role.Tab", eep.contains("role = Role.Tab"))
        assertTrue("EepEditorDialog sliders must use ThemedLabeledSlider", eep.contains("ThemedLabeledSlider("))

        assertFalse("EepEditorDialog must not use raw Material TabRow", Regex("""(?<![A-Za-z0-9_])TabRow\s*\(""").containsMatchIn(eep))
        assertFalse("EepEditorDialog must not use raw Material Slider", Regex("""(?<![A-Za-z0-9_])Slider\s*\(""").containsMatchIn(eep))

        // Preserve existing test tags used by UI verification and accessibility checks.
        for (tag in listOf(
            "eep_editor_dialog",
            "eep_tab_\${tab.name.lowercase()}",
            "eep_sun_az",
            "eep_revert_local",
            "eep_apply_parcel",
            "eep_apply_region",
        )) {
            assertTrue("EepEditorDialog must preserve testTag '$tag'", eep.contains(tag))
        }
    }

    @Test
    fun phototoolsAndWorldScreenWireHandheldGyroViewfinderControlsAndLifecycle() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val drawer = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PhototoolsDrawer.kt")

        assertTrue(
            "WorldScreen must instantiate HandheldGyroViewfinderController",
            Regex("""HandheldGyroViewfinderController\(\s*context\s*=\s*ctx,""").containsMatchIn(world),
        )
        assertTrue(
            "WorldScreen must expose Gyro Viewfinder snapshot HUD bar controls",
            world.contains("world_gyro_viewfinder_toggle") &&
                world.contains("world_gyro_recenter_chip") &&
                world.contains("world_gyro_lock_chip") &&
                world.contains("world_gyro_shutter_chip"),
        )
        assertTrue(
            "WorldScreen must pause gyro sensor when Phototools closes or activity pauses",
            // Camera passthrough (a5890af3) also wants gyro tracking, so tracking is
            // gated on wantsGyro rather than phototoolsOpen alone; it must still be
            // ANDed with isWorldResumed and fall through to syncTracking(false).
            world.contains(
                "val phototoolsOpen = activeTool == ActiveWorldTool.PHOTOTOOLS\n" +
                    "        val wantsGyro = (phototoolsOpen && gyroViewfinderState.enabled) || cameraPassthroughActive\n" +
                    "        val canTrack = isWorldResumed && wantsGyro",
            ) && world.contains("gyroViewfinder.syncTracking(false)"),
        )

        for (tag in listOf(
            "phototools_gyro_toggle",
            "phototools_gyro_unavailable",
            "phototools_gyro_recenter",
            "phototools_gyro_lock",
            "phototools_gyro_sensitivity",
            "phototools_gyro_dutch_roll",
        )) {
            assertTrue("PhototoolsDrawer must expose testTag '$tag'", drawer.contains(tag))
        }
    }

    @Test
    fun phototoolsDrawerExposesColorGradingSlidersAndSavedLookPresets() {
        val drawer = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PhototoolsDrawer.kt")

        assertTrue("PhototoolsDrawer must use ThemedLabeledSlider", drawer.contains("ThemedLabeledSlider("))
        assertTrue("PhototoolsDrawer must use ThemedTextField for saved look names", drawer.contains("ThemedTextField("))
        assertTrue(
            "PhototoolsDrawer saved look input must wire worldTextInputFocus(host.worldInput)",
            drawer.contains(".worldTextInputFocus(host.worldInput)"),
        )
        assertTrue("PhototoolsDrawer must collect host.savedLookPresets", drawer.contains("host.savedLookPresets.collectAsState()"))
        assertTrue("PhototoolsDrawer must call host.saveCurrentLookPreset", drawer.contains("host.saveCurrentLookPreset("))
        assertTrue("PhototoolsDrawer must call host.applySavedLookPreset", drawer.contains("host.applySavedLookPreset("))
        assertTrue("PhototoolsDrawer must call host.deleteSavedLookPreset", drawer.contains("host.deleteSavedLookPreset("))

        for (tag in listOf(
            "phototools_temperature",
            "phototools_tint",
            "phototools_shadows",
            "phototools_midtones",
            "phototools_highlights",
            "phototools_look_name_input",
            "phototools_save_look_button",
            "phototools_saved_look_\${preset.id}",
            "phototools_delete_look_\${preset.id}",
        )) {
            assertTrue("PhototoolsDrawer must declare testTag '$tag'", drawer.contains(tag))
        }
    }
}
