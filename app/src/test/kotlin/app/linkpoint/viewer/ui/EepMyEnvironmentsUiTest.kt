package app.linkpoint.viewer.ui

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.env.Water
import app.linkpoint.viewer.PhototoolsSkyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * UI contract & state tests for EEP Settings inventory actions, [MyEnvironmentsPickerSheet],
 * [PhototoolsDrawer], [QuickPrefsDrawer], [EepEditorDialog], and [PhototoolsSkyState].
 */
class EepMyEnvironmentsUiTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun inventoryActionSheetRendersSettingsApplyActionsAndParcelConfirm() {
        val infoSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt")

        assertTrue("Inventory filter chips must include InventoryAssetFilter.SETTINGS", infoSrc.contains("InventoryAssetFilter.SETTINGS to R.string.inventory_filter_settings"))
        assertTrue("InventoryActionBottomSheet must handle InventoryActionLogic.ASSET_SETTINGS", infoSrc.contains("InventoryActionLogic.ASSET_SETTINGS ->"))
        assertTrue("Must offer Apply Only to Myself", infoSrc.contains("inventory_sheet_settings_apply_local"))
        assertTrue("Must offer Apply to Parcel", infoSrc.contains("inventory_sheet_settings_apply_parcel"))
        assertTrue("Must offer Open in EEP Editor", infoSrc.contains("inventory_sheet_settings_open_eep"))
        assertTrue("Must offer Use Shared Environment", infoSrc.contains("inventory_sheet_settings_use_shared"))
        assertTrue("Must require confirmation dialog before parcel PUT", infoSrc.contains("inventory_settings_parcel_confirm"))
        assertTrue("Must call applySettingsAssetToGrid on confirm", infoSrc.contains("applySettingsAssetToGrid("))
    }

    @Test
    fun drawersAndEepEditorWireMyEnvironmentsPickerAndActivePresetState() {
        val phototools = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PhototoolsDrawer.kt")
        val quickPrefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")
        val eepEditor = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt")
        val picker = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MyEnvironmentsPickerSheet.kt")

        assertTrue("PhototoolsDrawer must expose My Environments chip", phototools.contains("phototools_my_environments"))
        assertTrue("PhototoolsDrawer must mount MyEnvironmentsPickerSheet", phototools.contains("MyEnvironmentsPickerSheet("))
        assertTrue("PhototoolsDrawer must highlight active inventory preset", phototools.contains("phototools_active_inventory_preset"))
        assertTrue("PhototoolsDrawer must check skyState.activeAssetId", phototools.contains("skyState.activeAssetId"))

        assertTrue("QuickPrefsDrawer must expose My Environments chip", quickPrefs.contains("quick_prefs_my_environments"))
        assertTrue("QuickPrefsDrawer must mount MyEnvironmentsPickerSheet", quickPrefs.contains("MyEnvironmentsPickerSheet("))
        assertTrue("QuickPrefsDrawer must respect RLVa lock", quickPrefs.contains("quick_prefs_rlva_env_locked"))
        assertTrue("QuickPrefsDrawer must recompose on rlvaRestrictions", quickPrefs.contains("host.session.rlvaRestrictions.collectAsState()"))
        assertTrue("QuickPrefsDrawer must display phototoolsSky.activePreset when activeAssetId != null", quickPrefs.contains("phototoolsSky.activeAssetId != null"))

        assertTrue("EepEditorDialog must expose Load from Inventory button", eepEditor.contains("eep_load_inventory_button"))
        assertTrue("EepEditorDialog must mount MyEnvironmentsPickerSheet", eepEditor.contains("MyEnvironmentsPickerSheet("))
        assertTrue("EepEditorDialog must collect pending item inside LaunchedEffect(host)", eepEditor.contains("LaunchedEffect(host)"))
        assertTrue("EepEditorDialog must consume pending inventory item", eepEditor.contains("consumePendingEepEditorSettingsItem()"))
        assertTrue("EepEditorDialog must launch picker load on dialog scope", eepEditor.contains("scope.launch { loadSettingsItemIntoEditor(item) }"))

        assertTrue("MyEnvironmentsPickerSheet must use ThemedTextField", picker.contains("ThemedTextField("))
        assertTrue("MyEnvironmentsPickerSheet must use ThemedChip", picker.contains("ThemedChip("))
        assertTrue("MyEnvironmentsPickerSheet must use ThemedButton", picker.contains("ThemedButton("))
        assertTrue("MyEnvironmentsPickerSheet must enforce 48dp minimum touch targets", picker.contains("defaultMinSize(minHeight = 48.dp)"))
        assertTrue("MyEnvironmentsPickerSheet must respect RLVa environment locks", picker.contains("canSetEnvironment()"))
        assertTrue("MyEnvironmentsPickerSheet must recompose on rlvaRestrictions", picker.contains("host.session.rlvaRestrictions.collectAsState()"))
    }

    @Test
    fun phototoolsSkyStateTracksActiveAssetIdAndDraftPopulatesFromParsedSettings() {
        val defaultState = PhototoolsSkyState()
        assertEquals("Region", defaultState.activePreset)
        assertNull(defaultState.activeAssetId)

        val assetId = UUID.randomUUID()
        val inventoryState = defaultState.copy(activePreset = "Alpine Sunset", activeAssetId = assetId)
        assertEquals("Alpine Sunset", inventoryState.activePreset)
        assertEquals(assetId, inventoryState.activeAssetId)

        val customSky = EnvironmentSerializer.withSunAngles(
            base = Env.DEFAULT_SKY,
            azimuthDeg = 210.0,
            elevationDeg = 15.0,
            starBrightness = 320.0,
        )
        val skyDraft = EepDraftState.fromParsedSettings(
            ParsedEnvironmentSettings.SkySettings("Alpine Sunset", customSky),
            RegionEnvironment.FALLBACK,
        )
        assertEquals(320f, skyDraft.starBrightness, 0.5f)
        assertEquals(210f, skyDraft.sunAzimuth, 1.0f)
        assertEquals(15f, skyDraft.sunElevation, 1.0f)
        assertFalse(skyDraft.useFourPhaseCycle)

        val customWater = Water(
            fogColor = doubleArrayOf(0.2, 0.5, 0.6),
            fogDensity = 8.0,
            fogMod = 0.7,
            fresnelOffset = 0.4,
            fresnelScale = 0.8,
            blurMultiplier = 0.1,
            normalScale = Env.DEFAULT_WATER.normalScale,
            scaleAbove = Env.DEFAULT_WATER.scaleAbove,
            scaleBelow = Env.DEFAULT_WATER.scaleBelow,
            wave1Direction = doubleArrayOf(2.0, -0.4),
            wave2Direction = doubleArrayOf(2.1, -1.1),
            normalMap = Env.DEFAULT_WATER_NORMAL,
            transparentTexture = Env.DEFAULT_WATER_TRANSPARENT,
        )
        val waterDraft = EepDraftState.fromParsedSettings(
            ParsedEnvironmentSettings.WaterSettings("Deep Lagoon", customWater),
            RegionEnvironment.FALLBACK,
        )
        assertEquals(8.0f, waterDraft.waterFogDensity, 0.05f)
        assertEquals(0.5f, waterDraft.fogG, 0.05f)
        assertFalse(waterDraft.useFourPhaseCycle)

        val dayCycle = EnvironmentSerializer.presetFourPointDayCycle(customSky, customWater, "Full Day")
        val dayDraft = EepDraftState.fromParsedSettings(
            ParsedEnvironmentSettings.DayCycleSettings("Full Day", dayCycle, dayLength = 21600.0),
            RegionEnvironment.FALLBACK,
        )
        assertTrue(dayDraft.useFourPhaseCycle)
        assertEquals(6f, dayDraft.dayLengthHours, 0.05f)
    }
}
