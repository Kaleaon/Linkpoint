package app.linkpoint.viewer.theme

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
        effectiveProfile = MotionProfile.STANDARD,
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
        if (reducedMotion || powerOrThermalSuspended) {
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
