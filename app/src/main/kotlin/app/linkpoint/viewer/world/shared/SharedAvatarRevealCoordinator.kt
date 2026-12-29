package app.linkpoint.viewer.world.shared

import app.linkpoint.core.env.AvatarLoadingSilhouetteMode
import kotlin.math.PI

/** Per-avatar loading and feet-up reveal progression phase. */
enum class AvatarLoadPhase {
    /** Assets (baked body textures or rigged mesh attachments) are still streaming. */
    LOADING,

    /** Assets have finished streaming (or load timeout elapsed); vertical reveal sweep is running. */
    REVEALING,

    /** Avatar is fully revealed and rendered normally without silhouette overdraw. */
    READY,
}

/**
 * Per-frame snapshot of an avatar's loading/reveal state consumed by both Filament
 * (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 */
data class AvatarRevealSnapshot(
    val phase: AvatarLoadPhase,
    /** Normalized feet-to-head reveal progress in `[0f, 1f]` (`0f` = feet, `1f` = head). */
    val revealProgress: Float,
    /** World-space Z coordinate of the avatar's feet (sweep start). */
    val feetWorldZ: Float,
    /** World-space Z coordinate of the avatar's head (sweep end). */
    val headWorldZ: Float,
    /** Current world-space Z sweep line (`-1e6f` while `LOADING`, `feet..head` while `REVEALING`). */
    val revealWorldZ: Float,
    /** True when Battery Saver, `CONSERVE` tier, or Simple Silhouette mode requires the flat fallback. */
    val useLightweightFallback: Boolean,
    /** Continuous animation phase in radians for subtle loading pulse. */
    val pulsePhase: Float,
) {
    /** True when the avatar's body should display a silhouette (either full-body or reveal overlay). */
    val showSilhouette: Boolean
        get() = phase != AvatarLoadPhase.READY

    /** True when incomplete rigged attachments owned by this avatar should be hidden from display. */
    val gateAttachments: Boolean
        get() = phase == AvatarLoadPhase.LOADING
}

/**
 * Pure-Kotlin, backend-agnostic coordinator tracking per-avatar loading and feet-up reveal state
 * across both Filament (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 *
 * Enforces:
 * - ARC JellyDoll precedence (`isJellyDolled == true` bypasses silhouette & reveal)
 * - Bounded load timeout ([loadTimeoutMs]) so slow or missing assets still sweep into [AvatarLoadPhase.READY]
 * - Bounded reveal sweep duration ([revealDurationMs], 500–700 ms default 600 ms) to keep dual-pass overdraw brief
 * - Automatic downgrade to lightweight flat translucent silhouette under Battery Saver or `CONSERVE` tier
 */
