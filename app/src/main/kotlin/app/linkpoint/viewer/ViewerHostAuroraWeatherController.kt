package app.linkpoint.viewer

import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.SavedLookPreset
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Cohesive feature controller for Aurora dynamic weather, EEP editor handoff,
 * phototools sky presets, and cinematic look presets, delegated from [ViewerHost].
 */
internal class ViewerHostAuroraWeatherController(
    private val host: ViewerHost,
) {
    fun setAuroraSkyEnabled(enabled: Boolean) {
        host.prefs.auroraSkyEnabled = enabled
        host.auroraSettings.update { it.copy(skyAuroraEnabled = enabled).normalized() }
    }

    fun setAuroraSkyIntensity(intensity: Float) {
        val clamped = intensity.coerceIn(0f, 1f)
        host.prefs.auroraSkyIntensity = clamped
        host.auroraSettings.update { it.copy(skyAuroraIntensity = clamped).normalized() }
    }

    fun setWeatherPreset(preset: WeatherPreset) {
        host.prefs.weatherPresetKey = preset.name
        host.weatherSettings.value = preset.toSettings(
            shelterCullingEnabled = host.weatherSettings.value.shelterCullingEnabled,
        )
    }

    fun updateWeatherSettings(next: WeatherSettings) {
        host.prefs.weatherPresetKey = next.preset.name
        host.weatherSettings.value = next
    }

    fun openEepEditorWithSettingsItem(item: InventoryItem) {
        if (!host.session.rlva.canSetEnvironment()) return
        host.pendingEepEditorSettingsItem.value = item
        host.pendingOpenEepEditor.value = true
    }

    fun consumePendingEepEditorSettingsItem(): InventoryItem? {
        val current = host.pendingEepEditorSettingsItem.value
        if (current != null) {
            host.pendingEepEditorSettingsItem.value = null
        }
        return current
    }

    fun consumePendingOpenEepEditor(): Boolean {
        val current = host.pendingOpenEepEditor.value
        if (current) {
            host.pendingOpenEepEditor.value = false
        }
        return current
    }

    fun setPhototoolsSkyPreset(
        preset: String,
        azimuthDeg: Float? = null,
        elevationDeg: Float? = null,
        activeAssetId: UUID? = null,
    ) {
        host.phototoolsSkyState.update { current ->
            current.copy(
                activePreset = preset,
                sunAzimuthDeg = azimuthDeg ?: current.sunAzimuthDeg,
                sunElevationDeg = elevationDeg ?: current.sunElevationDeg,
                activeAssetId = activeAssetId,
            )
        }
    }

    suspend fun applyInventorySettingsLocally(item: InventoryItem): ParsedEnvironmentSettings? {
        val resolved = host.session.inventory.value.resolveItem(item)
        val assetId = resolved.assetId?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
            ?: throw IllegalArgumentException("This Settings item has no valid asset UUID.")
        val parsed = host.session.applySettingsAssetLocally(assetId) ?: return null
        val activeSample = host.session.environment.value.sample(System.currentTimeMillis() / 1000.0)
        val (azDeg, elDeg) = EnvironmentSerializer.quatToAzimuthAltitudeDeg(activeSample.sky.sunRotation)
        setPhototoolsSkyPreset(
            preset = item.name.ifBlank { parsed.name },
            azimuthDeg = azDeg,
            elevationDeg = elDeg,
            activeAssetId = assetId,
        )
        return parsed
    }

    fun useSharedEnvironment() {
        host.session.clearFixedEnvironment()
        if (host.session.rlva.canSetEnvironment()) {
            setPhototoolsSkyPreset(preset = "Region", activeAssetId = null)
        }
    }

    fun updateCinematicLook(next: CinematicLookSettings) {
        val sanitized = next.sanitized()
        host.cinematicLook.value = sanitized
        host.prefs.saveCinematicLook(sanitized)
    }

    fun resetCinematicLook() {
        host.cinematicLook.value = CinematicLookSettings.DEFAULT
        host.prefs.saveCinematicLook(CinematicLookSettings.DEFAULT)
    }

    fun saveCurrentLookPreset(name: String) {
        val updated = upsertSavedLookPreset(
            existing = host.savedLookPresets.value,
            name = name,
            settings = host.cinematicLook.value,
        ) ?: return
        host.savedLookPresets.value = updated
        host.prefs.saveSavedLookPresets(updated)
    }

    fun applySavedLookPreset(preset: SavedLookPreset) {
        updateCinematicLook(preset.settings.sanitized())
    }

    fun deleteSavedLookPreset(id: String) {
        val updated = removeSavedLookPreset(host.savedLookPresets.value, id)
        if (updated == host.savedLookPresets.value) return
        host.savedLookPresets.value = updated
        host.prefs.saveSavedLookPresets(updated)
    }
}
