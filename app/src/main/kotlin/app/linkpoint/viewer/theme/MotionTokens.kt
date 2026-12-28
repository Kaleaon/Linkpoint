package app.linkpoint.viewer.theme

import android.app.ActivityManager
import android.content.Context
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Immutable
import app.linkpoint.viewer.world.DevicePowerState

/**
 * Immutable resolved motion tokens derived from the active [LayoutPack.motionProfile],
 * [UiEffectsState], and live reduced-motion state.
 *
 * Pure and JVM-testable with zero Android framework dependencies.
 */
@Immutable
data class ResolvedMotionTokens(
    val requestedProfile: MotionProfile,
    val effectiveProfile: MotionProfile,
    val isExpressiveActive: Boolean,
    val isMotionCollapsed: Boolean,
    val settleDurationMs: Int,
    val pressDurationMs: Int,
    val reflowDurationMs: Int,
    val toggleSlideDurationMs: Int,
    val isSpringSettle: Boolean,
    val settleEasing: Easing,
    val pressEasing: Easing,
    val reflowEasing: Easing,
    val toggleSlideEasing: Easing,
    val springDampingRatio: Float,
    val springStiffness: Float,
) {
    /** Returns a collapsed zero-duration copy of these tokens for reduced-motion or power-suspended states. */
    fun collapsed(): ResolvedMotionTokens = if (isMotionCollapsed) {
        this
    } else {
        MotionResolver.collapsedFor(requestedProfile)
    }

    /** Primary settle animation spec (sheets, drawers, banners, predictive-back recovery). */
    fun <T> settleSpec(): FiniteAnimationSpec<T> = when {
        isMotionCollapsed -> snap()

        isSpringSettle -> spring(
            dampingRatio = springDampingRatio,
            stiffness = springStiffness,
        )

        else -> tween(
            durationMillis = settleDurationMs,
            easing = settleEasing,
        )
    }

    /** Fast tactile press / micro-interaction animation spec. */
    fun <T> pressSpec(): FiniteAnimationSpec<T> = if (isMotionCollapsed) {
        snap()
    } else {
        tween(
            durationMillis = pressDurationMs,
            easing = pressEasing,
        )
    }

    /** Layout reflow / expand-collapse animation spec. */
    fun <T> reflowSpec(): FiniteAnimationSpec<T> = when {
        isMotionCollapsed -> snap()

        isSpringSettle -> spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = springStiffness,
        )

        else -> tween(
            durationMillis = reflowDurationMs,
            easing = reflowEasing,
        )
    }

    /** Toggle, chevron rotation, and sliding indicator animation spec. */
    fun <T> toggleSlideSpec(): FiniteAnimationSpec<T> = when {
        isMotionCollapsed -> snap()

        isSpringSettle -> spring(
            dampingRatio = springDampingRatio,
            stiffness = Spring.StiffnessMedium,
        )

        else -> tween(
            durationMillis = toggleSlideDurationMs,
            easing = toggleSlideEasing,
        )
    }

    /** Fade-in animation spec scaled to the active motion profile. */
    fun fadeInSpec(): FiniteAnimationSpec<Float> = if (isMotionCollapsed) {
        snap()
    } else {
        tween(
            durationMillis = reflowDurationMs,
            easing = reflowEasing,
        )
    }

    /** Fade-out animation spec scaled to the active motion profile. */
    fun fadeOutSpec(): FiniteAnimationSpec<Float> = if (isMotionCollapsed) {
        snap()
    } else {
        tween(
            durationMillis = toggleSlideDurationMs,
            easing = toggleSlideEasing,
        )
    }

    /** Standard vertical expand + fade enter transition for dropdowns and collapsible panels. */
    fun expandEnterTransition(): EnterTransition = if (isMotionCollapsed) {
        EnterTransition.None
    } else {
        fadeIn(animationSpec = fadeInSpec()) + expandVertically(animationSpec = reflowSpec())
    }

    /** Standard vertical shrink + fade exit transition for dropdowns and collapsible panels. */
    fun shrinkExitTransition(): ExitTransition = if (isMotionCollapsed) {
        ExitTransition.None
    } else {
        fadeOut(animationSpec = fadeOutSpec()) + shrinkVertically(animationSpec = toggleSlideSpec())
    }

    /** Top-anchored banner/sheet enter transition using profile settle physics. */
    fun bannerEnterTransition(): EnterTransition = if (isMotionCollapsed) {
        EnterTransition.None
    } else {
        slideInVertically(
            animationSpec = settleSpec(),
            initialOffsetY = { fullHeight -> -fullHeight },
        ) + fadeIn(animationSpec = fadeInSpec())
    }

    /** Top-anchored banner/sheet exit transition. */
    fun bannerExitTransition(): ExitTransition = if (isMotionCollapsed) {
        ExitTransition.None
    } else {
        fadeOut(
            animationSpec = tween(
                durationMillis = settleDurationMs,
                easing = settleEasing,
            ),
        )
    }
}

/**
 * Pure, JVM-testable motion token resolver mapping [MotionProfile] to canonical timing
 * and spring curves from `linkpoint-design/docs/DESIGN_LANGUAGE.md` §2.3 while honoring
 * reduced-motion, power/thermal suspension, and hardware tier policies.
 */
object MotionResolver {
    /** Canonical ease-out curve from DESIGN_LANGUAGE.md §2.3 (`cubic-bezier(0.1, 0.9, 0.2, 1)`). */
    val STANDARD_SETTLE_EASING: Easing = CubicBezierEasing(0.1f, 0.9f, 0.2f, 1f)

