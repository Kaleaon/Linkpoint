package app.linkpoint.viewer.theme

import android.app.ActivityManager
import android.content.Context
import app.linkpoint.viewer.world.DevicePowerState

/** Coarse hardware capability tier evaluated once at startup for default UI effect selection. */
enum class DeviceHardwareTier {
    CONSTRAINED,
    STANDARD,
}

/**
 * Effective UI effects state resolved from user preferences, device hardware tier,
 * live power/thermal telemetry, and reduced-motion settings.
 */
data class UiEffectsState(
    val crtEffectsEnabled: Boolean,
    val glassEffectsEnabled: Boolean,
    val decorativeAnimationsEnabled: Boolean,
    val powerOrThermalSuspended: Boolean,
    val crtPausedByPowerPolicy: Boolean,
    val glassPausedByPowerPolicy: Boolean,
    val expressiveMotionEnabled: Boolean = false,
    val expressiveMotionDowngraded: Boolean = false,
)

/**
 * Pure, unit-testable policy that resolves effective UI effects flags without mutating
 * persisted user preferences.
 */
object UiEffectsPolicy {
    /**
     * Memory class threshold (in MiB) at or below which a device is classified as
     * [DeviceHardwareTier.CONSTRAINED] even when [ActivityManager.isLowRamDevice] is false.
     */
    const val LOW_MEMORY_CLASS_MB = 128

    /** Pure hardware-tier classifier suitable for unit tests and startup detection. */
    fun classifyHardwareTier(
        isLowRamDevice: Boolean,
        memoryClassMb: Int,
    ): DeviceHardwareTier = if (isLowRamDevice || (memoryClassMb in 1..LOW_MEMORY_CLASS_MB)) {
        DeviceHardwareTier.CONSTRAINED
    } else {
        DeviceHardwareTier.STANDARD
    }

    /** Evaluates the device hardware tier once from Android's [ActivityManager]. */
    fun detectHardwareTier(context: Context): DeviceHardwareTier {
        val am = runCatching {
            context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }.getOrNull() ?: return DeviceHardwareTier.STANDARD
        val isLowRam = runCatching { am.isLowRamDevice }.getOrDefault(false)
        val memClass = runCatching { am.memoryClass }.getOrDefault(0)
        return classifyHardwareTier(isLowRamDevice = isLowRam, memoryClassMb = memClass)
    }

    /** Default preference value for optional CRT and Liquid Glass effects when no preference is stored. */
    fun defaultEffectsEnabled(hardwareTier: DeviceHardwareTier): Boolean = hardwareTier != DeviceHardwareTier.CONSTRAINED

    /**
     * True when live in-app Battery Saver, OS Battery Saver, or thermal throttling should
     * temporarily suspend optional AGSL shaders, CRT scanlines, and continuous decorative loops.
     */
    fun isPowerOrThermalSuspended(
        appBatterySaver: Boolean,
        osPowerSaveMode: Boolean,
        thermalThrottling: Boolean,
    ): Boolean = appBatterySaver || osPowerSaveMode || thermalThrottling

    /** Convenience overload evaluating [isPowerOrThermalSuspended] from [DevicePowerState]. */
    fun isPowerOrThermalSuspended(powerState: DevicePowerState): Boolean = isPowerOrThermalSuspended(
        appBatterySaver = powerState.appBatterySaver,
        osPowerSaveMode = powerState.osPowerSaveMode,
        thermalThrottling = powerState.isThermalProtectionActive,
    )

    /**
     * Resolves effective UI effects from optional persisted preferences (`null` = unset),
     * hardware tier, live power/thermal state, reduced-motion preference, and active
     * layout [motionProfile].
     */
    fun resolve(
        crtPreference: Boolean?,
        glassPreference: Boolean?,
        hardwareTier: DeviceHardwareTier = DeviceHardwareTier.STANDARD,
        appBatterySaver: Boolean = false,
        osPowerSaveMode: Boolean = false,
        thermalThrottling: Boolean = false,
        reducedMotion: Boolean = false,
        motionProfile: MotionProfile = MotionProfile.STANDARD,
    ): UiEffectsState {
        val defaultOn = defaultEffectsEnabled(hardwareTier)
        val desiredCrt = crtPreference ?: defaultOn
        val desiredGlass = glassPreference ?: defaultOn
        val suspended = isPowerOrThermalSuspended(
            appBatterySaver = appBatterySaver,
            osPowerSaveMode = osPowerSaveMode,
            thermalThrottling = thermalThrottling,
        )
        val effectiveCrt = desiredCrt && !suspended
        val effectiveGlass = desiredGlass && !suspended
        val effectiveDecorativeAnimations =
            hardwareTier != DeviceHardwareTier.CONSTRAINED && !suspended && !reducedMotion
        val expressiveRequested = motionProfile == MotionProfile.EXPRESSIVE
        val expressiveMotionEnabled = expressiveRequested && effectiveDecorativeAnimations
        return UiEffectsState(
            crtEffectsEnabled = effectiveCrt,
            glassEffectsEnabled = effectiveGlass,
            decorativeAnimationsEnabled = effectiveDecorativeAnimations,
            powerOrThermalSuspended = suspended,
            crtPausedByPowerPolicy = desiredCrt && suspended,
            glassPausedByPowerPolicy = desiredGlass && suspended,
            expressiveMotionEnabled = expressiveMotionEnabled,
            expressiveMotionDowngraded = expressiveRequested && !expressiveMotionEnabled,
        )
    }

    /** Convenience overload reading live power and thermal state from [DevicePowerState]. */
    fun resolve(
        crtPreference: Boolean?,
        glassPreference: Boolean?,
        hardwareTier: DeviceHardwareTier = DeviceHardwareTier.STANDARD,
        powerState: DevicePowerState,
        reducedMotion: Boolean = false,
        motionProfile: MotionProfile = MotionProfile.STANDARD,
    ): UiEffectsState = resolve(
        crtPreference = crtPreference,
        glassPreference = glassPreference,
        hardwareTier = hardwareTier,
        appBatterySaver = powerState.appBatterySaver,
        osPowerSaveMode = powerState.osPowerSaveMode,
        thermalThrottling = powerState.isThermalProtectionActive,
        reducedMotion = reducedMotion,
        motionProfile = motionProfile,
    )
}