class SharedAvatarRevealCoordinator(
    private val revealDurationMs: Long = DEFAULT_REVEAL_DURATION_MS,
    private val loadTimeoutMs: Long = DEFAULT_LOAD_TIMEOUT_MS,
) {
    private class Entry(
        var firstLoadingMs: Long,
        var phase: AvatarLoadPhase,
        var revealStartMs: Long = 0L,
        var lastSnapshot: AvatarRevealSnapshot = READY_SNAPSHOT,
    )

    private val entries = HashMap<Long, Entry>()

    /**
     * Evaluate and advance the loading/reveal state for one avatar at [nowMs].
     *
     * @param avatarLocalId Region-local ID of the avatar.
     * @param nowMs Monotonic timestamp in milliseconds.
     * @param worldPosZ Avatar center world-space Z coordinate (meters, Z-up).
     * @param avatarScaleZ Avatar height scale in meters (clamped to `[0.5f, 4.0f]`).
     * @param hasPendingBodyTextures True if any visible classic body slot texture is still downloading.
     * @param hasPendingRiggedAttachments True if any worn rigged mesh attachment is still decoding or missing textures.
     * @param isJellyDolled True when ARC complexity JellyDoll override is active (takes precedence).
     * @param mode User-selected graphics setting for avatar loading silhouettes.
     * @param batterySaverEnabled True when Battery Saver mode is active.
     * @param governorTier Current [AdaptiveFrameGovernor.BudgetTier].
     */
    fun updateAvatar(
        avatarLocalId: Long,
        nowMs: Long,
        worldPosZ: Float,
        avatarScaleZ: Float,
        hasPendingBodyTextures: Boolean,
        hasPendingRiggedAttachments: Boolean,
        isJellyDolled: Boolean,
        mode: AvatarLoadingSilhouetteMode,
        batterySaverEnabled: Boolean,
        governorTier: AdaptiveFrameGovernor.BudgetTier,
    ): AvatarRevealSnapshot {
        // ARC JellyDoll and explicit OFF setting always bypass silhouette masking.
        if (isJellyDolled || mode == AvatarLoadingSilhouetteMode.OFF) {
            val _ = entries.remove(avatarLocalId)
            return READY_SNAPSHOT
        }

        val clampedHeight = if (avatarScaleZ.isFinite()) avatarScaleZ.coerceIn(MIN_AVATAR_HEIGHT_M, MAX_AVATAR_HEIGHT_M) else DEFAULT_AVATAR_HEIGHT_M
        val halfHeight = clampedHeight * 0.5f + VERTICAL_SWEEP_MARGIN_M
        val feetZ = worldPosZ - halfHeight
        val headZ = worldPosZ + halfHeight
        val lightweight = shouldUseLightweightFallback(mode, batterySaverEnabled, governorTier)
        val hasPendingAssets = hasPendingBodyTextures || hasPendingRiggedAttachments
        val pulsePhase = ((nowMs % PULSE_PERIOD_MS).toFloat() / PULSE_PERIOD_MS.toFloat()) * (2f * PI.toFloat())

        val existing = entries[avatarLocalId]
        if (existing == null) {
            if (!hasPendingAssets) {
                // Already fully cached on first sight; stay READY without flashing a silhouette.
                val entry = Entry(firstLoadingMs = nowMs, phase = AvatarLoadPhase.READY)
                entry.lastSnapshot = readySnapshot(feetZ, headZ, lightweight, pulsePhase)
                entries[avatarLocalId] = entry
                return entry.lastSnapshot
            }
            val entry = Entry(firstLoadingMs = nowMs, phase = AvatarLoadPhase.LOADING)
            entry.lastSnapshot = AvatarRevealSnapshot(
                phase = AvatarLoadPhase.LOADING,
                revealProgress = 0f,
                feetWorldZ = feetZ,
                headWorldZ = headZ,
                revealWorldZ = NO_CLIP_REVEAL_Z,
                useLightweightFallback = lightweight,
                pulsePhase = pulsePhase,
            )
            entries[avatarLocalId] = entry
            return entry.lastSnapshot
        }

        when (existing.phase) {
            AvatarLoadPhase.LOADING -> {
                val timedOut = (nowMs - existing.firstLoadingMs) >= loadTimeoutMs
                if (!hasPendingAssets || timedOut) {
                    if (lightweight) {
                        // In lightweight mode (Battery Saver / CONSERVE / Simple Silhouette),
                        // skip the dual-pass vertical clip sweep to avoid overdraw.
                        existing.phase = AvatarLoadPhase.READY
                        existing.lastSnapshot = readySnapshot(feetZ, headZ, lightweight = true, pulsePhase = pulsePhase)
                    } else {
                        existing.phase = AvatarLoadPhase.REVEALING
                        existing.revealStartMs = nowMs
                        existing.lastSnapshot = AvatarRevealSnapshot(
                            phase = AvatarLoadPhase.REVEALING,
                            revealProgress = 0f,
                            feetWorldZ = feetZ,
                            headWorldZ = headZ,
                            revealWorldZ = feetZ,
                            useLightweightFallback = false,
                            pulsePhase = pulsePhase,
                        )
                    }
                } else {
                    existing.lastSnapshot = AvatarRevealSnapshot(
                        phase = AvatarLoadPhase.LOADING,
                        revealProgress = 0f,
                        feetWorldZ = feetZ,
                        headWorldZ = headZ,
                        revealWorldZ = NO_CLIP_REVEAL_Z,
                        useLightweightFallback = lightweight,
                        pulsePhase = pulsePhase,
                    )
                }
            }

            AvatarLoadPhase.REVEALING -> {
                if (lightweight) {
                    // Immediate downgrade to READY if Battery Saver or CONSERVE activates mid-sweep.
                    existing.phase = AvatarLoadPhase.READY
                    existing.lastSnapshot = readySnapshot(feetZ, headZ, lightweight = true, pulsePhase = pulsePhase)
                } else {
                    val elapsed = (nowMs - existing.revealStartMs).coerceAtLeast(0L)
                    val duration = revealDurationMs.coerceAtLeast(1L)
                    val rawProgress = (elapsed.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    if (rawProgress >= 1f) {
                        existing.phase = AvatarLoadPhase.READY
                        existing.lastSnapshot = readySnapshot(feetZ, headZ, lightweight = false, pulsePhase = pulsePhase)
                    } else {
                        val eased = smoothstep01(rawProgress)
                        val revealZ = feetZ + (headZ - feetZ) * eased
                        existing.lastSnapshot = AvatarRevealSnapshot(
                            phase = AvatarLoadPhase.REVEALING,
                            revealProgress = rawProgress,
                            feetWorldZ = feetZ,
                            headWorldZ = headZ,
                            revealWorldZ = revealZ,
                            useLightweightFallback = false,
                            pulsePhase = pulsePhase,
                        )
                    }
                }
            }

            AvatarLoadPhase.READY -> {
                existing.lastSnapshot = readySnapshot(feetZ, headZ, lightweight, pulsePhase)
            }
        }
        return existing.lastSnapshot
    }

    /** Return the latest snapshot for [avatarLocalId], or [READY_SNAPSHOT] if untracked. */
    fun snapshotFor(avatarLocalId: Long): AvatarRevealSnapshot = entries[avatarLocalId]?.lastSnapshot ?: READY_SNAPSHOT

    /** True when rigged attachments belonging to [avatarLocalId] should be hidden from display while streaming continues. */
    fun isAttachmentDisplayGated(avatarLocalId: Long): Boolean = entries[avatarLocalId]?.phase == AvatarLoadPhase.LOADING

    /** True if any tracked avatar is currently animating a feet-up reveal sweep (requiring continuous frames). */
    fun hasActiveRevealAnimation(): Boolean = entries.values.any { it.phase == AvatarLoadPhase.REVEALING }

    /**
     * True while any tracked avatar is still [AvatarLoadPhase.LOADING] or
     * [AvatarLoadPhase.REVEALING]. Renderers with retained draw lists must keep
     * rebuilding while this is true: the load timeout and reveal sweep only
     * advance when [updateAvatar] is re-evaluated, so retaining a draw list
     * built during LOADING freezes the avatar as a silhouette blob with its
     * rigged attachments gated off indefinitely.
     */
    fun hasLoadingOrRevealingAvatars(): Boolean = entries.values.any { it.phase != AvatarLoadPhase.READY }

    /** Remove entries for avatars no longer present in the region. */
    fun pruneAbsent(activeAvatarIds: Set<Long>) {
        if (entries.isEmpty()) return
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            if (it.next().key !in activeAvatarIds) {
                it.remove()
            }
        }
    }

    /** Clear all tracked avatar states (e.g. on region crossing or renderer teardown). */
    fun clear() {
        entries.clear()
    }

    private fun readySnapshot(
        feetZ: Float,
        headZ: Float,
        lightweight: Boolean,
        pulsePhase: Float,
    ): AvatarRevealSnapshot = AvatarRevealSnapshot(
        phase = AvatarLoadPhase.READY,
        revealProgress = 1f,
        feetWorldZ = feetZ,
        headWorldZ = headZ,
        revealWorldZ = headZ,
        useLightweightFallback = lightweight,
        pulsePhase = pulsePhase,
    )

    companion object {
        /** Bounded feet-up reveal sweep duration (600 ms, within the 500–700 ms overdraw guardrail). */
        const val DEFAULT_REVEAL_DURATION_MS: Long = 600L

        /** Bounded load timeout so missing or stalled assets still sweep into [AvatarLoadPhase.READY]. */
        const val DEFAULT_LOAD_TIMEOUT_MS: Long = 10_000L

        /** World Z value below all valid region altitudes so no fragments are clipped during [AvatarLoadPhase.LOADING]. */
        const val NO_CLIP_REVEAL_Z: Float = -1_000_000f

        /** Small outward normal offset (meters) applied to the reveal silhouette shell to prevent Z-fighting. */
        const val REVEAL_NORMAL_OFFSET_M: Float = 0.005f

        /** Scanline glow band thickness (meters) above the rising sweep line. */
        const val DEFAULT_REVEAL_EDGE_WIDTH_M: Float = 0.14f

        private const val MIN_AVATAR_HEIGHT_M: Float = 0.5f
        private const val MAX_AVATAR_HEIGHT_M: Float = 4.0f
        private const val DEFAULT_AVATAR_HEIGHT_M: Float = 1.85f
        private const val VERTICAL_SWEEP_MARGIN_M: Float = 0.12f
        private const val PULSE_PERIOD_MS: Long = 2_400L

        val READY_SNAPSHOT = AvatarRevealSnapshot(
            phase = AvatarLoadPhase.READY,
            revealProgress = 1f,
            feetWorldZ = 0f,
            headWorldZ = DEFAULT_AVATAR_HEIGHT_M,
            revealWorldZ = DEFAULT_AVATAR_HEIGHT_M,
            useLightweightFallback = false,
            pulsePhase = 0f,
        )

        /**
         * Determine whether the lightweight flat translucent fallback should be used instead of
         * the full Fresnel outline + vertical reveal clip sweep.
         */
        fun shouldUseLightweightFallback(
            mode: AvatarLoadingSilhouetteMode,
            batterySaverEnabled: Boolean,
            governorTier: AdaptiveFrameGovernor.BudgetTier,
        ): Boolean = mode == AvatarLoadingSilhouetteMode.SIMPLE_SILHOUETTE ||
            batterySaverEnabled ||
            governorTier == AdaptiveFrameGovernor.BudgetTier.CONSERVE

        private fun smoothstep01(t: Float): Float {
            val x = t.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }
    }
}
