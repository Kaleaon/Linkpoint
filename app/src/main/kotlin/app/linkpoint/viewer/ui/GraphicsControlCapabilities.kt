package app.linkpoint.viewer.ui

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.SsaoQuality
import kotlin.math.roundToInt

/**
 * Pure-Kotlin badge identifiers for disabled or policy-locked graphics controls.
 * Mapped to localized string resources at the Compose UI boundary.
 */
internal enum class GraphicsCapabilityBadgeKey {
    ES_3_0_PLUS,
    FILAMENT_ONLY,
    BATTERY_SAVER,
    CONSTRAINED_TIER,
}

internal enum class DynamicResolutionSummaryKey {
    UNSUPPORTED_ES2,
    BATTERY_SAVER,
    CONSTRAINED_TIER,
    ENABLED,
    DISABLED,
}

internal enum class GlowBloomSummaryKey {
    BATTERY_SAVER,
    CONSTRAINED_TIER,
    ENABLED,
    DISABLED,
}

internal enum class BloomStrengthSummaryKey {
    BATTERY_SAVER,
    CONSTRAINED_TIER,
    NEEDS_GLOW,
    ENABLED,
}

internal enum class AntiAliasingSummaryKey {
    GLES,
    BATTERY_SAVER,
    CONSTRAINED_TIER,
    AVAILABLE,
}

internal enum class SsaoSummaryKey {
    GLES,
    BATTERY_SAVER,
    CONSTRAINED_TIER,
    AVAILABLE,
}

internal enum class SsrSummaryKey {
    GLES,
    BATTERY_SAVER,
    CONSTRAINED_TIER,
    NEEDS_IBL,
    ENABLED,
    DISABLED,
}

internal enum class OptionalPostFxSummaryKey {
    BATTERY_SAVER,
    CONSTRAINED_TIER,
    AVAILABLE,
}

internal enum class PhototoolsPostFxNoticeKey {
    BATTERY_SAVER,
    CONSTRAINED_TIER,
}

internal enum class PhototoolsQualityNoteKey {
    GLES,
    BATTERY_SAVER,
    CONSTRAINED_TIER,
}

/**
 * Pure-Kotlin policy-driven capability model unifying backend, [RenderTierPolicy], and
 * Battery Saver gating across [GraphicsSettingsPanel] and [PhototoolsDrawer].
 *
 * Computes effective enabled/checked/selected states, badges, and summary keys without
 * mutating stored user preferences so settings restore cleanly if conditions change.
 */
