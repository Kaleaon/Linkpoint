package app.linkpoint.viewer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Water
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.ParsedEnvironmentSettings
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.env.Sky
import app.linkpoint.core.env.Water
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class EepTab(val label: String) { SKY("Sky"), WATER("Water"), DAY_CYCLE("Day Cycle") }

private enum class GridApplyScope { PARCEL, REGION }

/**
 * Unified mutable draft state for all 26 Sky/Water sliders and Day Cycle controls in the EEP
 * editor, initialized from (and cleanly resettable to) the active [RegionEnvironment].
 */
internal data class EepDraftState(
    val baseSky: Sky,
    val baseWater: Water,
    // Sky parameters (17)
    val sunAzimuth: Float,
    val sunElevation: Float,
    val sunlightR: Float,
    val sunlightG: Float,
    val sunlightB: Float,
    val ambientLevel: Float,
    val blueHorizonR: Float,
    val blueHorizonG: Float,
    val blueHorizonB: Float,
    val hazeHorizon: Float,
    val hazeDensity: Float,
    val cloudShadow: Float,
    val cloudScale: Float,
    val starBrightness: Float,
    val moonBrightness: Float,
    val gamma: Float,
    val probeAmbiance: Float,
    // Water parameters (9)
    val fogR: Float,
    val fogG: Float,
    val fogB: Float,
    val waterFogDensity: Float,
    val underwaterFogMod: Float,
    val fresnelScale: Float,
    val fresnelOffset: Float,
    val blurMultiplier: Float,
    val waveSpeed: Float,
    // Day cycle parameters
    val useFourPhaseCycle: Boolean = false,
    val dayLengthHours: Float = 4f,
    val timeOfDayFraction: Float = 0.5f,
) {
    fun buildSky(): Sky {
        val base = baseSky
        val sunQ = Env.convertAzimuthAltitudeToQuat(
            Math.toRadians(sunAzimuth.toDouble()),
            Math.toRadians(sunElevation.toDouble()),
        )
        val moonQ = Env.convertAzimuthAltitudeToQuat(
            Math.toRadians(sunAzimuth.toDouble() + 180.0),
            Math.toRadians(-sunElevation.toDouble()),
        )
        return Sky(
            sunlightColor = doubleArrayOf(sunlightR.toDouble(), sunlightG.toDouble(), sunlightB.toDouble()),
            ambient = doubleArrayOf(ambientLevel.toDouble(), ambientLevel.toDouble(), ambientLevel.toDouble()),
            blueHorizon = doubleArrayOf(blueHorizonR.toDouble(), blueHorizonG.toDouble(), blueHorizonB.toDouble()),
            blueDensity = base.blueDensity,
            hazeHorizon = hazeHorizon.toDouble(),
            hazeDensity = hazeDensity.toDouble(),
            densityMultiplier = base.densityMultiplier,
            distanceMultiplier = base.distanceMultiplier,
            maxY = base.maxY,
            glow = base.glow,
            cloudShadow = cloudShadow.toDouble(),
            gamma = gamma.toDouble(),
            sunRotation = sunQ,
            moonRotation = moonQ,
            moonBrightness = moonBrightness.toDouble(),
            starBrightness = starBrightness.toDouble(),
            sunScale = base.sunScale,
            moonScale = base.moonScale,
            cloudColor = base.cloudColor,
            cloudPosDensity1 = base.cloudPosDensity1,
            cloudPosDensity2 = base.cloudPosDensity2,
            cloudScale = cloudScale.toDouble(),
            cloudScrollRate = base.cloudScrollRate,
            cloudVariance = base.cloudVariance,
            cloudId = base.cloudId,
            bloomId = base.bloomId,
            sunId = base.sunId,
            moonId = base.moonId,
            moistureLevel = base.moistureLevel,
            dropletRadius = base.dropletRadius,
            iceLevel = base.iceLevel,
            rainbowId = base.rainbowId,
            haloId = base.haloId,
            reflectionProbeAmbiance = probeAmbiance.toDouble(),
        )
    }

    fun buildWater(): Water {
        val base = baseWater
        return Water(
            fogColor = doubleArrayOf(fogR.toDouble(), fogG.toDouble(), fogB.toDouble()),
            fogDensity = waterFogDensity.toDouble(),
            fogMod = underwaterFogMod.toDouble(),
            fresnelOffset = fresnelOffset.toDouble(),
            fresnelScale = fresnelScale.toDouble(),
            blurMultiplier = blurMultiplier.toDouble(),
            normalScale = base.normalScale,
            scaleAbove = base.scaleAbove,
            scaleBelow = base.scaleBelow,
            wave1Direction = doubleArrayOf(waveSpeed.toDouble(), base.wave1Direction[1]),
            wave2Direction = doubleArrayOf(waveSpeed.toDouble() * 1.05, base.wave2Direction[1]),
            normalMap = base.normalMap,
            transparentTexture = base.transparentTexture,
        )
    }

    companion object {
        fun fromEnvironment(
            env: RegionEnvironment,
            nowSeconds: Double = System.currentTimeMillis() / 1000.0,
        ): EepDraftState {
            val sample = env.sample(nowSeconds)
            val initSun = EnvironmentSerializer.quatToAzimuthAltitudeDeg(sample.sky.sunRotation)
            val rawDayHours = (env.dayLength / 3600.0).toFloat()
            val dayHours = if (rawDayHours.isFinite() && rawDayHours > 0f) {
                rawDayHours.coerceIn(1f, 24f)
            } else {
                4f
            }
            return EepDraftState(
                baseSky = sample.sky,
                baseWater = sample.water,
                sunAzimuth = initSun.first,
                sunElevation = initSun.second,
                sunlightR = sample.sky.sunlightColor[0].toFloat().coerceIn(0f, 1.5f),
                sunlightG = sample.sky.sunlightColor[1].toFloat().coerceIn(0f, 1.5f),
                sunlightB = sample.sky.sunlightColor[2].toFloat().coerceIn(0f, 1.5f),
                ambientLevel = sample.sky.ambient[0].toFloat().coerceIn(0f, 1f),
                blueHorizonR = sample.sky.blueHorizon[0].toFloat().coerceIn(0f, 1.2f),
                blueHorizonG = sample.sky.blueHorizon[1].toFloat().coerceIn(0f, 1.2f),
                blueHorizonB = sample.sky.blueHorizon[2].toFloat().coerceIn(0f, 1.2f),
                hazeHorizon = sample.sky.hazeHorizon.toFloat().coerceIn(0f, 2f),
                hazeDensity = sample.sky.hazeDensity.toFloat().coerceIn(0f, 3f),
                cloudShadow = sample.sky.cloudShadow.toFloat().coerceIn(0f, 1f),
                cloudScale = sample.sky.cloudScale.toFloat().coerceIn(0.1f, 3f),
                starBrightness = sample.sky.starBrightness.toFloat().coerceIn(0f, 500f),
                moonBrightness = sample.sky.moonBrightness.toFloat().coerceIn(0f, 2f),
                gamma = sample.sky.gamma.toFloat().coerceIn(0.4f, 3f),
                probeAmbiance = sample.sky.reflectionProbeAmbiance.toFloat().coerceIn(0f, 2f),
                fogR = sample.water.fogColor[0].toFloat().coerceIn(0f, 1f),
                fogG = sample.water.fogColor[1].toFloat().coerceIn(0f, 1f),
                fogB = sample.water.fogColor[2].toFloat().coerceIn(0f, 1f),
                waterFogDensity = sample.water.fogDensity.toFloat().coerceIn(0f, 10f),
                underwaterFogMod = sample.water.fogMod.toFloat().coerceIn(0.05f, 2f),
                fresnelScale = sample.water.fresnelScale.toFloat().coerceIn(0f, 1f),
                fresnelOffset = sample.water.fresnelOffset.toFloat().coerceIn(0f, 1f),
                blurMultiplier = sample.water.blurMultiplier.toFloat().coerceIn(0f, 0.25f),
                waveSpeed = sample.water.wave1Direction[0].toFloat().coerceIn(-3f, 3f),
                useFourPhaseCycle = false,
                dayLengthHours = dayHours,
                timeOfDayFraction = 0.5f,
            )
        }

        fun fromParsedSettings(
            parsed: ParsedEnvironmentSettings,
            fallbackEnv: RegionEnvironment,
            nowSeconds: Double = System.currentTimeMillis() / 1000.0,
        ): EepDraftState {
            val fallbackSample = fallbackEnv.sample(nowSeconds)
            val resolvedEnv = when (parsed) {
                is ParsedEnvironmentSettings.SkySettings -> RegionEnvironment.fixed(parsed.sky, fallbackSample.water)

                is ParsedEnvironmentSettings.WaterSettings -> RegionEnvironment.fixed(fallbackSample.sky, parsed.water)

                is ParsedEnvironmentSettings.DayCycleSettings -> RegionEnvironment(
                    cycle = parsed.dayCycle,
                    dayLength = parsed.dayLength,
                    dayOffset = parsed.dayOffset,
                )
            }
            return fromEnvironment(resolvedEnv, nowSeconds).copy(
                useFourPhaseCycle = parsed is ParsedEnvironmentSettings.DayCycleSettings,
            )
        }
    }
}