    // Canonical STANDARD profile durations (DESIGN_LANGUAGE.md §2.3)
    const val STANDARD_SETTLE_DURATION_MS: Int = 280
    const val STANDARD_PRESS_DURATION_MS: Int = 120
    const val STANDARD_REFLOW_DURATION_MS: Int = 200
    const val STANDARD_TOGGLE_SLIDE_DURATION_MS: Int = 180

    // Expressive profile durations and spring constants for the 5 expressive layout packs
    const val EXPRESSIVE_SETTLE_DURATION_MS: Int = 340
    const val EXPRESSIVE_PRESS_DURATION_MS: Int = 100
    const val EXPRESSIVE_REFLOW_DURATION_MS: Int = 240
    const val EXPRESSIVE_TOGGLE_SLIDE_DURATION_MS: Int = 220
    const val EXPRESSIVE_SPRING_DAMPING_RATIO: Float = Spring.DampingRatioLowBouncy
    const val EXPRESSIVE_SPRING_STIFFNESS: Float = Spring.StiffnessMediumLow

    /** Default fallback [ResolvedMotionTokens] for [LocalLinkpointMotion] outside [LinkpointTheme]. */
    fun default(): ResolvedMotionTokens = resolve(MotionProfile.STANDARD)

    /** Returns zero-duration collapsed motion tokens for the given requested profile. */
    fun collapsedFor(motionProfile: MotionProfile): ResolvedMotionTokens = ResolvedMotionTokens(
        requestedProfile = motionProfile,
        effectiveProfile = MotionProfile.REDUCED,
        isExpressiveActive = false,
        isMotionCollapsed = true,
        settleDurationMs = 0,
        pressDurationMs = 0,
        reflowDurationMs = 0,
        toggleSlideDurationMs = 0,
        isSpringSettle = false,
        settleEasing = STANDARD_SETTLE_EASING,
        pressEasing = FastOutSlowInEasing,
        reflowEasing = FastOutSlowInEasing,
        toggleSlideEasing = FastOutSlowInEasing,
        springDampingRatio = Spring.DampingRatioNoBouncy,
        springStiffness = Spring.StiffnessMedium,
    )

    /**
     * Resolves [ResolvedMotionTokens] from a [LayoutPack]'s [MotionProfile], reduced-motion state,
     * power/thermal suspension, and whether expressive physics are permitted by device policy.
     */
    fun resolve(
        motionProfile: MotionProfile,
        reducedMotion: Boolean = false,
        powerOrThermalSuspended: Boolean = false,
        expressiveAllowed: Boolean = true,
    ): ResolvedMotionTokens {
        if (reducedMotion || powerOrThermalSuspended || motionProfile == MotionProfile.REDUCED) {
            return collapsedFor(motionProfile)
        }
        val expressiveActive = motionProfile == MotionProfile.EXPRESSIVE && expressiveAllowed
        return if (expressiveActive) {
            ResolvedMotionTokens(
                requestedProfile = motionProfile,
                effectiveProfile = MotionProfile.EXPRESSIVE,
                isExpressiveActive = true,
                isMotionCollapsed = false,
                settleDurationMs = EXPRESSIVE_SETTLE_DURATION_MS,
                pressDurationMs = EXPRESSIVE_PRESS_DURATION_MS,
                reflowDurationMs = EXPRESSIVE_REFLOW_DURATION_MS,
                toggleSlideDurationMs = EXPRESSIVE_TOGGLE_SLIDE_DURATION_MS,
                isSpringSettle = true,
                settleEasing = STANDARD_SETTLE_EASING,
                pressEasing = FastOutSlowInEasing,
                reflowEasing = FastOutSlowInEasing,
                toggleSlideEasing = FastOutSlowInEasing,
                springDampingRatio = EXPRESSIVE_SPRING_DAMPING_RATIO,
                springStiffness = EXPRESSIVE_SPRING_STIFFNESS,
            )
        } else {
            ResolvedMotionTokens(
                requestedProfile = motionProfile,
                effectiveProfile = MotionProfile.STANDARD,
                isExpressiveActive = false,
                isMotionCollapsed = false,
                settleDurationMs = STANDARD_SETTLE_DURATION_MS,
                pressDurationMs = STANDARD_PRESS_DURATION_MS,
                reflowDurationMs = STANDARD_REFLOW_DURATION_MS,
                toggleSlideDurationMs = STANDARD_TOGGLE_SLIDE_DURATION_MS,
                isSpringSettle = false,
                settleEasing = STANDARD_SETTLE_EASING,
                pressEasing = FastOutSlowInEasing,
                reflowEasing = FastOutSlowInEasing,
                toggleSlideEasing = FastOutSlowInEasing,
                springDampingRatio = Spring.DampingRatioNoBouncy,
                springStiffness = Spring.StiffnessMediumLow,
            )
        }
    }

    /** Convenience overload resolving directly from a [LayoutPack] and optional [UiEffectsState]. */
    fun resolve(
        layout: LayoutPack,
        uiEffectsState: UiEffectsState? = null,
        reducedMotion: Boolean = false,
    ): ResolvedMotionTokens {
        val suspended = uiEffectsState?.powerOrThermalSuspended ?: false
        val expressiveAllowed = if (uiEffectsState != null) {
            uiEffectsState.decorativeAnimationsEnabled && !suspended && !reducedMotion
        } else {
            !reducedMotion
        }
        return resolve(
            motionProfile = layout.motionProfile,
            reducedMotion = reducedMotion,
            powerOrThermalSuspended = suspended,
            expressiveAllowed = expressiveAllowed,
        )
    }
}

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
            context.applicationContext.getSystemService(ActivityManager::class.java)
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