internal data class GraphicsControlCapabilities(
    val backend: RenderBackendCapabilities,
    val tierPolicy: RenderTierPolicy,
    val batterySaverEnabled: Boolean,
    val dynamicResolutionEnabled: Boolean,
    val dynamicResolutionLockedOn: Boolean,
    val dynamicResolutionBadgeKey: GraphicsCapabilityBadgeKey?,
    val dynamicResolutionMinScalePercent: Int,
    val dynamicResolutionMaxScalePercent: Int,
    val optionalPostFxEnabled: Boolean,
    val optionalPostFxBadgeKey: GraphicsCapabilityBadgeKey?,
    val glowBloomEnabled: Boolean,
    val glowBloomBadgeKey: GraphicsCapabilityBadgeKey?,
    val bloomStrengthBadgeKey: GraphicsCapabilityBadgeKey?,
    val godRaysEnabled: Boolean,
    val godRaysBadgeKey: GraphicsCapabilityBadgeKey?,
    val godRaysSummaryKey: OptionalPostFxSummaryKey,
    val skyAuroraEnabled: Boolean,
    val skyAuroraBadgeKey: GraphicsCapabilityBadgeKey?,
    val skyAuroraSummaryKey: OptionalPostFxSummaryKey,
    val filamentQualityEnabled: Boolean,
    val heavyPostAndAaEnabled: Boolean,
    val antiAliasingBadgeKey: GraphicsCapabilityBadgeKey?,
    val antiAliasingSummaryKey: AntiAliasingSummaryKey,
    val ssaoEnabled: Boolean,
    val ssaoBadgeKey: GraphicsCapabilityBadgeKey?,
    val ssaoSummaryKey: SsaoSummaryKey,
    val ssrBadgeKey: GraphicsCapabilityBadgeKey?,
    val phototoolsPostFxNoticeKey: PhototoolsPostFxNoticeKey?,
    val phototoolsQualityNoteKey: PhototoolsQualityNoteKey?,
) {
    fun effectiveDynamicResolutionChecked(rawEnabled: Boolean): Boolean = when {
        !backend.dynamicResolutionEnabled -> false
        dynamicResolutionLockedOn -> true
        else -> rawEnabled
    }

    fun dynamicResolutionSummaryKey(rawEnabled: Boolean): DynamicResolutionSummaryKey = when {
        !backend.dynamicResolutionEnabled -> DynamicResolutionSummaryKey.UNSUPPORTED_ES2
        batterySaverEnabled -> DynamicResolutionSummaryKey.BATTERY_SAVER
        tierPolicy.forceDynamicResolution -> DynamicResolutionSummaryKey.CONSTRAINED_TIER
        rawEnabled -> DynamicResolutionSummaryKey.ENABLED
        else -> DynamicResolutionSummaryKey.DISABLED
    }

    fun effectiveGlowBloomChecked(rawGlowOn: Boolean): Boolean = glowBloomEnabled && rawGlowOn

    fun glowBloomSummaryKey(rawGlowOn: Boolean): GlowBloomSummaryKey = when {
        batterySaverEnabled -> GlowBloomSummaryKey.BATTERY_SAVER
        tierPolicy.capOptionalPostFx -> GlowBloomSummaryKey.CONSTRAINED_TIER
        rawGlowOn -> GlowBloomSummaryKey.ENABLED
        else -> GlowBloomSummaryKey.DISABLED
    }

    fun isBloomStrengthEnabled(rawGlowOn: Boolean): Boolean = glowBloomEnabled && rawGlowOn

    fun bloomStrengthSummaryKey(rawGlowOn: Boolean): BloomStrengthSummaryKey = when {
        batterySaverEnabled -> BloomStrengthSummaryKey.BATTERY_SAVER
        tierPolicy.capOptionalPostFx -> BloomStrengthSummaryKey.CONSTRAINED_TIER
        rawGlowOn -> BloomStrengthSummaryKey.ENABLED
        else -> BloomStrengthSummaryKey.NEEDS_GLOW
    }

    fun effectiveGodRaysChecked(rawEnabled: Boolean): Boolean = godRaysEnabled && rawEnabled

    fun effectiveSkyAuroraChecked(rawEnabled: Boolean): Boolean = skyAuroraEnabled && rawEnabled

    fun isAntiAliasingModeEnabled(mode: AntiAliasingMode): Boolean {
        if (!filamentQualityEnabled) return false
        return when (mode) {
            AntiAliasingMode.TAA,
            AntiAliasingMode.MSAA_4X,
            -> heavyPostAndAaEnabled

            AntiAliasingMode.NONE,
            AntiAliasingMode.FXAA,
            -> true
        }
    }

    fun effectiveAntiAliasingMode(rawMode: AntiAliasingMode): AntiAliasingMode = when {
        !filamentQualityEnabled -> AntiAliasingMode.NONE
        !isAntiAliasingModeEnabled(rawMode) -> AntiAliasingMode.NONE
        else -> rawMode
    }

    fun effectiveSsaoQuality(rawQuality: SsaoQuality): SsaoQuality = if (ssaoEnabled) {
        rawQuality
    } else {
        SsaoQuality.OFF
    }

    fun isSsrEnabled(dynamicSkyIbl: Boolean): Boolean = heavyPostAndAaEnabled && dynamicSkyIbl

    fun effectiveSsrChecked(rawSsrEnabled: Boolean, dynamicSkyIbl: Boolean): Boolean = isSsrEnabled(dynamicSkyIbl) && rawSsrEnabled

    fun ssrSummaryKey(rawSsrEnabled: Boolean, dynamicSkyIbl: Boolean): SsrSummaryKey = when {
        !filamentQualityEnabled -> SsrSummaryKey.GLES
        batterySaverEnabled -> SsrSummaryKey.BATTERY_SAVER
        !tierPolicy.allowHeavyPostAndAa -> SsrSummaryKey.CONSTRAINED_TIER
        !dynamicSkyIbl -> SsrSummaryKey.NEEDS_IBL
        rawSsrEnabled -> SsrSummaryKey.ENABLED
        else -> SsrSummaryKey.DISABLED
    }
}

/**
 * Resolve all graphics and Phototools control gates from [RenderBackendStatus], [DeviceTier],
 * and [batterySaverEnabled] using [RenderTierPolicy.forTier] as the single source of truth.
 */