/**
 * Non-blocking EEP Environment Studio side drawer supporting live Sky, Water, and Day Cycle tuning
 * over the 3D viewport, header peek collapse, guarded Parcel/Region `ExtEnvironment` apply, and
 * saving EEP Settings assets to Inventory.
 */
@Composable
fun EepEditorDialog(
    host: ViewerHost,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val parcel by host.session.parcel.collectAsState()
    val region by host.session.region.collectAsState()
    val cs = MaterialTheme.colorScheme

    var activeTab by remember { mutableStateOf(EepTab.SKY) }
    var localCollapsed by remember { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }
    var working by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var assetName by remember { mutableStateOf("Linkpoint Environment") }
    var saveTargetIndex by remember { mutableIntStateOf(0) } // 0 = Day Cycle, 1 = Sky, 2 = Water
    var pendingGridApply by remember { mutableStateOf<GridApplyScope?>(null) }
    var showMyEnvironments by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(EepDraftState.fromEnvironment(host.session.environment.value)) }

    suspend fun loadSettingsItemIntoEditor(item: InventoryItem) {
        working = true
        errorText = null
        statusText = null
        try {
            val applied = host.applyInventorySettingsLocally(item)
            if (applied == null) {
                errorText = "Environment changes are restricted by RLVa"
            } else {
                draft = EepDraftState.fromParsedSettings(applied, host.session.environment.value)
                assetName = item.name.ifBlank { applied.name }.take(63)
                saveTargetIndex = when (applied) {
                    is ParsedEnvironmentSettings.SkySettings -> 1
                    is ParsedEnvironmentSettings.WaterSettings -> 2
                    is ParsedEnvironmentSettings.DayCycleSettings -> 0
                }
                activeTab = when (applied) {
                    is ParsedEnvironmentSettings.SkySettings -> EepTab.SKY
                    is ParsedEnvironmentSettings.WaterSettings -> EepTab.WATER
                    is ParsedEnvironmentSettings.DayCycleSettings -> EepTab.DAY_CYCLE
                }
                statusText = "Loaded \"${item.name}\" from Inventory"
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            errorText = e.message ?: "Could not load Settings asset"
        } finally {
            working = false
        }
    }

    LaunchedEffect(host) {
        host.pendingEepEditorSettingsItem.collect { pending ->
            if (pending != null) {
                val item = host.consumePendingEepEditorSettingsItem() ?: return@collect
                loadSettingsItemIntoEditor(item)
            }
        }
    }

    fun previewLocally(state: EepDraftState) {
        val sky = state.buildSky()
        val water = state.buildWater()
        if (state.useFourPhaseCycle) {
            val cycle = EnvironmentSerializer.presetFourPointDayCycle(sky, water, assetName)
            host.session.setPreviewDayCycle(
                dayCycle = cycle,
                dayLength = (state.dayLengthHours * 3600f).toDouble(),
                scrubFraction = state.timeOfDayFraction.toDouble(),
            )
        } else {
            host.session.setFixedEnvironment(sky, water, null)
        }
    }

    fun updateDraftAndPreview(transform: (EepDraftState) -> EepDraftState) {
        val next = transform(draft)
        draft = next
        previewLocally(next)
    }

    fun executeGridApply(applyScope: GridApplyScope) {
        val parcelId = if (applyScope == GridApplyScope.PARCEL) {
            parcel?.localId ?: return
        } else {
            null
        }
        val snapshot = draft
        working = true
        errorText = null
        statusText = null
        scope.launch {
            try {
                val sky = snapshot.buildSky()
                val water = snapshot.buildWater()
                val cycle = if (snapshot.useFourPhaseCycle) {
                    EnvironmentSerializer.presetFourPointDayCycle(sky, water, assetName)
                } else {
                    null
                }
                host.session.applyEnvironmentToGrid(
                    sky = sky,
                    water = water,
                    parcelLocalId = parcelId,
                    dayLength = (snapshot.dayLengthHours * 3600f).toDouble(),
                    dayCycleOverride = cycle,
                )
                statusText = if (applyScope == GridApplyScope.PARCEL) {
                    "Applied EEP to parcel"
                } else {
                    "Applied EEP to region"
                }
            } catch (e: Exception) {
                errorText = e.message ?: if (applyScope == GridApplyScope.PARCEL) {
                    "Parcel EEP update denied"
                } else {
                    "Region EEP update requires estate manager"
                }
            } finally {
                working = false
            }
        }
    }

    val subtitle = parcel?.name?.takeIf { it.isNotBlank() }?.let { "Parcel: $it" }
        ?: "Local / Region Environment"

    ThemedToolPanel(
        title = stringResource(R.string.world_eep_editor_eep_environment_studio),
        subtitle = subtitle,
        accentColor = cs.primary,
        onClose = onDismiss,
        closeTestTag = "eep_close_button",
        showBody = !collapsed,
        headerActions = {
            ThemedIconButton(
                onClick = toggleCollapsed,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("eep_peek_toggle"),
            ) {
                Icon(
                    imageVector = if (collapsed) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = stringResource(
                        if (collapsed) {
                            R.string.world_eep_editor_peek_expand
                        } else {
                            R.string.world_eep_editor_peek_collapse
                        },
                    ),
                )
            }
        },
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("eep_editor_dialog"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EepTab.entries.forEach { tab ->
                ThemedHudChip(
                    label = tab.label,
                    icon = when (tab) {
                        EepTab.SKY -> Icons.Filled.WbSunny
                        EepTab.WATER -> Icons.Filled.Water
                        EepTab.DAY_CYCLE -> Icons.Filled.Schedule
                    },
                    selected = activeTab == tab,
                    role = Role.Tab,
                    onClick = { activeTab = tab },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("eep_tab_${tab.name.lowercase()}"),
                )
            }
        }

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (activeTab) {
                EepTab.SKY -> {
                    ThemedSectionTitle("Sun & Moon Geometry")
                    EepSliderRow("Sun Azimuth", draft.sunAzimuth, 0f..360f, "${draft.sunAzimuth.roundToInt()}°", "eep_sun_az") {
                        updateDraftAndPreview { d -> d.copy(sunAzimuth = it) }
                    }
                    EepSliderRow("Sun Elevation", draft.sunElevation, -45f..88f, "${draft.sunElevation.roundToInt()}°", "eep_sun_el") {
                        updateDraftAndPreview { d -> d.copy(sunElevation = it) }
                    }
                    EepSliderRow("Moon Brightness", draft.moonBrightness, 0f..2f, fmt2(draft.moonBrightness), "eep_moon_bright") {
                        updateDraftAndPreview { d -> d.copy(moonBrightness = it) }
                    }
                    EepSliderRow("Star Brightness", draft.starBrightness, 0f..500f, "${draft.starBrightness.roundToInt()}", "eep_star_bright") {
                        updateDraftAndPreview { d -> d.copy(starBrightness = it) }
                    }

                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    ThemedSectionTitle("Sunlight & Horizon Colors")
                    EepSliderRow("Sunlight Red", draft.sunlightR, 0f..1.5f, fmt2(draft.sunlightR), "eep_sun_r") {
                        updateDraftAndPreview { d -> d.copy(sunlightR = it) }
                    }
                    EepSliderRow("Sunlight Green", draft.sunlightG, 0f..1.5f, fmt2(draft.sunlightG), "eep_sun_g") {
                        updateDraftAndPreview { d -> d.copy(sunlightG = it) }
                    }
                    EepSliderRow("Sunlight Blue", draft.sunlightB, 0f..1.5f, fmt2(draft.sunlightB), "eep_sun_b") {
                        updateDraftAndPreview { d -> d.copy(sunlightB = it) }
                    }
                    EepSliderRow("Ambient Light", draft.ambientLevel, 0f..1f, fmt2(draft.ambientLevel), "eep_ambient") {
                        updateDraftAndPreview { d -> d.copy(ambientLevel = it) }
                    }
                    EepSliderRow("Horizon Red", draft.blueHorizonR, 0f..1.2f, fmt2(draft.blueHorizonR), "eep_hor_r") {
                        updateDraftAndPreview { d -> d.copy(blueHorizonR = it) }
                    }
                    EepSliderRow("Horizon Green", draft.blueHorizonG, 0f..1.2f, fmt2(draft.blueHorizonG), "eep_hor_g") {
                        updateDraftAndPreview { d -> d.copy(blueHorizonG = it) }
                    }
                    EepSliderRow("Horizon Blue", draft.blueHorizonB, 0f..1.2f, fmt2(draft.blueHorizonB), "eep_hor_b") {
                        updateDraftAndPreview { d -> d.copy(blueHorizonB = it) }
                    }

                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    ThemedSectionTitle("Atmosphere, Clouds & IBL")
                    EepSliderRow("Haze Horizon", draft.hazeHorizon, 0f..2f, fmt2(draft.hazeHorizon), "eep_haze_hor") {
                        updateDraftAndPreview { d -> d.copy(hazeHorizon = it) }
                    }
                    EepSliderRow("Haze Density", draft.hazeDensity, 0f..3f, fmt2(draft.hazeDensity), "eep_haze_den") {
                        updateDraftAndPreview { d -> d.copy(hazeDensity = it) }
                    }
                    EepSliderRow("Cloud Coverage", draft.cloudShadow, 0f..1f, fmt2(draft.cloudShadow), "eep_cloud_cov") {
                        updateDraftAndPreview { d -> d.copy(cloudShadow = it) }
                    }
                    EepSliderRow("Cloud Scale", draft.cloudScale, 0.1f..3f, fmt2(draft.cloudScale), "eep_cloud_scale") {
                        updateDraftAndPreview { d -> d.copy(cloudScale = it) }
                    }
                    EepSliderRow("Sky Gamma", draft.gamma, 0.4f..3f, fmt2(draft.gamma), "eep_gamma") {
                        updateDraftAndPreview { d -> d.copy(gamma = it) }
                    }
                    EepSliderRow("Probe Ambiance", draft.probeAmbiance, 0f..2f, fmt2(draft.probeAmbiance), "eep_probe_amb") {
                        updateDraftAndPreview { d -> d.copy(probeAmbiance = it) }
                    }
                }

                EepTab.WATER -> {
                    ThemedSectionTitle("Water Absorption & Fog")
                    EepSliderRow("Water Fog Red", draft.fogR, 0f..1f, fmt2(draft.fogR), "eep_water_r") {
                        updateDraftAndPreview { d -> d.copy(fogR = it) }
                    }
                    EepSliderRow("Water Fog Green", draft.fogG, 0f..1f, fmt2(draft.fogG), "eep_water_g") {
                        updateDraftAndPreview { d -> d.copy(fogG = it) }
                    }
                    EepSliderRow("Water Fog Blue", draft.fogB, 0f..1f, fmt2(draft.fogB), "eep_water_b") {
                        updateDraftAndPreview { d -> d.copy(fogB = it) }
                    }
                    EepSliderRow("Fog Density", draft.waterFogDensity, 0f..10f, fmt2(draft.waterFogDensity), "eep_water_den") {
                        updateDraftAndPreview { d -> d.copy(waterFogDensity = it) }
                    }
                    EepSliderRow("Underwater Fog Mod", draft.underwaterFogMod, 0.05f..2f, fmt2(draft.underwaterFogMod), "eep_underwater_mod") {
                        updateDraftAndPreview { d -> d.copy(underwaterFogMod = it) }
                    }

                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    ThemedSectionTitle("Surface Reflections & Waves")
                    EepSliderRow("Fresnel Scale", draft.fresnelScale, 0f..1f, fmt2(draft.fresnelScale), "eep_fresnel_scale") {
                        updateDraftAndPreview { d -> d.copy(fresnelScale = it) }
                    }
                    EepSliderRow("Fresnel Offset", draft.fresnelOffset, 0f..1f, fmt2(draft.fresnelOffset), "eep_fresnel_off") {
                        updateDraftAndPreview { d -> d.copy(fresnelOffset = it) }
                    }
                    EepSliderRow("Blur Multiplier", draft.blurMultiplier, 0f..0.25f, fmt2(draft.blurMultiplier), "eep_blur_mult") {
                        updateDraftAndPreview { d -> d.copy(blurMultiplier = it) }
                    }
                    EepSliderRow("Wave Speed", draft.waveSpeed, -3f..3f, fmt2(draft.waveSpeed), "eep_wave_speed") {
                        updateDraftAndPreview { d -> d.copy(waveSpeed = it) }
                    }
                }

                EepTab.DAY_CYCLE -> {
                    ThemedSectionTitle("Day Cycle Mode & Scrubber")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemedChip(
                            selected = !draft.useFourPhaseCycle,
                            onClick = { updateDraftAndPreview { d -> d.copy(useFourPhaseCycle = false) } },
                            label = { Text(stringResource(R.string.world_eep_editor_fixed_sky_water)) },
                            modifier = Modifier.testTag("eep_mode_fixed"),
                        )
                        ThemedChip(
                            selected = draft.useFourPhaseCycle,
                            onClick = { updateDraftAndPreview { d -> d.copy(useFourPhaseCycle = true) } },
                            label = { Text(stringResource(R.string.world_eep_editor_4_phase_day_cycle)) },
                            modifier = Modifier.testTag("eep_mode_daycycle"),
                        )
                    }
                    EepSliderRow(
                        label = "Time of Day Scrub",
                        value = draft.timeOfDayFraction,
                        range = 0f..1f,
                        display = formatCycleHour(draft.timeOfDayFraction),
                        tag = "eep_day_scrub",
                    ) {
                        updateDraftAndPreview { d ->
                            d.copy(timeOfDayFraction = it, useFourPhaseCycle = true)
                        }
                    }
                    EepSliderRow(
                        label = "Day Length",
                        value = draft.dayLengthHours,
                        range = 1f..24f,
                        display = "${draft.dayLengthHours.roundToInt()} hrs",
                        tag = "eep_day_length",
                    ) {
                        val next = draft.copy(dayLengthHours = it)
                        draft = next
                        if (next.useFourPhaseCycle) {
                            previewLocally(next)
                        }
                    }

                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    ThemedSectionTitle("Save Settings Asset to Inventory")
                    ThemedTextField(
                        value = assetName,
                        onValueChange = { assetName = it.take(63) },
                        label = { Text(stringResource(R.string.world_eep_editor_settings_asset_name)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .worldTextInputFocus(host.worldInput)
                            .testTag("eep_asset_name_input"),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Day Cycle", "Sky", "Water").forEachIndexed { idx, label ->
                            ThemedChip(
                                selected = saveTargetIndex == idx,
                                onClick = { saveTargetIndex = idx },
                                label = { Text(label) },
                            )
                        }
                    }
                    ThemedButton(
                        onClick = { showMyEnvironments = true },
                        enabled = !working,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("eep_load_inventory_button"),
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.world_eep_editor_load_from_inventory))
                    }
                    ThemedButton(
                        onClick = {
                            val snapshot = draft
                            working = true
                            errorText = null
                            statusText = null
                            scope.launch {
                                try {
                                    val sky = snapshot.buildSky()
                                    val water = snapshot.buildWater()
                                    val map = when (saveTargetIndex) {
                                        1 -> EnvironmentSerializer.skyToLlsd(sky, assetName)

                                        2 -> EnvironmentSerializer.waterToLlsd(water, assetName)

                                        else -> if (snapshot.useFourPhaseCycle) {
                                            EnvironmentSerializer.presetFourPointDayCycle(sky, water, assetName)
                                        } else {
                                            EnvironmentSerializer.singleFrameDayCycle(sky, water, assetName)
                                        }
                                    }
                                    val xml = EnvironmentSerializer.toSettingsAssetXml(map)
                                    val result = host.session.saveSettingsAsset(assetName.ifBlank { "Linkpoint EEP" }, xml)
                                    statusText = "Saved Settings asset to Inventory (${result.assetId})"
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    errorText = e.message ?: "Could not save Settings asset"
                                } finally {
                                    working = false
                                }
                            }
                        },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth().testTag("eep_save_inventory_button"),
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.world_eep_editor_save_to_inventory_settings_folder))
                    }
                }
            }

            if (working) {
                LinkpointLoadingState(
                    label = "Syncing EEP environment with grid…",
                    layout = LinkpointLoadingLayout.Inline,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
            }
            errorText?.let {
                Text(it, color = cs.error, style = MaterialTheme.typography.bodySmall)
            }
            statusText?.let {
                Text(it, color = cs.primary, style = MaterialTheme.typography.bodySmall)
            }
        }

        HorizontalDivider()
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = { pendingGridApply = GridApplyScope.PARCEL },
                    enabled = !working && parcel != null,
                    variant = ThemedButtonVariant.TONAL,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f).testTag("eep_apply_parcel"),
                ) {
                    Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.world_eep_editor_apply_to_parcel),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = { pendingGridApply = GridApplyScope.REGION },
                    enabled = !working,
                    variant = ThemedButtonVariant.TONAL,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f).testTag("eep_apply_region"),
                ) {
                    Icon(Icons.Filled.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.world_eep_editor_apply_to_region),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ThemedButton(
                onClick = {
                    host.useSharedEnvironment()
                    draft = EepDraftState.fromEnvironment(host.session.environment.value)
                    statusText = "Reverted to region/parcel sky"
                    errorText = null
                },
                enabled = !working,
                modifier = Modifier.fillMaxWidth().testTag("eep_revert_local"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.world_eep_editor_revert))
            }
        }
    }

    if (showMyEnvironments) {
        MyEnvironmentsPickerSheet(
            host = host,
            onDismiss = { showMyEnvironments = false },
            onSelectItem = { item ->
                showMyEnvironments = false
                scope.launch { loadSettingsItemIntoEditor(item) }
            },
            showUseSharedButton = false,
        )
    }

    val confirmScope = pendingGridApply
    if (confirmScope != null) {
        val targetName = when (confirmScope) {
            GridApplyScope.PARCEL -> parcel?.name?.takeIf { it.isNotBlank() } ?: "Current Parcel"
            GridApplyScope.REGION -> region?.name?.takeIf { it.isNotBlank() } ?: "Current Region"
        }
        ThemedDialog(
            title = stringResource(
                if (confirmScope == GridApplyScope.PARCEL) {
                    R.string.world_eep_editor_confirm_parcel_title
                } else {
                    R.string.world_eep_editor_confirm_region_title
                },
            ),
            onDismissRequest = { pendingGridApply = null },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingGridApply = null },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("eep_confirm_cancel"),
                ) {
                    Text(stringResource(R.string.world_eep_editor_confirm_cancel))
                }
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        pendingGridApply = null
                        executeGridApply(confirmScope)
                    },
                    enabled = !working,
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("eep_confirm_apply"),
                ) {
                    Text(stringResource(R.string.world_eep_editor_confirm_apply))
                }
            },
        ) {
            Text(
                stringResource(
                    if (confirmScope == GridApplyScope.PARCEL) {
                        R.string.world_eep_editor_confirm_parcel_body
                    } else {
                        R.string.world_eep_editor_confirm_region_body
                    },
                    targetName,
                ),
            )
        }
    }
}

@Composable
private fun EepSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    tag: String,
    onValueChange: (Float) -> Unit,
) {
    ThemedLabeledSlider(
        label = label,
        value = value.coerceIn(range.start, range.endInclusive),
        onValueChange = onValueChange,
        valueRange = range,
        valueFormatter = { display },
        sliderModifier = Modifier.testTag(tag),
    )
}

private fun fmt2(v: Float): String = LocaleFormatters.formatDecimal(v, decimals = 2)

private fun formatCycleHour(frac: Float): String {
    val totalMinutes = (frac.coerceIn(0f, 1f) * 24f * 60f).roundToInt() % (24 * 60)
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return LocaleFormatters.format("%02d:%02d SLT-cycle", h, m)
}
