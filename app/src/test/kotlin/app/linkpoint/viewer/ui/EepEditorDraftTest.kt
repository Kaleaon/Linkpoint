package app.linkpoint.viewer.ui

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.RegionEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EepEditorDraftTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(File(relativePath), File("app/$relativePath"))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File("").absolutePath}")
        return file.readText()
    }

    @Test
    fun fromEnvironmentInitializesAllSlidersAndDayLength() {
        val customSky = EnvironmentSerializer.withSunAngles(
            base = Env.DEFAULT_SKY,
            azimuthDeg = 214.0,
            elevationDeg = 28.0,
            sunlight = doubleArrayOf(1.15, 0.85, 0.55),
            ambient = doubleArrayOf(0.42, 0.42, 0.42),
            blueHorizon = doubleArrayOf(0.60, 0.50, 0.70),
            starBrightness = 120.0,
        )
        val cycle = EnvironmentSerializer.singleFrameDayCycle(customSky, Env.DEFAULT_WATER)
        val payload = EnvironmentSerializer.extEnvironmentPayload(cycle, dayLength = 21600.0, dayOffset = 0.0)
        val env = RegionEnvironment.fromLlsd(payload)!!

        val draft = EepDraftState.fromEnvironment(env, nowSeconds = 0.0)
        assertEquals(6f, draft.dayLengthHours, 1e-3f)
        assertEquals(214f, draft.sunAzimuth, 0.5f)
        assertEquals(28f, draft.sunElevation, 0.5f)
        assertEquals(1.15f, draft.sunlightR, 1e-3f)
        assertEquals(0.85f, draft.sunlightG, 1e-3f)
        assertEquals(0.55f, draft.sunlightB, 1e-3f)
        assertEquals(0.42f, draft.ambientLevel, 1e-3f)
        assertEquals(120f, draft.starBrightness, 1e-2f)
        assertFalse(draft.useFourPhaseCycle)
    }

    @Test
    fun revertRebuildsDraftFromRegionBaselineWithoutLeakingPreviousEdits() {
        val regionEnv = RegionEnvironment.FALLBACK
        val baseline = EepDraftState.fromEnvironment(regionEnv, nowSeconds = 0.0)

        // User drags sunlightR and fogDensity
        val edited = baseline.copy(sunlightR = 1.45f, waterFogDensity = 8.5f, useFourPhaseCycle = true)
        assertEquals(1.45, edited.buildSky().sunlightColor[0], 1e-3)
        assertEquals(8.5, edited.buildWater().fogDensity, 1e-3)

        // User taps Revert -> draft rebuilt from region baseline, then drags a different slider (starBrightness)
        val reverted = EepDraftState.fromEnvironment(regionEnv, nowSeconds = 0.0)
        val nextEdit = reverted.copy(starBrightness = 320f)

        assertEquals(baseline.sunlightR.toDouble(), nextEdit.buildSky().sunlightColor[0], 1e-3)
        assertEquals(baseline.waterFogDensity.toDouble(), nextEdit.buildWater().fogDensity, 1e-3)
        assertEquals(320.0, nextEdit.buildSky().starBrightness, 1e-3)
        assertFalse(nextEdit.useFourPhaseCycle)
    }

    @Test
    fun eepEditorUsesThemedToolPanelGuardedApplyAndWorldTextInputFocus() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt")

        // Non-blocking ThemedToolPanel drawer instead of modal Dialog
        assertTrue(src.contains("ThemedToolPanel("))
        assertFalse(src.contains("androidx.compose.ui.window.Dialog"))
        assertFalse(Regex("""(?<![A-Za-z0-9_])Dialog\s*\(""").containsMatchIn(src))
        assertTrue(src.contains("eep_peek_toggle"))

        // World text input focus helper instead of raw onFocusChanged
        assertTrue(src.contains(".worldTextInputFocus(host.worldInput)"))
        assertFalse(src.contains(".onFocusChanged"))

        // Confirmation dialog for parcel/region grid apply
        assertTrue(src.contains("ThemedDialog("))
        assertTrue(src.contains("eep_confirm_apply"))
        assertTrue(src.contains("eep_confirm_cancel"))

        // All required test tags preserved
        val requiredTags = listOf(
            "eep_close_button",
            "eep_tab_\${tab.name.lowercase()}",
            "eep_revert_local",
            "eep_apply_parcel",
            "eep_apply_region",
            "eep_asset_name_input",
        )
        for (tag in requiredTags) {
            assertTrue("Missing required testTag '$tag'", src.contains(tag))
        }
    }
}