internal fun resolveGraphicsControlCapabilities(
    status: RenderBackendStatus,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    batterySaverEnabled: Boolean = false,
): GraphicsControlCapabilities {
    val backend = resolveRenderBackendCapabilities(status)
    val tierPolicy = RenderTierPolicy.forTier(deviceTier)

    val dynamicResolutionLockedOn = backend.dynamicResolutionEnabled &&
        (batterySaverEnabled || tierPolicy.forceDynamicResolution)
    val dynamicResolutionEnabled = backend.dynamicResolutionEnabled && !dynamicResolutionLockedOn
    val dynamicResolutionBadgeKey = when {
        !backend.dynamicResolutionEnabled -> GraphicsCapabilityBadgeKey.ES_3_0_PLUS
        batterySaverEnabled -> GraphicsCapabilityBadgeKey.BATTERY_SAVER
        tierPolicy.forceDynamicResolution -> GraphicsCapabilityBadgeKey.CONSTRAINED_TIER
        else -> null
    }

    val optionalPostFxEnabled = !batterySaverEnabled && !tierPolicy.capOptionalPostFx
    val optionalPostFxBadgeKey = when {
        batterySaverEnabled -> GraphicsCapabilityBadgeKey.BATTERY_SAVER
        tierPolicy.capOptionalPostFx -> GraphicsCapabilityBadgeKey.CONSTRAINED_TIER
        else -> null
    }
    val optionalPostFxSummaryKey = when {
        batterySaverEnabled -> OptionalPostFxSummaryKey.BATTERY_SAVER
        tierPolicy.capOptionalPostFx -> OptionalPostFxSummaryKey.CONSTRAINED_TIER
        else -> OptionalPostFxSummaryKey.AVAILABLE
    }
    val phototoolsPostFxNoticeKey = when {
        batterySaverEnabled -> PhototoolsPostFxNoticeKey.BATTERY_SAVER
        tierPolicy.capOptionalPostFx -> PhototoolsPostFxNoticeKey.CONSTRAINED_TIER
        else -> null
    }

    val filamentQualityEnabled = !backend.isGlesActive
    val heavyPostAndAaEnabled = filamentQualityEnabled && !batterySaverEnabled && tierPolicy.allowHeavyPostAndAa
    val heavyQualityBadgeKey = when {
        !filamentQualityEnabled -> GraphicsCapabilityBadgeKey.FILAMENT_ONLY
        batterySaverEnabled -> GraphicsCapabilityBadgeKey.BATTERY_SAVER
        !tierPolicy.allowHeavyPostAndAa -> GraphicsCapabilityBadgeKey.CONSTRAINED_TIER
        else -> null
    }
    val antiAliasingSummaryKey = when {
        !filamentQualityEnabled -> AntiAliasingSummaryKey.GLES
        batterySaverEnabled -> AntiAliasingSummaryKey.BATTERY_SAVER
        !tierPolicy.allowHeavyPostAndAa -> AntiAliasingSummaryKey.CONSTRAINED_TIER
        else -> AntiAliasingSummaryKey.AVAILABLE
    }
    val ssaoSummaryKey = when {
        !filamentQualityEnabled -> SsaoSummaryKey.GLES
        batterySaverEnabled -> SsaoSummaryKey.BATTERY_SAVER
        !tierPolicy.allowHeavyPostAndAa -> SsaoSummaryKey.CONSTRAINED_TIER
        else -> SsaoSummaryKey.AVAILABLE
    }
    val phototoolsQualityNoteKey = when {
        !filamentQualityEnabled -> PhototoolsQualityNoteKey.GLES
        batterySaverEnabled -> PhototoolsQualityNoteKey.BATTERY_SAVER
        !tierPolicy.allowHeavyPostAndAa -> PhototoolsQualityNoteKey.CONSTRAINED_TIER
        else -> null
    }

    return GraphicsControlCapabilities(
        backend = backend,
        tierPolicy = tierPolicy,
        batterySaverEnabled = batterySaverEnabled,
        dynamicResolutionEnabled = dynamicResolutionEnabled,
        dynamicResolutionLockedOn = dynamicResolutionLockedOn,
        dynamicResolutionBadgeKey = dynamicResolutionBadgeKey,
        dynamicResolutionMinScalePercent = (tierPolicy.dynamicResMinScale * 100f).roundToInt(),
        dynamicResolutionMaxScalePercent = (tierPolicy.dynamicResMaxScale * 100f).roundToInt(),
        optionalPostFxEnabled = optionalPostFxEnabled,
        optionalPostFxBadgeKey = optionalPostFxBadgeKey,
        glowBloomEnabled = optionalPostFxEnabled,
        glowBloomBadgeKey = optionalPostFxBadgeKey,
        bloomStrengthBadgeKey = optionalPostFxBadgeKey,
        godRaysEnabled = optionalPostFxEnabled,
        godRaysBadgeKey = optionalPostFxBadgeKey,
        godRaysSummaryKey = optionalPostFxSummaryKey,
        skyAuroraEnabled = optionalPostFxEnabled,
        skyAuroraBadgeKey = optionalPostFxBadgeKey,
        skyAuroraSummaryKey = optionalPostFxSummaryKey,
        filamentQualityEnabled = filamentQualityEnabled,
        heavyPostAndAaEnabled = heavyPostAndAaEnabled,
        antiAliasingBadgeKey = heavyQualityBadgeKey,
        antiAliasingSummaryKey = antiAliasingSummaryKey,
        ssaoEnabled = heavyPostAndAaEnabled,
        ssaoBadgeKey = heavyQualityBadgeKey,
        ssaoSummaryKey = ssaoSummaryKey,
        ssrBadgeKey = heavyQualityBadgeKey,
        phototoolsPostFxNoticeKey = phototoolsPostFxNoticeKey,
        phototoolsQualityNoteKey = phototoolsQualityNoteKey,
    )
}
